// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
import buildsrc.kotlinDefaults
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    kotlin("jvm")
    id("buildsrc.convention.kotlin-quality")
    id("buildsrc.convention.publishing")
    id("buildsrc.convention.jacoco-coverage")
}

// Rules run inside detekt, not inside a composition, so nothing here is composed and the module takes
// the shared settings directly rather than the `kotlin-jvm` convention, which adds the Compose plugin.
// detekt 2 runs only on Java 17 or newer, so its API and this module target JVM 17.
kotlinDefaults(JvmTarget.JVM_17)

// A module cannot contribute its own ruleset to itself, so the sections detekt.yml configures for it
// are not on this module's detekt classpath and would fail config validation.
detekt {
    config.setFrom(
        rootProject.file("config/detekt/detekt.yml"),
        rootProject.file("config/detekt/rule-provider-overrides.yml"),
    )
}

// Fixture classes the rule tests lint against: compiled apart from the tests, so analysis sees them as
// compiled classes, the way it sees a consumer's dependency, instead of as source of the module under analysis.
val testLibrary: SourceSet = sourceSets.create("testLibrary")

// The gate runs detektTest, so it lints the fixtures through this dependency as well.
tasks.named("detektTest") {
    dependsOn("detektTestLibrary")
}

kotlin {
    explicitApi()

    @OptIn(ExperimentalAbiValidation::class)
    abiValidation {}
}

tasks.test {
    val guide = rootProject.file("docs/STATIC-ANALYSIS.md")
    inputs
        .file(guide)
        .withPropertyName("staticAnalysisGuide")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // The test JVM runs in the project directory. A relative path keeps the checkout out of the cache key.
    systemProperty("staticAnalysisGuide", guide.relativeTo(projectDir).invariantSeparatorsPath)
    // The rule tests show no windows and share no machine-wide state, so they can use every core. Past
    // eight JVMs, each fork's warm-up costs more than the extra fork saves.
    maxParallelForks = Runtime.getRuntime().availableProcessors().coerceAtMost(8)
}

dependencies {
    // detekt supplies its API to the rules it loads; carrying it at runtime would load a second copy.
    compileOnly(libs.detekt.api)

    // The Compose rules travel with this artifact: a consumer adding it to detektPlugins gets them on
    // the same classpath, already pointed at this library's types by the config this jar carries.
    implementation(libs.composeRulesCommonDetekt) {
        exclude(group = "dev.detekt", module = "detekt-core")
        exclude(group = "dev.detekt", module = "detekt-psi-utils")
    }

    // The fixtures compile against the published Compose runtime artifacts, so their annotations are the real ones.
    "testLibraryImplementation"(libs.androidxAnnotation)
    "testLibraryImplementation"(libs.composeRuntime)

    testImplementation(libs.androidxAnnotation)
    testImplementation(libs.composeRuntime)
    testImplementation(libs.composeRuntimeRetain)
    testImplementation(libs.composeRuntimeSaveable)
    testImplementation(libs.detekt.api)

    // detekt-test asks for detekt-api's test-fixtures capability at runtime, but detekt 2.0.0-alpha
    // publishes only the sources jar of those fixtures, so that variant cannot resolve. The fixtures
    // back detekt-test's file-process-listener helpers alone, which nothing here touches.
    testImplementation(libs.detekt.test) {
        exclude(group = "dev.detekt", module = "detekt-api")
    }
    testImplementation(libs.junitJupiterParams)
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinxCoroutinesCore)
    // The rules module reads library classes in tests only, so this project dependency runs against the usual direction.
    testImplementation(project(":swing-ui-animation"))
    testImplementation(project(":swing-ui-components"))
    testImplementation(project(":swing-ui-foundation"))
    testImplementation(project(":swing-ui-style"))
    testImplementation(testLibrary.output)
}

// Leave headroom below current coverage; do not chase unreachable PSI branches with empty tests.
jacocoCoverage {
    lineMinimum.set("0.95".toBigDecimal())
    branchMinimum.set("0.75".toBigDecimal())
}

publishing {
    publications.named<MavenPublication>("maven") {
        pom {
            name.set("compose-swing-ui-detekt")
            description.set("detekt rules for the compose-swing-ui API.")
        }
    }
}
