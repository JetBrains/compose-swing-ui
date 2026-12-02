// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.ReusableContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.countTests
import org.jetbrains.compose.swing.fixtures.ComposableFixture
import org.jetbrains.compose.swing.fixtures.node.RememberMirrorStateFixture
import org.jetbrains.compose.swing.fixtures.node.SwingNodeContainerFixture
import org.jetbrains.compose.swing.fixtures.node.SwingNodeFixture
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.rawSwingTests
import org.jetbrains.compose.swing.style.ComponentStyleScope
import org.jetbrains.compose.swing.style.ContainerStyleScope
import org.jetbrains.compose.swing.style.FirstDescriptor
import org.jetbrains.compose.swing.style.PlainProbe
import org.jetbrains.compose.swing.style.ProbeFirst
import org.jetbrains.compose.swing.style.ProbeScope
import org.jetbrains.compose.swing.style.StyleProbe
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.SwingStyleKind
import org.jetbrains.compose.swing.style.background
import org.jetbrains.compose.swing.style.probeKind
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.SwingMatcher
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.onChildren
import org.jetbrains.compose.swing.test.interaction.onParent
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.TestFactory
import java.awt.Color
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Parameter-level coverage for the two [SwingNode] overloads - the primitive every wrapper is built
 * on. The component is built once from `factory` and then driven by `update` and by the `modifier`
 * chain applied after it, `onRelease` runs the block that was declared last, and the container
 * overload's `content` tracks the declaration that produced it.
 *
 * Every assertion reads the live Swing component the node holds.
 */
class SwingNodeTest {
    @Test
    fun aTrailingStyleOverridesTheCallerModifierAndAnEmptyStyleRestoresIt() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        var callerValue by mutableStateOf("modifier")
        val ownStyle = SwingStyle<ProbeScope> { ProbeFirst.provide("style") }
        setContent {
            SwingNode(
                factory = { StyleProbe() },
                modifier =
                    SwingModifier
                        .property(FirstDescriptor, callerValue)
                        .styleable(PlainProbe, if (styled) ownStyle else SwingStyle),
            )
        }

        onNodeOfType<StyleProbe>().assertProperty("style") { first }
        callerValue = "changed"
        awaitIdle()
        onNodeOfType<StyleProbe>().assertProperty("style") { first }
        styled = false
        awaitIdle()
        onNodeOfType<StyleProbe>().assertProperty("changed") { first }
        styled = true
        awaitIdle()
        onNodeOfType<StyleProbe>().assertProperty("style") { first }
    }

    @Test
    fun aStyleKindDefaultAppliesWithNoProviderAndYieldsToTheCallerStyleUntilItLeaves() = runComposeSwingTest {
        var default by mutableStateOf("kind default")
        var styled by mutableStateOf(false)
        setContent {
            val kind = remember { probeKind { ProbeFirst.provide(default) } }
            val callerStyle = remember { SwingStyle<ProbeScope> { ProbeFirst.provide("caller") } }
            SwingNode(
                factory = { StyleProbe() },
                modifier = SwingModifier.styleable(kind, if (styled) callerStyle else SwingStyle),
            )
        }

        onNodeOfType<StyleProbe>().assertProperty("kind default") { first }
        styled = true
        awaitIdle()
        onNodeOfType<StyleProbe>().assertProperty("caller") { first }

        default = "changed default"
        awaitIdle()
        onNodeOfType<StyleProbe>().assertProperty("caller", "the caller's style wins over a changed default") { first }

        styled = false
        awaitIdle()
        onNodeOfType<StyleProbe>()
            .assertProperty("changed default", "the kind's latest default shows once the caller's style is gone") {
                first
            }
    }

    @Test
    fun aChangedUpdateValueStandsOverAnEmptyOrUnchangedStyleUntilTheStyleChanges() = runComposeSwingTest {
        var updateColor by mutableStateOf(Color.RED)
        var styleColor by mutableStateOf(Color.BLUE)
        val emptyStyle = SwingStyle<ContainerStyleScope> {}
        setContent {
            SwingNode(factory = { JPanel() }) {
                SwingNode(
                    factory = { JLabel("empty") },
                    modifier = SwingModifier.styleable(emptyStyle),
                    update = { set(updateColor) { background = it } },
                )
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier = SwingModifier.styleable { background(styleColor) },
                    update = { set(updateColor) { background = it } },
                )
            }
        }

        val label = SwingMatcher.isOfType<JLabel>()
        val empty = onNode(label and SwingMatcher.hasText("empty"))
        val styled = onNode(label and SwingMatcher.hasText("styled"))
        empty.assertProperty(Color.RED) { background }
        styled.assertProperty(Color.BLUE) { background }

        updateColor = Color.GREEN
        awaitIdle()
        empty.assertProperty(Color.GREEN, "an empty style keeps a changed update value") { background }
        styled.assertProperty(Color.GREEN, "a changed update value stands over an unchanged style") { background }

        styleColor = Color.YELLOW
        awaitIdle()
        styled.assertProperty(Color.YELLOW, "a changed style contribution takes precedence") { background }
    }

    @Test
    fun aStyleOverridesACoreBackgroundModifierUntilRemoved() = runComposeSwingTest {
        var coreOn by mutableStateOf(false)
        var styleOn by mutableStateOf(false)
        var coreColor by mutableStateOf(Color.RED, referentialEqualityPolicy())
        var styleColor by mutableStateOf(Color.BLUE, referentialEqualityPolicy())
        setContent {
            SwingNode(factory = { JPanel().apply { background = Color.GREEN } }) {
                val core =
                    if (coreOn) SwingModifier.property(ComponentProperties.background, coreColor) else SwingModifier
                SwingNode(
                    factory = { BackgroundWriteCountingPanel().apply { background = null } },
                    modifier = if (styleOn) core.styleable { background(styleColor) } else core,
                )
            }
        }
        val mountedPanel = onNodeOfType<BackgroundWriteCountingPanel>().fetch<BackgroundWriteCountingPanel>()
        assertFalse(mountedPanel.isBackgroundSet)
        assertEquals(Color.GREEN, mountedPanel.background)

        coreOn = true
        styleOn = true
        awaitIdle()
        assertEquals(Color.BLUE, mountedPanel.background)

        val writes = mountedPanel.backgroundWrites
        coreColor = Color(Color.RED.rgb)
        styleColor = Color(Color.BLUE.rgb)
        awaitIdle()
        assertEquals(writes, mountedPanel.backgroundWrites)
        assertEquals(Color.BLUE, mountedPanel.background)

        styleOn = false
        awaitIdle()
        assertEquals(Color.RED, mountedPanel.background)

        coreOn = false
        awaitIdle()
        assertFalse(mountedPanel.isBackgroundSet)
        mountedPanel.parent.background = Color.YELLOW
        assertEquals(Color.YELLOW, mountedPanel.background)
    }

    @Test
    fun aTrailingStyleOverridesAStableEarlierStyleableAndAnEmptyStyleRestoresIt() = runComposeSwingTest {
        var declared by mutableStateOf(false)
        val kind = SwingStyleKind<ComponentStyleScope, Unit>({ base, _ -> base })
        val own = SwingStyle<ComponentStyleScope> { background(Color.RED) }
        val modifier = SwingModifier.styleable { background(Color.BLUE) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = modifier.styleable(kind, if (declared) own else SwingStyle),
            )
        }

        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }
        declared = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.RED) { background }
        declared = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }
    }

    @Test
    fun aStyleKindRequiringANarrowerTypeThanTheComponentIsRejectedWithNoPublisher() {
        val kind = SwingStyleKind<ComponentStyleScope, Unit>({ base, _ -> base }, SwingStyle, JLabel::class.java)
        val failure =
            assertFailsWith<IllegalArgumentException> {
                runComposeSwingTest {
                    setContent {
                        SwingNode(factory = { JPanel() }, modifier = SwingModifier.styleable(kind, SwingStyle))
                    }
                }
            }
        assertTrue("JLabel" in failure.message.orEmpty())
    }

    @Test
    fun theModifierIsAppliedAfterTheUpdateBlockOnBothOverloads() = runComposeSwingTest {
        var color by mutableStateOf(Color.BLUE)
        setContent {
            SwingNode(
                factory = { JPanel() },
                modifier = SwingModifier.styleable { background(color) },
                update = { set(Unit) { background = Color.RED } },
            ) {
                SwingNode(
                    factory = { JLabel() },
                    modifier = SwingModifier.styleable { background(color) },
                    update = { set(Unit) { background = Color.RED } },
                )
            }
        }

        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        val panel = label.parent as JPanel
        assertEquals(Color.BLUE, panel.background, "the container's chain overrides what its update block wrote")
        assertEquals(Color.BLUE, label.background, "the leaf's chain overrides what its update block wrote")

        color = Color.GREEN
        awaitIdle()
        assertEquals(Color.GREEN, panel.background, "a changed chain reaches the container")
        assertEquals(Color.GREEN, label.background, "a changed chain reaches the leaf")
    }

    @Test
    fun theComponentIsBuiltOnceAndKeptAcrossRecompositions() = runComposeSwingTest {
        var seed by mutableStateOf("built-from-first-seed")
        var tip by mutableStateOf("first")
        var builds = 0
        setContent {
            SwingNode(
                factory = {
                    builds++
                    JLabel(seed)
                },
                update = { set(tip) { this.toolTipText = it } },
            )
        }

        val label = onNodeOfType<JLabel>()
        val original = label.fetch()
        label.assertTextEquals("built-from-first-seed")

        // The factory is a one-shot builder, not a reactive parameter: a later seed neither rebuilds the
        // component nor edits it. A component whose properties must track state declares them in
        // `update`, which the tooltip here proves did run again.
        seed = "later-seed"
        tip = "second"
        awaitIdle()

        val recomposed = label.fetch()
        assertEquals("second", recomposed.toolTipText, "the node recomposed and applied its update block")
        assertEquals(1, builds, "the factory runs once for the node")
        assertSame(original, recomposed, "the node keeps the component the factory built")
        label.assertTextEquals("built-from-first-seed")
    }

    @Test
    fun theReleaseBlockThatRunsIsTheOneDeclaredLast() = runComposeSwingTest {
        var present by mutableStateOf(true)
        var second by mutableStateOf(false)
        val released = mutableListOf<String>()
        setContent {
            if (present) {
                SwingNode(
                    factory = { JLabel() },
                    onRelease = if (second) ({ released += "second" }) else ({ released += "first" }),
                )
            }
        }

        second = true
        awaitIdle()
        assertEquals(emptyList(), released, "a node still in the composition has not been released")

        present = false
        awaitIdle()
        assertEquals(listOf("second"), released, "the block that runs is the one declared last")
    }

    @Test
    fun droppingTheReleaseBlockLeavesNothingToRunAtDisposal() = runComposeSwingTest {
        var present by mutableStateOf(true)
        var releasing by mutableStateOf(true)
        var releases = 0
        setContent {
            if (present) {
                SwingNode(
                    factory = { JLabel() },
                    onRelease = if (releasing) ({ releases++ }) else null,
                )
            }
        }

        releasing = false
        awaitIdle()
        present = false
        awaitIdle()

        assertEquals(0, releases, "a release block replaced by null must not run when the node leaves")
    }

    @Test
    fun theContentFollowsTheDeclarationDrivingIt() = runComposeSwingTest {
        var second by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel() }) {
                Label(text = "first")
                if (second) Label(text = "second")
            }
        }

        // The host is the container the declared child ended up in.
        val host = onNodeWithText("first").onParent()
        val secondLabel = onNodeWithText("second")
        host.onChildren().assertCountEquals(1)
        secondLabel.assertDoesNotExist()

        second = true
        awaitIdle()
        host.onChildren().assertCountEquals(2)
        secondLabel.assertExists()

        second = false
        awaitIdle()
        host.onChildren().assertCountEquals(1)
        secondLabel.assertDoesNotExist()
    }

    @Test
    fun theContainerOverloadDrivesItsOwnComponentAndReleaseBlockToo() = runComposeSwingTest {
        var present by mutableStateOf(true)
        var tip by mutableStateOf<String?>("host")
        var builds = 0
        var releases = 0
        setContent {
            if (present) {
                SwingNode(
                    factory = {
                        builds++
                        JPanel()
                    },
                    update = { set(tip) { this.toolTipText = it } },
                    onRelease = { releases++ },
                ) {
                    Label(text = "child")
                }
            }
        }

        // The host is the container the declared child ended up in.
        val host = onNodeWithText("child").onParent()
        assertEquals("host", host.fetch<JPanel>().toolTipText, "the update block applies the initial value")

        tip = null
        awaitIdle()
        assertEquals(1, builds, "the factory runs once for the node")
        assertEquals(
            null,
            host.fetch<JPanel>().toolTipText,
            "the update block applies the value on the way back to null",
        )
        assertEquals(0, releases, "a node still in the composition has not been released")

        present = false
        awaitIdle()
        assertEquals(1, releases, "the release block runs when the node leaves the composition")
    }

    @Test
    fun theInitBlockRunsOnceAtCreationAndNotAgainOnRecomposition() = runComposeSwingTest {
        var text by mutableStateOf("first")
        var inits = 0
        setContent {
            SwingNode(
                factory = { JLabel() },
                update = {
                    set(text) { this.text = it }
                    init { inits++ }
                },
            )
        }

        assertEquals(1, inits, "the init block runs once when the node is built")

        text = "second"
        awaitIdle()
        assertEquals(1, inits, "the init block does not run again when the node recomposes")
    }

    @Test
    fun theInitBlockSeesWhatTheSetBlockAboveItAlreadyApplied() = runComposeSwingTest {
        var seenAtInit: String? = null
        setContent {
            SwingNode(
                factory = { JLabel() },
                update = {
                    set("built-by-set") { this.text = it }
                    init { seenAtInit = text }
                },
            )
        }

        onNodeOfType<JLabel>().assertTextEquals("built-by-set")
        assertEquals(
            "built-by-set",
            seenAtInit,
            "init declared after a set block runs after it, so it sees the value that set applied",
        )
    }

    @Test
    fun theInitBlockDeclaredFirstRunsBeforeTheSetBlockBelowIt() = runComposeSwingTest {
        var seenAtInit: String? = null
        setContent {
            SwingNode(
                factory = { JLabel() },
                update = {
                    init { seenAtInit = text }
                    set("built-by-set") { this.text = it }
                },
            )
        }

        onNodeOfType<JLabel>().assertTextEquals("built-by-set")
        assertEquals(
            "",
            seenAtInit,
            "the blocks run in the order the update lambda declares them, so an init declared first " +
                "sees the component as the factory built it",
        )
    }

    @Test
    fun aFreshComponentBuiltAfterAKeyChangeRunsInitAgain() = runComposeSwingTest {
        var reuseKey by mutableStateOf(0)
        var inits = 0
        setContent {
            ReusableContent(reuseKey) {
                SwingNode(
                    factory = { JLabel() },
                    update = { init { inits++ } },
                )
            }
        }

        assertEquals(1, inits, "the init block runs once for the component the first key builds")

        reuseKey = 1
        awaitIdle()

        assertEquals(2, inits, "a key change builds a fresh component and runs init again for it")
    }

    @Test
    fun theUpdateBlockSkipsTheCompositionThatBuiltTheComponent() = runComposeSwingTest {
        var text by mutableStateOf("first")
        val applied = mutableListOf<String>()
        setContent {
            SwingNode(
                factory = { JLabel("first") },
                update = {
                    update(text) {
                        applied += it
                        this.text = it
                    }
                },
            )
        }

        assertEquals(emptyList(), applied, "the factory already carried the first value, so nothing is applied")

        text = "second"
        awaitIdle()

        assertEquals(listOf("second"), applied, "a value that changed is applied")
    }

    @Test
    fun theReconcileBlockRunsOnEveryCompositionWhileASettledSetBlockDoesNot() = runComposeSwingTest {
        var tick by mutableStateOf(0)
        var reconciles = 0
        var settledApplications = 0
        var reconciledAgainst: JLabel? = null
        setContent {
            val declared = "tick $tick"
            SwingNode(
                factory = { JLabel() },
                update = {
                    set(declared) { this.toolTipText = it }
                    set(SETTLED) { settledApplications++ }
                    reconcile {
                        reconciles++
                        reconciledAgainst = this
                    }
                },
            )
        }

        val label = onNodeOfType<JLabel>().fetch()
        val reconciledAtMount = reconciles
        assertTrue(reconciledAtMount > 0, "the block runs on the composition that built the component")
        assertSame(label, reconciledAgainst, "the block runs against the typed component")
        assertEquals(1, settledApplications, "a set block applies its value once")

        tick = 1
        awaitIdle()

        assertEquals("tick 1", label.toolTipText, "the node recomposed")
        assertEquals(1, settledApplications, "a set block whose value did not change is skipped")
        assertTrue(reconciles > reconciledAtMount, "reconcile runs again, though nothing it reads changed")
    }

    @TestFactory
    fun swingNodeRawSwing() = SwingNodeFixture.rawSwingTests()

    @TestFactory
    fun swingNodeCounts() = SwingNodeFixture.countTests()

    @TestFactory
    fun swingNodeContainerRawSwing() = SwingNodeContainerFixture.rawSwingTests()

    @TestFactory
    fun swingNodeContainerCounts() = SwingNodeContainerFixture.countTests()

    @TestFactory
    fun rememberMirrorStateRawSwing() = RememberMirrorStateFixture.rawSwingTests()

    @TestFactory
    fun rememberMirrorStateCounts() = RememberMirrorStateFixture.countTests()

    @Test
    fun theCountChecksRejectSwingWorkDoneForEqualValues() {
        val failure =
            assertFailsWith<AssertionError> {
                RedundantRepaintFixture.countTests().forEach { it.executable.execute() }
            }
        assertContains(failure.message.orEmpty(), "must do no Swing work")
    }

    private class BackgroundWriteCountingPanel : JPanel() {
        var backgroundWrites = 0
            private set

        override fun setBackground(color: Color?) {
            backgroundWrites++
            super.setBackground(color)
        }
    }
}

/** The parameters [RedundantRepaintFixture] varies: the label's text. */
internal data class RedundantRepaintParameters(
    val text: String,
)

/** A pass of the composition that no other pass equals, so a block keyed on it runs on every recomposition. */
private class Pass

/**
 * A fixture that repaints on every recomposition, even for values equal to the ones it shows; it proves the
 * equal-values count check fails when a composable does Swing work that nothing changed. Its [Content] is not
 * skippable, so an equal copy of the values still reaches the node.
 */
internal object RedundantRepaintFixture : ComposableFixture<RedundantRepaintParameters, JLabel>(
    initial = RedundantRepaintParameters(text = "before"),
) {
    override val alternatives: List<RedundantRepaintParameters> = listOf(initial.copy(text = "after"))

    @Composable
    @NonRestartableComposable
    override fun Content(parameters: RedundantRepaintParameters) {
        val pass = Pass()
        SwingNode(
            factory = { JLabel() },
            update = {
                set(parameters.text) { text = it }
                update(pass) { repaint() }
            },
        )
    }

    override fun createRawSwing(): JLabel = JLabel()

    override fun updateRawSwing(
        component: JLabel,
        parameters: RedundantRepaintParameters,
    ) {
        component.text = parameters.text
        component.repaint()
    }
}

/** A value a `set` block is declared on that never changes, so it settles after the first composition. */
private const val SETTLED: String = "settled"
