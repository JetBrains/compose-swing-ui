// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.interaction.FocusRequester
import org.jetbrains.compose.swing.modifier.interaction.focusRequester
import org.jetbrains.compose.swing.modifier.layout.layoutConstraint
import org.jetbrains.compose.swing.modifier.listener.mouseListener
import org.jetbrains.compose.swing.node.CreatedNodeHolder
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TestCompositionOwner
import org.jetbrains.compose.swing.node.attachedTo
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.event.MouseAdapter
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IncompatibleTargetRejectionTest {
    @Test
    fun aRejectedTargetReplaysTheSurvivingWriter() = runComposeSwingTest {
        val blue = SwingModifier.property(Background, Color.BLUE)
        val rejected = SwingModifier.styleable(SwingStyle)
        var replace by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = ::AwtLeaf,
                modifier = blue then (if (replace) rejected else RedBackground),
            )
        }
        val leaf = onNodeOfType<AwtLeaf>()
        leaf.assertProperty(Color.RED) { background }

        replace = true
        assertFailsWith<IllegalArgumentException> { awaitIdle() }

        leaf.assertProperty(Color.BLUE) { background }
    }

    @Test
    fun aRejectedTargetKeepsTheMountedLayoutConstraint() = runComposeSwingTest {
        val north = SwingModifier.layoutConstraint(BorderLayout.NORTH)
        val rejected = SwingModifier.styleable(SwingStyle)
        var replace by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(BorderLayout()) }) {
                SwingNode(factory = ::AwtLeaf, modifier = if (replace) rejected else north)
            }
        }
        val leaf = onNodeOfType<AwtLeaf>().fetch()
        val layout = leaf.parent.layout as BorderLayout
        assertSame(leaf, layout.getLayoutComponent(BorderLayout.NORTH))

        replace = true
        assertFailsWith<IllegalArgumentException> { awaitIdle() }

        assertSame(leaf, layout.getLayoutComponent(BorderLayout.NORTH))
        assertNull(layout.getLayoutComponent(BorderLayout.CENTER))
    }

    @Test
    fun aLaterRedeclarationCannotMaskTheTargetRejection() = runComposeSwingTest {
        val rejected =
            SwingModifier.styleable(SwingStyle).focusRequester(FocusRequester()).focusRequester(FocusRequester())
        var replace by mutableStateOf(false)
        setContent {
            SwingNode(factory = ::AwtLeaf, modifier = if (replace) rejected else SwingModifier)
        }

        replace = true
        val failure = assertFailsWith<IllegalArgumentException> { awaitIdle() }

        assertTrue("styleable(style) needs a javax.swing.JComponent" in failure.message.orEmpty())
        // The harness rethrows a copy of the failure with the original as its cause.
        val suppressed = generateSequence<Throwable>(failure) { it.cause }.flatMap { it.suppressed.asSequence() }
        assertTrue(suppressed.any { it is IllegalStateException && "focusRequester" in it.message.orEmpty() })
    }

    @Test
    internal fun aRejectedTargetKeepsTheListenerAfterAConflictingDeclaration() = runComposeSwingTest {
        val listener = object : MouseAdapter() {}
        val first = FocusRequester()
        val second = FocusRequester()
        var replace by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = ::AwtLeaf,
                modifier =
                    if (replace) {
                        SwingModifier
                            .styleable(SwingStyle)
                            .focusRequester(first)
                            .focusRequester(second)
                            .mouseListener(listener)
                    } else {
                        SwingModifier.mouseListener(listener)
                    },
            )
        }
        val node = onNodeOfType<AwtLeaf>()
        val leaf = onNodeOfType<AwtLeaf>().fetch()
        node.assertProperty(true) { listener in mouseListeners }

        replace = true
        assertFailsWith<IllegalArgumentException> { awaitIdle() }

        node.assertProperty(true) {
            assertSame(leaf, this)
            listener in mouseListeners
        }
    }

    @Test
    fun aLaterNameDeclarationCannotMaskTheTargetRejection() = runSwingTest {
        val component = AwtLeaf()
        component.name = "original"
        val owner = TestCompositionOwner()
        val holder = CreatedNodeHolder(component).attachedTo(owner)
        try {
            val failure =
                assertFailsWith<IllegalStateException> {
                    holder.applyDeclaredModifier(SwingModifier.property(SwingOnlyName, "rejected").name("kept"))
                }
            assertEquals(
                "Modifier element name requires a javax.swing.JComponent target, " +
                    "but the component is a ${component.javaClass.name}",
                failure.message,
            )
            assertEquals("original", component.name)
        } finally {
            holder.attachedTo(null)
            owner.dispose()
        }
    }

    @Test
    fun aChangedKeyDetachesTheOldListenerBeforeTargetRejection() = runSwingTest {
        val component = AwtLeaf()
        val listener = object : MouseAdapter() {}
        val owner = TestCompositionOwner()
        val holder = CreatedNodeHolder(component).attachedTo(owner)
        try {
            holder.applyDeclaredModifier(SwingModifier.key("old").mouseListener(listener))
            assertTrue(listener in component.mouseListeners)

            assertFailsWith<IllegalStateException> {
                holder.applyDeclaredModifier(
                    SwingModifier
                        .key("new")
                        .mouseListener(listener)
                        .property(SwingOnlyName, "rejected")
                        .name("kept")
                        .testTag("invalid"),
                )
            }

            assertFalse(listener in component.mouseListeners)
        } finally {
            holder.attachedTo(null)
            owner.dispose()
        }
    }

    private class AwtLeaf : Component()

    private data object RedBackground : SwingModifier.NodeElement<Component, RedBackgroundNode>() {
        override val targetType: Class<Component> get() = Component::class.java

        override val name: String get() = "redBackground"

        override val additive: Boolean get() = true

        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): RedBackgroundNode = RedBackgroundNode()

        override fun update(node: RedBackgroundNode) = node.write()
    }

    private class RedBackgroundNode : SwingModifier.ComponentNode<Component>() {
        fun write() = declareProperties(listOf(ComponentProperty(Background, Color.RED)))
    }
}

private val Background =
    ComponentPropertyDescriptor<Component, Color?>("background", { it.background }) { component, color ->
        component.background = color
    }

private val SwingOnlyName =
    ComponentPropertyDescriptor<JComponent, String?>("name", { it.name }) { component, name ->
        component.name = name
    }
