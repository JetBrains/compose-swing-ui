// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.appearance.testTagOrNull
import org.jetbrains.compose.swing.node.MeasuringHost
import org.jetbrains.compose.swing.node.NodeAttachScope
import org.jetbrains.compose.swing.node.NodeMark
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TestCompositionOwner
import org.jetbrains.compose.swing.node.attachedChild
import org.jetbrains.compose.swing.node.tagsOf
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import java.awt.Container
import javax.swing.JButton
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What the in-place walk answers where the full diff would refuse the declaration, and where it would not. */
class ModifierInPlaceWalkTest {
    @Test
    fun aSameKeyElementWhoseTargetTypeRejectsTheComponentIsRefusedBeforeAnyWriteIsWatched() {
        val writes = ArrayList<String>()
        val owner = TestCompositionOwner(diagnostics = WriteRecorder(writes))
        val value = Any()
        val child = attachedChild(owner, JLabel())
        child.applyModifierDiff(SwingModifier.binding(Component::class.java, KEY, value, NoOp(), NoOp()))
        writes.clear()

        assertFailsWith<IllegalStateException> {
            child.applyModifierDiff(SwingModifier.binding(JButton::class.java, KEY, value, NoOp(), NoOp()))
        }

        assertEquals(emptyList(), writes, "the target is refused before the element is written, as the full diff does")
        owner.dispose()
    }

    @Test
    fun aDeclarationRefusedByThePlacementChecksChangesNothingOnTheComponent() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JLabel())
        val kept = SwingModifier.testTag("red").then(Kept)
        child.applyModifierDiff(kept)

        assertFailsWith<IllegalArgumentException> {
            child.applyModifierDiff(SwingModifier.testTag("blue").then(Refused))
        }

        assertEquals("red", child.component.testTagOrNull(), "the component keeps what the kept modifier wrote")
        assertEquals(kept, child.modifier, "the state reports the declaration the component shows")
        owner.dispose()
    }

    @Test
    fun aValueEqualWrapperAheadOfAnElementLeavesTheLaterDeclarationLastWinning() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JLabel())
        val tag = SwingModifier.testTag("red")
        child.applyModifierDiff(EqualWrapper(tag).then(tag))

        child.applyModifierDiff(EqualWrapper(tag).then(SwingModifier.testTag("blue")))

        assertEquals("blue", child.component.testTagOrNull(), "the later declaration wins, as in a full diff")
        owner.dispose()
    }

    @Test
    fun aLaterElementRefusedByItsTargetLeavesEarlierRecordsUnwritten() {
        val writes = ArrayList<String>()
        val owner = TestCompositionOwner(diagnostics = WriteRecorder(writes))
        val child = attachedChild(owner, JLabel())
        val second = Any()
        child.applyModifierDiff(
            SwingModifier
                .then(Valued(1))
                .binding(Component::class.java, KEY, second, NoOp(), NoOp()),
        )
        writes.clear()

        assertFailsWith<IllegalStateException> {
            child.applyModifierDiff(
                SwingModifier
                    .then(Valued(2))
                    .binding(JButton::class.java, KEY, second, NoOp(), NoOp()),
            )
        }

        assertEquals(emptyList(), writes, "the refused declaration writes no earlier record")
        owner.dispose()
    }

    @Test
    fun aLaterLayoutElementRefusedAsAdditiveAndInheritableLeavesEarlierRecordsUnwritten() {
        val writes = ArrayList<String>()
        val owner = TestCompositionOwner(diagnostics = WriteRecorder(writes))
        val child = attachedChild(owner, JLabel())
        child.applyModifierDiff(SwingModifier.then(Valued(1)).then(NodeMark("a", key = "second")))
        writes.clear()

        assertFailsWith<IllegalArgumentException> {
            child.applyModifierDiff(
                SwingModifier
                    .then(Valued(2))
                    .then(NodeMark("a", key = "second", additive = true, inheritable = true)),
            )
        }

        assertEquals(emptyList(), writes, "the refused declaration writes no earlier record")
        owner.dispose()
    }

    @Test
    fun aLayoutNodeWrittenInPlaceBeforeTheWalkAbortsIsReadByTheParent() = runComposeSwingTest {
        var next by mutableStateOf(false)
        setContent {
            SwingNode(factory = { MeasuringHost() }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        if (next) {
                            SwingModifier.then(NodeMark("new")).then(Unneeded(wanted = false))
                        } else {
                            SwingModifier.then(NodeMark("old")).then(Unneeded(wanted = true))
                        },
                )
            }
        }
        val host = onNodeOfType<MeasuringHost>().fetch()
        val label = host.components.single()
        assertEquals(listOf("old"), host.recording.tagsOf(label))
        val declared = host.recording.declarations.count { it.component === label }

        next = true
        awaitIdle()

        assertEquals(listOf("new"), host.recording.tagsOf(label))
        assertTrue(
            host.recording.declarations.count { it.component === label } > declared,
            "the parent declares the layout node the walk wrote again",
        )
    }

    private companion object {
        private const val KEY = "walk"
    }
}

/** One class for every target, so bindings of different targets are of one kind. */
private class NoOp<C : Component> : (Any, C) -> Unit {
    override fun invoke(
        value: Any,
        component: C,
    ): Unit = Unit
}

private data class EqualWrapper(
    val inner: SwingModifier,
) : SwingModifier by inner {
    override fun then(other: SwingModifier): SwingModifier = CombinedSwingModifier(this, other)
}

private data object Kept : SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): SwingModifier.ComponentNode<Component> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<Component>): Unit = Unit
}

/** A node element of one class that the walk finds unequal where [value] differs. */
private data class Valued(
    val value: Int,
) : SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues: Map<String, Any?> get() = mapOf("value" to value)

    override fun create(): SwingModifier.ComponentNode<Component> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<Component>): Unit = Unit
}

/** A node element the walk finds unequal, which wants a node only while [wanted]. */
private data class Unneeded(
    val wanted: Boolean,
) : SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues: Map<String, Any?> get() = mapOf("wanted" to wanted)

    override fun create(): SwingModifier.ComponentNode<Component> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<Component>): Unit = Unit

    override fun NodeAttachScope.needsNode(): Boolean = wanted
}

/** A node element that is also a layout declaration, which the partition refuses. */
private data object Refused :
    SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>(),
    ParentLayoutElement {
    override val targetType: Class<Component> get() = Component::class.java

    override val key: Any get() = javaClass

    override val additive: Boolean get() = false

    override val inheritable: Boolean get() = false

    override val parentProtocol: ParentProtocol<*> get() = RefusedProtocol

    override fun create(): SwingModifier.ComponentNode<Component> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<Component>): Unit = Unit
}

private data object RefusedProtocol : ParentProtocol<Container> {
    override val hostType: Class<Container> get() = Container::class.java

    override val description: String get() = "refused test parent"

    override fun accepts(parent: Container): Boolean = true
}

private class WriteRecorder(
    private val writes: MutableList<String>,
) : SwingCompositionDiagnostics {
    override fun declaring(
        info: ModifierInfo,
        write: () -> Unit,
    ) {
        writes.add(info.modifier.javaClass.simpleName)
        write()
    }

    override fun restoring(
        info: ModifierInfo,
        restore: () -> Unit,
    ): Unit = restore()
}
