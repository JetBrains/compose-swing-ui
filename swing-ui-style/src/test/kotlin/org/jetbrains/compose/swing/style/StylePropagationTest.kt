// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.Layer
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.menu.MenuItem
import org.jetbrains.compose.swing.components.style.Labels
import org.jetbrains.compose.swing.components.style.MenuItems
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.reconcileWithChildren
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.onWindowWithTitle
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.window.Dialog
import org.jetbrains.compose.swing.window.MenuBar
import org.jetbrains.compose.swing.window.Window
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.Font
import java.awt.GraphicsEnvironment
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.UIManager
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A nested style reaches what is composed inside the component that provides it. A style that reads a state reaches
 * them again when it changes. Popup and context menus, secondary windows, window menu bars and explicitly parented
 * subcompositions start a chain of their own.
 *
 * The window cases compose their peers `visible = false` and need a display, so they report SKIPPED headless.
 */
class StylePropagationTest {
    @Test
    fun aNewProviderRestylesAChildWhoseModifierAlsoChanges() = runComposeSwingTest {
        var providing by mutableStateOf(false)
        val provider = SwingStyle<ContainerStyleScope> { provideNestedStyle(AllComponents) { background(Color.RED) } }
        val childStyle = SwingStyle<SwingComponentStyleScope> { foreground(Color.GREEN) }
        setContent {
            Panel(style = if (providing) provider else SwingStyle) {
                SwingNode(
                    factory = { JLabel("child").apply { background = Color.BLUE } },
                    modifier =
                        SwingModifier
                            .styleable(TestNodeKind, childStyle)
                            .name(if (providing) "updated" else "original"),
                )
            }
        }
        onNodeOfType<JLabel>().apply {
            assertProperty(Color.GREEN) { foreground }
            assertProperty(Color.BLUE) { background }
        }

        providing = true
        awaitIdle()

        onNodeOfType<JLabel>().apply {
            assertProperty("updated") { name }
            assertProperty(Color.RED) { background }
        }
    }

    @Test
    fun aProvidersChangedStyleReachesADescendantBeforeTheParentSettles() = runComposeSwingTest {
        val local = staticCompositionLocalOf { "default" }
        var value by mutableStateOf("first")
        val seen = ArrayList<String?>()
        setContent {
            CompositionLocalProvider(local provides value) {
                SwingNode(
                    factory = { JPanel() },
                    modifier =
                        SwingModifier.styleable(PlainProbeContainer) {
                            provideNestedStyle(Probes) { ProbeFirst.provide(local.currentValue) }
                        },
                    update = {
                        reconcileWithChildren {
                            seen +=
                                component.components
                                    .filterIsInstance<StyleProbe>()
                                    .single()
                                    .first
                        }
                    },
                ) {
                    SwingNode(
                        factory = { StyleProbe() },
                        modifier = SwingModifier.styleable(NestedProbe, SwingStyle),
                    )
                }
            }
        }
        assertEquals(listOf<String?>("first"), seen)
        seen.clear()

        value = "next"
        awaitIdle()

        assertEquals(listOf<String?>("next"), seen)
    }

    @Test
    fun aProvidersStateChangeReachesADescendantInsideTheEventThatMadeIt() = runComposeSwingTest {
        var value by mutableStateOf("first")
        setContent {
            SwingNode(
                factory = { JPanel() },
                modifier =
                    SwingModifier.styleable(PlainProbeContainer) {
                        val provided = value
                        provideNestedStyle(Probes) { ProbeFirst.provide(provided) }
                    },
            ) {
                SwingNode(
                    factory = { StyleProbe("child") },
                    modifier = SwingModifier.styleable(NestedProbe, SwingStyle),
                )
            }
        }
        awaitIdle()
        onProbe("child").assertProperty("first") { first }

        value = "next"
        Snapshot.sendApplyNotifications()

        onProbe("child").assertProperty("next", "the descendant resolves in the event that changed it") { first }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun providerChangesReachAttachedThirdPartyLabels(replaceStyle: Boolean) = runComposeSwingTest {
        var providing by mutableStateOf(false)
        val provider = SwingStyle<ContainerStyleScope> { provideNestedStyle(Labels) { background(Color.RED) } }
        val conditional =
            SwingStyle<ContainerStyleScope> {
                if (providing) provideNestedStyle(Labels) { background(Color.RED) }
            }
        setContent {
            val style =
                if (replaceStyle) {
                    if (providing) provider else SwingStyle
                } else {
                    conditional
                }
            Panel(style = style) {
                SwingNode(
                    factory = { JLabel("second").apply { background = Color.BLUE } },
                    modifier = SwingModifier.styleable(TestLabelKind) { applyNestedStyle(Labels) },
                )
            }
        }
        providing = true
        awaitIdle()
        onNodeWithText("second").assertProperty(Color.RED) { background }

        providing = false
        awaitIdle()
        onNodeWithText("second").assertProperty(Color.BLUE) { background }

        providing = true
        awaitIdle()
        onNodeWithText("second").assertProperty(Color.RED) { background }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun inheritedAppearanceUpdatesAndRestores(replaceStyle: Boolean) = runComposeSwingTest {
        val serif = Font(Font.SERIF, Font.BOLD, 20)
        val mono = Font(Font.MONOSPACED, Font.PLAIN, 9)
        var color: Color? by mutableStateOf(null)
        var face: Font? by mutableStateOf(null)
        val style =
            SwingStyle<ContainerStyleScope> {
                color?.let { foreground(it) }
                face?.let { font(it) }
            }
        setContent { Panel(style = if (replaceStyle && color == null) SwingStyle else style) { Label("inherits") } }
        color = Color.ORANGE
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.ORANGE) { foreground }

        color = Color.RED
        face = serif
        awaitIdle()
        onNodeOfType<JLabel>().apply {
            assertProperty(Color.RED) { foreground }
            assertProperty(serif) { font }
        }

        color = Color.BLUE
        face = mono
        awaitIdle()
        onNodeOfType<JLabel>().apply {
            assertProperty(Color.BLUE) { foreground }
            assertProperty(mono) { font }
        }

        color = null
        face = null
        awaitIdle()
        val own = JLabel()
        onNodeOfType<JLabel>().apply {
            assertProperty(UIManager.getColor("Label.foreground")) { foreground }
            assertProperty(own.foreground) { foreground }
            assertProperty(own.font) { font }
        }
    }

    @Test
    fun providerChangesReachDescendantsThroughARawSwingNode() = runComposeSwingTest {
        var providing by mutableStateOf(false)
        setContent {
            Panel(style = { if (providing) provideNestedStyle(Labels) { background(Color.RED) } }) {
                SwingNode(factory = { JPanel() }) {
                    Panel(style = { provideNestedStyle(Labels) { foreground(Color.GREEN) } }) { Label("label") }
                }
            }
        }
        val original = UIManager.getColor("Label.background")
        onNodeOfType<JLabel>().apply {
            assertProperty(original) { background }
            assertProperty(Color.GREEN) { foreground }
        }

        providing = true
        awaitIdle()
        onNodeOfType<JLabel>().apply {
            assertProperty(Color.RED) { background }
            assertProperty(Color.GREEN) { foreground }
        }

        providing = false
        awaitIdle()
        onNodeOfType<JLabel>().apply {
            assertProperty(original) { background }
            assertProperty(Color.GREEN) { foreground }
        }
    }

    @Test
    fun aPanelThatStartsToProvideAKeyReachesALabelAlreadyAttachedAndRestoresItWhenItStops() = runComposeSwingTest {
        var providing by mutableStateOf(false)
        val provider = SwingStyle<ContainerStyleScope> { provideNestedStyle(Labels) { background(Color.RED) } }
        setContent { Panel(style = if (providing) provider else SwingStyle) { Label("label") } }
        val original = UIManager.getColor("Label.background")

        providing = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(
            Color.RED,
            "the key the panel now provides reaches the attached label",
        ) { background }

        providing = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(original, "the label's own background returns") { background }

        providing = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.RED, "the key reaches the label again") { background }
    }

    @Test
    fun anUnrelatedPropertyChangeKeepsTheProvidedStyleObserving() = runComposeSwingTest {
        var updates by mutableIntStateOf(0)
        var shade by mutableStateOf(Color.RED)
        val nameDescriptor =
            ComponentPropertyDescriptor<JLabel, String?>("name", { it.name }, { label, name -> label.name = name })
        setContent {
            Panel(style = { provideNestedStyle(Labels) { background(shade) } }) {
                Label("label", modifier = SwingModifier.property(nameDescriptor, "label $updates"))
            }
        }
        onNodeOfType<JLabel>().assertProperty(Color.RED, "the provided background reaches the label") { background }

        repeat(3) {
            updates++
            awaitIdle()
        }
        onNodeOfType<JLabel>().apply {
            assertProperty("label 3") { name }
            assertProperty(Color.RED) { background }
        }

        shade = Color.BLUE
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(
            Color.BLUE,
            "the provided block's state read restyles the label",
        ) { background }
    }

    @Test
    fun aPanelWhoseStyleReadsAStateThatDecidesToProvideAKeyReachesALabelAlreadyAttachedAndRestoresIt() =
        runComposeSwingTest {
            var providing by mutableStateOf(false)
            setContent {
                Panel(
                    style = {
                        if (providing) provideNestedStyle(Labels) { background(Color.RED) }
                    },
                ) { Label("label") }
            }
            val original = UIManager.getColor("Label.background")

            providing = true
            awaitIdle()
            onNodeOfType<JLabel>().assertProperty(
                Color.RED,
                "the key the state now makes the panel provide reaches the label",
            ) {
                background
            }

            providing = false
            awaitIdle()
            onNodeOfType<JLabel>().assertProperty(original, "the label's own background returns") { background }

            providing = true
            awaitIdle()
            onNodeOfType<JLabel>().assertProperty(Color.RED, "the key reaches the label again") { background }
        }

    @Test
    fun aPanelThatStartsToSetALocalReachesALabelAlreadyAttachedAndRestoresItWhenItStops() = runComposeSwingTest {
        var setting by mutableStateOf(false)
        val setter = SwingStyle<ContainerStyleScope> { foreground(Color.ORANGE) }
        setContent { Panel(style = if (setting) setter else SwingStyle) { Label("label") } }
        val original = UIManager.getColor("Label.foreground")

        setting = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(
            Color.ORANGE,
            "the local the panel now sets reaches the attached label",
        ) { foreground }

        setting = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(original, "the label's own foreground returns") { foreground }
    }

    @Test
    fun aLabelUnderAPanelThatAlreadyProvidesAKeyResolvesAgainWhenTheProvidedBlockReadsAChangedState() =
        runComposeSwingTest {
            var color by mutableStateOf(Color.RED)
            setContent {
                Panel(style = { provideNestedStyle(Labels) { background(color) } }) { Label("label") }
            }
            onNodeOfType<JLabel>().assertProperty(Color.RED, "the provided block runs against the label") { background }

            color = Color.BLUE
            awaitIdle()

            onNodeOfType<JLabel>().assertProperty(
                Color.BLUE,
                "the state the block reads resolves the label again",
            ) { background }
        }

    @Test
    fun aNestedCompositionKeepsItsProviderLocalsAndItsOwnStyles() = runComposeSwingTest {
        lateinit var parentContext: CompositionContext
        val local = staticCompositionLocalOf { "default" }
        var provided by mutableStateOf("initial")
        var inherited by mutableStateOf("inherited")
        val leaf = SwingStyle<ProbeScope> { ProbeSecond.provide(local.currentValue) }
        setContent {
            CompositionLocalProvider(local provides provided) {
                ProbeContainer(null, style = {
                    InheritedFirst.provide(inherited)
                    provideNestedStyle(Probes) { ProbeThird.provide("provided") }
                }) {
                    parentContext = rememberCompositionContext()
                    ProbeLeaf("same composition", style = leaf, kind = NestedProbe)
                    ProbeContainer("nested host", style = SwingStyle) {}
                }
            }
        }
        val host = onProbe("nested host").fetch()
        val handle =
            host.setContent(parent = parentContext) {
                ProbeLeaf("nested composition", style = leaf, kind = NestedProbe)
            }

        try {
            awaitIdle()
            onProbe("same composition")
                .assertProperty("inherited") { first }
                .assertProperty("initial") { second }
                .assertProperty("provided") { third }
            onProbe("nested composition")
                .assertProperty(PROBE_OWN_VALUE) { first }
                .assertProperty("initial") { second }
                .assertProperty(PROBE_OWN_VALUE) { third }

            provided = "updated"
            inherited = "updated inherited"
            awaitIdle()

            onProbe("same composition")
                .assertProperty("updated inherited") { first }
                .assertProperty("updated") { second }
            onProbe("nested composition")
                .assertProperty(PROBE_OWN_VALUE) { first }
                .assertProperty("initial") { second }
        } finally {
            handle.dispose()
        }
    }

    @Test
    fun windowContentStartsAChainOfItsOwn() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setContent {
            Panel(style = { provideNestedStyle(Labels) { background(Color.MAGENTA) } }) {
                Window(onCloseRequest = {}, title = "window-style", visible = false) { Label("content") }
            }
        }
        onWindowWithTitle("window-style")
            .onNodeWithText("content")
            .assertProperty(false, "the content of a window takes no style from above it") {
                background == Color.MAGENTA
            }
    }

    @Test
    fun dialogContentStartsAChainOfItsOwn() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setContent {
            Panel(style = { provideNestedStyle(Labels) { background(Color.MAGENTA) } }) {
                Dialog(onCloseRequest = {}, title = "dialog-style", visible = false) { Label("content") }
            }
        }
        onWindowWithTitle("dialog-style")
            .onNodeWithText("content")
            .assertProperty(false, "the content of a dialog takes no style from above it") {
                background == Color.MAGENTA
            }
    }

    @Test
    fun aMenuBarStartsAChainOfItsOwn() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        setContent {
            Window(onCloseRequest = {}, title = "menu-bar-style", visible = false) {
                val window = this
                Panel(style = { provideNestedStyle(MenuItems) { background(Color.MAGENTA) } }) {
                    window.MenuBar { MenuItem("Open", onClick = {}) }
                }
            }
        }
        onWindowWithTitle("menu-bar-style")
            .onNodeWithText("Open")
            .assertProperty(false, "the items of a menu bar take no style from above it") {
                background == Color.MAGENTA
            }
    }

    @Test
    fun aChangedStyleReachesAGlassPane() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        var color by mutableStateOf(Color.MAGENTA)
        setContent {
            Window(onCloseRequest = {}, title = "glass-pane-style", visible = false) {
                Panel(style = { provideNestedStyle(Labels) { background(color) } }) {
                    Layer { GlassPane { Label("overlay") } }
                }
            }
        }
        onWindowWithTitle("glass-pane-style").onNodeWithText("overlay").assertProperty(Color.MAGENTA) { background }

        color = Color.RED
        awaitIdle()

        onWindowWithTitle("glass-pane-style").onNodeWithText("overlay").assertProperty(
            Color.RED,
            "a changed style reaches the content of a glass pane",
        ) { background }
    }
}
