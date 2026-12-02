// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("AppearanceModifierKt")

package org.jetbrains.compose.swing.modifier.appearance

import org.jetbrains.compose.swing.annotations.InternalSwingUiApi
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.DescriptorOptions
import org.jetbrains.compose.swing.modifier.PropertyElement
import org.jetbrains.compose.swing.modifier.PropertySlotKey
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.modifier.samePropertyValue
import org.jetbrains.compose.swing.util.Key
import org.jetbrains.compose.swing.util.get
import org.jetbrains.compose.swing.util.set
import java.awt.Component
import javax.swing.JComponent

/*
 * Metadata SwingModifiers - auxiliary data that does not change appearance or layout: the component
 * name, look-and-feel client properties, and the test tag.
 */

/**
 * Sets `name` - the key components are looked up by in tests and automation; `null` clears it.
 *
 * @param name a label the component carries for lookup alone: Swing never displays it and never requires
 *   it to be unique.
 * @return this modifier with the name declared on it.
 * @see java.awt.Component.setName
 */
public fun SwingModifier.name(name: String?): SwingModifier = property(NameProperty, name)

/**
 * Tags the component with [tag] so it can be located in tests independently of its name.
 *
 * @param tag the identifier used to find the component.
 * @return this modifier with the test tag declared on it.
 */
public fun SwingModifier.testTag(tag: String): SwingModifier = property(TestTagProperty, tag)

/**
 * The tag [testTag] set on this component, or `null` where it carries none: a component the modifier
 * was never applied to, and one that is no `JComponent` and so holds no client properties at all.
 *
 * A test harness resolves a tagged component through this. What the library publishes is the read; the
 * slot the tag sits in stays its own.
 *
 * Marked [InternalSwingUiApi]; it may change or be removed without notice in any release.
 */
@InternalSwingUiApi
public fun Component.testTagOrNull(): String? = (this as? JComponent)?.get(TEST_TAG_KEY)

/** The client property [testTag] stores its tag under, read back by [testTagOrNull]. */
private val TEST_TAG_KEY: Key<String> = Key("org.jetbrains.compose.swing.testTag")

private val TestTagProperty =
    ComponentPropertyDescriptor<JComponent, String?>(
        name = "testTag",
        read = { it[TEST_TAG_KEY] },
        write = { component, value -> component[TEST_TAG_KEY] = value },
    )

/**
 * Sets a `putClientProperty` entry - the way to reach look-and-feel styling keys
 * and accessibility hints. Each distinct [key] is an independent modifier slot; `null` removes the
 * entry, and removing the declaration puts back the value the component carried before. Requires a
 * `JComponent` target.
 *
 * A look and feel may derive other properties from this entry. Removing the declaration restores the
 * entry. An unchanged declaration leaves the entry as it stands. To run a derivation again, use
 * [org.jetbrains.compose.swing.modifier.key].
 *
 * @param key the property key, matched by equality.
 * @param value the value stored under [key]; a look and feel acts on the change the write announces, not
 *   on later changes made inside the value itself.
 * @return this modifier with the client property declared on it.
 * @see javax.swing.JComponent.putClientProperty
 */
public fun SwingModifier.clientProperty(
    key: Any,
    value: Any?,
): SwingModifier = this then ClientPropertyElement(key, value)

/**
 * A client-property declaration, which holds only its key and value: the descriptor is built when a node first
 * contributes and passed on to the node's later declarations, so an update allocates no more than the element.
 */
private class ClientPropertyElement(
    private val propertyKey: Any,
    value: Any?,
) : PropertyElement<Any?>(value, null) {
    private var built: ComponentPropertyDescriptor<JComponent, Any?>? = null
    private var slot: PropertySlotKey? = null

    override val descriptor: ComponentPropertyDescriptor<JComponent, Any?>
        get() = built ?: clientPropertyDescriptor(propertyKey).also { built = it }

    override val slotKey: PropertySlotKey get() = slot ?: PropertySlotKey.Client(propertyKey).also { slot = it }

    override val name: String get() = "clientProperty"

    override val restores: RestorePolicy get() = RestorePolicy.DeclaredPropertyOnly

    override val declaredValues: Map<String, Any?> get() = mapOf("key" to propertyKey, name to value)

    override fun handlesComponent(componentClass: Class<*>): Boolean =
        JComponent::class.java.isAssignableFrom(componentClass)

    override fun update(node: Node) {
        val previous = node.element as? ClientPropertyElement
        if (previous?.propertyKey == propertyKey) {
            built = previous.built
            slot = previous.slot
        }
        super.update(node)
    }

    override fun equals(other: Any?): Boolean =
        if (other is ClientPropertyElement) {
            propertyKey == other.propertyKey && samePropertyValue(value, other.value)
        } else {
            super.equals(other)
        }

    override fun hashCode(): Int = 31 * propertyKey.hashCode() + value.hashCode()
}

/**
 * The property of the client-property entry [key] names. A client-property slot is the key itself, so
 * declarations of one key share one slot whichever descriptor built them.
 */
private fun clientPropertyDescriptor(key: Any): ComponentPropertyDescriptor<JComponent, Any?> =
    ComponentPropertyDescriptor(
        name = "clientProperty",
        targetType = JComponent::class.java,
        read = { component -> component.getClientProperty(key) },
        write = { component, value -> component.putClientProperty(key, value) },
        slotKey = PropertySlotKey.Client(key),
        options = ClientPropertyOptions,
    )

private val ClientPropertyOptions =
    DescriptorOptions<JComponent, Any?>(
        JComponent::class.java::isAssignableFrom,
        restores = RestorePolicy.DeclaredPropertyOnly,
    )

private val NameProperty =
    ComponentPropertyDescriptor<Component, String?>(
        name = "name",
        read = { it.name },
        write = { component, value -> component.name = value },
    )
