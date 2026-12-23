package com.universalsync.app.ime

import android.content.ClipDescription
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import com.universalsync.app.UniversalSyncApp
import com.universalsync.app.data.ClipboardContentType
import com.universalsync.app.data.ConnectionStatus
import com.universalsync.app.data.LocalClipboardItem
import com.universalsync.app.data.ThemePreference
import com.universalsync.app.sync.ClipboardSyncManager
import com.universalsync.app.sync.ImagePipeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class UniversalSyncInputMethodService : InputMethodService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectorJob: Job? = null
    private val controller = KeyboardStateController()
    private val repeatHandler = Handler(Looper.getMainLooper())
    private var currentEditorInfo: EditorInfo? = null

    private lateinit var syncManager: ClipboardSyncManager
    private var rootContainer: LinearLayout? = null
    private var keysContainer: LinearLayout? = null
    private var clipboardPanelContainer: LinearLayout? = null
    private var clipboardListContainer: LinearLayout? = null
    private var statusDotView: View? = null
    private var quickChipButton: TextView? = null
    private var clipboardToggleButton: TextView? = null
    private var searchDisplayText: TextView? = null
    private var searchClearButton: TextView? = null
    private var searchDoneButton: TextView? = null

    override fun onCreate() {
        super.onCreate()
        syncManager = (application as UniversalSyncApp).syncManager
        controller.heightScale = syncManager.settings.value.keyboardHeightScale
    }

    override fun onCreateInputView(): View {
        val isDark = resolveDarkTheme()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(if (isDark) Color.parseColor("#111318") else Color.parseColor("#ECEEF2"))
            setPadding(dp(4), dp(6), dp(4), dp(8))
        }
        rootContainer = root

        // Top Universal Sync Strip
        val topStrip = buildTopToolbar(isDark)
        root.addView(topStrip)

        // Keyboard Keys Container
        val keysBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        keysContainer = keysBox
        root.addView(keysBox)

        // Clipboard Panel Container
        val clipPanel = buildClipboardPanel(isDark).apply {
            visibility = if (controller.clipboardPanelOpen) View.VISIBLE else View.GONE
        }
        clipboardPanelContainer = clipPanel
        root.addView(clipPanel)

        renderKeys()
        renderClipboardItems()
        observeSyncState()

        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        currentEditorInfo = info
        controller.heightScale = syncManager.settings.value.keyboardHeightScale
        renderKeys()

        // Wake sync cleanly if needed and capture latest system clipboard without duplicating unchanged items
        serviceScope.launch {
            syncManager.setScreenInteractive(true)
            syncManager.captureCurrentClipboard(explicitUserTrigger = false)
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        repeatHandler.removeCallbacksAndMessages(null)
        controller.clipboardPanelOpen = false
        controller.isSearchTypingMode = false
        updatePanelVisibility()
    }

    override fun onDestroy() {
        collectorJob?.cancel()
        repeatHandler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun observeSyncState() {
        collectorJob?.cancel()
        collectorJob = serviceScope.launch {
            launch {
                syncManager.clipboardItems.collectLatest {
                    updateQuickChip()
                    if (controller.clipboardPanelOpen) {
                        renderClipboardItems()
                    }
                }
            }
            launch {
                syncManager.connectionStatus.collectLatest { status ->
                    updateStatusDot(status)
                }
            }
        }
    }

    private fun buildTopToolbar(isDark: Boolean): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(6))
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(6)
            }
            background = circleDrawable(Color.parseColor("#22C55E"))
        }
        statusDotView = dot
        bar.addView(dot)
        updateStatusDot(syncManager.connectionStatus.value)

        val clipBtn = TextView(this).apply {
            text = "Clipboard"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = roundedDrawable(Color.parseColor("#6366F1"), dp(12).toFloat())
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setOnClickListener {
                controller.clipboardPanelOpen = !controller.clipboardPanelOpen
                if (!controller.clipboardPanelOpen) {
                    controller.isSearchTypingMode = false
                }
                updatePanelVisibility()
                if (controller.clipboardPanelOpen) {
                    renderClipboardItems()
                }
            }
        }
        clipboardToggleButton = clipBtn
        bar.addView(clipBtn)

        val chip = TextView(this).apply {
            text = "No synced items"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            setTextColor(if (isDark) Color.parseColor("#D1D5DB") else Color.parseColor("#374151"))
            background = roundedDrawable(
                if (isDark) Color.parseColor("#1B1E25") else Color.WHITE,
                dp(10).toFloat(),
            )
            setPadding(dp(10), dp(5), dp(10), dp(5))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
            setOnClickListener {
                val latest = syncManager.clipboardItems.value.firstOrNull() ?: return@setOnClickListener
                pasteItemIntoFocusedField(latest)
            }
        }
        quickChipButton = chip
        bar.addView(chip)
        updateQuickChip()

        val resizeBtn = TextView(this).apply {
            text = "↕"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(if (isDark) Color.WHITE else Color.BLACK)
            background = roundedDrawable(
                if (isDark) Color.parseColor("#242833") else Color.parseColor("#DFE3EA"),
                dp(8).toFloat(),
            )
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener {
                val nextScale = controller.cycleHeightScale()
                serviceScope.launch {
                    syncManager.updateSettings(syncManager.settings.value.copy(keyboardHeightScale = nextScale))
                }
                renderKeys()
            }
        }
        bar.addView(resizeBtn)

        return bar
    }

    private fun buildClipboardPanel(isDark: Boolean): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp((260 * controller.heightScale).toInt()),
            )
        }

        // Filter & Refresh row
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(6))
        }

        val tabsScroll = HorizontalScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            isHorizontalScrollBarEnabled = false
        }
        val tabsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        for (filter in ClipboardPanelFilter.entries) {
            val tabBtn = TextView(this).apply {
                text = when (filter) {
                    ClipboardPanelFilter.RECENT -> "Recent"
                    ClipboardPanelFilter.IMAGES -> "Images"
                    ClipboardPanelFilter.PINNED -> "Pinned"
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (isDark) Color.WHITE else Color.parseColor("#191B20"))
                background = roundedDrawable(
                    if (controller.panelFilter == filter) Color.parseColor("#6366F1")
                    else if (isDark) Color.parseColor("#242833") else Color.WHITE,
                    dp(10).toFloat(),
                )
                setPadding(dp(12), dp(5), dp(12), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(6) }
                setOnClickListener {
                    controller.panelFilter = filter
                    refreshFilterTabStyles(tabsRow, isDark)
                    renderClipboardItems()
                }
            }
            tabsRow.addView(tabBtn)
        }
        tabsScroll.addView(tabsRow)
        controls.addView(tabsScroll)

        val refreshBtn = TextView(this).apply {
            text = "Sync"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = roundedDrawable(Color.parseColor("#3B82F6"), dp(10).toFloat())
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setOnClickListener {
                serviceScope.launch {
                    syncManager.captureCurrentClipboard(explicitUserTrigger = true)
                    syncManager.refreshHistoryFromServer()
                    syncManager.flushPendingQueue()
                    renderClipboardItems()
                }
            }
        }
        controls.addView(refreshBtn)
        panel.addView(controls)

        // Interactive IME search bar (tapping enables in-IME typing without leaking keystrokes to host app)
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(
                if (isDark) Color.parseColor("#1B1E25") else Color.WHITE,
                dp(8).toFloat(),
            )
            setPadding(dp(10), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins(dp(4), 0, dp(4), dp(6))
            }
        }

        val searchTv = TextView(this).apply {
            text = "Search synced items..."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(if (isDark) Color.parseColor("#A0A6B2") else Color.parseColor("#777E8B"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                controller.isSearchTypingMode = true
                updateSearchBarDisplay(isDark)
                updatePanelVisibility()
            }
        }
        searchDisplayText = searchTv
        searchRow.addView(searchTv)

        val clearBtn = TextView(this).apply {
            text = "Clear"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor("#EF4444"))
            setPadding(dp(8), dp(2), dp(8), dp(2))
            visibility = View.GONE
            setOnClickListener {
                controller.clearSearch()
                updateSearchBarDisplay(isDark)
                renderClipboardItems()
            }
        }
        searchClearButton = clearBtn
        searchRow.addView(clearBtn)

        val doneBtn = TextView(this).apply {
            text = "Done"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = roundedDrawable(Color.parseColor("#6366F1"), dp(7).toFloat())
            setPadding(dp(8), dp(3), dp(8), dp(3))
            visibility = View.GONE
            setOnClickListener {
                controller.isSearchTypingMode = false
                updateSearchBarDisplay(isDark)
                updatePanelVisibility()
            }
        }
        searchDoneButton = doneBtn
        searchRow.addView(doneBtn)

        panel.addView(searchRow)

        // Scrollable Items List
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), 0, dp(4), dp(4))
        }
        clipboardListContainer = list
        scroll.addView(list)
        panel.addView(scroll)

        return panel
    }

    private fun refreshFilterTabStyles(tabsRow: LinearLayout, isDark: Boolean) {
        val entries = ClipboardPanelFilter.entries
        for (i in 0 until tabsRow.childCount) {
            val tv = tabsRow.getChildAt(i) as? TextView ?: continue
            val active = entries.getOrNull(i) == controller.panelFilter
            tv.background = roundedDrawable(
                if (active) Color.parseColor("#6366F1")
                else if (isDark) Color.parseColor("#242833") else Color.WHITE,
                dp(10).toFloat(),
            )
            tv.setTextColor(if (active || isDark) Color.WHITE else Color.parseColor("#191B20"))
        }
    }

    private fun renderKeys() {
        val box = keysContainer ?: return
        box.removeAllViews()
        val isDark = resolveDarkTheme()
        val rowHeight = dp((48 * controller.heightScale).toInt())

        for ((rowIdx, row) in controller.currentRows().withIndex()) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    rowHeight,
                ).apply {
                    topMargin = dp(4)
                }
                if (rowIdx == 1 && row.size == 9) {
                    setPadding(dp(14), 0, dp(14), 0)
                }
            }

            for (action in row) {
                val keyView = buildKeyButton(action, isDark)
                rowLayout.addView(keyView)
            }
            box.addView(rowLayout)
        }
    }

    private fun buildKeyButton(action: KeyAction, isDark: Boolean): View {
        val weight = when (action) {
            KeyAction.Space -> 4.2f
            KeyAction.Shift, KeyAction.Backspace, KeyAction.Enter, is KeyAction.SwitchPage -> 1.45f
            KeyAction.SwitchIme -> 1.15f
            is KeyAction.Character -> 1f
        }

        val isSpecial = action !is KeyAction.Character
        val bgColor = when {
            action is KeyAction.Enter -> Color.parseColor("#6366F1")
            action is KeyAction.Shift && controller.shiftMode != ShiftMode.OFF -> Color.parseColor("#6366F1")
            isSpecial -> if (isDark) Color.parseColor("#242833") else Color.parseColor("#D5DAE3")
            else -> if (isDark) Color.parseColor("#1B1E25") else Color.WHITE
        }

        val textColor = when {
            action is KeyAction.Enter -> Color.WHITE
            action is KeyAction.Shift && controller.shiftMode != ShiftMode.OFF -> Color.WHITE
            isDark -> Color.parseColor("#F5F6F8")
            else -> Color.parseColor("#191B20")
        }

        val label = when (action) {
            is KeyAction.Character -> action.label
            KeyAction.Shift -> when (controller.shiftMode) {
                ShiftMode.OFF -> "⇧"
                ShiftMode.SHIFTED -> "⬆"
                ShiftMode.CAPS_LOCK -> "⇪"
            }
            KeyAction.Backspace -> "⌫"
            is KeyAction.SwitchPage -> action.label
            KeyAction.SwitchIme -> "🌐"
            KeyAction.Space -> "Universal Sync"
            KeyAction.Enter -> resolveEnterLabel()
        }

        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (action == KeyAction.Space) 12f else 16f)
            setTextColor(textColor)
            background = roundedDrawable(bgColor, dp(7).toFloat())
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minimumWidth = 0
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }

            if (action == KeyAction.Backspace) {
                setOnTouchListener { _, event ->
                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            performBackspace()
                            repeatHandler.postDelayed(
                                object : Runnable {
                                    override fun run() {
                                        performBackspace()
                                        repeatHandler.postDelayed(this, 60L)
                                    }
                                },
                                380L,
                            )
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            repeatHandler.removeCallbacksAndMessages(null)
                        }
                    }
                    true
                }
            } else {
                setOnClickListener { handleKeyAction(action) }
            }
        }
    }

    private fun handleKeyAction(action: KeyAction) {
        if (controller.clipboardPanelOpen && controller.isSearchTypingMode) {
            when (action) {
                is KeyAction.Character -> {
                    controller.appendSearchChar(action.output)
                    controller.onCharacterCommitted()
                    updateSearchBarDisplay(resolveDarkTheme())
                    renderClipboardItems()
                    if (controller.shiftMode == ShiftMode.OFF) renderKeys()
                }
                KeyAction.Shift -> {
                    controller.toggleShift()
                    renderKeys()
                }
                KeyAction.Backspace -> {
                    controller.backspaceSearch()
                    updateSearchBarDisplay(resolveDarkTheme())
                    renderClipboardItems()
                }
                is KeyAction.SwitchPage -> {
                    controller.switchPage(action.target)
                    renderKeys()
                }
                KeyAction.Space -> {
                    controller.appendSearchChar(" ")
                    updateSearchBarDisplay(resolveDarkTheme())
                    renderClipboardItems()
                }
                KeyAction.Enter -> {
                    controller.isSearchTypingMode = false
                    updateSearchBarDisplay(resolveDarkTheme())
                    updatePanelVisibility()
                }
                KeyAction.SwitchIme -> {
                    val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                    if (!switchToNextInputMethod(false)) imm.showInputMethodPicker()
                }
            }
            return
        }

        val ic = currentInputConnection
        when (action) {
            is KeyAction.Character -> {
                ic?.commitText(action.output, 1)
                controller.onCharacterCommitted()
                if (controller.shiftMode == ShiftMode.OFF) {
                    renderKeys()
                }
            }
            KeyAction.Shift -> {
                controller.toggleShift()
                renderKeys()
            }
            KeyAction.Backspace -> performBackspace()
            is KeyAction.SwitchPage -> {
                controller.switchPage(action.target)
                renderKeys()
            }
            KeyAction.SwitchIme -> {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                if (!switchToNextInputMethod(false)) {
                    imm.showInputMethodPicker()
                }
            }
            KeyAction.Space -> ic?.commitText(" ", 1)
            KeyAction.Enter -> performEnter(ic)
        }
    }

    private fun performBackspace() {
        if (controller.clipboardPanelOpen && controller.isSearchTypingMode) {
            controller.backspaceSearch()
            updateSearchBarDisplay(resolveDarkTheme())
            renderClipboardItems()
            return
        }
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            ic.deleteSurroundingText(1, 0)
        }
    }

    private fun performEnter(ic: InputConnection?) {
        if (ic == null) return
        val imeAction = (currentEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val multiLine = ((currentEditorInfo?.inputType ?: 0) and EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        if (!multiLine && imeAction != EditorInfo.IME_ACTION_NONE && imeAction != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(imeAction)
        } else {
            ic.commitText("\n", 1)
        }
    }

    private fun resolveEnterLabel(): String {
        val action = (currentEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        return when (action) {
            EditorInfo.IME_ACTION_SEARCH -> "Search"
            EditorInfo.IME_ACTION_SEND -> "Send"
            EditorInfo.IME_ACTION_GO -> "Go"
            EditorInfo.IME_ACTION_NEXT -> "Next"
            EditorInfo.IME_ACTION_DONE -> "Done"
            else -> "↵"
        }
    }

    private fun renderClipboardItems() {
        val list = clipboardListContainer ?: return
        list.removeAllViews()
        val isDark = resolveDarkTheme()
        val filtered = controller.filterItems(syncManager.clipboardItems.value)

        if (filtered.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No matching clipboard entries.\nCopy text or an image on Android or Mac."
                gravity = Gravity.CENTER
                setTextColor(if (isDark) Color.parseColor("#A0A6B2") else Color.parseColor("#777E8B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(16), dp(28), dp(16), dp(28))
            }
            list.addView(empty)
            return
        }

        for (item in filtered.take(40)) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(
                    if (isDark) Color.parseColor("#1B1E25") else Color.WHITE,
                    dp(10).toFloat(),
                )
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) }
                setOnClickListener { pasteItemIntoFocusedField(item) }
            }

            if (item.contentType == ClipboardContentType.IMAGE) {
                val thumbPath = item.localThumbnailPath ?: item.localImagePath
                val bmp = thumbPath?.let { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() }
                val iv = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(10) }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    if (bmp != null) {
                        setImageBitmap(bmp)
                    } else {
                        setBackgroundColor(Color.parseColor("#242833"))
                    }
                }
                card.addView(iv)
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleTv = TextView(this).apply {
                text = item.textPreview ?: "Clipboard item"
                maxLines = 2
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(if (isDark) Color.parseColor("#F5F6F8") else Color.parseColor("#191B20"))
            }
            val relTime = DateUtils.getRelativeTimeSpanString(
                item.createdAtEpochMs,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS,
            )
            val metaTv = TextView(this).apply {
                text = "${item.sourceDeviceName} · $relTime · ${item.syncState}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTextColor(if (isDark) Color.parseColor("#A0A6B2") else Color.parseColor("#777E8B"))
            }
            textCol.addView(titleTv)
            textCol.addView(metaTv)
            card.addView(textCol)

            // Action buttons: Paste / Copy / Pin / Delete
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            actions.addView(miniActionBtn("Paste", Color.parseColor("#6366F1"), Color.WHITE) {
                pasteItemIntoFocusedField(item)
            })
            actions.addView(miniActionBtn("Copy", if (isDark) Color.parseColor("#242833") else Color.parseColor("#E5E7EB"), if (isDark) Color.WHITE else Color.BLACK) {
                serviceScope.launch {
                    syncManager.copyItemToSystemClipboard(item)
                    Toast.makeText(this@UniversalSyncInputMethodService, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                }
            })
            actions.addView(miniActionBtn(if (item.isPinned) "★" else "☆", if (isDark) Color.parseColor("#242833") else Color.parseColor("#E5E7EB"), if (item.isPinned) Color.parseColor("#F59E0B") else if (isDark) Color.WHITE else Color.BLACK) {
                serviceScope.launch { syncManager.togglePin(item) }
            })
            actions.addView(miniActionBtn("✕", if (isDark) Color.parseColor("#242833") else Color.parseColor("#FEE2E2"), Color.parseColor("#EF4444")) {
                serviceScope.launch { syncManager.deleteItem(item) }
            })

            card.addView(actions)
            list.addView(card)
        }
    }

    private fun miniActionBtn(label: String, bg: Int, fg: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(fg)
            background = roundedDrawable(bg, dp(7).toFloat())
            setPadding(dp(7), dp(5), dp(7), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(4) }
            setOnClickListener { onClick() }
        }
    }

    private fun pasteItemIntoFocusedField(item: LocalClipboardItem) {
        val ic = currentInputConnection
        if (item.contentType == ClipboardContentType.IMAGE) {
            serviceScope.launch {
                val path = item.localImagePath ?: syncManager.ensureFullImageDownloaded(item)
                if (path == null) {
                    Toast.makeText(this@UniversalSyncInputMethodService, "Unable to download image", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val mime = item.mimeType ?: "image/png"
                val uri = ImagePipeline.getShareableUriForFile(this@UniversalSyncInputMethodService, path, mime)
                if (uri == null) return@launch

                val info = currentEditorInfo
                val supportedMimes = if (info != null) EditorInfoCompat.getContentMimeTypes(info) else emptyArray()
                val acceptsImage = supportedMimes.any { it.startsWith("image/") || it == "*/*" }

                if (ic != null && info != null && acceptsImage) {
                    val contentInfo = InputContentInfoCompat(
                        uri,
                        ClipDescription("Universal Sync Image", arrayOf(mime)),
                        null,
                    )
                    val ok = InputConnectionCompat.commitContent(
                        ic,
                        info,
                        contentInfo,
                        InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
                        null,
                    )
                    if (ok) return@launch
                }

                syncManager.writeImageUriToSystemClipboard(uri, item.id)
                Toast.makeText(
                    this@UniversalSyncInputMethodService,
                    "Image copied to clipboard — tap Paste in app",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            return
        }

        val text = item.fullText ?: item.textPreview ?: return
        ic?.commitText(text, 1)
        if (controller.isSearchTypingMode) {
            controller.isSearchTypingMode = false
            updatePanelVisibility()
        }
    }

    private fun updateSearchBarDisplay(isDark: Boolean) {
        val q = controller.searchQuery
        val tv = searchDisplayText
        if (q.isEmpty()) {
            tv?.text = if (controller.isSearchTypingMode) "Type below to filter..." else "Search synced items..."
            tv?.setTextColor(if (isDark) Color.parseColor("#A0A6B2") else Color.parseColor("#777E8B"))
        } else {
            tv?.text = "🔍 $q"
            tv?.setTextColor(if (isDark) Color.WHITE else Color.BLACK)
        }
        searchClearButton?.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
        searchDoneButton?.visibility = if (controller.isSearchTypingMode) View.VISIBLE else View.GONE
    }

    private fun updatePanelVisibility() {
        val showKeys = !controller.clipboardPanelOpen || controller.isSearchTypingMode
        keysContainer?.visibility = if (showKeys) View.VISIBLE else View.GONE
        clipboardPanelContainer?.visibility = if (controller.clipboardPanelOpen) View.VISIBLE else View.GONE
        val panelHeightDp = if (controller.isSearchTypingMode) {
            (130 * controller.heightScale).toInt()
        } else {
            (260 * controller.heightScale).toInt()
        }
        clipboardPanelContainer?.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(panelHeightDp),
        )
        clipboardToggleButton?.text = if (controller.clipboardPanelOpen) "Keyboard" else "Clipboard"
        updateSearchBarDisplay(resolveDarkTheme())
    }

    private fun updateQuickChip() {
        val latest = syncManager.clipboardItems.value.firstOrNull()
        quickChipButton?.text = latest?.textPreview?.replace("\n", " ") ?: "Clipboard synced"
    }

    private fun updateStatusDot(status: ConnectionStatus) {
        val color = when (status) {
            ConnectionStatus.ONLINE, ConnectionStatus.SYNCING -> Color.parseColor("#22C55E")
            ConnectionStatus.PAUSED -> Color.parseColor("#F59E0B")
            ConnectionStatus.OFFLINE, ConnectionStatus.REVOKED -> Color.parseColor("#EF4444")
        }
        statusDotView?.background = circleDrawable(color)
    }

    private fun resolveDarkTheme(): Boolean {
        return when (syncManager.settings.value.theme) {
            ThemePreference.DARK -> true
            ThemePreference.LIGHT -> false
            ThemePreference.SYSTEM -> {
                (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun roundedDrawable(color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
        }

    private fun circleDrawable(color: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
}
