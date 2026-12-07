package org.kkkzbh.cph

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.execution.ExecutionManager
import com.intellij.execution.RunManager
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.cidr.cpp.runfile.CppFileRunConfiguration
import java.io.File
import java.util.concurrent.TimeUnit

class CphExecutableExportPlatformTest : HeavyPlatformTestCase() {
    override fun getOpenProjectOptions() = super.getOpenProjectOptions().runPostStartUpActivities(false)
    override fun runInDispatchThread() = false

    override fun setUp() {
        super.setUp()
        setDefaultCodeInsightSettings(CodeInsightSettings.getInstance().clone())
        CphProjectActivationService.getInstance(project).enable()
    }

    fun testCphRunAndNativeRunCopyExecutableToFixedPath() {
        val directory = createTempDir("export")
        val source = File(directory, "sol.cpp").apply {
            writeText("#include <iostream>\nint main(){long long a,b;std::cin>>a>>b;std::cout<<a+b<<\"\\n\";}\n")
        }
        val output = File(directory, "out")
        CphStateService.getInstance(project).updateState {
            singleFileWorkingDirectory = directory.path
            executableOutputDirectory = output.path
        }
        runInEdtAndWait {
            ModuleRootModificationUtil.addContentRoot(module, directory.path)
            project.replaceService(
                FileEditorManager::class.java, SelectedFileEditorManager(getVirtualFile(source)), testRootDisposable,
            )
        }
        runInEdtAndWait(writeIntent = false) {
            CphSingleFileModeService.getInstance(project).syncForCurrentFile(force = true)
        }
        val settings = RunManager.getInstance(project).selectedConfiguration!!
        assertTrue(settings.configuration is CppFileRunConfiguration)

        // 1) CPH sample run path.
        val identity = CphTargetResolver.fromSettings(settings)
        val preparation = prepare(identity)
        assertTrue("prepare failed: $preparation", preparation is CphRunPreparation.Ready)
        val exported = File(output, "sol")
        assertTrue("missing ${exported.path}", exported.isFile)
        assertTrue(exported.canExecute())
        assertEquals("3", runProgram(exported, "1 2\n"))
        println("CPH-EXPORT-VERIFY cph-run -> ${exported.path}")

        // 2) Native Run path: listener fires after CLion's before-run build.
        assertTrue(exported.delete())
        val executor = DefaultRunExecutor.getRunExecutorInstance()
        val environment = ExecutionEnvironmentBuilder.create(project, executor, settings.configuration).build()
        project.messageBus.syncPublisher(ExecutionManager.EXECUTION_TOPIC)
            .processStarting(executor.id, environment)
        val deadline = System.currentTimeMillis() + 15_000
        while (!exported.isFile && System.currentTimeMillis() < deadline) Thread.sleep(100)
        assertTrue("native run listener did not copy ${exported.path}", exported.isFile)
        assertEquals("3", runProgram(exported, "1 2\n"))
        println("CPH-EXPORT-VERIFY native-run -> ${exported.path}")

        // 3) $FileDir$ setting puts the executable next to the source file.
        CphStateService.getInstance(project).updateState { executableOutputDirectory = "\$FileDir\$/bin" }
        val preparation2 = prepare(identity)
        assertTrue(preparation2 is CphRunPreparation.Ready)
        val besideSource = File(directory, "bin/sol")
        assertTrue("missing ${besideSource.path}", besideSource.isFile)
        println("CPH-EXPORT-VERIFY file-dir -> ${besideSource.path}")

        // 4) A fixed executable name replaces the source file's name.
        CphStateService.getInstance(project).updateState { executableFileName = "main" }
        prepare(identity)
        val fixedName = File(directory, "bin/main")
        assertTrue("missing ${fixedName.path}", fixedName.isFile)
        assertEquals("3", runProgram(fixedName, "1 2\n"))
        println("CPH-EXPORT-VERIFY fixed-name -> ${fixedName.path}")

        // 5) Empty setting disables copying.
        CphStateService.getInstance(project).updateState { executableOutputDirectory = ""; executableFileName = "" }
        assertTrue(besideSource.delete())
        prepare(identity)
        assertFalse(besideSource.exists())
        println("CPH-EXPORT-VERIFY disabled -> no copy")
    }

    private fun prepare(identity: CphTargetIdentity): CphRunPreparation {
        var result: CphRunPreparation? = null
        ProgressManager.getInstance().runProcess({ result = CphRunner(project).prepareForRun(identity) }, EmptyProgressIndicator())
        return result!!
    }

    private fun runProgram(file: File, input: String): String {
        val process = ProcessBuilder(file.path).start()
        process.outputStream.use { it.write(input.toByteArray()) }
        assertTrue(process.waitFor(10, TimeUnit.SECONDS))
        return process.inputStream.bufferedReader().readText().trim()
    }
}
