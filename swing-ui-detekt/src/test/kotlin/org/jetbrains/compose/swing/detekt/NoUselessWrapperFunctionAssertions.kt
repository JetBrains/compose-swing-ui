// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import kotlin.test.assertEquals

/** Asserts that [code] holds exactly one useless wrapper, [functionName], by the text of its finding. */
internal fun assertSingleFinding(
    code: String,
    functionName: String,
    allowCompilationErrors: Boolean = false,
) {
    val findings = lintInternalRule("NoUselessWrapperFunctions", code, allowCompilationErrors = allowCompilationErrors)

    assertEquals(1, findings.size)
    assertEquals(
        "Function '$functionName' only passes its parameters on to another call. " +
            "Readers must open it to find that it does nothing of its own. " +
            "Call the target directly and remove the function.",
        findings.single().message,
    )
}

/** Asserts that [code] holds no useless wrapper. */
internal fun assertNoFindings(
    code: String,
    allowCompilationErrors: Boolean = false,
) {
    assertEquals(
        0,
        lintInternalRule("NoUselessWrapperFunctions", code, allowCompilationErrors = allowCompilationErrors).size,
    )
}
