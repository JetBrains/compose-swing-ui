// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

/** A property and value for a node to declare through [SwingModifier.ComponentNode.declareProperties]. */
public class ComponentProperty<V>(
    /** The handle that identifies this property by name and defines how to read and write it. */
    public val descriptor: ComponentPropertyDescriptor<*, V>,
    /** The value written while the declaration is in effect. */
    public val value: V,
    /** What the declaration promises to restore when it leaves. */
    public val restores: RestorePolicy = RestorePolicy.EverythingWritten,
    /** The bean property whose change causes this declaration to write again, or null for no event. */
    public val rewriteOn: String? = null,
    /** Other properties this write changes and the declaration restores when it leaves. */
    public val alsoOverwrites: List<ComponentPropertyDescriptor<*, *>> = emptyList(),
)
