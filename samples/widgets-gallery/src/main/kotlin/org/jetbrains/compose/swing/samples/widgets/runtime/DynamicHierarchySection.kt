// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.samples.widgets.runtime

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.Slider
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.button.CheckBox
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.foundation.layout.ColumnScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.samples.widgets.ExampleCard
import org.jetbrains.compose.swing.samples.widgets.SectionColumn
import org.jetbrains.compose.swing.samples.widgets.SectionHeading
import org.jetbrains.compose.swing.samples.widgets.WrappedCaption
import org.jetbrains.compose.swing.style.visible
import org.jetbrains.compose.swing.tooling.Preview

// State-driven dynamic hierarchy: conditional composition (if{}) inserts or removes a whole subtree
// from the component tree, taking its state with it - contrasted with visible(), which keeps the slot
// in place and merely hides it.
@Preview
@Composable
internal fun DynamicHierarchySection() {
    SectionColumn {
        SectionHeading("Dynamic hierarchy")
        StructuralToggleCard()
        VisibleContrastCard()
    }
}

@Composable
private fun ColumnScope.StructuralToggleCard() {
    ExampleCard("Structural add/remove (conditional composition)") {
        var showDetails by remember { mutableStateOf(false) }
        CheckBox(
            text = "Show details panel",
            checked = showDetails,
            onCheckedChange = { showDetails = it },
        )
        WrappedCaption("The panel below is part of the tree only while the box is checked.")

        if (showDetails) {
            val nameState = rememberDocumentState("Ada")
            var level by remember { mutableIntStateOf(3) }
            Panel(PanelLayout.Border(hgap = 8, vgap = 8)) {
                Label("Details (this entire subtree was just inserted)", SwingModifier.north())
                Panel(PanelLayout.Flow(), SwingModifier.center()) {
                    Label("Name:")
                    TextField(state = nameState, columns = 16)
                }
                Panel(PanelLayout.Flow(), SwingModifier.south()) {
                    Label("Level: $level")
                    Slider(value = level, onValueChange = { level = it }, min = 0, max = 10)
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.VisibleContrastCard() {
    ExampleCard("Contrast: visible() keeps the slot") {
        var shown by remember { mutableStateOf(true) }
        CheckBox(
            text = "Show via visible() modifier",
            checked = shown,
            onCheckedChange = { shown = it },
        )
        WrappedCaption(
            "Structural if{}: the subtree is added/removed from the tree, taking its state with it. " +
                "visible(false): the component stays in the tree and only becomes hidden.",
        )

        var clicks by remember { mutableIntStateOf(0) }
        Panel(PanelLayout.Border(hgap = 8, vgap = 8), style = { visible(shown) }) {
            Label("This panel is always composed; only its visibility changes.", SwingModifier.north())
            Panel(PanelLayout.Flow(), SwingModifier.center()) {
                Button("Clicked $clicks time(s)", onClick = { clicks++ })
            }
        }
    }
}
