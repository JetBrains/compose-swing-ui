// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.modifier.listener.mouseListener
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.stylePropertyOf
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.Dimension
import java.awt.event.MouseAdapter
import java.awt.event.MouseListener
import java.awt.image.BufferedImage
import javax.swing.AbstractButton
import javax.swing.Icon
import javax.swing.ImageIcon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JLayeredPane
import javax.swing.plaf.ColorUIResource
import javax.swing.plaf.UIResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/**
 * The public builder a custom component declares a Swing property through: every declaration contributes to
 * one slot per property, the last declared contribution is written, and the original the component carried
 * returns once the last contribution leaves.
 *
 * A descriptor states once whether a restore owes the original back and which other properties its setter
 * writes. A write made from outside the slot stands until a declaration changes.
 */
class PropertyTest {
    @ParameterizedTest(name = "resource first: {0}")
    @ValueSource(booleans = [false, true])
    fun aColorThatDiffersOnlyInBeingAUIResourceIsWritten(resourceFirst: Boolean) = runComposeSwingTest {
        var swapped by mutableStateOf(false)
        setContent {
            Label(
                "target",
                modifier =
                    SwingModifier.property(
                        ComponentProperties.background,
                        if (swapped == resourceFirst) Color(1, 2, 3) else ColorUIResource(1, 2, 3),
                    ),
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(resourceFirst, "the first color is written") { background is UIResource }

        swapped = true
        awaitIdle()
        label.assertProperty(!resourceFirst, "the equal color of the other ownership is written") {
            background is UIResource
        }

        swapped = false
        awaitIdle()
        label.assertProperty(resourceFirst, "and written back") { background is UIResource }
    }

    @Test
    fun aSizeDeclarationAndAWidthDeclarationRestoreTheOriginalSizeOnceBothLeave() = runComposeSwingTest {
        var sizeDeclared by mutableStateOf(false)
        var widthDeclared by mutableStateOf(false)
        setContent {
            // A layered pane has no layout manager, so the size written stays where it was put.
            LayeredPane {
                var modifier = SwingModifier.layer(JLayeredPane.DEFAULT_LAYER)
                if (sizeDeclared) modifier = modifier.property(ComponentProperties.size, Dimension(120, 40))
                if (widthDeclared) modifier = modifier.property(ComponentProperties.width, 10)
                Label(text = "child", modifier = modifier)
            }
        }
        val label = onNodeOfType<JLabel>()
        val original = label.fetch<JLabel>().size

        sizeDeclared = true
        awaitIdle()
        label.assertProperty(Dimension(120, 40)) { size }
        widthDeclared = true
        awaitIdle()
        label.assertProperty(10) { width }

        sizeDeclared = false
        awaitIdle()
        widthDeclared = false
        awaitIdle()
        label.assertProperty(original) { size }
    }

    @Test
    fun aStyleAndAModifierContributingOnePropertyShareItsSlotThroughWithdrawalAndRebind() = runComposeSwingTest {
        var styleColor by mutableStateOf<Color?>(Color.RED)
        var modifierColor by mutableStateOf<Color?>(null)
        setContent {
            SwingNode(
                factory = { JLabel("target").apply { background = Color.YELLOW } },
                modifier =
                    (modifierColor?.let { SwingModifier.property(ComponentProperties.background, it) } ?: SwingModifier)
                        .styleable { styleColor?.let { BackgroundStyleProperty.provide(it) } },
            )
        }
        awaitIdle()
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.RED, "the style's color stands alone") { background }

        modifierColor = Color.BLUE
        awaitIdle()
        modifierColor = Color.GREEN
        awaitIdle()
        label.assertProperty(Color.RED, "an earlier modifier contribution never beats the later style") { background }

        styleColor = null
        awaitIdle()
        label.assertProperty(Color.GREEN, "the style's withdrawal shows the modifier's current color") { background }

        styleColor = Color.BLUE
        awaitIdle()
        label.assertProperty(Color.BLUE, "a rebound style contribution stands over the modifier") { background }

        modifierColor = null
        awaitIdle()
        label.assertProperty(Color.BLUE, "the modifier's withdrawal leaves the style's color") { background }

        styleColor = null
        awaitIdle()
        label.assertProperty(Color.YELLOW, "the last withdrawal puts back the color the label carried") { background }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("restorePolicies")
    fun aDescriptorsRestorePolicyDecidesWhatTheLastWithdrawalLeaves(
        case: String,
        descriptor: ComponentPropertyDescriptor<JLabel, String?>,
        expectedAfterWithdrawal: String,
    ) = runComposeSwingTest {
        var declared by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = { JLabel("target").apply { toolTipText = WIDGET_TIP } },
                modifier = if (declared) SwingModifier.property(descriptor, DECLARED_TIP) else SwingModifier,
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(DECLARED_TIP, case) { toolTipText }

        declared = false
        awaitIdle()
        label.assertProperty(expectedAfterWithdrawal, "withdrawing the declaration follows the restore policy") {
            toolTipText
        }
    }

    @Test
    fun aDeclaredPropertyOnlyPolicyOwesBackOnlyItsOwnName() = runComposeSwingTest {
        var declared by mutableStateOf(true)
        setContent {
            SwingNode(
                factory =
                    {
                        JLabel("target").apply {
                            toolTipText = WIDGET_TIP
                            name = "named by the widget"
                        }
                    },
                modifier =
                    if (declared) SwingModifier.property(ToolTipDerivingNameProperty, DECLARED_TIP) else SwingModifier,
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(DECLARED_TIP, "the declared value should reach the widget") { toolTipText }

        declared = false
        // The write derives `name` from the tooltip too, the way a look and feel derives a property of its own from
        // a write. RestorePolicy.DeclaredPropertyOnly holds the departing slot to its own name ("toolTipText") alone,
        // so the restore check the harness runs does not fail even though `name` is left at what the write
        // derived rather than at what it carried before.
        awaitIdle()
        label.assertProperty(WIDGET_TIP, "the declared property is still put back") { toolTipText }
        label.assertProperty(
            "derived from $WIDGET_TIP",
            "a property the policy does not own is left as the write derived it, not restored",
        ) { name }
    }

    @Test
    fun aWriteFromOutsideStandsUntilTheDeclarationChanges() = runComposeSwingTest {
        var text by mutableStateOf("first")
        var declared by mutableStateOf(DECLARED_TIP)
        setContent { Label(text, modifier = SwingModifier.property(NameProperty, declared)) }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(DECLARED_TIP, "the declared value should reach the widget") { name }

        label.fetch().name = "elsewhere"
        text = "second"
        awaitIdle()
        label.assertProperty("elsewhere", "an unchanged declaration does not write over the latest write") { name }

        declared = "changed declaration"
        awaitIdle()
        label.assertProperty("changed declaration", "a changed declaration writes again") { name }
    }

    @ParameterizedTest(name = "element declared last: {0}")
    @ValueSource(booleans = [false, true])
    fun theLastDeclaredContributionOfAPropertyStandsWhateverContributesBefore(elementLast: Boolean) =
        runComposeSwingTest {
            val heard = mutableListOf<Any?>()
            var earlierValue by mutableStateOf("earlier")
            var laterValue by mutableStateOf("later")
            setContent {
                SwingNode(
                    factory = { JLabel("target") },
                    modifier =
                        SwingModifier
                            .propertyChangeListener("name") { heard += it.newValue }
                            .contributing(viaElement = !elementLast, value = earlierValue)
                            .contributing(viaElement = elementLast, value = laterValue),
                )
            }
            val label = onNodeOfType<JLabel>()
            label.assertProperty("later", "the later declaration stands over the earlier one") { name }
            assertEquals(listOf<Any?>("later"), heard, "the kept value reaches the component through one write")

            heard.clear()
            earlierValue = "changed earlier"
            awaitIdle()
            label.assertProperty("later", "changing only the earlier contribution leaves the later one") { name }
            assertEquals(emptyList(), heard, "a kept value is not rewritten")

            laterValue = "changed later"
            awaitIdle()
            label.assertProperty("changed later", "changing the later contribution writes it") { name }
            assertEquals(listOf<Any?>("changed later"), heard)
        }

    @Test
    fun withdrawingTheMiddleContributorKeepsTheLaterCurrentValueAndTheOriginalReturnsWithTheLast() =
        runComposeSwingTest {
            var earlier by mutableStateOf<String?>("a1")
            var middle by mutableStateOf<String?>("w")
            var later by mutableStateOf<String?>("b1")
            setContent {
                SwingNode(
                    factory = { JLabel("target").apply { name = "original" } },
                    modifier =
                        SwingModifier
                            .contributing(viaElement = false, value = earlier)
                            .contributing(viaElement = true, value = middle)
                            .contributing(viaElement = false, value = later),
                )
            }
            val label = onNodeOfType<JLabel>()
            label.assertProperty("b1", "the last of three contributions stands") { name }

            later = "b2"
            awaitIdle()
            middle = null
            awaitIdle()
            label.assertProperty("b2", "the middle withdrawal keeps the later current value") { name }

            earlier = "a2"
            awaitIdle()
            label.assertProperty("b2", "the earlier change leaves the later contribution kept") { name }

            later = null
            awaitIdle()
            label.assertProperty("a2", "the later withdrawal shows the earlier current value") { name }

            earlier = null
            awaitIdle()
            label.assertProperty("original", "the original returns with the last contribution") { name }
        }

    @Test
    fun aReleasedModifierWritesNothingWhenItsContributionsChange() = runComposeSwingTest {
        var earlier by mutableStateOf("a1")
        var middle by mutableStateOf("w1")
        var later by mutableStateOf<String?>("b1")
        var installed by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = { JLabel("target").apply { name = "original" } },
                modifier =
                    if (installed) {
                        SwingModifier
                            .contributing(viaElement = false, value = earlier)
                            .contributing(viaElement = true, value = middle)
                            .contributing(viaElement = false, value = later)
                    } else {
                        SwingModifier
                    },
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("b1") { name }

        middle = "w2"
        awaitIdle()
        label.assertProperty("b1", "a middle change leaves the last declaration kept") { name }

        later = null
        awaitIdle()
        label.assertProperty("w2") { name }

        middle = "w3"
        awaitIdle()
        label.assertProperty("w3", "a change of the last declaration is written") { name }

        installed = false
        awaitIdle()
        label.assertProperty("original") { name }

        earlier = "a2"
        middle = "w4"
        awaitIdle()
        label.assertProperty("original", "a released modifier writes nothing") { name }
    }

    @Test
    fun anEqualListenerStaysRegisteredOnceWhileAnEarlierPropertyChangesOrLeaves() = runComposeSwingTest {
        val listener = object : MouseAdapter() {}
        var declaredName by mutableStateOf("before")
        var includePrefix by mutableStateOf(true)
        setContent {
            val prefix = if (includePrefix) SwingModifier.property(NameProperty, declaredName) else SwingModifier
            SwingNode(
                factory = { RegistrationLabel(listener) },
                modifier = prefix.mouseListener(listener),
            )
        }
        val label = onNodeOfType<RegistrationLabel>()
        label.assertProperty("before") { name }
        label.assertProperty(1) { listenerRegistrations.size }

        declaredName = "after"
        awaitIdle()

        label.assertProperty("after") { name }
        label.assertProperty(1) { listenerRegistrations.size }
        label.assertProperty(1) { mouseListeners.count { it === listener } }

        includePrefix = false
        awaitIdle()

        label.assertProperty(null, "the departed prefix restores the name") { name }
        label.assertProperty(1) { mouseListeners.count { it === listener } }

        includePrefix = true
        awaitIdle()

        label.assertProperty("after") { name }
        label.assertProperty(1) { mouseListeners.count { it === listener } }
    }

    @Test
    fun anElementPutsBackTheOriginalAfterItsOnDetachRuns() = runComposeSwingTest {
        val detached = ArrayList<String?>()
        var declared by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = { JLabel("target").apply { name = "original" } },
                modifier = if (declared) SwingModifier.then(NameElement("declared", detached)) else SwingModifier,
            )
        }
        val label = onNodeOfType<JLabel>()

        declared = true
        awaitIdle()
        label.assertProperty("declared", "the element contributes the property") { name }

        declared = false
        awaitIdle()
        label.assertProperty("original", "the property holds what it held before the element") { name }
        assertEquals(listOf<String?>("declared"), detached, "onDetach runs before the original is put back")
    }

    @Test
    fun aSetterThatThrowsKeepsTheOriginalsOfItsCompanionsForTheRetryAndTheRestore() = runComposeSwingTest {
        val failure = IllegalStateException("The setter failed")
        var failing = true
        val derivingName =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "derivingName",
                read = { it.toolTipText },
                write = { label, value ->
                    label.toolTipText = value
                    label.name = "written by the setter"
                    if (failing) throw failure
                },
                restores = RestorePolicy.DeclaredPropertyOnly,
                alsoOverwrites = listOf(NameProperty),
            )
        val styledProperty = stylePropertyOf(derivingName)
        var declared by mutableStateOf<String?>(null)
        setContent {
            SwingNode(
                factory = {
                    JLabel("target").apply {
                        toolTipText = "own tip"
                        name = "own name"
                    }
                },
                modifier = SwingModifier.styleable { declared?.let { styledProperty.provide(it) } },
            )
        }
        val label = onNodeOfType<JLabel>()

        declared = "first"
        assertSame(failure, assertFailsWith<IllegalStateException> { awaitIdle() })

        failing = false
        declared = "second"
        awaitIdle()
        label.assertProperty("second", "the retry writes the property") { toolTipText }
        label.assertProperty("written by the setter", "the retry writes the companion") { name }

        declared = null
        awaitIdle()
        label.assertProperty("own tip", "the restore puts back the original read before the failure") { toolTipText }
        label.assertProperty("own name", "the restore puts back the companion's original") { name }
    }

    @Test
    fun aRestoreThatThrowsStillRestoresTheCompanionAndALaterDeclarationApplies() = runComposeSwingTest {
        val failure = IllegalStateException("The restore failed")
        val failingName =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "name",
                read = { it.name },
                write = { label, value ->
                    if (value == "own name") throw failure
                    label.name = value
                    label.toolTipText = value
                },
                alsoOverwrites = listOf(TipProperty),
            )
        val styledProperty = stylePropertyOf(failingName)
        var declared by mutableStateOf<String?>(null)
        setContent {
            SwingNode(
                factory = {
                    JLabel("target").apply {
                        name = "own name"
                        toolTipText = "own tip"
                    }
                },
                modifier = SwingModifier.styleable { declared?.let { styledProperty.provide(it) } },
            )
        }
        val label = onNodeOfType<JLabel>()
        declared = "outer"
        awaitIdle()
        label.assertProperty("outer", "the declaration writes the tooltip it overwrites") { toolTipText }

        declared = null
        assertSame(failure, assertFailsWith<IllegalStateException> { awaitIdle() })
        label.assertProperty("own tip", "the companion is restored although the primary threw") { toolTipText }

        declared = "again"
        awaitIdle()
        label.assertProperty("again", "a later declaration still applies") { name }
    }

    @ParameterizedTest
    @CsvSource("false, true", "true, false")
    fun aRolloverIconStandsOverAnEarlierDeclarationOfRolloverEnabledAndRestoresItWithTheIcon(
        enabledLast: Boolean,
        expectedEnabled: Boolean,
    ) = runComposeSwingTest {
        val icon = ImageIcon(BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB))
        var declared by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = { JButton("target").apply { isRolloverEnabled = false } },
                modifier =
                    when {
                        !declared -> SwingModifier
                        enabledLast -> SwingModifier.property(RolloverIcon, icon).property(RolloverEnabled, false)
                        else -> SwingModifier.property(RolloverEnabled, false).property(RolloverIcon, icon)
                    },
            )
        }
        val button = onNodeOfType<JButton>()
        button.assertProperty(icon, "the icon is written") { rolloverIcon }
        button.assertProperty(expectedEnabled, "the declaration made last decides rollover") { isRolloverEnabled }

        declared = false
        awaitIdle()
        button.assertProperty(null, "the icon is put back") { rolloverIcon }
        button.assertProperty(false, "the rollover flag the icon setter wrote is put back") { isRolloverEnabled }
    }

    @ParameterizedTest(name = "opaque in the setter facts: {0}")
    @CsvSource("true, false", "false, true")
    fun aContentFillSetterRestoresTheOpaqueFlagThroughItsListenerOnlyWhereTheDescriptorNamesIt(
        namesOpaque: Boolean,
        expectedOpaque: Boolean,
    ) = runComposeSwingTest {
        val contentAreaFilled =
            ComponentPropertyDescriptor<AbstractButton, Boolean>(
                name = "contentAreaFilled",
                read = { it.isContentAreaFilled },
                write = { button, value -> button.isContentAreaFilled = value },
                alsoOverwrites = if (namesOpaque) listOf(OpaqueProperty) else emptyList(),
            )
        var declared by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = { JButton("target").apply { isOpaque = false } },
                modifier = if (declared) SwingModifier.property(contentAreaFilled, false) else SwingModifier,
            )
        }
        val button = onNodeOfType<JButton>()
        button.assertProperty(false, "the declared fill is written") { isContentAreaFilled }
        button.assertProperty(false, "the fill's listener derives opaque from it") { isOpaque }

        declared = false
        awaitIdle()
        button.assertProperty(true, "the fill is put back") { isContentAreaFilled }
        button.assertProperty(expectedOpaque, "opaque is put back only where the descriptor names it") { isOpaque }
    }

    @ParameterizedTest(name = "the earlier contribution reads its own state: {0}")
    @ValueSource(booleans = [false, true])
    fun aLaterContributionIsWrittenOnceWhateverAnEarlierOneDoesAndTheOriginalOnceWhenTheyLeave(
        readsItsOwnState: Boolean,
    ) = runComposeSwingTest {
        val writes = mutableListOf<String?>()
        val recording =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "name",
                read = { it.name },
                write = { label, value ->
                    writes += value
                    label.name = value
                },
            )
        val source = mutableStateOf<String?>("early")
        var present by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = { JLabel().apply { name = "original" } },
                modifier =
                    if (present) {
                        (
                            if (readsItsOwnState) {
                                SwingModifier.then(ObservedContribution(recording, source))
                            } else {
                                SwingModifier.property(recording, source.value)
                            }
                        ).property(recording, "later")
                    } else {
                        SwingModifier
                    },
            )
        }
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("later") { name }
        assertEquals(listOf<String?>("later"), writes)

        source.value = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("later") { name }
        assertEquals(listOf<String?>("later"), writes)

        present = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("original") { name }
        assertEquals(listOf<String?>("later", "original"), writes)
    }

    companion object {
        @JvmStatic
        fun restorePolicies(): List<Arguments> = listOf(
            Arguments.of("default restoration", tipDescriptor(RestorePolicy.EverythingWritten), WIDGET_TIP),
            Arguments.of("declared property only", tipDescriptor(RestorePolicy.DeclaredPropertyOnly), WIDGET_TIP),
            Arguments.of("no restoration", tipDescriptor(RestorePolicy.None), DECLARED_TIP),
        )
    }
}

private fun tipDescriptor(restores: RestorePolicy): ComponentPropertyDescriptor<JLabel, String?> =
    ComponentPropertyDescriptor(
        name = "toolTipText",
        read = { it.toolTipText },
        write = { label, value -> label.toolTipText = value },
        restores = restores,
    )

private val BackgroundStyleProperty = stylePropertyOf(ComponentProperties.background)

private val NameProperty =
    ComponentPropertyDescriptor<JLabel, String?>(
        name = "name",
        read = { it.name },
        write = { label, value -> label.name = value },
    )

/**
 * Writes the tooltip and, acting as a look and feel that derives a property of its own from a write, derives
 * the component's name from it too.
 */
private val ToolTipDerivingNameProperty =
    ComponentPropertyDescriptor<JLabel, String?>(
        name = "toolTipText",
        read = { it.toolTipText },
        write = { label, value ->
            label.toolTipText = value
            label.name = "derived from $value"
        },
        restores = RestorePolicy.DeclaredPropertyOnly,
    )

private val TipProperty =
    ComponentPropertyDescriptor<JLabel, String?>(
        name = "toolTipText",
        read = { it.toolTipText },
        write = { label, value -> label.toolTipText = value },
    )

private val RolloverEnabled =
    ComponentPropertyDescriptor<AbstractButton, Boolean>(
        name = "rolloverEnabled",
        read = { it.isRolloverEnabled },
        write = { button, value -> button.isRolloverEnabled = value },
    )

/** `AbstractButton.setRolloverIcon` enables rollover itself, so the descriptor names that companion. */
private val RolloverIcon =
    ComponentPropertyDescriptor<AbstractButton, Icon?>(
        name = "rolloverIcon",
        read = { it.rolloverIcon },
        write = { button, value -> button.rolloverIcon = value },
        alsoOverwrites = listOf(RolloverEnabled),
    )

private val OpaqueProperty =
    ComponentPropertyDescriptor<JComponent, Boolean>(
        name = "opaque",
        read = { it.isOpaque },
        write = { component, value -> component.isOpaque = value },
    )

/** What the widget is built carrying, so a restore has something of the widget's own to hand back. */
private const val WIDGET_TIP = "carried by the widget"

private const val DECLARED_TIP = "named by the declaration"

/** Contributes [value] to the name through a plain property modifier or a [NameElement], or nothing for `null`. */
private fun SwingModifier.contributing(
    viaElement: Boolean,
    value: String?,
): SwingModifier = when {
    value == null -> this
    viaElement -> then(NameElement(value))
    else -> property(NameProperty, value)
}

/** A custom node that contributes the component's name through the shared slot, as a library user would write it. */
private class NameElement(
    private val value: String,
    private val detached: MutableList<String?> = ArrayList(),
) : SwingModifier.NodeElement<JLabel, NameElement.Node>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("value" to value)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun create(): Node = Node(detached)

    override fun update(node: Node) {
        node.value = value
    }

    override fun equals(other: Any?): Boolean = other is NameElement && other.value == value

    override fun hashCode(): Int = value.hashCode()

    class Node(
        private val detached: MutableList<String?>,
    ) : SwingModifier.ComponentNode<JLabel>(),
        PropertyModifierNode {
        var value: String = ""

        override fun ComponentPropertyScope.applyProperties() {
            set(NameProperty, value)
        }

        override fun onDetach() {
            detached.add(component.name)
        }
    }
}

private class RegistrationLabel(
    private val tracked: MouseListener,
) : JLabel("listener") {
    val listenerRegistrations = mutableListOf<MouseListener>()

    override fun addMouseListener(listener: MouseListener?) {
        super.addMouseListener(listener)
        if (listener === tracked) listenerRegistrations += tracked
    }
}

private data class ObservedContribution(
    val property: ComponentPropertyDescriptor<JLabel, String?>,
    val source: State<String?>,
) : SwingModifier.NodeElement<JLabel, ObservedContributionNode>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val declaredValues: Map<String, String> get() = mapOf("property" to property.name)

    override fun create(): ObservedContributionNode = ObservedContributionNode(this)

    override fun update(node: ObservedContributionNode) {
        node.element = this
    }
}

private class ObservedContributionNode(
    var element: ObservedContribution,
) : SwingModifier.ComponentNode<JLabel>(),
    PropertyModifierNode {
    override fun ComponentPropertyScope.applyProperties() {
        set(element.property, element.source.value)
    }
}
