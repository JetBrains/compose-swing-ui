// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.components.style

import org.jetbrains.compose.swing.annotations.CaretUpdatePolicy
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.invalidateProperties
import org.jetbrains.compose.swing.node.runReportingUncaught
import org.jetbrains.compose.swing.style.stylePropertyOf
import java.beans.PropertyChangeListener
import java.lang.ref.WeakReference
import javax.swing.text.Caret
import javax.swing.text.DefaultCaret
import javax.swing.text.JTextComponent

/**
 * Installs [caret] as the text component's caret.
 * A style that stops setting it restores the component's previous caret.
 *
 * Keep one caret instance across recompositions with `remember` or an `object`.
 * Installing a new caret resets its position to offset 0 and clears the selection.
 * Reinstalling a caret preserves the component's position and selection.
 * Use [caretBlinkRate] to enable blinking, since a look and feel gives its blink rate only to the caret
 * it creates itself.
 * The caret stays installed when the look and feel changes, because a look and feel replaces only a caret it created.
 *
 * Use a custom caret to control whether the selection remains visible while the component is unfocused.
 * [navigationFilter][org.jetbrains.compose.swing.components.modifier.interaction.navigationFilter]
 * controls where the caret may move.
 * `DocumentState.selection` controls the component's selection.
 *
 * @param caret the caret the component navigates and selects with.
 * @see javax.swing.text.JTextComponent.setCaret
 */
public fun TextStyleScope.caret(caret: Caret): Unit = CaretProperty.provide(caret)

/**
 * Sets the delay in milliseconds between showing and hiding the component's caret.
 * `0` disables blinking.
 *
 * Declare the rate after [caret] to apply it to a caret installed by the style.
 * A later direct caret replacement keeps the rate of the arriving caret.
 * A style that stops setting it restores the original rate on the current caret.
 * A replaced caret keeps the rate it was given.
 * A look and feel change reapplies the rate to the caret it installs.
 *
 * @param rate the delay in milliseconds between blinks, or `0` for a caret that does not blink.
 * @see javax.swing.text.Caret.setBlinkRate
 */
public fun TextStyleScope.caretBlinkRate(rate: Int): Unit = CaretBlinkRateProperty.provide(rate)

/**
 * Sets how document edits affect the caret's position and scrolling.
 *
 * [DefaultCaret.ALWAYS_UPDATE] updates the caret's position for edits on any thread.
 * It scrolls to keep the caret visible.
 * [DefaultCaret.NEVER_UPDATE] keeps the caret at its current offset without scrolling.
 * If a removal leaves that offset past the end of the document, the caret moves to the end.
 * [DefaultCaret.UPDATE_WHEN_ON_EDT] is the default.
 * It updates the caret's position only for edits on the event dispatch thread.
 *
 * Applying the policy requires a [DefaultCaret].
 * Declaration order and restoration follow the same rules as [caretBlinkRate].
 *
 * @param policy the update constant written to the caret the component carries.
 * @see javax.swing.text.DefaultCaret.setUpdatePolicy
 */
public fun TextStyleScope.caretUpdatePolicy(
    @CaretUpdatePolicy policy: Int,
): Unit = CaretUpdatePolicyProperty.provide(policy)

internal val CaretProperty = stylePropertyOf { caret: Caret -> CaretElement(caret) }
internal val CaretBlinkRateProperty = stylePropertyOf(::CaretBlinkRateElement)
internal val CaretUpdatePolicyProperty = stylePropertyOf(::CaretUpdatePolicyElement)

/** The blink rate of the caret the component carries, which is the one a replacement caret is given. */
private val CaretBlinkRateDescriptor =
    ComponentPropertyDescriptor<JTextComponent, Int?>(
        "caretBlinkRate",
        read = { it.caret?.blinkRate },
        write = { component, value -> if (value != null) component.caret?.writeBlinkRate(value) },
    )

/** The update policy of the caret the component carries, which is the one a replacement caret is given. */
private val CaretUpdatePolicyDescriptor =
    ComponentPropertyDescriptor<JTextComponent, Int?>(
        "caretUpdatePolicy",
        read = { (it.caret as? DefaultCaret)?.updatePolicy },
        write = { component, value -> if (value != null) component.caret?.writeUpdatePolicy(value) },
    )

private val CaretDescriptor =
    ComponentPropertyDescriptor<JTextComponent, Caret?>(
        "caret",
        read = { it.caret },
        write = { component, value -> component.installCaret(value) },
        resets = listOf(CaretBlinkRateDescriptor, CaretUpdatePolicyDescriptor),
        // The caret installs itself on the component, resetting the position and selection it keeps.
        restores = RestorePolicy.DeclaredPropertyOnly,
    )

// Zeroed first: a caret given a rate before it has an editable component stashes it, and a later nonzero write
// reaches the blink timer while the caret returns the cached rate. Only a zero rate drops the stash, and a look
// and feel that gives its caret a rate as it installs - before the caret is told which component it is on - leaves
// every caret it builds in that state.
private fun Caret.writeBlinkRate(rate: Int) {
    blinkRate = 0
    if (rate != 0) blinkRate = rate
}

private fun Caret.writeUpdatePolicy(policy: Int) {
    asDefaultCaret().updatePolicy = policy
}

/** This caret as the [DefaultCaret] a policy is written to. */
private fun Caret.asDefaultCaret(): DefaultCaret {
    require(this is DefaultCaret) {
        "caretUpdatePolicy requires a ${DefaultCaret::class.java.name} caret, but the caret is a ${javaClass.name}"
    }
    return this
}

/**
 * A property of the caret a text component carries, declared on the component.
 *
 * The caret is the object written to, and the component replaces it - a look and feel installing one of
 * its own, another element declaring one - so the declaration is written again onto whichever caret the
 * component announces next, and a component reports the look and feel it took once that look and feel
 * has installed its caret and given it the defaults' value.
 *
 * What is put back goes onto the caret the component carries when the declaration leaves. A component
 * that took a different caret while the declaration stood would otherwise be left carrying the declared
 * value with nothing declaring it, the restore having gone to a caret it had already let go of.
 */
internal open class CaretPropertyElement(
    override val name: String,
    private val value: Int,
    private val overwritten: ComponentPropertyDescriptor<JTextComponent, Int?>,
) : SwingModifier.NodeElement<JTextComponent, CaretPropertyElement.Node>() {
    override val targetType: Class<JTextComponent> get() = JTextComponent::class.java

    override val declaredValues: Map<String, Any?> get() = mapOf(name to value)

    override val restores: RestorePolicy get() = RestorePolicy.None

    override fun create(): Node = Node(this)

    override fun update(node: Node) {
        node.element = this
    }

    override fun equals(other: Any?): Boolean =
        javaClass == other?.javaClass && value == (other as CaretPropertyElement).value

    override fun hashCode(): Int = 31 * javaClass.hashCode() + value

    class Node(
        var element: CaretPropertyElement,
    ) : SwingModifier.ComponentNode<JTextComponent>(),
        PropertyModifierNode {
        // A look and feel that replaces the caret gives the new one its own rate and policy after the replacement,
        // so the replacement counts as a caret write, which rewrites the rate and policy the caret's setter facts name.
        private var lookAndFeelChanged = false
        private val uiChanged =
            PropertyChangeListener {
                lookAndFeelChanged = true
                invalidateProperties()
            }

        override fun onAttach() {
            component.addPropertyChangeListener("UI", uiChanged)
        }

        override fun onDetach() {
            component.removePropertyChangeListener("UI", uiChanged)
        }

        override fun ComponentPropertyScope.applyProperties() {
            set(element.overwritten, element.value)
            if (lookAndFeelChanged) {
                lookAndFeelChanged = false
                set(CaretDescriptor, component.caret)
                // The caret slot only carries the replacement; the next update releases it with the caret in place.
                invalidateProperties()
            }
        }
    }
}

/** The element that sets the caret's blink rate to [rate]. */
internal class CaretBlinkRateElement(
    rate: Int,
) : CaretPropertyElement(
        name = "caretBlinkRate",
        value = rate,
        overwritten = CaretBlinkRateDescriptor,
    )

/** The element that sets the caret's update policy to [policy]. */
internal class CaretUpdatePolicyElement(
    @CaretUpdatePolicy policy: Int,
) : CaretPropertyElement(
        name = "caretUpdatePolicy",
        value = policy,
        overwritten = CaretUpdatePolicyDescriptor,
    )

/**
 * Installs the declared caret on the component and puts back the one it replaced when the element
 * leaves the style.
 *
 * Two elements are equal when they hold the *same* caret - identity, because a caret is a stateful
 * object carrying the position and selection it has navigated to, so an equal-looking replacement is a
 * different caret starting over.
 */
internal class CaretElement(
    private val caret: Caret,
) : SwingModifier.NodeElement<JTextComponent, CaretElement.Node>() {
    override val name: String get() = "caret"

    override val declaredValues: Map<String, Any?> get() = mapOf("caret" to caret)
    override val targetType: Class<JTextComponent> get() = JTextComponent::class.java

    override val restores: RestorePolicy get() = RestorePolicy.DeclaredPropertyOnly

    override fun create(): Node = Node(this)

    override fun update(node: Node) {
        node.element = this
    }

    override fun equals(other: Any?): Boolean = other is CaretElement && caret === other.caret

    override fun hashCode(): Int = System.identityHashCode(caret)

    class Node(
        var element: CaretElement,
    ) : SwingModifier.ComponentNode<JTextComponent>(),
        PropertyModifierNode {
        override fun ComponentPropertyScope.applyProperties() {
            set(CaretDescriptor, element.caret)
        }
    }
}

private class CaretHistory {
    val previous = mutableListOf<WeakReference<Caret>>()
}

private fun JTextComponent.installCaret(next: Caret?) {
    val current = caret
    if (current === next) return

    val historyKey = CaretHistory::class.java
    val history =
        historyKey.cast(getClientProperty(historyKey))
            ?: CaretHistory().also { putClientProperty(historyKey, it) }
    val previous = history.previous
    previous.removeAll { it.get() == null }
    if (current != null && previous.none { it.get() === current }) {
        previous += WeakReference(current)
    }

    if (next != null && previous.any { it.get() === next }) {
        replaceCaretKeepingSelection(next)
    } else {
        // A listener on the component that throws from the install is reported; the install stands.
        runReportingUncaught { caret = next }
    }
}

/** Preserves the component's selection when a caret returns to it. */
private fun JTextComponent.replaceCaretKeepingSelection(next: Caret) {
    val dot = caret?.dot ?: 0
    val mark = caret?.mark ?: dot
    runReportingUncaught { caret = next }
    next.dot = mark
    if (dot != mark) next.moveDot(dot)
}
