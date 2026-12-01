// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.utils.createEnvironment
import org.jetbrains.compose.swing.rules.runtime.ComposeFqNames
import org.jetbrains.kotlin.name.FqName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SizeGetterBoundsReadTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a size getter that reads the component's own bounds`(
        label: String,
        code: String,
        reads: List<String>,
    ) {
        assertEquals(reads, readsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a size getter that reads no own bounds`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), readsIn(code), label)
    }

    @Test
    fun `does not report in a module without the Compose runtime`() {
        val previous = ComposeFqNames.runtime
        try {
            ComposeFqNames.runtime = FqName("com.example.compose.missing")

            assertEquals(emptyList(), readsIn(declare(BANNER)))
        } finally {
            ComposeFqNames.runtime = previous
        }
    }

    @Test
    fun `says what to do instead`() {
        val finding = lint(declare(BANNER)).single()

        assertEquals(
            "This size getter reads the component's current size or position. " +
                "The reported size can be stale after the content changes. " +
                "Size the content with `Layout` and a measure policy, or an existing Foundation layout.",
            finding.message,
        )
    }

    private fun readsIn(code: String) =
        lint(code).map { code.substring(it.entity.location.text.start, it.entity.location.text.end) }

    private fun lint(code: String) =
        assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("PreferFoundationLayout"))
            .lintWithContext(environment, code)

    companion object {
        private val environment = createEnvironment()

        private const val BANNER =
            "class Banner : JComponent() { override fun getPreferredSize() = Dimension(width, 1) }"

        private fun declare(declaration: String): String =
            """
package sample

import java.awt.Component
import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTextArea
import org.jetbrains.compose.swing.foundation.layout.Constrainable
import org.jetbrains.compose.swing.foundation.layout.Constraints

$declaration
"""

        private fun case(
            label: String,
            declaration: String,
            vararg reads: String,
        ): Arguments = Arguments.of(label, declare(declaration), reads.toList())

        private fun clean(
            label: String,
            declaration: String,
        ): Arguments = Arguments.of(label, declare(declaration))

        @JvmStatic
        fun reported(): List<Arguments> = reportedBoundsReads() + reportedReadsInContext()

        private fun reportedBoundsReads(): List<Arguments> =
            listOf(
                case(
                    "a preferred size that reads width on the implicit receiver",
                    "class Banner : JComponent() { override fun getPreferredSize() = Dimension(100, width) }",
                    "width",
                ),
                case(
                    "a minimum size that reads this.height",
                    "class Banner : JComponent() { override fun getMinimumSize() = Dimension(1, this.height) }",
                    "height",
                ),
                case(
                    "a maximum size that reads size",
                    "class Banner : JComponent() { override fun getMaximumSize() = Dimension(size.width, 1) }",
                    "size",
                ),
                case(
                    "a call of getSize",
                    "class Banner : JComponent() { override fun getPreferredSize() = Dimension(getSize().width, 1) }",
                    "getSize",
                ),
                case(
                    "a call of getBounds",
                    "class Banner : JComponent() { override fun getPreferredSize() = Dimension(getBounds().width, 1) }",
                    "getBounds",
                ),
                case(
                    "bounds",
                    "class Banner : JComponent() { override fun getPreferredSize() = Dimension(bounds.height, 1) }",
                    "bounds",
                ),
                case(
                    "x",
                    "class Banner : JComponent() { override fun getPreferredSize() = Dimension(x, 1) }",
                    "x",
                ),
            )

        private fun reportedReadsInContext(): List<Arguments> =
            listOf(
                case(
                    "y",
                    "class Banner : JComponent() { override fun getPreferredSize() = Dimension(1, y) }",
                    "y",
                ),
                case(
                    "a read in a lambda",
                    """
class Banner : JComponent() {
    override fun getPreferredSize() = Dimension(listOf(1).sumOf { it * width }, 1)
}
                    """,
                    "width",
                ),
                case(
                    "a block body with a conditional",
                    """
class Banner : JComponent() {
    override fun getPreferredSize(): Dimension {
        val available = if (width > 0) width else 320
        return Dimension(available, available / 2)
    }
}
                    """,
                    "width",
                    "width",
                ),
                case(
                    "an object literal",
                    "val banner = object : JPanel() { override fun getPreferredSize() = Dimension(width, 1) }",
                    "width",
                ),
                case(
                    "a subclass of a stock component",
                    "class Notes : JTextArea() { override fun getPreferredSize() = Dimension(width, 1) }",
                    "width",
                ),
                case(
                    "a labeled this on the getter's own component",
                    "class Banner : JComponent() { override fun getPreferredSize() = Dimension(this@Banner.width, 1) }",
                    "width",
                ),
                case(
                    "a read whose value never reaches the answer",
                    """
class GrantRecorder : JComponent() {
    var granted = 0
    override fun getPreferredSize(): Dimension {
        granted = width
        return super.getPreferredSize()
    }
}
                    """,
                    "width",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            buildList {
                addAll(passedConstrainableAndOtherProperties())
                addAll(passedOtherReceivers())
                addAll(passedShadowedProperties())
                addAll(passedGetterSources())
                addAll(passedUnrelatedMembers())
            }

        private fun passedConstrainableAndOtherProperties(): List<Arguments> =
            listOf(
                clean(
                    "a class that implements Constrainable",
                    """
class Banner : JComponent(), Constrainable {
    override fun measure(constraints: Constraints) {}
    override val constrainedWidth = 0
    override val constrainedHeight = 0
    override fun minIntrinsicWidth(height: Int) = 0
    override fun maxIntrinsicWidth(height: Int) = 0
    override fun minIntrinsicHeight(width: Int) = 0
    override fun maxIntrinsicHeight(width: Int) = 0
    override fun getPreferredSize() = Dimension(width, 1)
}
                    """,
                ),
                clean(
                    "a getter that reads the insets and the font",
                    """
class Banner : JComponent() {
    override fun getPreferredSize() = Dimension(insets.left + getInsets().right, getFontMetrics(font).height)
}
                    """,
                ),
            )

        private fun passedOtherReceivers(): List<Arguments> =
            listOf(
                clean(
                    "a read through another receiver",
                    """
class Banner(private val child: Component) : JComponent() {
    override fun getPreferredSize() = Dimension(child.width, child.size.height)
}
                    """,
                ),
                clean(
                    "a scope function that rebinds the receiver",
                    """
class Banner(private val child: Component) : JComponent() {
    override fun getPreferredSize() = with(child) { Dimension(width, 20) }
}
                    """,
                ),
                clean(
                    "a run block on another component",
                    """
class Banner(private val child: Component) : JComponent() {
    override fun getPreferredSize() = child.run { Dimension(this.width, height) }
}
                    """,
                ),
                clean(
                    "a labeled this of an outer class",
                    """
class Outer : JComponent() {
    inner class Banner : JComponent() {
        override fun getPreferredSize() = Dimension(this@Outer.width, 1)
    }
}
                    """,
                ),
            )

        private fun passedShadowedProperties(): List<Arguments> =
            listOf(
                clean(
                    "a constructor property that shadows width",
                    """
class Banner(@get:JvmName("ownWidth") val width: Int, @get:JvmName("ownHeight") val height: Int) : JComponent() {
    override fun getPreferredSize() = Dimension(width, height)
}
                    """,
                ),
                clean(
                    "a local that shadows width",
                    """
class Banner : JComponent() {
    override fun getPreferredSize(): Dimension {
        val width = 10
        return Dimension(width, 1)
    }
}
                    """,
                ),
            )

        private fun passedGetterSources(): List<Arguments> =
            listOf(
                clean(
                    "a minimum size that is the preferred size",
                    "class Banner : JComponent() { override fun getMinimumSize() = preferredSize }",
                ),
                clean(
                    "literals",
                    "class Banner : JComponent() { override fun getPreferredSize() = Dimension(20, 30) }",
                ),
                clean(
                    "a getter that calls super",
                    "class Banner : JComponent() { override fun getPreferredSize() = super.getPreferredSize() }",
                ),
                clean(
                    "a read in a helper the getter calls",
                    """
class Banner : JComponent() {
    private fun wanted() = Dimension(width, 1)
    override fun getPreferredSize() = wanted()
}
                    """,
                ),
                clean(
                    "a read in a class declared in the getter",
                    """
class Banner : JComponent() {
    override fun getPreferredSize(): Dimension {
        val inner = object : JPanel() { fun measured() = width }
        return Dimension(inner.measured(), 1)
    }
}
                    """,
                ),
            )

        private fun passedUnrelatedMembers(): List<Arguments> =
            listOf(
                clean(
                    "a read in a method that is not a size getter",
                    "class Banner : JComponent() { fun wanted() = Dimension(width, 1) }",
                ),
                clean(
                    "a size method of an unrelated type",
                    """
class SizeSource(val width: Int) {
    fun getPreferredSize() = Dimension(width, 1)
}
                    """,
                ),
                clean(
                    "a painter member that is not an override",
                    """
interface ShapeSizer { fun preferredSize(width: Int): Dimension }
class RoundShapeSizer(val width: Int) : ShapeSizer { override fun preferredSize(width: Int) = Dimension(width, 1) }
                    """,
                ),
                clean(
                    "a suppressed site",
                    """
class Banner : JComponent() {
    @Suppress("PreferFoundationLayout")
    override fun getPreferredSize() = Dimension(width, 1)
}
                    """,
                ),
            )
    }
}
