// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.experimental

import kotlin.test.Test
import kotlin.test.assertEquals

class ExperimentalAnalysisApiTest {
    @Test
    fun `build compatibility guard fails when the adapter cannot resolve an experimental Analysis API member`() {
        assertEquals(emptyList(), unresolvedMembers())
    }
}
