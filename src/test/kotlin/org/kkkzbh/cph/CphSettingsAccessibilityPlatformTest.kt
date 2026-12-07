package org.kkkzbh.cph

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import java.awt.Component
import java.awt.Container
import javax.swing.JLabel
import javax.swing.text.JTextComponent

class CphSettingsAccessibilityPlatformTest : HeavyPlatformTestCase() {
    override fun getOpenProjectOptions() = super.getOpenProjectOptions().runPostStartUpActivities(false)

    override fun setUp() {
        super.setUp()
        setDefaultCodeInsightSettings(CodeInsightSettings.getInstance().clone())
    }

    fun testEachSettingInputIsNamedByItsRowLabel() {
        runInEdtAndWait {
            val panel = CphToolWindowPanel(project)
            try {
                val text = CphText.current()
                val labels = components(panel).filterIsInstance<JLabel>().associateBy { it.text }
                for (name in listOf(
                    text.interfaceLanguage,
                    text.workingDirectory,
                    text.executableOutputDirectory,
                    text.executableFileName,
                    text.timeLimits,
                    text.cppStandard,
                    text.compileOptions,
                    text.displayFontSize,
                    "${text.runAllShortcut}:",
                )) {
                    val label = labels[name] ?: error("no settings label '$name'")
                    val input = label.labelFor ?: error("label '$name' names no input")
                    assertEquals("accessible name of the input labelled '$name'", name, input.accessibleContext.accessibleName)
                    assertTrue("label '$name' names a non-input ${input.javaClass.name}", input.isFocusable)
                }
                // The new path rows name their text fields, not the folder buttons beside them.
                assertTrue(labels.getValue(text.executableOutputDirectory).labelFor is JTextComponent)
                assertTrue(labels.getValue(text.workingDirectory).labelFor is JTextComponent)
                // A spinner's name sits on the text field that takes the focus.
                assertTrue(labels.getValue(text.timeLimits).labelFor is JTextComponent)
            } finally {
                Disposer.dispose(panel)
            }
        }
    }

    private fun components(root: Component): Sequence<Component> = sequence {
        yield(root)
        if (root is Container) {
            for (child in root.components) yieldAll(components(child))
        }
    }
}
