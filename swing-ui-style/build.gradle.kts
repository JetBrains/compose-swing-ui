// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    `java-test-fixtures`
    id("buildsrc.convention.kotlin-jvm")
    id("buildsrc.convention.composable-fixtures")
    id("buildsrc.convention.kotlin-quality")
    id("buildsrc.convention.publishing")
    id("buildsrc.convention.jacoco-coverage")
    id("buildsrc.convention.window-system-lock")
    id("buildsrc.convention.exclusive-window-system-tests")
    id("buildsrc.convention.compiler-test-harness")
}

kotlin {
    explicitApi()

    sourceSets.configureEach {
        languageSettings.optIn("org.jetbrains.compose.swing.annotations.InternalSwingUiApi")
        languageSettings.optIn("org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi")
    }

    @OptIn(ExperimentalAbiValidation::class)
    abiValidation {
        filters {
            exclude {
                annotatedWith.add("org.jetbrains.compose.swing.annotations.InternalSwingUiApi")
            }
        }
    }
}

dependencies {
    api(libs.composeRuntime)
    api(project(":swing-ui-animation-core"))
    api(project(":swing-ui-core"))
    fixturesImplementation(project(":swing-ui-components"))
    fixturesImplementation(project(":swing-ui-core")) {
        capabilities { requireFeature("fixtures") }
    }
    testFixturesApi(project(":swing-ui-core")) {
        capabilities { requireFeature("fixtures") }
    }
    testFixturesApi(testFixtures(project(":swing-ui-core")))
    testFixturesImplementation(kotlin("test-junit5"))
    testFixturesImplementation(libs.mockk)
    testFixturesImplementation(project(":swing-ui-components"))
    testFixturesImplementation(project(":swing-ui-test"))
    testImplementation(libs.junitJupiterParams)
    testImplementation(libs.mockk)
    testImplementation(kotlin("test"))
    testImplementation(project(":swing-ui-components"))
    testImplementation(testFixtures(project(":swing-ui-core")))
    testImplementation(project(":swing-ui-core")) {
        capabilities { requireFeature("fixtures") }
    }
    testImplementation(project(":swing-ui-style")) {
        capabilities { requireFeature("fixtures") }
    }
    testImplementation(project(":swing-ui-test"))
}

// The fixtures stand in for Swing services while this project's own tests run; they are not part of what
// the library publishes.
(components["java"] as AdhocComponentWithVariants).run {
    withVariantsFromConfiguration(configurations["testFixturesApiElements"]) { skip() }
    withVariantsFromConfiguration(configurations["testFixturesRuntimeElements"]) { skip() }
}

jacocoCoverage {
    lineMinimum.set("0.90".toBigDecimal())
    branchMinimum.set("0.80".toBigDecimal())
}

publishing {
    publications.named<MavenPublication>("maven") {
        pom {
            name.set("compose-swing-ui :: swing-ui-style")
            description.set(
                "Style engine for compose-swing-ui: the style modifiers and the styleable contract that components read.",
            )
        }
    }
}
