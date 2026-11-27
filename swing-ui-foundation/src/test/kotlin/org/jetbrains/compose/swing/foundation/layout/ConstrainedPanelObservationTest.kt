// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.DisposableHandle
import org.jetbrains.compose.swing.annotations.SwingComposable
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.layout.PanelScope
import org.jetbrains.compose.swing.foundation.graphics.Brush
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.onParent
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.test.screenshot.captureToImage
import org.jetbrains.compose.swing.withRecordedRepaints
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics
import java.awt.GraphicsEnvironment
import java.awt.Insets
import java.awt.Rectangle
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.border.Border
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.compose.swing.setContent as setSwingContent

/** A [Layout] panel tracks the state its layout and paint read while a node holding it is attached. */
class ConstrainedPanelObservationTest {
    @Test
    fun aStateReadInATopLevelChildsMeasureMeasuresItAgain() =
        runComposeSwingTest {
            val width = mutableIntStateOf(10)
            val panel = hostedPanel()
            panel.setContent {
                Box(
                    modifier =
                        SwingModifier.wrapContentSize(Alignment.TopStart).testTag("child").layout { measurable, _ ->
                            val placeable = measurable.measure(Constraints(width.intValue, width.intValue, 10, 10))
                            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                        },
                )
            }
            awaitIdle()

            width.intValue = 30
            awaitIdle()

            onNodeWithTag("child").assertProperty(30, "a changed measure read measures the child again") { this.width }
        }

    @Test
    fun aStateReadInATopLevelChildsPlacementPlacesItAgain() =
        runComposeSwingTest {
            val x = mutableIntStateOf(0)
            val panel = hostedPanel()
            panel.setContent {
                Box(
                    modifier =
                        SwingModifier.wrapContentSize(Alignment.TopStart).testTag("child").layout { measurable, _ ->
                            val placeable = measurable.measure(Constraints(10, 10, 10, 10))
                            layout(placeable.width, placeable.height) { placeable.place(x.intValue, 0) }
                        },
                )
            }
            awaitIdle()

            x.intValue = 7
            awaitIdle()

            // The 10 px child is centered in a panel with no room, at -5, and the read moves it 7.
            onNodeWithTag("child").assertProperty(2, "a changed placement read places the child again") { this.x }
        }

    @Test
    fun aTopLevelOffsetChangePlacesTheChildAgain() =
        runComposeSwingTest {
            var x by mutableIntStateOf(0)
            val panel = hostedPanel()
            panel.setContent { Box(modifier = SwingModifier.testTag("child").offset(x = x)) }
            awaitIdle()

            x = 7
            awaitIdle()

            onNodeWithTag("child").assertProperty(7, "a changed offset places the child again") { this.x }
        }

    @Test
    fun aStateReadInThePanelsPolicyMeasuresItAgain() =
        runComposeSwingTest {
            val width = mutableIntStateOf(10)
            val panel = hostedPanel(WidthPolicy(width))
            panel.setContent { Box(modifier = SwingModifier.testTag("child")) }
            awaitIdle()

            width.intValue = 30
            awaitIdle()

            onNodeWithTag("child").assertProperty(
                Rectangle(0, 0, 30, 10),
                "a changed policy read measures the panel again",
            ) { bounds }
        }

    @Test
    fun aPanelLaidOutBeforeItHostsContentTracksItsPolicyOnceItDoes() =
        runComposeSwingTest {
            val width = mutableIntStateOf(10)
            val panel = hostedPanel(WidthPolicy(width))
            awaitIdle()
            panel.setSwingContent {}
            awaitIdle()

            width.intValue = 30
            awaitIdle()

            assertEquals(
                30,
                panel.preferredSize.width,
                "the policy reports its changed read once the panel hosts content",
            )
        }

    @Test
    fun disposingTheContentStopsTrackingThePanelsReads() =
        runComposeSwingTest {
            val width = mutableIntStateOf(10)
            val panel = hostedPanel(WidthPolicy(width))
            val content = panel.setContent { Box() }
            awaitIdle()
            width.intValue = 20
            awaitIdle()
            assertEquals(20, panel.preferredSize.width, "the policy reports its changed read while the content is set")

            content.dispose()
            awaitIdle()
            width.intValue = 30
            awaitIdle()

            assertTrue(panel.isValid, "a read after the content is disposed invalidates nothing")
            assertEquals(20, panel.preferredSize.width, "and the panel keeps the report it had")
        }

    @Test
    fun aLayoutPanelKeepsTrackingAfterTheContentItHostsIsDisposed() =
        runComposeSwingTest {
            val width = mutableIntStateOf(10)
            val policy = WidthPolicy(width)
            setContent {
                Column(modifier = SwingModifier.styleable { preferredSize(300, 200) }) {
                    Layout(policy, modifier = SwingModifier.testTag("panel"))
                }
            }
            awaitIdle()
            val panel = onNodeWithTag("panel").fetch<ConstrainedPanel>()
            panel.setContent { Box() }.dispose()
            awaitIdle()

            width.intValue = 30
            awaitIdle()

            assertEquals(30, panel.width, "the node Layout declared still tracks the policy's reads")
        }

    @Test
    fun aLayoutPanelHostingContentKeepsTrackingAfterLayoutReleasesIt() =
        runComposeSwingTest {
            val width = mutableIntStateOf(10)
            val policy = WidthPolicy(width)
            var declared by mutableStateOf(true)
            setContent {
                Column(modifier = SwingModifier.styleable { preferredSize(300, 200) }) {
                    if (declared) Layout(policy, modifier = SwingModifier.testTag("panel"))
                    SwingNode(
                        factory = { JPanel(BorderLayout()) },
                        modifier = SwingModifier.testTag(HOST_TAG).styleable { preferredSize(300, 100) },
                    )
                }
            }
            awaitIdle()
            val host = onNodeWithTag(HOST_TAG).fetch<JPanel>()
            val panel = onNodeWithTag("panel").fetch<ConstrainedPanel>()
            val content = panel.setContent { Box(modifier = SwingModifier.testTag("child")) }
            try {
                awaitIdle()
                declared = false
                awaitIdle()
                host.add(panel)
                host.revalidate()
                awaitIdle()

                width.intValue = 30
                awaitIdle()

                onNodeWithTag("child").assertProperty(
                    Rectangle(0, 0, 30, 10),
                    "the node its content is rooted at still tracks the policy's reads",
                ) { bounds }
            } finally {
                content.dispose()
            }
        }

    @Test
    fun aPanelHostingContentKeepsTrackingAfterEveryNodeDeclaringItIsReleased() =
        runComposeSwingTest {
            val width = mutableIntStateOf(10)
            val policy = WidthPolicy(width)
            var inRow by mutableStateOf(false)
            var declared by mutableStateOf(true)
            var mounted by mutableStateOf(false)
            setContent {
                val mounts = rememberContentMounts()
                val declaration =
                    remember {
                        movableContentOf {
                            MountedPanelNode(mounts, mounted, policy, SwingModifier.testTag(PANEL_TAG)) {
                                Box(modifier = SwingModifier.testTag("child"))
                            }
                        }
                    }
                Column(modifier = SwingModifier.styleable { preferredSize(300, 200) }) {
                    if (declared) {
                        if (inRow) Row { declaration() } else Box { declaration() }
                    }
                    SwingNode(
                        factory = { JPanel(BorderLayout()) },
                        modifier = SwingModifier.testTag(HOST_TAG).styleable { preferredSize(300, 100) },
                    )
                }
            }
            awaitIdle()
            val panel = onNodeWithTag(PANEL_TAG).fetch<ConstrainedPanel>()
            val host = onNodeWithTag(HOST_TAG).fetch<JPanel>()
            mounted = true
            awaitIdle()
            inRow = true
            awaitIdle()
            declared = false
            awaitIdle()
            host.add(panel)
            host.revalidate()
            awaitIdle()

            width.intValue = 30
            awaitIdle()

            onNodeWithTag("child").assertProperty(
                Rectangle(0, 0, 30, 10),
                "the node its content is rooted at still tracks the policy's reads",
            ) { bounds }
        }

    @Test
    fun aPanelIsNeitherLaidOutNorPaintedAgainWhenANodeThatRecordsNothingLeaves() =
        runComposeSwingTest {
            val shared = SharedPanel()
            setContent(shared.content)
            awaitIdle()
            val panel = onNodeWithTag(PANEL_TAG).fetch<JComponent>()
            onNodeWithTag(PANEL_TAG).captureToImage()
            // The declared node attached first, so it records; the root of this content does not.
            shared.extraRoot = true
            awaitIdle()

            withRecordedRepaints { repaints ->
                shared.extraRoot = false
                awaitIdle()

                assertEquals(0, repaints.repaintsOf(panel), "the first node still records the paint reads")
                assertEquals(0, repaints.relayoutsOver(panel), "the first node still records the layout reads")
            }
        }

    @Test
    fun movedPanelKeepsAttachedPolicyReadsObserved() = assertMovedRead(MoveRead("attached policy"))

    @Test
    fun movedPanelKeepsPolicyReadsAfterRecordingRootDisposal() =
        assertMovedRead(MoveRead("policy after recording root disposal", recordingRootLeaves = true))

    @Test
    fun nestedMovedPanelKeepsPolicyReadsAfterSourceDisposal() =
        assertMovedRead(MoveRead("nested policy after disposal", nested = true))

    @Test
    fun nestedMovedPanelKeepsPaintReadsAfterSourceDisposal() =
        assertMovedRead(MoveRead("nested paint after disposal", nested = true, paint = true))

    @Test
    fun movedPanelRecordsPaintReadsAgainAfterMoving() =
        assertMovedRead(MoveRead("paint after recording node moves", paint = true))

    private fun assertMovedRead(scenario: MoveRead) =
        runComposeSwingTest {
            val moved = MovablePanel(scenario.nested)
            setContent(moved.content)
            awaitIdle()
            val panel = onNodeWithTag(PANEL_TAG).fetch<JComponent>()
            // The declared node records; an extra content root does not.
            if (scenario.recordingRootLeaves || (scenario.paint && !scenario.nested)) {
                moved.extraRoot = true
                awaitIdle()
            }
            if (scenario.paint) {
                assertMovedPaintRead(scenario, moved, panel)
            } else {
                moved.inOuter = true
                awaitIdle()
                if (scenario.recordingRootLeaves) {
                    moved.extraRoot = false
                    awaitIdle()
                    assertTrue(panel.isValid, "${scenario.name}: recording root disposal preserves validity")
                }
                if (scenario.nested) assertMovedPanelAttached(moved, panel, scenario.name)
                moved.width.intValue = 30
                Snapshot.sendApplyNotifications()
                assertFalse(panel.isValid, "${scenario.name}: changed policy read invalidates")
                if (scenario.nested || scenario.recordingRootLeaves) {
                    awaitIdle()
                    assertEquals(30, panel.preferredSize.width, scenario.name)
                }
            }
        }

    private suspend fun ComposeSwingTest.assertMovedPanelAttached(
        moved: MovablePanel,
        panel: JComponent,
        name: String,
    ) {
        moved.mounted = false
        awaitIdle()
        assertSame(panel, onNodeWithTag(PANEL_TAG).fetch<JComponent>(), name)
        assertTrue(panel.isValid, name)
    }

    private suspend fun ComposeSwingTest.assertMovedPaintRead(
        scenario: MoveRead,
        moved: MovablePanel,
        panel: JComponent,
    ) {
        if (scenario.nested) {
            moved.inOuter = true
            awaitIdle()
            assertMovedPanelAttached(moved, panel, scenario.name)
        }
        onNodeWithTag(PANEL_TAG).captureToImage()
        withRecordedRepaints { repaints ->
            if (!scenario.nested) {
                moved.inOuter = true
                awaitIdle()
                assertTrue(repaints.repaintsOf(panel) > 0, "${scenario.name}: the move drops the recorded paint reads")
                onNodeWithTag(PANEL_TAG).captureToImage()
                repaints.forget()
            }
            moved.color = Color.BLUE
            Snapshot.sendApplyNotifications()
            assertTrue(repaints.repaintsOf(panel) > 0, "${scenario.name}: changed paint read repaints")
            assertEquals(0, repaints.relayoutsOver(panel), "${scenario.name}: paint-only change preserves layout")
        }
    }

    private class MoveRead(
        val name: String,
        val nested: Boolean = false,
        val paint: Boolean = false,
        val recordingRootLeaves: Boolean = false,
    )

    @Test
    fun aPolicyReadIsObservedOnceANodeHoldsAPanelThatWasLaidOutWithoutOne() =
        runComposeSwingTest {
            val shared = SharedPanel()
            setContent(shared.content)
            awaitIdle()
            val panel = onNodeWithTag(PANEL_TAG).fetch<JComponent>()
            val parent = panel.parent
            shared.declaredFirst = false
            awaitIdle()
            parent.add(panel)
            panel.revalidate()
            awaitIdle()
            assertTrue(panel.isValid, "the panel was laid out while no node held it")

            val handle = panel.setSwingContent {}
            awaitIdle()
            shared.width.intValue = 30
            Snapshot.sendApplyNotifications()

            assertFalse(panel.isValid, "a policy read changing after a node attached invalidates the panel")
            handle.dispose()
        }

    @Test
    fun aPanelKeepsMeasuringAgainUnderItsDeclarationOnceItMovesOutOfAContentRoot() =
        runComposeSwingTest {
            val width = mutableIntStateOf(10)
            var inOuter by mutableStateOf(false)
            var mounted by mutableStateOf(true)
            setContent {
                val context = rememberCompositionContext()
                val declaration =
                    remember {
                        movableContentOf {
                            SwingNode(
                                factory = { ConstrainedPanel(WidthPolicy(width)) },
                                modifier = SwingModifier.testTag(PANEL_TAG),
                            )
                        }
                    }
                MountedHost(SwingModifier.testTag("first"), mounted, context) { if (!inOuter) declaration() }
                if (inOuter) declaration()
            }
            awaitIdle()
            val panel = onNodeWithTag(PANEL_TAG).fetch<ConstrainedPanel>()
            inOuter = true
            awaitIdle()
            mounted = false
            awaitIdle()

            width.intValue = 30
            awaitIdle()

            assertEquals(30, panel.preferredSize.width, "a changed policy read is reported under the moved declaration")
        }

    // The subject is a component whose content was composed before a node declared it.
    // The node adopts a raw panel built outside the composition to check which node it paints under.
    @Suppress("SwingNodeFactoryReusesComponent")
    @Test
    fun aPanelKeepsPaintingAgainUnderTheNodeDeclaringItOnceItsContentIsDisposed() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            var color by mutableStateOf(Color.RED)
            val panel = ConstrainedPanel()
            panel.border =
                object : Border {
                    override fun paintBorder(
                        c: Component,
                        g: Graphics,
                        x: Int,
                        y: Int,
                        width: Int,
                        height: Int,
                    ) {
                        g.color = color
                        g.drawRect(x, y, width - 1, height - 1)
                    }

                    override fun getBorderInsets(c: Component) = Insets(1, 1, 1, 1)

                    override fun isBorderOpaque() = false
                }
            var declared by mutableStateOf(false)
            lateinit var context: CompositionContext
            setWindowContent {
                context = rememberCompositionContext()
                SwingNode(factory = { JPanel(BorderLayout()) }) { if (declared) SwingNode(factory = { panel }) }
            }
            // Set before any node declares the panel, the content's node is the one the panel paints under.
            val content = panel.setContent(parent = context) {}
            declared = true
            awaitIdle()
            content.dispose()
            awaitIdle()

            color = Color.BLUE
            Snapshot.sendApplyNotifications()

            assertEquals(
                Rectangle(0, 0, panel.width, panel.height),
                panel.dirtyRegion(),
                "a changed paint read repaints the panel",
            )
        }

    @Test
    fun minimumWidthHookKeepsItsStateReadObserved() =
        assertIntrinsicRead("minimum width", Dimension(60, 100)) { Dimension(minIntrinsicWidth(100), 100) }

    @Test
    fun preferredWidthHookKeepsItsStateReadObserved() =
        assertIntrinsicRead("preferred width", Dimension(60, 100)) { Dimension(maxIntrinsicWidth(100), 100) }

    @Test
    fun minimumHeightHookKeepsItsStateReadObserved() =
        assertIntrinsicRead("minimum height", Dimension(100, 60)) { Dimension(100, minIntrinsicHeight(100)) }

    @Test
    fun preferredHeightHookKeepsItsStateReadObserved() =
        assertIntrinsicRead("preferred height", Dimension(100, 60)) { Dimension(100, maxIntrinsicHeight(100)) }

    private fun assertIntrinsicRead(
        name: String,
        expected: Dimension,
        sizeOf: Constrainable.() -> Dimension,
    ) = runComposeSwingTest {
        val extent = mutableIntStateOf(40)
        setContent {
            SwingNode(
                factory = {
                    JPanel(
                        ScriptedStockLayout(
                            sizeOf = { (it.components.firstOrNull() as? Constrainable)?.sizeOf() ?: Dimension() },
                        ) { panel, _ -> (panel as? Constrainable)?.let { panel.bounds = Rectangle(it.sizeOf()) } },
                    )
                },
                modifier = SwingModifier,
            ) {
                Layout(
                    ScriptedMeasurePolicy(
                        minimumWidth = { extent.intValue },
                        preferredWidth = { extent.intValue },
                        minimumHeight = { extent.intValue },
                        preferredHeight = { extent.intValue },
                    ),
                )
            }
        }
        val parent = onNodeOfType<ConstrainedPanel>().onParent().fetch<JPanel>()
        parent.revalidate()
        awaitIdle()
        extent.intValue = 60
        awaitIdle()
        onNodeOfType<ConstrainedPanel>().assertProperty(
            expected,
            "$name: a changed intrinsic read sizes the panel again",
        ) { this.size }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("heightReads")
    internal fun heightsReadAtAGrantedWidthFollowOnlyTheStateTheirStockParentConsumes(scenario: HeightRead) {
        runComposeSwingTest {
            val least = mutableIntStateOf(40)
            val preferred = mutableIntStateOf(80)
            val policy =
                ScriptedMeasurePolicy(
                    minimumWidth = { 50 },
                    preferredWidth = { 50 },
                    minimumHeight = {
                        if (it == 50 && scenario.read != Read.SharedAtNaturalWidth) 40 else least.intValue
                    },
                    preferredHeight = {
                        if (scenario.read == Read.Shared ||
                            scenario.read == Read.SharedAtNaturalWidth ||
                            scenario.read == Read.MinimumWithPreferredAtGrantedWidth
                        ) {
                            if (it == 50 && scenario.read != Read.SharedAtNaturalWidth) 80 else 2 * least.intValue
                        } else if (it == 50) {
                            80
                        } else {
                            preferred.intValue
                        }
                    },
                )
            setContent { scenario.slot(300) { Layout(policy, SwingModifier.placed().testTag(PANEL_TAG)) } }
            val panel = onNodeWithTag(PANEL_TAG).fetch<ConstrainedPanel>()
            assertEquals(Dimension(300, scenario.initial), panel.size, "${scenario.name}: initial grant")
            observePreferences(panel, scenario.read)
            settleWithPaint()
            assertEquals(Dimension(300, scenario.initial), panel.size, "${scenario.name}: after paint")
            val changedState = if (scenario.read == Read.Preferred) preferred else least
            changedState.intValue = scenario.changed
            awaitIdle()
            assertEquals(
                Dimension(300, scenario.expected),
                panel.size,
                "${scenario.name}: changed state without paint",
            )
            if (scenario.read == Read.MinimumWithPreferredAtGrantedWidth) {
                assertEquals(
                    120,
                    queryPreferredHeight(panel),
                    "${scenario.name}: preferred query at granted width",
                )
                assertEquals(
                    Dimension(300, scenario.expected),
                    panel.size,
                    "${scenario.name}: direct query does not resize grant",
                )
            }
        }
    }

    private fun observePreferences(
        panel: ConstrainedPanel,
        read: Read,
    ) {
        when (read) {
            Read.Shared, Read.SharedAtNaturalWidth -> {
                panel.minimumSize = null
                panel.minimumSize
                panel.preferredSize = null
                panel.preferredSize
            }

            Read.Minimum, Read.MinimumWithPreferredAtGrantedWidth -> {
                panel.minimumSize = null
                panel.minimumSize
            }

            Read.Preferred -> {
                panel.preferredSize = null
                panel.preferredSize
            }
        }
    }

    private fun queryPreferredHeight(panel: ConstrainedPanel): Int {
        panel.preferredSize = null
        return panel.preferredSize.height
    }

    /** A panel standing in a stock parent that stretches it, built by the node and fetched from the tree. */
    private fun ComposeSwingTest.hostedPanel(policy: MeasurePolicy? = null): ConstrainedPanel {
        setContent {
            SwingNode(
                factory = {
                    JPanel(BorderLayout()).apply {
                        add(if (policy == null) ConstrainedPanel() else ConstrainedPanel(policy))
                    }
                },
            )
        }
        return onNodeOfType<ConstrainedPanel>().fetch()
    }

    internal enum class Read { Shared, Minimum, Preferred, SharedAtNaturalWidth, MinimumWithPreferredAtGrantedWidth }

    internal class HeightRead(
        val name: String,
        val slot: Slot,
        val initial: Int,
        val changed: Int,
        val expected: Int,
        val read: Read = Read.Minimum,
    )

    /** One [Layout] panel that can leave its declaration. */
    private class SharedPanel {
        val width: MutableIntState = mutableIntStateOf(10)
        private val policy = WidthPolicy(width)
        private val brush = Brush { _, _ -> Color.RED }
        var declaredFirst by mutableStateOf(true)
        var extraRoot by mutableStateOf(false)

        val content: @Composable () -> Unit = {
            Panel(PanelLayout.Border()) {
                if (declaredFirst) {
                    ToggledConstrainedHost(SwingModifier.panelModifier(brush), extraRoot, policy) {}
                }
            }
        }
    }

    /** One [Layout] panel that moves between this composition and the one a host of its own owns while [mounted]. */
    private class MovablePanel(
        nested: Boolean = false,
    ) {
        val width: MutableIntState = mutableIntStateOf(10)
        private val policy = WidthPolicy(width)
        var color: Color by mutableStateOf(Color.RED)
        private val brush = Brush { _, _ -> color }
        var inOuter by mutableStateOf(false)
        var mounted by mutableStateOf(true)
        var extraRoot by mutableStateOf(false)

        val content: @Composable () -> Unit = {
            val context = rememberCompositionContext()
            val movable =
                remember {
                    movableContentOf {
                        if (nested) {
                            Panel(PanelLayout.Border()) {
                                ToggledConstrainedHost(SwingModifier.panelModifier(brush), extraRoot, policy) {}
                            }
                        } else {
                            ToggledConstrainedHost(SwingModifier.panelModifier(brush), extraRoot, policy) {}
                        }
                    }
                }
            MountedHost(SwingModifier.testTag(HOST_TAG), mounted, context) { if (!inOuter) movable() }
            if (inOuter) movable()
        }
    }

    /** Takes the width it reads as the extent of the panel, 10 tall. */
    private class WidthPolicy(
        private val width: MutableIntState,
    ) : MeasurePolicy {
        override fun MeasureScope.measure(
            measurables: List<Measurable>,
            constraints: Constraints,
        ): MeasureResult {
            val extent = width.intValue
            val placeables = measurables.map { it.measure(Constraints(extent, extent, 10, 10)) }
            return layout(extent, 10) { placeables.forEach { it.place(0, 0) } }
        }
    }

    companion object {
        @JvmStatic
        fun heightReads(): List<Arguments> {
            val slots = swingParentSlots(emptyList())
            val shortGridBag = shortSlot(PanelLayout.GridBag) { HostedScope.GridBagPlacement(it) }
            val squeezedBox = shortSlot(PanelLayout.Box(BoxLayout.Y_AXIS)) { HostedScope.NoPlacement }
            val box = slots.getValue("BoxLayout Y_AXIS")
            val gridBag = slots.getValue("GridBagLayout fill HORIZONTAL")
            return listOf(
                HeightRead("BoxLayout shared heights", box, 80, 60, 120, read = Read.Shared),
                HeightRead("GridBag shared heights", gridBag, 80, 60, 120, read = Read.Shared),
                HeightRead(
                    "short GridBag shared heights",
                    shortGridBag,
                    40,
                    60,
                    60,
                    read = Read.SharedAtNaturalWidth,
                ),
                HeightRead("BoxLayout preferred", box, 80, 120, 120, read = Read.Preferred),
                HeightRead("BoxLayout minimum", box, 80, 60, 80),
                HeightRead(
                    "short GridBag minimum",
                    shortGridBag,
                    40,
                    60,
                    40,
                    read = Read.MinimumWithPreferredAtGrantedWidth,
                ),
                HeightRead("short GridBag preferred", shortGridBag, 40, 120, 40, read = Read.Preferred),
                // BoxLayout grants neither intrinsic height here, so establish both observations explicitly.
                HeightRead("squeezed BoxLayout shared heights", squeezedBox, 70, 100, 70, read = Read.Shared),
            ).map { Arguments.of(Named.of(it.name, it)) }
        }

        private fun <S : PanelScope> shortSlot(
            layout: PanelLayout<S>,
            placement: (S) -> HostedScope,
        ): Slot =
            { width, subject ->
                Panel(PanelLayout.Border(), style = { preferredSize(width, SLOT_HEIGHT) }) {
                    Panel(layout, modifier = SwingModifier.north(), style = { preferredSize(width, 70) }) {
                        placement(this).subject()
                    }
                }
            }

        private const val PANEL_TAG = "panel"
        private const val HOST_TAG = "host"

        private fun SwingModifier.panelModifier(brush: Brush): SwingModifier =
            testTag(PANEL_TAG).background(brush = brush)
    }
}

/** A panel that owns a nested composition of [content] under [parent] while [mounted], from its node to its release. */
@Composable
private fun MountedHost(
    modifier: SwingModifier,
    mounted: Boolean,
    parent: CompositionContext,
    content: @Composable () -> Unit,
) {
    val current = rememberUpdatedState(content)
    SwingNode(
        factory = { MountingPanel() },
        modifier = modifier,
        update = { set(mounted) { if (it) mount(parent) { current.value() } else unmount() } },
        onRelease = { unmount() },
    )
}

private class MountingPanel : JPanel(BorderLayout()) {
    private var mount: DisposableHandle? = null

    fun mount(
        parent: CompositionContext,
        content: @Composable () -> Unit,
    ) {
        unmount()
        mount = setSwingContent(parent = parent, content = content)
    }

    fun unmount() {
        mount?.dispose()
        mount = null
    }
}

/** Owns the nested compositions that panels declared under it mount, until it leaves the composition. */
private class ContentMounts : RememberObserver {
    private val mounts = mutableListOf<DisposableHandle>()

    fun mount(
        panel: ConstrainedPanel,
        content:
            @Composable @SwingComposable
            ConstrainedScope.() -> Unit,
    ) {
        mounts += panel.setContent(null, content)
    }

    override fun onRemembered() = Unit

    override fun onAbandoned() = onForgotten()

    override fun onForgotten() {
        mounts.forEach { it.dispose() }
        mounts.clear()
    }
}

@Composable
private fun rememberContentMounts(): ContentMounts = remember { ContentMounts() }

/** A panel that mounts [content] through [mounts] once [mounted], so the mount outlives the node that declared it. */
@Composable
private fun MountedPanelNode(
    mounts: ContentMounts,
    mounted: Boolean,
    measurePolicy: MeasurePolicy,
    modifier: SwingModifier,
    content:
        @Composable @SwingComposable
        ConstrainedScope.() -> Unit,
) {
    val latest = rememberUpdatedState(content)
    key(measurePolicy) {
        SwingNode(
            factory = { ConstrainedPanel(measurePolicy) },
            modifier = modifier,
            update = { set(mounted) { if (it) mounts.mount(this) { latest.value(this) } } },
        )
    }
}

/** A panel that owns a nested composition of [content] from its node to its release, while [mounted]. */
@Composable
private fun ToggledConstrainedHost(
    modifier: SwingModifier,
    mounted: Boolean,
    measurePolicy: MeasurePolicy,
    content:
        @Composable @SwingComposable
        ConstrainedScope.() -> Unit,
) {
    val latest = rememberUpdatedState(content)
    key(measurePolicy) {
        SwingNode(
            factory = { ToggledConstrainedPanel(measurePolicy) },
            modifier = modifier,
            update = { set(mounted) { if (it) mount { latest.value(this) } else unmount() } },
            onRelease = { unmount() },
        )
    }
}

private class ToggledConstrainedPanel(
    measurePolicy: MeasurePolicy,
) : ConstrainedPanel(measurePolicy) {
    private var mount: DisposableHandle? = null

    fun mount(
        content:
            @Composable @SwingComposable
            ConstrainedScope.() -> Unit,
    ) {
        unmount()
        mount = setContent(content = content)
    }

    fun unmount() {
        mount?.dispose()
        mount = null
    }
}
