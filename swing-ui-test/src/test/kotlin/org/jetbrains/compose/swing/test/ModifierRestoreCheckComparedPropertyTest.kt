// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.test

import org.jetbrains.compose.swing.runSwingTest
import javax.swing.JLabel
import javax.swing.JTabbedPane
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class ModifierRestoreCheckComparedPropertyTest {
    private val reported = mutableListOf<Throwable>()
    private val check = ModifierRestoreCheck(reported::add)

    @Test
    fun everyPropertyLeftByOneWriteIsReported() = runSwingTest {
        val pane = JTabbedPane().apply { addTab("target", JLabel()) }
        val slot = restoreCheckInfo(pane)
        check.declaring(slot) {
            pane.setTitleAt(0, "written")
            pane.setEnabledAt(0, false)
        }
        check.restoring(slot) { }
        check.afterModifierUpdate(pane)

        val message = reported.single().message.orEmpty()
        assertContains(message, "tabTitles: found <[target]>, left <[written]>")
        assertContains(message, "tabsEnabled: found <[true]>, left <[false]>")
        assertFalse(pane.isEnabledAt(0))
        assertEquals("written", pane.getTitleAt(0))
    }

    @Test
    fun aTabTooltipLeftWhereADeclarationWroteItIsReported() = runSwingTest {
        val pane = JTabbedPane().apply { addTab("target", JLabel()) }
        val slot = restoreCheckInfo(pane)
        check.declaring(slot) { pane.setToolTipTextAt(0, "written") }
        check.restoring(slot) { }
        check.afterModifierUpdate(pane)

        assertContains(reported.single().message.orEmpty(), "tabToolTips: found <[null]>, left <[written]>")
        assertEquals("written", pane.getToolTipTextAt(0))
    }

    @Test
    fun aReadThatThrowsIsReportedOncePerDeclaration() = runSwingTest {
        val throwing = ThrowingTabbedPane().apply { addTab("kept", JLabel()) }
        throwing.throwing = true

        check.declaring(restoreCheckInfo(throwing)) { }

        val failure = assertNotNull(reported.singleOrNull(), "one declaration, one report: $reported")
        assertContains(failure.message.orEmpty(), "threw")
    }

    @Test
    fun aSlotOwesNothingForAPropertyItsWriteLeftAsItFoundIt() = runSwingTest {
        val pane = JTabbedPane().apply { addTab("kept", JLabel()) }
        val slot = restoreCheckInfo(pane)
        check.declaring(slot) { pane.setTitleAt(0, "kept") }
        // Something outside the modifier changes the title the slot never wrote; its removal owes nothing for it.
        pane.setTitleAt(0, "elsewhere")
        check.restoring(slot) { }
        check.afterModifierUpdate(pane)

        assertEquals(emptyList(), reported, "a write that changed nothing takes no record")
    }

    @Test
    fun aPropertyALaterWriteOfASlotIsTheFirstToLandOnIsStillOwed() = runSwingTest {
        val pane = JTabbedPane().apply { addTab("target", JLabel()) }
        val slot = restoreCheckInfo(pane)
        check.declaring(slot) { pane.setEnabledAt(0, false) }
        check.declaring(slot) { pane.setTitleAt(0, "written") }
        check.restoring(slot) { pane.setEnabledAt(0, true) }
        check.afterModifierUpdate(pane)

        assertContains(reported.single().message.orEmpty(), "tabTitles: found <[target]>, left <[written]>")
    }

    @Test
    fun aPropertyALaterWriteLandsOnAfterAFirstReadThatThrewIsStillOwed() = runSwingTest {
        val throwing = ThrowingTabbedPane().apply { addTab("kept", JLabel()) }
        throwing.throwing = true
        val slot = restoreCheckInfo(throwing)
        check.declaring(slot) { }
        throwing.throwing = false

        check.declaring(slot) { throwing.setTitleAt(0, "written") }
        check.restoring(slot) { }
        check.afterModifierUpdate(throwing)

        assertEquals(2, reported.size)
        assertContains(reported.last().message.orEmpty(), "tabTitles: found <[kept]>, left <[written]>")
    }
}

/** A component whose own accessor throws, representing the caller code a watched read runs. */
private class ThrowingTabbedPane : JTabbedPane() {
    var throwing: Boolean = false

    override fun getTitleAt(index: Int): String =
        if (throwing) error("the caller's own read threw") else super.getTitleAt(index)
}
