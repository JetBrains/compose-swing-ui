// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.layout.MeasurementLayoutManager
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.parentProtocolOf
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.VirtualSwingNode
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.SwingMatcher.Companion.hasTestTag
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Component
import java.awt.Container
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals

/** Styles reach the components a group holds, whether the style is provided around, inside or by the group's host. */
class VirtualSwingNodeStyleTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("providedAroundOrInside")
    fun aNestedStyleAroundOrInsideAGroupReachesItsComponentsUnchanged(
        case: String,
        content: @Composable (Boolean) -> Unit,
    ) = runComposeSwingTest {
        var enabled by mutableStateOf(false)
        setContent { content(enabled) }

        onNodeOfType<JButton>().assertProperty(false, "$case: initial style") { isEnabled }
        enabled = true
        awaitIdle()
        onNodeOfType<JButton>().assertProperty(true, "$case: changed style") { isEnabled }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nestedStyleHosts")
    fun aNestedStyleProvidedByTheHostReachesComponentsInAGroup(
        case: String,
        styledFromTheStart: Boolean,
        nested: Boolean,
        expected: List<String>,
        beforeStyle: List<String>,
    ) = runComposeSwingTest {
        var styled by mutableStateOf(styledFromTheStart)
        setContent {
            SwingNode(
                factory = { GroupHost() },
                modifier =
                    if (styled) {
                        SwingModifier.styleable(PlainProbeContainer) {
                            provideNestedStyle(Probes) { GroupMarkProperty.provide("s") }
                        }
                    } else {
                        SwingModifier
                    },
            ) {
                VirtualSwingNode(SwingModifier.groupMark("g")) {
                    if (nested) {
                        VirtualSwingNode(SwingModifier.groupMark("h", slot = 4)) { GroupProbedLabel(text = "p") }
                    } else {
                        GroupProbedLabel(text = "p")
                    }
                }
            }
        }
        val host = onNodeOfType<GroupHost>().fetch()
        val label = host.components.single()
        if (!styledFromTheStart) {
            assertEquals(beforeStyle, host.recording.groupTagsOf(label), "$case: before the style")
            styled = true
            awaitIdle()
        }

        assertEquals(expected, host.recording.groupTagsOf(label), case)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("styleRelocationOrders")
    fun restyleOnMoveReachesComponentsInAGroup(
        case: String,
        destinationFirst: Boolean,
    ) = runComposeSwingTest {
        var moved by mutableStateOf(false)
        setContent {
            val group =
                remember {
                    movableContentOf { VirtualSwingNode(SwingModifier.groupMark("g")) { GroupProbedLabel(text = "p") } }
                }
            val fromHost: @Composable () -> Unit = {
                StyledGroupHost("a", GroupMarkProperty, protocolName = "source") { if (!moved) group() }
            }
            val toHost: @Composable () -> Unit = {
                StyledGroupHost("b", GroupMarkProperty, protocolName = "destination") { if (moved) group() }
            }
            if (destinationFirst) {
                toHost()
                fromHost()
            } else {
                fromHost()
                toHost()
            }
        }
        val source = groupHostOf("source")
        val destination = groupHostOf("destination")
        val label = source.components.single()
        assertEquals(listOf("g", "a"), source.recording.groupTagsOf(label), "$case: before the move")
        source.recording.declarations.clear()

        moved = true
        awaitIdle()

        assertEquals(listOf("g", "b"), destination.recording.groupTagsOf(label), case)
        assertEquals(emptyList(), source.recording.declarations, case)
    }

    @Test
    fun aStyleThatReplacesARefusedGroupKeyInTheSamePassIsAccepted() = runComposeSwingTest {
        val accepted = groupProtocolOf("P")
        val refused = groupProtocolOf("Q")
        var changed by mutableStateOf(false)
        setContent {
            StyledGroupHost(
                "s1",
                GroupMarkProperty,
                protocolName = "P",
                modifier =
                    if (changed) {
                        SwingModifier.styleable(PlainProbeContainer) {
                            provideNestedStyle(Probes) {
                                ReplacingGroupMarkProperty.provide(LocalGroupMark.currentValue)
                            }
                        }
                    } else {
                        SwingModifier
                    },
            ) {
                VirtualSwingNode(SwingModifier.groupMark("g", protocol = if (changed) refused else accepted)) {
                    GroupProbedLabel(SwingModifier.groupMark(if (changed) "o1" else "o0", slot = 3))
                }
            }
        }
        val host = groupHostOf("P")
        assertEquals(listOf(listOf("g", "o0")), host.components.map { host.recording.groupTagsOf(it) })

        changed = true
        awaitIdle()

        assertEquals(listOf(listOf("o1", "s1")), host.components.map { host.recording.groupTagsOf(it) })
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aStyleThatReplacesTheNodesOwnRefusedElementIsAccepted(grouped: Boolean) = runComposeSwingTest {
        setContent {
            StyledGroupHost("s", ReplacingGroupMarkProperty, protocolName = "P") {
                val label: @Composable () -> Unit = {
                    GroupProbedLabel(SwingModifier.groupMark("o", protocol = groupProtocolOf("Q")))
                }
                if (grouped) VirtualSwingNode { label() } else label()
            }
        }

        onAllNodesOfType<GroupHost>()
            .filterToOne(hasTestTag("P"))
            .assertProperty(listOf(listOf("s")), "grouped=$grouped") {
                components.map { recording.groupTagsOf(it) }
            }
    }

    companion object {
        @JvmStatic
        fun providedAroundOrInside(): List<Arguments> {
            val around: @Composable (Boolean) -> Unit = { enabled ->
                Panel(style = { provideNestedStyle(AllComponents) { enabled(enabled) } }) {
                    VirtualSwingNode { Button("b", onClick = {}) }
                }
            }
            val inside: @Composable (Boolean) -> Unit = { enabled ->
                VirtualSwingNode {
                    Panel(style = { provideNestedStyle(AllComponents) { enabled(enabled) } }) {
                        Button("b", onClick = {})
                    }
                }
            }
            return listOf(Arguments.of("around the group", around), Arguments.of("inside the group", inside))
        }

        @JvmStatic
        fun nestedStyleHosts(): List<Arguments> = listOf(
            Arguments.of("styled from the start", true, false, listOf("g", "s"), listOf("g")),
            Arguments.of("styled later", false, false, listOf("g", "s"), listOf("g")),
            Arguments.of(
                "styled from the start, in nested groups",
                true,
                true,
                listOf("g", "h", "s"),
                listOf("g", "h"),
            ),
            Arguments.of("styled later, in nested groups", false, true, listOf("g", "h", "s"), listOf("g", "h")),
        )

        @JvmStatic
        fun styleRelocationOrders(): List<Arguments> = listOf(
            Arguments.of("destination composed first", true),
            Arguments.of("destination composed last", false),
        )
    }
}

/** A declaration to the measuring parent, replaced by the next one of its [slot]. */
private data class GroupMark(
    val tag: String,
    val slot: Any,
    val protocol: ParentProtocol<Container>,
) : ParentLayoutElement {
    override val declaredValues: Map<String, Any?> get() =
        mapOf("tag" to tag, "slot" to slot, "inheritable" to inheritable, "protocol" to protocol)

    override val parentProtocol: ParentProtocol<*> get() = protocol

    override val key: Any get() = slot

    override val inheritable: Boolean get() = false
}

private val GroupMeasuringProtocol: ParentProtocol<Container> =
    MeasurementLayoutManager.parentProtocol("measuring parent")

private fun groupProtocolOf(owner: String): ParentProtocol<Container> =
    parentProtocolOf<Container>("$owner parent") { (it as? GroupHost)?.protocolName == owner }

private fun SwingModifier.groupMark(
    tag: String,
    slot: Int = 1,
    protocol: ParentProtocol<Container> = GroupMeasuringProtocol,
): SwingModifier = this then GroupMark(tag, slot, protocol)

private fun RecordingMeasurementLayout.groupTagsOf(component: Component): List<String> =
    elementsOf(component).map { (it as GroupMark).tag }

/** A container whose layout records each child's declaration; [protocolName] names the protocol that accepts it. */
private class GroupHost(
    var protocolName: String = "",
    val recording: RecordingMeasurementLayout = RecordingMeasurementLayout(FlowLayout()),
) : JPanel(recording)

/** Declares `GroupMark(value, 2)`. */
private val GroupMarkProperty = stylePropertyOf<String> { GroupMark(it, 2, GroupMeasuringProtocol) }

/** Declares `GroupMark(value, 1)`, the key [groupMark] gives an element by default. */
private val ReplacingGroupMarkProperty = stylePropertyOf<String> { GroupMark(it, 1, GroupMeasuringProtocol) }

/** The style value [StyledGroupHost] provides to the nested style of its panel, read inside the style. */
private val LocalGroupMark = staticCompositionLocalOf { "none" }

/**
 * Provides [style] to a nested style whose value is read from a composition local, under a [GroupHost] of
 * [protocolName], which [groupHostOf] finds by that name.
 */
@Composable
private fun StyledGroupHost(
    style: String,
    property: SwingStyleProperty<String>,
    modifier: SwingModifier =
        SwingModifier.styleable(PlainProbeContainer) {
            provideNestedStyle(Probes) { property.provide(LocalGroupMark.currentValue) }
        },
    protocolName: String = "",
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalGroupMark provides style) {
        Panel(modifier = modifier) {
            GroupHostNode(protocolName, content)
        }
    }
}

/** A [GroupHost] of [protocolName] that hosts [content]. */
@Composable
private fun GroupHostNode(
    protocolName: String,
    content: @Composable () -> Unit,
) {
    SwingNode(
        factory = { GroupHost() },
        modifier = SwingModifier.testTag(protocolName),
        update = { set(protocolName) { this.protocolName = it } },
        content = content,
    )
}

private fun ComposeSwingTest.groupHostOf(protocolName: String): GroupHost =
    onAllNodesOfType<GroupHost>().filterToOne(hasTestTag(protocolName)).fetch()

/** A label of [text] that takes the style the enclosing panels provide for [Probes]. */
@Composable
private fun GroupProbedLabel(
    modifier: SwingModifier = SwingModifier,
    text: String = "a",
) {
    SwingNode(
        factory = { JLabel() },
        modifier = modifier.styleable(NestedProbe, SwingStyle),
        update = { set(text) { this.text = it } },
    )
}
