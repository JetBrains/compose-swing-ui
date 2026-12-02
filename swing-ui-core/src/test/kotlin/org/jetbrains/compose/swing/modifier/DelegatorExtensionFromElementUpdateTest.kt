// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

/** A declaration made outside composition extends its delegator's list from an element's first update. */
class DelegatorExtensionFromElementUpdateTest {
    private class Log {
        val events = mutableListOf<String>()
        var delegator: ProbeDelegator? = null
        var extendOnUpdate = false
    }

    @Test
    fun theSameExtensionFromADeclarationMadeOutsideCompositionAttachesTheAddedElement() = runComposeSwingTest {
        val log = Log()
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then ProbeDeclarer(log, listOf(ProbeExtender(log, "a"))),
            )
        }
        awaitIdle()
        log.events.clear()
        log.extendOnUpdate = true

        checkNotNull(log.delegator).declare(listOf(ProbeExtender(log, "c")))
        awaitIdle()

        assertEquals(listOf("c update", "b attach"), log.events.filter { it == "c update" || it == "b attach" })
    }

    private data class ProbeDeclarer(
        val log: Log,
        val list: List<SwingModifier.NodeElement<*, *>>,
    ) : SwingModifier.NodeElement<JLabel, ProbeDelegator>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "probeDeclarer"

        override fun create(): ProbeDelegator = ProbeDelegator().also { log.delegator = it }

        override fun update(node: ProbeDelegator) = node.declare(list)
    }

    private class ProbeDelegator : DelegatingNode<JLabel>() {
        fun declare(list: List<SwingModifier.NodeElement<*, *>>) = declareElements(list)
    }

    private data class ProbeExtender(
        val log: Log,
        val tag: String,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "probeExtender"

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) {
            log.events += "$tag update"
            if (log.extendOnUpdate) {
                log.extendOnUpdate = false
                checkNotNull(log.delegator).declare(listOf(this, ProbeLeaf(log, "b")))
            }
        }
    }

    private data class ProbeLeaf(
        val log: Log,
        val tag: String,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "probeLeaf"

        override fun create(): SwingModifier.ComponentNode<JLabel> = LeafNode(log, tag)

        override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
    }

    private class LeafNode(
        private val log: Log,
        private val tag: String,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onAttach() {
            log.events += "$tag attach"
        }
    }
}
