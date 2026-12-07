package org.kkkzbh.cph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CphExecutableExportTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val project = File("/work/project")
    private val source = File("/work/project/contest/A/sol.cpp")
    private val builtExe = File("/cache/clion/run/sol.exe")
    private val builtElf = File("/cache/clion/run/sol")

    @Test
    fun emptySettingDisablesExport() {
        assertNull(CphExecutableExport.resolveTarget(project.path, "", source, builtElf))
        assertNull(CphExecutableExport.resolveTarget(project.path, "   ", source, builtElf))
        assertNull(CphExecutableExport.resolveTarget(project.path, null, source, builtElf))
    }

    @Test
    fun relativeSettingResolvesAgainstProjectRoot() {
        assertEquals(
            File("/work/project/.cph/bin/sol"),
            CphExecutableExport.resolveTarget(project.path, ".cph/bin/", source, builtElf),
        )
    }

    @Test
    fun absoluteSettingIsUsedAsIs() {
        assertEquals(
            File("/tmp/duipai/sol"),
            CphExecutableExport.resolveTarget(project.path, "/tmp/duipai", source, builtElf),
        )
    }

    @Test
    fun fileDirMacroResolvesToSourceDirectory() {
        assertEquals(
            File("/work/project/contest/A/sol"),
            CphExecutableExport.resolveTarget(project.path, "\$FileDir\$", source, builtElf),
        )
        assertEquals(
            File("/work/project/contest/A/bin/sol"),
            CphExecutableExport.resolveTarget(project.path, "\$FileDir\$/bin", source, builtElf),
        )
    }

    @Test
    fun keepsWindowsExecutableSuffix() {
        assertEquals(
            File("/work/project/.cph/bin/sol.exe"),
            CphExecutableExport.resolveTarget(project.path, ".cph/bin", source, builtExe),
        )
        assertEquals(".exe", CphExecutableExport.executableSuffix(File("SOL.EXE")))
        assertEquals("", CphExecutableExport.executableSuffix(builtElf))
    }

    @Test
    fun fixedNameReplacesTheSourceName() {
        assertEquals(
            File("/work/project/.cph/bin/main"),
            CphExecutableExport.resolveTarget(project.path, ".cph/bin", source, builtElf, " main "),
        )
        assertEquals(
            File("/work/project/.cph/bin/main.exe"),
            CphExecutableExport.resolveTarget(project.path, ".cph/bin", source, builtExe, "main"),
        )
        assertEquals(
            File("/work/project/.cph/bin/sol"),
            CphExecutableExport.resolveTarget(project.path, ".cph/bin", source, builtElf, "  "),
        )
    }

    @Test
    fun fixedNameKeepsAnExtensionTheUserWrote() {
        assertEquals("main.out", CphExecutableExport.targetFileName("main.out", source, builtElf))
        assertEquals("main.exe", CphExecutableExport.targetFileName("main.exe", source, builtElf))
        assertEquals("main.exe", CphExecutableExport.targetFileName("main.exe", source, builtExe))
        assertEquals("MAIN.EXE", CphExecutableExport.targetFileName("MAIN.EXE", source, builtExe))
        assertEquals("main.out.exe", CphExecutableExport.targetFileName("main.out", source, builtExe))
    }

    @Test
    fun fixedNameWithAPathIsSkipped() {
        for (name in listOf("bin/main", "bin\\main", ".", "..")) {
            assertNull(name, CphExecutableExport.resolveTarget(project.path, ".cph/bin", source, builtElf, name))
        }
    }

    @Test
    fun relativeSettingWithoutProjectRootIsSkipped() {
        assertNull(CphExecutableExport.resolveTarget(null, ".cph/bin", source, builtElf))
    }

    @Test
    fun copiesExecutableAndKeepsItRunnable() {
        val built = temp.newFile("built").apply {
            writeText("binary-v1")
            setExecutable(true)
        }
        val sourceFile = temp.newFile("sol.cpp")
        val target = File(temp.root, "out/bin/sol")

        assertEquals(CphExecutableExportOutcome.COPIED, CphExecutableExport.copy(built, target, sourceFile))
        assertEquals("binary-v1", target.readText())
        assertTrue(target.canExecute())
        assertEquals(built.lastModified(), target.lastModified())
        assertEquals(listOf("sol"), target.parentFile.list()!!.toList())
    }

    @Test
    fun skipsCopyWhenTargetIsUpToDate() {
        val built = temp.newFile("built").apply { writeText("binary-v1") }
        val sourceFile = temp.newFile("sol.cpp")
        val target = File(temp.root, "out/sol")

        CphExecutableExport.copy(built, target, sourceFile)

        assertEquals(CphExecutableExportOutcome.UP_TO_DATE, CphExecutableExport.copy(built, target, sourceFile))
    }

    @Test
    fun replacesTargetAfterRebuild() {
        val built = temp.newFile("built").apply { writeText("binary-v1") }
        val sourceFile = temp.newFile("sol.cpp")
        val target = File(temp.root, "out/sol")
        CphExecutableExport.copy(built, target, sourceFile)

        built.writeText("binary-v2-longer")
        built.setLastModified(target.lastModified() + 2_000)

        assertEquals(CphExecutableExportOutcome.COPIED, CphExecutableExport.copy(built, target, sourceFile))
        assertEquals("binary-v2-longer", target.readText())
    }

    @Test
    fun neverOverwritesSourceOrBuiltExecutable() {
        val built = temp.newFile("sol").apply { writeText("binary") }
        val sourceFile = temp.newFile("sol.cpp").apply { writeText("int main() {}") }

        assertEquals(CphExecutableExportOutcome.SKIPPED, CphExecutableExport.copy(built, built, sourceFile))
        assertEquals(CphExecutableExportOutcome.SKIPPED, CphExecutableExport.copy(built, sourceFile, sourceFile))
        assertEquals("int main() {}", sourceFile.readText())
    }

    @Test
    fun missingExecutableIsSkipped() {
        val sourceFile = temp.newFile("sol.cpp")
        val target = File(temp.root, "out/sol")

        assertEquals(
            CphExecutableExportOutcome.SKIPPED,
            CphExecutableExport.copy(File(temp.root, "missing"), target, sourceFile),
        )
        assertFalse(target.exists())
    }

    @Test
    fun stateDefaultsToCphBinAndKeepsEmptySetting() {
        assertEquals(".cph/bin/", CphState().executableOutputDirectory)

        val service = CphStateService()
        service.loadState(CphState(executableOutputDirectory = "  "))
        assertEquals("", service.getState().executableOutputDirectory)

        service.loadState(CphState(executableOutputDirectory = " out/bin "))
        assertEquals("out/bin", service.getState().executableOutputDirectory)

        assertEquals("", CphState().executableFileName)
        service.loadState(CphState(executableFileName = " main "))
        assertEquals("main", service.getState().executableFileName)
    }
}
