package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditSelectionTest {
    @Test
    fun toggleTicksThenUnticks() {
        val selection = EditSelection()
        assertTrue(selection.toggle("a"))
        assertTrue(selection.contains("a"))
        assertEquals(1, selection.size)
        assertFalse(selection.toggle("a"))
        assertFalse(selection.contains("a"))
        assertEquals(0, selection.size)
    }

    @Test
    fun selectAllTicksEveryRowAndNothingMore() {
        val selection = EditSelection()
        selection.toggle("a")
        selection.selectAll(listOf("a", "b", "c"))
        assertEquals(3, selection.size)
        assertTrue(selection.allSelected(listOf("a", "b", "c")))
        assertFalse(selection.allSelected(listOf("a", "b", "c", "d")))
    }

    @Test
    fun anEmptyListIsNeverAllSelected() {
        assertFalse(EditSelection().allSelected(emptyList()))
    }

    @Test
    fun retainOnlyDropsIdsThatLeftTheList() {
        val selection = EditSelection()
        selection.selectAll(listOf("a", "b", "c"))
        selection.retainOnly(listOf("b", "c", "d"))
        assertEquals(listOf("b", "c"), selection.snapshot())
    }

    @Test
    fun clearEmptiesTheSelection() {
        val selection = EditSelection()
        selection.selectAll(listOf("a", "b"))
        selection.clear()
        assertEquals(0, selection.size)
        assertTrue(selection.snapshot().isEmpty())
    }
}
