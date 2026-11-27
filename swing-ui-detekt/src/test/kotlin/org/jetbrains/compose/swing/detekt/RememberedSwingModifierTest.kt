// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.api.Finding
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.core.modifier.RememberedSwingModifier
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals

class RememberedSwingModifierTest {
    @Test
    fun `reports remembered modifiers as warnings`() {
        assertEquals(ComposeSwingRule.Severity.Warning, RememberedSwingModifier.severity)
    }

    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a modifier that is kept or shared`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        assertEquals(positions, lintPositions("$HEADER\n$code"), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a modifier built where it is applied`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), lintPositions("$HEADER\n$code"), label)
    }

    @Test
    fun `does not report veil reads in a returned chain`() {
        val code =
            """
            @Composable fun Show(transform: Transform): SwingModifier {
                val veil = transform.veilBlock?.let { AlphaElement(it) } ?: SwingModifier
                return SwingModifier
                    .then(if (transform.veilMatchesParentSize) veil else SwingModifier)
                    .then(if (transform.clipsToSize) AlphaElement(1f) else SwingModifier)
                    .then(AlphaElement(1f))
                    .then(if (!transform.veilMatchesParentSize) veil else SwingModifier)
            }
            class Transform(val veilBlock: Float?, val veilMatchesParentSize: Boolean, val clipsToSize: Boolean)
            """.trimIndent()
        assertEquals(emptyList(), lintPositions("$HEADER\n$code"))
    }

    @Test
    fun `does not report veil reads in an assigned chain`() {
        val code =
            """
            @Composable fun Show(transform: Transform, modifier: SwingModifier, exiting: SwingModifier) {
                val veil = transform.veilBlock?.let { AlphaElement(it) } ?: SwingModifier
                val containerModifier = modifier
                    .then(if (transform.veilMatchesParentSize) veil else SwingModifier)
                    .then(if (transform.clipsToSize) SwingModifier.padding(1) else SwingModifier)
                    .then(AlphaElement(1f))
                    .then(if (!transform.veilMatchesParentSize) veil else SwingModifier)
                    .then(exiting)
                Node(modifier = containerModifier)
            }
            class Transform(val veilBlock: Float?, val veilMatchesParentSize: Boolean, val clipsToSize: Boolean)
            """.trimIndent()
        assertEquals(emptyList(), lintPositions("$HEADER\n$code"))
    }

    @Test
    fun `keeps complementary guards exclusive and reports chain applications`() {
        val exclusive =
            """
            @Composable fun Show(on: Boolean) {
                val gated = SwingModifier.padding(4)
                if (on) Node(modifier = SwingModifier then gated)
                if (!on) Node(modifier = SwingModifier then gated)
            }
            """.trimIndent()
        val shared =
            """
            @Composable fun Show() {
                val gated = SwingModifier.padding(4)
                Node(modifier = SwingModifier.padding(1) then gated)
                Node(modifier = SwingModifier.padding(2) then gated)
            }
            """.trimIndent()
        assertEquals(emptyList(), lintPositions("$HEADER\n$exclusive"))
        assertEquals(listOf("val gated = SwingModifier.padding(4)"), lintPositions("$HEADER\n$shared"))
    }

    @Test
    fun `keeps a read before an early return exclusive with a read after it`() {
        val early =
            """
            @Composable fun Show(compact: Boolean) {
                val gated = SwingModifier.padding(4)
                if (compact) {
                    Node(modifier = gated)
                    return
                }
                Node(modifier = gated)
            }
            """.trimIndent()
        val fallsThrough =
            """
            @Composable fun Show(compact: Boolean) {
                val gated = SwingModifier.padding(4)
                if (compact) {
                    Node(modifier = gated)
                }
                Node(modifier = gated)
            }
            """.trimIndent()
        assertEquals(emptyList(), lintPositions("$HEADER\n$early"))
        assertEquals(listOf("val gated = SwingModifier.padding(4)"), lintPositions("$HEADER\n$fallsThrough"))
    }

    @Test
    fun `does not report a remember that is not the runtime one`() {
        val source =
            """
            package sample

            import org.jetbrains.compose.swing.modifier.SwingModifier

            fun remember(calculation: () -> SwingModifier): SwingModifier = calculation()

            fun show() {
                val kept = remember { SwingModifier }
            }
            """.trimIndent()

        assertEquals(emptyList(), lintPositions(source))
    }

    @Test
    fun `does not report a retain that is not the runtime one`() {
        val source =
            """
            package sample

            import org.jetbrains.compose.swing.modifier.SwingModifier

            fun retain(calculation: () -> SwingModifier): SwingModifier = calculation()

            fun show() {
                val kept = retain { SwingModifier }
            }
            """.trimIndent()

        assertEquals(emptyList(), lintPositions(source))
    }

    @Test
    fun `does not report a retain declared in the runtime package`() {
        val source =
            """
            package sample

            import androidx.compose.runtime.retain
            import org.jetbrains.compose.swing.modifier.SwingModifier

            fun show() {
                val kept = retain { SwingModifier }
            }
            """.trimIndent()

        assertEquals(
            emptyList(),
            lint(
                source,
                """
package androidx.compose.runtime

inline fun <T> retain(calculation: () -> T): T = calculation()
""",
            ).map { it.message },
        )
    }

    @Test
    fun `does not report a remember that does not resolve`() {
        val source =
            """
            package sample

            import org.jetbrains.compose.swing.modifier.SwingModifier

            fun show() {
                val kept = remember { SwingModifier }
            }
            """.trimIndent()

        assertEquals(emptyList(), lintPositions(source))
    }

    @Test
    fun `names what is wrong, why and what to do for each form`() {
        val remembered = lint("$HEADER\n@Composable fun Show() { val kept = remember { SwingModifier } }").single()
        val shared =
            lint(
                "$HEADER\n@Composable fun Show() { val shared = SwingModifier.padding(4); " +
                    "Node(shared); Node(shared) }",
            ).single()

        assertEquals(
            "This modifier is remembered across recompositions instead of being built where it is applied. " +
                "A modifier can depend on the lifecycle of the component it is applied to, so a remembered one " +
                "can end up on a component it was not built for. " +
                "Remember the state the modifier needs, and build the modifier in place from it.",
            remembered.message,
        )
        assertEquals(
            "This modifier is applied to more than one component. " +
                "A modifier can depend on the lifecycle of the component it is applied to, so a shared one " +
                "can end up on a component it was not built for. " +
                "Build the modifier where each component applies it, or write a function that returns it.",
            shared.message,
        )
    }

    private fun lint(
        source: String,
        vararg extraStubs: String,
    ): List<Finding> {
        val runtimeStubs =
            """
            package androidx.compose.runtime

            interface State<T> {
                val value: T
            }

            fun <T> mutableStateOf(initial: T): State<T> = object : State<T> { override val value: T = initial }

            @Composable
            inline fun <T> remember(calculation: () -> T): T = calculation()

            @Composable
            inline fun <T> remember(key1: Any?, calculation: () -> T): T = calculation()
            """.trimIndent()
        return AnalysisComposeSwingRuleAdapter(Config.empty, RememberedSwingModifier).lintWithContext(
            environment,
            source,
            COMPOSABLE_STUBS,
            runtimeStubs,
            """
package androidx.compose.runtime.saveable

import androidx.compose.runtime.Composable

@Composable
inline fun <T : Any> rememberSaveable(calculation: () -> T): T = calculation()
""",
            """
package androidx.compose.runtime.retain

import androidx.compose.runtime.Composable

@Composable
inline fun <T> retain(calculation: () -> T): T = calculation()
""",
            """
package org.jetbrains.compose.swing.modifier

interface SwingModifier {
    interface Element : SwingModifier

    companion object : SwingModifier
}

class AlphaElement(val alpha: Float) : SwingModifier.Element

fun SwingModifier.padding(all: Int): SwingModifier = this

infix fun SwingModifier.then(other: SwingModifier): SwingModifier = this
""",
            *extraStubs,
        )
    }

    /** The source each finding points at, read off the offsets because the PSI is gone once the lint returns. */
    private fun lintPositions(source: String): List<String> =
        lint(source).map { positionOf(source, it.entity.location.text.start, it.entity.location.text.end) }

    companion object {
        private val environment = createEnvironment()

        private const val HEADER = """
package sample

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import org.jetbrains.compose.swing.modifier.AlphaElement
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.padding
import org.jetbrains.compose.swing.modifier.then

@Composable
fun Node(modifier: SwingModifier = SwingModifier, content: @Composable () -> Unit = {}) {}

fun chain(): SwingModifier = SwingModifier.padding(1)
"""

        @JvmStatic
        fun reported(): List<Arguments> =
            listOf(
                reportedRemembers(),
                reportedSharedDirectLocals(),
                reportedSharedChainedLocals(),
                reportedSharedBranches(),
                reportedHeldProperties(),
            ).flatten()

        private fun reportedHeldProperties(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a constructor val",
                    "class Holder(private val modifier: SwingModifier)".trimIndent(),
                    listOf("private val modifier: SwingModifier"),
                ),
                Arguments.of(
                    "a constructor var of a nullable chain",
                    "class Holder(var modifier: SwingModifier?)".trimIndent(),
                    listOf("var modifier: SwingModifier?"),
                ),
                Arguments.of(
                    "a member initialized with a chain",
                    "class Holder { private val modifier = SwingModifier.padding(4) }".trimIndent(),
                    listOf("private val modifier = SwingModifier.padding(4)"),
                ),
                Arguments.of(
                    "a member var with a declared type",
                    "class Holder { private var current: SwingModifier = SwingModifier }".trimIndent(),
                    listOf("private var current: SwingModifier = SwingModifier"),
                ),
                Arguments.of(
                    "a lateinit member",
                    "class Holder { lateinit var late: SwingModifier }".trimIndent(),
                    listOf("lateinit var late: SwingModifier"),
                ),
                Arguments.of(
                    "a delegated member",
                    "class Holder { val lazyModifier: SwingModifier by lazy { " +
                        "SwingModifier.padding(1) } }".trimIndent(),
                    listOf("val lazyModifier: SwingModifier by lazy { SwingModifier.padding(1) }"),
                ),
                Arguments.of(
                    "a top-level stored val",
                    "private val Card = SwingModifier.padding(4)".trimIndent(),
                    listOf("private val Card = SwingModifier.padding(4)"),
                ),
                Arguments.of(
                    "an object member",
                    "object Styles { val card: SwingModifier = SwingModifier.padding(4) }".trimIndent(),
                    listOf("val card: SwingModifier = SwingModifier.padding(4)"),
                ),
                Arguments.of(
                    "only the stored member beside a computed one",
                    """
                    class Holder {
                        private val computed: SwingModifier get() = SwingModifier.padding(4)
                        private val cached: SwingModifier = SwingModifier.padding(4)
                    }
                    """.trimIndent(),
                    listOf("private val cached: SwingModifier = SwingModifier.padding(4)"),
                ),
            )

        private fun reportedRemembers(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a remembered chain",
                    "@Composable fun Show() { val kept = remember { SwingModifier.padding(4) }; " +
                        "Node(kept) }".trimIndent(),
                    listOf("remember { SwingModifier.padding(4) }"),
                ),
                Arguments.of(
                    "a keyed remember",
                    "@Composable fun Show(k: Int) { val kept = remember(k) { SwingModifier.padding(4) }; " +
                        "Node(kept) }".trimIndent(),
                    listOf("remember(k) { SwingModifier.padding(4) }"),
                ),
                Arguments.of(
                    "the remembered empty chain",
                    "@Composable fun Show() { val kept = remember { SwingModifier }; Node(kept) }".trimIndent(),
                    listOf("remember { SwingModifier }"),
                ),
                Arguments.of(
                    "a nullable chain",
                    "@Composable fun Show() { val kept = remember<SwingModifier?> { null }; " +
                        "Node(kept!!) }".trimIndent(),
                    listOf("remember<SwingModifier?> { null }"),
                ),
                Arguments.of(
                    "a chain whose type is inferred from a call",
                    "@Composable fun Show() { val kept = remember { chain() }; Node(kept) }".trimIndent(),
                    listOf("remember { chain() }"),
                ),
                Arguments.of(
                    "a saveable chain",
                    "@Composable fun Show() { val kept = rememberSaveable { SwingModifier }; Node(kept) }".trimIndent(),
                    listOf("rememberSaveable { SwingModifier }"),
                ),
                Arguments.of(
                    "a retained chain",
                    "@Composable fun Show() { val kept = retain { SwingModifier.padding(4) }; " +
                        "Node(kept) }".trimIndent(),
                    listOf("retain { SwingModifier.padding(4) }"),
                ),
                Arguments.of(
                    "a remember in a lambda run in place",
                    "@Composable fun Show() { run { val kept = remember { SwingModifier.padding(4) }; " +
                        "Node(kept) } }".trimIndent(),
                    listOf("remember { SwingModifier.padding(4) }"),
                ),
            )

        private fun reportedSharedDirectLocals(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a local applied to nodes",
                    "@Composable fun Show() { val width = SwingModifier.padding(4); " +
                        "Node(width); Node(width) }".trimIndent(),
                    listOf("val width = SwingModifier.padding(4)"),
                ),
                Arguments.of(
                    "a local applied to a node and, nested, to another",
                    """
                    @Composable fun Show() {
                        val width = SwingModifier.padding(4)
                        Node(width) { Node(modifier = width) }
                    }
                    """.trimIndent(),
                    listOf("val width = SwingModifier.padding(4)"),
                ),
            )

        private fun reportedSharedChainedLocals(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a local chained into nodes",
                    """
                    @Composable fun Show() {
                        val clicks = SwingModifier.padding(4)
                        Node(SwingModifier.padding(1).then(clicks))
                        Node(SwingModifier.padding(2).then(clicks))
                    }
                    """.trimIndent(),
                    listOf("val clicks = SwingModifier.padding(4)"),
                ),
                Arguments.of(
                    "a local element applied to nodes",
                    "@Composable fun Show() { val fade = AlphaElement(0.5f); Node(fade); Node(fade) }".trimIndent(),
                    listOf("val fade = AlphaElement(0.5f)"),
                ),
                Arguments.of(
                    "a local chained by infix then into nodes",
                    """
                    @Composable fun Show() {
                        val base = SwingModifier.padding(4)
                        Node(base then SwingModifier)
                        Node(base then SwingModifier)
                    }
                    """.trimIndent(),
                    listOf("val base = SwingModifier.padding(4)"),
                ),
                Arguments.of(
                    "a local on the right of infix then in nodes",
                    """
                    @Composable fun Show() {
                        val base = SwingModifier.padding(4)
                        Node(SwingModifier then base)
                        Node(SwingModifier then base)
                    }
                    """.trimIndent(),
                    listOf("val base = SwingModifier.padding(4)"),
                ),
            )

        private fun reportedSharedBranches(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a local guarded by a var and its negation",
                    """
                    @Composable fun Show() {
                        val base = SwingModifier.padding(4)
                        var on = true
                        if (on) Node(base)
                        on = false
                        if (!on) Node(base)
                    }
                    """.trimIndent(),
                    listOf("val base = SwingModifier.padding(4)"),
                ),
                Arguments.of(
                    "a local guarded by a property read and its negation",
                    """
                    class Flag(val on: Boolean)
                    @Composable fun Show(flag: Flag) {
                        val base = SwingModifier.padding(4)
                        if (flag.on) Node(base)
                        if (!flag.on) Node(base)
                    }
                    """.trimIndent(),
                    listOf("val base = SwingModifier.padding(4)"),
                ),
                Arguments.of(
                    "a local yielded by a braced if branch and read again",
                    """
                    @Composable fun Show(on: Boolean) {
                        val width = SwingModifier.padding(4)
                        Node(if (on) { width } else SwingModifier)
                        Node(width)
                    }
                    """.trimIndent(),
                    listOf("val width = SwingModifier.padding(4)"),
                ),
                Arguments.of(
                    "a local yielded by a braced when entry and read again",
                    """
                    @Composable fun Show(kind: Int) {
                        val width = SwingModifier.padding(4)
                        Node(when (kind) { 0 -> { width }; else -> SwingModifier })
                        Node(width)
                    }
                    """.trimIndent(),
                    listOf("val width = SwingModifier.padding(4)"),
                ),
                Arguments.of(
                    "a local read in a branch and after it",
                    """
                    @Composable fun Show(on: Boolean) {
                        val width = SwingModifier.padding(4)
                        if (on) Node(width)
                        Node(width)
                    }
                    """.trimIndent(),
                    listOf("val width = SwingModifier.padding(4)"),
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> = listOf(passedRemembers(), passedProperties(), passedLocals()).flatten()

        private fun passedRemembers(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a remembered state",
                    "@Composable fun Show() { val count = remember { mutableStateOf(0) }; Node() }".trimIndent(),
                ),
                Arguments.of(
                    "a remembered listener object",
                    "@Composable fun Show() { val listener = remember { object {} }; Node() }".trimIndent(),
                ),
                Arguments.of(
                    "a remembered lambda",
                    "@Composable fun Show() { val build = remember { { SwingModifier.padding(4) } }; " +
                        "Node(build()) }".trimIndent(),
                ),
                Arguments.of(
                    "a remembered element",
                    "@Composable fun Show(a: Float) { val kept = remember(a) { AlphaElement(a) }; " +
                        "Node(kept) }".trimIndent(),
                ),
                Arguments.of(
                    "a chain built in place",
                    "@Composable fun Show() { Node(SwingModifier.padding(4)) }".trimIndent(),
                ),
                Arguments.of(
                    "a suppressed site",
                    """
                    @Suppress("RememberedSwingModifier")
                    @Composable fun Show() { val kept = remember { SwingModifier }; Node(kept) }
                    """.trimIndent(),
                ),
            )

        private fun passedProperties(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a getter-only property",
                    "class Holder { val modifier: SwingModifier get() = SwingModifier.padding(4) }".trimIndent(),
                ),
                Arguments.of(
                    "a constructor parameter that is not a property",
                    "class Holder(modifier: SwingModifier) { fun apply() = modifier }".trimIndent(),
                ),
                Arguments.of(
                    "an abstract and an interface member",
                    """
                    interface Styled { val modifier: SwingModifier }
                    abstract class Base { abstract val modifier: SwingModifier }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "the members of a class that is itself a chain",
                    """
                    class CombinedChain(val outer: SwingModifier, val inner: SwingModifier) : SwingModifier
                    object NoneHanded : SwingModifier { val sentinel: SwingModifier = SwingModifier.padding(1) }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "the companion of a class that is a chain",
                    """
                    class Unfinished private constructor() : SwingModifier {
                        companion object { val Handed = Unfinished() }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a function that returns the chain",
                    "fun SwingModifier.card(): SwingModifier = padding(4).padding(2)".trimIndent(),
                ),
                Arguments.of(
                    "a top-level and a member element",
                    "val Fade = AlphaElement(0.5f)\nclass Holder(val fade: AlphaElement)".trimIndent(),
                ),
                Arguments.of(
                    "a member of another type and a lambda returning a chain",
                    "class Holder { val count = 1; var build: () -> SwingModifier = { SwingModifier } }".trimIndent(),
                ),
                Arguments.of(
                    "a suppressed member",
                    """
                    class Holder {
                        @Suppress("RememberedSwingModifier")
                        private var current: SwingModifier = SwingModifier
                    }
                    """.trimIndent(),
                ),
            )

        private fun passedLocals(): List<Arguments> =
            listOf(
                passedAppliedLocals(),
                passedLocalBranches(),
                passedUnsharedLocals(),
                passedDerivedLocals(),
                passedGuardedLocals(),
            ).flatten()

        private fun passedGuardedLocals(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a local guarded by a flag and its negation around a block",
                    """
                    @Composable fun Show(on: Boolean) {
                        val base = SwingModifier.padding(4)
                        if (on) { Node(base) } else { Node(base) }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local guarded by a flag and its parenthesized negation",
                    """
                    @Composable fun Show(on: Boolean) {
                        val base = SwingModifier.padding(4)
                        if (on) Node(base)
                        if (!(on)) Node(base)
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local guarded by the else of a flag and the flag",
                    """
                    @Composable fun Show(on: Boolean) {
                        val base = SwingModifier.padding(4)
                        if (on) Unit else Node(base)
                        if (on) Node(base)
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local named in a block that does not yield it",
                    """
                    @Composable fun Show(on: Boolean) {
                        val base = SwingModifier.padding(4)
                        Node(if (on) { base; SwingModifier } else SwingModifier)
                        Node(base)
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local chained with then, then applied once",
                    """
                    @Composable fun Show() {
                        val base = SwingModifier.padding(4)
                        Node(SwingModifier.then(base))
                    }
                    """.trimIndent(),
                ),
            )

        private fun passedDerivedLocals(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a local extended for nodes",
                    """
                    @Composable fun Show() {
                        val base = SwingModifier.padding(4)
                        Node(base.padding(1))
                        Node(base.padding(2))
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local read only in the condition of a branch",
                    """
                    @Composable fun Show() {
                        val base = SwingModifier.padding(4)
                        Node(if (base === SwingModifier) SwingModifier.padding(1) else SwingModifier)
                        Node(base)
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local read only in the subject of a when",
                    """
                    @Composable fun Show() {
                        val base = SwingModifier.padding(4)
                        Node(when (base) { SwingModifier -> SwingModifier.padding(1); else -> SwingModifier })
                        Node(base)
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local guarded by a parameter and its negation",
                    """
                    @Composable fun Show(on: Boolean) {
                        val base = SwingModifier.padding(4)
                        if (on) Node(base)
                        if (!on) Node(base)
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local guarded by a val and its negation",
                    """
                    @Composable fun Show() {
                        val on = chain() === SwingModifier
                        val base = SwingModifier.padding(4)
                        if (on) Node(base)
                        if (!on) Node(base)
                    }
                    """.trimIndent(),
                ),
            )

        private fun passedAppliedLocals(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a local named and applied once",
                    "@Composable fun Show() { val padding = SwingModifier.padding(4); Node(padding) }".trimIndent(),
                ),
                Arguments.of(
                    "a local read in each branch of an if",
                    """
                    @Composable fun Show(on: Boolean) {
                        val width = SwingModifier.padding(4)
                        if (on) Node(width) else Node(width.padding(1))
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local read in each entry of a when",
                    """
                    @Composable fun Show(kind: Int) {
                        val width = SwingModifier.padding(4)
                        when (kind) {
                            0 -> Node(width)
                            else -> Node(width)
                        }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local read once via infix then",
                    "@Composable fun Show() { val base = SwingModifier.padding(4); " +
                        "Node(base then SwingModifier) }".trimIndent(),
                ),
            )

        private fun passedLocalBranches(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a braced if yield in each branch",
                    """
                    @Composable fun Show(on: Boolean) {
                        val width = SwingModifier.padding(4)
                        Node(if (on) { width } else { width })
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a braced when yield in each entry",
                    """
                    @Composable fun Show(kind: Int) {
                        val width = SwingModifier.padding(4)
                        Node(when (kind) { 0 -> { width }; else -> { width } })
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local passed to a call that does not take a modifier, then applied once",
                    "@Composable fun Show() { val m = SwingModifier.padding(4); println(m); Node(m) }".trimIndent(),
                ),
                Arguments.of(
                    "a local collected by a generic call, then applied once",
                    "@Composable fun Show() { val m = SwingModifier.padding(4); listOf(m); Node(m) }".trimIndent(),
                ),
                Arguments.of(
                    "a local read as the value of a branch",
                    """
                    @Composable fun Show(on: Boolean) {
                        val width = SwingModifier.padding(4)
                        Node(if (on) width else SwingModifier)
                    }
                    """.trimIndent(),
                ),
            )

        private fun passedUnsharedLocals(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a local compared and applied once",
                    """
                    @Composable fun Show() {
                        val width = SwingModifier.padding(4)
                        if (width !== SwingModifier) Node(width)
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a different local of the same name in another scope",
                    """
                    @Composable fun Show() {
                        run { val width = SwingModifier.padding(4); Node(width) }
                        run { val width = SwingModifier.padding(2); Node(width) }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local shared outside composable code",
                    "fun build(use: (SwingModifier) -> Unit) { val w = SwingModifier.padding(4); " +
                        "use(w); use(w) }".trimIndent(),
                ),
                Arguments.of(
                    "a delegated local",
                    "@Composable fun Show() { val w by lazy { SwingModifier.padding(4) }; " +
                        "Node(w); Node(w) }".trimIndent(),
                ),
            )
    }
}
