// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.performTextReplacement
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import javax.swing.JPasswordField
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.AbstractDocument
import javax.swing.text.Document
import javax.swing.text.JTextComponent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests the factory overloads of [TextField], [TextArea] and [PasswordField] with stand-ins for the
 * subclasses a caller supplies: the factory's instance is the one rendered and shares the state's text,
 * declared parameters are written over what its constructor set, what the subclass registered on its own
 * document stays registered, a caller-defined property applies and restores, and a null echo character
 * gives back the mask the factory set.
 */
class TextFactoryOverloadTest {
    enum class TextWidget(
        val constructorColumns: Int,
        val component: Class<out JTextComponent>,
    ) {
        Field(7, FactoryTextField::class.java),
        Area(9, FactoryTextArea::class.java),
        Password(0, FactoryPasswordField::class.java),
        ;

        fun columnsOf(field: JTextComponent): Int =
            if (field is JTextField) field.columns else assertIs<JTextArea>(field).columns

        @Composable
        fun Content(
            state: DocumentState,
            modifier: SwingModifier = SwingModifier,
            columns: Int = 0,
            editable: Boolean = true,
        ) {
            when (this) {
                Field -> {
                    TextField(
                        factory = { FactoryTextField() },
                        state = state,
                        modifier = modifier,
                        columns = columns,
                        editable = editable,
                    )
                }

                Area -> {
                    TextArea(
                        factory = { FactoryTextArea() },
                        state = state,
                        modifier = modifier,
                        columns = columns,
                        editable = editable,
                    )
                }

                Password -> {
                    PasswordField(
                        factory = { FactoryPasswordField() },
                        state = state,
                        modifier = modifier,
                        columns = columns,
                        editable = editable,
                    )
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(TextWidget::class)
    fun theHeldComponentIsTheFactorysAndSharesTheStateText(widget: TextWidget) = runComposeSwingTest {
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState("seed")
            widget.Content(state)
        }

        val field = onNodeOfType<JTextComponent>()
        field.assertProperty(widget.component) { javaClass }
        field.assertProperty("seed") { documentText() }

        field.performTextReplacement("typed")
        assertEquals("typed", state.text.toString())

        state.text = "x"
        awaitIdle()
        field.assertProperty("x") { documentText() }
    }

    @ParameterizedTest
    @EnumSource(TextWidget::class)
    fun columnsOverrideTheConstructorAndReturnToZero(widget: TextWidget) = runComposeSwingTest {
        var columns by mutableStateOf(3)
        setContent { widget.Content(rememberDocumentState("seed"), columns = columns) }

        val field = onNodeOfType<JTextComponent>()
        field.assertProperty(3, "the declared columns replace ${widget.constructorColumns}") {
            widget.columnsOf(this)
        }

        columns = 0
        awaitIdle()
        field.assertProperty(0, "columns changed back to the default are written") { widget.columnsOf(this) }
    }

    @ParameterizedTest
    @EnumSource(TextWidget::class)
    fun changingToAnotherStateMovesTheFieldToItsDocumentAndKeepsTheFactoryInstance(widget: TextWidget) =
        runComposeSwingTest {
            lateinit var first: DocumentState
            lateinit var second: DocumentState
            var useFirst by mutableStateOf(true)
            setContent {
                first = rememberDocumentState("first")
                second = rememberDocumentState("second")
                widget.Content(if (useFirst) first else second)
            }

            val field = onNodeOfType<JTextComponent>()
            val instance = field.fetch()
            val firstDocument = instance.document
            assertEquals("first", instance.documentText())

            useFirst = false
            awaitIdle()

            assertSame(instance, field.fetch())
            assertNotSame(firstDocument, instance.document)
            assertEquals("second", instance.documentText())

            second.text = "edited"
            awaitIdle()
            assertEquals("edited", instance.documentText())

            first.text = "ignored"
            awaitIdle()
            assertEquals("edited", instance.documentText())
        }

    @ParameterizedTest
    @EnumSource(TextWidget::class, names = ["Field", "Area"])
    fun aColumnCountAtItsDefaultIsWrittenOverTheConstructorsAtInsert(widget: TextWidget) = runComposeSwingTest {
        setContent { widget.Content(rememberDocumentState("seed"), columns = 0) }

        onNodeOfType<JTextComponent>().assertProperty(
            0,
            "the declared default replaces ${widget.constructorColumns}",
        ) { widget.columnsOf(this) }
    }

    @ParameterizedTest
    @EnumSource(TextWidget::class, names = ["Field", "Area"])
    fun editableAtItsDefaultIsWrittenOverTheConstructorsFalseAtInsert(widget: TextWidget) = runComposeSwingTest {
        setContent { widget.Content(rememberDocumentState("seed"), editable = true) }

        onNodeOfType<JTextComponent>().assertProperty(true, "the declared editable replaces false") { isEditable }
    }

    @Test
    fun aRowCountAndWrapStyleWordAtTheirDefaultsAreWrittenOverTheConstructorsAtInsert() = runComposeSwingTest {
        setContent {
            TextArea(
                factory = { FactoryTextArea() },
                state = rememberDocumentState("seed"),
                rows = 0,
                wrapStyleWord = false,
            )
        }

        val area = onNodeOfType<FactoryTextArea>()
        area.assertProperty(0, "the declared default rows replace 4") { this.rows }
        area.assertProperty(false, "the declared default wrapStyleWord replaces true") { this.wrapStyleWord }
    }

    @Test
    fun aDeclaredRowCountAndLineWrapAreWrittenOverTheConstructorsAndBackToTheirDefaults() = runComposeSwingTest {
        var rows by mutableStateOf(2)
        var lineWrap by mutableStateOf(false)
        setContent {
            TextArea(
                factory = { FactoryTextArea() },
                state = rememberDocumentState("seed"),
                rows = rows,
                lineWrap = lineWrap,
            )
        }

        val area = onNodeOfType<FactoryTextArea>()
        area.assertProperty(2, "the declared rows replace 4") { this.rows }
        area.assertProperty(false, "the declared lineWrap replaces true") { this.lineWrap }

        rows = 0
        lineWrap = true
        awaitIdle()
        area.assertProperty(0, "rows changed back to the default are written") { this.rows }
        area.assertProperty(true, "a lineWrap changed to true is written") { this.lineWrap }

        lineWrap = false
        awaitIdle()
        area.assertProperty(false, "a lineWrap changed back to the default is written") { this.lineWrap }
    }

    @Test
    fun theSubclassesOwnDocumentListenerStaysRegisteredAfterTheDocumentSwapAndDisposal() = runComposeSwingTest {
        var mounted by mutableStateOf(true)
        setContent {
            if (mounted) {
                TextField(factory = { FactoryTextField() }, state = rememberDocumentState("seed"))
            }
        }

        val field = onNodeOfType<FactoryTextField>().fetch()
        val constructionDocument = assertIs<AbstractDocument>(field.constructionDocument)
        assertNotSame(constructionDocument, field.document, "the state's document replaced the construction one")
        assertTrue(
            field.constructionListener in constructionDocument.documentListeners,
            "the subclass's listener stays on its construction document after the swap",
        )

        val added = NoOpDocumentListener()
        field.document.addDocumentListener(added)

        mounted = false
        awaitIdle()

        assertTrue(
            field.constructionListener in constructionDocument.documentListeners,
            "the subclass's listener stays on its construction document after disposal",
        )
        assertTrue(
            added in assertIs<AbstractDocument>(field.document).documentListeners,
            "a listener the caller added to the current document survives disposal",
        )
    }

    @Test
    fun aCallerDefinedPropertyIsWrittenAndRestoredToTheConstructorsValueWhenWithdrawn() = runComposeSwingTest {
        var declared by mutableStateOf(true)
        setContent {
            TextField(
                factory = { FactoryTextField() },
                state = rememberDocumentState("seed"),
                modifier = if (declared) SwingModifier.property(PlaceholderProperty, "typed") else SwingModifier,
            )
        }

        val field = onNodeOfType<FactoryTextField>()
        field.assertProperty("typed", "the declared placeholder is written") { placeholder }

        declared = false
        awaitIdle()
        field.assertProperty("from constructor", "a withdrawn placeholder gives back the constructor's") {
            placeholder
        }
    }

    @Test
    fun aNullEchoCharGivesBackTheMaskTheFactorySet() = runComposeSwingTest {
        var echoChar by mutableStateOf<Char?>(null)
        setContent {
            PasswordField(
                factory = { FactoryPasswordField() },
                state = rememberDocumentState("seed"),
                echoChar = echoChar,
            )
        }

        val field = onNodeOfType<FactoryPasswordField>()
        field.assertProperty('#', "no declared echo char leaves the factory's mask") { this.echoChar }

        echoChar = '*'
        awaitIdle()
        field.assertProperty('*', "a declared echo char is written") { this.echoChar }

        echoChar = null
        awaitIdle()
        field.assertProperty('#', "withdrawing the echo char gives back the factory's mask") { this.echoChar }
    }
}

private fun JTextComponent.documentText(): String = document.getText(0, document.length)

private val PlaceholderProperty =
    ComponentPropertyDescriptor<FactoryTextField, String?>(
        name = "placeholder",
        read = { it.placeholder },
        write = { field, value -> field.placeholder = value },
    )

private class NoOpDocumentListener : DocumentListener {
    override fun insertUpdate(e: DocumentEvent) = Unit

    override fun removeUpdate(e: DocumentEvent) = Unit

    override fun changedUpdate(e: DocumentEvent) = Unit
}

/** A text field whose constructor sets what a subclass of a library field sets: columns, read-only, a listener. */
private class FactoryTextField : JTextField() {
    val constructionDocument: Document = document
    val constructionListener: DocumentListener = NoOpDocumentListener()
    var placeholder: String? = "from constructor"

    init {
        columns = 7
        isEditable = false
        document.addDocumentListener(constructionListener)
    }
}

/** A text area whose constructor sets the rows, columns, wrapping and read-only a subclass of an area sets. */
private class FactoryTextArea : JTextArea() {
    init {
        rows = 4
        columns = 9
        lineWrap = true
        wrapStyleWord = true
        isEditable = false
    }
}

/** A password field whose constructor sets a mask of its own. */
private class FactoryPasswordField : JPasswordField() {
    init {
        echoChar = '#'
    }
}
