// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.style.TextStyleScope
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.api.Nested
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.ToolTipManager
import javax.swing.border.Border
import javax.swing.border.EmptyBorder
import javax.swing.plaf.BorderUIResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class StylePropertyRestoreTest {
    @Nested
    inner class OverlappingProperties {
        @Test
        fun aStylePropertyRestoresEverythingItsSetterWroteOnRemoval() = runComposeSwingTest {
            val fixture = AdditionalCaptureFixture()
            setContent { fixture.Content() }

            onNodeOfType<StyleProbe>()
                .assertProperty("initial") { first }
                .assertProperty("initial") { second }
                .assertProperty("initial") { third }
                .assertProperty("original fourth") { fourth }

            fixture.value = "changed"
            awaitIdle()

            onNodeOfType<StyleProbe>()
                .assertProperty("changed") { first }
                .assertProperty("changed") { second }
                .assertProperty("changed") { third }
                .assertProperty("original fourth") { fourth }

            fixture.styled = false
            awaitIdle()

            onNodeOfType<StyleProbe>()
                .assertProperty("original first") { first }
                .assertProperty("original second") { second }
                .assertProperty("original third") { third }
                .assertProperty("original fourth") { fourth }
        }

        @Test
        fun aReplacedStylePropertyRestoresItsRemainingCapturesOnRemoval() = runComposeSwingTest {
            val thirdDescriptor =
                ComponentPropertyDescriptor<StyleProbe, String?>(
                    "third",
                    { it.third },
                    { probe, value -> probe.third = value },
                )
            val fourthDescriptor =
                ComponentPropertyDescriptor<StyleProbe, String?>(
                    "fourth",
                    { it.fourth },
                    { probe, value -> probe.fourth = value },
                )
            val property =
                stylePropertyOf(
                    ComponentPropertyDescriptor<StyleProbe, String?>(
                        "first",
                        { it.first },
                        { probe, value ->
                            probe.first = value
                            probe.second = value
                            when (value) {
                                "initial" -> probe.third = value
                                "replacement" -> probe.fourth = value
                            }
                        },
                        alsoOverwrites = listOf(SecondDescriptor, thirdDescriptor, fourthDescriptor),
                    ),
                )
            var value by mutableStateOf("initial")
            var styled by mutableStateOf(true)
            setContent {
                SwingNode(
                    factory = {
                        StyleProbe().apply {
                            first = "original first"
                            second = "original second"
                            third = "original third"
                            fourth = "original fourth"
                        }
                    },
                    modifier =
                        if (styled) {
                            SwingModifier.styleable(PlainProbe) { property.provide(value) }
                        } else {
                            SwingModifier
                        },
                )
            }
            value = "replacement"
            awaitIdle()

            styled = false
            awaitIdle()

            onNodeOfType<StyleProbe>()
                .assertProperty("original first") { first }
                .assertProperty("original second") { second }
                .assertProperty("original third") { third }
                .assertProperty("original fourth") { fourth }
        }

        @Test
        fun releasingAnAdditionalCaptureKeepsTheEarlierStyleAboveTheModifier() = runComposeSwingTest {
            val replacement = stylePropertyOf(FirstDescriptor)
            var replaced by mutableStateOf(false)
            setContent {
                SwingNode(
                    factory = { StyleProbe() },
                    modifier =
                        SwingModifier
                            .property(SecondDescriptor, "modifier")
                            .styleable(PlainProbe) {
                                ProbeSecond.provide("style")
                                if (replaced) replacement.provide("replacement") else FirstAndSecond.provide("initial")
                            },
                )
            }
            onNodeOfType<StyleProbe>().assertProperty("initial") { second }

            replaced = true
            awaitIdle()

            onNodeOfType<StyleProbe>().apply {
                assertProperty("style") { second }
                assertProperty("replacement") { first }
            }
        }

        @Test
        fun aToolTipStyleSharesItsOriginalWithAModifierWritingToolTipText() = runComposeSwingTest {
            val writer =
                ComponentPropertyDescriptor<JLabel, String?>(
                    "name",
                    { it.name },
                    { label, value ->
                        label.name = value
                        label.toolTipText = "modifier"
                    },
                    alsoOverwrites = listOf(ComponentProperties.toolTipText),
                )
            var modifierOn by mutableStateOf(true)
            var styleOn by mutableStateOf(true)
            setContent {
                val base =
                    if (modifierOn) {
                        SwingModifier.property(writer, "x")
                    } else {
                        SwingModifier
                    }
                Label(
                    "",
                    modifier = base.styleable(TestNodeKind) { if (styleOn) toolTip("style") },
                )
            }
            onNodeOfType<JLabel>().assertProperty("style") { toolTipText }

            onNodeOfType<JLabel>().fetch().toolTipText = "outside"
            awaitIdle()
            onNodeOfType<JLabel>().assertProperty("outside", "an outside write stands") { toolTipText }

            modifierOn = false
            awaitIdle()
            onNodeOfType<JLabel>().assertProperty("style") { toolTipText }
            styleOn = false
            awaitIdle()

            onNodeOfType<JLabel>().assertProperty(null) { toolTipText }
        }

        @Test
        fun aDepartingCustomBorderReassertsTheRetainedDescriptor() = runComposeSwingTest {
            var enabled by mutableStateOf(true)
            val descriptor =
                ComponentPropertyDescriptor<JComponent, Border?>(
                    "border",
                    { it.border },
                    { component, value -> component.border = value },
                )
            val property = stylePropertyOf(descriptor)
            val customProperty =
                stylePropertyOf { value: Border ->
                    checkNotNull(
                        SwingModifier
                            .property(descriptor, value)
                            .foldIn<SwingModifier.Element?>(null) { _, element -> element },
                    )
                }
            val retained = EmptyBorder(1, 2, 3, 4)
            val custom = EmptyBorder(5, 6, 7, 8)
            setContent {
                Label(
                    "",
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            property.provide(retained)
                            if (enabled) customProperty.provide(custom)
                        },
                )
            }
            onNodeOfType<JLabel>().assertProperty(custom) { border }

            enabled = false
            awaitIdle()

            onNodeOfType<JLabel>().assertProperty(retained) { border }
        }

        @Test
        fun aBorderBeneathALaterOverlappingWriterReturnsWhenItLeaves() = runComposeSwingTest {
            val original = EmptyBorder(1, 1, 1, 1)
            val declared = EmptyBorder(2, 2, 2, 2)
            val overwritten = EmptyBorder(3, 3, 3, 3)
            val external = BorderUIResource.EmptyBorderUIResource(4, 4, 4, 4)
            val nameDescriptor =
                ComponentPropertyDescriptor<JLabel, String?>(
                    "name",
                    { it.name },
                    { label, value ->
                        label.name = value
                        if (value != null) label.border = overwritten
                    },
                    alsoOverwrites = listOf(BorderDescriptor),
                )
            val overwrite = SwingModifier.property(nameDescriptor, "styled")
            var hasBorder by mutableStateOf(true)
            var hasOverwrite by mutableStateOf(true)
            setContent {
                SwingNode(
                    factory = { JLabel().apply { border = original } },
                    modifier =
                        SwingModifier.styleable(TestNodeKind) { if (hasBorder) border(declared) } then
                            if (hasOverwrite) overwrite else SwingModifier,
                )
            }
            val label = onNodeOfType<JLabel>()
            label.assertProperty(overwritten) { border }

            label.fetch().border = external
            awaitIdle()
            label.assertProperty(external, "an outside write stands") { border }

            hasOverwrite = false
            awaitIdle()
            label.assertProperty(declared) { border }

            hasBorder = false
            awaitIdle()
            label.assertProperty(original) { border }
            label.fetch().border = external
            label.assertProperty(external) { border }
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(DepartingStyle::class)
        fun departingDescriptorAndCustomPropertyRestoreTheOriginal(removal: DepartingStyle) = runComposeSwingTest {
            val events = ArrayList<String>()
            val customProperty = stylePropertyOf { value: String -> LifecycleElement(value, events) }
            var style by
                mutableStateOf<SwingStyle<ProbeScope>?>(
                    SwingStyle {
                        LabelText.provide("descriptor")
                        customProperty.provide("custom")
                    },
                )
            setContent {
                SwingNode(
                    factory = { JLabel("own text").apply { toolTipText = "original" } },
                    modifier = style?.let { SwingModifier.styleable(PlainProbe, it) } ?: SwingModifier,
                )
            }
            onNodeOfType<JLabel>()
                .assertProperty("descriptor") { text }
                .assertProperty("custom") { toolTipText }

            style = removal.after
            awaitIdle()

            onNodeOfType<JLabel>()
                .assertProperty("own text") { text }
                .assertProperty("original") { toolTipText }
        }
    }

    @Test
    fun aDepartingCustomElementKeepsLaterDescriptorsInOrder() = runComposeSwingTest {
        var enabled by mutableStateOf(true)
        val customFirst =
            stylePropertyOf { value: String ->
                checkNotNull(
                    SwingModifier
                        .property(FirstDescriptor, value)
                        .foldIn<SwingModifier.Element?>(null) { _, element -> element },
                )
            }
        setContent {
            SwingNode(
                factory = { StyleProbe() },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        FirstAndSecond.provide("both")
                        ProbeSecond.provide("second")
                        if (enabled) customFirst.provide("custom")
                    },
            )
        }
        onNodeOfType<StyleProbe>().assertProperty("custom") { first }

        enabled = false
        awaitIdle()

        onNodeOfType<StyleProbe>().apply {
            assertProperty("both") { first }
            assertProperty("second") { second }
        }
    }

    @ParameterizedTest(name = "custom value declared last: {0}")
    @ValueSource(booleans = [true, false])
    fun anElementBackedValueOfOneSlotWinsOverADescriptorValueAndFollowsItsChanges(customLast: Boolean) =
        runComposeSwingTest {
            var text by mutableStateOf("first")
            val custom =
                stylePropertyOf { value: String ->
                    checkNotNull(
                        SwingModifier
                            .property(LabelTextDescriptor, value)
                            .foldIn(null) { _, element -> element },
                    )
                }
            setContent {
                Label(
                    "",
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            if (customLast) LabelText.provide(text)
                            custom.provide("custom $text")
                            if (!customLast) LabelText.provide(text)
                        },
                )
            }
            // A style writes its descriptor-backed properties before its custom elements (component-styles.md:340).
            val expected = { changed: String -> "custom $changed" }
            onNodeOfType<JLabel>().assertProperty(expected("first")) { this.text }

            text = "second"
            awaitIdle()

            onNodeOfType<JLabel>().assertProperty(expected("second")) { this.text }
        }

    /** A setter may announce a change even when reasserting an equal value. */
    @ParameterizedTest
    @EnumSource(NotifyingDeclaration::class)
    fun aSetterAnnouncingItsChangeIsWrittenOnceAndAnOutsideWriteStands(declaration: NotifyingDeclaration) =
        runComposeSwingTest {
            var value by mutableStateOf("declared")
            var recompositions by mutableIntStateOf(0)
            setContent {
                readPass(recompositions)
                SwingNode(factory = { AlwaysNotifyingComponent() }, modifier = declaration.modifier(value))
            }
            onNodeOfType<AlwaysNotifyingComponent>().apply {
                assertProperty("declared") { this.value }
                assertProperty(1) { writes }
            }

            recompositions++
            awaitIdle()
            onNodeOfType<AlwaysNotifyingComponent>().assertProperty(1, "an equal declaration is not written") { writes }

            value = "changed"
            awaitIdle()
            onNodeOfType<AlwaysNotifyingComponent>().apply {
                assertProperty("changed") { this.value }
                assertProperty(2) { writes }
            }

            onNodeOfType<AlwaysNotifyingComponent>().fetch().value = "external"
            awaitIdle()

            onNodeOfType<AlwaysNotifyingComponent>().apply {
                assertProperty("external", "an outside write stands") { this.value }
                assertProperty(3) { writes }
            }
        }

    @Test
    fun anElementBackedPropertyAttachesStaysWhileEqualAndRestoresThroughItsElement() = runComposeSwingTest {
        val events = ArrayList<String>()
        val tipProperty = stylePropertyOf { value: String -> LifecycleElement(value, events) }
        var tip: String? by mutableStateOf("styled")
        var text by mutableStateOf("first")
        var pass by mutableIntStateOf(0)
        val style =
            SwingStyle<ProbeScope> {
                tip?.let { tipProperty.provide(it) }
                LabelText.provide(text)
            }
        setContent {
            readPass(pass)
            SwingNode(
                factory = { JLabel().apply { toolTipText = "own tip" } },
                modifier = SwingModifier.styleable(PlainProbe, style),
            )
        }
        assertEquals(listOf("attach", "update styled"), events)
        onNodeOfType<JLabel>().assertProperty("styled") { toolTipText }
        events.clear()

        pass++
        awaitIdle()
        assertEquals(emptyList(), events, "a pass declaring the same style runs nothing")

        text = "second"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("second") { this.text }
        assertEquals(emptyList(), events, "a descriptor write leaves an equal custom element alone")

        tip = null
        awaitIdle()
        assertEquals(listOf("detach"), events)
        onNodeOfType<JLabel>().assertProperty("own tip", "the element restores what it captured") { toolTipText }
    }

    @Test
    fun aStyleAndAnInheritedLocalAreWrittenOnAttachAndFollowChanges() = runComposeSwingTest {
        var text: String? by mutableStateOf("styled")
        var color by mutableStateOf(Color.RED)
        setContent {
            Panel(modifier = SwingModifier.styleable(PlainProbeContainer) { InheritedForeground.provide(color) }) {
                Label(
                    "own text",
                    modifier = SwingModifier.styleable(PlainProbe) { text?.let { LabelText.provide(it) } },
                )
            }
        }
        onNodeOfType<JLabel>().apply {
            assertProperty("styled") { this.text }
            assertProperty(Color.RED, "the label inherits the container's local") { foreground }
        }

        color = Color.BLUE
        text = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().apply {
            assertProperty("changed") { this.text }
            assertProperty(Color.BLUE) { foreground }
        }
    }

    @Test
    fun aPropertyThatLeavesTheStyleGetsBackTheComponentsOwnValue() = runComposeSwingTest {
        var text: String? by mutableStateOf("styled")
        var tip: String? by mutableStateOf("styled")
        var color by mutableStateOf(Color.RED)
        setContent {
            Panel(modifier = SwingModifier.styleable(PlainProbeContainer) { InheritedForeground.provide(color) }) {
                Label(
                    "own text",
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            text?.let { LabelText.provide(it) }
                            tip?.let { LabelToolTip.provide(it) }
                        },
                )
            }
        }

        onNodeOfType<JLabel>().apply {
            assertProperty("styled") { this.text }
            assertProperty(Color.RED) { foreground }
        }
        color = Color.BLUE
        text = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().apply {
            assertProperty("changed") { this.text }
            assertProperty(Color.BLUE) { foreground }
        }

        text = null
        tip = null
        awaitIdle()

        onNodeOfType<JLabel>()
            .assertProperty("own text") { this.text }
            .assertProperty(null) { toolTipText }
            .assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun aStyleLeavingTheModifierRestoresEveryPropertyItWrote() = runComposeSwingTest {
        val ownForeground = JLabel().foreground
        var styled by mutableStateOf(true)
        var text by mutableStateOf("styled")
        var color by mutableStateOf(Color.RED)
        setContent {
            Panel(modifier = SwingModifier.styleable(PlainProbeContainer) { InheritedForeground.provide(color) }) {
                SwingNode(
                    factory = { JLabel("own text") },
                    modifier =
                        if (styled) {
                            SwingModifier.styleable(PlainProbe) {
                                LabelText.provide(text)
                                LabelToolTip.provide("styled")
                            }
                        } else {
                            SwingModifier
                        },
                )
            }
        }

        onNodeOfType<JLabel>().apply {
            assertProperty("styled") { this.text }
            assertProperty(Color.RED) { foreground }
        }
        color = Color.BLUE
        text = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().apply {
            assertProperty("changed") { this.text }
            assertProperty(Color.BLUE) { foreground }
        }

        styled = false
        awaitIdle()

        onNodeOfType<JLabel>()
            .assertProperty("own text") { this.text }
            .assertProperty(null) { toolTipText }
            .assertProperty(ownForeground) { foreground }
    }

    @Test
    fun aComponentLeavingTheCompositionRestoresEveryPropertyItsStyleWrote() = runComposeSwingTest {
        var shown by mutableStateOf(true)
        setContent {
            if (shown) {
                Label(
                    "own text",
                    modifier = SwingModifier.styleable(PlainProbe) { LabelText.provide("styled") },
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()

        shown = false
        awaitIdle()

        assertEquals("own text", label.text)
    }

    @Test
    fun aPropertyReacquiredAfterItsRestoreCapturesTheCurrentOriginal() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = { JLabel("own text") },
                modifier =
                    if (styled) SwingModifier.styleable(PlainProbe) { LabelText.provide("styled") } else SwingModifier,
            )
        }
        onNodeOfType<JLabel>().assertProperty("styled") { text }
        styled = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("own text") { text }

        onNodeOfType<JLabel>().fetch().text = "changed outside"
        styled = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("styled") { text }
        styled = false
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("changed outside", "the slot captured a fresh original") { text }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("putBacks")
    fun aPropertyLeavingPutsBackTheModifiersDeclarationOfThatProperty(
        declare: (on: () -> Boolean) -> SwingModifier,
        expectedWhileOn: String,
        expectedAfter: String,
    ) = runComposeSwingTest {
        var on by mutableStateOf(true)
        setContent { SwingNode(factory = { StyleProbe("probe") }, modifier = declare { on }) }
        onProbe("probe").assertProperty(expectedWhileOn) { second }

        on = false
        awaitIdle()

        onProbe("probe")
            .assertProperty(PROBE_OWN_VALUE) { first }
            .assertProperty(expectedAfter) { second }
    }

    @ParameterizedTest(name = "{0}, {1}")
    @MethodSource("customPropertyOverlaps")
    fun customPropertiesShareModifierAndStyleBaseline(
        property: OverlapProperty,
        order: RemovalOrder,
    ) = runComposeSwingTest {
        assertCustomPropertyBaseline(property, order)
    }

    @Test
    fun aDepartingStyleLeavesIndependentlyWrittenValuesAloneAlongsideALaterModifier() =
        assertDepartureLeavesWrittenValuesAlone(inStyle = false)

    @Test
    fun aDepartureLeavesIndependentlyWrittenValuesAloneInsideALaterStyle() =
        assertDepartureLeavesWrittenValuesAlone(inStyle = true)

    private fun assertDepartureLeavesWrittenValuesAlone(inStyle: Boolean) = runComposeSwingTest {
        var present by mutableStateOf(true)
        val later = LabelContribution(LabelNameDescriptor to "declared", ComponentProperties.toolTipText to "listed")
        val styled = stylePropertyOf<Unit> { later }
        setContent {
            val earlier = if (present) SwingModifier.property(LabelTextDescriptor, "earlier") else SwingModifier
            SwingNode(
                factory = { JLabel() },
                modifier = if (inStyle) earlier.styleable { styled.provide(Unit) } else earlier then later,
            )
        }
        val labelNode = onNodeOfType<JLabel>()
        val label = labelNode.fetch()
        label.name = "external name"
        label.toolTipText = "external tip"
        val writes = mutableListOf<String>()
        label.addPropertyChangeListener("name") { writes += "name ${it.newValue}" }
        label.addPropertyChangeListener("ToolTipText") { writes += "tooltip ${it.newValue}" }
        labelNode.assertProperty("earlier") { text }

        present = false
        awaitIdle()
        labelNode.assertProperty("") { text }
        labelNode.assertProperty("external name") { name }
        labelNode.assertProperty("external tip") { toolTipText }
        assertEquals(emptyList(), writes)
    }

    @Test
    fun simultaneousOuterAndInnerDeparturesLeaveTheUnchangedSlotsAlone() = runComposeSwingTest {
        var present by mutableStateOf(true)
        val mixed = LabelContribution(LabelNameDescriptor to "declared", ComponentProperties.toolTipText to "listed")
        val mixedProperty = stylePropertyOf<Unit> { mixed }
        setContent {
            val keep = present
            val earlier = if (keep) SwingModifier.property(ComponentProperties.toolTipText, "outer") else SwingModifier
            SwingNode(
                factory = { JLabel() },
                modifier =
                    earlier.styleable {
                        if (keep) LabelText.provide("inner")
                        mixedProperty.provide(Unit)
                    },
            )
        }
        val labelNode = onNodeOfType<JLabel>()
        val label = labelNode.fetch()
        label.name = "external name"
        label.toolTipText = "external tip"
        val writes = mutableListOf<String>()
        label.addPropertyChangeListener("name") { writes += "name ${it.newValue}" }
        label.addPropertyChangeListener("ToolTipText") { writes += "tooltip ${it.newValue}" }
        labelNode.assertProperty("inner") { text }

        present = false
        awaitIdle()
        labelNode.assertProperty("") { text }
        labelNode.assertProperty("external name") { name }
        labelNode.assertProperty("external tip") { toolTipText }
        assertEquals(emptyList(), writes)
    }

    @ParameterizedTest(name = "base declared in a style: {0}")
    @ValueSource(booleans = [true, false])
    fun withdrawingALaterNameOverrideWritesTheReexposedBaseOnce(inStyle: Boolean) = runComposeSwingTest {
        var overriding by mutableStateOf(true)
        val override = stylePropertyOf<Unit> { LabelContribution(LabelNameDescriptor to "override") }
        setContent {
            val modifier = if (inStyle) SwingModifier else SwingModifier.property(LabelNameDescriptor, "base")
            SwingNode(
                factory = { JLabel().apply { name = "original" } },
                modifier =
                    modifier.styleable {
                        if (inStyle) LabelName.provide("base")
                        if (overriding) override.provide(Unit)
                    },
            )
        }
        val labelNode = onNodeOfType<JLabel>()
        val label = labelNode.fetch()
        labelNode.assertProperty("override") { name }
        val writes = mutableListOf<String?>()
        label.addPropertyChangeListener("name") { writes += label.name }

        overriding = false
        awaitIdle()
        assertEquals(listOf<String?>("base"), writes)
        labelNode.assertProperty("base") { name }
        assertSame(label, labelNode.fetch())
    }

    @Test
    fun withdrawingAStyleNameOverrideLeavesTheOuterTextSlotUntouched() = runComposeSwingTest {
        var overriding by mutableStateOf(true)
        val override = stylePropertyOf<Unit> { LabelContribution(LabelNameDescriptor to "override") }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    LabelContribution(LabelNameDescriptor to "base", LabelTextDescriptor to "earlier")
                        .styleable { if (overriding) override.provide(Unit) }
                        .property(LabelTextDescriptor, "last"),
            )
        }
        val labelNode = onNodeOfType<JLabel>()
        val label = labelNode.fetch()
        labelNode.assertProperty("override") { name }
        labelNode.assertProperty("last") { text }
        val texts = mutableListOf<String?>()
        label.addPropertyChangeListener("text") { texts += label.text }

        overriding = false
        awaitIdle()
        assertEquals(emptyList(), texts)
        labelNode.assertProperty("base") { name }
        labelNode.assertProperty("last") { text }
    }

    @Test
    fun removingTheLaterStyleDescriptorKeepsAListenersLaterTextWrite() = runComposeSwingTest {
        var present by mutableStateOf(true)
        setContent {
            val keep = present
            SwingNode(
                factory = { JLabel().apply { name = "own" } },
                modifier =
                    SwingModifier.styleable {
                        LabelText.provide("declared")
                        if (keep) LabelName.provide("styled")
                    },
            )
        }
        val labelNode = onNodeOfType<JLabel>()
        val label = labelNode.fetch()
        val texts = mutableListOf<String?>()
        label.addPropertyChangeListener("name") { if (it.newValue == "own") label.text = "derived" }
        label.addPropertyChangeListener("text") { texts += label.text }
        labelNode.assertProperty("styled") { name }

        present = false
        awaitIdle()
        assertEquals(listOf<String?>("derived"), texts)
        labelNode.assertProperty("derived") { text }
        labelNode.assertProperty("own") { name }
    }

    @Test
    fun withdrawingANameOverrideKeepsAListenersTextWriteOverTheStyleText() = runComposeSwingTest {
        var overriding by mutableStateOf(true)
        val override = stylePropertyOf<Unit> { LabelContribution(LabelNameDescriptor to "override") }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable {
                        LabelName.provide("base")
                        LabelText.provide("declared")
                        if (overriding) override.provide(Unit)
                    },
            )
        }
        val labelNode = onNodeOfType<JLabel>()
        val label = labelNode.fetch()
        val texts = mutableListOf<String?>()
        label.addPropertyChangeListener("name") { if (it.newValue == "base") label.text = "derived" }
        label.addPropertyChangeListener("text") { texts += label.text }
        labelNode.assertProperty("override") { name }
        labelNode.assertProperty("declared") { text }
        texts.clear()

        overriding = false
        awaitIdle()
        assertEquals(listOf<String?>("derived"), texts)
        labelNode.assertProperty("base") { name }
        labelNode.assertProperty("derived") { text }
    }

    private class AdditionalCaptureFixture {
        private val thirdDescriptor =
            ComponentPropertyDescriptor<StyleProbe, String?>(
                "third",
                { it.third },
                { probe, value -> probe.third = value },
            )
        private val descriptor =
            ComponentPropertyDescriptor<StyleProbe, String?>(
                "firstAndSecond",
                { it.first },
                { probe, value ->
                    probe.first = value
                    probe.second = value
                    probe.third = value
                },
                alsoOverwrites = listOf(SecondDescriptor, thirdDescriptor),
            )
        private val property = stylePropertyOf(descriptor)
        var value by mutableStateOf("initial")
        var styled by mutableStateOf(true)

        @Composable
        fun Content(modifier: SwingModifier = SwingModifier) {
            SwingNode(
                factory = {
                    StyleProbe().apply {
                        first = "original first"
                        second = "original second"
                        third = "original third"
                        fourth = "original fourth"
                    }
                },
                modifier =
                    modifier.then(
                        if (styled) SwingModifier.styleable(PlainProbe) { property.provide(value) } else SwingModifier,
                    ),
            )
        }
    }

    companion object {
        @JvmStatic
        fun customPropertyOverlaps(): List<Arguments> = (
            OverlapProperty.entries - OverlapProperty.toolTips
        ).flatMap { property ->
            RemovalOrder.entries.map { order -> Arguments.of(property, order) }
        }

        private val FirstAndSecondDescriptor =
            ComponentPropertyDescriptor<StyleProbe, String?>(
                "firstAndSecond",
                { it.first },
                { probe, value ->
                    probe.first = value
                    probe.second = value
                },
                alsoOverwrites = listOf(FirstDescriptor, SecondDescriptor),
            )

        private val FirstAndSecond = stylePropertyOf(FirstAndSecondDescriptor)

        private fun case(
            name: String,
            expectedWhileOn: String,
            expectedAfter: String,
            declare: (on: () -> Boolean) -> SwingModifier,
        ): Arguments = Arguments.of(Named.of(name, declare), expectedWhileOn, expectedAfter)

        @JvmStatic
        fun putBacks(): List<Arguments> = listOf(
            case("a style property its state stops providing", "style", "modifier") { on ->
                SwingModifier
                    .property(SecondDescriptor, "modifier")
                    .styleable(PlainProbe) { if (on()) ProbeSecond.provide("style") }
            },
            case("a style property a recomposed style stops providing", "style", "modifier") { on ->
                SwingModifier
                    .property(SecondDescriptor, "modifier")
                    .styleable(
                        PlainProbe,
                        if (on()) SwingStyle<ProbeScope> { ProbeSecond.provide("style") } else SwingStyle,
                    )
            },
            case("a style property whose write also lands on another property", "style", "modifier") { on ->
                SwingModifier
                    .property(SecondDescriptor, "modifier")
                    .styleable(PlainProbe) { if (on()) FirstAndSecond.provide("style") }
            },
            case("a modifier property whose write also lands on another property", "both", "second") { on ->
                val second = SwingModifier.property(SecondDescriptor, "second")
                if (on()) {
                    second.property(FirstAndSecondDescriptor, "both")
                } else {
                    second
                }
            },
        )
    }
}

enum class DepartingStyle(
    internal val after: SwingStyle<ProbeScope>?,
) {
    WholeStyle(null),
    BothDeclarations(SwingStyle),
}

private val LabelNameDescriptor =
    ComponentPropertyDescriptor<JLabel, String?>("name", { it.name }, { label, value -> label.name = value })

private val LabelName = stylePropertyOf(LabelNameDescriptor)

/** A caller-defined contributor of several string properties at its modifier position. */
private data class LabelContribution(
    val values: List<Pair<ComponentPropertyDescriptor<*, String?>, String?>>,
) : SwingModifier.NodeElement<JLabel, LabelContribution.Node>() {
    constructor(vararg values: Pair<ComponentPropertyDescriptor<*, String?>, String?>) : this(values.toList())

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val declaredValues: Map<String, List<Pair<ComponentPropertyDescriptor<*, String?>, String?>>>
        get() = mapOf("values" to values)

    override fun create(): Node = Node(this)

    override fun update(node: Node) {
        node.element = this
    }

    class Node(
        var element: LabelContribution,
    ) : SwingModifier.ComponentNode<JLabel>(),
        PropertyModifierNode {
        override fun ComponentPropertyScope.applyProperties() {
            element.values.forEach { (descriptor, value) -> set(descriptor, value) }
        }
    }
}

private val AlwaysNotifyingValue =
    ComponentPropertyDescriptor<AlwaysNotifyingComponent, String>(
        "value",
        { it.value },
        { component, value -> component.value = value },
    )

private val AlwaysNotifyingValueProperty = stylePropertyOf(AlwaysNotifyingValue)

enum class NotifyingDeclaration(
    val modifier: (String) -> SwingModifier,
) {
    FromStyle({ value -> SwingModifier.styleable(PlainProbe) { AlwaysNotifyingValueProperty.provide(value) } }),
    FromModifier({ value -> SwingModifier.property(AlwaysNotifyingValue, value) }),
}

private val InheritedForeground =
    styleLocalOf(
        ComponentPropertyDescriptor<JComponent, Color?>(
            "foreground",
            { it.foreground },
            { component, value -> component.foreground = value },
        ),
    )

/** Each custom property a modifier and a style both write on a text field, and what its case does around it. */
enum class OverlapProperty(
    internal val build: () -> CustomOverlapProperty,
) {
    ToolTip({
        customOverlapProperty(
            listOf("modifier", "changed", "style"),
            { it.toolTipText },
            { ToolTipElement(it, null) },
        ) {
            toolTip(it)
        }
    }),
    PerLocationToolTip({ perLocationToolTipOverlapProperty() }),
    PerLocationToolTipWithoutText({ perLocationToolTipOverlapProperty(styleText = null) }),
    PerLocationToolTipModifierBeneathConstantStyle({
        perLocationToolTipOverlapProperty(
            publishesToolTip = ToolTipPublication.AfterStyleAndModifier,
            modifier = { text -> ToolTipElement(null) { text } },
            declare = { toolTip(it) },
        )
    }),
    PerLocationToolTipModifierBeneathPerLocationStyle({
        perLocationToolTipOverlapProperty(
            publishesToolTip = ToolTipPublication.AfterStyleAndModifier,
            modifier = { text -> ToolTipElement(null) { text } },
        )
    }),
    Border({
        customOverlapProperty(
            List(3) { BorderFactory.createEmptyBorder(it + 1, 0, 0, 0) },
            { it.border },
            {
                checkNotNull(
                    SwingModifier
                        .property(BorderDescriptor, BorderSpec.Instance(it))
                        .foldIn<SwingModifier.Element?>(null) { _, element -> element },
                )
            },
            declare = { border(it) },
        )
    }),
    ;

    companion object {
        internal val toolTips =
            listOf(
                ToolTip,
                PerLocationToolTip,
                PerLocationToolTipWithoutText,
                PerLocationToolTipModifierBeneathConstantStyle,
                PerLocationToolTipModifierBeneathPerLocationStyle,
            )
    }
}

private fun perLocationToolTipOverlapProperty(
    styleText: String? = "style",
    publishesToolTip: ToolTipPublication = ToolTipPublication.AfterStyle,
    modifier: (String?) -> SwingModifier.Element = { ToolTipElement(it, null) },
    declare: TextStyleScope.(String?) -> Unit = { text -> toolTip { text } },
): CustomOverlapProperty {
    val values = listOf("modifier", "changed", styleText)
    return CustomOverlapProperty(
        read = {
            Triple(
                it.toolTipText,
                it.accessibleContext.accessibleDescription,
                ToolTipManager.sharedInstance() in it.mouseListeners,
            )
        },
        // A kept per-location declaration keeps the component registered even while its text is null.
        value = { Triple(values[it], values[it], true) },
        modifier = { index -> SwingModifier then modifier(values[index]) },
        declare = { index -> declare(values[index]) },
        publishesToolTip = publishesToolTip,
    )
}

/** Announces every setter call, including a write of the value already held. */
private class AlwaysNotifyingComponent : JComponent() {
    /** Setter calls, including external changes and declaration reassertions. */
    var writes = 0
        private set

    /** Property shared by external writes and the declaration under test. */
    var value = "own"
        set(value) {
            field = value
            writes++
            firePropertyChange("value", null, value)
        }
}

internal suspend fun ComposeSwingTest.assertCustomPropertyBaseline(
    property: OverlapProperty,
    order: RemovalOrder,
) = assertCustomPropertyBaseline(property.build(), order)
