// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.samples.widgets.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.modifier.interaction.documentFilter
import org.jetbrains.compose.swing.components.modifier.listener.actionListener
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.foundation.layout.ColumnScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.interaction.inputVerifier
import org.jetbrains.compose.swing.samples.widgets.ExampleCard
import org.jetbrains.compose.swing.style.enabled
import org.jetbrains.compose.swing.style.verifyInputWhenFocusTarget
import javax.swing.text.AttributeSet
import javax.swing.text.DocumentFilter

@Composable
internal fun ColumnScope.DigitsOnlyCard() {
    ExampleCard("TextField + documentFilter (digits only)") {
        val pin = rememberDocumentState("0000")
        Panel {
            Label("PIN:")
            TextField(
                state = pin,
                modifier = SwingModifier.documentFilter(DigitsOnlyFilter),
                columns = 12,
            )
        }
        Label("PIN is ${pin.text}")
    }
}

@Composable
internal fun ColumnScope.AcceptCard() {
    ExampleCard("actionListener (Enter commits a field)") {
        val typed = rememberDocumentState("Type, then press Enter")
        var committed by remember { mutableStateOf("nothing yet") }
        Panel {
            Label("Command:")
            TextField(
                state = typed,
                modifier = SwingModifier.actionListener { committed = typed.text.toString() },
                columns = 24,
            )
        }
        Label("Last committed: $committed")
    }
}

@Composable
internal fun ColumnScope.InputVerifierCard() {
    ExampleCard("inputVerifier & verifyInputWhenFocusTarget") {
        val port = rememberDocumentState("8080")
        val portValid = port.text.toString().toIntOrNull() in 1..65535
        Panel {
            Label("Port (1-65535):")
            TextField(
                state = port,
                modifier = SwingModifier.inputVerifier { port.text.toString().toIntOrNull() in 1..65535 },
                columns = 8,
            )
            // Bypasses the field's own verifier, so this button acts on whatever the field holds instead
            // of being held back by it.
            Button(
                "Reset",
                onClick = { port.text = "8080" },
                style = { verifyInputWhenFocusTarget(false) },
            )
        }
        Label(if (portValid) "Port is valid" else "Port is invalid - focus is held here until it is fixed")
    }
}

@Composable
internal fun ColumnScope.DocumentStateCard() {
    ExampleCard("TextField (DocumentState)") {
        // The state and the field share one document, so there is no value to hoist: the Label's
        // length readout and the Undo button both read straight from the state the field edits.
        val state = rememberDocumentState("hello")
        Panel {
            Label("Text:")
            TextField(state = state, columns = 16)
            Button("Undo", onClick = state::undo, style = { enabled(state.canUndo) })
        }
        Label("Length is ${state.text.length}")
    }
}

/** Rejects the entire edit if any inserted character is not a digit. */
internal object DigitsOnlyFilter : DocumentFilter() {
    override fun insertString(
        fb: FilterBypass,
        offset: Int,
        text: String?,
        attrs: AttributeSet?,
    ) {
        if (text == null || text.all(Char::isDigit)) super.insertString(fb, offset, text, attrs)
    }

    override fun replace(
        fb: FilterBypass,
        offset: Int,
        length: Int,
        text: String?,
        attrs: AttributeSet?,
    ) {
        if (text == null || text.all(Char::isDigit)) super.replace(fb, offset, length, text, attrs)
    }
}
