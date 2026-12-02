// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.test

import org.jetbrains.compose.swing.runSwingTest
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import java.awt.Color
import java.awt.Component
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JTabbedPane
import javax.swing.JTable
import javax.swing.table.TableColumn
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class ModifierRestoreCheckWidgetStateTest {
    @Test
    fun aPropertyDerivedFromASlotsOwnDeclarationBeforeItsWriteLandsOnItIsNotOwed() = runSwingTest {
        val reported = mutableListOf<Throwable>()
        val check = ModifierRestoreCheck(reported::add)
        val pane = JTabbedPane()
        val original = pane.background
        val slot = restoreCheckInfo(pane)
        check.declaring(slot) { pane.background = Color.MAGENTA }
        // The tab declares no color, so the pane answers its color with the one the slot declared.
        pane.addTab("tab", JLabel())

        check.declaring(slot) { pane.background = Color.RED }
        check.restoring(slot) { pane.background = original }
        check.afterModifierUpdate(pane)

        assertEquals(emptyList(), reported)
    }

    @TestFactory
    fun aPropertyMovedElsewhereIsReportedWhenTheDepartingSlotLeavesIt(): List<DynamicTest> = listOf(
        unrestoredIsReported(
            "a tab tooltip a later write is the first to land on",
            { JTabbedPane().apply { addTab("tab", JLabel()) } },
            "tabToolTips: found <[elsewhere]>, left <[written]>",
        ) { write ->
            write { setToolTipTextAt(0, null) }
            setToolTipTextAt(0, "elsewhere")
            write { setToolTipTextAt(0, "written") }
        },
        unrestoredIsReported(
            "a tab color",
            {
                JTabbedPane().apply {
                    addTab("tab", JLabel())
                    setBackgroundAt(0, Color.GREEN)
                }
            },
            "tabBackgrounds: found <[${Color.GREEN}]>, left <[${Color.BLUE}]>",
        ) { write ->
            write { setBackgroundAt(0, Color.RED) }
            setBackgroundAt(0, Color.BLUE)
        },
        unrestoredIsReported(
            "a value of a tab that still stands",
            { JTabbedPane().apply { addTab("tab", JLabel()) } },
            "tabTitles: found <[tab]>, left <[elsewhere]>",
        ) { write ->
            write { setTitleAt(0, "written") }
            setTitleAt(0, "elsewhere")
        },
    )

    @TestFactory
    fun aSelectionGrownByTheComponentIsReportedWhenTheDepartingSlotLeavesIt(): List<DynamicTest> = listOf(
        unrestoredIsReported(
            "a selection a write landed on, grown with every item still kept",
            { JList(arrayOf("a", "b", "c")).apply { selectedIndex = 0 } },
            "selectedIndices: found <[0]>, left <[1, 2]>",
        ) { write ->
            write { selectedIndex = 1 }
            addSelectionInterval(2, 2)
        },
    )

    @TestFactory
    fun aPropertyWhoseElementsChangedSinceIsReportedWhenTheDepartingSlotLeavesIt(): List<DynamicTest> = listOf(
        unrestoredIsReported(
            "a tab's color, with a tab arrived since",
            { JTabbedPane().apply { addTab("tab", JLabel()) } },
            "tabBackgrounds: found <[null]>, left <[${Color.RED}, null]>",
        ) { write ->
            write { setBackgroundAt(0, Color.RED) }
            addTab("second", JLabel())
        },
        unrestoredIsReported(
            "a tab's title, with a tab gone since",
            {
                JTabbedPane().apply {
                    addTab("tab", JLabel())
                    addTab("second", JLabel())
                }
            },
            "tabTitles: found <[tab, second]>, left <[written]>",
        ) { write ->
            write { setTitleAt(0, "written") }
            removeTabAt(1)
        },
        unrestoredIsReported(
            "a tab's title, with a tab arrived since",
            { JTabbedPane().apply { addTab("tab", JLabel()) } },
            "tabTitles: found <[tab]>, left <[written, second]>",
        ) { write ->
            write { setTitleAt(0, "written") }
            addTab("second", JLabel())
        },
        unrestoredIsReported(
            "a tab's tooltip a later write is the first to land on, with a tab arrived before it",
            { JTabbedPane().apply { addTab("tab", JLabel()) } },
            "tabToolTips: found <[null, null]>, left <[written, null]>",
        ) { write ->
            write { setTitleAt(0, "tab") }
            addTab("second", JLabel())
            write { setToolTipTextAt(0, "written") }
        },
        unrestoredIsReported(
            "a column's header, with a column arrived since",
            { JTable(1, 1) },
            "columnHeaders: found <[A]>, left <[written, null]>",
        ) { write ->
            write { columnModel.getColumn(0).headerValue = "written" }
            columnModel.addColumn(TableColumn(0))
        },
    )

    @Test
    fun aTabColorWrittenEqualToThePanesIsNotSeenUntilThePaneMoves() = runSwingTest {
        val reported = mutableListOf<Throwable>()
        val check = ModifierRestoreCheck(reported::add)
        val pane = JTabbedPane().apply { addTab("tab", JLabel()) }
        val slot = restoreCheckInfo(pane)
        check.declaring(slot) { pane.setBackgroundAt(0, pane.background) }
        check.restoring(slot) { }
        check.afterModifierUpdate(pane)

        assertEquals(emptyList(), reported)
    }

    @Test
    fun aPropertyWhoseElementsAWriteAddedIsReportedWhenTheDepartingSlotLeavesIt() = runSwingTest {
        val reported = mutableListOf<Throwable>()
        val check = ModifierRestoreCheck(reported::add)
        val pane = JTabbedPane()
        val slot = restoreCheckInfo(pane)
        check.declaring(slot) { pane.addTab("written", JLabel()) }
        check.restoring(slot) { }
        check.afterModifierUpdate(pane)

        assertContains(reported.single().message.orEmpty(), "tabTitles: found <[]>, left <[written]>")
    }

    private fun <T : Component> unrestoredIsReported(
        name: String,
        factory: () -> T,
        expected: String,
        changes: T.(write: (T.() -> Unit) -> Unit) -> Unit,
    ) = dynamicTest(name) {
        runSwingTest {
            val component = factory()
            val reported = mutableListOf<Throwable>()
            val check = ModifierRestoreCheck(reported::add)
            val declaration = restoreCheckInfo(component)
            component.changes { write -> check.declaring(declaration) { component.write() } }
            check.restoring(declaration) { }
            check.afterModifierUpdate(component)

            assertContains(reported.single().message.orEmpty(), expected)
        }
    }
}
