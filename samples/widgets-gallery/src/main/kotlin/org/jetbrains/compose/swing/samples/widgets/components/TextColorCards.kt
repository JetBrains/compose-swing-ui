// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.samples.widgets.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.CheckBox
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.selection.RadioGroup
import org.jetbrains.compose.swing.components.style.caretColor
import org.jetbrains.compose.swing.components.style.disabledTextColor
import org.jetbrains.compose.swing.components.style.selectedTextColor
import org.jetbrains.compose.swing.components.style.selectionColor
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.foundation.layout.ColumnScope
import org.jetbrains.compose.swing.samples.widgets.ExampleCard
import org.jetbrains.compose.swing.style.enabled
import java.awt.Color
import javax.swing.BoxLayout

@Composable
internal fun ColumnScope.TextColorsCard() {
    ExampleCard("caretColor / selectionColor / selectedTextColor / disabledTextColor") {
        val text = rememberDocumentState("Select part of this text to see the selection colors.")
        var caret by remember { mutableStateOf(TEXT_COLOR_SWATCHES[0]) }
        var selection by remember { mutableStateOf(TEXT_COLOR_SWATCHES[3]) }
        var selectedText by remember { mutableStateOf(TEXT_COLOR_SWATCHES[1]) }
        var disabledText by remember { mutableStateOf(TEXT_COLOR_SWATCHES[4]) }
        var enabled by remember { mutableStateOf(true) }

        Panel {
            Label("Caret:")
            ColorSwatchPicker(caret) { caret = it }
        }
        Panel {
            Label("Selection:")
            ColorSwatchPicker(selection) { selection = it }
        }
        Panel {
            Label("Selected text:")
            ColorSwatchPicker(selectedText) { selectedText = it }
        }
        Panel {
            Label("Disabled text:")
            ColorSwatchPicker(disabledText) { disabledText = it }
        }
        CheckBox(
            text = "Disabled (shows disabledTextColor)",
            checked = !enabled,
            onCheckedChange = { enabled = !it },
        )
        TextField(
            state = text,
            style = {
                enabled(enabled)
                caretColor(caret.color)
                selectionColor(selection.color)
                selectedTextColor(selectedText.color)
                disabledTextColor(disabledText.color)
            },
            columns = 40,
        )
    }
}

@Composable
private fun ColorSwatchPicker(
    selected: ColorSwatch,
    onSelectionChange: (ColorSwatch) -> Unit,
) {
    RadioGroup(
        selectedIndex = TEXT_COLOR_SWATCHES.indexOf(selected),
        onSelectionChange = { onSelectionChange(TEXT_COLOR_SWATCHES[it]) },
        axis = BoxLayout.X_AXIS,
    ) {
        TEXT_COLOR_SWATCHES.forEach { option(it.name) }
    }
}

/** A named [Color], so the [TextColorsCard] radio groups label each option instead of a Color's toString. */
private data class ColorSwatch(
    val name: String,
    val color: Color,
)

private val TEXT_COLOR_SWATCHES =
    listOf(
        ColorSwatch("Red", Color.RED),
        ColorSwatch("Green", Color.GREEN),
        ColorSwatch("Blue", Color.BLUE),
        ColorSwatch("Orange", Color.ORANGE),
        ColorSwatch("Magenta", Color.MAGENTA),
    )
