// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.RuleSet
import dev.detekt.api.RuleSetId
import dev.detekt.api.RuleSetProvider

/**
 * Detekt checks that point drawing and layout code to Foundation's `Canvas` and layouts.
 */
internal class ComposeSwingFoundationRuleSetProvider : RuleSetProvider {
    override val ruleSetId: RuleSetId = RuleSetId("compose-swing-foundation")

    override fun instance(): RuleSet = detektRuleSet(ruleSetId)
}
