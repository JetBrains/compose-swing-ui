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

class RepeatedElementMatchingTest {
    @Test
    fun aNeededRecordAndAWoundDownOneDoNotTradeNodesWhenDemandReturns() = runComposeSwingTest {
        val log = RepeatLog()
        var firstNeeded by mutableStateOf(true)
        setContent {
            Label(
                "child",
                modifier = Repeated("a", log, firstNeeded, winds = true) then Repeated("b", log, true, winds = true),
            )
        }
        firstNeeded = false
        awaitIdle()
        log.calls.clear()

        firstNeeded = true
        awaitIdle()

        assertEquals(2, log.created.size)
        assertEquals(emptyList(), log.calls.filter { it == "n1 update a" || it == "n0 update b" })
    }

    @Test
    fun anOccurrenceThatNeverNeededANodeTakesNoExitUpdate() = runComposeSwingTest {
        val log = RepeatLog()
        var secondNeeded by mutableStateOf(true)
        setContent {
            Label("child", modifier = Repeated("a", log, false) then Repeated("b", log, secondNeeded))
        }
        assertEquals(listOf("n0 update b"), log.calls)
        log.calls.clear()

        secondNeeded = false
        awaitIdle()

        assertEquals(listOf("n0 update b", "n0 detach"), log.calls)
    }

    @Test
    fun demandReturningBeforeTheNodeIsIdleKeepsTheSameNode() = runComposeSwingTest {
        val log = RepeatLog()
        var firstNeeded by mutableStateOf(true)
        setContent {
            Label("child", modifier = Repeated("a", log, firstNeeded, winds = true) then Repeated("b", log, true))
        }
        firstNeeded = false
        awaitIdle()
        firstNeeded = true
        awaitIdle()

        log.created.first().finish()
        awaitIdle()

        assertEquals(2, log.created.size)
        assertEquals(emptyList(), log.calls.filter { it == "n0 detach" })
    }

    @Test
    fun removingTheFirstOfTwoEqualDeclarationsKeepsTheFirstNodeWithoutAnUpdate() = runComposeSwingTest {
        val log = RepeatLog()
        var both by mutableStateOf(true)
        setContent {
            val second = Repeated("a", log, true)
            Label("child", modifier = if (both) Repeated("a", log, true) then second else second)
        }
        log.calls.clear()

        both = false
        awaitIdle()

        assertEquals(listOf("n1 detach"), log.calls)
        assertEquals(2, log.created.size)
    }
}

private class RepeatLog {
    val calls = mutableListOf<String>()
    val created = mutableListOf<RepeatNode>()
}

private class RepeatNode(
    val id: String,
    private val log: RepeatLog,
    winds: Boolean,
) : SwingModifier.ComponentNode<Component>() {
    private var finished = !winds

    override val isIdle: Boolean get() = finished

    fun finish() {
        finished = true
        idle()
    }

    override fun onDetach() {
        log.calls += "$id detach"
    }
}

private object RepeatedTestKey

private class Repeated(
    private val tag: String,
    private val log: RepeatLog,
    private val needed: Boolean,
    private val winds: Boolean = false,
) : SwingModifier.NodeElement<Component, RepeatNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("tag" to tag, "needed" to needed, "winds" to winds)

    override val targetType: Class<Component> get() = Component::class.java

    override val key: Any get() = RepeatedTestKey

    override val repeats: Boolean get() = true

    override val heldProperties: Set<String> get() = emptySet()

    override fun needsNode(scope: NodeDemandScope): Boolean = needed

    override fun create(): RepeatNode = RepeatNode("n${log.created.size}", log, winds).also { log.created += it }

    override fun update(node: RepeatNode) {
        log.calls += "${node.id} update $tag"
    }

    override fun equals(other: Any?): Boolean = other is Repeated && tag == other.tag && needed == other.needed

    override fun hashCode(): Int = tag.hashCode() + 31 * needed.hashCode()
}
