// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.test

import io.mockk.every
import io.mockk.mockk
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ModifierInfo
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.runSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Color
import java.awt.Component
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JTree
import javax.swing.ListCellRenderer
import javax.swing.border.Border
import javax.swing.border.LineBorder
import javax.swing.tree.TreeCellRenderer
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * What [ModifierRestoreCheck] holds a released property slot to, driven through its own calls rather than through
 * a composition. The library's own tests cover that a real composition reaches it.
 */
class ModifierRestoreCheckTest {
    private val reported = mutableListOf<Throwable>()
    private val check = ModifierRestoreCheck(reported::add)

    private fun declareName(
        label: JLabel,
        value: String,
        info: ModifierInfo = restoreCheckInfo(label),
    ): ModifierInfo {
        check.declaringProperty(info, nameProperty) { label.name = value }
        return info
    }

    @Test
    fun aPropertyLeftWhereTheReleasedSlotWroteItIsReported() = runSwingTest {
        val label = JLabel("target")
        val info = declareName(label, "written")
        check.restoringProperty(info, nameProperty, null, label::getName) { }
        check.afterModifierUpdate(label)

        val failure = assertNotNull(reported.singleOrNull(), "one released slot leaving one property wrong")
        assertContains(failure.message.orEmpty(), "name: found <null>, left <written>")
    }

    @Test
    fun aPropertyPutBackWhereTheSlotFoundItIsNotReported() = runSwingTest {
        val label = JLabel("target")
        val info = declareName(label, "written")
        check.restoringProperty(info, nameProperty, null, label::getName) { label.name = null }
        check.afterModifierUpdate(label)

        assertEquals(emptyList(), reported, "a restore that put the original back owes nothing")
    }

    @Test
    fun theReportNamesTheElementThatReleasedTheSlot() = runSwingTest {
        val label = JLabel("target")
        val info = restoreCheckInfo(label, NamedElement)
        declareName(label, "written", info)
        check.restoringProperty(info, nameProperty, null, label::getName) {
            every { info.modifier } returns PlainElement
        }
        check.afterModifierUpdate(label)

        assertContains(reported.single().message.orEmpty(), "the departing tooltip declaration leaves a")
    }

    @Test
    fun aPlainElementIsNamedByItsClass() = runSwingTest {
        val label = JLabel("target")
        val info = restoreCheckInfo(label, PlainElement)
        declareName(label, "written", info)
        check.restoringProperty(info, nameProperty, null, label::getName) { }
        check.afterModifierUpdate(label)

        assertContains(reported.single().message.orEmpty(), "the departing PlainElement declaration leaves a")
    }

    @Test
    fun aWriteTheRestoreRanThroughADiagnosticActionStands() = runSwingTest {
        val label = JLabel("target")
        val info = declareName(label, "written")
        check.restoringProperty(info, nameProperty, null, label::getName) {
            label.name = null
            check.declaring(restoreCheckInfo(label)) { label.name = "listener" }
        }
        check.afterModifierUpdate(label)

        assertEquals(emptyList(), reported, "a listener that wrote through a diagnostic action wins")
        assertEquals("listener", label.name)
    }

    @Test
    fun aDiagnosticActionThatChangedNothingDoesNotExcuseALeftover() = runSwingTest {
        val label = JLabel("target")
        val info = declareName(label, "written")
        check.restoringProperty(info, nameProperty, null, label::getName) {
            check.declaring(restoreCheckInfo(label)) { }
        }
        check.afterModifierUpdate(label)

        assertContains(reported.single().message.orEmpty(), "name: found <null>, left <written>")
    }

    @Test
    fun aNestedReleaseIsHeldToItsOwnFoundValue() = runSwingTest {
        val label = JLabel("target")
        val name = declareName(label, "written")
        val enabled = restoreCheckInfo(label)
        check.declaringProperty(enabled, enabledProperty) { label.isEnabled = false }
        check.restoringProperty(name, nameProperty, null, label::getName) {
            label.name = null
            check.restoringProperty(enabled, enabledProperty, true, label::isEnabled) { }
        }
        check.afterModifierUpdate(label)

        assertContains(reported.single().message.orEmpty(), "enabled: found <true>, left <false>")
    }

    @Test
    fun aNestedReleaseDoesNotHideALeftoverOfTheOuterOne() = runSwingTest {
        val label = JLabel("target")
        val name = declareName(label, "written")
        val enabled = restoreCheckInfo(label)
        check.declaringProperty(enabled, enabledProperty) { label.isEnabled = false }
        check.restoringProperty(name, nameProperty, null, label::getName) {
            check.restoringProperty(enabled, enabledProperty, true, label::isEnabled) { label.isEnabled = true }
        }
        check.afterModifierUpdate(label)

        assertContains(reported.single().message.orEmpty(), "name: found <null>, left <written>")
    }

    @Test
    fun aSlotDeclaresThePropertyItNamesEvenWhereItsWriteMovedNothing() = runSwingTest {
        val label = JLabel("target")
        val leaving = declareName(label, "written")
        // A slot is one descriptor's, so the kept slot is another descriptor naming the same property.
        check.declaringProperty(restoreCheckInfo(label), otherNameProperty) { label.name = "written" }
        check.restoringProperty(leaving, nameProperty, null, label::getName) { }
        check.afterModifierUpdate(label)

        assertEquals(emptyList(), reported, "the kept slot still declares name, so the leaving one does not owe it")
    }

    @Test
    fun aNodeDeclaringOnlyItsOwnPropertyIsNotHeldToWhatItsWriteDerived() = runSwingTest {
        val label = JLabel("target")
        val node = restoreCheckInfo(label, DeclaredOnlyElement)
        check.declaring(node) {
            label.name = "written"
            label.isEnabled = false
        }
        check.restoring(node) { }
        check.afterModifierUpdate(label)

        val failure = assertNotNull(reported.singleOrNull(), "the declared property is still held")
        assertContains(failure.message.orEmpty(), "name: found <null>, left <written>")
        assertTrue("enabled" !in failure.message.orEmpty(), "a derived property is not owed: $failure")
    }

    @Test
    fun aNodeUndertakingEverythingWrittenIsHeldToWhatItsWriteDerived() = runSwingTest {
        val label = JLabel("target")
        val node = restoreCheckInfo(label, NamedElement)
        check.declaring(node) {
            label.name = "written"
            label.isEnabled = false
        }
        check.restoring(node) { }
        check.afterModifierUpdate(label)

        val failure = assertNotNull(reported.singleOrNull(), "one departing declaration, one report")
        assertContains(failure.message.orEmpty(), "name: found <null>, left <written>")
        assertContains(failure.message.orEmpty(), "enabled: found <true>, left <false>")
    }

    @Test
    fun aNodeUndertakingNothingIsHeldToNothing() = runSwingTest {
        val label = JLabel("target")
        val node = restoreCheckInfo(label, UndertakingNothingElement)
        check.declaring(node) { label.name = "written" }
        check.restoring(node) { }
        check.afterModifierUpdate(label)

        assertEquals(emptyList(), reported, "a declaration with restores = None owes nothing")
    }

    @Test
    fun aReadThatThrowsIsReportedOnceAndTheRestoreStillRuns() = runSwingTest {
        val label = ThrowingLabel()
        val info = declareName(label, "written")
        label.throwing = true
        var restored = false
        check.restoringProperty(info, nameProperty, null, label::getName) { restored = true }
        check.afterModifierUpdate(label)

        val report = assertNotNull(reported.singleOrNull(), "one release, one report: $reported")
        assertContains(report.message.orEmpty(), "to see what its declarations write threw")
        assertEquals("the caller's own read threw", report.cause?.message)
        assertTrue(restored)
    }

    @Test
    fun aRestoreThatThrowsPropagatesAndLeavesTheComponentCheckedAfresh() = runSwingTest {
        val label = JLabel("target")
        val failure = IllegalStateException("the setter threw")
        val info = declareName(label, "written")
        val thrown =
            assertFailsWith<IllegalStateException> {
                check.restoringProperty(info, nameProperty, null, label::getName) { throw failure }
            }
        check.afterModifierUpdate(label)
        assertSame(failure, thrown)
        assertEquals(emptyList(), reported, "a setter failure is the caller's to surface, not a leftover")

        check.restoringProperty(info, nameProperty, null, label::getName) { }
        check.afterModifierUpdate(label)

        assertContains(reported.single().message.orEmpty(), "name: found <null>, left <written>")
    }

    @Test
    fun aDiagnosticActionOutsideARestoreJustRuns() = runSwingTest {
        val label = JLabel("target")
        var ran = false
        check.declaring(restoreCheckInfo(label)) { ran = true }
        check.restoring(restoreCheckInfo(label)) { label.name = "restored" }
        check.afterModifierUpdate(label)

        assertTrue(ran)
        assertEquals("restored", label.name)
        assertEquals(emptyList(), reported)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("wrappedRenderers")
    fun aRendererReadThroughAWrapperMatchesWhatTheSlotFound(renderer: WrappedRenderer<*, *>) = runSwingTest {
        renderer.declareAndRestore(check)

        assertEquals(emptyList(), reported, "a wrapper never answers the original instance itself")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("wrappedRenderers")
    fun aRendererRestoredWithNoWriteSeenIsComparedTheSameWay(renderer: WrappedRenderer<*, *>) = runSwingTest {
        renderer.restoreUnseen(check)

        assertEquals(emptyList(), reported, "a wrapper never answers the original instance itself")
    }

    @Test
    fun aRendererLeftOfAnotherClassIsReported() = runSwingTest {
        val combo = JComboBox<Any?>()
        val original = rendererUnlessDisabled(combo)
        val info = restoreCheckInfo(combo)
        check.declaringProperty(info, disabledComboRendererProperty) { combo.isEnabled = false }
        check.restoringProperty(info, disabledComboRendererProperty, original, { rendererUnlessDisabled(combo) }) { }
        check.afterModifierUpdate(combo)

        assertContains(reported.single().message.orEmpty(), "  listItemRenderer: found <")
    }

    @Test
    fun aBorderLeftOfTheOriginalsClassIsReported() = runSwingTest {
        val label = JLabel("target")
        val original = LineBorder(Color.RED)
        label.border = original
        val info = restoreCheckInfo(label)
        check.declaringProperty(info, labelBorderProperty) { label.border = LineBorder(Color.BLUE) }
        check.restoringProperty(info, labelBorderProperty, original, label::getBorder) { }
        check.afterModifierUpdate(label)

        assertContains(reported.single().message.orEmpty(), "  labelBorder: found <")
    }

    private companion object {
        @JvmStatic
        fun wrappedRenderers(): List<WrappedRenderer<*, *>> = listOf(
            WrappedRenderer(
                "JComboBox renderer",
                { JComboBox<Any?>() },
                ComponentPropertyDescriptor<JComboBox<Any?>, ListCellRenderer<in Any?>?>(
                    "renderer",
                    read = ::comboRendererThroughAWrapper,
                    write = { combo, renderer -> combo.renderer = renderer },
                ),
                ::comboRendererThroughAWrapper,
            ),
            WrappedRenderer(
                "JList cellRenderer",
                { JList<Any?>() },
                ComponentPropertyDescriptor<JList<Any?>, ListCellRenderer<in Any?>?>(
                    "cellRenderer",
                    read = ::listRendererThroughAWrapper,
                    write = { list, renderer -> list.cellRenderer = renderer },
                ),
                ::listRendererThroughAWrapper,
            ),
            WrappedRenderer(
                "JTree cellRenderer",
                ::JTree,
                ComponentPropertyDescriptor<JTree, TreeCellRenderer?>(
                    "cellRenderer",
                    read = ::treeRendererThroughAWrapper,
                    write = { tree, renderer -> tree.cellRenderer = renderer },
                ),
                ::treeRendererThroughAWrapper,
            ),
        )
    }
}

/**
 * A component whose renderer reads back as a fresh wrapper around the one it holds, as a decorating widget's does:
 * it never answers the instance it was given, so a restore cannot be told from its result by identity.
 */
class WrappedRenderer<C : Component, V>(
    private val name: String,
    private val create: () -> C,
    private val descriptor: ComponentPropertyDescriptor<C, V>,
    private val read: (C) -> V,
) {
    /** Declares the renderer and restores it; the component's renderer never changes, only its wrapper does. */
    internal fun declareAndRestore(check: ModifierRestoreCheck) {
        val component = create()
        val original = read(component)
        val info = restoreCheckInfo(component)
        check.declaringProperty(info, descriptor) { }
        check.restoringProperty(info, descriptor, original, { read(component) }) { }
        check.afterModifierUpdate(component)
    }

    /** Restores the renderer on a component whose declaring write the check never saw. */
    internal fun restoreUnseen(check: ModifierRestoreCheck) {
        val component = create()
        check.restoringProperty(restoreCheckInfo(component), descriptor, read(component), { read(component) }) { }
        check.afterModifierUpdate(component)
    }

    override fun toString(): String = name
}

private fun comboRendererThroughAWrapper(combo: JComboBox<Any?>): ListCellRenderer<in Any?>? =
    combo.renderer?.let(::delegatingListRenderer)

private fun listRendererThroughAWrapper(list: JList<Any?>): ListCellRenderer<in Any?>? =
    list.cellRenderer?.let(::delegatingListRenderer)

private fun treeRendererThroughAWrapper(owner: JTree): TreeCellRenderer? = owner.cellRenderer?.let { wrapped ->
    TreeCellRenderer { tree, value, selected, expanded, leaf, row, hasFocus ->
        wrapped.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row, hasFocus)
    }
}

/** A wrapper around [renderer]; every wrapper is of one class. */
private fun delegatingListRenderer(renderer: ListCellRenderer<in Any?>): ListCellRenderer<in Any?> =
    ListCellRenderer { list, value, index, isSelected, cellHasFocus ->
        renderer.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
    }

private val labelBorderProperty =
    ComponentPropertyDescriptor<JLabel, Border?>(
        "labelBorder",
        read = { it.border },
        write = { label, border -> label.border = border },
    )

/** A combo box's renderer, read through a wrapper of another class once the combo box is disabled. */
private fun rendererUnlessDisabled(combo: JComboBox<Any?>): ListCellRenderer<in Any?>? =
    if (combo.isEnabled) combo.renderer else combo.renderer?.let(::delegatingListRenderer)

private val disabledComboRendererProperty =
    ComponentPropertyDescriptor<JComboBox<Any?>, ListCellRenderer<in Any?>?>(
        "listItemRenderer",
        read = ::rendererUnlessDisabled,
        write = { combo, renderer -> combo.renderer = renderer },
    )

private val nameProperty =
    ComponentPropertyDescriptor<JLabel, String?>(
        "name",
        read = { it.name },
        write = { label, name -> label.name = name },
    )

private val otherNameProperty =
    ComponentPropertyDescriptor<JLabel, String?>(
        "name",
        read = { it.name },
        write = { label, name -> label.name = name },
    )

internal val enabledProperty =
    ComponentPropertyDescriptor<JLabel, Boolean>(
        "enabled",
        read = { it.isEnabled },
        write = { label, enabled -> label.isEnabled = enabled },
    )

internal fun restoreCheckInfo(
    component: Component,
    modifier: SwingModifier.Element = PlainElement,
): ModifierInfo {
    val info = mockk<ModifierInfo>()
    every { info.component } returns component
    every { info.modifier } returns modifier
    return info
}

private object PlainElement : SwingModifier.Element

private open class RestoringElement(
    private val policy: RestorePolicy,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val restores: RestorePolicy get() = policy
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val name: String get() = "name"

    override fun create(): SwingModifier.ComponentNode<JLabel> = object : SwingModifier.ComponentNode<JLabel>() {}

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

private val DeclaredOnlyElement = RestoringElement(RestorePolicy.DeclaredPropertyOnly)

private val UndertakingNothingElement = RestoringElement(RestorePolicy.None)

private object NamedElement : SwingModifier.Element, SwingModifier.InspectableElement {
    override val name: String get() = "tooltip"
}

/** A label whose own accessor throws, representing the caller code a watched read runs. */
private class ThrowingLabel : JLabel("target") {
    var throwing: Boolean = false

    override fun getText(): String = if (throwing) error("the caller's own read threw") else super.getText()
}
