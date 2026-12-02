// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.listener.mouseListener
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.NodeDemandScope
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.invalidateBelow
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import java.awt.event.MouseAdapter
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NodeDemandTest {
    @Test
    fun repeatedElementsOfOneKeyMatchByOccurrence() = runComposeSwingTest {
        val log = DemandLog()
        var both by mutableStateOf(true)
        setContent {
            val second = DemandElement("b", log)
            Label("child", modifier = if (both) DemandElement("a", log) then second else second)
        }
        assertEquals(listOf("n0 update a", "n1 update b"), log.calls)
        log.calls.clear()

        both = false
        awaitIdle()

        // Removing the first shifts the second onto the node the first held;
        // the node of the last occurrence leaves first.
        assertEquals(listOf("n1 detach", "n0 update b"), log.calls)
        assertEquals(2, log.created.size)
    }

    @Test
    fun distinctEqualKeysShareAnOccurrenceCountAcrossRedeclaration() = runComposeSwingTest {
        data class RepeatingKey(
            val value: String,
        )

        val log = DemandLog()
        val firstKey = RepeatingKey("shared")
        val secondAsks = mutableListOf<Int>()
        val second =
            DemandElement("b", log, key = RepeatingKey("shared")) {
                secondAsks += it.occurrence
                it.occurrence == 1
            }
        var firstNeeded by mutableStateOf(false)
        setContent {
            val first = DemandElement("a", log, DemandOptions(needed = firstNeeded), key = firstKey)
            SwingNode(factory = ::JLabel, modifier = first then second)
        }
        awaitIdle()

        assertEquals(setOf(1), secondAsks.toSet())
        assertEquals(listOf("n0 update b"), log.calls)
        val kept = log.created.single()
        log.calls.clear()

        firstNeeded = true
        awaitIdle()

        assertTrue("n1 update a" in log.calls)
        assertTrue(kept.isAttached)
        assertEquals(2, log.created.size)
    }

    @Test
    fun aSingleDeclarationLeavesTheFirstRepeatingOccurrenceAtZero() = runComposeSwingTest {
        val log = DemandLog()
        val occurrences = mutableListOf<Int>()
        val needs: (NodeDemandScope) -> Boolean = {
            occurrences += it.occurrence
            true
        }
        val single = DemandElement("single", log, DemandOptions(repeats = false), needs = needs)
        val repeated = DemandElement("repeated", log, needs = needs)
        setContent { Label("child", modifier = single then repeated) }

        assertEquals(listOf(0, 0), occurrences)
        assertEquals(listOf("n0 update single", "n1 update repeated"), log.calls)
    }

    @Test
    fun anElementThatNoLongerNeedsANodeUpdatesItOnceAndIsRemovedWhenIdle() = runComposeSwingTest {
        val log = DemandLog()
        var needed by mutableStateOf(true)
        setContent { Label("child", modifier = DemandElement("a", log, DemandOptions(needed = needed))) }
        assertEquals(listOf("n0 update a"), log.calls)
        log.calls.clear()

        needed = false
        awaitIdle()

        assertEquals(listOf("n0 update a", "n0 detach"), log.calls)

        needed = true
        awaitIdle()

        assertEquals(listOf("n0 update a", "n0 detach", "n1 update a"), log.calls)
    }

    @Test
    fun aNodeThatIsNotIdleStaysUntilItSaysSo() = runComposeSwingTest {
        val log = DemandLog()
        var needed by mutableStateOf(true)
        setContent {
            Label("child", modifier = DemandElement("a", log, DemandOptions(needed = needed, winds = true)))
        }
        log.calls.clear()

        needed = false
        awaitIdle()

        assertEquals(listOf("n0 update a"), log.calls)

        log.created.single().finish()
        awaitIdle()

        assertEquals(listOf("n0 update a", "n0 detach"), log.calls)
    }

    @Test
    fun aNodeThatIsNeededAgainBeforeItIsIdleStays() = runComposeSwingTest {
        val log = DemandLog()
        var needed by mutableStateOf(true)
        setContent {
            Label("child", modifier = DemandElement("a", log, DemandOptions(needed = needed, winds = true)))
        }
        needed = false
        awaitIdle()
        log.calls.clear()

        needed = true
        awaitIdle()

        // The element changed, so the node it keeps is updated once; it is neither removed nor created again.
        assertEquals(1, log.created.size)
        assertEquals(listOf("n0 update a"), log.calls)
        assertTrue(log.created.single().isAttached)
    }

    @Test
    fun anElementHoldsNoNodeWhileItAnswersFalse() = runComposeSwingTest {
        val log = DemandLog()
        setContent { Label("child", modifier = DemandElement("a", log, DemandOptions(needed = false))) }
        assertEquals(emptyList(), log.created)
        assertEquals(emptyList(), log.calls)
    }

    @Test
    fun anElementAsksAgainWhenANodeAboveCallsInvalidateBelow() = runComposeSwingTest {
        val log = DemandLog()
        var provide by mutableStateOf(false)
        setContent {
            SwingNode(factory = ::JPanel, modifier = if (provide) Provider else SwingModifier) {
                val element = DemandElement("a", log) { it.findNearestAncestor(ProviderKey) != null }
                Label("child", modifier = element)
            }
        }
        assertEquals(emptyList(), log.created)

        provide = true
        awaitIdle()

        assertEquals(listOf("n0 update a"), log.calls)
    }

    @Test
    fun aSweepUpdatesEqualElementsThatReadTheScope() = runComposeSwingTest {
        val log = DemandLog()
        val readScope =
            DemandElement("scope", log) {
                it.findNearestAncestor(ProviderKey)
                true
            }
        val fixed = DemandElement("fixed", log)
        var provide by mutableStateOf(false)
        setContent {
            SwingNode(factory = ::JPanel, modifier = if (provide) Provider else SwingModifier) {
                SwingNode(factory = ::JLabel, modifier = readScope then fixed)
            }
        }
        log.calls.clear()

        provide = true
        awaitIdle()

        assertEquals(listOf("n0 update scope"), log.calls)
    }

    @Test
    fun movingWithoutProvidersDoesNotAskDemandAgain() = runComposeSwingTest {
        val log = DemandLog()
        val demandOccurrences = mutableListOf<Int>()
        var first by mutableStateOf(true)
        val element =
            DemandElement("moved", log) {
                demandOccurrences += it.occurrence
                it.findNearestAncestor(ProviderKey)
                true
            }
        val moved = movableContentOf { SwingNode(factory = ::JLabel, modifier = element) }
        setContent {
            SwingNode(factory = ::JPanel) { if (first) moved() }
            SwingNode(factory = ::JPanel) { if (!first) moved() }
        }
        val before = demandOccurrences.size
        log.calls.clear()

        first = false
        awaitIdle()

        assertTrue(before > 0)
        assertEquals(before, demandOccurrences.size)
        assertEquals(emptyList(), log.calls)
    }

    @Test
    fun aMovedLabelIsAskedAgainWhenItEntersAProvider() = runComposeSwingTest {
        val log = DemandLog()
        var first by mutableStateOf(true)
        val element = DemandElement("moved", log, needs = { it.findNearestAncestor(ProviderKey) != null })
        val moved = movableContentOf { SwingNode(factory = ::JLabel, modifier = element) }
        setContent {
            SwingNode(factory = ::JPanel) { if (first) moved() }
            SwingNode(factory = ::JPanel, modifier = Provider) { if (!first) moved() }
        }
        log.calls.clear()

        first = false
        awaitIdle()

        assertEquals(listOf("n0 update moved"), log.calls)
    }

    @Test
    fun aMisuseThrowsWhetherOrNotTheElementHoldsANode() = runComposeSwingTest {
        val listener = object : MouseAdapter() {}
        val listening = SwingModifier.mouseListener(listener)
        var replace by mutableStateOf(false)
        setContent {
            SwingNode(factory = ::BareAwtComponent, modifier = if (replace) NeedsJComponent else listening)
        }
        onNodeOfType<BareAwtComponent>().assertProperty(true) { listener in mouseListeners }

        replace = true
        assertFailsWith<IllegalArgumentException> { awaitIdle() }
    }

    @Test
    fun anEqualRepeatedElementKeepsItsNodeWhenAnEarlierOneStopsNeedingItsOwn() = runComposeSwingTest {
        val log = DemandLog()
        var provide by mutableStateOf(false)
        setContent {
            SwingNode(factory = ::JPanel, modifier = if (provide) Provider else SwingModifier) {
                val element = DemandElement("a", log, needs = firstNeedsNode)
                Label("child", modifier = element then element)
            }
        }
        assertEquals(listOf("n0 update a", "n1 update a"), log.calls)
        log.calls.clear()

        provide = true
        awaitIdle()

        assertEquals(listOf("n0 update a", "n0 detach"), log.calls)
        assertEquals(2, log.created.size)
    }

    @Test
    fun aNodeKeptAtItsOccurrenceStaysInTheParentsLayoutWhenAnEarlierOneLeaves() = runComposeSwingTest {
        var provide by mutableStateOf(false)

        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }, modifier = if (provide) Provider else SwingModifier) {
                SwingNode(
                    factory = ::JLabel,
                    modifier = LayoutDemanded(firstNeedsNode, 1) then LayoutDemanded(firstNeedsNode, 2),
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        val initial = layout.elementsOf(label).filterIsInstance<InsetNode>()
        assertEquals(2, initial.size)
        val declarationsBefore = layout.declarations.size

        provide = true
        awaitIdle()

        val kept = initial.single { it.amount == 2 }
        assertEquals(listOf(kept), layout.elementsOf(label).filterIsInstance<InsetNode>())
        assertTrue(kept.isAttached)
        assertEquals(1, layout.declarations.size - declarationsBefore, "the parent hears the changed layout once")
    }
}

private class BareAwtComponent : Component()

private object ProviderKey

private object Provider : SwingModifier.NodeElement<Component, Provider.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): Node = Node()

    override fun update(node: Node) = Unit

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)

    class Node :
        SwingModifier.ComponentNode<Component>(),
        TraversableNode {
        override val traverseKey: Any get() = ProviderKey

        override fun onAttach() {
            invalidateBelow()
        }
    }
}

private object NeedsJComponent : SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun needsNode(scope: NodeDemandScope): Boolean {
        require(scope.component is JComponent) { "Declared for a JComponent only." }
        return false
    }

    override fun create(): SwingModifier.ComponentNode<Component> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<Component>) = Unit

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

private class DemandLog {
    val calls = mutableListOf<String>()
    val created = mutableListOf<DemandNode>()
}

private class DemandNode(
    val id: String,
    private val log: DemandLog,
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

private data class DemandOptions(
    val needed: Boolean = true,
    val winds: Boolean = false,
    val repeats: Boolean = true,
)

private class DemandElement(
    private val tag: String,
    private val log: DemandLog,
    private val options: DemandOptions = DemandOptions(),
    override val key: Any = DemandElementKey,
    private val needs: (NodeDemandScope) -> Boolean = { options.needed },
) : SwingModifier.NodeElement<Component, DemandNode>() {
    override val repeats: Boolean get() = options.repeats

    override val declaredValues: Map<String, Any?>
        get() = mapOf("tag" to tag, "needed" to options.needed, "winds" to options.winds)

    override val targetType: Class<Component> get() = Component::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun needsNode(scope: NodeDemandScope): Boolean = needs(scope)

    override fun create(): DemandNode =
        DemandNode("n${log.created.size}", log, options.winds).also { log.created += it }

    override fun update(node: DemandNode) {
        log.calls += "${node.id} update $tag"
    }

    override fun equals(other: Any?): Boolean =
        other is DemandElement && tag == other.tag && options.needed == other.options.needed &&
            repeats == other.repeats

    override fun hashCode(): Int = 31 * (31 * tag.hashCode() + options.needed.hashCode()) + repeats.hashCode()
}

private object DemandElementKey

/** A demand that lets the first occurrence go while a [Provider] sits above the component. */
private val firstNeedsNode: (NodeDemandScope) -> Boolean = { scope ->
    scope.occurrence != 0 || scope.findNearestAncestor(ProviderKey) == null
}

private object LayoutDemandedKey

/** Declares an [Inset] of [amount] under its own layout key, so each occurrence holds a distinct layout node. */
private class LayoutDemanded(
    private val needs: (NodeDemandScope) -> Boolean,
    private val amount: Int,
) : SwingModifier.NodeElement<Component, LayoutDemandNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("amount" to amount)

    override val targetType: Class<Component> get() = Component::class.java

    override val key: Any get() = LayoutDemandedKey

    override val repeats: Boolean get() = true

    override val heldProperties: Set<String> get() = emptySet()

    override fun needsNode(scope: NodeDemandScope): Boolean = needs(scope)

    override fun create(): LayoutDemandNode = LayoutDemandNode()

    override fun update(node: LayoutDemandNode) = node.declare(amount)

    override fun equals(other: Any?): Boolean = other is LayoutDemanded && amount == other.amount

    override fun hashCode(): Int = amount
}

private class LayoutDemandNode : DelegatingNode<Component>() {
    fun declare(amount: Int) = declareLayoutElements(listOf(Inset(amount, key = amount)))
}
