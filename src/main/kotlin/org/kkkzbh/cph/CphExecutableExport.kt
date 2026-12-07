package org.kkkzbh.cph

import com.intellij.execution.ExecutionListener
import com.intellij.execution.ExecutorRegistry
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.jetbrains.cidr.cpp.runfile.CppFileRunConfiguration
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal enum class CphExecutableExportOutcome {
    COPIED,
    UP_TO_DATE,
    SKIPPED,
}

/**
 * Copies the executable CLion builds for a C/C++ File target to a predictable location,
 * named after the source file or a fixed name, so that external scripts can reference it.
 */
internal object CphExecutableExport {
    const val FILE_DIR_MACRO = "\$FileDir\$"

    fun resolveTarget(
        projectBasePath: String?,
        outputDirectory: String?,
        sourceFile: File,
        executable: File,
        fileName: String? = null,
    ): File? {
        val setting = CphStateService.normalizeExecutableOutputDirectory(outputDirectory)
        if (setting.isEmpty()) return null
        val expanded = if (setting.contains(FILE_DIR_MACRO)) {
            val sourceDir = sourceFile.absoluteFile.parentFile ?: return null
            setting.replace(FILE_DIR_MACRO, sourceDir.path)
        } else {
            setting
        }
        val directory = File(expanded).let { dir ->
            if (dir.isAbsolute) dir else File(projectBasePath?.takeIf { it.isNotBlank() } ?: return null, expanded)
        }
        val name = targetFileName(fileName, sourceFile, executable) ?: return null
        return File(directory, name).toPath().normalize().toFile()
    }

    /**
     * A blank [fileName] names the copy after the source file. A fixed name is used as written,
     * except that a Windows executable always ends in .exe.
     */
    fun targetFileName(fileName: String?, sourceFile: File, executable: File): String? {
        val suffix = executableSuffix(executable)
        val fixed = CphStateService.normalizeExecutableFileName(fileName)
        if (fixed.isEmpty()) {
            return sourceFile.nameWithoutExtension.takeIf { it.isNotEmpty() }?.plus(suffix)
        }
        if (!isValidFileName(fixed)) return null
        return if (fixed.endsWith(suffix, ignoreCase = true)) fixed else fixed + suffix
    }

    fun isValidFileName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && name.none { it == '/' || it == '\\' }

    fun executableSuffix(executable: File): String =
        if (executable.name.endsWith(".exe", ignoreCase = true)) ".exe" else ""

    @Throws(IOException::class)
    fun copy(executable: File, target: File, sourceFile: File): CphExecutableExportOutcome {
        if (!executable.isFile) return CphExecutableExportOutcome.SKIPPED
        val targetPath = target.toPath().toAbsolutePath().normalize()
        if (samePath(targetPath.toFile(), executable) || samePath(targetPath.toFile(), sourceFile)) {
            return CphExecutableExportOutcome.SKIPPED
        }
        if (isUpToDate(executable, target)) return CphExecutableExportOutcome.UP_TO_DATE

        val directory = targetPath.parent ?: throw IOException("Invalid executable output path: $targetPath")
        Files.createDirectories(directory)
        val temp = Files.createTempFile(directory, ".${targetPath.fileName}.", ".tmp")
        try {
            Files.copy(executable.toPath(), temp, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
            temp.toFile().setExecutable(true, false)
            try {
                Files.move(temp, targetPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, targetPath, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
        return CphExecutableExportOutcome.COPIED
    }

    private fun isUpToDate(executable: File, target: File): Boolean =
        target.isFile &&
            target.length() == executable.length() &&
            target.lastModified() == executable.lastModified()

    private fun samePath(a: File, b: File): Boolean {
        val left = runCatching { a.canonicalFile }.getOrElse { a.absoluteFile }
        val right = runCatching { b.canonicalFile }.getOrElse { b.absoluteFile }
        return left == right
    }
}

internal class CphExecutableExportService(private val project: Project) {
    private val log = Logger.getInstance(CphExecutableExportService::class.java)
    private val lock = Any()
    private val lastWarningAt = hashMapOf<String, Long>()

    fun export(configuration: RunConfiguration, executable: File) {
        val cppFile = configuration as? CppFileRunConfiguration ?: return
        if (!CphProjectActivationService.getInstance(project).isEnabled()) return
        val sourceFile = cppFile.options.sourceFile?.takeIf { it.isNotBlank() }?.let(::File) ?: return
        val state = CphStateService.getInstance(project).getState()
        val target = CphExecutableExport.resolveTarget(
            project.basePath,
            state.executableOutputDirectory,
            sourceFile,
            executable,
            state.executableFileName,
        ) ?: return

        synchronized(lock) {
            try {
                val outcome = CphExecutableExport.copy(executable, target, sourceFile)
                if (outcome == CphExecutableExportOutcome.COPIED) {
                    log.info("CPH copied '${executable.absolutePath}' to '${target.absolutePath}'.")
                }
            } catch (e: Exception) {
                log.warn("CPH failed to copy '${executable.absolutePath}' to '${target.absolutePath}'.", e)
                warn(target, e)
            }
        }
    }

    private fun warn(target: File, error: Exception) {
        val now = System.currentTimeMillis()
        val key = target.absolutePath
        val last = lastWarningAt[key]
        if (last != null && now - last < WARNING_INTERVAL_MILLIS) return
        lastWarningAt[key] = now
        val text = CphText.current()
        NotificationGroupManager.getInstance().getNotificationGroup(CPH_EXECUTABLE_EXPORT_NOTIFICATION_GROUP)
            .createNotification(
                text.executableExportFailedTitle,
                text.executableExportFailed(key, error.message ?: error.javaClass.simpleName),
                NotificationType.WARNING,
            )
            .notify(project)
    }

    companion object {
        private const val CPH_EXECUTABLE_EXPORT_NOTIFICATION_GROUP = "CPH Target Runner"
        private const val WARNING_INTERVAL_MILLIS = 30_000L

        fun getInstance(project: Project): CphExecutableExportService = project.service()
    }
}

/** Copies the executable after CLion's own Run/Debug has finished its before-run build. */
internal class CphExecutableExportExecutionListener(private val project: Project) : ExecutionListener {
    override fun processStarting(executorId: String, env: ExecutionEnvironment) {
        if (env.project != project) return
        val configuration = env.runProfile as? CppFileRunConfiguration ?: return
        if (!CphProjectActivationService.getInstance(project).isEnabled()) return
        if (CphStateService.getInstance(project).getState().executableOutputDirectory.isBlank()) return
        val executor = ExecutorRegistry.getInstance().getExecutorById(executorId) ?: env.executor
        ApplicationManager.getApplication().executeOnPooledThread {
            if (project.isDisposed) return@executeOnPooledThread
            val executable = runCatching {
                // CLion's launcher only resolves the run file inside a cancellable progress context.
                ProgressManager.getInstance().runProcess<File>(
                    { CphRunner.resolveCppFileExecutable(configuration, executor, env) },
                    EmptyProgressIndicator(),
                )
            }.onFailure {
                log.info("CPH could not resolve the C/C++ File executable for '${configuration.name}'.", it)
            }.getOrNull() ?: return@executeOnPooledThread
            CphExecutableExportService.getInstance(project).export(configuration, executable)
        }
    }

    companion object {
        private val log = Logger.getInstance(CphExecutableExportExecutionListener::class.java)
    }
}
