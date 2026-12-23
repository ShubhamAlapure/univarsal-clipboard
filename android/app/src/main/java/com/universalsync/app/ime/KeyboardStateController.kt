package com.universalsync.app.ime

import com.universalsync.app.data.ClipboardContentType
import com.universalsync.app.data.LocalClipboardItem

enum class KeyboardPage {
    QWERTY,
    SYMBOLS_1,
    SYMBOLS_2,
}

enum class ShiftMode {
    OFF,
    SHIFTED,
    CAPS_LOCK,
}

enum class ClipboardPanelFilter {
    RECENT,
    IMAGES,
    PINNED,
}

sealed class KeyAction {
    data class Character(val label: String, val output: String) : KeyAction()
    data object Shift : KeyAction()
    data object Backspace : KeyAction()
    data class SwitchPage(val label: String, val target: KeyboardPage) : KeyAction()
    data object SwitchIme : KeyAction()
    data object Space : KeyAction()
    data object Enter : KeyAction()
}

class KeyboardStateController {
    var page: KeyboardPage = KeyboardPage.QWERTY
        private set
    var shiftMode: ShiftMode = ShiftMode.OFF
        private set
    var clipboardPanelOpen: Boolean = false
    var isSearchTypingMode: Boolean = false
    var panelFilter: ClipboardPanelFilter = ClipboardPanelFilter.RECENT
    var searchQuery: String = ""
    var heightScale: Float = 1.0f

    fun appendSearchChar(ch: String) {
        searchQuery += ch
    }

    fun backspaceSearch() {
        if (searchQuery.isNotEmpty()) {
            searchQuery = searchQuery.dropLast(1)
        }
    }

    fun clearSearch() {
        searchQuery = ""
    }

    private var lastShiftTapMs = 0L

    fun toggleShift(nowMs: Long = System.currentTimeMillis()) {
        shiftMode = when (shiftMode) {
            ShiftMode.OFF -> {
                lastShiftTapMs = nowMs
                ShiftMode.SHIFTED
            }
            ShiftMode.SHIFTED -> {
                if (nowMs - lastShiftTapMs < 400L) ShiftMode.CAPS_LOCK else ShiftMode.OFF
            }
            ShiftMode.CAPS_LOCK -> ShiftMode.OFF
        }
    }

    fun onCharacterCommitted() {
        if (shiftMode == ShiftMode.SHIFTED) {
            shiftMode = ShiftMode.OFF
        }
    }

    fun switchPage(target: KeyboardPage) {
        page = target
    }

    fun cycleHeightScale(): Float {
        heightScale = when {
            heightScale < 0.95f -> 1.0f
            heightScale < 1.1f -> 1.15f
            else -> 0.88f
        }
        return heightScale
    }

    fun filterItems(items: List<LocalClipboardItem>): List<LocalClipboardItem> {
        val q = searchQuery.trim().lowercase()
        return items.filter { item ->
            val typeOk = when (panelFilter) {
                ClipboardPanelFilter.RECENT -> true
                ClipboardPanelFilter.IMAGES -> item.contentType == ClipboardContentType.IMAGE
                ClipboardPanelFilter.PINNED -> item.isPinned
            }
            val searchOk = if (q.isEmpty()) {
                true
            } else {
                (item.fullText ?: item.textPreview).orEmpty().lowercase().contains(q) ||
                    item.sourceDeviceName.lowercase().contains(q)
            }
            typeOk && searchOk
        }
    }

    fun currentRows(): List<List<KeyAction>> {
        val upper = shiftMode != ShiftMode.OFF
        return when (page) {
            KeyboardPage.QWERTY -> listOf(
                listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").map { ch ->
                    val disp = if (upper) ch.uppercase() else ch
                    KeyAction.Character(disp, disp)
                },
                listOf("a", "s", "d", "f", "g", "h", "j", "k", "l").map { ch ->
                    val disp = if (upper) ch.uppercase() else ch
                    KeyAction.Character(disp, disp)
                },
                buildList {
                    add(KeyAction.Shift)
                    listOf("z", "x", "c", "v", "b", "n", "m").forEach { ch ->
                        val disp = if (upper) ch.uppercase() else ch
                        add(KeyAction.Character(disp, disp))
                    }
                    add(KeyAction.Backspace)
                },
                listOf(
                    KeyAction.SwitchPage("?123", KeyboardPage.SYMBOLS_1),
                    KeyAction.SwitchIme,
                    KeyAction.Character(",", ","),
                    KeyAction.Space,
                    KeyAction.Character(".", "."),
                    KeyAction.Enter,
                ),
            )

            KeyboardPage.SYMBOLS_1 -> listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { KeyAction.Character(it, it) },
                listOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/").map { KeyAction.Character(it, it) },
                buildList {
                    add(KeyAction.SwitchPage("=\\<", KeyboardPage.SYMBOLS_2))
                    listOf("*", "\"", "'", ":", ";", "!", "?").forEach { add(KeyAction.Character(it, it)) }
                    add(KeyAction.Backspace)
                },
                listOf(
                    KeyAction.SwitchPage("ABC", KeyboardPage.QWERTY),
                    KeyAction.SwitchIme,
                    KeyAction.Character(",", ","),
                    KeyAction.Space,
                    KeyAction.Character(".", "."),
                    KeyAction.Enter,
                ),
            )

            KeyboardPage.SYMBOLS_2 -> listOf(
                listOf("~", "`", "|", "•", "√", "π", "÷", "×", "§", "Δ").map { KeyAction.Character(it, it) },
                listOf("£", "¢", "€", "¥", "^", "°", "=", "{", "}", "\\").map { KeyAction.Character(it, it) },
                buildList {
                    add(KeyAction.SwitchPage("123", KeyboardPage.SYMBOLS_1))
                    listOf("%", "©", "®", "™", "✓", "[", "]").forEach { add(KeyAction.Character(it, it)) }
                    add(KeyAction.Backspace)
                },
                listOf(
                    KeyAction.SwitchPage("ABC", KeyboardPage.QWERTY),
                    KeyAction.SwitchIme,
                    KeyAction.Character("<", "<"),
                    KeyAction.Space,
                    KeyAction.Character(">", ">"),
                    KeyAction.Enter,
                ),
            )
        }
    }
}
