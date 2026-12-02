// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.util.fastAny
import java.awt.Component

/**
 * One Swing property of one or more component types. Define it once, in a top-level `val`, and pass it
 * to `stylePropertyOf` for a style setter, or
 * `styleLocalOf` for a property descendants inherit. A component's own
 * parameter that no style setter covers can declare it through [SwingModifier.property].
 *
 * Build a property of a single component type with the single-type [invoke] overload:
 *
 * ```
 * private val DividerSizeDescriptor =
 *     ComponentPropertyDescriptor<JSplitPane, Int>(
 *         name = "dividerSize",
 *         read = { it.dividerSize },
 *         write = { component, value -> component.dividerSize = value },
 *     )
 * ```
 *
 * Build one that several unrelated types each declare for themselves - `icon`, which `JLabel` and
 * `AbstractButton` each declare on their own, with no shared supertype that does - from
 * [ComponentPropertyAccessor]s built with [accessor], one per type:
 *
 * ```
 * private val IconProperty =
 *     ComponentPropertyDescriptor(
 *         "icon",
 *         accessor<JLabel, Icon?>(
 *             read = { it.icon }, write = { c, v -> c.icon = v }
 *         ),
 *         accessor<AbstractButton, Icon?>(
 *             read = { it.icon }, write = { c, v -> c.icon = v }
 *         ),
 *     )
 * ```
 *
 * Share the descriptor wherever modifiers or styles declare this property. [name] identifies it in
 * inspection and error messages. Both the target type and its predicate must accept a component
 * before the accessors run.
 */
public class ComponentPropertyDescriptor<in T : Component, V>
    internal constructor(
        public val name: String,
        private val targetType: Class<T>,
        private val read: (component: T) -> V,
        private val write: (component: T, value: V) -> Unit,
        internal val slotKey: PropertySlotKey,
        private val options: DescriptorOptions<T, V>,
    ) {
        /** Builds a descriptor with [handles] for target types beyond a single class check. */
        internal constructor(
            name: String,
            targetType: Class<T>,
            read: (component: T) -> V,
            write: (component: T, value: V) -> Unit,
            handles: (componentClass: Class<*>) -> Boolean,
        ) : this(
            name,
            targetType,
            read,
            write,
            PropertySlotKey.Descriptor(name),
            DescriptorOptions(handles),
        )

        internal constructor(
            name: String,
            targetType: Class<T>,
            read: (component: T) -> V,
            write: (component: T, value: V) -> Unit,
            readBack: ((component: T, original: V) -> V)? = null,
        ) : this(
            name,
            targetType,
            read,
            write,
            PropertySlotKey.Descriptor(name),
            DescriptorOptions(targetType::isAssignableFrom, readBack = readBack),
        )

        internal val alsoOverwrites: List<ComponentPropertyDescriptor<*, *>> get() = options.alsoOverwrites

        internal val resets: List<ComponentPropertyDescriptor<*, *>> get() = options.resets

        /** Every property this setter writes: [alsoOverwrites] and [resets]. */
        internal val overwritten: List<ComponentPropertyDescriptor<*, *>> get() = options.overwritten

        /** Whether a later declaration of one of the two wins, which a reset does not decide. */
        internal fun contends(other: ComponentPropertyDescriptor<*, *>): Boolean =
            alsoOverwrites.fastAny { it.slotKey == other.slotKey } ||
                other.alsoOverwrites.fastAny { it.slotKey == slotKey }

        init {
            require(overwritten.distinctBy { it.slotKey }.size == overwritten.size) {
                "Property $name names the same overwritten property more than once."
            }
        }

        internal fun handlesComponent(type: Class<*>): Boolean =
            targetType.isAssignableFrom(type) && options.handles(type)

        internal fun checkTarget(component: Component) {
            check(handlesComponent(component.javaClass)) {
                val target = options.targetDescription ?: targetType.name
                "Property $name requires $target, but the component is a ${component.javaClass.name}"
            }
        }

        internal fun readOriginal(component: Component): V = read(target(component))

        /** What a withdrawal of the property's last contribution puts back; see [RestorePolicy]. */
        public val restorePolicy: RestorePolicy get() = options.restores

        internal fun readAfterRestore(
            component: Component,
            original: V,
        ): V {
            val readBack = options.readBack ?: return readOriginal(component)
            return readBack(target(component), original)
        }

        internal fun writeTo(
            component: Component,
            value: V,
        ) {
            write(target(component), value)
        }

        // checkTarget admits only components the descriptor's accessors can use.
        private fun target(component: Component): T {
            checkTarget(component)
            return targetType.cast(component)
        }

        /** This property's name, which is also how a tool showing a modifier's elements names it. */
        override fun toString(): String = name

        /** The two ways to build a [ComponentPropertyDescriptor]: for one component type, or for several. */
        public companion object {
            /**
             * The property [name] of components of type [T].
             *
             * Declare it once in a function of its own, not inline at a call site, and share it between the
             * modifiers and styles that declare it: each construction is a separate property that shares nothing
             * with another, and a `write` that captures anything is a fresh instance each update.
             *
             * @param name the Swing property [read] and [write] reach.
             * @param read answers with the value a component of type [T] holds.
             * @param write puts a value onto a component of type [T].
             * @param restores what happens when the final contribution leaves.
             * @param alsoOverwrites other properties written by [write]. A later declaration of one of them wins.
             * @param resets properties [write] resets. Each is rewritten after the last write that resets it, so its
             * declared value wins, whichever side of this property it is declared on. A property that resets
             * itself, directly or through other resets, fails.
             */
            @Suppress("LongParameterList") // Every parameter after write has a default and is passed by name.
            public inline operator fun <reified T : Component, V> invoke(
                name: String,
                noinline read: (component: T) -> V,
                noinline write: (component: T, value: V) -> Unit,
                restores: RestorePolicy = RestorePolicy.EverythingWritten,
                alsoOverwrites: List<ComponentPropertyDescriptor<*, *>> = emptyList(),
                resets: List<ComponentPropertyDescriptor<*, *>> = emptyList(),
            ): ComponentPropertyDescriptor<T, V> =
                invoke(
                    name,
                    accessor<T, V>(read, write),
                    restores = restores,
                    alsoOverwrites = alsoOverwrites,
                    resets = resets,
                )

            /**
             * The property [name] that each of [accessors] declares for its own component type.
             *
             * Applying the built property to a component none of [accessors] serves throws IllegalStateException
             * with a message naming the served types, whether that application is a direct declaration or an
             * inherited default. See [SwingModifier.property].
             *
             * @param name the property every case declares under its own accessors.
             * @param accessors one accessor per component type the property serves, built with [accessor].
             * @param restores what happens when the final contribution leaves.
             * @param alsoOverwrites other properties written by the setter. A later declaration of one of them wins.
             * @param resets properties the setter resets. Each is rewritten after the last write that resets it, so its
             * declared value wins, whichever side of this property it is declared on. A property that resets
             * itself, directly or through other resets, fails.
             */
            public operator fun <V> invoke(
                name: String,
                vararg accessors: ComponentPropertyAccessor<*, V>,
                restores: RestorePolicy = RestorePolicy.EverythingWritten,
                alsoOverwrites: List<ComponentPropertyDescriptor<*, *>> = emptyList(),
                resets: List<ComponentPropertyDescriptor<*, *>> = emptyList(),
            ): ComponentPropertyDescriptor<Component, V> =
                fromAccessors(name, accessors, restores, alsoOverwrites, resets)

            private fun <V> fromAccessors(
                name: String,
                accessors: Array<out ComponentPropertyAccessor<*, V>>,
                restores: RestorePolicy,
                alsoOverwrites: List<ComponentPropertyDescriptor<*, *>>,
                resets: List<ComponentPropertyDescriptor<*, *>>,
            ): ComponentPropertyDescriptor<Component, V> {
                val single = accessors.singleOrNull()
                if (single != null) {
                    return ComponentPropertyDescriptor(
                        name,
                        Component::class.java,
                        read = { component -> single.readFrom(component) },
                        write = { component, value -> single.writeTo(component, value) },
                        slotKey = PropertySlotKey.Descriptor(name),
                        options = DescriptorOptions(single::handles, single.typeName, restores, alsoOverwrites, resets),
                    )
                }

                val targetDescription = accessors.joinToString(" or ") { it.typeName }

                fun caseFor(component: Component): ComponentPropertyAccessor<*, V> =
                    accessors.firstOrNull { it.handles(component) }
                        ?: error(
                            "Property $name requires a $targetDescription " +
                                "target, but the component is a ${component.javaClass.name}",
                        )

                return ComponentPropertyDescriptor(
                    name,
                    Component::class.java,
                    read = { component -> caseFor(component).readFrom(component) },
                    write = { component, value -> caseFor(component).writeTo(component, value) },
                    slotKey = PropertySlotKey.Descriptor(name),
                    options =
                        DescriptorOptions(
                            { componentClass -> accessors.any { it.handles(componentClass) } },
                            targetDescription,
                            restores,
                            alsoOverwrites,
                            resets,
                        ),
                )
            }

            /**
             * A [ComponentPropertyAccessor] of [T], for this property's multi-type constructor:
             * `ComponentPropertyDescriptor.accessor<JLabel, Icon?>(read, write)`.
             *
             * @param read answers with the value a component of type [T] holds.
             * @param write puts a value onto a component of type [T].
             */
            public inline fun <reified T : Component, V> accessor(
                noinline read: (component: T) -> V,
                noinline write: (component: T, value: V) -> Unit,
            ): ComponentPropertyAccessor<T, V> = ComponentPropertyAccessor(T::class.java, read, write)
        }

        /**
         * One component type's accessors for a property that several unrelated types declare separately,
         * built with [accessor].
         *
         * [read] and [write] are the accessors of exactly one component type; an accessor never sees a component
         * of any other type, because [handles] gates both.
         */
        public class ComponentPropertyAccessor<T : Component, V>
            @PublishedApi
            internal constructor(
                private val type: Class<T>,
                private val read: (component: T) -> V,
                private val write: (component: T, value: V) -> Unit,
            ) {
                /** The name of the component type this accessor serves, for the mismatch message. */
                internal val typeName: String get() = type.name

                internal fun handles(component: Component): Boolean = type.isInstance(component)

                internal fun handles(componentClass: Class<*>): Boolean = type.isAssignableFrom(componentClass)

                /** Call only when [handles] is `true`. */
                internal fun readFrom(component: Component): V = read(type.cast(component))

                /** Call only when [handles] is `true`. */
                internal fun writeTo(
                    component: Component,
                    value: V,
                ): Unit = write(type.cast(component), value)
            }
    }

/** The parts of a [ComponentPropertyDescriptor] that only some descriptors set. */
internal class DescriptorOptions<in T : Component, V>(
    val handles: (componentClass: Class<*>) -> Boolean,
    /** The target named in the mismatch message, when it is not the descriptor's target type. */
    val targetDescription: String? = null,
    val restores: RestorePolicy = RestorePolicy.EverythingWritten,
    val alsoOverwrites: List<ComponentPropertyDescriptor<*, *>> = emptyList(),
    val resets: List<ComponentPropertyDescriptor<*, *>> = emptyList(),
    val readBack: ((component: T, original: V) -> V)? = null,
) {
    val overwritten: List<ComponentPropertyDescriptor<*, *>> =
        if (resets.isEmpty()) alsoOverwrites else alsoOverwrites + resets
}

internal sealed interface PropertySlotKey {
    fun declaredValues(
        name: String,
        value: Any?,
    ): Map<String, Any?>

    /** Every descriptor of one name on a component shares a slot, each writing through its own setter. */
    data class Descriptor(
        val name: String,
    ) : PropertySlotKey {
        override fun declaredValues(
            name: String,
            value: Any?,
        ): Map<String, Any?> = mapOf(name to value)
    }

    data class Client<K>(
        val key: K,
    ) : PropertySlotKey {
        override fun declaredValues(
            name: String,
            value: Any?,
        ): Map<String, Any?> = mapOf("key" to key, name to value)
    }
}
