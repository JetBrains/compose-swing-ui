// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.tooling

import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.tooling.ComposeStackTraceMode
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.Slider
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.layout.TabbedPane
import org.jetbrains.compose.swing.components.selection.ListBox
import org.jetbrains.compose.swing.components.selection.firstLabelText
import org.jetbrains.compose.swing.components.selection.renderCell
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.core.SwingContentComposition
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.node.CreatedNodeHolder
import org.jetbrains.compose.swing.node.SwingApplier
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import java.awt.Container
import java.lang.ref.WeakReference
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JSlider
import javax.swing.JTabbedPane
import javax.swing.JTextField
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.seconds

/**
 * How many times a collection is asked for before an unreachable object is taken to be uncollectable.
 * One [System.gc] is a hint, not a guarantee, so the check retries rather than trusting the first.
 */
private const val COLLECTION_ATTEMPTS = 20

/**
 * Behavioral tests for [isDebugInspectorInfoEnabled]: what turning it on reaches, what turning it off
 * stops, and what a re-insertion it asks for keeps or discards.
 *
 * The switch is process-wide state, so every test leaves it off again - otherwise it would leak into a
 * later test, and into every composition the rest of the suite mounts. The Compose runtime's diagnostic
 * stack trace mode is process-wide too and belongs to the application, which these tests stand in for:
 * they set that mode before each test and restore its default after.
 */
class DebugInspectorInfoTest {
    /** Stands in for an application that enabled Compose diagnostic stack traces. */
    @BeforeTest
    fun enableDiagnosticStackTraces() {
        Composer.setDiagnosticStackTraceMode(ComposeStackTraceMode.SourceInformation)
    }

    @AfterTest
    fun turnInspectionOff() {
        runSwingTest { isDebugInspectorInfoEnabled = false }
        Composer.setDiagnosticStackTraceMode(ComposeStackTraceMode.None)
    }

    @Test
    fun withInspectionOffNothingIsPublishedAndNoComponentIsAnsweredFor() = runComposeSwingTest {
        setContent { Label(text = "hello", modifier = SwingModifier.testTag(LABEL_TAG)) }

        assertNull(
            (root as JComponent).findCompositionData(),
            "a composition mounted while inspection is off publishes nothing",
        )
        assertNull(
            onNodeWithTag(LABEL_TAG).fetch().findDeclaringGroup(),
            "and so no component it declared is answered for",
        )
        onNodeWithTag(LABEL_TAG).assertTextEquals("hello")
    }

    @Test
    fun turningInspectionOnAfterContentIsMountedReachesWhatIsAlreadyOnScreen() = runComposeSwingTest {
        setContent { Label(text = "hello", modifier = SwingModifier.testTag(LABEL_TAG)) }
        assertNull(
            onNodeWithTag(LABEL_TAG).fetch().findDeclaringGroup(),
            "a composition mounted while inspection was off answers for nothing",
        )

        isDebugInspectorInfoEnabled = true
        awaitIdle()

        assertDeclaredBy(onNodeWithTag(LABEL_TAG).fetch(), "Label.kt")
    }

    // Covers the deprecated value form while it is supported.
    @Suppress("DEPRECATION")
    @Test
    fun theReInsertionKeepsHoistedStateAndDiscardsWhatTheContentRemembered() = runComposeSwingTest {
        // Hoisted above the mounted content, so the re-insertion cannot discard it. Each is moved off
        // its initial value below, so the widgets are asserted on the state as it now stands.
        var typed by mutableStateOf("")
        var sliderValue by mutableStateOf(30)
        var selectedTab by mutableStateOf(0)
        var buildsOfTheContent = 0

        setContent {
            remember { buildsOfTheContent++ }
            Panel(PanelLayout.Box()) {
                TextField(value = typed, onValueChange = { typed = it })
                Slider(value = sliderValue, onValueChange = { sliderValue = it })
                TabbedPane(selectedIndex = selectedTab, onSelectedIndexChange = { selectedTab = it }) {
                    Label(text = "one", modifier = SwingModifier.tab("One"))
                    Label(text = "two", modifier = SwingModifier.tab("Two"))
                }
            }
        }
        assertEquals(1, buildsOfTheContent, "the content is built once when it is first mounted")

        typed = "what the user typed"
        sliderValue = 70
        selectedTab = 1
        awaitIdle()

        onNodeOfType<JTextField>().assertProperty(
            "what the user typed",
            "the text field shows what was typed into it",
        ) { text }
        onNodeOfType<JSlider>().assertProperty(70, "the slider shows the value it was moved to") { value }
        onNodeOfType<JTabbedPane>().assertProperty(1, "the pane shows the selected tab") { selectedIndex }

        isDebugInspectorInfoEnabled = true
        awaitIdle()

        assertEquals(2, buildsOfTheContent, "turning inspection on builds the content afresh")
        onNodeOfType<JTextField>().assertProperty(
            "what the user typed",
            "what the user typed is held above the content, so the re-inserted text field shows it again",
        ) { text }
        onNodeOfType<JSlider>().assertProperty(
            70,
            "the value it was moved to is held above the content, so the re-inserted slider shows it again",
        ) { value }
        onNodeOfType<JTabbedPane>().assertProperty(
            1,
            "the selected tab is held above the content, so the re-inserted pane shows it again",
        ) { selectedIndex }
    }

    @Test
    fun turningInspectionOffBuildsTheContentAfreshAndWithdrawsWhatItPublished() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        var buildsOfTheContent = 0
        lateinit var parentContext: CompositionContext
        setContent {
            remember { buildsOfTheContent++ }
            parentContext = rememberCompositionContext()
            Label(text = "hello", modifier = SwingModifier.testTag(LABEL_TAG))
        }
        assertEquals(1, buildsOfTheContent, "the content is built once when it is first mounted")
        assertNotNull((root as JComponent).findCompositionData(), "and publishes itself while it records")

        isDebugInspectorInfoEnabled = false
        awaitIdle()

        assertEquals(2, buildsOfTheContent, "turning inspection off builds the content afresh")
        assertNull(
            (root as JComponent).findCompositionData(),
            "so the composition's publication is withdrawn",
        )
        assertNull(
            onNodeWithTag(LABEL_TAG).fetch().findDeclaringGroup(),
            "and no component it declared is answered for",
        )

        val compositionHost = JPanel()
        val handle = compositionHost.setContent(parent = parentContext) { Label(text = "nested") }
        try {
            awaitIdle()

            assertNull(
                compositionHost.findCompositionData(),
                "a composition mounted after inspection went off publishes nothing",
            )
            assertNull(
                compositionHost.components.single().findDeclaringGroup(),
                "and answers for no component it declared",
            )
        } finally {
            handle.dispose()
        }
    }

    @Test
    fun everyFlipOfTheSwitchBuildsTheContentItDrivesAfresh() = runComposeSwingTest {
        var buildsOfTheContent = 0
        setContent {
            remember { buildsOfTheContent++ }
            Label(text = "outer", modifier = SwingModifier.testTag(LABEL_TAG))
        }

        isDebugInspectorInfoEnabled = true
        awaitIdle()
        assertEquals(2, buildsOfTheContent, "the mounted content is built afresh so it records")
        assertDeclaredBy(onNodeWithTag(LABEL_TAG).fetch(), "Label.kt")

        isDebugInspectorInfoEnabled = false
        awaitIdle()
        assertEquals(3, buildsOfTheContent, "and again, without recording, when the switch goes off")

        isDebugInspectorInfoEnabled = true
        awaitIdle()
        assertEquals(4, buildsOfTheContent, "and once more when it goes back on")
        assertDeclaredBy(onNodeWithTag(LABEL_TAG).fetch(), "Label.kt")
    }

    @Test
    fun contentUnderACapturedContextIsReachedOnTheNextPassItTakes() = runComposeSwingTest {
        var buildsOfTheComposition = 0
        var driveTheComposition by mutableStateOf(0)
        lateinit var parentContext: CompositionContext
        setContent { parentContext = rememberCompositionContext() }

        val compositionHost = JPanel()
        val handle =
            compositionHost.setContent(parent = parentContext) {
                remember { buildsOfTheComposition++ }
                @Suppress("UNUSED_EXPRESSION")
                driveTheComposition
                Label(text = "nested", modifier = SwingModifier.testTag(NESTED_TAG))
            }
        try {
            awaitIdle()
            assertEquals(1, buildsOfTheComposition, "the content composition is built once when it is first mounted")

            isDebugInspectorInfoEnabled = true
            awaitIdle()
            assertEquals(
                1,
                buildsOfTheComposition,
                "the switch brings about no pass of its own for content under a captured context",
            )

            driveTheComposition++
            waitUntil(timeout = 5.seconds) { buildsOfTheComposition == 2 }
            assertAnsweredWithItsOwnGroup(compositionHost.components.single())
        } finally {
            handle.dispose()
        }
    }

    @Test
    fun aSwitchTurnedOffAgainBeforeThePassRunsReachesNothing() = runComposeSwingTest {
        var buildsOfTheContent = 0
        setContent {
            remember { buildsOfTheContent++ }
            Label(text = "hello", modifier = SwingModifier.testTag(LABEL_TAG))
        }
        assertEquals(1, buildsOfTheContent, "the content is built once when it is first mounted")

        // Both in one turn of the event loop, so the switch is off again before any pass reads it.
        isDebugInspectorInfoEnabled = true
        isDebugInspectorInfoEnabled = false
        awaitIdle()

        assertEquals(
            1,
            buildsOfTheContent,
            "a composition reads the switch when its pass runs, and by then it stands where it started",
        )
        assertNull((root as JComponent).findCompositionData(), "so the composition publishes nothing")
        assertNull(
            onNodeWithTag(LABEL_TAG).fetch().findDeclaringGroup(),
            "and no component it declared is answered for",
        )
    }

    @Test
    fun aCompositionThatCanPublishNothingIsNeverReInsertedForInspection() = runComposeSwingTest {
        lateinit var parentContext: CompositionContext
        setContent { parentContext = rememberCompositionContext() }

        var cellBuilds = 0
        // Every cell composition is rooted at a bare Container, which carries no client-property bag: it
        // can publish no slot table and answers for nothing, so re-inserting it would discard what each
        // cell remembered and buy nothing back.
        val compositionHost = JPanel()
        val handle =
            compositionHost.setContent(parent = parentContext) {
                ListBox(items = listOf("alpha", "beta")) { item ->
                    remember { cellBuilds++ }
                    Label(text = item)
                }
            }
        try {
            awaitIdle()
            val list = compositionHost.firstListOrNull() ?: error("the nested composition declared no list")
            assertEquals("alpha", list.renderCell(index = 0).firstLabelText(), "the row renders its item")
            assertEquals(1, cellBuilds, "and the cell composition is built by the render that renders it")

            isDebugInspectorInfoEnabled = true
            awaitIdle()

            assertEquals(
                "beta",
                list.renderCell(index = 1).firstLabelText(),
                "the same cell composition goes on rendering the rows the widget asks it to paint",
            )
            assertEquals(
                1,
                cellBuilds,
                "and the switch left it standing: a composition nothing can read source information off " +
                    "is never rebuilt to record it",
            )
            assertNull(
                list.renderCell(index = 0).findDeclaringGroup(),
                "so the component a cell declared is still answered for by nothing",
            )
        } finally {
            handle.dispose()
        }
    }

    @Test
    fun disposingACompositionWithdrawsWhatItPublished() = runComposeSwingTest {
        lateinit var parentContext: CompositionContext
        setContent { parentContext = rememberCompositionContext() }

        isDebugInspectorInfoEnabled = true
        awaitIdle()
        val compositionHost = JPanel()
        val handle = compositionHost.setContent(parent = parentContext) { Label(text = "nested") }
        awaitIdle()
        assertNotNull(compositionHost.findCompositionData(), "the content composition publishes itself on its host")
        assertAnsweredWithItsOwnGroup(compositionHost.components.single())

        handle.dispose()

        assertNull(
            compositionHost.findCompositionData(),
            "a disposed composition must not stay published on its host",
        )
    }

    @Test
    fun aDisposedCompositionIsNotReachedByTheSwitchAfterwards() = runComposeSwingTest {
        lateinit var parentContext: CompositionContext
        setContent { parentContext = rememberCompositionContext() }

        val compositionHost = JPanel()
        val handle = compositionHost.setContent(parent = parentContext) { Label(text = "nested") }
        awaitIdle()
        val compositionLabel = compositionHost.components.single()

        handle.dispose()
        isDebugInspectorInfoEnabled = true
        awaitIdle()

        assertNull(
            compositionHost.findCompositionData(),
            "the switch reaches what is mounted, and a disposed composition is not, so nothing is " +
                "published on the host it was rooted at",
        )
        assertNull(compositionLabel.findDeclaringGroup(), "and a component it declared answers with nothing")
    }

    @Test
    fun disposingACompositionThatWasReplacedOnItsHostLeavesTheLiveOneAlone() = runComposeSwingTest {
        lateinit var parentContext: CompositionContext
        isDebugInspectorInfoEnabled = true
        setContent { parentContext = rememberCompositionContext() }

        // Two compositions rooted at one container, created directly rather than through `setContent`:
        // that refuses a container already carrying a live composition, and what a composition withdraws
        // once another has taken its host is what is under test.
        val compositionHost = JPanel()
        val stale =
            SwingContentComposition.nested(
                parentContext,
                CreatedNodeHolder(compositionHost),
                compositionHost,
                ::SwingApplier,
            )
        stale.setContent { Label(text = "stale") }
        // Declared only once the stale composition is gone: disposing one empties the container it is
        // rooted at, which is the host these two share.
        var showTheLabel by mutableStateOf(false)
        val live =
            SwingContentComposition.nested(
                parentContext,
                CreatedNodeHolder(compositionHost),
                compositionHost,
                ::SwingApplier,
            )
        try {
            live.setContent { if (showTheLabel) Label(text = "live") }
            awaitIdle()
            val published =
                assertNotNull(
                    compositionHost.findCompositionData(),
                    "the one mounted last is what the host carries",
                )

            stale.dispose()

            assertSame(
                published,
                compositionHost.findCompositionData(),
                "and disposing the one it took the host from leaves that publication where it stands",
            )
            showTheLabel = true
            awaitIdle()
            assertAnsweredWithItsOwnGroup(compositionHost.components.single())
        } finally {
            live.dispose()
        }
    }

    @Test
    fun aCompositionNobodyDisposedIsCollectableOnceNothingElseHoldsIt() {
        val published = mountACompositionAndLetGoOfIt()

        repeat(COLLECTION_ATTEMPTS) {
            if (published.get() == null) return
            // A composition stays known to the recomposer that drove it until it is disposed, and a
            // recomposer stays in the Compose runtime's set of running recomposers until its cancellation
            // has finished unwinding - which happens on the event dispatch thread, after the test body it
            // belonged to returned. Letting that thread run first keeps this a question about what this
            // library holds, rather than a race with a teardown still in flight.
            runSwingTest { }
            System.gc()
        }

        assertNull(
            published.get(),
            "the library's record of what is mounted must hold no strong path to a mounted composition, " +
                "so a composition nobody disposed becomes collectable with everything it holds",
        )
    }

    @Test
    fun theSwitchMustBeSetOnTheEventDispatchThread() {
        assertFailsWith<IllegalStateException>("the switch must be set on the event dispatch thread") {
            isDebugInspectorInfoEnabled = true
        }
    }
}

/** The first [JList] in this component subtree, or `null` where the content declared none. */
private fun Component.firstListOrNull(): JList<*>? = when (this) {
    is JList<*> -> this
    is Container -> components.firstNotNullOfOrNull { it.firstListOrNull() }
    else -> null
}

/**
 * Asserts the group answering for [component] is the one holding it, so the composition that declared it
 * is the one that answers.
 *
 * A declaration trace is built from a `CompositionErrorContext`, which is read back off a scope the
 * composition recorded, and content providing no `CompositionLocal` records none. A component of such
 * content is asserted through its group alone.
 */
private fun assertAnsweredWithItsOwnGroup(component: Component) {
    val group = assertNotNull(component.findDeclaringGroup(), "no group answers for $component")
    assertSame(
        component,
        (group.node as? SwingComponentNode<*>)?.component,
        "the group answered with holds the component the search started at",
    )
}

/**
 * Mounts a content composition, drops the handle that would dispose it, and hands back a weak reference
 * to what it published. Everything strong is confined to this call's own frame, which is gone by the time
 * the caller looks at the reference.
 */
private fun mountACompositionAndLetGoOfIt(): WeakReference<Any> {
    var compositionHost: JPanel? = JPanel()
    runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        lateinit var parentContext: CompositionContext
        setContent { parentContext = rememberCompositionContext() }
        compositionHost!!.setContent(parent = parentContext) { Label(text = "nested") }
        awaitIdle()
    }
    val published =
        assertNotNull(
            compositionHost!!.publishedCompositionData(),
            "the composition must still be published, which is what says nobody disposed it",
        )
    compositionHost = null
    return WeakReference(published)
}
