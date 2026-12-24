package com.universalsync.app

import com.universalsync.app.data.ClipboardContentType
import com.universalsync.app.data.LocalClipboardItem
import com.universalsync.app.ime.ClipboardPanelFilter
import com.universalsync.app.ime.KeyAction
import com.universalsync.app.ime.KeyboardPage
import com.universalsync.app.ime.KeyboardStateController
import com.universalsync.app.ime.ShiftMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardStateControllerTest {
    @Test
    fun `shift auto-resets after character while caps lock persists`() {
        val ctrl = KeyboardStateController()
        assertEquals(ShiftMode.OFF, ctrl.shiftMode)

        ctrl.toggleShift(nowMs = 1000L)
        assertEquals(ShiftMode.SHIFTED, ctrl.shiftMode)
        val shiftedRow = ctrl.currentRows()[0]
        assertEquals("Q", (shiftedRow[0] as KeyAction.Character).output)

        ctrl.onCharacterCommitted()
        assertEquals(ShiftMode.OFF, ctrl.shiftMode)
        assertEquals("q", (ctrl.currentRows()[0][0] as KeyAction.Character).output)

        // Double tap within 400ms activates CAPS_LOCK
        ctrl.toggleShift(nowMs = 2000L)
        ctrl.toggleShift(nowMs = 2150L)
        assertEquals(ShiftMode.CAPS_LOCK, ctrl.shiftMode)
        ctrl.onCharacterCommitted()
        assertEquals(ShiftMode.CAPS_LOCK, ctrl.shiftMode)
    }

    @Test
    fun `switches cleanly between QWERTY and Symbol layouts`() {
        val ctrl = KeyboardStateController()
        assertEquals(KeyboardPage.QWERTY, ctrl.page)
        ctrl.switchPage(KeyboardPage.SYMBOLS_1)
        assertEquals("1", (ctrl.currentRows()[0][0] as KeyAction.Character).output)
        ctrl.switchPage(KeyboardPage.SYMBOLS_2)
        assertEquals("~", (ctrl.currentRows()[0][0] as KeyAction.Character).output)
        ctrl.switchPage(KeyboardPage.QWERTY)
        assertEquals("q", (ctrl.currentRows()[0][0] as KeyAction.Character).output)
        val bottomRow = ctrl.currentRows()[3]
        assertEquals(",", (bottomRow[1] as KeyAction.Character).output)
        assertEquals(KeyAction.SwitchIme, bottomRow[2])
        assertEquals(KeyAction.Space, bottomRow[3])
        assertEquals(".", (bottomRow[4] as KeyAction.Character).output)
        assertEquals(KeyAction.Enter, bottomRow[5])
    }

    @Test
    fun `clipboard panel filters by type, pinned state, and search query`() {
        val ctrl = KeyboardStateController()
        val items = listOf(
            LocalClipboardItem("1", "d1", "MacBook Pro", ClipboardContentType.TEXT, "Hello Mac", "Hello Mac", "text/plain", 9, null, null, null, null, "h1", isPinned = true, isFavorite = false, 100L, "synced"),
            LocalClipboardItem("2", "d2", "Pixel 9", ClipboardContentType.IMAGE, "Image (100x100)", null, "image/png", 5000, 100, 100, "/tmp/a.img", "/tmp/a.thumb", "h2", isPinned = false, isFavorite = false, 200L, "synced"),
            LocalClipboardItem("3", "d1", "MacBook Pro", ClipboardContentType.URL, "https://universalsync.app", "https://universalsync.app", "text/plain", 25, null, null, null, null, "h3", isPinned = false, isFavorite = true, 300L, "synced"),
        )

        assertEquals(3, ctrl.filterItems(items).size)

        ctrl.panelFilter = ClipboardPanelFilter.IMAGES
        assertEquals(listOf("2"), ctrl.filterItems(items).map { it.id })

        ctrl.panelFilter = ClipboardPanelFilter.PINNED
        assertEquals(listOf("1"), ctrl.filterItems(items).map { it.id })

        ctrl.panelFilter = ClipboardPanelFilter.RECENT
        ctrl.appendSearchChar("uni")
        ctrl.appendSearchChar("versalsyncx")
        ctrl.backspaceSearch()
        assertEquals("universalsync", ctrl.searchQuery)
        assertEquals(listOf("3"), ctrl.filterItems(items).map { it.id })
        ctrl.clearSearch()
        assertEquals("", ctrl.searchQuery)

        val scaled = ctrl.cycleHeightScale()
        assertTrue(scaled > 1.0f)
    }
}
