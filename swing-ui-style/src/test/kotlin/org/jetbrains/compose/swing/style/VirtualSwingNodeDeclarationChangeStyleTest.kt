// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.LayoutDeclaration
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.assertSingleLayoutWithdrawal
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.layout.MeasurementLayoutManager
import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.parentProtocolOf
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.VirtualSwingNode
import org.jetbrains.compose.swing.node.reconcileWithChildren
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Component
import java.awt.Container
import java.awt.FlowLayout
import java.awt.LayoutManager
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A style's declarations reach a standing component without superseded or repeated publications while a group, a
 * layout node or the style changes.
 */
class VirtualSwingNodeDeclarationChangeStyleTest {
    @ParameterizedTest(name = "changed resolution property: {0}")
    @ValueSource(strings = ["key", "additive", "protocol", "inheritable"])
    fun updatingRetainedLayoutNodesResolvesTheirCurrentMetadata(property: String) = runComposeSwingTest {
        val alternate = parentProtocolOf<Container>("alternate measuring parent") { it is ChangeHost }
        val changeResolution = resolutionChange(property, alternate)
        var version by mutableIntStateOf(0)
        var styled by mutableStateOf(false)
        var removed by mutableStateOf(false)
        setContent {
            StyledHost("styled", ReplacingChangeMarkProperty) {
                VirtualSwingNode(SwingModifier.mark("group", slot = 2)) {
                    val middle = ChangeNodeMark("middle-$version", key = 2)
                    SwingNode(
                        factory = { JLabel("a") },
                        modifier =
                            SwingModifier then ChangeNodeMark("first-$version", key = 1) then
                                (
                                    if (removed) {
                                        SwingModifier
                                    } else if (version == 0) {
                                        middle
                                    } else {
                                        changeResolution(middle)
                                    }
                                ) then
                                ChangeNodeMark("last-$version", key = 3) then
                                (if (styled) SwingModifier.styleable(NestedProbe, SwingStyle) else SwingModifier),
                    )
                }
            }
        }
        val host = hostOf()
        val label = host.components.single()
        val nodes = host.recording.elementsOf(label)
        assertEquals(listOf("first-0", "middle-0", "last-0"), host.recording.tagsOf(label))
        host.recording.declarations.clear()

        version = 1
        awaitIdle()

        val grouped = property == "key" || property == "additive"
        val expected = (if (grouped) listOf("group") else emptyList()) + listOf("first-1", "middle-1", "last-1")
        val standing = listOfNotNull(ChangeMark("group", 2, false, ChangeProtocol).takeIf { grouped }) + nodes
        assertEquals(expected, host.recording.tagsOf(label))
        assertEquals(standing, host.recording.elementsOf(label))
        assertEquals(listOf(expected), host.recording.declarations.map { it.tags })
        assertEquals(emptyList(), host.recording.removals)

        version = 2
        awaitIdle()
        assertEquals(expected.map { it.replace("-1", "-2") }, host.recording.tagsOf(label))
        assertEquals(standing, host.recording.elementsOf(label))

        styled = true
        awaitIdle()
        assertEquals(expected.dropLast(3) + listOf("middle-2", "last-2", "styled"), host.recording.tagsOf(label))

        styled = false
        awaitIdle()
        assertEquals(expected.map { it.replace("-1", "-2") }, host.recording.tagsOf(label))
        assertEquals(standing, host.recording.elementsOf(label))

        removed = true
        awaitIdle()
        assertEquals(listOf("group", "first-2", "last-2"), host.recording.tagsOf(label))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(
        "org.jetbrains.compose.swing.style.VirtualSwingNodeDeclarationChangeStyleCases#simultaneousChanges",
    )
    fun aGroupChangePublishesNoSupersededGroup(
        case: String,
        content: @Composable (
            Boolean,
            String,
            String,
            String,
        ) -> Unit,
        change: SimultaneousChange,
    ) = runComposeSwingTest {
        var changed by mutableStateOf(false)
        var group by mutableStateOf("g0")
        var style by mutableStateOf("s0")
        var own by mutableStateOf("o0")
        setContent {
            content(changed, group, own, style)
        }
        // The recording layouts are not visible to the harness.
        val host = hostOf()
        val departing = onAllNodesWithTag("departing").fetchAll().map { it as ChangeHost }
        host.recording.declarations.clear()
        departing.forEach { it.recording.declarations.clear() }

        Snapshot.withMutableSnapshot {
            changed = true
            group = change.group
            style = change.style
            own = change.own
        }
        awaitIdle()

        assertEquals(
            change.expected,
            host.recording.declarations
                .lastOrNull()
                ?.tags,
            case,
        )
        assertTrue(
            host.recording.declarations.none { declaration ->
                declaration.tags.any { it in change.forbidden }
            },
            case,
        )
        change.publications?.let { assertEquals(it, host.recording.declarations.size, case) }
        assertEquals(emptyList(), departing.flatMap { it.recording.declarations }, case)
    }

    @Test
    fun releasingNestedStyleClearsItsChildsLastLayout() = runComposeSwingTest {
        assertSingleLayoutWithdrawal(
            ChangeHost::class.java,
            expectedTags = listOf("styled"),
            content = { StyledHost("styled", ChangeNodeProperty) { ProbedLabel() } },
            tagsOf = { child -> tagsOf(child) },
        )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource(
        "org.jetbrains.compose.swing.style.VirtualSwingNodeDeclarationChangeStyleCases#nodeWritesWithGroupChanges",
    )
    fun aLayoutNodeWrittenInThePassThatChangesItsGroupIsReceivedAfterTheWrite(
        case: String,
        groupKey: Any,
        expected: List<String>,
    ) = runComposeSwingTest {
        val layout = ChangeSnapshottingLayout()
        var version by mutableIntStateOf(0)
        setContent {
            val group = SwingModifier then ChangeMark("g$version", groupKey, false, ChangeProtocol)
            OwnedStyledHost(layout, "n$version", ChangeNodeProperty) { VirtualSwingNode(group) { ProbedLabel() } }
        }
        layout.received.clear()

        version = 1
        awaitIdle()

        assertEquals(expected, layout.received.lastOrNull(), case)
    }

    @ParameterizedTest(name = "restore placement: {0}")
    @ValueSource(booleans = [true, false])
    fun reapplyingAStyledDeclarationMergesStyleOnlyForPublication(restore: Boolean) = runComposeSwingTest {
        val parentData = DeclaredData("data", 1, DeclaredProtocol)
        val beforeNodeMark = DeclaredNodeMark("before")
        val afterNodeMark = DeclaredNodeMark("after")
        var keyReads = 0
        val counted =
            object : ParentLayoutElement {
                override val parentProtocol: ParentProtocol<*> get() = DeclaredProtocol
                override val key: Any
                    get() {
                        keyReads++
                        return "counted"
                    }
            }
        var changed by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = { DeclaredHost() },
                modifier =
                    SwingModifier.styleable {
                        provideNestedStyle(StyledMarks) { StyledMarkProperty.provide("styled") }
                    },
            ) {
                SwingNode(
                    factory = { JLabel("a") },
                    modifier =
                        SwingModifier
                            .then(counted)
                            .then(parentData)
                            .then(if (changed && !restore) afterNodeMark else beforeNodeMark)
                            .styleable { applyNestedStyle(StyledMarks) },
                    update = {
                        if (changed && restore) reconcileWithChildren { restoreDeclaredPlacement() }
                    },
                )
            }
        }
        val host = onNodeOfType<DeclaredHost>().fetch()
        keyReads = 0
        host.recording.declarations.clear()

        changed = true
        awaitIdle()

        assertEquals(1, keyReads)
        assertEquals(1, host.recording.declarations.size)
    }
}

/** The key of the nested style an ancestor provides and the label consumes. */
private val StyledMarks = NestedStyleKey<ComponentStyleScope>("StyledMarks")

/** A style property whose value the style merges into the label's declaration as a [DeclaredMark] of slot 2. */
private val StyledMarkProperty = stylePropertyOf<String> { DeclaredMark(it, 2, DeclaredProtocol) }

private val DeclaredProtocol: ParentProtocol<Container> = MeasurementLayoutManager.parentProtocol("measuring parent")

/** A container whose layout records each child's declaration. */
private class DeclaredHost(
    val recording: RecordingMeasurementLayout = RecordingMeasurementLayout(FlowLayout()),
) : JPanel(recording)

/** A declaration to the measuring parent, replaced by the next one of its [slot]. */
private data class DeclaredMark(
    val tag: String,
    val slot: Any,
    val protocol: ParentProtocol<Container>,
) : ParentLayoutElement {
    override val declaredValues: Map<String, Any?> get() =
        mapOf("tag" to tag, "slot" to slot, "inheritable" to false, "protocol" to protocol)

    override val parentProtocol: ParentProtocol<*> get() = protocol

    override val key: Any get() = slot
}

/** Parent data of [parentProtocol]; folds into the list of the tags declared. */
private data class DeclaredData(
    val tag: String,
    val slot: Int,
    override val parentProtocol: ParentProtocol<*>,
) : ParentDataModifier {
    override val declaredValues: Map<String, Any?> get() =
        mapOf("tag" to tag, "slot" to slot, "parentProtocol" to parentProtocol)

    override val key: Any get() = slot

    override fun modifyParentData(parentData: Any?): Any = (parentData as? List<*>).orEmpty() + tag
}

private data class DeclaredNodeMark(
    val tag: String,
    override val key: Any = DeclaredNodeMark::class.java,
    override val additive: Boolean = false,
    override val inheritable: Boolean = false,
    override val parentProtocol: ParentProtocol<*> = DeclaredProtocol,
) : ParentLayoutNodeElement<DeclaredNodeMarkNode>() {
    override val declaredValues: Map<String, Any?> get() =
        mapOf(
            "tag" to tag,
            "key" to key,
            "additive" to additive,
            "inheritable" to inheritable,
            "parentProtocol" to parentProtocol,
        )

    override fun create(): DeclaredNodeMarkNode = DeclaredNodeMarkNode(this)

    override fun update(node: DeclaredNodeMarkNode) {
        node.declaration = this
    }
}

private class DeclaredNodeMarkNode(
    var declaration: DeclaredNodeMark,
) : ParentLayoutNode() {
    override val parentProtocol: ParentProtocol<*> get() = declaration.parentProtocol
    override val inheritable: Boolean get() = declaration.inheritable
}

/**
 * The values one batch sets, the tags the host last receives, or `null` where it receives nothing, and the number of
 * declarations it receives, or `null` where that is not asserted.
 */
class SimultaneousChange(
    val group: String,
    val style: String,
    val own: String,
    val expected: List<String>?,
    val forbidden: List<String>,
    val publications: Int? = null,
)

internal object VirtualSwingNodeDeclarationChangeStyleCases {
    @JvmStatic
    fun nodeWritesWithGroupChanges(): List<Arguments> = listOf(
        Arguments.of("style-owned node, group key it replaces", ChangeNodeMark::class.java, listOf("n1")),
        Arguments.of("style-owned node, group key it does not", 1, listOf("g1", "n1")),
    )

    @JvmStatic
    fun simultaneousChanges(): List<Arguments> =
        ordinaryChanges() + styleLayoutChanges() + layoutNodeChanges() + relocatedChanges()

    private fun ordinaryChanges(): List<Arguments> {
        val ordinary = ordinaryContent(ChangeMarkProperty)
        return listOf(
            Arguments.of(
                "group",
                ordinary,
                SimultaneousChange("g1", "s0", "o0", listOf("g1", "o0", "s0"), listOf("g0")),
            ),
            Arguments.of(
                "style",
                ordinary,
                SimultaneousChange("g0", "s1", "o0", listOf("g0", "o0", "s1"), emptyList(), publications = 1),
            ),
            Arguments.of(
                "own",
                ordinary,
                SimultaneousChange("g0", "s0", "o1", listOf("g0", "o1", "s0"), emptyList(), publications = 1),
            ),
            Arguments.of(
                "group and style",
                ordinary,
                SimultaneousChange("g1", "s1", "o0", listOf("g1", "o0", "s1"), listOf("g0")),
            ),
            Arguments.of(
                "group and own",
                ordinary,
                SimultaneousChange("g1", "s0", "o1", listOf("g1", "o1", "s0"), listOf("g0")),
            ),
            Arguments.of(
                "style and own",
                ordinary,
                SimultaneousChange("g0", "s1", "o1", listOf("g0", "o1", "s1"), emptyList(), publications = 2),
            ),
            Arguments.of(
                "group, style and own",
                ordinary,
                SimultaneousChange("g1", "s1", "o1", listOf("g1", "o1", "s1"), listOf("g0")),
            ),
        )
    }

    private fun styleLayoutChanges(): List<Arguments> {
        val replacing = ordinaryContent(ReplacingChangeMarkProperty)
        val styleAdded: @Composable (
            Boolean,
            String,
            String,
            String,
        ) -> Unit = { changed, group, own, style ->
            StyledHost(
                style,
                ChangeMarkProperty,
                modifier =
                    if (changed) {
                        SwingModifier.styleable(PlainProbeContainer) {
                            provideNestedStyle(Probes) { ChangeMarkProperty.provide(LocalChangeMark.currentValue) }
                        }
                    } else {
                        SwingModifier
                    },
            ) {
                VirtualSwingNode(SwingModifier.mark(group)) { ProbedLabel(SwingModifier.mark(own, slot = 3)) }
            }
        }
        return listOf(
            Arguments.of(
                "group, with a style added",
                styleAdded,
                SimultaneousChange("g1", "s1", "o0", listOf("g1", "o0", "s1"), listOf("g0"), publications = 1),
            ),
            Arguments.of(
                "group and style of the group's key",
                replacing,
                SimultaneousChange("g1", "s1", "o0", listOf("o0", "s1"), listOf("g0", "g1")),
            ),
            Arguments.of(
                "own, with a style of the group's key",
                replacing,
                SimultaneousChange("g1", "s0", "o1", listOf("o1", "s0"), listOf("g0", "g1")),
            ),
            Arguments.of(
                "group only, with a style of the group's key",
                replacing,
                SimultaneousChange("g1", "s0", "o0", listOf("o0", "s0"), listOf("g0", "g1")),
            ),
        )
    }

    private fun layoutNodeChanges(): List<Arguments> {
        val layoutNode: @Composable (
            Boolean,
            String,
            String,
            String,
        ) -> Unit = { _, group, own, style ->
            StyledHost(style, ChangeMarkProperty) {
                VirtualSwingNode(SwingModifier.mark(group)) {
                    ProbedLabel(SwingModifier then ChangeNodeMark(own))
                }
            }
        }
        return listOf(
            Arguments.of(
                "layout node",
                layoutNode,
                SimultaneousChange("g1", "s0", "o1", listOf("g1", "o1", "s0"), listOf("g0")),
            ),
        )
    }

    private fun relocatedChanges(): List<Arguments> {
        val relocated: @Composable (
            Boolean,
            String,
            String,
            String,
        ) -> Unit = { changed, group, own, style ->
            val label =
                remember {
                    movableContentOf<String> { value -> ProbedLabel(SwingModifier.mark(value, slot = 3)) }
                }
            SwingNode(
                factory = { ChangeHost() },
                modifier = SwingModifier.testTag("departing"),
            ) { VirtualSwingNode(SwingModifier.mark("old")) { if (!changed) label(own) } }
            StyledHost(style, ChangeMarkProperty) {
                VirtualSwingNode(SwingModifier.mark(group)) { if (changed) label(own) }
            }
        }
        return listOf(
            Arguments.of(
                "relocated with own change",
                relocated,
                SimultaneousChange("g1", "s1", "o1", listOf("g1", "o1", "s1"), listOf("g0", "old")),
            ),
            Arguments.of(
                "relocated without own change",
                relocated,
                SimultaneousChange("g1", "s1", "o0", listOf("g1", "o0", "s1"), listOf("g0", "old")),
            ),
        )
    }

    private fun ordinaryContent(
        property: SwingStyleProperty<String>,
    ): @Composable (Boolean, String, String, String) -> Unit = { _, group, own, style ->
        StyledHost(style, property) {
            VirtualSwingNode(SwingModifier.mark(group)) { ProbedLabel(SwingModifier.mark(own, slot = 3)) }
        }
    }
}

private val ChangeProtocol: ParentProtocol<Container> = MeasurementLayoutManager.parentProtocol("measuring parent")

private interface TaggedChange {
    val tag: String
}

/** A declaration to the measuring parent, replaced by the next one of its [slot]. */
private data class ChangeMark(
    override val tag: String,
    val slot: Any,
    override val inheritable: Boolean,
    val protocol: ParentProtocol<Container>,
) : ParentLayoutElement,
    TaggedChange {
    override val declaredValues: Map<String, Any?> get() =
        mapOf(
            "tag" to tag,
            "slot" to slot,
            "inheritable" to inheritable,
            "protocol" to protocol,
        )

    override val parentProtocol: ParentProtocol<*> get() = protocol

    override val key: Any get() = slot
}

private data class ChangeNodeMark(
    val tag: String,
    override val key: Any = ChangeNodeMark::class.java,
    override val additive: Boolean = false,
    override val inheritable: Boolean = false,
    override val parentProtocol: ParentProtocol<*> = ChangeProtocol,
) : ParentLayoutNodeElement<ChangeNodeMarkNode>() {
    override val declaredValues: Map<String, Any?> get() =
        mapOf(
            "tag" to tag,
            "key" to key,
            "additive" to additive,
            "inheritable" to inheritable,
            "parentProtocol" to parentProtocol,
        )

    override fun create(): ChangeNodeMarkNode = ChangeNodeMarkNode(this)

    override fun update(node: ChangeNodeMarkNode) {
        node.declaration = this
    }
}

private class ChangeNodeMarkNode(
    var declaration: ChangeNodeMark,
) : ParentLayoutNode(),
    TaggedChange {
    override val tag: String get() = declaration.tag
    override val parentProtocol: ParentProtocol<*> get() = declaration.parentProtocol
    override val inheritable: Boolean get() = declaration.inheritable
}

/** A container whose layout records each child's declaration. */
private class ChangeHost(
    val recording: RecordingMeasurementLayout = RecordingMeasurementLayout(FlowLayout()),
) : JPanel(recording)

private fun RecordingMeasurementLayout.tagsOf(component: Component): List<String> =
    elementsOf(component).map { (it as TaggedChange).tag }

private val LayoutDeclaration.tags: List<String> get() = elements.map { (it as TaggedChange).tag }

private fun SwingModifier.mark(
    tag: String,
    slot: Int = 1,
    protocol: ParentProtocol<Container> = ChangeProtocol,
): SwingModifier = this then ChangeMark(tag, slot, inheritable = false, protocol)

/**
 * The style value [StyledHost] provides to the nested style of its panel, read inside the style. A static local, so a
 * change replaces the locals map of the nodes below it, and the batch resolves their styles again once it has applied
 * every node.
 */
private val LocalChangeMark = staticCompositionLocalOf { "none" }

/** The modifier of [StyledHost]'s panel: a nested style declaring [property] with the value of [LocalChangeMark]. */
private fun SwingModifier.providedMarkStyle(property: SwingStyleProperty<String>): SwingModifier =
    styleable(PlainProbeContainer) {
        provideNestedStyle(Probes) { property.provide(LocalChangeMark.currentValue) }
    }

/** Provides [style] to a nested style whose value is read from a composition local, under a [ChangeHost]. */
@Composable
private fun StyledHost(
    style: String,
    property: SwingStyleProperty<String>,
    modifier: SwingModifier = SwingModifier.providedMarkStyle(property),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalChangeMark provides style) {
        Panel(modifier = modifier) {
            TaggedChangeHost(content)
        }
    }
}

/** A [ChangeHost] that [hostOf] finds by its tag and that hosts [content]. */
@Composable
private fun TaggedChangeHost(content: @Composable () -> Unit) {
    SwingNode(factory = { ChangeHost() }, modifier = SwingModifier.testTag("styled-host"), content = content)
}

/** [StyledHost] over a [ChangeHost] that takes the [layout] the test supplies. */
@Composable
private fun OwnedStyledHost(
    layout: LayoutManager,
    style: String,
    property: SwingStyleProperty<String>,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalChangeMark provides style) {
        Panel(modifier = SwingModifier.providedMarkStyle(property)) {
            LayoutChangeHost(layout, content)
        }
    }
}

/** A [ChangeHost] that takes the [layout] the test supplies and hosts [content]. */
@Composable
private fun LayoutChangeHost(
    layout: LayoutManager,
    content: @Composable () -> Unit,
) {
    SwingNode(factory = { ChangeHost() }, update = { set(layout) { this.layout = it } }, content = content)
}

private fun ComposeSwingTest.hostOf(): ChangeHost = onNodeWithTag("styled-host").fetch<ChangeHost>()

/** Declares `ChangeMark(value, 2)`. */
private val ChangeMarkProperty = stylePropertyOf<String> { ChangeMark(it, 2, false, ChangeProtocol) }

/** Declares `ChangeMark(value, 1)`, the key [mark] gives an element by default. */
private val ReplacingChangeMarkProperty = stylePropertyOf<String> { ChangeMark(it, 1, false, ChangeProtocol) }

/** Declares `ChangeNodeMark(value)`, a layout node. */
private val ChangeNodeProperty = stylePropertyOf<String> { ChangeNodeMark(it) }

/** A label of [text] that takes the style the enclosing panels provide for [Probes]. */
@Composable
private fun ProbedLabel(
    modifier: SwingModifier = SwingModifier,
    text: String = "a",
) {
    SwingNode(
        factory = { JLabel() },
        modifier = modifier.styleable(NestedProbe, SwingStyle),
        update = { set(text) { this.text = it } },
    )
}

/** Changes the one property of a mark's resolution that [property] names. */
private fun resolutionChange(
    property: String,
    alternate: ParentProtocol<Container>,
): (ChangeNodeMark) -> ChangeNodeMark = when (property) {
    "key" -> { mark -> mark.copy(key = 4) }
    "additive" -> { mark -> mark.copy(additive = true) }
    "protocol" -> { mark -> mark.copy(parentProtocol = alternate) }
    else -> { mark -> mark.copy(inheritable = true) }
}

/** A recording layout that also keeps the tags each declaration carried as it was received. */
private class ChangeSnapshottingLayout : RecordingMeasurementLayout(FlowLayout()) {
    val received: MutableList<List<String>> = mutableListOf()

    override fun declareComponentLayout(
        component: Component,
        parentData: Any?,
        elements: List<ParentLayoutElement>,
    ) {
        received += elements.map { (it as TaggedChange).tag }
        super.declareComponentLayout(component, parentData, elements)
    }
}
