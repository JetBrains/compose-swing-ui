// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.countTests
import org.jetbrains.compose.swing.fixtures.style.StyleableFixture
import org.jetbrains.compose.swing.rawSwingTests
import org.junit.jupiter.api.TestFactory

class StyleableFixtureTest {
    @TestFactory
    fun styleableRawSwing() = StyleableFixture.rawSwingTests()

    @TestFactory
    fun styleableCounts() = StyleableFixture.countTests()
}
