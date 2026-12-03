// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.style.Labels
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.containerListener
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal class StyleResolutionTest {
    @Test
    fun aWriteChangingStateAnotherStyleReadsResolvesItOnceTheOuterResolveIsWritten() = runComposeSwingTest {
        var revision by mutableIntStateOf(0)
        var otherValue by mutableStateOf<String?>("other 0")
        val valuesDuringWrite = ArrayList<String?>()
        var otherResolves = 0
        val otherStyle =
            SwingStyle<ProbeScope> {
                otherResolves++
                ProbeFourth.provide(otherValue)
            }
        val restylesOther =
            stylePropertyOf(
                ComponentPropertyDescriptor<StyleProbe, String?>(
                    "fourth",
                    { it.fourth },
                    { component, value ->
                        component.fourth = value
                        if (value == "other 1") {
                            otherValue = "intermediate"
                            Snapshot.sendApplyNotifications()
                            otherValue = value
                            Snapshot.sendApplyNotifications()
                            valuesDuringWrite += onProbe("other").fetch().fourth
                        }
                    },
                ),
            )
        setContent {
            val declaredRevision = revision
            ProbeLeaf("other", style = otherStyle, kind = PlainProbe)
            SwingNode(
                factory = { StyleProbe("outer") },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        ProbeFirst.provide("first $declaredRevision")
                        restylesOther.provide("other $declaredRevision")
                        ProbeSecond.provide("second $declaredRevision")
                        ProbeThird.provide("third $declaredRevision")
                    },
            )
        }

        onProbe("other").clearWrites()
        assertEquals(1, otherResolves)
        revision = 1
        awaitIdle()

        assertEquals<List<String?>>(listOf("other 0"), valuesDuringWrite)
        onProbe("outer")
            .assertProperty("first 1") { first }
            .assertProperty("second 1") { second }
            .assertProperty("third 1") { third }
        onProbe("other").assertProperty("other 1") { fourth }.assertWrites(listOf("fourth=other 1"))
        assertEquals(2, otherResolves)
    }

    // A throw out of an update while the composition applies ends the recomposer, so no restyle follows it; the
    // failure is raised from a restyle the style's own reads drive instead.
    @Test
    fun aRestyleAfterAFailedElementUpdateRetriesItAndLaterUpdatesApply() = runComposeSwingTest {
        var restyle by mutableIntStateOf(0)
        var declared by mutableStateOf("a")
        var later by mutableStateOf<String?>(null)
        val failures = UpdateFailures()
        val retrying = stylePropertyOf { value: String -> RetryingUpdateElement(value, failures) }
        setContent {
            SwingNode(
                factory = { StyleProbe("leaf") },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        readPass(restyle)
                        retrying.provide(later ?: declared)
                    },
            )
        }
        onProbe("leaf").assertProperty("a") { first }

        failures.armed = true
        declared = "b"
        assertFailsWith<IllegalStateException> { awaitIdle() }
        onProbe("leaf").assertProperty("a") { first }

        failures.armed = false
        restyle = 1
        awaitIdle()
        onProbe("leaf").assertProperty("b") { first }

        later = "c"
        awaitIdle()
        onProbe("leaf").assertProperty("c") { first }
    }

    @Test
    fun aRestyleAfterASuccessfulRetryDoesNotUpdateAnEqualElement() = runComposeSwingTest {
        var restyle by mutableIntStateOf(0)
        var declared by mutableStateOf("a")
        val failures = UpdateFailures()
        val retrying = stylePropertyOf { value: String -> RetryingUpdateElement(value, failures) }
        setContent {
            SwingNode(
                factory = { StyleProbe("leaf") },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        readPass(restyle)
                        retrying.provide(declared)
                    },
            )
        }

        failures.armed = true
        declared = "b"
        assertFailsWith<IllegalStateException> { awaitIdle() }

        failures.armed = false
        restyle = 1
        awaitIdle()
        onProbe("leaf").assertProperty("b") { first }

        val updatesBefore = failures.updates
        restyle = 2
        awaitIdle()
        assertEquals(updatesBefore, failures.updates, "an equal element is not updated again once the retry succeeded")
    }

    @Test
    fun providerConditionUsesAncestorLocal() = runComposeSwingTest {
        setContent {
            Panel(style = {
                if (LocalFlag.currentValue) provideNestedStyle(Labels) { toolTip("provided") }
            }) {
                CompositionLocalProvider(LocalFlag provides false) { Label("label") }
            }
        }

        onNodeOfType<JLabel>().assertProperty("provided") { toolTipText }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("localKinds")
    fun providerValueUsesAncestorLocal(
        localTip: ProvidableCompositionLocal<String>,
        readInsideBlock: Boolean,
    ) = runComposeSwingTest {
        var tip by mutableStateOf("first")
        setContent {
            CompositionLocalProvider(localTip provides tip) {
                Panel(style = {
                    if (readInsideBlock) {
                        provideNestedStyle(Labels) { toolTip(localTip.currentValue) }
                    } else {
                        val read = localTip.currentValue
                        provideNestedStyle(Labels) { toolTip(read) }
                    }
                }) {
                    CompositionLocalProvider(localTip provides "override") { Label("label") }
                }
            }
        }
        onNodeOfType<JLabel>().assertProperty("first") { toolTipText }

        tip = "second"
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("second") { toolTipText }
    }

    /** Provider context and nested blocks must both reflect the same component application. */
    @Test
    fun nestedStyleUsesProviderLocalFromTheCurrentApply() = runComposeSwingTest {
        var value by mutableStateOf("first")
        var nestedInput by mutableStateOf("before")
        setContent {
            val input = nestedInput
            CompositionLocalProvider(LocalProviderValue provides value) {
                ProbeContainer(
                    null,
                    style = {
                        provideNestedStyle(
                            Probes,
                        ) { ProbeFirst.provide("${LocalProviderValue.currentValue}:$input") }
                    },
                ) {
                    ProbeLeaf("leaf", style = SwingStyle, kind = NestedProbe)
                }
            }
        }
        onProbe("leaf").assertProperty("first:before") { first }

        value = "second"
        nestedInput = "after"
        awaitIdle()

        onProbe("leaf").assertProperty("second:after") { first }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["provider property", "provided value", "nested block"])
    fun nestedStateReadsInvalidateOnlyTheScopeThatReadsThem(input: String) = runComposeSwingTest {
        var value by mutableStateOf("first")
        var providerResolves = 0
        var consumerResolves = 0
        val nested =
            SwingStyle<ProbeScope> {
                ProbeFirst.provide(if (input == "nested block") value else "fixed")
            }
        val provider =
            SwingStyle<ProbeContainerScope> {
                providerResolves++
                when (input) {
                    "provider property" -> {
                        ProbeSecond.provide(value)
                        provideNestedStyle(Probes, nested)
                    }

                    "provided value" -> {
                        val provided = value
                        provideNestedStyle(Probes) { ProbeFirst.provide(provided) }
                    }

                    else -> {
                        provideNestedStyle(Probes, nested)
                    }
                }
            }
        val kind =
            probeKind {
                consumerResolves++
                applyNestedStyle(Probes)
            }
        setContent {
            ProbeContainer("provider", style = provider) {
                ProbeLeaf("leaf", style = SwingStyle, kind = kind)
            }
        }
        onProbe("leaf").assertProperty(if (input in listOf("provided value", "nested block")) "first" else "fixed") {
            first
        }
        val providersBefore = providerResolves
        val consumersBefore = consumerResolves

        value = "second"
        awaitIdle()
        val expected =
            when (input) {
                "provided value", "nested block" -> "second"
                else -> "fixed"
            }
        onProbe("leaf").assertProperty(expected) { first }
        if (input == "provider property") onProbe("provider").assertProperty("second") { second }
        assertEquals(providersBefore + if (input == "nested block") 0 else 1, providerResolves)
        assertEquals(consumersBefore + if (input == "provider property") 0 else 1, consumerResolves)
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["direct state", "nested style", "inherited style local"])
    fun styleInputSurvivesEarlierModifierChange(input: String) = runComposeSwingTest {
        val value = mutableStateOf("first")
        val earlier = mutableStateOf("before")
        val provider =
            SwingStyle<ProbeContainerScope> {
                when (input) {
                    "nested style" -> provideNestedStyle(Probes) { ProbeFirst.provide(value.value) }
                    "inherited style local" -> InheritedFirst.provide(value.value)
                    else -> Unit
                }
            }
        val style =
            SwingStyle<ProbeScope> {
                if (input == "direct state") ProbeFirst.provide(value.value)
            }
        setContent {
            ProbeContainer(null, style = provider) {
                SwingNode(
                    factory = { StyleProbe("leaf") },
                    modifier = SwingModifier.property(FirstDescriptor, earlier.value).styleable(NestedProbe, style),
                )
            }
        }
        onProbe("leaf").assertProperty("first") { first }.clearWrites()

        earlier.value = "after"
        awaitIdle()
        onProbe("leaf")
            .assertProperty("first") { first }
            .assertWrites(emptyList(), "the earlier contribution lost to the style, so nothing is written")

        value.value = "second"
        awaitIdle()
        onProbe("leaf")
            .assertProperty("second") { first }
            .assertWrites(listOf("first=second"), "the winning value is written once")
    }

    @Test
    fun nestedStylePrecedence() = runComposeSwingTest {
        val kind =
            probeKind {
                applyNestedStyle(Probes)
                ProbeThird.provide("default")
                ProbeFourth.provide("default")
            }
        setContent {
            ProbeContainer(null, style = {
                provideNestedStyle(Probes) {
                    ProbeFirst.provide("farther")
                    ProbeSecond.provide("farther")
                    ProbeThird.provide("farther")
                    ProbeFourth.provide("farther")
                }
            }) {
                ProbeContainer(null, style = {
                    provideNestedStyle(Probes) {
                        ProbeSecond.provide("nearer")
                        ProbeThird.provide("nearer")
                        ProbeFourth.provide("nearer")
                    }
                }) {
                    ProbeLeaf("leaf", style = { ProbeFourth.provide("caller") }, kind = kind)
                }
            }
        }
        onProbe("leaf").assertWrites(
            listOf("first=farther", "second=nearer", "third=default", "fourth=caller"),
            "each property is written once, with the value of the last style in order that set it",
        )
    }

    @Test
    fun twoStylesOnAFreshComponentApplyAllComponentsOnceAndTheNearestLocalWins() = runComposeSwingTest {
        var allComponentsRuns = 0
        setContent {
            ProbeContainer(null, style = {
                provideNestedStyle(AllComponents) { allComponentsRuns++ }
                InheritedFirst.provide("farther")
            }) {
                ProbeContainer(null, style = { InheritedFirst.provide("nearer") }) {
                    SwingNode(
                        factory = { StyleProbe("leaf") },
                        modifier =
                            SwingModifier
                                .styleable(PlainProbe) { ProbeSecond.provide("second") }
                                .styleable(PlainProbe) { ProbeThird.provide("third") },
                    )
                }
            }
        }

        onProbe("leaf").assertProperty("nearer") { first }.assertProperty("second") { second }
        assertEquals(
            2,
            allComponentsRuns,
            "once for the nearer container and once for the leaf, which declares two styles",
        )
    }

    @Test
    fun nearerProviderFallsBackPerProperty() = runComposeSwingTest {
        var nearerProvides by mutableStateOf(true)
        val farther =
            SwingStyle<ProbeContainerScope> {
                provideNestedStyle(Probes) {
                    ProbeFirst.provide("farther")
                    ProbeSecond.provide("farther")
                }
            }
        val nearer =
            SwingStyle<ProbeContainerScope> {
                if (nearerProvides) provideNestedStyle(Probes) { ProbeSecond.provide("nearer") }
            }
        setContent {
            ProbeContainer(null, style = farther) {
                ProbeContainer(null, style = nearer) {
                    ProbeLeaf("leaf", style = SwingStyle, kind = NestedProbe)
                }
            }
        }
        onProbe("leaf").assertProperty("farther") { first }.assertProperty("nearer") { second }
        onProbe("leaf").clearWrites()
        nearerProvides = false
        awaitIdle()
        onProbe("leaf").assertWrites(listOf("second=farther"), "only the nearer value is replaced")
    }

    @Test
    fun aStyleNodeAddedLaterReachesExistingChildren() = runComposeSwingTest {
        var provides by mutableStateOf(false)
        setContent {
            val style =
                SwingStyle<ProbeContainerScope> {
                    if (provides) provideNestedStyle(Probes) { ProbeFirst.provide("nested") }
                }
            SwingNode(
                factory = { StyleProbe() },
                modifier =
                    if (provides) {
                        SwingModifier.styleable(PlainProbeContainer, style)
                    } else {
                        SwingModifier
                    },
            ) {
                ProbeLeaf("leaf", style = SwingStyle, kind = NestedProbe)
            }
        }
        onProbe("leaf").assertProperty(PROBE_OWN_VALUE) { first }

        provides = true
        awaitIdle()
        onProbe("leaf").assertProperty("nested", "the child already composed receives what the provider now provides") {
            first
        }
    }

    @Test
    fun labelIsStyledBeforeFirstFrame() = runComposeSwingTest {
        mainClock.autoAdvance = false
        val shown = mutableListOf<Color?>()
        setContent {
            Panel(
                modifier =
                    SwingModifier.containerListener { event ->
                        val label = event.child as? JLabel ?: return@containerListener
                        if (shown.isEmpty()) {
                            shown += label.foreground
                            label.addPropertyChangeListener("foreground") { shown += label.foreground }
                        }
                    },
                style = { provideNestedStyle(Labels) { foreground(Color.RED) } },
            ) {
                Label("label")
            }
        }

        onNodeOfType<JLabel>().assertProperty(Color.RED) { foreground }
        val own = JLabel().foreground
        assertEquals(listOf<Color?>(Color.RED), shown.filter { it != own }, "one provided color write: $shown")
    }

    companion object {
        @JvmStatic
        fun localKinds(): List<Arguments> = listOf(
            "static" to staticCompositionLocalOf { "unset" },
            "dynamic" to compositionLocalOf { "unset" },
        ).flatMap { (kind, local) ->
            listOf(false, true).map { inside ->
                val position = if (inside) "inside" else "outside"
                Arguments.of(Named.of("$kind local read $position the block", local), inside)
            }
        }
    }
}

/** Provider-local input used by the same-apply publication scenario. */
private val LocalProviderValue = staticCompositionLocalOf { "default" }

private val LocalFlag = staticCompositionLocalOf { true }

private class UpdateFailures {
    var armed = false
    var updates = 0
}

private data class RetryingUpdateElement(
    private val value: String,
    private val failures: UpdateFailures,
) : SwingModifier.NodeElement<StyleProbe, RetryingUpdateElement.Node>() {
    override val targetType: Class<StyleProbe> get() = StyleProbe::class.java

    override val name: String get() = "retryingUpdate"

    override fun create(): Node = Node()

    override fun update(node: Node) {
        failures.updates++
        if (failures.armed) error("boom on update")
        node.component.first = value
    }

    class Node : SwingModifier.ComponentNode<StyleProbe>()
}
