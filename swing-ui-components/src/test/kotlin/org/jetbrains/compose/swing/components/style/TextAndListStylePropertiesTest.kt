// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.text.DocumentState
import org.jetbrains.compose.swing.components.text.TextArea
import org.jetbrains.compose.swing.components.text.TextRange
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.style.SetterCase
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.awt.Color
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import javax.swing.text.DefaultHighlighter
import javax.swing.text.Highlighter
import kotlin.test.Test

class TextAndListStylePropertiesTest {
    @Test
    fun declaredRangesArePainted() = runComposeSwingTest {
        setContent {
            TextArea(state = rememberDocumentState("hello world"), style = {
                highlights(listOf(TextRange(0, 5), TextRange(6, 11)), HighlightPainter)
            })
        }
        onNodeOfType<JTextArea>().assertProperty(listOf(TextRange(0, 5), TextRange(6, 11))) {
            marksOf(HighlightPainter)
        }
    }

    @Test
    fun highlightsUpdateAndRemoveOnlyOwnedMarks() = runComposeSwingTest {
        val ranges = mutableStateListOf(TextRange(0, 2))
        var declared by mutableStateOf(false)
        var painter by mutableStateOf<Highlighter.HighlightPainter>(HighlightPainter)

        fun assertOwned(vararg expected: Pair<Int, Int>) =
            onNodeOfType<JTextArea>().assertProperty(expected.map { TextRange(it.first, it.second) }) {
                marksOf(HighlightPainter)
            }
        setContent {
            TextArea(
                state = rememberDocumentState("hello world"),
                style = { if (declared) highlights(ranges, painter) },
            )
        }
        assertOwned()
        declared = true
        awaitIdle()
        assertOwned(0 to 2)
        ranges[0] = TextRange(1, 3)
        awaitIdle()
        assertOwned(1 to 3)
        declared = false
        awaitIdle()
        assertOwned()
        ranges[0] = TextRange(0, 5)
        declared = true
        awaitIdle()
        assertOwned(0 to 5)
        val foreignPainter = DefaultHighlighter.DefaultHighlightPainter(Color.PINK)
        onNodeOfType<JTextArea>().fetch().highlighter.apply {
            addHighlight(2, 4, foreignPainter)
            addHighlight(0, 1, foreignPainter)
        }

        ranges.add(TextRange(6, 11))
        awaitIdle()
        assertOwned(0 to 5, 6 to 11)

        ranges.removeAt(0)
        awaitIdle()
        onNodeOfType<JTextArea>().apply {
            assertProperty(listOf(TextRange(6, 11))) { marksOf(HighlightPainter) }
            assertProperty(listOf(TextRange(2, 4), TextRange(0, 1))) { marksOf(foreignPainter) }
        }

        ranges.clear()
        awaitIdle()
        assertOwned()
        ranges.addAll(listOf(TextRange(0, 5), TextRange(6, 11)))
        awaitIdle()
        assertOwned(0 to 5, 6 to 11)

        painter = foreignPainter
        awaitIdle()
        onNodeOfType<JTextArea>().apply {
            assertProperty(listOf(TextRange(2, 4), TextRange(0, 1), TextRange(0, 5), TextRange(6, 11))) {
                marksOf(foreignPainter)
            }
            assertProperty(emptyList()) { marksOf(HighlightPainter) }
        }

        declared = false
        awaitIdle()
        onNodeOfType<JTextArea>().apply {
            assertProperty(emptyList()) { marksOf(HighlightPainter) }
            assertProperty(listOf(TextRange(2, 4), TextRange(0, 1))) { marksOf(foreignPainter) }
        }
    }

    @ParameterizedTest
    @CsvSource("11, 6, 6, 11", "6, 400, 6, 11")
    fun rangesNormalizeAndClamp(
        start: Int,
        end: Int,
        expectedStart: Int,
        expectedEnd: Int,
    ) = runComposeSwingTest {
        setContent {
            TextArea(
                state = rememberDocumentState("hello world"),
                style = { highlights(listOf(TextRange(start, end)), HighlightPainter) },
            )
        }
        onNodeOfType<JTextArea>().assertProperty(listOf(TextRange(expectedStart, expectedEnd))) {
            marksOf(HighlightPainter)
        }
    }

    @Test
    fun aDeclarationFollowsTheAreaOntoTheDocumentItIsReboundTo() = runComposeSwingTest {
        var rebound by mutableStateOf(false)
        setContent {
            val first = rememberDocumentState("hello world")
            val second = rememberDocumentState("hello world")
            TextArea(
                state = if (rebound) second else first,
                style = { highlights(listOf(TextRange(0, 5)), HighlightPainter) },
            )
        }
        val bound = onNodeOfType<JTextArea>().fetch().document
        onNodeOfType<JTextArea>().assertProperty(listOf(TextRange(0, 5))) { marksOf(HighlightPainter) }
        rebound = true
        awaitIdle()
        onNodeOfType<JTextArea>().apply {
            assertProperty(true) { document !== bound }
            assertProperty(listOf(TextRange(0, 5))) { marksOf(HighlightPainter) }
        }
    }

    @Test
    fun aDeclarationSurvivesAWriteOfTheDeclaredText() = runComposeSwingTest {
        lateinit var document: DocumentState
        var writes by mutableStateOf(0)
        setContent {
            document = rememberDocumentState("hello world")
            // The painter is hoisted, so a pass that only changes the text declares an equal style.
            TextArea(
                state = document,
                modifier = SwingModifier.name("write $writes"),
                style = { highlights(listOf(TextRange(6, 11)), HighlightPainter) },
            )
        }
        onNodeOfType<JTextArea>().assertProperty(listOf(TextRange(6, 11))) { marksOf(HighlightPainter) }
        document.text = "hello there"
        writes++
        awaitIdle()
        onNodeOfType<JTextArea>().assertProperty(listOf(TextRange(6, 11))) { marksOf(HighlightPainter) }
    }

    @Test
    fun aDeclarationStaysWhereItSaysWhenTheTextBeforeItGrows() = runComposeSwingTest {
        lateinit var document: DocumentState
        var writes by mutableStateOf(0)
        setContent {
            document = rememberDocumentState("hello world")
            TextArea(
                state = document,
                modifier = SwingModifier.name("write $writes"),
                style = { highlights(listOf(TextRange(6, 11)), HighlightPainter) },
            )
        }
        onNodeOfType<JTextArea>().assertProperty(listOf(TextRange(6, 11))) { marksOf(HighlightPainter) }
        document.text = "xhello world"
        writes++
        awaitIdle()
        onNodeOfType<JTextArea>().assertProperty(listOf(TextRange(6, 11))) { marksOf(HighlightPainter) }
    }

    @Test
    fun aDeclarationSurvivesAUiReplacement() = runComposeSwingTest {
        setContent {
            TextArea(
                state = rememberDocumentState("hello world"),
                style = { highlights(listOf(TextRange(0, 5)), HighlightPainter) },
            )
        }
        val area = onNodeOfType<JTextArea>()
        area.assertProperty(listOf(TextRange(0, 5))) { marksOf(HighlightPainter) }
        SwingUtilities.updateComponentTreeUI(root)
        awaitIdle()
        area.assertProperty(listOf(TextRange(0, 5))) { marksOf(HighlightPainter) }
    }
}

internal inline fun <reified V : Any> textCase(
    name: String,
    first: V,
    second: V,
    noinline read: (JTextArea) -> Any?,
    noinline set: TextStyleScope.(V) -> Unit,
): SetterCase = SetterCase(name, first, second, { onNodeOfType<JTextArea>() }, { read(it as JTextArea) }) { value ->
    TextArea(state = rememberDocumentState("hello world"), style = { (value() as V?)?.let { set(it) } })
}

private fun JTextArea.marksOf(painter: Highlighter.HighlightPainter): List<TextRange> =
    highlighter.highlights.filter { it.painter === painter }.map { TextRange(it.startOffset, it.endOffset) }

private val HighlightPainter = DefaultHighlighter.DefaultHighlightPainter(Color.YELLOW)
