// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.layout

import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.ExistingSwingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.onChild
import org.jetbrains.compose.swing.test.interaction.onChildAt
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import java.awt.LayoutManager
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val CLAIMED_REQUIREMENT_REFUSAL =
    "TestRequirement requires its parent to be an AcceptingHost child, but this ExistingSwingNode configures a " +
        "JLabel its parent JPanel placed, so the requirement cannot be checked. Declare it where the " +
        "parent builds the component."

@OptIn(SwingComponentLibraryApi::class)
class ParentRequirementElementTest {
    @Test
    fun requirementCannotAlsoBeLayoutElement() = runComposeSwingTest {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                setContent {
                    Label("child", modifier = SwingModifier then RequirementAndLayoutElement)
                }
            }

        assertEquals(
            "org.jetbrains.compose.swing.layout.RequirementAndLayoutElement is a parent requirement and " +
                "cannot also be a layout element, parent data, a slot or a SwingModifier.NodeElement.",
            failure.message,
        )
    }

    @Test
    fun requirementCannotAlsoBeNodeElement() = runComposeSwingTest {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                setContent {
                    SwingNode(factory = { JPanel() }) {
                        Label("child", modifier = SwingModifier then RequirementAndNodeElement)
                    }
                }
            }

        assertEquals(
            "org.jetbrains.compose.swing.layout.RequirementAndNodeElement is a parent requirement and " +
                "cannot also be a layout element, parent data, a slot or a SwingModifier.NodeElement.",
            failure.message,
        )
    }

    @Test
    fun acceptedParentAddsTheComponent() = runComposeSwingTest {
        setContent {
            SwingNode(factory = { AcceptingHost() }) {
                Label("child", modifier = SwingModifier then TestRequirement)
            }
        }

        onRoot().onChild().assertIsOfType<AcceptingHost>().assertProperty(1) { componentCount }
        onRoot().onChild().onChild().assertTextEquals("child")
    }

    @Test
    fun refusingParentDoesNotAddTheComponent() = runComposeSwingTest {
        CountingPanel.added = 0
        val failure =
            assertFailsWith<IllegalStateException> {
                setContent {
                    SwingNode(factory = { CountingPanel() }) {
                        Label("child", modifier = SwingModifier then TestRequirement)
                    }
                }
            }

        assertEquals(
            "TestRequirement can be declared only on an AcceptingHost child, but the actual host is JPanel.",
            failure.message,
        )
        assertEquals(0, CountingPanel.added)
    }

    @Test
    fun claimedChildRefusesRequirementEvenUnderAParentItsProtocolAccepts() = runComposeSwingTest {
        val failure =
            assertFailsWith<IllegalStateException> {
                setContent {
                    SwingNode(factory = { AcceptingClaimHost() }) {
                        ExistingSwingNode(
                            claim = AcceptingClaimHost::child,
                            modifier = SwingModifier then TestRequirement,
                        )
                    }
                }
            }

        assertEquals(CLAIMED_REQUIREMENT_REFUSAL, failure.message)
    }

    @Test
    fun claimedChildAddingRequirementLaterIsRefused() = runComposeSwingTest {
        var required by mutableStateOf(false)
        setContent {
            SwingNode(factory = { AcceptingClaimHost() }) {
                ExistingSwingNode(
                    claim = AcceptingClaimHost::child,
                    modifier = if (required) SwingModifier then TestRequirement else SwingModifier,
                )
            }
        }

        required = true
        val failure = assertFailsWith<IllegalStateException> { awaitIdle() }

        assertEquals(CLAIMED_REQUIREMENT_REFUSAL, failure.message)
    }

    @Test
    fun movingToARefusingParentIsRefused() = runComposeSwingTest {
        var moved by mutableStateOf(false)
        setContent {
            val content =
                remember { movableContentOf { Label("child", modifier = SwingModifier then TestRequirement) } }
            SwingNode(factory = { AcceptingHost() }) { if (!moved) content() }
            SwingNode(factory = { JPanel() }) { if (moved) content() }
        }

        moved = true
        assertFailsWith<IllegalStateException> { awaitIdle() }
        onRoot().onChildAt(1).assertIsOfType<JPanel>().assertProperty(0) { componentCount }
    }

    @Test
    fun movingToAnotherAcceptingParentKeepsTheComponent() = runComposeSwingTest {
        var moved by mutableStateOf(false)
        setContent {
            val content =
                remember { movableContentOf { Label("child", modifier = SwingModifier then TestRequirement) } }
            SwingNode(factory = { AcceptingHost() }) { if (!moved) content() }
            SwingNode(factory = { AcceptingHost() }) { if (moved) content() }
        }
        val child = onRoot().onChildAt(0).onChild().fetch<JLabel>()

        moved = true
        awaitIdle()

        onRoot().onChildAt(0).assertIsOfType<AcceptingHost>().assertProperty(0) { componentCount }
        assertSame(child, onRoot().onChildAt(1).onChild().fetch<JLabel>())
    }

    @Test
    fun withdrawingTheRequirementAllowsMovingToARefusingParent() = runComposeSwingTest {
        var required by mutableStateOf(true)
        var moved by mutableStateOf(false)
        setContent {
            val content =
                remember {
                    movableContentOf<Boolean> { requireParent ->
                        Label(
                            "child",
                            modifier = if (requireParent) SwingModifier then TestRequirement else SwingModifier,
                        )
                    }
                }
            SwingNode(factory = { AcceptingHost() }) { if (!moved) content(required) }
            SwingNode(factory = { JPanel() }) { if (moved) content(required) }
        }
        val child = onRoot().onChildAt(0).onChild().fetch<JLabel>()
        required = false
        awaitIdle()

        moved = true
        awaitIdle()

        assertSame(child, onRoot().onChildAt(1).onChild().fetch<JLabel>())
    }

    @Test
    fun requirementIsNotDeliveredToTheMeasurementLayout() = runComposeSwingTest {
        val layout = RecordingMeasurementLayout()
        setContent {
            SwingNode(factory = { AcceptingHost(layout) }) {
                Label("child", modifier = SwingModifier then TestRequirement then TestLayoutElement)
            }
        }

        assertTrue(layout.declarations.isNotEmpty())
        assertTrue(layout.declarations.all { it.elements == listOf(TestLayoutElement) && it.parentData == null })
    }

    @Test
    fun requirementInstallsNoSlotOrParentData() = runComposeSwingTest {
        val layout = RecordingMeasurementLayout()
        val content =
            SlotAttachment<AcceptingHost> { host, child, index ->
                val release: () -> Unit = { host.remove(child) }
                host.add(child, index)
                release
            }
        setContent {
            SwingNode(
                factory = { AcceptingHost(layout) },
                childPlacement = ChildPlacement.Slots.withContent("other region", content = content),
            ) {
                Label("child", modifier = SwingModifier then TestRequirement)
            }
        }

        onRoot().onChild().assertIsOfType<AcceptingHost>().assertProperty(1) { componentCount }
        assertTrue(layout.declarations.isNotEmpty())
        assertTrue(layout.declarations.all { it.elements.isEmpty() && it.parentData == null })
    }

    @Test
    fun addingRequirementToAttachedNodeUnderRefusingParentIsRefused() = runComposeSwingTest {
        var required by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel() }) {
                Label("child", modifier = if (required) SwingModifier then TestRequirement else SwingModifier)
            }
        }

        required = true
        assertFailsWith<IllegalStateException> { awaitIdle() }
        onRoot().onChild().assertIsOfType<JPanel>().assertProperty(1) { componentCount }
    }
}

private open class AcceptingHost(
    layout: LayoutManager? = null,
) : JPanel(layout)

private class AcceptingClaimHost : AcceptingHost() {
    val child = JLabel("child").also { add(it) }
}

@OptIn(SwingComponentLibraryApi::class)
private data object RequirementAndLayoutElement : ParentRequirementElement, ParentLayoutElement {
    override val name: String get() = "requirementAndLayout"
    override val parentProtocol: ParentProtocol<*> = parentProtocolOf<AcceptingHost>("an AcceptingHost child")
}

@OptIn(SwingComponentLibraryApi::class)
private data object RequirementAndNodeElement :
    SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>(),
    ParentRequirementElement {
    override val key: Any get() = javaClass
    override val additive: Boolean get() = false
    override val name: String get() = "requirementAndNode"
    override val parentProtocol: ParentProtocol<*> = parentProtocolOf<AcceptingHost>("an AcceptingHost child")
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): SwingModifier.ComponentNode<Component> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<Component>): Unit = Unit
}

@OptIn(SwingComponentLibraryApi::class)
private data object TestRequirement : ParentRequirementElement {
    override val name: String get() = "TestRequirement"
    override val parentProtocol: ParentProtocol<*> = parentProtocolOf<AcceptingHost>("an AcceptingHost child")
}

@OptIn(SwingComponentLibraryApi::class)
private data object TestLayoutElement : ParentLayoutElement {
    override val name: String get() = "testLayout"
    override val parentProtocol: ParentProtocol<*> = MeasurementLayoutManager.parentProtocol("measurement layout")
}

/** A refusing host that counts the children Swing adds to any instance of it. */
private class CountingPanel : JPanel() {
    override fun addImpl(
        comp: Component,
        constraints: Any?,
        index: Int,
    ) {
        added++
        super.addImpl(comp, constraints, index)
    }

    companion object {
        var added = 0
    }
}
