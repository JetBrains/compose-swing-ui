// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("UnstableApiUsage")

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

include(":benchmarks:benchmark")
include(":benchmarks:benchmark-utils")
include(":samples:docs")
include(":samples:todo-app")
include(":samples:widgets-gallery")
include(":swing-ui")
include(":swing-ui-animation")
include(":swing-ui-animation-core")
include(":swing-ui-components")
include(":swing-ui-core")
include(":swing-ui-detekt")
include(":swing-ui-foundation")
include(":swing-ui-style")
include(":swing-ui-svg")
include(":swing-ui-test")

rootProject.name = "compose-swing-ui"
