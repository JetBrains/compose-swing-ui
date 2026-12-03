// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.SwingRecomposer
import org.jetbrains.compose.swing.core.awaitUntil
import org.jetbrains.compose.swing.modifier.ModifierInfo
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class EqualStyleElementRestorationTest {
    @Test
    fun restoringACustomStylePropertyReportsTheLatestEqualElement() = runComposeSwingTest {
        val built = mutableListOf<NameElement>()
        val restored = mutableListOf<NameElement>()
        val property = stylePropertyOf<Int> { NameElement("styled").also { element -> built += element } }
        var phase by mutableIntStateOf(0)
        val diagnostics =
            object : SwingCompositionDiagnostics {
                override fun declaring(
                    info: ModifierInfo,
                    write: () -> Unit,
                ) = write()

                override fun restoring(
                    info: ModifierInfo,
                    restore: () -> Unit,
                ) {
                    (info.modifier as? NameElement)?.let { restored += it }
                    restore()
                }
            }
        val recomposer = SwingRecomposer.create(JPanel(), effectContext = diagnostics)
        try {
            val handle =
                JPanel().setContent(parent = recomposer.compositionContext) {
                    Label("label", style = { if (phase < 2) property.provide(phase) })
                }
            try {
                val first = built.last()
                val initialCount = built.size
                phase = 1
                awaitUntil("the style builds an equal element") { built.size > initialCount }
                val second = built.last()
                assertEquals(first, second)
                assertNotSame(first, second)

                phase = 2
                awaitUntil("the custom style element is restored") { restored.isNotEmpty() }

                assertSame(second, restored.single())
            } finally {
                handle.dispose()
            }
        } finally {
            recomposer.dispose()
        }
    }

    private data class NameElement(
        val value: String,
    ) : SwingModifier.NodeElement<Component, NameElement.Node>() {
        override val targetType: Class<Component> get() = Component::class.java

        override val name: String get() = "name"

        override val declaredValues: Map<String, Any?> get() = mapOf(name to value)

        override fun create(): Node = Node()

        override fun update(node: Node) {
            node.component.name = value
        }

        class Node : SwingModifier.ComponentNode<Component>() {
            private var original: String? = null

            override fun onAttach() {
                original = component.name
            }

            override fun onDetach() {
                component.name = original
            }
        }
    }
}
