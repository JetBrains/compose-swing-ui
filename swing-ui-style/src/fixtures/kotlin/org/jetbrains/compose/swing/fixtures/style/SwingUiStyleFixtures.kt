// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.fixtures.style

import org.jetbrains.compose.swing.fixtures.ComposableFixture

/** Every fixture of swing-ui-style, for consumers that run all of them, such as the benchmark suites. */
public val swingUiStyleFixtures: List<ComposableFixture<*, *>> =
    listOf(AnimatedStyleFixture, StyleableFixture)
