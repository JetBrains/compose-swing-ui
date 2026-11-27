// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.test.TestConfig
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SynchronousRecursiveValidationTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a validation that covers a whole tree`(
        label: String,
        body: String,
        positions: List<String>,
    ) {
        val code = source(body)
        assertEquals(positions, lint(code).textsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a call that is not a tree walk`(
        label: String,
        body: String,
    ) {
        val code = source(body)
        assertEquals(emptyList(), lint(code).textsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("deferred")
    fun `does not report a call that does not run during the walk`(
        label: String,
        body: String,
    ) {
        val code = source(body)
        assertEquals(emptyList(), lint(code).textsIn(code), label)
    }

    @Test
    fun `names the walk call, the reason and the way out`() {
        val finding = lint(source("fun go(p: JPanel) { for (c in p.components) c.doLayout() }")).single()

        assertEquals(
            "Calling `doLayout` across a subtree can repeat work on unchanged components and hide a missing layout " +
                "request. Remove the walk. If the setter does not already request layout, call " +
                "`revalidate()` on the component whose layout requirements changed.",
            finding.message,
        )
    }

    @Test
    fun `names the validateTree call, the reason and the way out`() {
        val finding = lint(source("class Host : JPanel() { fun go() { validateTree() } }")).single()

        assertEquals(
            "This `validateTree` call forces synchronous layout or validation of a subtree. Request layout " +
                "where the component changes so Swing can combine changes in its next pass. Forcing validation " +
                "here can hide a missing request.",
            finding.message,
        )
    }

    @Test
    fun `does not report a validateTree overload that takes an argument`() {
        val code =
            source(
                """
                class Host : JPanel() {
                    fun validateTree(schema: String) {}

                    fun go() { validateTree("schema") }
                }
                """.trimIndent(),
            )

        assertEquals(emptyList(), lint(code).textsIn(code))
    }

    @Test
    fun `reports a configured subtree layout helper at the call without a child walk`() {
        val code =
            """
            package sample

            import sample.layout.Layouts.layoutRecursively as layoutTree
            import javax.swing.JPanel

            fun layoutRecursively(panel: JPanel) {}
            fun update(panel: JPanel) {
                layoutTree(panel)
                layoutRecursively(panel)
            }
            """.trimIndent()
        val helper =
            """
            package sample.layout

            object Layouts {
                fun layoutRecursively(component: java.awt.Component) {}
            }
            """.trimIndent()
        val name = "sample.layout.Layouts.layoutRecursively"

        assertEquals(emptyList(), lint(code, Config.empty, helper).textsIn(code))
        val findings = lint(code, TestConfig("additionalReportedFunctions" to listOf(name)), helper)
        assertEquals(listOf("layoutTree(panel)"), findings.textsIn(code))
        assertContains(findings.single().message, name)
    }

    @Test
    fun `configuring validateTree preserves the super call in an override`() {
        val code = source("class Host : JPanel() { override fun validateTree() { super.validateTree() } }")
        val config = TestConfig("additionalReportedFunctions" to listOf("java.awt.Container.validateTree"))

        assertEquals(emptyList(), lint(code, config).textsIn(code))
    }

    private fun lint(
        code: String,
        config: Config = Config.empty,
        vararg dependencies: String,
    ) = assertIs<AnalysisComposeSwingRuleAdapter>(detektRuleFactory("SynchronousRecursiveValidation")(config))
        .lintWithContext(environment, code, *dependencies)

    companion object {
        private val environment = createEnvironment()

        private fun source(body: String): String =
            """
            package sample

            import java.awt.Component
            import java.awt.Container
            import java.awt.LayoutManager
            import javax.swing.JComponent
            import javax.swing.JPanel

            annotation class Composable

            class Node(val children: List<Node>)

            fun button(onClick: () -> Unit) {}

            fun node(factory: () -> JPanel) {}

            $body
            """.trimIndent()

        @JvmStatic
        fun deferred(): List<Arguments> = deferredRecursiveSteps() + deferredLoopBodies()

        private fun deferredRecursiveSteps(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a call deferred with invokeLater inside a recursive function",
                    """
                    fun layOut(c: Component) {
                        if (c !is Container) return
                        java.awt.EventQueue.invokeLater { c.revalidate() }
                        c.components.forEach(::layOut)
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a recursive step deferred with invokeLater",
                    """
                    fun layOut(c: Component) {
                        c.invalidate()
                        if (c is Container) java.awt.EventQueue.invokeLater { c.components.forEach(::layOut) }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a recursive call deferred with a Swing Timer",
                    """
                    fun layOut(c: Component) {
                        c.invalidate()
                        if (c is Container) javax.swing.Timer(10) { c.components.forEach { layOut(it) } }.start()
                    }
                    """.trimIndent(),
                ),
            )

        private fun deferredLoopBodies(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a call deferred with invokeLater inside a loop lambda",
                    """
                    fun go(p: Container) {
                        p.components.forEach { child -> java.awt.EventQueue.invokeLater { child.invalidate() } }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a call in a callback attached inside a loop",
                    "fun go(p: Container) { for (c in p.components) button { c.revalidate() } }".trimIndent(),
                ),
                Arguments.of(
                    "a call in a lambda stored inside a loop",
                    "fun go(p: Container) { for (c in p.components) { val later = { c.revalidate() } } }".trimIndent(),
                ),
                Arguments.of(
                    "an unconsumed lazy sequence step",
                    "fun go(p: Container) { p.components.asSequence().onEach { it.revalidate() } }".trimIndent(),
                ),
                Arguments.of(
                    "a block stored by an inline function through noinline",
                    """
                    var held: (() -> Unit)? = null
                    inline fun store(noinline block: () -> Unit) { held = block }
                    fun go(p: Container) { p.components.forEach { child -> store { child.invalidate() } } }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a block stored by an inline function through crossinline",
                    """
                    var held: (() -> Unit)? = null
                    inline fun store(crossinline block: () -> Unit) { held = { block() } }
                    fun go(p: Container) { p.components.forEach { child -> store { child.invalidate() } } }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a discarded sequence that only takes a prefix",
                    "fun go(p: Container) { p.components.asSequence().onEach { it.invalidate() }.take(1) }"
                        .trimIndent(),
                ),
                Arguments.of(
                    "a discarded sequence that drops a prefix",
                    "fun go(p: Container) { p.components.asSequence().onEach { it.invalidate() }.drop(1) }"
                        .trimIndent(),
                ),
                Arguments.of(
                    "a sequence that is assigned and never consumed",
                    "fun go(p: Container) { val s = p.components.asSequence().onEach { it.invalidate() }.take(1) }"
                        .trimIndent(),
                ),
            )

        @JvmStatic
        fun reported(): List<Arguments> =
            listOf(reportedValidateTree(), reportedLoops(), reportedRecursion(), reportedChildSources()).flatten()

        private fun reportedValidateTree(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a validateTree call on this",
                    "class Host : JPanel() { fun go() { validateTree() } }".trimIndent(),
                    listOf("validateTree()"),
                ),
                Arguments.of(
                    "a validateTree call on an explicit this",
                    "class Host : JPanel() { fun go() { this.validateTree() } }".trimIndent(),
                    listOf("validateTree()"),
                ),
                Arguments.of(
                    "a validateTree call in an override that does not call super",
                    "class Host : JPanel() { override fun validateTree() { validateTree() } }".trimIndent(),
                    listOf("validateTree()"),
                ),
                Arguments.of(
                    "a super validateTree call outside an override of validateTree",
                    "class Host : JPanel() { fun go() { super.validateTree() } }".trimIndent(),
                    listOf("validateTree()"),
                ),
            )

        private fun reportedLoops(): List<Arguments> =
            reportedLoopsFirst() + reportedFilteredAndIndexedLoops() + reportedImmediateChildCalls() +
                reportedConsumedSequences() + reportedOwnComponentsLoop()

        private fun reportedLoopsFirst(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a for loop over the components that revalidates each",
                    "fun go(p: Container) { for (c in p.components) c.revalidate() }".trimIndent(),
                    listOf("revalidate()"),
                ),
                Arguments.of(
                    "a for loop that lays out each component",
                    "fun go(p: Container) { for (c in p.components) { c.doLayout() } }".trimIndent(),
                    listOf("doLayout()"),
                ),
                Arguments.of(
                    "a for loop that invalidates each component",
                    "fun go(p: Container) { for (c in p.components) c.invalidate() }".trimIndent(),
                    listOf("invalidate()"),
                ),
                Arguments.of(
                    "a for loop that validates each component",
                    "fun go(p: Container) { for (c in p.components) c.validate() }".trimIndent(),
                    listOf("validate()"),
                ),
                Arguments.of(
                    "a for loop over getComponents",
                    "fun go(p: Container) { for (c in p.getComponents()) c.revalidate() }".trimIndent(),
                    listOf("revalidate()"),
                ),
                Arguments.of(
                    "a forEach over the components",
                    "fun go(p: Container) { p.components.forEach { it.revalidate() } }".trimIndent(),
                    listOf("revalidate()"),
                ),
            )

        private fun reportedFilteredAndIndexedLoops(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a forEach with a named parameter",
                    "fun go(p: Container) { p.components.forEach { child -> child.validate() } }".trimIndent(),
                    listOf("validate()"),
                ),
                Arguments.of(
                    "a forEach over the filtered components",
                    "fun go(p: Container) { p.components.filterIsInstance<JComponent>().forEach { it.revalidate() } }"
                        .trimIndent(),
                    listOf("revalidate()"),
                ),
                Arguments.of(
                    "a loop over getComponent with an index",
                    "fun go(p: Container) { for (i in 0 until p.componentCount) p.getComponent(i).validate() }"
                        .trimIndent(),
                    listOf("validate()"),
                ),
                Arguments.of(
                    "a loop over the components by index",
                    "fun go(p: Container) { for (i in 0 until 3) { p.components[i].doLayout() } }".trimIndent(),
                    listOf("doLayout()"),
                ),
                Arguments.of(
                    "a loop that keeps the child in a local",
                    "fun go(p: Container) { for (i in 0 until 3) { val c = p.getComponent(i); c.revalidate() } }"
                        .trimIndent(),
                    listOf("revalidate()"),
                ),
            )

        private fun reportedImmediateChildCalls(): List<Arguments> =
            listOf(
                Arguments.of(
                    "an apply on each child that revalidates its receiver",
                    "fun go(p: Container) { for (c in p.components) c.apply { revalidate() } }".trimIndent(),
                    listOf("revalidate()"),
                ),
                Arguments.of(
                    "a with on each visited child that lays out its receiver",
                    "fun go(p: Container) { p.components.forEach { with(it) { doLayout() } } }".trimIndent(),
                    listOf("doLayout()"),
                ),
                Arguments.of(
                    "an invokeAndWait that revalidates each child before it returns",
                    """
                    fun go(p: Container) {
                        for (c in p.components) java.awt.EventQueue.invokeAndWait { c.revalidate() }
                    }
                    """.trimIndent(),
                    listOf("revalidate()"),
                ),
                Arguments.of(
                    "a block run in place by an inline function",
                    """
                    inline fun runNow(block: () -> Unit) = block()
                    fun go(p: Container) { p.components.forEach { c -> runNow { c.invalidate() } } }
                    """.trimIndent(),
                    listOf("invalidate()"),
                ),
            )

        private fun reportedConsumedSequences(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a sequence step consumed after a take",
                    "fun go(p: Container) { p.components.asSequence().onEach { it.invalidate() }.take(1).toList() }"
                        .trimIndent(),
                    listOf("invalidate()"),
                ),
                Arguments.of(
                    "a sequence step consumed by a count",
                    "fun go(p: Container) { p.components.asSequence().onEach { it.invalidate() }.count() }"
                        .trimIndent(),
                    listOf("invalidate()"),
                ),
                Arguments.of(
                    "a sequence step consumed by a for loop",
                    (
                        "fun go(p: Container) { for (x in p.components.asSequence().onEach { it.invalidate() }" +
                            ".take(1)) {} }"
                    ).trimIndent(),
                    listOf("invalidate()"),
                ),
            )

        private fun reportedOwnComponentsLoop(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a loop over the components of this",
                    "class Host : JPanel() { fun go() { for (c in components) c.revalidate() } }".trimIndent(),
                    listOf("revalidate()"),
                ),
            )

        private fun reportedRecursion(): List<Arguments> = reportedRecursionFirst() + reportedRecursionRest()

        private fun reportedRecursionFirst(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a function that lays out a container and calls itself through a reference",
                    """
                    private fun layOut(component: Component) {
                        if (component !is Container) return
                        component.doLayout()
                        component.components.forEach(::layOut)
                    }
                    """.trimIndent(),
                    listOf("doLayout()"),
                ),
                Arguments.of(
                    "a function that invalidates and calls itself on each child",
                    """
                    fun invalidateAll(c: Component) {
                        c.invalidate()
                        if (c is Container) for (child in c.components) invalidateAll(child)
                    }
                    """.trimIndent(),
                    listOf("invalidate()"),
                ),
                Arguments.of(
                    "a function that calls itself on a child from a lambda",
                    """
                    fun revalidateAll(c: Container) {
                        c.revalidate()
                        c.components.filterIsInstance<Container>().forEach { revalidateAll(it) }
                    }
                    """.trimIndent(),
                    listOf("revalidate()"),
                ),
            )

        private fun reportedRecursionRest(): List<Arguments> =
            listOf(
                Arguments.of(
                    "an extension function that calls itself on each child",
                    """
                    fun Container.layOut() {
                        doLayout()
                        components.filterIsInstance<Container>().forEach { it.layOut() }
                    }
                    """.trimIndent(),
                    listOf("doLayout()"),
                ),
                Arguments.of(
                    "a function that smart-casts to a container and recurses over an extension that lists the children",
                    """
                    fun Component.childComponents(): List<Component> = (this as? Container)?.components?.toList().orEmpty()

                    private fun layoutSubtree(component: Component) {
                        if (component !is Container) return
                        component.doLayout()
                        for (child in component.childComponents()) {
                            layoutSubtree(child)
                        }
                    }
                    """.trimIndent(),
                    listOf("doLayout()"),
                ),
                Arguments.of(
                    "a function that calls itself on a getComponent child",
                    """
                    fun validateAll(c: Container) {
                        c.validate()
                        for (i in 0 until c.componentCount) (c.getComponent(i) as? Container)?.let { validateAll(it) }
                    }
                    """.trimIndent(),
                    listOf("validate()"),
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            passedValidateTree() + passedNotAWalk() + passedOutsideTheCallee() + passedUnresolvedOrForeign()

        private fun passedValidateTree(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a super validateTree in an override of validateTree",
                    "class Host : JPanel() { override fun validateTree() { super.validateTree() } }".trimIndent(),
                ),
                Arguments.of(
                    "a super validateTree in an override that does more",
                    "class Host : JPanel() { override fun validateTree() { super.validateTree(); repaint() } }"
                        .trimIndent(),
                ),
                Arguments.of(
                    "a validateTree of another type",
                    "class Tree { fun validateTree() {} }\nfun go(t: Tree) { t.validateTree() }".trimIndent(),
                ),
            )

        private fun passedNotAWalk(): List<Arguments> =
            listOf(passedNotAWalkFirst(), passedNotAWalkRest(), passedNotAWalkLast()).flatten()

        private fun passedNotAWalkFirst(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a call on a collection that is not the children",
                    "fun go(tabs: List<JComponent>) { tabs.forEach { it.revalidate() } }".trimIndent(),
                ),
                Arguments.of(
                    "a loop over a list of components",
                    "fun go(a: JPanel, b: JPanel) { for (c in listOf(a, b)) c.revalidate() }".trimIndent(),
                ),
                Arguments.of(
                    "a call on the container in a loop over something else",
                    "fun go(p: Container) { for (i in 0 until 3) p.revalidate() }".trimIndent(),
                ),
                Arguments.of(
                    "a call on the parent of each child",
                    "fun go(p: Container) { for (c in p.components) c.parent.revalidate() }".trimIndent(),
                ),
                Arguments.of(
                    "an apply on the container in a loop over something else",
                    "fun go(p: Container) { for (i in 0 until 3) p.apply { revalidate() } }".trimIndent(),
                ),
                Arguments.of(
                    "a call on a child outside a loop",
                    "fun go(p: Container) { p.getComponent(0).validate() }".trimIndent(),
                ),
                Arguments.of(
                    "a call on the first child outside a loop",
                    "fun go(p: Container) { p.components.first().revalidate() }".trimIndent(),
                ),
                Arguments.of(
                    "a loop over the children that places them",
                    "fun go(p: Container) { for (c in p.components) c.setBounds(0, 0, 1, 1) }".trimIndent(),
                ),
            )

        private fun passedNotAWalkRest(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a loop over the children that repaints them",
                    "fun go(p: Container) { for (c in p.components) c.repaint() }".trimIndent(),
                ),
                Arguments.of(
                    "a doLayout that places its direct children",
                    """
                    class Flow : JPanel() {
                        override fun doLayout() {
                            super.doLayout()
                            for (c in components) c.setBounds(0, 0, 1, 1)
                        }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a layout manager that places the children of its container",
                    """
                    abstract class Flow : LayoutManager {
                        override fun layoutContainer(parent: Container) {
                            parent.components.forEach { it.setBounds(0, 0, 1, 1) }
                        }
                    }
                    """.trimIndent(),
                ),
            )

        private fun passedNotAWalkLast(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a recursive function that does not invalidate",
                    """
                    fun place(c: Component) {
                        c.setBounds(0, 0, 1, 1)
                        if (c is Container) c.components.forEach(::place)
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a recursive function that does not descend into children",
                    """
                    fun again(c: Component, depth: Int) {
                        c.revalidate()
                        if (depth > 0) again(c, depth - 1)
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a recursion over a tree of values",
                    """
                    fun visit(n: Node) {
                        n.children.forEach(::visit)
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a function that validates a component and calls another function on the children",
                    """
                    fun layOut(c: Container) {
                        c.doLayout()
                        c.components.forEach { place(it) }
                    }
                    fun place(c: Component) {}
                    """.trimIndent(),
                ),
            )

        private fun passedOutsideTheCallee(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a call in an onClick callback of a composable",
                    """
                    @Composable
                    fun show(panel: JPanel) {
                        button(onClick = { panel.revalidate() })
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a call in a listener of a composable",
                    """
                    @Composable
                    fun show(panel: JPanel) {
                        panel.addComponentListener(object : java.awt.event.ComponentAdapter() {
                            override fun componentResized(e: java.awt.event.ComponentEvent) { panel.validate() }
                        })
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a call in a node factory",
                    """
                    @Composable
                    fun show() {
                        node(factory = { JPanel().apply { revalidate() } })
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a validate overload that takes an argument",
                    """
                    class Form
                    class Child : Component() { fun validate(form: Form) {} }
                    fun go(p: Container, form: Form) { p.components.filterIsInstance<Child>().forEach { it.validate(form) } }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "an invalidation of a composition scope",
                    """
                    class Scope { fun invalidate() {} }
                    fun go(scopes: List<Scope>) { scopes.forEach { it.invalidate() } }
                    """.trimIndent(),
                ),
            )

        private fun passedUnresolvedOrForeign(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a validate function that is not a member",
                    """
                    fun validate() {}
                    fun go(p: Container) { for (c in p.components) validate() }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a validateTree that is not a member",
                    """
                    fun validateTree() {}
                    fun go() { validateTree() }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a loop over the result of an extension that lists other types",
                    """
                    fun Component.names(): List<String> = emptyList()
                    fun go(p: Container, c: Component) { for (n in c.names()) p.revalidate() }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a loop over an extension that lists a collection of non-components",
                    """
                    fun Component.names(): List<String> = emptyList()
                    fun go(p: JPanel) { for (n in p.names()) p.revalidate() }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a loop over an extension on something else that lists components",
                    """
                    fun String.parts(): List<Component> = emptyList()
                    fun go(p: JPanel) { for (c in "a".parts()) c.revalidate() }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a call on an iterated lambda parameter other than the children",
                    (
                        "fun go(p: Container, q: List<JPanel>) {\n" +
                            "p.components.forEach { _ -> q.forEach { it.revalidate() } }\n}"
                    ).trimIndent(),
                ),
                Arguments.of(
                    "a call on a local that is not initialized from a child",
                    "fun go(p: Container) { val c = JPanel(); for (i in 0 until 3) c.revalidate() }".trimIndent(),
                ),
                Arguments.of(
                    "a call in a loop whose parameter is not the receiver",
                    "fun go(p: Container, q: JPanel) { for (c in p.components) q.revalidate() }".trimIndent(),
                ),
            )

        private fun reportedChildSources(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a call on a local initialized from a child in a loop",
                    "fun go(p: Container) { val c = p.getComponent(0); for (i in 0 until 3) c.revalidate() }"
                        .trimIndent(),
                    listOf("revalidate()"),
                ),
                Arguments.of(
                    "a call on a child read by an extension that lists components",
                    """
                    fun Component.kids(): List<Component> = emptyList()
                    fun go(p: JPanel) { for (c in p.kids()) c.revalidate() }
                    """.trimIndent(),
                    listOf("revalidate()"),
                ),
                Arguments.of(
                    "a call on a not-null asserted child",
                    "fun go(p: Container) { for (c in p.components) c!!.revalidate() }".trimIndent(),
                    listOf("revalidate()"),
                ),
                Arguments.of(
                    "a call on a cast child",
                    "fun go(p: Container) { for (c in p.components) (c as JComponent).revalidate() }".trimIndent(),
                    listOf("revalidate()"),
                ),
                Arguments.of(
                    "a call on an element of a child array",
                    "fun go(p: Container) { for (i in 0 until 3) p.components[i].revalidate() }".trimIndent(),
                    listOf("revalidate()"),
                ),
                Arguments.of(
                    "a call on a child of a nested receiver chain",
                    (
                        "class Wrap(val panel: Container)\n" +
                            "fun go(w: Wrap) { for (c in w.panel.components) c.revalidate() }"
                    ).trimIndent(),
                    listOf("revalidate()"),
                ),
            )
    }
}
