// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.test

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import org.jetbrains.compose.swing.core.InfiniteAnimationPolicy
import org.jetbrains.compose.swing.core.RootForTest
import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.SwingUiSettings
import org.jetbrains.compose.swing.core.setLifecycleOwner
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ModifierInfo
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.interaction.MouseState
import org.jetbrains.compose.swing.test.interaction.NodePick
import org.jetbrains.compose.swing.test.interaction.SwingNodeInteraction
import org.jetbrains.compose.swing.test.interaction.SwingNodeInteractionCollection
import org.jetbrains.compose.swing.test.interaction.SwingWindowInteraction
import org.jetbrains.compose.swing.test.interaction.SwingWindowInteractionCollection
import org.jetbrains.compose.swing.test.interaction.castOrFail
import org.jetbrains.compose.swing.test.interaction.realizedWindowsTreeDump
import java.awt.AWTEvent
import java.awt.ActiveEvent
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.ComponentEvent
import java.awt.event.InvocationEvent
import java.awt.event.PaintEvent
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The user-facing handle for driving a single isolated Swing-Compose composition under test.
 *
 * An instance is created by [runComposeSwingTest] and is only valid for the duration of the supplied
 * test block. The test body runs **on the AWT event dispatch thread (EDT)**, so every query, action
 * and assertion reads and writes the real AWT component tree directly, with no thread hop:
 *
 * ```
 * @Test
 * fun clickingTheButtonUpdatesTheLabel() = runComposeSwingTest {
 *     var clicks by mutableStateOf(0)
 *     setContent {
 *         Button(text = "Clicks: $clicks", onClick = { clicks++ })
 *     }
 *     onNodeWithText("Clicks: 0").performClick()
 *     onNodeWithText("Clicks: 1").assertExists()
 * }
 * ```
 *
 * The composition runs on [Dispatchers.Swing] (the EDT) with frames produced under test control;
 * frames are never produced automatically.
 */
public interface ComposeSwingTest {
    /**
     * The root [Container] hosting the composition. Useful for advanced assertions, e.g. inspecting
     * a child's layout constraint via the parent's [java.awt.LayoutManager].
     */
    public val root: Container

    /**
     * Manual control over the frames this composition is sent. See [MainTestClock].
     */
    public val mainClock: MainTestClock

    /**
     * The lifecycle state the content this test composes reads through
     * [androidx.lifecycle.compose.LocalLifecycleOwner], for content that inherits no owner of its own.
     *
     * Starts at [Lifecycle.State.STARTED] - a test's root stands in no window, so nothing about where it
     * hangs can answer whether its content is shown, and a test says so itself. Move it to
     * [Lifecycle.State.RESUMED] for work gated on the focused state, and to [Lifecycle.State.DESTROYED]
     * to see what the content does as it ends.
     *
     * A `Window` or `Dialog` this test composes is a top-level window of its own and states its own
     * owner, which this does not reach: what it governs is the content composed into [root].
     */
    public var lifecycleState: Lifecycle.State

    /**
     * Sets the composable [content] of the test [root] and waits until the composition is idle so the AWT tree
     * reflects the initial state before returning. May be called only once per test.
     *
     * This wait depends on [mainClock]'s `autoAdvance` exactly as [awaitIdle] does: with it at its
     * default of `true` this call sends whatever frames the composition needs, but with it `false` no
     * frame is sent here either, so an effect gated on the first `withFrameNanos` - a frame-driven
     * animation started from initial composition, for instance - stays parked until the test calls
     * [MainTestClock.advanceTimeByFrame] or [MainTestClock.advanceTimeBy] itself.
     *
     * It fails the same way [awaitIdle] does, an effect the initial composition launches included.
     *
     * @param content composed into [root] on the event dispatch thread, under this test's
     *   [lifecycleState].
     * @throws IllegalStateException if called more than once per test.
     */
    public fun setContent(content: @Composable () -> Unit)

    /**
     * Suspends until the composition is idle, making the AWT tree reflect the latest state.
     *
     * It runs the event dispatch thread's queue itself, so recomposition makes progress while it waits, and returns
     * once there is neither pending recomposition nor pending snapshot work AND the EDT queue has drained the runnables
     * the idle composition scheduled - a window show that a `Dialog { }` defers to its own dispatch, for example, has
     * landed by the time this returns. The tree is validated only once that queue is drained, as a window validates
     * after the events ahead of it. It also waits for events of paint priority already queued.
     *
     * With [mainClock]'s `autoAdvance` at its default of `true`, reaching that state is this call's
     * own job: it sends whatever frames are needed. With `autoAdvance` set to `false`, this drains
     * the same pending work but sends no frame itself, so a composition parked waiting for one -
     * mid-animation, or simply holding an unapplied recomposition - is exactly the state this
     * returns on; call [MainTestClock.advanceTimeByFrame] or [MainTestClock.advanceTimeBy] to move
     * it forward.
     *
     * If the composition never becomes idle within a generous frame cap, this fails with an
     * [AssertionError] whose message names the outstanding work and includes a readable dump of the
     * current AWT tree (including realized windows), rather than hanging until the
     * surrounding test framework times out.
     *
     * A throw that ends recomposition - one out of a node's update block, for instance - fails the call
     * that ran the failing pass with that throwable. What an effect throws - the body of a
     * [androidx.compose.runtime.LaunchedEffect], or a coroutine launched in the scope
     * [androidx.compose.runtime.rememberCoroutineScope] returns - ends recomposition too, and fails the first
     * call that runs the event dispatch thread's queue after it. A cancelled effect is no failure. Either
     * throw is thrown once: the composition recomposes no more, and later calls return as they do over an
     * idle composition. One that no call is left to throw fails the test as it ends.
     *
     * Whatever the event dispatch thread's uncaught-exception handler receives fails this call the same
     * way, rather than being lost to the thread's own handler: a failure the library itself raises on that
     * thread, and a callback's throw that the library reported to that handler instead of
     * letting it end the composition. The call throws the first one as it was thrown, with later ones
     * suppressed onto it, and the composition goes on after it. A test that expects any of these wraps the
     * call in `assertFailsWith`.
     */
    public suspend fun awaitIdle()

    /**
     * Suspends until every AWT notification already queued on the event dispatch thread has been dispatched, **without
     * producing a composition frame**. It also waits for events of paint priority already queued.
     *
     * A frame is what lets the composition recompose and apply its changes, so withholding one takes
     * apart the two things [awaitIdle] waits for together. Once this returns, whatever the widgets
     * reported has run - a listener callback, a runnable a widget scheduled for itself - and no
     * recomposition can have contributed to what the AWT tree now shows. A test that has to tell "the
     * widget told us" apart from "a recomposition happened" asserts between this gate and [awaitIdle].
     *
     * Snapshot writes those callbacks make stay pending, so the tree still shows the state of the last
     * frame; [awaitIdle] lets it catch up.
     *
     * It fails the same way [awaitIdle] does, a source of scheduled work that never quiesces included.
     */
    public suspend fun awaitEventsDelivered()

    /**
     * Suspends until [condition] returns `true`, driving frames between checks.
     *
     * Prefer [awaitIdle] followed by a plain assertion wherever it suffices: it is fully
     * deterministic. Use [waitUntil] only when an idle condition cannot be expressed that way
     * (e.g. work gated on genuinely external timing).
     *
     * The wait fails with a [ComposeTimeoutException] that includes a tree dump when it reaches the
     * frame cap or the [timeout] wall-clock deadline. The frame cap counts only frames the
     * composition consumes, keeping CI deterministic: a condition gated on a recomposition or
     * frame-effect loop that never becomes true fails after a fixed number of frames regardless of
     * machine speed, while a condition gated on external timing (e.g. a native window-system event)
     * keeps being polled until the wall-clock deadline. [Duration.INFINITE] disables the wall-clock
     * deadline and leaves the frame cap in effect.
     *
     * The wait checks [condition] after each pass of the event dispatch queue. It advances the clock only
     * when the queue is drained and [MainTestClock.autoAdvance] is on. With it off, a coroutine parked in
     * `withFrameNanos` stays parked until the test advances the clock. The wait validates the tree only once
     * the queue is drained.
     *
     * Its bounds aside, it fails the same way [awaitIdle] does, and such a failure is thrown as itself, never
     * as a [ComposeTimeoutException].
     *
     * @param timeout the wall-clock deadline after which an unmet condition fails the test.
     * @param condition the predicate to await, evaluated on the EDT.
     * @throws ComposeTimeoutException if [condition] is not met after [timeout] (in wall clock time) or the
     * frame cap.
     */
    public suspend fun waitUntil(
        timeout: Duration = 1.seconds,
        condition: () -> Boolean,
    )

    /**
     * Finds the single node whose text equals [text] (or contains it when [substring] is `true`).
     * The match is resolved lazily when the returned interaction is first used.
     *
     * @param text matched against a label's, button's or text component's own text.
     * @param substring `true` matches text that merely contains [text]; `false` by default.
     * @return a handle that fails on use unless exactly one node matches.
     */
    public fun onNodeWithText(
        text: @Nls String,
        substring: Boolean = false,
    ): SwingNodeInteraction<Component>

    /**
     * Finds the single node whose [Component.getName] equals [name].
     *
     * @param name the name to match, as [SwingMatcher.hasName] matches it.
     * @return a handle that resolves lazily, failing on use unless exactly one node matches.
     */
    public fun onNodeWithName(name: String): SwingNodeInteraction<Component>

    /**
     * Finds the single node tagged with [tag] via `SwingModifier.testTag`.
     *
     * @param tag the tag declared on the node; several nodes sharing one are reached with
     *   [onAllNodesWithTag].
     * @return a handle that resolves lazily, failing on use unless exactly one node matches.
     */
    public fun onNodeWithTag(tag: String): SwingNodeInteraction<Component>

    /**
     * Finds the single node matching [matcher].
     *
     * @param matcher the condition the node must satisfy, and the description a failure names the
     *   query by.
     * @return a handle that resolves lazily, failing on use unless exactly one node matches.
     */
    public fun onNode(matcher: SwingMatcher): SwingNodeInteraction<Component>

    /**
     * Finds all nodes whose text equals [text] (or contains it when [substring] is `true`).
     *
     * @param text matched against each candidate's own text, as [onNodeWithText] matches it.
     * @param substring `true` widens the match to text containing [text]; `false` by default.
     * @return a handle to the match set, empty rather than failing when nothing matches.
     */
    public fun onAllNodesWithText(
        text: @Nls String,
        substring: Boolean = false,
    ): SwingNodeInteractionCollection<Component>

    /**
     * Finds all nodes tagged with [tag] via `SwingModifier.testTag`.
     *
     * @param tag the tag declared on the nodes; every node carrying it matches, however deep it sits.
     * @return a handle to the match set, empty rather than failing when nothing matches.
     */
    public fun onAllNodesWithTag(tag: String): SwingNodeInteractionCollection<Component>

    /**
     * Finds all nodes matching [matcher].
     *
     * @param matcher applied to every root (see [onAllRoots]) and every component under it, in depth-first
     *   pre-order.
     * @return a handle to the match set, empty rather than failing when nothing matches.
     */
    public fun onAllNodes(matcher: SwingMatcher): SwingNodeInteractionCollection<Component>

    /**
     * Returns an interaction targeting the composition [root] itself.
     *
     * Where the test composes content on a host it does not hold under [root] - a free host, a composed popup
     * menu - there are several roots and this fails naming their count; [onAllRoots] reaches each of them.
     *
     * @return a handle that fails on use unless the test has exactly one root.
     */
    public fun onRoot(): SwingNodeInteraction<Component>

    /**
     * Finds every root the finders search: [root], and each content composition under this test's context that
     * stands in no other root and in no window - content set on a free host, a composed popup menu, shown or
     * not, a panel that is not in a window. Content in a window is reached with [onWindow]. A composition that
     * is disposed is no longer a root.
     *
     * @return a handle to the roots, empty rather than failing when there are none.
     */
    public fun onAllRoots(): SwingNodeInteractionCollection<Component>

    /**
     * Finds the single window matching [matcher] among every window currently realized in the test
     * JVM, whether or not it is shown. A window realized by a
     * [org.jetbrains.compose.swing.window.Window] or [org.jetbrains.compose.swing.window.Dialog]
     * composable stays realized while that composable is in the composition and leaves the match set
     * once it is disposed on leaving the composition. The match is resolved lazily when the returned
     * interaction is first used.
     *
     * ```
     * setContent { Window(onCloseRequest = {}, title = "Settings") { ... } }
     * onWindow(SwingMatcher.hasTitle("Settings")).assertIsVisible()
     * ```
     *
     * @param matcher applied to the window itself - its title, its type - rather than to anything
     *   in its content.
     * @return a handle that fails on use unless exactly one realized window matches.
     */
    public fun onWindow(matcher: SwingMatcher): SwingWindowInteraction<Window>

    /**
     * Finds all currently realized windows matching [matcher] (see [onWindow] for the match set).
     *
     * @param matcher applied to every realized window, whether or not it is shown.
     * @return a handle to the matching realized windows, empty rather than failing when none match.
     */
    public fun onAllWindows(matcher: SwingMatcher): SwingWindowInteractionCollection
}

/**
 * Finds the single node of type [T]. Convenience for `onNode(SwingMatcher.isOfType<T>())`.
 *
 * The returned interaction carries [T], so the node is fetched without naming the type a second
 * time. [SwingNodeInteraction.fetch] is the last resort: to read a value, use
 * [org.jetbrains.compose.swing.test.interaction.assertProperty], a matcher or an assertion.
 *
 * ```
 * val table = onNodeOfType<JTable>().fetch()
 * ```
 */
public inline fun <reified T : Component> ComposeSwingTest.onNodeOfType(): SwingNodeInteraction<T> {
    val matcher = SwingMatcher.isOfType<T>()
    return onNode(matcher).retype { it.castOrFail<T>("Node", matcher.description) }
}

/**
 * Finds all nodes of type [T]. Convenience for `onAllNodes(SwingMatcher.isOfType<T>())`.
 *
 * The returned collection carries [T], so its nodes are fetched without naming the type a second
 * time. [SwingNodeInteractionCollection.fetchAll] is the last resort, for a subject that is the whole
 * set rather than one node.
 */
public inline fun <reified T : Component> ComposeSwingTest.onAllNodesOfType(): SwingNodeInteractionCollection<T> {
    val matcher = SwingMatcher.isOfType<T>()
    return onAllNodes(matcher).retype { it.castOrFail<T>("Node", matcher.description) }
}

/**
 * Finds the single realized window (see [ComposeSwingTest.onWindow]). Convenience for the
 * common one-window composition. [SwingWindowInteraction.fetch] is the last resort: to read a value,
 * use [org.jetbrains.compose.swing.test.interaction.assertProperty] or an assertion.
 *
 * Name a narrower window type at [SwingWindowInteraction.fetch]:
 *
 * ```
 * setContent { Window(onCloseRequest = {}, title = "Main") { ... } }
 * val frame = onWindow().fetch<JFrame>()
 * ```
 */
public fun ComposeSwingTest.onWindow(): SwingWindowInteraction<Window> = onWindow(SwingMatcher.any())

/**
 * Finds the single realized window titled [title]. Convenience for
 * `onWindow(SwingMatcher.hasTitle(title))`.
 *
 * @param title the exact title, as a frame or dialog reports it.
 * @return a handle that fails on use unless exactly one realized window carries the title.
 */
public fun ComposeSwingTest.onWindowWithTitle(title: @Nls String): SwingWindowInteraction<Window> =
    onWindow(SwingMatcher.hasTitle(title))

/**
 * Finds the single realized window of type [T]. Convenience for `onWindow(SwingMatcher.isOfType<T>())`.
 *
 * The returned interaction carries [T], so a property of the window is read without naming the type a
 * second time. [SwingWindowInteraction.fetch] is the last resort: to read a value, use
 * [org.jetbrains.compose.swing.test.interaction.assertProperty] or an assertion.
 *
 * ```
 * setContent { Window(onCloseRequest = {}, title = "Main") { ... } }
 * onWindowOfType<JFrame>().assertProperty(JFrame.NORMAL) { extendedState }
 * ```
 *
 * @return a handle that fails on use unless exactly one realized window is a [T].
 */
public inline fun <reified T : Window> ComposeSwingTest.onWindowOfType(): SwingWindowInteraction<T> {
    val matcher = SwingMatcher.isOfType<T>()
    return onWindow(matcher).retype { it.castOrFail<T>("Window", matcher.description) }
}

/**
 * Finds all realized windows (see [ComposeSwingTest.onWindow]).
 */
public fun ComposeSwingTest.onAllWindows(): SwingWindowInteractionCollection = onAllWindows(SwingMatcher.any())

/**
 * Sets up an isolated Swing-Compose composition, runs the suspending [block] against it on the EDT,
 * and tears everything down, ending the test's lifecycle at [Lifecycle.State.DESTROYED].
 *
 * The whole [block] executes as a coroutine on [Dispatchers.Swing] (the EDT); the calling (JUnit)
 * thread is blocked until it completes or [timeout] elapses, whichever comes first. Frames are
 * produced under test control rather than automatically, so the composition advances only across
 * idle/await calls. Because the body runs on the EDT, queries and actions read and write the AWT
 * tree directly, and [ComposeSwingTest.awaitIdle] suspends rather than blocking.
 *
 * Runs with or without a display, and shows nothing. Swing's own invalidation and layout run as they
 * do in a window, at a fixed root size, so tree/text/constraint AND bounds-based assertions (see
 * [SwingNodeInteraction.assertIsDisplayed]) all work off-screen. A heavyweight AWT component that
 * needs a native peer (for example [java.awt.Canvas], [java.awt.Button]) is tested in a window the
 * test owns instead.
 *
 * Content may also compose real top-level peers (`Window { }`, `Dialog { }`); those are found with
 * [ComposeSwingTest.onWindow] and are torn down with the composition when the block completes. Realizing
 * them requires a display - declare that requirement with a JUnit assumption
 * (`org.junit.jupiter.api.Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), ...)`) at the top
 * of the block, so the test reports SKIPPED rather than failing on headless environments.
 *
 * @param rootSize the off-screen [ComposeSwingTest.root]'s fixed size. The default is large enough
 * that realistic test layouts get sensible, non-zero child bounds.
 * @param timeout the wall-clock deadline after which an unfinished [block] fails the test
 * instead of hanging it. The frame caps inside [ComposeSwingTest.awaitIdle] and [ComposeSwingTest.waitUntil]
 * only bound the work those gates drive themselves; this bounds the test as a whole.
 * @param effectContext extra context elements the composition's effects run under - what a
 * [androidx.compose.runtime.LaunchedEffect] body and a [androidx.compose.runtime.rememberCoroutineScope]
 * scope see. The harness's own dispatcher, job, frame clock and policies are added after it and win
 * over anything named here. A [kotlinx.coroutines.CoroutineExceptionHandler] named here is handed what an
 * effect throws: the throw then fails no gate, and what the handler itself throws fails the next one. Either
 * way recomposition has ended, and a gate that gives up afterwards names the throw. Teardown drains queued
 * cancellation work. An effect's throw arriving from another thread after teardown finishes is not reported.
 * @param block the test body, run on the Event Dispatch Thread against a fresh [ComposeSwingTest].
 */
public fun runComposeSwingTest(
    rootSize: Dimension = Dimension(800, 600),
    timeout: Duration = 60.seconds,
    effectContext: CoroutineContext = EmptyCoroutineContext,
    block: suspend ComposeSwingTest.() -> Unit,
): TestResult =
    runTest(timeout = timeout) {
        withContext(Dispatchers.Swing) {
            ComposeSwingTestImpl(rootSize, effectContext).use {
                it.block()
            }
        }
    }

/**
 * The [LifecycleOwner] a test states to the content it composes.
 *
 * The registry is built without androidx's main-thread check. That check answers "is this the main
 * thread" by resolving [kotlinx.coroutines.Dispatchers.Main] and blocking on it, which asks a test to
 * stand up whatever host supplies that dispatcher before it can compose at all. The invariant the check
 * stands for holds here by construction and is checked more exactly elsewhere: a test drives this from
 * the event dispatch thread, which is the only thread the library composes on.
 */
private class HarnessLifecycleOwner : LifecycleOwner {
    val registry =
        LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.STARTED }

    override val lifecycle: Lifecycle get() = registry
}

/**
 * The test's root. [addNotify] gives it the stand-in peer a lightweight component gets, so an
 * invalidation travels up the tree; like a window, it is the root of its focus cycle; and it never
 * shows.
 */
private class TestRootPanel : JPanel() {
    init {
        isFocusCycleRoot = true
    }

    override fun isShowing(): Boolean = false
}

/**
 * A task AWT dispatches at paint priority, after every event of normal priority and every paint-priority event
 * posted before it. Its source is not a component, so AWT never coalesces it.
 */
private class PaintPriorityTask(
    private val task: () -> Unit,
) : AWTEvent(task, PaintEvent.UPDATE),
    ActiveEvent {
    override fun dispatch() = task()
}

internal class ComposeSwingTestImpl(
    rootSize: Dimension,
    effectContext: CoroutineContext,
) : ComposeSwingTest,
    AutoCloseable {
    internal val mouseState = MouseState()

    override val root: JComponent =
        TestRootPanel().apply {
            // The root stands in no window, so nothing else gives it a size to lay its children out in.
            size = rootSize
            preferredSize = rootSize
        }

    private val lifecycleOwner = HarnessLifecycleOwner()

    override var lifecycleState: Lifecycle.State
        get() = lifecycleOwner.registry.currentState
        set(value) {
            lifecycleOwner.registry.currentState = value
        }

    private val clock = BroadcastFrameClock()

    /** The content compositions under this test's recomposer, announced to it through the context. */
    private val rootRegistry = ComposeRootRegistry()

    /** The restore check every composition this test mounts is held to, reached through [diagnostics]. */
    private val restoreCheck = ModifierRestoreCheck(::recordUncaughtFailure)

    /** The redeclaration check, compared over what every declaration holds once a gate has settled. */
    private val redeclarationCheck = RedeclarationCheck(::recordUncaughtFailure)

    /** The checks every declaration and restore is held to, outermost first. */
    private val checks: List<SwingCompositionDiagnostics> = listOf(redeclarationCheck, restoreCheck)

    /**
     * The one diagnostics element this test states on its recomposer's context, so a nested composition - a cell
     * renderer's, a menu's, a window's - inherits the same one. It forwards each write and restore through
     * [checks], and root announcements to [rootRegistry], by hand: interface delegation would also delegate the
     * context lookup, which then hands out the delegate instead of this element.
     */
    private val diagnostics =
        object : SwingCompositionDiagnostics {
            override fun declaring(
                info: ModifierInfo,
                write: () -> Unit,
            ) = checks.foldRight(write) { check, inner -> { check.declaring(info, inner) } }()

            override fun <V> declaringProperty(
                info: ModifierInfo,
                descriptor: ComponentPropertyDescriptor<*, V>,
                write: () -> Unit,
            ) = checks.foldRight(write) { check, inner -> { check.declaringProperty(info, descriptor, inner) } }()

            override fun restoring(
                info: ModifierInfo,
                restore: () -> Unit,
            ) = checks.foldRight(restore) { check, inner -> { check.restoring(info, inner) } }()

            override fun <V> restoringProperty(
                info: ModifierInfo,
                descriptor: ComponentPropertyDescriptor<*, V>,
                original: V,
                read: () -> V,
                restore: () -> Unit,
            ) = checks.foldRight(restore) { check, inner ->
                { check.restoringProperty(info, descriptor, original, read, inner) }
            }()

            override fun <V> releasingProperty(
                info: ModifierInfo,
                descriptor: ComponentPropertyDescriptor<*, V>,
            ) {
                checks.forEach { it.releasingProperty(info, descriptor) }
            }

            override fun afterModifierUpdate(component: Component) {
                checks.forEach { it.afterModifierUpdate(component) }
            }

            override fun onRootForTestCreated(root: RootForTest) = rootRegistry.onRootForTestCreated(root)

            override fun onRootForTestDisposed(root: RootForTest) = rootRegistry.onRootForTestDisposed(root)
        }

    /**
     * The policy an animation that never ends is held to. While frames run on their own such an
     * animation asks for the next one forever, and every gate that waits for the composition to run out
     * of work would wait with it, so the animation is cancelled at its first frame instead. Under manual
     * frame control it runs untouched: a test driving frames by hand has already said how far it wants
     * the animation to go.
     */
    private val infiniteAnimationPolicy =
        object : InfiniteAnimationPolicy {
            override suspend fun <R> onInfiniteOperation(block: suspend () -> R): R {
                if (mainClock.autoAdvance) {
                    throw CancellationException(
                        "An animation that never ends was cancelled: with mainClock.autoAdvance on, waiting for " +
                            "it to become idle would never return. Set mainClock.autoAdvance = false and advance the " +
                            "clock to drive it.",
                    )
                }
                return block()
            }
        }

    // Widest to narrowest, the same order a real window's recomposer applies: what the process states is
    // overridden by what this test states, and both lose to what the harness cannot run without. The
    // handler is where an effect's throw arrives, and it treats the throw as androidx's test environment
    // does: a handler the test named takes it, and a throw no handler took, or what that handler throws in
    // turn, is recorded for the next gate, as androidx throws an uncaught coroutine exception from its next
    // wait for idle. A throw that arrives after the test has ended is dropped, as androidx drops one that
    // arrives after its end-of-test check. The throw has cancelled the job the recomposer runs under by
    // then, so it is also what ended recomposition.
    private val scope =
        CoroutineScope(
            SwingUiSettings.motionDurationScale + effectContext + Dispatchers.Swing + Job() + clock +
                diagnostics + infiniteAnimationPolicy +
                CoroutineExceptionHandler { context, failure ->
                    onEventDispatchThread { if (compositionFailure == null) compositionFailure = failure }
                    try {
                        effectContext[CoroutineExceptionHandler]?.handleException(context, failure) ?: throw failure
                    } catch (unhandled: Throwable) {
                        onEventDispatchThread { recordUncaughtFailure(unhandled) }
                    }
                },
        )
    private val recomposer = Recomposer(scope.coroutineContext)

    /**
     * Runs [action] on the event dispatch thread: at once when called there, queued otherwise. An effect
     * may fail on a thread it moved its work to, and gates read what is recorded on the event dispatch
     * thread only.
     */
    private inline fun onEventDispatchThread(crossinline action: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) action() else SwingUtilities.invokeLater { action() }
    }

    override val mainClock: MainTestClock =
        MainTestClockImpl(
            currentTimeNanos = { frameTimeNanos },
            lastFrameTimeNanos = { lastFrameTimeNanos },
            advanceTime = { frameTimeNanos += it },
            runFrame = ::runFrame,
            diagnostics = { searchedRoots().dumpTrees() + realizedWindowsTreeDump() + compositionFailureNote() },
            throwFailure = ::throwUncaughtFailure,
        )

    private var disposeHandle: DisposableHandle? = null
    private var contentSet = false
    private var frameTimeNanos = 0L
    private var lastFrameTimeNanos = 0L

    /**
     * The failure that ended recomposition, once one has. Applying a composition's changes runs code the
     * caller supplied - a node's update block, and the listeners a widget notifies from inside one of the
     * wrapper's own writes - and a throw from any of it ends the recomposer permanently: it records the
     * failure and never recomposes again, however many frames follow. So does what an effect throws, which
     * cancels the job the recomposer runs under; that throw is kept here whether a gate has thrown it, a
     * [CoroutineExceptionHandler] in the effect context has taken it, or neither has yet.
     *
     * Caught rather than left to escape the coroutine it was raised in. Escaping, it would arrive as an
     * uncaught exception with no test attached to it, failing whichever test the runner happened to be on
     * rather than the one that caused it. Caught, it fails the gate that ran the failing pass, through
     * [uncaughtFailure]. It is also kept here for the rest of the test, so every later gate that gives up names
     * the composition that stopped in its report: a test waiting on a widget the composition no longer
     * drives says why rather than reporting a bare stale value.
     */
    private var compositionFailure: Throwable? = null

    /**
     * The event dispatch thread the test runs on, and the handler it reported uncaught exceptions through
     * before this test claimed it.
     */
    private val dispatchThread: Thread = Thread.currentThread()
    private val enclosingHandler: Thread.UncaughtExceptionHandler? = dispatchThread.uncaughtExceptionHandler

    /**
     * A failure a gate throws to the test as raised: the throw that ended recomposition (see
     * [compositionFailure]), what an effect threw that no handler in the effect context took, or anything
     * else the event dispatch thread's uncaught-exception handler received - a check the applier defers to a
     * later turn of the event queue so it never fires on a pass still in progress, or a caller's callback
     * whose throw the library reported to that handler. The handler records every throwable the same way, as it was
     * thrown, rather than forwarding it to whichever handler the thread reported through before this test
     * claimed it.
     *
     * A gate throws this once it has drained the event queue, instead of returning normally, and clears it
     * once thrown, so the gates after it return; one still recorded when the test ends fails it too, so a
     * failure that arrives without a further gate call afterward is not silently dropped.
     */
    private var uncaughtFailure: Throwable? = null

    init {
        // Published before anything composes, so a root mounted into this container resolves this owner
        // rather than minting one that follows a container standing in no window.
        root.setLifecycleOwner(lifecycleOwner)
        root.addNotify()
        dispatchThread.setUncaughtExceptionHandler { _, failure -> recordUncaughtFailure(failure) }
        // The runner invalidates any content already mounted when it starts.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                recomposer.runRecomposeAndApplyChanges()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                compositionFailure = failure
                recordUncaughtFailure(failure)
            }
        }
    }

    /** Names the failure that ended recomposition, for a gate reporting a composition that never became idle. */
    private fun compositionFailureNote(): String =
        compositionFailure
            ?.let {
                "\nRecomposition ended earlier with $it - the composition has applied nothing since, so what " +
                    "the tree shows below is what it was left holding.\n" + it.stackTraceToString()
            }.orEmpty()

    /**
     * Records [failure] in [uncaughtFailure]: the first one stands until a gate throws it, and every
     * later one is suppressed onto it.
     */
    private fun recordUncaughtFailure(failure: Throwable) {
        val existing = uncaughtFailure
        if (existing == null) {
            uncaughtFailure = failure
        } else if (existing !== failure) {
            existing.addSuppressed(failure)
        }
    }

    /**
     * Throws and forgets [uncaughtFailure], once one has arrived, so a gate reports the failure rather
     * than quietly finding nothing left to run over a tree the composition or the library already stopped
     * maintaining.
     */
    private fun throwUncaughtFailure() {
        val failure = uncaughtFailure ?: return
        uncaughtFailure = null
        throw failure
    }

    override fun setContent(content: @Composable () -> Unit) {
        check(!contentSet) { "setContent may only be called once per test." }
        contentSet = true
        disposeHandle = root.setContent(parent = recomposer, content = content)
        runUntil("setContent", nextFrame = ::frameIfNeeded, done = ::idle)
    }

    override suspend fun awaitIdle() {
        runUntil("awaitIdle", nextFrame = ::frameIfNeeded, done = ::idle)
    }

    override suspend fun awaitEventsDelivered() {
        // No frame is sent, and the recomposer recomposes and applies only from inside one, so nothing
        // this delivers can reach the AWT tree by way of the composition.
        var drains = 0
        while (!drainQueue(layOut = false)) {
            if (++drains >= MAX_STEPS) throw notIdle("awaitEventsDelivered")
        }
    }

    override suspend fun waitUntil(
        timeout: Duration,
        condition: () -> Boolean,
    ) {
        val deadline = TimeSource.Monotonic.markNow() + timeout
        var frames = 0
        var drained = drainQueue(layOut = true)
        while (true) {
            currentCoroutineContext().ensureActive()
            val done = condition()
            throwUncaughtFailure()
            if (done) return
            if (frames >= MAX_STEPS || deadline.hasPassedNow()) {
                throw ComposeTimeoutException(
                    "Condition still not met after $frames consumed frames / $timeout. " +
                        "Current tree:\n" + searchedRoots().dumpTrees() + realizedWindowsTreeDump() +
                        compositionFailureNote(),
                )
            }
            // An effect can queue more work before it registers for the next frame.
            val frame = if (drained && mainClock.autoAdvance) FRAME_INTERVAL_NANOS else null
            if (frame != null && (clock.hasAwaiters || recomposer.hasPendingWork)) frames++
            drained = step(frame)
        }
    }

    /**
     * Sends one frame of [deltaNanos] and runs until what it started is done, sending no further frame: a
     * composition newly parked waiting for the next explicit advance is where this leaves it.
     */
    private fun runFrame(
        deltaNanos: Long,
        caller: String,
    ) {
        runUntil(caller, nextFrame = { null }, done = ::composedOrAwaitingFrame)
        var frame: Long? = deltaNanos
        runUntil(caller, nextFrame = { frame.also { frame = null } }, done = ::composedOrAwaitingFrame)
    }

    /**
     * Runs [step]s until [done] holds over a drained queue, sending the frame [nextFrame] names before
     * each one.
     */
    private fun runUntil(
        gate: String,
        nextFrame: () -> Long?,
        done: () -> Boolean,
    ) {
        var steps = 0
        while (true) {
            if (step(nextFrame()) && done()) {
                redeclarationCheck.conflicts()
                throwUncaughtFailure()
                return
            }
            if (++steps >= MAX_STEPS) throw notIdle(gate)
        }
    }

    /** One frame while [MainTestClock.autoAdvance] is on and the composition still has work for one. */
    private fun frameIfNeeded(): Long? = if (mainClock.autoAdvance && !composed()) FRAME_INTERVAL_NANOS else null

    /**
     * One pass of every gate: sends [frameDeltaNanos] as a frame when given, then drains the event
     * dispatch thread and lays [root] out - see [drainQueue]. Returns whether the queue was drained.
     */
    private fun step(frameDeltaNanos: Long?): Boolean {
        if (frameDeltaNanos != null) sendFrame(frameDeltaNanos)
        return drainQueue(layOut = true)
    }

    /**
     * Publishes pending snapshot writes and sends a frame [deltaNanos] after the last one, as the library's
     * own frame clock publishes before every frame. Writes made between frames reach the recomposer
     * through the library's global snapshot manager, whose notification is queued work [drainQueue] runs.
     */
    private fun sendFrame(deltaNanos: Long) {
        Snapshot.sendApplyNotifications()
        frameTimeNanos += deltaNanos
        lastFrameTimeNanos = frameTimeNanos
        clock.sendFrame(frameTimeNanos)
    }

    /**
     * Dispatches what is queued on the event dispatch thread as [dispatchQueued] does, then throws a failure
     * recorded by then - see [throwUncaughtFailure].
     */
    private fun drainQueue(layOut: Boolean): Boolean {
        val drained = dispatchQueued(layOut)
        throwUncaughtFailure()
        return drained
    }

    /**
     * Dispatches everything already queued on the event dispatch thread without leaving it, and returns
     * whether nothing a dispatch could still run was left behind - see [noPendingDispatch]. With [layOut],
     * a drained queue is followed by validating [root], as a window lays itself out only after the events
     * ahead of it, and the notifications that layout posts count as left behind.
     *
     * The caller is on the event dispatch thread, so this enters a [java.awt.SecondaryLoop] and posts the
     * task that exits it behind the queued work. The layout and the reading run inside that task: every
     * event queued before it has run, and the loop's own teardown has not been posted yet. The task exits
     * the loop even when the layout throws; the throw reaches the thread's handler as an uncaught failure,
     * which [drainQueue] then throws.
     *
     * When only events of paint priority are left, the task hands the exit to a [PaintPriorityTask] posted behind
     * them. With an event of normal priority still queued it exits at once, returning `false`: a queue that never
     * empties would starve a [PaintPriorityTask], and the drain would never end.
     *
     * A paint-priority event can start such a stream after the task has looked. While a [PaintPriorityTask] is
     * pending, a timer checks once per frame of the test clock for an event of normal priority and exits the same way,
     * returning `false`, so a starved drain costs at most one frame's wait. The exit runs once: a [PaintPriorityTask]
     * left in the queue afterwards does nothing.
     */
    private fun dispatchQueued(layOut: Boolean): Boolean {
        val queue = Toolkit.getDefaultToolkit().systemEventQueue
        val loop = queue.createSecondaryLoop()
        val drained = booleanArrayOf(false)
        var finished = false
        var timer: Timer? = null
        val finish = {
            if (!finished) {
                finished = true
                timer?.stop()
                try {
                    if (layOut && noPendingDispatch()) {
                        root.validate()
                        root.layoutUnplacedSubtrees()
                    }
                    drained[0] = noPendingDispatch()
                } finally {
                    loop.exit()
                }
            }
        }
        SwingUtilities.invokeLater {
            if (noPendingNormalEvent() && hasPendingPaintPriorityEvent()) {
                timer =
                    Timer(MainTestClockImpl.FRAME_DURATION.inWholeMilliseconds.toInt()) {
                        if (!noPendingNormalEvent()) finish()
                    }.also { it.start() }
                queue.postEvent(PaintPriorityTask(finish))
            } else {
                finish()
            }
        }
        loop.enter()
        return drained[0]
    }

    /** True once the composition itself is quiescent: no pending recomposition and no unpublished snapshot writes. */
    private fun composed(): Boolean = !recomposer.hasPendingWork && !Snapshot.current.hasPendingChanges()

    /**
     * The idle signal [runUntil] drains toward: [composed] with [MainTestClock.autoAdvance] on,
     * or [composedOrAwaitingFrame] with it off - see that property's KDoc for what each one means for
     * whether [runUntil] keeps sending frames of its own.
     */
    private fun idle(): Boolean = if (mainClock.autoAdvance) composed() else composedOrAwaitingFrame()

    /**
     * True once nothing further can happen without either an external event or a frame this test
     * sends itself: every published snapshot write has reached the composition, and any pending
     * recomposition has already been reported to [clock] - the recomposer only recomposes and applies
     * from inside a frame, so a pending recomposition and an effect suspended in `withFrameNanos`
     * converge on the exact same state, [clock] parked waiting for the next frame.
     *
     * [recomposer.hasPendingWork][Recomposer.hasPendingWork] alone cannot tell these apart from a
     * recomposition still working its way toward that parked state - only once [clock] itself is the
     * thing being waited on is nothing left that a further drain could still advance. That is this
     * gate for [MainTestClock.autoAdvance] `false`: it is satisfied by the parked state precisely
     * because sending a frame is what wakes it, and this test controls when that happens.
     */
    private fun composedOrAwaitingFrame(): Boolean =
        (!recomposer.hasPendingWork || clock.hasAwaiters) && !Snapshot.current.hasPendingChanges()

    /**
     * True when the EDT holds no event of normal priority that could still run something the test can observe:
     * no scheduled `invokeLater` callback or coroutine continuation awaiting dispatch, and no bounds
     * notification a component has queued but not yet delivered to its listeners.
     *
     * Bounds notifications belong in it because a layout pass posts them rather than delivering them, so a gate
     * that returned on the invocation queue alone would return before a modifier reporting the extent a
     * pass settled on had heard about it - and they are finite, since AWT posts one only for a
     * component whose bounds actually changed.
     *
     * Every other event class is deliberately ignored. A realized visible window peer posts native
     * paint events continuously, and treating those as pending work would keep the gate spinning even
     * though they never revive the composition. A native paint event is itself a [ComponentEvent], carrying
     * the id [PaintEvent.PAINT], outside the range walked here, so peeking that range takes the notifications
     * a component sends about itself without taking those.
     */
    private fun noPendingNormalEvent(): Boolean {
        val queue = Toolkit.getDefaultToolkit().systemEventQueue
        return queue.peekEvent(InvocationEvent.INVOCATION_DEFAULT) == null &&
            (ComponentEvent.COMPONENT_FIRST..ComponentEvent.COMPONENT_LAST).none { queue.peekEvent(it) != null }
    }

    /** True when the EDT holds an event of the id [PaintEvent.UPDATE]; native paints have the id [PaintEvent.PAINT]. */
    private fun hasPendingPaintPriorityEvent(): Boolean =
        Toolkit.getDefaultToolkit().systemEventQueue.peekEvent(PaintEvent.UPDATE) != null

    /** True when the EDT holds nothing that could still run something a test can observe, at either priority. */
    private fun noPendingDispatch(): Boolean = noPendingNormalEvent() && !hasPendingPaintPriorityEvent()

    /** Fails a gate whose work never ran out, naming what was still outstanding. */
    private fun notIdle(gate: String): AssertionError =
        AssertionError(
            "$gate did not become idle after $MAX_STEPS steps: there is still pending recomposition work, " +
                "pending snapshot changes, or scheduled EDT work " +
                "(hasPendingWork=${recomposer.hasPendingWork}, " +
                "hasPendingChanges=${Snapshot.current.hasPendingChanges()}, " +
                "mainClock.autoAdvance=${mainClock.autoAdvance}, awaitingFrame=${clock.hasAwaiters}). " +
                "The composition likely never reaches a stable frame. Current tree:\n" +
                searchedRoots().dumpTrees() + realizedWindowsTreeDump() + compositionFailureNote(),
        )

    override fun onNodeWithText(
        text: @Nls String,
        substring: Boolean,
    ): SwingNodeInteraction<Component> = onNode(SwingMatcher.hasText(text, substring))

    override fun onNodeWithName(name: String): SwingNodeInteraction<Component> = onNode(SwingMatcher.hasName(name))

    override fun onNodeWithTag(tag: String): SwingNodeInteraction<Component> = onNode(SwingMatcher.hasTestTag(tag))

    override fun onNode(matcher: SwingMatcher): SwingNodeInteraction<Component> =
        SwingNodeInteraction(
            this,
            matcher.description,
            ::searchedRoots,
            NodePick.Single,
            { it },
        ) {
            searchedRoots().flatMap { it.findMatchingIncludingSelf(matcher) }
        }

    override fun onAllNodesWithText(
        text: @Nls String,
        substring: Boolean,
    ): SwingNodeInteractionCollection<Component> = onAllNodes(SwingMatcher.hasText(text, substring))

    override fun onAllNodesWithTag(tag: String): SwingNodeInteractionCollection<Component> =
        onAllNodes(SwingMatcher.hasTestTag(tag))

    override fun onAllNodes(matcher: SwingMatcher): SwingNodeInteractionCollection<Component> =
        SwingNodeInteractionCollection(
            this,
            matcher.description,
            ::searchedRoots,
            { it },
        ) {
            searchedRoots().flatMap { it.findMatchingIncludingSelf(matcher) }
        }

    override fun onAllRoots(): SwingNodeInteractionCollection<Component> =
        SwingNodeInteractionCollection(this, "allRoots", ::searchedRoots, { it }) { searchedRoots() }

    override fun onRoot(): SwingNodeInteraction<Component> =
        SwingNodeInteraction(
            this,
            "root",
            ::searchedRoots,
            NodePick.Single,
            { it },
        ) {
            val roots = searchedRoots()
            if (roots.size > 1) {
                throw AssertionError(
                    "onRoot() is ambiguous: the test has ${roots.size} roots. Use onAllRoots() to reach them.\n" +
                        "Tree:\n${roots.dumpTrees()}",
                )
            }
            roots
        }

    /** The trees every finder searches: [root] and the roots composed under this test's context. */
    private fun searchedRoots(): List<Container> = rootRegistry.searchedRoots(root)

    override fun onWindow(matcher: SwingMatcher): SwingWindowInteraction<Window> =
        SwingWindowInteraction(
            this,
            matcher,
            description = matcher.description,
            asWindow = { it },
        )

    override fun onAllWindows(matcher: SwingMatcher): SwingWindowInteractionCollection =
        SwingWindowInteractionCollection(matcher)

    override fun close() {
        fun tearDown(action: () -> Unit) {
            try {
                action()
            } catch (failure: Throwable) {
                recordUncaughtFailure(failure)
            }
        }

        // End the owned lifecycle before releasing content, even when a release callback fails.
        tearDown { lifecycleOwner.registry.currentState = Lifecycle.State.DESTROYED }
        tearDown { disposeHandle?.dispose() }
        tearDown { recomposer.cancel() }
        tearDown { scope.cancel() }
        tearDown {
            // Cancellation can dispatch further continuations as lifecycle-scoped work unwinds.
            var steps = 0
            while (!dispatchQueued(layOut = false)) {
                check(++steps < MAX_STEPS) { "Teardown did not drain the event queue after $MAX_STEPS steps" }
            }
        }
        tearDown { root.removeNotify() }
        tearDown { rootRegistry.clear() }
        tearDown { root.setLifecycleOwner(null) }
        tearDown { dispatchThread.setUncaughtExceptionHandler(enclosingHandler) }
        // The first failure stands, whether a gate never got the chance to throw it or a step above raised
        // it; later ones are suppressed onto it.
        uncaughtFailure?.let { throw it }
    }

    private companion object {
        val FRAME_INTERVAL_NANOS: Long = MainTestClockImpl.FRAME_DURATION.inWholeNanoseconds

        // A healthy composition becomes idle in a handful of steps; this turns one that never does into a
        // readable failure instead of a hang.
        const val MAX_STEPS: Int = 10_000
    }
}
