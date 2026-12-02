// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentElement
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.ParentRequirementElement
import org.jetbrains.compose.swing.layout.ParentSlotElement
import org.jetbrains.compose.swing.layout.requireInheritableIsNotAdditive
import org.jetbrains.compose.swing.modifier.layout.SlotElement
import org.jetbrains.compose.swing.node.ImplicitDeclaration
import org.jetbrains.compose.swing.node.isMaskedBy
import org.jetbrains.compose.swing.style.StyleElement
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed

/** Collects node elements in declaration order and resolves declarations interpreted by the parent. */
internal class ModifierPartition(
    capacity: Int = 0,
) {
    val positional: List<SwingModifier.Element> get() = elements
    private val elements = ArrayList<SwingModifier.Element>(capacity)

    var hasStyle: Boolean = false
        private set

    var hasMultipleStyles: Boolean = false
        private set

    private val pendingParentDeclarations = ArrayList<ParentElement>()

    private var resolvedParentDeclarations: ResolvedParentDeclarations? = null

    /** The parent-layout declarations retained after their [key][ParentElement.key] resolution. */
    val parentDeclarations: List<ParentElement>
        get() = resolved().declarations

    /** The parent data folded from the retained [ParentDataModifier]s, or `null` where none is declared. */
    val parentData: Any?
        get() = resolved().parentData

    /** The family of [parentData], or `null` where no parent-data modifier is declared. */
    val parentProtocol: ParentProtocol<*>?
        get() = resolved().parentProtocol

    /** The retained parent-layout declarations a measuring parent still interprets after parent-data folding. */
    val parentLayoutElements: List<ParentLayoutElement>
        get() = resolved().elements

    /** The one retained built-in slot declaration, or `null` when none remains. */
    val slot: SlotElement<*>?
        get() = resolved().slot

    /**
     * The keys the modifier ties its application to, in the order they stand, or `null` where it
     * declares none - which is a key of its own: a modifier that gives its keys up is applied from
     * scratch the way one that changes them is.
     */
    val keys: List<Any?>? get() = if (keyElements.isEmpty()) null else keyElements.flatMap { it.tokens }

    /** The key declarations the walk has taken, so one declared twice is not counted twice. */
    private var keyElements: List<KeyElement> = emptyList()

    /**
     * Routes one entry of the modifier being applied to whatever reads it.
     *
     * @param element the entry to route.
     */
    fun take(element: SwingModifier.Element) {
        element.requireSingleElementRole()
        when (element) {
            is SwingModifier.NodeElement<*, *> -> {
                takeElement(element)
            }

            is ParentElement -> {
                takeParentElement(element)
            }

            is KeyElement -> {
                takeKeys(element)
            }

            else -> {
                throw IllegalArgumentException(
                    "A modifier entry is either a SwingModifier.NodeElement, which carries the node that " +
                        "writes onto the component, or one of the declarations this library reads itself. " +
                        "${element.javaClass.name} is neither, and nothing would apply it. Extend " +
                        "SwingModifier.NodeElement instead.",
                )
            }
        }
    }

    private fun takeElement(element: SwingModifier.NodeElement<*, *>) {
        if (element is StyleElement<*, *>) {
            hasMultipleStyles = hasStyle
            hasStyle = true
        }
        val singleton =
            elements.fastFirstOrNull {
                it is SwingModifier.NodeElement<*, *> && it.javaClass === element.javaClass &&
                    (!it.allowsRedeclaration || !element.allowsRedeclaration) &&
                    it.sameStyleTarget(element)
            } as? SwingModifier.NodeElement<*, *>
        if (singleton != null) {
            element.requireRedeclarationAllowed(singleton)
            return
        }
        elements.add(element)
    }

    fun inherit(
        declarations: List<ImplicitDeclaration>,
        previous: ModifierPositions?,
    ) {
        var position = elements.size
        elements.addAll(declarations)
        previous?.elements?.fastForEachIndexed { index, element ->
            if (element is ImplicitDeclaration) {
                val supplied = elements.indexOfFirst { it is ImplicitDeclaration && it.key === element.key }
                if (supplied >= 0) {
                    position = supplied + 1
                } else if (previous.recordAt(index) != null && !element.key.isMaskedBy(elements)) {
                    elements.add(position++, ImplicitDeclaration(element.key, provider = null))
                }
            }
        }
    }

    private fun takeParentElement(element: ParentElement) {
        if (element is ParentLayoutElement) element.requireInheritableIsNotAdditive()
        resolvedParentDeclarations = null
        pendingParentDeclarations.add(element)
        if (!element.additive) {
            elements.removeAll { it is ParentLayoutNodeElement<*> && !it.additive && it.key == element.key }
        }
        if (element is ParentLayoutNodeElement<*> && element !is ParentDataModifier) elements.add(element)
    }

    /** Folds the retained parent data only after key resolution, so replaced declarations cannot contribute. */
    internal fun resolved(): ResolvedParentDeclarations {
        resolvedParentDeclarations?.let { return it }
        val resolved = resolveParentDeclarations(pendingParentDeclarations)
        resolvedParentDeclarations = resolved
        return resolved
    }

    /**
     * Declaring again adds keys, so a builder tying its own writes to a key keeps its caller's. One
     * declaration repeated adds nothing the modifier is not already tied to.
     */
    private fun takeKeys(element: KeyElement) {
        // Last wins the place as well as the value, the way a property key does: a declaration repeated
        // stands where it was declared last, and counts once.
        keyElements = keyElements.filterNot { it == element } + element
    }
}

/** This modifier's parent declarations, resolved by [resolveParentDeclarations]. Reads no other entry's key. */
internal fun SwingModifier.resolvedParentDeclarations(): ResolvedParentDeclarations =
    resolveParentDeclarations(
        foldIn(ArrayList<ParentElement>()) { declarations, element ->
            if (element is ParentElement) declarations.add(element)
            declarations
        },
    )

/**
 * [declarations] resolved by [key][ParentElement.key]: each non-additive key keeps its last declaration, and the
 * retained parent data folds in declaration order. Refuses parent data of two layout families, and more than one
 * slot.
 */
internal fun resolveParentDeclarations(declarations: List<ParentElement>): ResolvedParentDeclarations {
    if (declarations.isEmpty()) return NoParentDeclarations
    val retained = retainedParentDeclarations(declarations)
    val parentProtocol = parentProtocol(retained)
    var parentData: Any? = null
    var slot: ParentSlotElement? = null
    var slotCount = 0
    val elements = ArrayList<ParentLayoutElement>()
    retained.fastForEach { element ->
        if (element is ParentDataModifier) parentData = element.modifyParentData(parentData)
        if (element is ParentSlotElement) {
            slot = element
            slotCount++
        }
        if (element is ParentLayoutElement && element !is ParentDataModifier) elements.add(element)
    }
    require(slotCount <= 1) {
        "A modifier can retain at most one parent slot declaration."
    }
    require(slot == null || slot is SlotElement<*>) {
        "Parent slot declarations must be created with SwingModifier.slot()."
    }
    return ResolvedParentDeclarations(
        declarations = retained,
        parentData = parentData,
        parentProtocol = parentProtocol,
        elements = elements,
        slot = slot,
    )
}

/** Validates the entire parent-data family before any declaration folds its data. */
private fun parentProtocol(declarations: List<ParentElement>): ParentProtocol<*>? {
    var parentProtocol: ParentProtocol<*>? = null
    var compatible = true
    declarations.fastForEach { element ->
        if (compatible && element is ParentDataModifier) {
            if (parentProtocol == null) parentProtocol = element.parentProtocol
            if (element.parentProtocol !== parentProtocol) compatible = false
        }
    }
    require(compatible) {
        val types = ArrayList<String>()
        declarations.fastForEach { element ->
            if (element is ParentDataModifier) {
                val description = element.parentProtocol.description
                if (description !in types) types.add(description)
            }
        }
        "A child declares parent data for incompatible layout families: ${types.joinToString()}. " +
            "Apply declarations only from the scope of its immediate parent."
    }
    return parentProtocol
}

/** Keeps each non-additive key's final declaration without moving it across additive declarations. */
internal fun retainedParentDeclarations(declarations: List<ParentElement>): List<ParentElement> {
    if (declarations.isEmpty()) return emptyList()
    val retained = ArrayList<ParentElement>(declarations.size)
    val seenKeys = HashSet<Any>()
    declarations.asReversed().fastForEach { element ->
        if (element.additive || seenKeys.add(element.key)) retained.add(element)
    }
    retained.reverse()
    return retained
}

/**
 * What [resolveParentDeclarations] keeps of a list of parent declarations.
 *
 * @property declarations the retained declarations, in declaration order.
 * @property parentData the parent data the retained [ParentDataModifier]s fold to, or `null` where none is declared.
 * @property parentProtocol the family of [parentData], or `null` without a parent-data modifier.
 * @property elements the retained parent-layout declarations that fold no parent data.
 * @property slot the one retained slot declaration, or `null` when none remains.
 */
internal class ResolvedParentDeclarations(
    val declarations: List<ParentElement>,
    val parentData: Any?,
    val parentProtocol: ParentProtocol<*>?,
    val elements: List<ParentLayoutElement>,
    val slot: SlotElement<*>?,
)

/** What a list declaring no parent element resolves to. */
private val NoParentDeclarations =
    ResolvedParentDeclarations(
        declarations = emptyList(),
        parentData = null,
        parentProtocol = null,
        elements = emptyList(),
        slot = null,
    )

/** Rejects an element that declares both component writes and parent layout data. */
internal fun SwingModifier.Element.requireSingleElementRole() {
    require(
        this !is ParentRequirementElement ||
            (this !is ParentLayoutElement && this !is ParentSlotElement && this !is SwingModifier.NodeElement<*, *>),
    ) {
        "${javaClass.name} is a parent requirement and cannot also be a layout element, parent data, a slot or " +
            "a SwingModifier.NodeElement."
    }
    require(this !is SwingModifier.NodeElement<*, *> || this !is ParentLayoutElement) {
        "A modifier entry cannot both write a component through SwingModifier.NodeElement and " +
            "declare layout data to its parent through ParentLayoutElement. " +
            "Split it into one entry for each responsibility."
    }
}
