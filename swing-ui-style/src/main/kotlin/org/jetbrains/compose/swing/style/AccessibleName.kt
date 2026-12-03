// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.style

import org.jetbrains.annotations.Nls
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import java.awt.Component

/**
 * Sets the component's accessible name - the short localized string assistive technologies announce
 * for it. `null` clears any name this style set. Mirrors AndroidX's
 * `semantics { contentDescription = ... }`.
 *
 * A component holds no name of its own until one is set: its accessible context derives one instead,
 * from the text it displays, a titled border, or the caption labeling it. A style that stops setting the name
 * restores that derivation, not the string it derived. A name the component was built carrying is its
 * own, and is restored as such. A name an accessible context cannot tell from the derived one is
 * restored by derivation.
 *
 * @param name the accessible name to advertise, or `null` to clear it.
 * @see javax.accessibility.AccessibleContext.setAccessibleName
 */
public fun ComponentStyleScope.accessibleName(name: @Nls String?): Unit = AccessibleNameProperty.provide(name)

internal val AccessibleNameDescriptor =
    ComponentPropertyDescriptor<Component, @Nls String?>(
        name = "accessibleName",
        read = { component ->
            component.accessibleContext?.run { explicitOrNull({ accessibleName }, { accessibleName = it }) }
        },
        write = { component, value -> component.accessibleContext?.accessibleName = value },
    )

private val AccessibleNameProperty = stylePropertyOf(AccessibleNameDescriptor)

/**
 * The string [read] answers only because it was set, or `null` where the context derives one instead.
 *
 * A context offers no way to ask which of the two it just answered. Writing `null` and reading back
 * does: a derived answer survives that write, a string that was set does not, and is put straight back.
 *
 * The write reaches whoever listens to this context on the accessible name or description. A context
 * fires nothing until something asks it to listen, and at the point a declaration attaches there is
 * rarely anything listening yet.
 *
 * A string that was set and reads the same as the derived one survives the write, so it is answered
 * `null`. Putting that `null` back leaves the context deriving, which answers that string only while
 * what it derives from stands.
 */
internal inline fun explicitOrNull(
    read: () -> @Nls String?,
    write: (String?) -> Unit,
): @Nls String? {
    val answered = read() ?: return null
    write(null)
    val wasSet = read() != answered
    if (wasSet) write(answered)
    return answered.takeIf { wasSet }
}
