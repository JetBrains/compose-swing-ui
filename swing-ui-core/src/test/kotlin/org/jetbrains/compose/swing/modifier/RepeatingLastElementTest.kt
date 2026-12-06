// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.node.NodeDemandScope
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RepeatingLastElementTest {
    @Test
    fun aChangedLastRepeatingElementIsUpdatedWithoutAskingASiblingsKey() = runComposeSwingTest {
        val log = RepeatingLog()
        var tag by mutableStateOf("a")
        setContent { Label("child", modifier = SwingModifier.then(KeyCounting(log)).then(Repeating(tag, log))) }
        awaitIdle()
        log.requestedKeys.clear()

        tag = "b"
        awaitIdle()

        assertEquals(listOf("a", "b"), log.updates)
        assertTrue(log.requestedKeys.isEmpty())
    }

    @Test
    fun aChangedRepeatingElementThatIsNotLastIsAlsoUpdatedInPlace() = runComposeSwingTest {
        val log = RepeatingLog()
        var tag by mutableStateOf("a")
        setContent { Label("child", modifier = SwingModifier.then(Repeating(tag, log)).then(KeyCounting(log))) }
        awaitIdle()
        log.requestedKeys.clear()

        tag = "b"
        awaitIdle()

        assertEquals(listOf("a", "b"), log.updates)
        assertTrue(log.requestedKeys.isEmpty())
    }

    @Test
    fun aChangedLastRepeatingElementStaysInPlaceWhileItStillNeedsANode() = runComposeSwingTest {
        val log = RepeatingLog()
        var tag by mutableStateOf("a")
        var needed by mutableStateOf(true)
        setContent {
            Label(
                "child",
                modifier = SwingModifier.then(KeyCounting(log)).then(Repeating(tag, log, needed, readsScope = true)),
            )
        }
        awaitIdle()
        log.requestedKeys.clear()

        tag = "b"
        awaitIdle()
        assertEquals(listOf("a", "b"), log.updates)
        assertTrue(log.requestedKeys.isEmpty(), "an unchanged answer keeps the element in place")

        needed = false
        tag = "c"
        awaitIdle()
        assertTrue(log.requestedKeys.isNotEmpty(), "a changed answer partitions the chain again")
    }
}

private class RepeatingLog {
    val updates = mutableListOf<String>()
    val requestedKeys = mutableListOf<Class<*>>()
}

private class KeyCounting(
    private val log: RepeatingLog,
) : SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("log" to log)

    override val targetType: Class<Component> get() = Component::class.java

    override val key: Any
        get() = javaClass.also { log.requestedKeys += it }

    override fun create(): SwingModifier.ComponentNode<Component> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<Component>) = Unit

    override fun equals(other: Any?): Boolean = other is KeyCounting && log === other.log

    override fun hashCode(): Int = System.identityHashCode(log)
}

private class Repeating(
    private val tag: String,
    private val log: RepeatingLog,
    private val needed: Boolean = true,
    private val readsScope: Boolean = false,
) : SwingModifier.NodeElement<Component, RepeatingNode>() {
    override val declaredValues: Map<String, Any?>
        get() = mapOf("tag" to tag, "needed" to needed, "readsScope" to readsScope)

    override val targetType: Class<Component> get() = Component::class.java

    override val key: Any get() = RepeatingKey

    override val repeats: Boolean get() = true

    override val heldProperties: Set<String> get() = emptySet()

    override fun needsNode(scope: NodeDemandScope): Boolean {
        if (readsScope) scope.component
        return needed
    }

    override fun create(): RepeatingNode = RepeatingNode()

    override fun update(node: RepeatingNode) {
        log.updates += tag
    }

    override fun equals(other: Any?): Boolean = other is Repeating && tag == other.tag && needed == other.needed

    override fun hashCode(): Int = tag.hashCode() + 31 * needed.hashCode()
}

private object RepeatingKey

private class RepeatingNode : SwingModifier.ComponentNode<Component>()
