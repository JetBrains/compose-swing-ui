// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.test

import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ModifierInfo
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier.InspectableElement
import org.jetbrains.compose.swing.modifier.SwingModifier.NodeElement
import java.awt.Component
import java.util.IdentityHashMap

/**
 * Holds every modifier write to putting back what it overwrote: once every declaration that wrote a property
 * has left, the property is where the component's modifier found it.
 *
 * What a write lands on is learned by reading the component around it, never by naming properties: a
 * write reaches more than the property its declaration names - a coarse geometry covers each axis, a look
 * and feel answering a setter re-derives a font - and a check naming what it expects would be blind to
 * exactly the property a new builder forgets to name. Only the property a slot names for
 * itself - its descriptor's name - is taken on its word, and compared through the descriptor as [comparedEqual]
 * matches it: a setter that wraps the renderer it is given never answers the original instance again. The properties
 * read are the ones [comparedPropertiesOf] names.
 *
 * Each departing declaration, slot or node, is held to what its [NodeElement.restores] undertakes.
 * [RestorePolicy.EverythingWritten] holds it to every compared property its writes changed, and
 * [RestorePolicy.DeclaredPropertyOnly] only to the one property it declares. [RestorePolicy.None] is owed nothing
 * on the way out: a slot's release drops its record without a comparison. What such a declaration wrote is recorded
 * like any other write, so a property it goes on writing is not owed by a declaration leaving beside it.
 *
 * [report] is given one failure per departing declaration, naming every property that declaration left where
 * the modifier did not find it. A departure is compared when its modifier update completes, after the component
 * has been given its remaining declared nodes, so a component may finish a restore in that notification.
 *
 * Only the insets can move with no modifier writing them and still be owed by no declaration: a component's
 * paint outsets derive them. They are read again right before each write or restore on the component and again
 * when the modifier update settles, and insets found away from where the last of them left them are owed by no
 * departing declaration until their record is dropped. The cost is that a missed restore of the insets then goes
 * unreported.
 */
internal class ModifierRestoreCheck(
    private val report: (Throwable) -> Unit,
) : SwingCompositionDiagnostics {
    private val watched = IdentityHashMap<Component, WatchedComponent>()

    /** Counts the writes seen, so a slot restore can tell that a later write landed while it ran. */
    private var writes = 0

    override fun declaring(
        info: ModifierInfo,
        write: () -> Unit,
    ) {
        writes++
        val component = info.component
        watched
            .getOrPut(component) { WatchedComponent(component, report) }
            .wrote(info, emptySet(), write)
    }

    override fun <V> declaringProperty(
        info: ModifierInfo,
        descriptor: ComponentPropertyDescriptor<*, V>,
        write: () -> Unit,
    ) {
        writes++
        val component = info.component
        watched
            .getOrPut(component) { WatchedComponent(component, report) }
            .wrote(descriptor, setOf(descriptor.name), write)
    }

    override fun restoring(
        info: ModifierInfo,
        restore: () -> Unit,
    ) {
        writes++
        val component = info.component
        val watch = watched[component] ?: return restore()
        watch.left(info, info.modifier.displayName(), restore, info.modifier.restorePolicy())
    }

    override fun <V> restoringProperty(
        info: ModifierInfo,
        descriptor: ComponentPropertyDescriptor<*, V>,
        original: V,
        read: () -> V,
        restore: () -> Unit,
    ) {
        val component = info.component
        val name = info.modifier.displayName()
        val writesBefore = writes
        val watch = watched[component]
        if (watch != null) {
            watch.left(descriptor, name, restore, descriptor.restorePolicy, Own(descriptor.name, original, read))
            return
        }
        restore()
        if (writes == writesBefore) checkRestored(component, name, descriptor, original, read)
    }

    /** Compares what each departure of this modifier update left, now that the update has completed. */
    override fun afterModifierUpdate(component: Component) {
        val watch = watched[component] ?: return
        watch.settle().forEach(report)
        if (watch.holdsNothing) watched.remove(component)
    }

    private fun <V> checkRestored(
        component: Component,
        name: String,
        descriptor: ComponentPropertyDescriptor<*, V>,
        original: V,
        read: () -> V,
    ) {
        val left =
            runCatching { read() }.getOrElse { failure ->
                report(AssertionError("Modifier restore check: reading ${descriptor.name} threw.", failure))
                return
            }
        if (!comparedEqual(left, original)) {
            report(
                AssertionError(
                    "Modifier restore check: $name left ${component.javaClass.name} with " +
                        "${descriptor.name} <$left>, expected <$original>.",
                ),
            )
        }
    }

    override fun <V> releasingProperty(
        info: ModifierInfo,
        descriptor: ComponentPropertyDescriptor<*, V>,
    ) {
        val component = info.component
        val watch = watched[component] ?: return
        watch.released(descriptor)
        if (watch.holdsNothing) watched.remove(component)
    }

    private fun Any.displayName(): String = (this as? InspectableElement)?.name ?: javaClass.simpleName

    /** What a departing element undertakes to put back; an element that says nothing undertakes everything. */
    private fun Any.restorePolicy(): RestorePolicy =
        (this as? NodeElement<*, *>)?.restores ?: RestorePolicy.EverythingWritten
}

/**
 * One declaration that left during a modifier update: the properties it wrote, what it undertakes to put back, the
 * property a slot restores through its descriptor, and whether that restore left it away from the original.
 */
private class Departure(
    val name: String,
    val wrote: Set<String>,
    val policy: RestorePolicy,
    val own: Own?,
    val hasLeftover: Boolean,
    val readable: Boolean,
) {
    /**
     * The properties of [owed] the declaration is held to by the raw values read around it: all of them under
     * [RestorePolicy.EverythingWritten], the one it names under [RestorePolicy.DeclaredPropertyOnly], none under
     * [RestorePolicy.None]. A slot's own property is compared through its descriptor instead.
     */
    fun scanned(owed: List<String>): List<String> =
        when {
            !readable || policy == RestorePolicy.None -> emptyList()
            policy == RestorePolicy.DeclaredPropertyOnly -> if (own == null) owed.filter { it == name } else emptyList()
            else -> owed.filter { it != own?.name }
        }
}

/** A slot's own property: the original it restores and the descriptor's read of what it left. */
private class Own(
    val name: String,
    val original: Any?,
    val read: () -> Any?,
)

/**
 * One component's watched properties: what each held before any installed declaration wrote it, and which of
 * them each installed declaration's writes landed on.
 *
 * The record of a property is taken by the first declaration whose write lands on it and dropped when the last
 * of the declarations that wrote it leaves, which is how the modifier itself holds the value it puts back. A
 * declaration joining a modifier on a later pass is therefore checked against the value the modifier found,
 * not against whatever a sibling had already written.
 */
private class WatchedComponent(
    private val component: Component,
    private val report: (Throwable) -> Unit,
) {
    private val properties =
        comparedPropertiesOf(component)
            .associateBy { it.name }

    /** What each watched property held before the first of the declarations writing it wrote. */
    private val found = HashMap<String, Any?>()

    /**
     * The recorded insets, where something other than a modifier write moved them; no departing declaration owes
     * them.
     */
    private val movedElsewhere = HashSet<String>()

    /** What every watched property held after the last write or restore, or `null` where that read failed. */
    private var seen: Map<String, Any?>? = null

    /** The installed declarations, each under the properties its writes have landed on. */
    private val slots = IdentityHashMap<Any, MutableSet<String>>()

    /** The declarations that left during the running modifier update, compared once it completes. */
    private val departures = ArrayList<Departure>()

    /** Whether no declaration of this component's modifier writes any property, so nothing is watched here. */
    val holdsNothing: Boolean get() = slots.isEmpty() && departures.isEmpty()

    /**
     * Runs one declaration's [write], and records the properties it lands on.
     *
     * Every property in [held] is recorded whether the write moved it or not: a slot may write the value the
     * property already holds, leaving nothing for a read to see, and it goes on holding the property while it
     * is installed. Every other property is the write's to reveal.
     *
     * The write runs whether or not the reads around it succeed. A declaration whose read before the write
     * failed holds no property, so the read after it is skipped and one declaring call reports one
     * failure however often the caller's code throws.
     */
    fun wrote(
        writer: Any,
        held: Set<String>,
        write: () -> Unit,
    ) {
        val before = readBeforeChange()
        val slot = slots.getOrPut(writer) { LinkedHashSet() }
        if (before != null) {
            val landed = held.filter { it in before }
            landed.filter { it !in found }.associateWithTo(found) { before[it] }
            slot += landed
        }
        try {
            write()
        } finally {
            // A write that throws has moved what it wrote before it threw, and a retry reads from there.
            seen = before?.let { read() }
            val after = seen
            if (before != null && after != null) recordLanded(before, after, held, slot)
        }
    }

    private fun recordLanded(
        before: Map<String, Any?>,
        after: Map<String, Any?>,
        held: Set<String>,
        slot: MutableSet<String>,
    ) {
        for ((property, value) in after) {
            if (property !in held && value == before[property]) continue
            if (property !in found) found[property] = before[property]
            slot += property
        }
    }

    /**
     * Runs [restore] for [writer] and records that its declaration has left. [settle] compares what it left once the
     * modifier update completes, after the component has been given its remaining nodes.
     *
     * A slot's own property is read right after its restore. It is compared again when the update completes only
     * where that read found it away from the original, so a component deriving the property from its declared
     * nodes may finish the restore in their notification, and a later declaration's write in the same update is
     * not taken for this declaration's leftover.
     */
    fun left(
        writer: Any,
        name: String,
        restore: () -> Unit,
        policy: RestorePolicy,
        own: Own? = null,
    ) {
        val before = readBeforeChange()
        restore()
        seen = before?.let { read() }
        val wrote = slots.remove(writer) ?: return
        val hasLeftover = own != null && before != null && leftover(own) != null
        departures += Departure(name, wrote, policy, own, hasLeftover, readable = before != null && seen != null)
    }

    /**
     * Returns, for each declaration that left during the update, what it left away from where the modifier found it;
     * a declaration that left everything in place has no entry.
     *
     * Only a property that no installed declaration writes is owed. The value in a property another
     * declaration still writes is that declaration's, and the value the modifier found is owed only once
     * the last of them has left.
     */
    fun settle(): List<AssertionError> {
        val owed = departures.map { departure -> departure.wrote.filter { p -> slots.values.none { p in it } } }
        val scanning = departures.zip(owed).map { (departure, properties) -> departure.scanned(properties) }
        val values = if (scanning.any { it.isNotEmpty() }) read() else null
        // Insets that moved since the last write or restore were moved by something that is not a declaration.
        val last = seen
        if (values != null && last != null) {
            if ("insets" in found && values["insets"] != last["insets"]) movedElsewhere += "insets"
        }
        val failures =
            departures.zip(scanning).mapNotNull { (departure, properties) ->
                val scanned =
                    if (values == null) {
                        emptyList()
                    } else {
                        properties
                            .filter { it !in movedElsewhere && values[it] != found[it] }
                            .map { "  $it: found <${found[it]}>, left <${values[it]}>" }
                    }
                val wrong = scanned + listOfNotNull(departure.own?.takeIf { departure.hasLeftover }?.let(::leftover))
                if (wrong.isEmpty()) {
                    null
                } else {
                    AssertionError(
                        "Modifier restore check: the departing ${departure.name} declaration leaves a " +
                            "${component.javaClass.name} where its modifier did not find it.\n" +
                            wrong.joinToString("\n"),
                    )
                }
            }
        owed.flatten().forEach { property ->
            found.remove(property)
            movedElsewhere.remove(property)
        }
        departures.clear()
        return failures
    }

    /** What a slot left on its own property, read through its descriptor, or nothing if it put the original back. */
    private fun leftover(own: Own): String? {
        if (own.name in movedElsewhere || slots.values.any { own.name in it }) return null
        return runCatching { own.read() }.fold(
            onSuccess = { left ->
                if (comparedEqual(left, own.original)) {
                    null
                } else {
                    "  ${own.name}: found <${own.original}>, left <$left>"
                }
            },
            onFailure = { "  ${own.name}: reading it threw $it" },
        )
    }

    /** Drops [writer] without a restore, as a slot whose policy writes nothing back leaves. */
    fun released(writer: Any) {
        val wrote = slots.remove(writer) ?: return
        val pending = departures.flatMapTo(HashSet()) { it.wrote }
        for (property in wrote.filter { property -> property !in pending && slots.values.none { property in it } }) {
            found.remove(property)
            movedElsewhere.remove(property)
        }
    }

    /**
     * Reads [component] ahead of a write or restore, and marks the recorded insets if they moved since
     * the last of them.
     */
    private fun readBeforeChange(): Map<String, Any?>? {
        val now = read()
        val last = seen
        if (now != null && last != null) {
            if ("insets" in found && now["insets"] != last["insets"]) movedElsewhere += "insets"
        }
        return now
    }

    /**
     * What every watched property of [component] holds, or `null` where reading one threw.
     *
     * Reading runs the caller's own code - the lambda a table cell's value comes from among it. A read
     * that threw is reported the way a violation is, and the pass goes on.
     *
     * Every throwable is caught: what that code throws is the caller's choice, and naming only some
     * types would leave the rest free to end the composition.
     */
    @Suppress("TooGenericExceptionCaught")
    private fun read(): Map<String, Any?>? =
        try {
            properties.mapValues { (_, property) -> property.read(component) }
        } catch (failure: Throwable) {
            report(
                AssertionError(
                    "Modifier restore check: reading a ${component.javaClass.name} to see what its " +
                        "declarations write threw.",
                    failure,
                ),
            )
            null
        }
}
