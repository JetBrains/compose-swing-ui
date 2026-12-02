// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier.appearance

import org.jetbrains.compose.swing.assertDeclaredChainCarriedOnce
import kotlin.test.Test

/**
 * Behavioral regression tests for the appearance builders' chain handling.
 */
class AppearanceInvalidationTest {
    @Test
    fun everyAppearanceBuilderAppendsToTheChainWithoutRepeatingIt() {
        assertDeclaredChainCarriedOnce { name(null) }
        assertDeclaredChainCarriedOnce { testTag("tag") }
        assertDeclaredChainCarriedOnce { clientProperty("key", null) }
    }
}
