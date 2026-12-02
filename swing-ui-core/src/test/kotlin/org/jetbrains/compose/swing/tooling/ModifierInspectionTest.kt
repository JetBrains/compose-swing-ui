// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.tooling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.TestRecomposer
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.menu.MenuItem
import org.jetbrains.compose.swing.components.style.LabelStyleScope
import org.jetbrains.compose.swing.components.style.Labels
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.composeMenu
import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.SwingRecomposer
import org.jetbrains.compose.swing.core.awaitUntil
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.ModifierInfo
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.clientProperty
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.composed
import org.jetbrains.compose.swing.modifier.datatransfer.clipboard
import org.jetbrains.compose.swing.modifier.datatransfer.draggable
import org.jetbrains.compose.swing.modifier.datatransfer.dropTarget
import org.jetbrains.compose.swing.modifier.datatransfer.onExportDone
import org.jetbrains.compose.swing.modifier.interaction.initialFocus
import org.jetbrains.compose.swing.modifier.interaction.inputVerifier
import org.jetbrains.compose.swing.modifier.interaction.orderedFocusTraversal
import org.jetbrains.compose.swing.modifier.keyboard.onKeyStroke
import org.jetbrains.compose.swing.modifier.layout.layoutConstraint
import org.jetbrains.compose.swing.modifier.listener.mouseListener
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.modifier.visitDeclaredNodes
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.background
import org.jetbrains.compose.swing.style.stylePropertyOf
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.TransferHandler
import javax.swing.UIManager
import javax.swing.border.LineBorder
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

private const val CHAIN_LABEL_TAG = "chain-label"
private const val PLACED_TAG = "chain-placed"
private const val LOOK_AND_FEEL_KEY = "org.jetbrains.compose.swing.test.styling"

/**
 * Behavioral tests for the chain a component carries: what [SwingComponentNode.modifier] answers, and
 * what each element of it reports itself as.
 *
 * The chain is reached through the declaring group, so these turn inspection on the way a tool does and
 * leave it off again - it is process-wide state that would otherwise reach every later test.
 */
class ModifierInspectionTest {
    @AfterTest
    fun turnInspectionOff() = runSwingTest { isDebugInspectorInfoEnabled = false }

    @Test
    fun eachElementOfAChainReportsWhatItIsCalledAndWhatItDeclares() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent {
            Label(
                text = "hello",
                modifier = SwingModifier.testTag(CHAIN_LABEL_TAG).name("greeting"),
            )
        }

        onNodeWithTag(CHAIN_LABEL_TAG).assertProperty(
            listOf(
                "testTag" to mapOf("testTag" to CHAIN_LABEL_TAG),
                "name" to mapOf("name" to "greeting"),
            ),
            "the chain should report every element it declares, in declaration order",
        ) { callerChain() }
    }

    @Test
    fun aChainAnswersWithWhatTheCompositionDeclaredLast() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        var declared by mutableStateOf("first")
        setContent {
            Label(text = "hello", modifier = SwingModifier.testTag(CHAIN_LABEL_TAG).name(declared))
        }
        onNodeWithTag(CHAIN_LABEL_TAG).assertProperty(
            mapOf("name" to "first"),
            "the chain starts on what the first pass declared",
        ) { valuesOf("name") }

        declared = "second"
        awaitIdle()

        onNodeWithTag(CHAIN_LABEL_TAG).assertProperty(
            mapOf("name" to "second"),
            "and follows the composition onto what a later pass declares",
        ) { valuesOf("name") }
    }

    @Test
    fun aComponentDeclaredWithNoModifierUnderNoPublisherCarriesNoStyleSlot() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent { Label(text = "hello") }

        val label = onNodeOfType<JLabel>()
        label.assertTextEquals("hello")
        label.assertProperty(
            emptyList<String>(),
            "a modifier-free label under no publisher carries no style slot in its inspected chain",
        ) { declaredChain().map { it.first } }
        label.assertProperty(
            false,
            "and installs no style node, whatever the inspected chain filters out",
        ) { holdsStyleNode() }
    }

    @Test
    fun aProviderAddedAndRemovedInstallsAndUninstallsTheStyleNodeOfEachLabelBelowIt() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        var providing by mutableStateOf(false)
        var color by mutableStateOf(Color.RED)
        val backgroundWrites = mutableListOf<Any?>()
        setContent {
            Panel(style = { if (providing) provideNestedStyle(Labels) { background(color) } }) {
                Label(
                    "first",
                    modifier = SwingModifier.propertyChangeListener("background") { backgroundWrites += it.newValue },
                )
                Label("second")
            }
        }
        val original = UIManager.getColor("Label.background")
        val texts = listOf("first", "second")

        fun assertLabels(
            styled: Boolean,
            background: Color,
            message: String,
        ) = texts.forEach { text ->
            onNodeWithText(text).apply {
                assertProperty(styled, message) { holdsStyleNode() }
                assertProperty(background, message) { this.background }
            }
        }

        assertLabels(styled = false, original, "no provider installs no style node and leaves each label unstyled")

        providing = true
        awaitIdle()
        assertLabels(styled = true, Color.RED, "a provider installs one and styles each label below it")

        color = Color.BLUE
        awaitIdle()
        assertLabels(styled = true, Color.BLUE, "a state the provided style reads resolves it again")

        providing = false
        awaitIdle()
        assertLabels(styled = false, original, "removing the provider uninstalls it and restores each label")

        backgroundWrites.clear()
        color = Color.GREEN
        awaitIdle()
        assertEquals(emptyList(), backgroundWrites, "a state the removed style read writes nothing")
        assertLabels(styled = false, original, "and leaves each label restored")

        providing = true
        awaitIdle()
        assertLabels(styled = true, Color.GREEN, "adding it again installs it again with the current state")
    }

    @Test
    fun aListenerIsNamedAfterTheEventSourceItRegistersOn() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent {
            Label(
                text = "hello",
                modifier = SwingModifier.testTag(CHAIN_LABEL_TAG).mouseListener { },
            )
        }

        onNodeWithTag(CHAIN_LABEL_TAG).assertProperty(
            listOf("testTag", "mouseListener"),
            "a listener element names the event source it registers on, not the class backing it",
        ) { callerChain().map { it.first } }
    }

    @Test
    fun aPlacementStandsInTheChainAlongsideWhatItLooksLike() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent {
            Panel(PanelLayout.Border()) {
                Label(
                    text = "hello",
                    modifier =
                        SwingModifier
                            .testTag(PLACED_TAG)
                            .layoutConstraint(BorderLayout.NORTH),
                )
            }
        }

        onNodeWithTag(PLACED_TAG).assertProperty(
            listOf(
                "testTag" to mapOf("testTag" to PLACED_TAG),
                "layoutConstraint" to mapOf("constraint" to BorderLayout.NORTH),
            ),
            "where a component sits is declared by the same chain as what it looks like",
        ) { callerChain() }
    }

    @Test
    fun aMenuItemAnswersForItsChainAsAComponentDoes() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        val popup = composeMenu { MenuItem("Cut", onClick = { }, modifier = SwingModifier.name("cut")) }

        val item = popup.getComponent(0)
        assertEquals(
            listOf("name", "actionListener"),
            item.declaredChain().map { it.first },
            "a menu node holds its chain the way a component node does, and what the widget's own " +
                "composable declares, its listener, stands in it after what the caller passed",
        )
        assertEquals(
            mapOf("name" to "cut"),
            item.valuesOf("name"),
            "and reports what the caller declared",
        )
    }

    @Test
    fun aTextEditingElementNamesWhatItInstallsOnTheField() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent {
            TextField(
                value = "text",
                onValueChange = {},
                modifier =
                    SwingModifier
                        .testTag("field")
                        .inputVerifier { true },
            )
        }

        assertEquals(
            emptyMap(),
            declaredBy("field", "inputVerifier"),
            "an input verifier is the behavior itself and carries no values",
        )
    }

    @Test
    fun aFocusOrKeyboardElementNamesTheBehaviorItInstalls() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent {
            Panel(modifier = SwingModifier.testTag("form").orderedFocusTraversal()) {
                Button(
                    text = "OK",
                    onClick = {},
                    modifier =
                        SwingModifier
                            .testTag("ok")
                            .initialFocus()
                            .onKeyStroke("ctrl S") {}
                            .clientProperty(LOOK_AND_FEEL_KEY, "flat"),
                )
            }
        }

        assertEquals(
            mapOf("keyStroke" to KeyStroke.getKeyStroke("ctrl S"), "condition" to JComponent.WHEN_FOCUSED),
            declaredBy("ok", "onKeyStroke"),
            "a key-stroke binding declares the stroke and the focus scope it is live in",
        )
        assertEquals(
            mapOf("key" to LOOK_AND_FEEL_KEY, "clientProperty" to "flat"),
            declaredBy("ok", "clientProperty"),
            "a client property declares the key it writes under beside the value written there",
        )
        assertEquals(
            listOf(emptyMap(), emptyMap()),
            listOf(declaredBy("ok", "initialFocus"), declaredBy("form", "orderedFocusTraversal")),
            "an element that only decides where focus goes carries no values",
        )
    }

    @Test
    fun aDataTransferElementNamesTheDirectionItDeclares() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent {
            Panel {
                Label(
                    "drag",
                    modifier =
                        SwingModifier
                            .testTag("source")
                            .draggable(TransferHandler.COPY) { null }
                            .onExportDone { _, _ -> },
                )
                Label(
                    "drop",
                    modifier =
                        SwingModifier
                            .testTag("target")
                            .dropTarget(TransferHandler.COPY_OR_MOVE, onDrop = { false }),
                )
                Label(
                    "paste",
                    modifier =
                        SwingModifier
                            .testTag("pasted")
                            .clipboard(transferable = { null }, onPaste = { false }, bindKeys = false),
                )
            }
        }

        assertEquals(
            mapOf("exportedActions" to TransferHandler.COPY),
            declaredBy("source", "draggable"),
            "a drag source declares the operations it offers",
        )
        assertEquals(
            emptyMap(),
            declaredBy("source", "onExportDone"),
            "an export-completion callback stands in the chain carrying no values",
        )
        assertEquals(
            mapOf("acceptedActions" to TransferHandler.COPY_OR_MOVE),
            declaredBy("target", "dropTarget"),
            "a drop target declares the operations it accepts",
        )
        assertEquals(
            mapOf("bindKeys" to false),
            declaredBy("pasted", "clipboard"),
            "a clipboard declares whether it binds the platform keystrokes",
        )
    }

    @Test
    fun aDeclarationCarriedByALibraryTypeStillTellsOneArgumentFromAnother() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        val border = LineBorder(Color.RED)
        val otherBorder = LineBorder(Color.BLUE)
        val borderKey = "border"
        setContent {
            Panel {
                Label("a", modifier = SwingModifier.testTag("border-one").clientProperty(borderKey, border))
                Label("b", modifier = SwingModifier.testTag("border-two").clientProperty(borderKey, border))
                Label("c", modifier = SwingModifier.testTag("border-other").clientProperty(borderKey, otherBorder))
            }
        }

        listOf(
            "border" to "clientProperty",
        ).forEach { (tag, element) ->
            val first = declaredBy("$tag-one", element)
            assertEquals(first, declaredBy("$tag-two", element), "$element retains equal arguments")
            assertNotEquals(first, declaredBy("$tag-other", element), "$element distinguishes changed arguments")
        }
    }

    @Test
    fun anElementNamingNothingOfItsOwnIsReportedByItsClassName() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent { Label("hello", modifier = SwingModifier.testTag(CHAIN_LABEL_TAG) then UnnamedElement()) }

        onNodeWithTag(CHAIN_LABEL_TAG).assertProperty(
            listOf("testTag", "UnnamedElement"),
            "an element that names no property of its own is reported by the class it is declared as",
        ) { callerChain().map { it.first } }
    }

    @Test
    fun aComposedEntryIsReportedAsTheEntriesItsFactoryReturned() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent { Label("hello", modifier = SwingModifier.testTag(CHAIN_LABEL_TAG).composed { name("x") }) }

        val node =
            assertNotNull(
                onNodeWithTag(CHAIN_LABEL_TAG).fetch().findDeclaringGroup()?.node as? SwingComponentNode<*>,
                "no composition declared the label",
            )
        assertEquals(
            listOf("testTag" to mapOf("testTag" to CHAIN_LABEL_TAG), "name" to mapOf("name" to "x")),
            node.modifier.foldIn(emptyList<Pair<String, Map<String, Any?>>>()) { acc, element ->
                val inspectable = assertIs<SwingModifier.InspectableElement>(element, "a chain entry: $element")
                acc + (inspectable.name to inspectable.declaredValues)
            },
            "the chain should hold the factory's entries in place of the composed one",
        )
    }

    @Test
    fun aProvidedStyleAddsNoElementToTheChain() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent {
            Panel(style = { provideNestedStyle(Labels) { background(Color.RED) } }) {
                Label("hello", modifier = SwingModifier.testTag(CHAIN_LABEL_TAG).name("greeting"))
            }
        }

        onNodeWithTag(CHAIN_LABEL_TAG).apply {
            assertProperty(Color.RED, "the provided style reaches the label") { background }
            assertProperty(
                listOf("testTag", "name", "styleable"),
                "the chain is the caller's modifier and the style slot; a provided style adds nothing to it",
            ) { declaredChain().map { it.first } }
        }
    }

    @Test
    fun aStyledComponentReportsItsStyleAsTheLastElementOfItsChain() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        val style = SwingStyle<LabelStyleScope> { background(Color.RED) }
        setContent { Label("hello", modifier = SwingModifier.testTag(CHAIN_LABEL_TAG), style = style) }

        onNodeWithTag(CHAIN_LABEL_TAG).fetch().declaredChain().let { chain ->
            assertEquals(
                listOf("testTag", "styleable"),
                chain.map { it.first },
                "the style stands after the modifier as one element; the properties it sets are not elements",
            )
            assertSame(style, chain.last().second["style"], "the style element reports the style the caller passed")
        }
        onNodeWithTag(CHAIN_LABEL_TAG).assertProperty(Color.RED) { background }
    }

    @Test
    fun oneInstalledDeclarationIsReportedUnderOneIdentityAcrossItsWritesAndItsRestore() = runSwingTest {
        val diagnostics = RecordingDiagnostics()
        var propertyValue by mutableStateOf<String?>("first")
        mounted(diagnostics, { Label("target", modifier = SwingModifier.testProperty(propertyValue)) }) {
            propertyValue = "second"
            awaitUntil("the rebound value is written") { diagnostics.declared.size == 2 }
            propertyValue = "third"
            awaitUntil("the third value is written") { diagnostics.declared.size == 3 }
            propertyValue = null
            awaitUntil("the declaration is restored") { diagnostics.restored.isNotEmpty() }

            val identity = diagnostics.declared.first()
            diagnostics.declared.forEach { assertSame(identity, it, "every write reports the installed declaration") }
            assertSame(identity, diagnostics.restored.single(), "its restore reports the same declaration")
            assertNotSame(diagnostics.writtenElements[0], diagnostics.writtenElements[1])
            assertEquals(
                listOf("first", "second", "third"),
                diagnostics.writtenElements.map {
                    assertIs<SwingModifier.InspectableElement>(it).declaredValues["clientProperty"]
                },
                "each write reports the element the composition declared at that write",
            )
            assertSame(
                diagnostics.writtenElements.last(),
                diagnostics.restoredElements.single(),
                "the restore reports the last element that wrote",
            )
            assertEquals(
                setOf(diagnostics.restoredComponents.single()),
                diagnostics.writtenComponents.toSet(),
                "every write and the restore report the one component they act on",
            )
            val property = diagnostics.restoredProperties.single()
            assertEquals("clientProperty", property.descriptor.name)
            assertNull(property.original, "the restore reports the value the component held before the first write")
            assertEquals("third", property.displayed, "and the value the component displayed when the restore began")
        }
    }

    @Test
    fun eachDeclarationOfAComponentIsReportedUnderAnIdentityOfItsOwn() = runSwingTest {
        val diagnostics = RecordingDiagnostics()
        var declared by mutableStateOf(true)
        val both = SwingModifier.clientProperty("testKey", "first").name("declared")
        mounted(diagnostics, { Label("target", modifier = if (declared) both else SwingModifier) }) {
            declared = false
            awaitUntil("both declarations are restored") { diagnostics.restored.size == 2 }

            assertEquals(2, diagnostics.declared.size)
            assertNotSame(diagnostics.declared[0], diagnostics.declared[1])
            assertEquals(
                diagnostics.declared.toSet(),
                diagnostics.restored.toSet(),
                "each restore reports the identity its declaration was written under",
            )
        }
    }

    @Test
    fun anElementBackedStylePropertyIsWrittenAndRestoredUnderItsStyleableDeclaration() = runSwingTest {
        val diagnostics = RecordingDiagnostics()
        val built = mutableListOf<NameElement>()
        val property = stylePropertyOf<Int> { NameElement("styled").also { element -> built += element } }
        var phase by mutableIntStateOf(0)
        val style = SwingStyle<LabelStyleScope> { if (phase < 2) property.provide(phase) }
        mounted(diagnostics, { Label("label", style = style) }) {
            val write = diagnostics.declaredProperties.single()
            assertSame(NameProperty, write.descriptor)
            val label = write.info.component
            assertEquals("styled", label.name)
            val declaration = diagnostics.writtenElements.single()
            val inspection = assertIs<SwingModifier.InspectableElement>(declaration)
            assertEquals("styleable", inspection.name)
            assertSame(style, inspection.declaredValues["style"])

            val first = built.last()
            val initialCount = built.size
            phase = 1
            awaitUntil("the style builds an equal element") { built.size > initialCount }
            val second = built.last()
            assertEquals(first, second)
            assertNotSame(first, second)
            assertSame(declaration, diagnostics.writtenElements.single())

            phase = 2
            awaitUntil("the name is restored") { diagnostics.restoredElements.isNotEmpty() }

            assertSame(declaration, diagnostics.restoredElements.single())
            assertSame(write.info, diagnostics.restored.single())
            assertNull(label.name)
        }
    }

    @Test
    fun aStyleBearingChainAttachedWholeReportsEachDeclarationUnderAnIdentityOfItsOwn() = runSwingTest {
        val diagnostics = RecordingDiagnostics()
        var declared by mutableStateOf(true)
        var color by mutableStateOf(Color.RED)
        mounted(
            diagnostics,
            {
                Label(
                    "target",
                    modifier = if (declared) SwingModifier.name("declared") else SwingModifier,
                    style = { if (declared) background(color) },
                )
            },
        ) {
            assertEquals(2, diagnostics.declared.size, "the modifier and the style property are each declared once")
            assertNotSame(diagnostics.declared[0], diagnostics.declared[1])
            assertEquals(1, diagnostics.writtenComponents.toSet().size)
            val names = diagnostics.writtenElements.map { assertIs<SwingModifier.InspectableElement>(it).name }
            assertEquals(
                setOf("name", "styleable"),
                names.toSet(),
                "the style's winning write is reported under its declaration",
            )
            val background = diagnostics.declared[names.indexOf("styleable")]
            color = Color.BLUE
            awaitUntil("the style writes its updated background") { diagnostics.declared.size == 3 }
            assertSame(background, diagnostics.declared.last(), "the style property keeps its identity on update")

            declared = false
            awaitUntil("both declarations are restored") { diagnostics.restored.size == 2 }
            assertEquals(diagnostics.declared.toSet(), diagnostics.restored.toSet())
        }
    }
}

class ModifierPropertyDiagnosticsTest {
    private val diagnostics = RecordingDiagnostics()

    @Test
    fun declaringPropertyReportsTheDescriptorAndKeepsTheDeclarationIdentity() {
        var value by mutableStateOf("first")
        return withDiagnostics({ Label("target", modifier = SwingModifier.property(NameProperty, value)) }) {
            awaitIdle()
            val first = diagnostics.declaredProperties.single()
            assertSame(NameProperty, first.descriptor)
            assertEquals("first", first.info.component.name)

            value = "second"
            awaitIdle()
            val second = diagnostics.declaredProperties.last()
            assertEquals(2, diagnostics.declaredProperties.size)
            assertSame(NameProperty, second.descriptor)
            assertSame(first.info, second.info)
            assertEquals("second", second.info.component.name)
        }
    }

    @Test
    fun releasingPropertyReportsOnlyTheFinalNoneRelease() {
        val property =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "name",
                read = { it.name },
                write = { label, name -> label.name = name },
                restores = RestorePolicy.None,
            )
        var lower by mutableStateOf(true)
        var upper by mutableStateOf(true)
        return withDiagnostics({
            val first = if (lower) SwingModifier.property(property, "first") else SwingModifier
            val second = if (upper) SwingModifier.property(property, "second") else SwingModifier
            Label("target", modifier = first then second)
        }) {
            awaitIdle()
            assertEquals(
                "second",
                diagnostics.declared
                    .single()
                    .component
                    .name,
            )

            upper = false
            awaitIdle()
            val kept = diagnostics.declared.last()
            assertEquals("first", kept.component.name)
            assertEquals(emptyList(), diagnostics.releasedProperties)

            lower = false
            awaitIdle()
            val released = diagnostics.releasedProperties.single()
            assertSame(property, released.descriptor)
            assertSame(kept, released.info)
            assertEquals("first", released.info.component.name)
            assertEquals(emptyList(), diagnostics.restored)
        }
    }

    private fun withDiagnostics(
        content: @Composable () -> Unit,
        test: suspend TestRecomposer.() -> Unit,
    ) = runSwingTest(context = diagnostics) {
        val parent = TestRecomposer(this)
        val handle = JPanel().setContent(parent = parent.recomposer, content = content)
        try {
            parent.test()
        } finally {
            handle.dispose()
            parent.cancel()
        }
    }
}

/** What the element named [element] declares in the chain the component tagged [tag] carries. */
private fun ComposeSwingTest.declaredBy(
    tag: String,
    element: String,
): Map<String, Any?> = onNodeWithTag(tag).fetch().valuesOf(element)

/** The chain this component carries, as the name and values each element reports. */
private fun Component.declaredChain(): List<Pair<String, Map<String, Any?>>> =
    elementsOf(declaringNode().modifier).map { it.name to it.declaredValues }

private fun Component.holdsStyleNode(): Boolean {
    var found = false
    (declaringNode() as SwingNodeHolder<*>).visitDeclaredNodes { if (it is StyleNode) found = true }
    return found
}

private fun Component.declaringNode(): SwingComponentNode<*> =
    assertNotNull(findDeclaringGroup()?.node as? SwingComponentNode<*>, "no composition declared $this")

/** The chain this component carries ahead of the widget's own style slot, which stands last where it has one. */
private fun Component.callerChain(): List<Pair<String, Map<String, Any?>>> =
    declaredChain().let { chain -> if (chain.lastOrNull()?.first == "styleable") chain.dropLast(1) else chain }

/** What the element named [name] declares in this component's chain. */
private fun Component.valuesOf(name: String): Map<String, Any?> =
    assertNotNull(declaredChain().firstOrNull { it.first == name }, "no $name element in the chain").second

/** The modifier's entries that describe themselves, in declaration order. */
private fun elementsOf(modifier: SwingModifier): List<SwingModifier.InspectableElement> =
    modifier.foldIn(mutableListOf()) { acc, element ->
        acc.apply { if (element is SwingModifier.InspectableElement) add(element) }
    }

/** A chain element declaring nothing, standing for one that names no property of its own. */
private class UnnamedElement : SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): SwingModifier.ComponentNode<Component> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<Component>): Unit = Unit

    override fun equals(other: Any?): Boolean = other is UnnamedElement

    override fun hashCode(): Int = javaClass.hashCode()
}

/** Mounts [content] over a recomposer that reports to [diagnostics], runs [body], and disposes both. */
private suspend fun mounted(
    diagnostics: SwingCompositionDiagnostics,
    content: @Composable () -> Unit,
    body: suspend () -> Unit,
) {
    val recomposer = SwingRecomposer.create(JPanel(), effectContext = diagnostics)
    val handle = JPanel().setContent(parent = recomposer.compositionContext, content = content)
    try {
        body()
    } finally {
        handle.dispose()
        recomposer.dispose()
    }
}

private fun SwingModifier.testProperty(value: String?): SwingModifier =
    if (value == null) this else clientProperty("testKey", value)

/** Records every declaration the composition reports, with the element each write was made for. */
private class RecordingDiagnostics : SwingCompositionDiagnostics {
    val declared = mutableListOf<ModifierInfo>()
    val writtenElements = mutableListOf<SwingModifier.Element>()
    val writtenComponents = mutableListOf<Component>()
    val restored = mutableListOf<ModifierInfo>()
    val restoredElements = mutableListOf<SwingModifier.Element>()
    val restoredComponents = mutableListOf<Component>()
    val restoredProperties = mutableListOf<RestoredProperty>()
    val declaredProperties = mutableListOf<PropertyAction>()
    val releasedProperties = mutableListOf<PropertyAction>()

    override fun declaring(
        info: ModifierInfo,
        write: () -> Unit,
    ) {
        declared += info
        writtenElements += info.modifier
        writtenComponents += info.component
        write()
    }

    override fun restoring(
        info: ModifierInfo,
        restore: () -> Unit,
    ) {
        restored += info
        restoredElements += info.modifier
        restoredComponents += info.component
        restore()
    }

    override fun <V> declaringProperty(
        info: ModifierInfo,
        descriptor: ComponentPropertyDescriptor<*, V>,
        write: () -> Unit,
    ) {
        declaredProperties += PropertyAction(info, descriptor)
        super.declaringProperty(info, descriptor, write)
    }

    override fun <V> restoringProperty(
        info: ModifierInfo,
        descriptor: ComponentPropertyDescriptor<*, V>,
        original: V,
        read: () -> V,
        restore: () -> Unit,
    ) {
        restoredProperties += RestoredProperty(descriptor, original, read())
        super.restoringProperty(info, descriptor, original, read, restore)
    }

    override fun <V> releasingProperty(
        info: ModifierInfo,
        descriptor: ComponentPropertyDescriptor<*, V>,
    ) {
        releasedProperties += PropertyAction(info, descriptor)
    }
}

private class PropertyAction(
    val info: ModifierInfo,
    val descriptor: ComponentPropertyDescriptor<*, *>,
)

private class RestoredProperty(
    val descriptor: ComponentPropertyDescriptor<*, *>,
    val original: Any?,
    val displayed: Any?,
)

private data class NameElement(
    val value: String,
) : SwingModifier.NodeElement<Component, NameElement.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val name: String get() = "name"

    override val declaredValues: Map<String, Any?> get() = mapOf(name to value)

    override fun create(): Node = Node(value)

    override fun update(node: Node) {
        node.value = value
    }

    class Node(
        var value: String,
    ) : SwingModifier.ComponentNode<Component>(),
        PropertyModifierNode {
        override fun ComponentPropertyScope.applyProperties() {
            set(NameProperty, value)
        }
    }
}

private val NameProperty =
    ComponentPropertyDescriptor.invoke<JLabel, String?>(
        name = "name",
        read = { component -> component.name },
        write = { component, value -> component.name = value },
    )
