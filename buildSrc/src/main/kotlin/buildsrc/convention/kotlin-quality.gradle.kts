// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package buildsrc.convention

import dev.detekt.gradle.Detekt
import dev.detekt.gradle.extensions.FailOnSeverity
import org.gradle.api.Task
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.plugins.JavaBasePlugin
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType

plugins {
    id("org.jlleitschuh.gradle.ktlint")
    id("dev.detekt")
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

detekt {
    buildUponDefaultConfig.set(true)
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    ignoreFailures.set(false)
    failOnSeverity.set(FailOnSeverity.Info)
    // Off until KT-88461 is fixed: parallel analysis crashes detekt at random.
    // parallel.set(true)
}

tasks.withType<Detekt>().configureEach {
    jvmTarget.set("21")
}

// The module carrying this project's own detekt rules; it applies this convention too, and a module
// cannot contribute its rules to itself.
private val detektRuleSet = ":swing-ui-detekt"

dependencies {
    // This project's own rules, and the Compose rules that travel with them - the same artifact a
    // consumer adds.
    if (path != detektRuleSet) {
        "detektPlugins"(project(detektRuleSet))
    }
}

// The RestrictedApi rule decides library membership by Maven coordinates, which detekt cannot read, so the
// build writes the module's own and its project dependencies' into the rule's configuration.
if (path != detektRuleSet) {
    val moduleCoordinates = provider { "$group:$name" }
    val restrictedApiCoordinates =
        tasks.register<WriteRestrictedApiCoordinates>("writeRestrictedApiCoordinates") {
            this.moduleCoordinates.set(moduleCoordinates)
            configFile.set(layout.buildDirectory.file("detekt/restricted-api-coordinates.yml"))
        }
    plugins.withType<JavaBasePlugin> {
        extensions.getByType<SourceSetContainer>().all {
            val classpath = configurations.getByName(compileClasspathConfigurationName)
            restrictedApiCoordinates.configure { libraryCoordinates.putAll(classpath.projectLibraryCoordinates()) }
        }
    }
    tasks.withType<Detekt>().configureEach {
        config.from(restrictedApiCoordinates.flatMap { writer -> writer.configFile })
    }
}

private val staticAnalysis: TaskProvider<Task> =
    tasks.register("staticAnalysis") {
        group = "verification"
        description = "Runs ktlint and detekt with type resolution on every source set."
        dependsOn("ktlintCheck")
        dependsOn(
            tasks.withType<Detekt>().matching { task ->
                task.name != "detekt" && !task.name.endsWith("SourceSet")
            },
        )
    }

// The ktlint and detekt plugins each wire their task into `check`. Rewiring them behind
// staticAnalysis lets `-x staticAnalysis` drop every static check from `check`.
afterEvaluate {
    tasks.named("check") {
        setDependsOn(
            dependsOn.filterNot { dependency ->
                dependency is TaskProvider<*> &&
                    dependency.get().name.let { it == "detekt" || it.startsWith("ktlint") }
            },
        )
        dependsOn(staticAnalysis)
    }
}
