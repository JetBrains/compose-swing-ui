// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.node.Inset

internal val InsetProperty = stylePropertyOf<Int> { Inset(it) }
