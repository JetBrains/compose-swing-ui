// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import kotlin.test.Test

class NestedCompositionStyleLocalTest {
    @Test
    fun aStyleLocalStopsAtAnExplicitlyParentedNestedComposition() = runComposeSwingTest {
        lateinit var parentContext: CompositionContext
        var value by mutableStateOf("initial")
        val provider = SwingStyle<ProbeContainerScope> { InheritedFirst.provide(value) }
        val leaf = SwingStyle<ProbeScope> { ProbeSecond.provide("styled") }
        setContent {
            ProbeContainer("provider", provider) {
                parentContext = rememberCompositionContext()
                ProbeLeaf("same composition", leaf, PlainProbe)
                ProbeContainer("nested host", SwingStyle) {}
            }
        }
        val handle =
            onProbe("nested host").fetch().setContent(parent = parentContext) {
                ProbeLeaf("nested composition", leaf, PlainProbe)
            }
        try {
            awaitIdle()
            onProbe("same composition").assertProperty("initial") { first }
            onProbe("nested composition").assertProperty(PROBE_OWN_VALUE) { first }

            value = "updated"
            awaitIdle()
            onProbe("same composition").assertProperty("updated") { first }
            onProbe("nested composition").assertProperty(PROBE_OWN_VALUE) { first }
        } finally {
            handle.dispose()
        }
    }

    @Test
    fun aStaticCompositionLocalReadByNestedStyleKeepsItsInitialValue() = runComposeSwingTest {
        lateinit var parentContext: CompositionContext
        var value by mutableStateOf("initial")
        val leaf = SwingStyle<ProbeScope> { ProbeSecond.provide(LocalStyleValue.currentValue) }
        setContent {
            CompositionLocalProvider(LocalStyleValue provides value) {
                parentContext = rememberCompositionContext()
                ProbeLeaf("same composition", leaf, PlainProbe)
                ProbeContainer("nested host", SwingStyle) {}
            }
        }
        val handle =
            onProbe("nested host").fetch().setContent(parent = parentContext) {
                ProbeLeaf("nested composition", leaf, PlainProbe)
            }
        try {
            awaitIdle()
            onProbe("nested composition").assertProperty("initial") { second }

            value = "updated"
            awaitIdle()
            onProbe("same composition").assertProperty("updated") { second }
            onProbe("nested composition").assertProperty("initial") { second }
        } finally {
            handle.dispose()
        }
    }
}

private val LocalStyleValue = staticCompositionLocalOf { "default" }
