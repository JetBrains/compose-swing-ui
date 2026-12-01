// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.utils.createEnvironment
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ModifierNodeInspectablePropertiesTest {
    private fun lint(source: String) =
        assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("ModifierNodeInspectableProperties"))
            .lintWithContext(
                environment,
                sourceWithLibrarySwingModifierImport(source),
                """
                package consumer

                interface SwingModifier {
                    abstract class NodeElement<T>
                }

                object Other {
                    abstract class NodeElement<T>

                    object SwingModifier {
                        abstract class NodeElement<T>
                    }
                }
                """.trimIndent(),
            )

    @Test
    fun `reports an element base subclass that overrides neither member`() {
        val findings =
            lint(
                """
                package sample

                import javax.swing.JComponent

                internal data class BorderSpec(val width: Int)

                private data class BorderElement(
                private val spec: BorderSpec,
                ) : SwingModifier.NodeElement<JComponent, BorderElement.Node>() {
                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    class Node : SwingModifier.ComponentNode<JComponent>()
                }
                """.trimIndent(),
            )

        assertEquals(1, findings.size)
        assertTrue(findings.single().message.contains("overrides neither `name` nor `declaredValues`"))
    }

    @Test
    fun `reports a stateful base and the stateful class below it that overrides neither member`() {
        val findings =
            lint(
                """
                package sample

                import javax.swing.JComponent

                internal data class BorderSpec(val width: Int)

                internal open class BaseElement(
                private val spec: BorderSpec,
                ) : SwingModifier.NodeElement<JComponent, BaseElement.Node>() {
                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    override fun equals(other: Any?): Boolean = other === this
                    override fun hashCode(): Int = System.identityHashCode(this)
                    class Node : SwingModifier.ComponentNode<JComponent>()
                }

                internal class ChildElement(spec: BorderSpec) : BaseElement(spec)
                """.trimIndent(),
            )

        assertEquals(
            listOf("BaseElement", "ChildElement"),
            findings.map { it.message.substringAfter('`').substringBefore('`') },
        )
    }

    @Test
    fun `reports the stateful element beside the node it creates and not the node`() {
        val findings =
            lint(
                """
                package sample

                import javax.swing.JComponent

                internal interface LayoutElement :
                SwingModifier.Element,
                SwingModifier.InspectableElement

                internal abstract class LayoutNode :
                SwingModifier.ComponentNode<JComponent>(),
                LayoutElement

                internal class PaddingNode(var width: Int) : LayoutNode()

                internal data class PaddingElement(val width: Int) : LayoutElement
                """.trimIndent(),
            )

        assertEquals(listOf("PaddingElement"), findings.map { it.message.substringAfter('`').substringBefore('`') })
    }

    @TestFactory
    fun elementsMissingInspectablePropertiesAreReported(): List<DynamicTest> =
        invalidElements.map { (name, source) ->
            dynamicTest(name) {
                assertEquals(1, lint(source).size)
            }
        }

    @TestFactory
    fun validElementsAreNotReported(): List<DynamicTest> =
        validElements.map { (name, source) ->
            dynamicTest(name) {
                assertEquals(0, lint(source).size)
            }
        }

    private val invalidElements =
        listOf(
            "reports an element whose supertype is imported by its simple name" to
                """
                package sample

                import org.jetbrains.compose.swing.modifier.SwingModifier.NodeElement
                import javax.swing.JComponent

                private data class BorderElement(
                private val width: Int,
                ) : NodeElement<JComponent, BorderElement.Node>() {
                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    class Node : SwingModifier.ComponentNode<JComponent>()
                }
                """.trimIndent(),
            "reports an element whose supertype is imported under an alias" to
                """
                package sample

                import org.jetbrains.compose.swing.modifier.SwingModifier.NodeElement as Entry
                import javax.swing.JComponent

                private data class BorderElement(
                private val width: Int,
                ) : Entry<JComponent, BorderElement.Node>() {
                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    class Node : SwingModifier.ComponentNode<JComponent>()
                }
                """.trimIndent(),
            "reports a class two levels below a base that declares neither member" to
                """
                package sample

                import javax.swing.JComponent

                internal abstract class BaseElement : SwingModifier.NodeElement<JComponent, BaseElement.Node>() {
                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    override fun equals(other: Any?): Boolean = other === this
                    override fun hashCode(): Int = System.identityHashCode(this)
                    class Node : SwingModifier.ComponentNode<JComponent>()
                }

                internal abstract class MiddleElement : BaseElement()

                internal class ChildElement(private val width: Int) : MiddleElement()
                """.trimIndent(),
            "reports an element implementing the interface directly" to
                """
                package sample

                internal data class KeyElement(
                val tokens: List<Any?>,
                ) : SwingModifier.Element,
                SwingModifier.InspectableElement
                """.trimIndent(),
            "reports an element qualified by an alias of the library chain" to
                """
                package sample

                import org.jetbrains.compose.swing.modifier.SwingModifier as Chain

                internal data class KeyElement(
                val tokens: List<Any?>,
                ) : Chain.InspectableElement
                """.trimIndent(),
            "reports an element declaring name as a function rather than overriding the property" to
                """
                package sample

                import javax.swing.JComponent

                private data class ToolTipElement(private val text: String) :
                SwingModifier.NodeElement<JComponent, ToolTipElement.Node>() {
                    fun name(): String = text
                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    class Node : SwingModifier.ComponentNode<JComponent>()
                }
                """.trimIndent(),
            "reports an element whose state arrives through a secondary constructor" to
                """
                package sample

                import javax.swing.JComponent

                private class BorderElement : SwingModifier.NodeElement<JComponent, BorderElement.Node> {
                    private var width = 0

                    constructor(width: Int) : super() {
                        this.width = width
                    }

                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    override fun equals(other: Any?): Boolean = other === this
                    override fun hashCode(): Int = System.identityHashCode(this)
                    class Node : SwingModifier.ComponentNode<JComponent>()
                }
                """.trimIndent(),
            "reports an element declaring name as an extension property" to
                """
                package sample

                import javax.swing.JComponent

                internal interface Labels {
                    val String.name: String get() = this
                }

                private data class BorderElement(
                private val width: Int,
                ) : SwingModifier.NodeElement<JComponent, BorderElement.Node>(),
                Labels {
                    override val String.name: String get() = "border"
                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    class Node : SwingModifier.ComponentNode<JComponent>()
                }
                """.trimIndent(),
            "reports a class whose base declares name as an extension property" to
                """
                package sample

                import javax.swing.JComponent

                internal interface Labels {
                    val String.name: String get() = this
                }

                internal abstract class BaseElement :
                SwingModifier.NodeElement<JComponent, BaseElement.Node>(),
                Labels {
                    override val String.name: String get() = "base"
                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    override fun equals(other: Any?): Boolean = other === this
                    override fun hashCode(): Int = System.identityHashCode(this)
                    class Node : SwingModifier.ComponentNode<JComponent>()
                }

                internal class ChildElement(private val width: Int) : BaseElement()
                """.trimIndent(),
            "reports an element whose nested class is the one declaring a name" to
                """
                package sample

                import javax.swing.JComponent

                private data class ToolTipElement(private val text: String) :
                SwingModifier.NodeElement<JComponent, ToolTipElement.Node>() {
                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    class Node : SwingModifier.ComponentNode<JComponent>() {
                        val name: String = "toolTip"
                    }
                }
                """.trimIndent(),
        )

    private val validElements =
        listOf(
            "does not report an element built from nothing" to
                """
                package sample

                import java.awt.Component

                private object InitialFocusElement : SwingModifier.NodeElement<Component, InitialFocusElement.Node>() {
                    override val targetType: Class<Component> get() = Component::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    override fun equals(other: Any?): Boolean = other === this
                    override fun hashCode(): Int = System.identityHashCode(this)
                    class Node : SwingModifier.ComponentNode<Component>()
                }
                """.trimIndent(),
            "does not report an element carrying only a callback" to
                """
                package sample

                import java.awt.Component

                private data class ClickElement(
                private val onClick: () -> Unit,
                ) : SwingModifier.NodeElement<Component, ClickElement.Node>() {
                    override val targetType: Class<Component> get() = Component::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    class Node : SwingModifier.ComponentNode<Component>()
                }
                """.trimIndent(),
            "does not report an unrelated type with the same simple name" to
                """
                package sample

                import consumer.Other
                import java.awt.Component

                private class BorderElement(
                private val width: Int,
                ) : Other.NodeElement<Component>()
                """.trimIndent(),
            "does not report an unrelated type with a doubly qualified SwingModifier" to
                """
                package sample

                import consumer.Other
                import java.awt.Component

                private class BorderElement(
                private val width: Int,
                ) : Other.SwingModifier.NodeElement<Component>()
                """.trimIndent(),
            "does not report a consumer SwingModifier NodeElement" to
                """
                package sample

                import consumer.SwingModifier

                private data class ItemElement(val value: String) : SwingModifier.NodeElement<ItemElement>()
                """.trimIndent(),
            "does not report an element that overrides only the name" to
                """
                package sample

                import java.awt.Component

                private object InitialFocusElement : SwingModifier.NodeElement<Component, InitialFocusElement.Node>() {
                    override val name: String get() = "initialFocus"
                    override val targetType: Class<Component> get() = Component::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    override fun equals(other: Any?): Boolean = other === this
                    override fun hashCode(): Int = System.identityHashCode(this)
                    class Node : SwingModifier.ComponentNode<Component>()
                }
                """.trimIndent(),
            "does not report an element that overrides only the values it declares" to
                """
                package sample

                import javax.swing.JComponent

                internal data class BorderSpec(val width: Int)

                private data class BorderElement(
                private val spec: BorderSpec,
                ) : SwingModifier.NodeElement<JComponent, BorderElement.Node>() {
                    override val declaredValues: Map<String, Any?> get() = mapOf("border" to spec)
                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    class Node : SwingModifier.ComponentNode<JComponent>()
                }
                """.trimIndent(),
            "does not report a shared seam taking its name as a constructor property" to
                """
                package sample

                import java.awt.Component

                internal abstract class PropertyElement<T : Component, V>(
                override val name: String,
                private val value: V,
                ) : SwingModifier.NodeElement<T, PropertyNode<T, V>>()

                internal class PropertyNode<T : Component, V> : SwingModifier.ComponentNode<T>()
                """.trimIndent(),
            "does not report an interface or an abstract class that leaves both to its implementors" to
                """
                package sample

                internal interface PlacementElement :
                SwingModifier.Element,
                SwingModifier.InspectableElement

                internal abstract class NamedElement(private val value: String) : SwingModifier.InspectableElement
                """.trimIndent(),
            "does not report a stateful class inheriting the values from its abstract base" to
                """
                package sample

                import javax.swing.JComponent

                internal abstract class BaseElement(
                override val declaredValues: Map<String, Any?>,
                ) : SwingModifier.NodeElement<JComponent, BaseElement.Node>() {
                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    override fun equals(other: Any?): Boolean = other === this
                    override fun hashCode(): Int = System.identityHashCode(this)
                    class Node : SwingModifier.ComponentNode<JComponent>()
                }

                internal class ChildElement(private val width: Int) : BaseElement(emptyMap())
                """.trimIndent(),
            "does not report a stateful class two levels below a base that overrides a member" to
                """
                package sample

                import javax.swing.JComponent

                internal abstract class BaseElement : SwingModifier.NodeElement<JComponent, BaseElement.Node>() {
                    override val name: String get() = "base"
                    override val targetType: Class<JComponent> get() = JComponent::class.java
                    override fun create(): Node = Node()
                    override fun update(node: Node) {}
                    override fun equals(other: Any?): Boolean = other === this
                    override fun hashCode(): Int = System.identityHashCode(this)
                    class Node : SwingModifier.ComponentNode<JComponent>()
                }

                internal abstract class MiddleElement : BaseElement()

                internal class ChildElement(private val width: Int) : MiddleElement()
                """.trimIndent(),
            "does not report a class inheriting the overrides from its own base" to
                """
                package sample

                internal open class BaseElement : SwingModifier.InspectableElement {
                override val name: String get() = "base"
                }

                internal class InheritingElement(private val width: Int) : BaseElement()
                """.trimIndent(),
            "does not report a class that is not a modifier element" to
                """
                package sample

                internal data class BorderSpec(
                val width: Int,
                ) : Comparable<BorderSpec> {
                override fun compareTo(other: BorderSpec): Int = width - other.width
                }
                """.trimIndent(),
        )

    private companion object {
        private val environment = createEnvironment()
    }
}
