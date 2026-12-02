// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.test

import org.jetbrains.compose.swing.runSwingTest
import java.awt.Insets
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTabbedPane
import javax.swing.border.EmptyBorder
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ModifierRestoreCheckInsetsTest {
    private val reported = mutableListOf<Throwable>()
    private val check = ModifierRestoreCheck(reported::add)

    @Test
    fun aPropertyTheComponentsOwnStateMovedIsNotOwedByTheDepartingSlot() = runSwingTest {
        val panel = OutsetPanel()
        val slot = restoreCheckInfo(panel)
        check.declaring(slot) { panel.border = EmptyBorder(2, 2, 2, 2) }
        panel.outset = 3
        check.restoring(slot) { panel.border = null }
        check.afterModifierUpdate(panel)

        assertTrue(reported.isEmpty(), "the insets the panel's own state moved are not the slot's: $reported")
    }

    @Test
    fun aPropertyMovedElsewhereBeforeAnotherSlotWritesIsNotOwedByTheDepartingSlot() = runSwingTest {
        val panel = OutsetPanel()
        val slot = restoreCheckInfo(panel)
        check.declaring(slot) { panel.border = EmptyBorder(2, 2, 2, 2) }
        panel.outset = 3
        // The move is seen ahead of this write, not ahead of the restore that follows it.
        check.declaring(restoreCheckInfo(panel)) { panel.isEnabled = false }
        check.restoring(slot) { panel.border = null }
        check.afterModifierUpdate(panel)

        assertTrue(reported.isEmpty(), "the insets the panel's own state moved are not the slot's: $reported")
    }

    @Test
    fun aPropertyTheComponentsOwnStateMovedAfterTheRestoreIsNotOwedByTheDepartingSlot() = runSwingTest {
        val panel = OutsetPanel()
        val slot = restoreCheckInfo(panel)
        check.declaring(slot) { panel.border = EmptyBorder(2, 2, 2, 2) }
        check.restoring(slot) { panel.border = null }
        // The panel republishes its own insets, as a container does from its children, once the restore has run.
        panel.outset = 3
        check.afterModifierUpdate(panel)

        assertTrue(reported.isEmpty(), "insets that appeared after the restore are not the slot's: $reported")
    }

    @Test
    fun aPropertyNothingElseMovedIsReportedWhenTheDepartingSlotLeavesIt() = runSwingTest {
        val panel = OutsetPanel()
        val slot = restoreCheckInfo(panel)
        check.declaring(slot) { panel.border = EmptyBorder(2, 2, 2, 2) }
        check.restoring(slot) { }
        check.afterModifierUpdate(panel)

        assertContains(reported.single().message.orEmpty(), "insets: found <${Insets(0, 0, 0, 0)}>")
    }

    @Test
    fun aMissedRestoreOfAPropertyMovedElsewhereGoesUnreported() = runSwingTest {
        val pane = JTabbedPane().apply { addTab("original", JLabel()) }
        val slot = restoreCheckInfo(pane)
        check.declaring(slot) {
            pane.border = EmptyBorder(2, 2, 2, 2)
            pane.setTitleAt(0, "written")
        }
        pane.border = EmptyBorder(5, 5, 5, 5)
        check.restoring(slot) { }
        check.afterModifierUpdate(pane)

        val failure = assertNotNull(reported.singleOrNull(), "the tab title the slot left is still reported")
        assertContains(failure.message.orEmpty(), "tabTitles: found <[original]>, left <[written]>")
        assertFalse("insets" in failure.message.orEmpty(), "the moved insets are no slot's: ${failure.message}")
    }

    @Test
    fun aPropertyMovedElsewhereIsOwedAgainOnceItsRecordIsDropped() = runSwingTest {
        val panel = OutsetPanel()
        // Another property remains declared, so the panel stays watched between the two declarations.
        check.declaring(restoreCheckInfo(panel)) { panel.isEnabled = false }
        val first = restoreCheckInfo(panel)
        check.declaring(first) { panel.border = EmptyBorder(2, 2, 2, 2) }
        panel.outset = 3
        check.restoring(first) { panel.border = null }
        check.afterModifierUpdate(panel)

        val second = restoreCheckInfo(panel)
        check.declaring(second) { panel.border = EmptyBorder(2, 2, 2, 2) }
        check.restoring(second) { }
        check.afterModifierUpdate(panel)

        val failure = assertNotNull(reported.singleOrNull(), "a later declaration takes a record of its own")
        assertContains(failure.message.orEmpty(), "insets: found <${Insets(3, 3, 3, 3)}>")
    }
}

/** A panel whose insets follow its own [outset] as well as its border, with no modifier writing them. */
private class OutsetPanel : JPanel() {
    var outset: Int = 0

    override fun getInsets(): Insets =
        super.getInsets().apply { set(top + outset, left + outset, bottom + outset, right + outset) }
}
