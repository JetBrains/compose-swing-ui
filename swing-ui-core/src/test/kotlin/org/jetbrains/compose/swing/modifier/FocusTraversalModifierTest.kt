// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.core.SwingRecomposer
import org.jetbrains.compose.swing.countTests
import org.jetbrains.compose.swing.fixtures.modifier.interaction.FocusTraversalIndexFixture
import org.jetbrains.compose.swing.fixtures.modifier.interaction.OrderedFocusTraversalFixture
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.interaction.focusTraversalIndex
import org.jetbrains.compose.swing.modifier.interaction.orderedFocusTraversal
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.rawSwingTests
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.SwingMatcher.Companion.isOfType
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.onChild
import org.jetbrains.compose.swing.test.onWindowWithTitle
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.window.Window
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.TestFactory
import java.awt.ComponentOrientation
import java.awt.GraphicsEnvironment
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JRadioButton
import javax.swing.JTextField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import java.awt.Button as AwtButton
import java.awt.Panel as AwtPanel

private const val FORM_TITLE = "focus-traversal-form"
private const val PANEL_TAG = "panel"

/** Realizes [content] in a window, so the components under test have a peer for the focus cycle. */
private fun ComposeSwingTest.setFormContent(content: @Composable () -> Unit) {
    setContent {
        Window(onCloseRequest = {}, title = FORM_TITLE, visible = true) { content() }
    }
}

/**
 * Behavioral tests for the focus-traversal modifiers. They drive the real `FocusTraversalPolicy` the
 * container installs and assert the observable Swing wiring rather than the modifier's internal records.
 *
 * Traversal is Swing's, so every case that needs a stop to be judged realizes a window: a component with
 * no peer is never a focus stop, whatever else is declared for it.
 */
class FocusTraversalModifierTest {
    @Test
    fun orderedFocusTraversalVisitsChildrenByIndex() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                TextField("third", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(30))
                TextField("first", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(10))
                TextField("second", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(20))
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val first = form.onNodeWithText("first").fetch<JTextField>()
        val second = form.onNodeWithText("second").fetch<JTextField>()
        val third = form.onNodeWithText("third").fetch<JTextField>()

        // Despite the declaration order (third, first, second), the policy orders by index.
        assertSame(first, policy.getFirstComponent(panel), "the lowest index starts the traversal order")
        assertSame(second, policy.getComponentAfter(panel, first), "index 20 should follow index 10")
        assertSame(third, policy.getComponentAfter(panel, second), "index 30 should follow index 20")
        assertSame(third, policy.getLastComponent(panel), "the highest index ends the traversal order")
    }

    @Test
    fun eachOrderedContainerIsGivenItsOwnFocusTraversalPolicy() = runComposeSwingTest {
        setContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag("panelA").orderedFocusTraversal()) {
                TextField("", onValueChange = {})
            }
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag("panelB").orderedFocusTraversal()) {
                TextField("", onValueChange = {})
            }
        }
        val a = onNodeWithTag("panelA").fetch<JPanel>()
        val b = onNodeWithTag("panelB").fetch<JPanel>()

        // Swing writes the cycle root's ComponentOrientation into the policy's comparator on each query, so
        // the policy is state of the one container it serves.
        assertNotSame(a.focusTraversalPolicy, b.focusTraversalPolicy, "each container must get its own policy")
    }

    @Test
    fun orderedFocusTraversalRestoresPolicyOnRemoval() = runComposeSwingTest {
        var ordered by mutableStateOf(true)
        setContent {
            Panel(
                PanelLayout.Flow(),
                modifier =
                    SwingModifier.testTag(PANEL_TAG).let {
                        if (ordered) it.orderedFocusTraversal() else it
                    },
            ) {
                TextField("", onValueChange = {})
            }
        }
        // A bare panel is not a focus cycle root and inherits its container's policy; the modifier
        // makes it one and installs the index-order policy.
        val before = onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        assertTrue(before.isFocusCycleRoot, "the modifier should make the panel a focus cycle root")
        assertTrue(before.isFocusTraversalPolicyProvider, "the modifier should make the panel a policy provider")
        val installed = before.focusTraversalPolicy

        ordered = false
        awaitIdle()

        val after = onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        assertFalse(after.isFocusCycleRoot, "removing the modifier should restore the pre-modifier cycle-root flag")
        assertFalse(
            after.isFocusTraversalPolicyProvider,
            "removing the modifier should restore the pre-modifier policy-provider flag",
        )
        assertNotSame(
            installed,
            after.focusTraversalPolicy,
            "removing the modifier should restore the pre-modifier traversal policy",
        )
    }

    @Test
    fun removingOrderedFocusTraversalLeavesAContainerInheritingAPolicyAgain() = runComposeSwingTest {
        // A container that is a focus cycle root but holds no policy of its own answers with the policy
        // it inherits, so what it reports before the modifier is not a policy to hand back to it.
        var ordered by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = { JPanel().apply { isFocusCycleRoot = true } },
                modifier = if (ordered) SwingModifier.orderedFocusTraversal() else SwingModifier,
            ) {
                TextField("", onValueChange = {})
            }
        }
        val cycleRoot = onRoot().onChild().assertIsOfType<JPanel>().fetch()
        assertFalse(cycleRoot.isFocusTraversalPolicySet, "the container should hold no policy of its own")
        assertNotNull(cycleRoot.focusTraversalPolicy, "a cycle root answers with the policy it inherits")

        ordered = true
        awaitIdle()
        ordered = false
        awaitIdle()

        assertFalse(
            cycleRoot.isFocusTraversalPolicySet,
            "removing the modifier should leave the container carrying no policy of its own",
        )
    }

    @Test
    fun aFormWithNoPeerHasNoTraversalOrder() = runSwingTest {
        // A form composed into a container standing in no window has no peer, and a component with no
        // peer cannot be given the keyboard.
        val form = JPanel()
        val recomposer = SwingRecomposer.create(form)
        val mounted =
            form.setContent(parent = recomposer.compositionContext) {
                Panel(PanelLayout.Flow(), modifier = SwingModifier.orderedFocusTraversal()) {
                    TextField("", onValueChange = {})
                }
            }
        try {
            val panel = form.getComponent(0) as JPanel
            val field = panel.getComponent(0) as JTextField
            val policy = panel.focusTraversalPolicy

            assertFalse(field.isDisplayable, "an unrealized form has no peer")
            assertNull(policy.getFirstComponent(panel), "a form with no peer has no first component")
            assertNull(policy.getLastComponent(panel), "a form with no peer has no last component")
            assertNull(policy.getComponentAfter(panel, field), "a control with no peer is not stepped to")
        } finally {
            mounted.dispose()
            recomposer.dispose()
        }
    }

    @Test
    fun orderedFocusTraversalWrapsAroundInBothDirections() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                TextField("first", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(10))
                TextField("second", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(20))
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val first = form.onNodeWithText("first").fetch<JTextField>()
        val second = form.onNodeWithText("second").fetch<JTextField>()

        assertSame(first, policy.getComponentAfter(panel, second), "the order should wrap forward to the first")
        assertSame(second, policy.getComponentBefore(panel, first), "the order should wrap backward to the last")
        assertSame(first, policy.getComponentBefore(panel, second), "the previous of the second is the first")
        assertSame(first, policy.getDefaultComponent(panel), "the default component is the first in the order")
    }

    @Test
    fun unindexedChildrenFollowIndexedOnesInOnScreenOrder() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Border(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                TextField("right", onValueChange = {}, modifier = SwingModifier.east())
                TextField("indexed", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(5))
                TextField("left", onValueChange = {}, modifier = SwingModifier.west())
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val indexed = form.onNodeWithText("indexed").fetch<JTextField>()
        val right = form.onNodeWithText("right").fetch<JTextField>()
        val left = form.onNodeWithText("left").fetch<JTextField>()

        assertSame(indexed, policy.getFirstComponent(panel), "an indexed child is visited before un-indexed ones")
        assertSame(left, policy.getComponentAfter(panel, indexed), "un-indexed children follow the indexed ones")
        assertSame(right, policy.getComponentAfter(panel, left), "un-indexed children keep their on-screen order")
        assertSame(right, policy.getLastComponent(panel), "the rightmost un-indexed child ends the order")
    }

    @Test
    fun unindexedChildrenReadRowsInTheContainersOrientation() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(
                PanelLayout.Flow(),
                modifier =
                    SwingModifier
                        .orderedFocusTraversal()
                        .property(ComponentProperties.componentOrientation, ComponentOrientation.RIGHT_TO_LEFT),
            ) {
                TextField("right", onValueChange = {})
                TextField("middle", onValueChange = {})
                TextField("left", onValueChange = {})
            }
        }

        assertTabOrder("right", "middle", "left", "right")
    }

    @Test
    fun orderedFocusTraversalAddedLaterInterleavesNestedChildrenByIndex() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        var ordered by mutableStateOf(false)
        setFormContent {
            Panel(
                PanelLayout.Flow(),
                modifier = if (ordered) SwingModifier.orderedFocusTraversal() else SwingModifier,
            ) {
                Panel(PanelLayout.Flow()) {
                    TextField("a", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(0))
                    TextField("b", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(2))
                }
                TextField("c", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(1))
            }
        }
        assertTabOrder("a", "b", "c", "a")

        ordered = true
        awaitIdle()
        assertTabOrder("a", "c", "b", "a")

        ordered = false
        awaitIdle()
        assertTabOrder("a", "b", "c", "a")
    }

    @Test
    fun disabledAndInvisibleChildrenAreSkipped() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                TextField(
                    "off",
                    onValueChange = {},
                    modifier = SwingModifier.focusTraversalIndex(10).property(ComponentProperties.enabled, false),
                )
                TextField(
                    "hidden",
                    onValueChange = {},
                    modifier = SwingModifier.focusTraversalIndex(20).property(ComponentProperties.visible, false),
                )
                TextField("live", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(30))
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val live = form.onNodeWithText("live").fetch<JTextField>()

        // Only a child that can actually take focus takes part in the order, so the sole reachable
        // child is both the first and the last, and stepping from it returns to itself.
        assertSame(live, policy.getFirstComponent(panel), "a disabled or invisible child cannot start the order")
        assertSame(live, policy.getLastComponent(panel), "a disabled or invisible child cannot end the order")
        assertSame(live, policy.getComponentAfter(panel, live), "a single reachable child cycles to itself")
    }

    @Test
    fun aControlUnderADisabledHeavyweightContainerIsSkipped() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                SwingNode(factory = { AwtPanel().apply { isEnabled = false } }) {
                    TextField("", onValueChange = {}, columns = 5)
                }
                Button("OK", onClick = { })
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val ok = form.onNodeWithText("OK").fetch<JButton>()
        val heavyweight = form.onNode(isOfType<AwtPanel>()).fetch<AwtPanel>()
        val nested = form.onNode(isOfType<JTextField>()).fetch<JTextField>()

        // Disabling a heavyweight container disables everything the window system draws inside it, so
        // its content cannot be given the keyboard and never joins the order. A lightweight container
        // does not disable its children, and Swing keeps those in the order.
        assertFalse(heavyweight.isLightweight, "the case needs a heavyweight container to disable")
        assertTrue(nested.isEnabled, "the nested control is disabled through its container only")
        assertSame(ok, policy.getFirstComponent(panel), "content under a disabled heavyweight cannot start the order")
        assertSame(ok, policy.getLastComponent(panel), "content under a disabled heavyweight cannot end the order")
    }

    @Test
    fun aRawAwtControlIsATraversalStop() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                SwingNode(factory = { AwtButton("raw") })
                Button("OK", onClick = { })
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val ok = form.onNodeWithText("OK").fetch<JButton>()
        val raw = form.onNode(isOfType<AwtButton>()).fetch<AwtButton>()

        // A control that is not a Swing component carries no Swing key bindings, and the window system
        // is asked about it instead. An AWT button reports itself focusable, so Tab stops on it exactly
        // as it does in a hand-written form.
        assertSame(raw, policy.getFirstComponent(panel), "a raw AWT control is a stop")
        assertSame(ok, policy.getComponentAfter(panel, raw), "the Swing control follows it")
    }

    @Test
    fun descendantsOfNestedContainersJoinTheOrder() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                TextField("outer", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(20))
                Panel {
                    TextField("nested", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(10))
                }
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val nested = form.onNodeWithText("nested").fetch<JTextField>()
        val outer = form.onNodeWithText("outer").fetch<JTextField>()

        // The order spans the whole cycle: a grandchild takes its indexed place among the top-level ones.
        assertSame(nested, policy.getFirstComponent(panel), "a nested child joins the order at its index")
        assertSame(outer, policy.getComponentAfter(panel, nested), "the order interleaves nesting levels by index")
    }

    @Test
    fun aNestedCycleRootIsEnteredAsAWhole() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag("outerPanel").orderedFocusTraversal()) {
                TextField("outer", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(20))
                Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag("innerPanel").orderedFocusTraversal()) {
                    TextField("inner", onValueChange = {}, modifier = SwingModifier.focusTraversalIndex(10))
                }
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val outerPanel = form.onNodeWithTag("outerPanel").fetch<JPanel>()
        val innerPanel = form.onNodeWithTag("innerPanel").fetch<JPanel>()
        val outer = form.onNodeWithText("outer").fetch<JTextField>()
        val inner = form.onNodeWithText("inner").fetch<JTextField>()
        val outerPolicy = outerPanel.focusTraversalPolicy

        // A nested ordered container owns its children's traversal: they are not stops of the outer
        // order, which steps to the container as a whole and hands the position on to the policy it
        // owns. A container takes the earliest index declared inside it, so the group is entered where
        // its first member asked to be.
        assertSame(inner, outerPolicy.getFirstComponent(outerPanel), "the outer order enters the nested container")
        assertSame(outer, outerPolicy.getLastComponent(outerPanel), "the outer container's own control ends it")
        assertSame(
            inner,
            innerPanel.focusTraversalPolicy.getFirstComponent(innerPanel),
            "the nested root traverses its own child",
        )
    }

    @Test
    fun aContainerWithoutFocusableChildrenHasNoTraversalOrder() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                Label("caption", modifier = SwingModifier.property(ComponentProperties.focusable, false))
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val caption = form.onNodeWithText("caption").fetch<JLabel>()

        assertNull(policy.getFirstComponent(panel), "a container with no focusable child has no first component")
        assertNull(policy.getLastComponent(panel), "a container with no focusable child has no last component")
        assertNull(policy.getComponentAfter(panel, caption), "there is nothing to step forward to")
        assertNull(policy.getComponentBefore(panel, caption), "there is nothing to step back to")
    }

    @Test
    fun focusableModifierLeavesComponentReachableForTraversal() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                Button(
                    "A",
                    onClick = { },
                    modifier = SwingModifier.focusTraversalIndex(1).property(ComponentProperties.focusable, true),
                )
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val a = form.onNodeWithText("A").fetch<JButton>()
        assertSame(
            a,
            panel.focusTraversalPolicy.getFirstComponent(panel),
            "a control declared focusable is a stop of the order",
        )
    }

    @Test
    fun captionsAndLayoutContainersAreNotTraversalStops() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                Label("Name:")
                Panel {
                    TextField("name", onValueChange = {})
                }
                Button("OK", onClick = { })
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val field = form.onNodeWithText("name").fetch<JTextField>()
        val ok = form.onNodeWithText("OK").fetch<JButton>()

        // Tabbing visits only the real controls; the caption and the nested layout panel are stepped over.
        assertSame(field, policy.getFirstComponent(panel), "the text field is the first control")
        assertSame(ok, policy.getComponentAfter(panel, field), "the button follows the text field directly")
        assertSame(field, policy.getComponentAfter(panel, ok), "traversal wraps back to the first control")
        assertSame(ok, policy.getLastComponent(panel), "the button is the last control")
    }

    @Test
    fun declaredFocusabilityOverridesTheDefaultJudgement() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                Label("Legend", modifier = SwingModifier.property(ComponentProperties.focusable, true))
                Button(
                    "Skipped",
                    onClick = { },
                    modifier = SwingModifier.property(ComponentProperties.focusable, false),
                )
                Button("OK", onClick = { })
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val legend = form.onNodeWithText("Legend").fetch<JLabel>()
        val ok = form.onNodeWithText("OK").fetch<JButton>()

        assertSame(legend, policy.getFirstComponent(panel), "the label declared focusable is a stop")
        assertSame(ok, policy.getComponentAfter(panel, legend), "the button declared non-focusable is skipped")
        assertSame(ok, policy.getLastComponent(panel), "only the label and the remaining button are stops")
    }

    @Test
    fun aDeclaredFocusableChildStillHasToBeAbleToTakeFocus() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                Label(
                    "Legend",
                    modifier =
                        SwingModifier
                            .property(ComponentProperties.focusable, true)
                            .property(ComponentProperties.enabled, false),
                )
                Button("OK", onClick = { })
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val ok = form.onNodeWithText("OK").fetch<JButton>()

        // The declaration decides whether a component counts as a control, not whether the keyboard can
        // reach it: a disabled one stays out of the order either way.
        assertSame(ok, policy.getFirstComponent(panel), "a disabled child declared focusable is still skipped")
        assertSame(ok, policy.getLastComponent(panel), "it cannot end the order either")
    }

    @Test
    fun disabledAndInvisibleControlsAreSkipped() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                Button("A", onClick = { })
                Button("B", onClick = { }, modifier = SwingModifier.property(ComponentProperties.enabled, false))
                Button("C", onClick = { }, modifier = SwingModifier.property(ComponentProperties.visible, false))
                Button("D", onClick = { })
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val a = form.onNodeWithText("A").fetch<JButton>()
        val d = form.onNodeWithText("D").fetch<JButton>()

        assertSame(a, policy.getFirstComponent(panel), "the first reachable button starts the order")
        assertSame(d, policy.getComponentAfter(panel, a), "the disabled and invisible buttons are skipped")
        assertSame(a, policy.getComponentBefore(panel, d), "backward traversal skips them as well")
    }

    @Test
    fun onlyToggleButtonsCompeteToBeTheirGroupsEntryPoint() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        val group = ButtonGroup()
        val push = JButton("push")
        val firstOption = JRadioButton("first")
        val secondOption = JRadioButton("second")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                SwingNode(factory = { push.also(group::add) })
                SwingNode(factory = { firstOption.also(group::add) })
                SwingNode(factory = { secondOption.also(group::add) })
            }
        }
        val panel = onWindowWithTitle(FORM_TITLE).onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy

        // Tab enters a group of toggle buttons once, at its first member, and the arrow keys move
        // within it. Only toggle buttons take part in that: an ordinary button sharing the group is a
        // stop in its own right and does not stand in for the group.
        assertSame(push, policy.getFirstComponent(panel), "an ordinary button in a group is a stop of its own")
        assertSame(firstOption, policy.getComponentAfter(panel, push), "the first toggle button is the entry point")
        assertSame(firstOption, policy.getLastComponent(panel), "the remaining toggle buttons are not stops")
    }

    @Test
    fun steppingBackwardFromAComponentOutsideTheOrderContinuesFromItsEnd() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setFormContent {
            Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(PANEL_TAG).orderedFocusTraversal()) {
                Button("A", onClick = { })
                Button("B", onClick = { })
                Button("C", onClick = { })
                Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag("group")) {}
            }
        }
        val form = onWindowWithTitle(FORM_TITLE)
        val panel = form.onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        val policy = panel.focusTraversalPolicy
        val c = form.onNodeWithText("C").fetch<JButton>()
        val group = form.onNodeWithTag("group").fetch<JPanel>()

        assertNotSame(group, policy.getFirstComponent(panel), "a layout container is not a stop")
        assertSame(
            c,
            policy.getComponentBefore(panel, group),
            "stepping back from outside the order resumes at its last stop",
        )
    }

    @TestFactory
    fun focusTraversalIndexRawSwing() = FocusTraversalIndexFixture.rawSwingTests()

    @TestFactory
    fun focusTraversalIndexCounts() = FocusTraversalIndexFixture.countTests()

    @TestFactory
    fun orderedFocusTraversalRawSwing() = OrderedFocusTraversalFixture.rawSwingTests()

    @TestFactory
    fun orderedFocusTraversalCounts() = OrderedFocusTraversalFixture.countTests()
}

/** Asserts that Tab after Tab from the control reading the first of [texts] reaches the ones after it, in order. */
private fun ComposeSwingTest.assertTabOrder(vararg texts: String) {
    var control = onWindowWithTitle(FORM_TITLE).onNodeWithText(texts.first()).fetch()
    val reached =
        List(texts.size) { index ->
            if (index > 0) {
                val root = control.focusCycleRootAncestor
                control = root.focusTraversalPolicy.getComponentAfter(root, control)
            }
            (control as? JTextField)?.text ?: control.toString()
        }
    assertEquals(texts.toList(), reached, "the traversal did not reach the controls in order")
}
