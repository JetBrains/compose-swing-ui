// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.mutableStateOf
import io.mockk.clearMocks
import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Test
import javax.swing.JPanel

class OccurrenceCountingTest {
    @Test
    fun repeatedSlotsReadKeysAtMostALinearNumberOfTimes() = runComposeSwingTest {
        val size = 32
        val onKeyRead = mockk<Runnable>(relaxUnitFun = true)

        fun declaration(): SwingModifier {
            var chain: SwingModifier = SwingModifier
            repeat(size) { chain = chain.then(RepeatingElement(onKeyRead)) }
            return ReappliedModifier(chain)
        }

        val modifier = mutableStateOf(declaration())
        setContent { SwingNode(factory = { JPanel() }, modifier = modifier.value) }
        verify(atLeast = size, atMost = 4 * size) { onKeyRead.run() }
        clearMocks(onKeyRead, answers = false)

        modifier.value = declaration()
        awaitIdle()
        verify(atLeast = size, atMost = 4 * size) { onKeyRead.run() }
    }

    private class ReappliedModifier(
        elements: SwingModifier,
    ) : CombinedSwingModifier(SwingModifier, elements) {
        override fun equals(other: Any?): Boolean = this === other

        override fun hashCode(): Int = System.identityHashCode(this)
    }

    private class RepeatingElement(
        private val onKeyRead: Runnable,
    ) : SwingModifier.NodeElement<JPanel, SwingModifier.ComponentNode<JPanel>>() {
        override val targetType: Class<JPanel> get() = JPanel::class.java
        override val repeats: Boolean get() = true
        override val heldProperties: Set<String> get() = emptySet()
        override val declaredValues: Map<String, Any?> get() = mapOf("onKeyRead" to onKeyRead)
        override val key: Any
            get() {
                onKeyRead.run()
                return javaClass
            }

        override fun create(): SwingModifier.ComponentNode<JPanel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JPanel>) = Unit

        override fun equals(other: Any?): Boolean = other is RepeatingElement

        override fun hashCode(): Int = javaClass.hashCode()
    }
}
