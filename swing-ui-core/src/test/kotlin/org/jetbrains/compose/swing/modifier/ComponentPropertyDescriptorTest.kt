// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor.Companion.accessor
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.AbstractButton
import javax.swing.JButton
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.fail

/**
 * [ComponentPropertyDescriptor]: a property several unrelated component types each declare for themselves,
 * expressed as [ComponentPropertyDescriptor.ComponentPropertyAccessor]s built with [accessor], and a single-type
 * property. Applying one reaches whichever accessor serves the component it lands on; a component none of them serve
 * is rejected before any accessor runs, naming the property and the types that are served.
 */
class ComponentPropertyDescriptorTest {
    @Test
    fun aMultiTypePropertyReachesEveryServedTypeThroughItsOwnAccessor() = runComposeSwingTest {
        setContent {
            Label(text = "label", modifier = SwingModifier.property(GreetingProperty, "hi"))
            Button(text = "button", onClick = {}, modifier = SwingModifier.property(GreetingProperty, "hi"))
        }
        val label = onNodeOfType<JLabel>()
        val button = onNodeOfType<JButton>()
        label.assertProperty("hi", "the JLabel accessor serves a label") { text }
        button.assertProperty("hi", "the AbstractButton accessor serves a button") { text }
    }

    @Test
    fun aReplacementDescriptorWithTheSameNameWritesThroughItsOwnSetterAfterTheNewContribution() = runComposeSwingTest {
        val initialWrites = mutableListOf<String>()
        val replacementWrites = mutableListOf<String>()
        val initial =
            ComponentPropertyDescriptor<JLabel, String>(
                name = "replacementGreeting",
                read = { it.text },
                write = { label, value ->
                    initialWrites += value
                    label.text = value
                },
                restores = RestorePolicy.DeclaredPropertyOnly,
            )
        val replacement =
            ComponentPropertyDescriptor<JLabel, String>(
                name = "replacementGreeting",
                read = { it.text },
                write = { label, value ->
                    replacementWrites += value
                    label.text = value
                },
                restores = RestorePolicy.DeclaredPropertyOnly,
            )
        var useReplacement by mutableStateOf(false)
        var value by mutableStateOf("first")
        setContent {
            val property = if (useReplacement) replacement else initial
            Label(text = "", modifier = SwingModifier.property(property, value))
        }
        val label = onNodeOfType<JLabel>()
        assertEquals("first", initialWrites.first(), "the initial descriptor writes the initial value")
        assertEquals(emptyList(), replacementWrites, "the replacement has not contributed yet")

        useReplacement = true
        awaitIdle()
        assertEquals(listOf("first"), replacementWrites, "the replacement descriptor writes through its own setter")
        label.assertProperty("first", "the replacement's value is displayed") { text }

        value = "second"
        awaitIdle()
        assertEquals(
            listOf("first", "second"),
            replacementWrites,
            "later updates use the replacement descriptor's setter",
        )
        assertFalse("second" in initialWrites, "the departed descriptor's setter never sees a later value")
        label.assertProperty("second", "the later value is displayed") { text }
    }

    @Test
    fun aMultiTypePropertyAppliedToAnUnservedTypeFailsNamingThePropertyAndTypesBeforeAnyAccessor() =
        runComposeSwingTest {
            val failure =
                assertFailsWith<IllegalStateException> {
                    setContent {
                        Panel(modifier = SwingModifier.property(GuardedGreetingProperty, "hi")) { }
                    }
                }
            assertEquals(
                "Property guardedGreeting requires javax.swing.JLabel or javax.swing.AbstractButton, " +
                    "but the component is a javax.swing.JPanel",
                failure.message,
            )
        }

    @Test
    fun aSingleTypePropertyAppliedToAnUnservedTypeFailsNamingThePropertyAndTypesBeforeItsAccessor() =
        runComposeSwingTest {
            val failure =
                assertFailsWith<IllegalStateException> {
                    setContent {
                        Label(text = "label", modifier = SwingModifier.property(GuardedButtonTextProperty, "hi"))
                    }
                }
            assertEquals(
                "Property guardedButtonText requires javax.swing.AbstractButton, " +
                    "but the component is a javax.swing.JLabel",
                failure.message,
            )
        }

    @Test
    fun aDescriptorNamingTheSameOverwrittenPropertyTwiceIsRefused() {
        val overwritten =
            ComponentPropertyDescriptor<JLabel, String>(name = "overwritten", read = { it.text }, write = { _, _ -> })
        val singleType =
            assertFailsWith<IllegalArgumentException> {
                ComponentPropertyDescriptor<JLabel, String>(
                    name = "duplicating",
                    read = { it.text },
                    write = { _, _ -> },
                    alsoOverwrites = listOf(overwritten, overwritten),
                )
            }
        val multiType =
            assertFailsWith<IllegalArgumentException> {
                ComponentPropertyDescriptor(
                    "duplicating",
                    accessor<JLabel, String>(read = { it.text }, write = { _, _ -> }),
                    alsoOverwrites = listOf(overwritten, overwritten),
                )
            }
        val expected = "Property duplicating names the same overwritten property more than once."
        assertEquals(expected, singleType.message)
        assertEquals(expected, multiType.message)
    }
}

/** A property [JLabel] and [AbstractButton] each declare for themselves, with no shared supertype that does. */
private val GreetingProperty =
    ComponentPropertyDescriptor(
        "greeting",
        accessor<JLabel, String>(
            read = { it.text },
            write = { label, value ->
                label.text = value
            },
        ),
        accessor<AbstractButton, String>(
            read = { it.text },
            write = { button, value -> button.text = value },
        ),
    )

/** The served types of [GreetingProperty], with accessors that fail the test when a target check lets them run. */
private val GuardedGreetingProperty =
    ComponentPropertyDescriptor(
        "guardedGreeting",
        accessor<JLabel, String>(read = { fail("read ran") }, write = { _, _ -> fail("write ran") }),
        accessor<AbstractButton, String>(read = { fail("read ran") }, write = { _, _ -> fail("write ran") }),
    )

/** A single-type property whose accessors fail the test when a target check lets them run. */
private val GuardedButtonTextProperty =
    ComponentPropertyDescriptor<AbstractButton, String>(
        name = "guardedButtonText",
        read = { fail("read ran") },
        write = { _, _ -> fail("write ran") },
    )
