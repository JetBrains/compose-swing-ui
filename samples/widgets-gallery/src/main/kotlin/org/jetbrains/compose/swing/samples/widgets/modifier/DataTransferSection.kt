// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.samples.widgets.modifier

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.foundation.layout.ColumnScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.datatransfer.clipboard
import org.jetbrains.compose.swing.modifier.datatransfer.draggable
import org.jetbrains.compose.swing.modifier.datatransfer.dropTarget
import org.jetbrains.compose.swing.modifier.datatransfer.onExportDone
import org.jetbrains.compose.swing.modifier.datatransfer.rememberClipboardHandle
import org.jetbrains.compose.swing.samples.widgets.ExampleCard
import org.jetbrains.compose.swing.samples.widgets.SectionColumn
import org.jetbrains.compose.swing.samples.widgets.SectionHeading
import org.jetbrains.compose.swing.style.border
import org.jetbrains.compose.swing.style.lineBorder
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.tooling.Preview
import java.awt.Color
import java.awt.Dimension
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import javax.swing.BorderFactory
import javax.swing.TransferHandler

// The data-transfer modifiers: drag-and-drop between components and system-clipboard copy/paste.
// All payloads are plain strings carried as a StringSelection.
@Preview
@Composable
internal fun DataTransferSection() {
    SectionColumn {
        SectionHeading("Data transfer")
        DragAndDropCard()
        ClipboardCard()
        OnExportDoneCard()
    }
}

@Composable
private fun ColumnScope.DragAndDropCard() {
    ExampleCard("draggable + dropTarget (drag the label onto the panel)") {
        val payload = "Hello from the drag source"
        var dropped by remember { mutableStateOf("Nothing dropped yet") }
        // A border is compared by identity, so one built inline would be a new border on every
        // recomposition and would be written to the label each time.
        val dashed = remember { BorderFactory.createDashedBorder(Color.GRAY) }

        Panel {
            Label(
                text = payload,
                modifier =
                    SwingModifier
                        .draggable(exportedActions = TransferHandler.COPY) { StringSelection(payload) },
                style = { border(dashed) },
            )
        }
        Panel {
            Panel(
                PanelLayout.Flow(),
                modifier =
                    SwingModifier
                        .dropTarget(
                            acceptedActions = TransferHandler.COPY,
                            canImport = { flavors -> DataFlavor.stringFlavor in flavors },
                            onDrop = { transferable ->
                                dropped = transferable.getTransferData(DataFlavor.stringFlavor) as String
                                true
                            },
                        ),
                style = {
                    preferredSize(Dimension(240, 60))
                    lineBorder(Color.GRAY)
                },
            ) {
                Label("Drop here: $dropped")
            }
        }
    }
}

@Composable
private fun ColumnScope.ClipboardCard() {
    ExampleCard("clipboard handle (copy/paste from explicit buttons)") {
        val state = rememberDocumentState("Copy me to the system clipboard")
        var status by remember { mutableStateOf("") }
        val clipboard = rememberClipboardHandle()

        Panel {
            TextField(
                state = state,
                modifier =
                    SwingModifier.clipboard(
                        transferable = { StringSelection(state.text.toString()) },
                        onPaste = { transferable ->
                            state.text = transferable.getTransferData(DataFlavor.stringFlavor) as String
                            true
                        },
                        // The buttons drive this field through the handle, and the text component already
                        // binds the standard keystrokes to the handler this modifier installs, so there
                        // is nothing to bind here.
                        bindKeys = false,
                        handle = clipboard,
                    ),
            )
        }
        Panel {
            Button("Copy", onClick = { clipboard.copy() })
            Button("Paste", onClick = { status = if (clipboard.paste()) "Pasted" else "Nothing to paste" })
            Label(status)
        }
    }
}

@Composable
private fun ColumnScope.OnExportDoneCard() {
    ExampleCard("onExportDone (reports a completed export, for move semantics)") {
        val payload = "Move me out"
        var lastOutcome by remember { mutableStateOf("none yet") }
        val dashed = remember { BorderFactory.createDashedBorder(Color.GRAY) }

        Panel {
            Label(
                text = payload,
                modifier =
                    SwingModifier
                        .draggable(exportedActions = TransferHandler.MOVE) { StringSelection(payload) }
                        .onExportDone { _, action ->
                            lastOutcome =
                                when (action) {
                                    TransferHandler.MOVE -> "moved"
                                    TransferHandler.NONE -> "canceled"
                                    else -> "action $action"
                                }
                        },
                style = { border(dashed) },
            )
        }
        Panel {
            Panel(
                PanelLayout.Flow(),
                modifier =
                    SwingModifier
                        .dropTarget(acceptedActions = TransferHandler.MOVE, onDrop = { true }),
                style = {
                    preferredSize(Dimension(240, 60))
                    lineBorder(Color.GRAY)
                },
            ) {
                Label("Drop the label here to complete the move")
            }
        }
        Label("Last export outcome: $lastOutcome")
    }
}
