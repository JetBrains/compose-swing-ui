// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
import dev.detekt.gradle.Detekt

plugins {
    id("buildsrc.convention.kotlin-jvm")
    id("buildsrc.convention.kotlin-detekt")
    alias(libs.plugins.knit)
}

knit {
    // Only the documents that carry Knit directives. The default file set walks the whole checkout,
    // generated sources under build directories included.
    files =
        fileTree(project.rootDir) {
            include("README.md")
            include("docs/*.md")
        }
}

// Knit's output directory, named by `knit.dir` in the repository's knit.properties. The Knit task
// itself declares no outputs, and files a task writes without declaring them stay stale in Gradle's
// view of the file system - a following compile would keep reporting itself up to date over sources
// Knit has just rewritten. Naming the directory here is what makes an edited snippet reach the
// compiler.
val knitOutputDir = layout.buildDirectory.dir("generated/knit")

// Knit never removes the example a guide has stopped declaring, and the source set compiles whatever
// the directory holds, so it is emptied first.
val clearKnitOutput = tasks.register<Delete>("clearKnitOutput") { delete(knitOutputDir) }

val knitTask =
    tasks.named("knit") {
        dependsOn(clearKnitOutput)
        outputs.dir(knitOutputDir)
    }

kotlin.sourceSets.main {
    languageSettings.optIn("org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi")
    kotlin.srcDir(knitOutputDir)
}

tasks.compileKotlin {
    dependsOn(knitTask)
}

// Guide examples use the published rule defaults. Detekt otherwise picks up config/detekt/detekt.yml.
detekt {
    config.setFrom()
    disableDefaultRuleSets.set(true)
}

tasks.named<Detekt>("detektMain") {
    dependsOn(knitTask)
    exclude("example/reported/**")
}

// `knitCheck` compares the generated files against what the Markdown would produce now. That can only
// differ when the files are kept in the repository; here they are produced from the Markdown on every
// run, so the comparison has nothing left to catch - and `check` orders it against no other task, so
// on a clean build directory it can just as well run before the files exist and fail.
tasks.named("check") {
    setDependsOn(dependsOn.filterNot { (it as? TaskProvider<*>)?.name == "knitCheck" })
}

dependencies {
    implementation(libs.composeRuntimeRetain)
    implementation(libs.composeRuntimeSaveable)
    implementation(project(":swing-ui"))
    implementation(project(":swing-ui-foundation"))
    implementation(project(":swing-ui-animation"))
    implementation(project(":swing-ui-test"))
    // The generated examples live in the main source set, where nothing runs them; the harness snippets
    // still name `kotlin.test.Test` and JUnit's assumptions, so the framework binding has to be explicit
    // here rather than inherited from a test task.
    implementation(kotlin("test-junit5"))
}
