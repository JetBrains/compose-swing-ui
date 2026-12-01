// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.test.utils.createEnvironment

internal object ComposeSwingRuleLint {
    private val environment = createEnvironment()

    fun lint(
        id: String,
        source: String,
        config: Config = Config.empty,
        vararg dependencyContents: String,
        allowCompilationErrors: Boolean = false,
    ): List<Finding> {
        val rule = detektRuleFactory(id)(config)
        require(rule is RequiresAnalysisApi)
        return rule.lintWithContext(
            environment,
            source,
            dependencyContents = arrayOf(*dependencyContents),
            allowCompilationErrors = allowCompilationErrors,
        )
    }
}
