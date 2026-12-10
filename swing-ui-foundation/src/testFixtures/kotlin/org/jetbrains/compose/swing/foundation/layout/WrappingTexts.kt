// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.text.EditorPane
import org.jetbrains.compose.swing.components.text.TextArea
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.modifier.SwingModifier

/** Text a wrapping text area breaks into several lines at a width of a few hundred pixels. */
const val WRAPPING_TEXT =
    "Wrapping text that is much longer than one line at three hundred and twenty pixels, so it has to break " +
        "into several lines to fit the width the parent gives it, and its height depends on that width."

/** Stock components whose height follows their width, each showing [WRAPPING_TEXT]. */
val WrappingTexts: Map<String, WrappingText> =
    mapOf(
        "TextArea" to WrappingText.PlainTextArea,
        "HTML Label" to WrappingText.HtmlLabel,
        "HTML EditorPane" to WrappingText.HtmlEditorPane,
    )

/** A stock component that wraps the fixture text. */
enum class WrappingText {
    /** A plain text area with word wrap enabled. */
    PlainTextArea,

    /** A label displaying HTML. */
    HtmlLabel,

    /** An editor pane displaying HTML. */
    HtmlEditorPane,
    ;

    /** Composes this component with the given [modifier]. */
    @Composable
    operator fun invoke(modifier: SwingModifier = SwingModifier) {
        when (this) {
            PlainTextArea -> {
                TextArea(rememberDocumentState(WRAPPING_TEXT), modifier, lineWrap = true, wrapStyleWord = true)
            }

            HtmlLabel -> {
                Label("<html>$WRAPPING_TEXT</html>", modifier = modifier)
            }

            HtmlEditorPane -> {
                EditorPane("<html>$WRAPPING_TEXT</html>", {}, modifier, contentType = "text/html")
            }
        }
    }
}
