// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.modifier.ResolvedParentDeclarations

/** Declares [resolved] as the whole parent declaration of a modifier that holds no layout nodes. */
internal fun ParentDeclaration.applyComponentLayout(resolved: ResolvedParentDeclarations) =
    applyComponentLayout(OwnDeclaration.resolve(resolved, resolved.declarations, emptyList()), null)
