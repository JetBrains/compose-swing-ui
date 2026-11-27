// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package buildsrc.convention

import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.getByType

plugins {
    id("org.jlleitschuh.gradle.ktlint")
    id("buildsrc.convention.kotlin-detekt")
}

// Precompiled script plugins do not get generated `libs` accessors, so resolve the catalog directly.
private val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

private fun requiredVersion(alias: String): String =
    libs
        .findVersion(alias)
        .orElseThrow { IllegalStateException("Missing version '$alias' in gradle/libs.versions.toml") }
        .requiredVersion

ktlint {
    version.set(requiredVersion("ktlint"))
    ignoreFailures.set(false)
}

tasks.named("staticAnalysis") {
    description = "Runs ktlint and detekt with type resolution on every source set."
    dependsOn("ktlintCheck")
}

afterEvaluate {
    tasks.named("check") {
        setDependsOn(dependsOn.filterNot { (it as? TaskProvider<*>)?.name?.startsWith("ktlint") == true })
    }
}
