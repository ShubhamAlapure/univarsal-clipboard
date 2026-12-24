package com.universalsync.app.ime

import android.content.ClipDescription
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.WindowInsetsControllerCompat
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
import kotlin.math.min

class UniversalSyncInputMethodService : InputMethodService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectorJob: Job? = null
    private val controller = KeyboardStateController()
    private val repeatHandler = Handler(Looper.getMainLooper())
    private var currentEditorInfo: EditorInfo? = null
    private var lastRenderedDark: Boolean? = null

    private lateinit var syncManager: ClipboardSyncManager
    private var rootContainer: LinearLayout? = null
    private var keysContainer: LinearLayout? = null
    private var clipboardPanelContainer: LinearLayout? = null
    private var clipboardListContainer: LinearLayout? = null
    private var statusDotView: View? = null
    private var quickChipThumbView: ImageView? = null
    private var quickChipTextView: TextView? = null
    private var gridToggleButton: ImageView? = null
    private var syncActionButton: ImageView? = null
    private var searchDisplayText: TextView? = null
    private var searchClearButton: TextView? = null
    private var searchDoneButton: TextView? = null

    private data class GboardPalette(
        val isDark: Boolean,
        val background: Int,
        val keyFill: Int,
        val keyPressed: Int,
        val keyShadow: Int,
        val specialFill: Int,
        val specialPressed: Int,
        val specialShadow: Int,
        val activeShiftFill: Int,
        val enterActionFill: Int,
        val primaryText: Int,
        val hintText: Int,
        val iconTint: Int,
        val topPillFill: Int,
        val topPillPressed: Int,
        val topPillShadow: Int,
        val panelCardFill: Int,
        val panelChipActive: Int,
        val panelChipActiveText: Int,
        val panelChipIdle: Int,
    )

    private enum class GlyphType {
        GRID_TOOLS,
        CLIPBOARD,
        SYNC,
        SHIFT,
        BACKSPACE,
        GLOBE,
        ENTER,
    }

    override fun onCreate() {
        super.onCreate()
        syncManager = (application as UniversalSyncApp).syncManager
        controller.heightScale = syncManager.settings.value.keyboardHeightScale
    }

    override fun onCreateInputView(): View {
        val isDark = resolveDarkTheme()
        lastRenderedDark = isDark
        val palette = paletteFor(isDark)
        applySystemBarAppearance(isDark, palette.background)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            setPadding(dp(3), dp(4), dp(3), dp(6))
        }
        rootContainer = root

        val topStrip = buildTopToolbar(palette)
        root.addView(topStrip)

        val keysBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        keysContainer = keysBox
        root.addView(keysBox)

        val clipPanel = buildClipboardPanel(palette).apply {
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

        val isDark = resolveDarkTheme()
        if (lastRenderedDark != isDark) {
            setInputView(onCreateInputView())
        } else {
            applySystemBarAppearance(isDark, paletteFor(isDark).background)
            renderKeys()
        }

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

    private fun paletteFor(isDark: Boolean): GboardPalette {
        return if (isDark) {
            GboardPalette(
                isDark = true,
                background = Color.parseColor("#1B1C1E"),
                keyFill = Color.parseColor("#35373B"),
                keyPressed = Color.parseColor("#4A4D53"),
                keyShadow = Color.parseColor("#121315"),
                specialFill = Color.parseColor("#282D38"),
                specialPressed = Color.parseColor("#384052"),
                specialShadow = Color.parseColor("#121315"),
                activeShiftFill = Color.parseColor("#3B527E"),
                enterActionFill = Color.parseColor("#3B527E"),
                primaryText = Color.parseColor("#E3E3E3"),
                hintText = Color.parseColor("#9AA0A6"),
                iconTint = Color.parseColor("#E3E3E3"),
                topPillFill = Color.parseColor("#2B2D31"),
                topPillPressed = Color.parseColor("#3A3D43"),
                topPillShadow = Color.parseColor("#121315"),
                panelCardFill = Color.parseColor("#2B2D31"),
                panelChipActive = Color.parseColor("#3B527E"),
                panelChipActiveText = Color.parseColor("#E8F0FE"),
                panelChipIdle = Color.parseColor("#2B2D31"),
            )
        } else {
            GboardPalette(
                isDark = false,
                background = Color.parseColor("#EEF1F7"),
                keyFill = Color.parseColor("#FFFFFF"),
                keyPressed = Color.parseColor("#E0E6F3"),
                keyShadow = Color.parseColor("#CFD6E5"),
                specialFill = Color.parseColor("#D5E0F5"),
                specialPressed = Color.parseColor("#C2D2EF"),
                specialShadow = Color.parseColor("#C0CCE3"),
                activeShiftFill = Color.parseColor("#BED1F7"),
                enterActionFill = Color.parseColor("#C7DAFA"),
                primaryText = Color.parseColor("#1F2024"),
                hintText = Color.parseColor("#5F6368"),
                iconTint = Color.parseColor("#3C4043"),
                topPillFill = Color.parseColor("#FFFFFF"),
                topPillPressed = Color.parseColor("#E6EBF5"),
                topPillShadow = Color.parseColor("#D5DCEB"),
                panelCardFill = Color.parseColor("#FFFFFF"),
                panelChipActive = Color.parseColor("#D3E3FD"),
                panelChipActiveText = Color.parseColor("#041E49"),
                panelChipIdle = Color.parseColor("#FFFFFF"),
            )
        }
    }

    private fun applySystemBarAppearance(isDark: Boolean, bgColor: Int) {
        val win = window?.window ?: return
        @Suppress("DEPRECATION")
        win.navigationBarColor = bgColor
        WindowInsetsControllerCompat(win, win.decorView).isAppearanceLightNavigationBars = !isDark
    }

    private fun buildTopToolbar(palette: GboardPalette): View {
        val bar = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46),
            )
            setPadding(dp(8), dp(2), dp(8), dp(4))
        }

        // Left: 2x2 Gboard tools grid button (toggles Clipboard History panel)
        val gridBtn = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(38), dp(38), Gravity.START or Gravity.CENTER_VERTICAL)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(7), dp(7), dp(7), dp(7))
            setImageDrawable(GboardGlyphDrawable(GlyphType.GRID_TOOLS, palette.iconTint))
            background = circleButtonStateDrawable(
                normal = if (controller.clipboardPanelOpen) palette.panelChipActive else Color.TRANSPARENT,
                pressed = palette.specialPressed,
                shadow = Color.TRANSPARENT,
                withShadow = false,
            )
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
        gridToggleButton = gridBtn
        bar.addView(gridBtn)

        // Center: Floating white pill displaying latest synced item preview + live status dot
        val maxPillWidth = (resources.displayMetrics.widthPixels - dp(124)).coerceAtLeast(dp(140))
        val pillContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = keyCapStateDrawable(
                fill = palette.topPillFill,
                pressed = palette.topPillPressed,
                shadow = palette.topPillShadow,
                radius = dp(20).toFloat(),
            )
            setPadding(dp(10), dp(6), dp(14), dp(6))
            minimumHeight = dp(38)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(38),
                Gravity.CENTER,
            )
            setOnClickListener {
                val latest = syncManager.clipboardItems.value.firstOrNull() ?: return@setOnClickListener
                pasteItemIntoFocusedField(latest)
            }
        }

        val badgeFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                marginEnd = dp(8)
            }
        }
        val thumbIv = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageDrawable(GboardGlyphDrawable(GlyphType.CLIPBOARD, palette.hintText))
        }
        quickChipThumbView = thumbIv
        badgeFrame.addView(thumbIv)

        val dot = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(7), dp(7), Gravity.BOTTOM or Gravity.END)
            background = dotWithRingDrawable(Color.parseColor("#22C55E"), palette.topPillFill)
        }
        statusDotView = dot
        badgeFrame.addView(dot)
        pillContainer.addView(badgeFrame)

        val chipText = TextView(this).apply {
            text = "Clipboard synced"
            maxWidth = maxPillWidth - dp(44)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.primaryText)
        }
        quickChipTextView = chipText
        pillContainer.addView(chipText)

        bar.addView(pillContainer)

        // Right: Soft circular button matching Gboard right action (tap = instant sync, long-press = resize)
        val rightBtn = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(38), dp(38), Gravity.END or Gravity.CENTER_VERTICAL)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9), dp(9), dp(9), dp(9))
            setImageDrawable(GboardGlyphDrawable(GlyphType.SYNC, palette.iconTint))
            background = circleButtonStateDrawable(
                normal = palette.topPillFill,
                pressed = palette.topPillPressed,
                shadow = palette.topPillShadow,
                withShadow = true,
            )
            setOnClickListener {
                serviceScope.launch {
                    syncManager.captureCurrentClipboard(explicitUserTrigger = true)
                    syncManager.refreshHistoryFromServer()
                    syncManager.flushPendingQueue()
                    updateQuickChip()
                    if (controller.clipboardPanelOpen) renderClipboardItems()
                    Toast.makeText(this@UniversalSyncInputMethodService, "Clipboard synced", Toast.LENGTH_SHORT).show()
                }
            }
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                cycleHeightAndRender()
                true
            }
        }
        syncActionButton = rightBtn
        bar.addView(rightBtn)

        updateStatusDot(syncManager.connectionStatus.value)
        updateQuickChip()
        return bar
    }

    private fun cycleHeightAndRender() {
        val nextScale = controller.cycleHeightScale()
        serviceScope.launch {
            syncManager.updateSettings(syncManager.settings.value.copy(keyboardHeightScale = nextScale))
        }
        renderKeys()
        updatePanelVisibility()
    }

    private fun buildClipboardPanel(palette: GboardPalette): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp((258 * controller.heightScale).toInt()),
            )
        }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(4), dp(5), dp(6))
        }

        val tabsScroll = HorizontalScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            isHorizontalScrollBarEnabled = false
        }
        val tabsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        for (filter in ClipboardPanelFilter.entries) {
            val active = controller.panelFilter == filter
            val tabBtn = TextView(this).apply {
                text = when (filter) {
                    ClipboardPanelFilter.RECENT -> "Recent"
                    ClipboardPanelFilter.IMAGES -> "Images"
                    ClipboardPanelFilter.PINNED -> "Pinned"
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (active) palette.panelChipActiveText else palette.primaryText)
                background = roundedDrawable(
                    if (active) palette.panelChipActive else palette.panelChipIdle,
                    dp(16).toFloat(),
                )
                setPadding(dp(12), dp(6), dp(12), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(6) }
                setOnClickListener {
                    controller.panelFilter = filter
                    refreshFilterTabStyles(tabsRow, palette)
                    renderClipboardItems()
                }
            }
            tabsRow.addView(tabBtn)
        }
        tabsScroll.addView(tabsRow)
        controls.addView(tabsScroll)

        val resizeBtn = TextView(this).apply {
            text = "↕"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(palette.primaryText)
            background = roundedDrawable(palette.specialFill, dp(14).toFloat())
            setPadding(dp(10), dp(5), dp(10), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(6) }
            setOnClickListener { cycleHeightAndRender() }
        }
        controls.addView(resizeBtn)

        val refreshBtn = TextView(this).apply {
            text = "Sync"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.panelChipActiveText)
            background = roundedDrawable(palette.panelChipActive, dp(14).toFloat())
            setPadding(dp(12), dp(6), dp(12), dp(6))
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

        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(palette.panelCardFill, dp(18).toFloat())
            setPadding(dp(12), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins(dp(5), 0, dp(5), dp(6))
            }
        }

        val searchTv = TextView(this).apply {
            text = "Search synced items..."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(palette.hintText)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                controller.isSearchTypingMode = true
                updateSearchBarDisplay(palette)
                updatePanelVisibility()
            }
        }
        searchDisplayText = searchTv
        searchRow.addView(searchTv)

        val clearBtn = TextView(this).apply {
            text = "Clear"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor("#DC2626"))
            setPadding(dp(8), dp(2), dp(8), dp(2))
            visibility = View.GONE
            setOnClickListener {
                controller.clearSearch()
                updateSearchBarDisplay(palette)
                renderClipboardItems()
            }
        }
        searchClearButton = clearBtn
        searchRow.addView(clearBtn)

        val doneBtn = TextView(this).apply {
            text = "Done"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.panelChipActiveText)
            background = roundedDrawable(palette.panelChipActive, dp(12).toFloat())
            setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = View.GONE
            setOnClickListener {
                controller.isSearchTypingMode = false
                updateSearchBarDisplay(palette)
                updatePanelVisibility()
            }
        }
        searchDoneButton = doneBtn
        searchRow.addView(doneBtn)

        panel.addView(searchRow)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(5), 0, dp(5), dp(4))
        }
        clipboardListContainer = list
        scroll.addView(list)
        panel.addView(scroll)

        return panel
    }

    private fun refreshFilterTabStyles(tabsRow: LinearLayout, palette: GboardPalette) {
        val entries = ClipboardPanelFilter.entries
        for (i in 0 until tabsRow.childCount) {
            val tv = tabsRow.getChildAt(i) as? TextView ?: continue
            val active = entries.getOrNull(i) == controller.panelFilter
            tv.background = roundedDrawable(
                if (active) palette.panelChipActive else palette.panelChipIdle,
                dp(16).toFloat(),
            )
            tv.setTextColor(if (active) palette.panelChipActiveText else palette.primaryText)
        }
    }

    private fun renderKeys() {
        val box = keysContainer ?: return
        box.removeAllViews()
        val palette = paletteFor(resolveDarkTheme())
        rootContainer?.setBackgroundColor(palette.background)

        val rowHeight = dp((48 * controller.heightScale).toInt())
        val rows = controller.currentRows()

        for ((rowIdx, row) in rows.withIndex()) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = 10f
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    rowHeight,
                ).apply {
                    topMargin = if (rowIdx == 0) dp(3) else dp(7)
                }
            }

            if (rowIdx == 1 && row.size == 9) {
                rowLayout.addView(spacerView(0.5f))
            }

            for ((colIdx, action) in row.withIndex()) {
                val hintDigit = if (controller.page == KeyboardPage.QWERTY && rowIdx == 0 && colIdx < 10) {
                    ROW1_HINT_DIGITS[colIdx]
                } else null
                rowLayout.addView(buildKeyButton(action, palette, hintDigit))
            }

            if (rowIdx == 1 && row.size == 9) {
                rowLayout.addView(spacerView(0.5f))
            }

            box.addView(rowLayout)
        }
    }

    private fun spacerView(weight: Float): View =
        View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight)
        }

    private fun buildKeyButton(action: KeyAction, palette: GboardPalette, hintDigit: String?): View {
        val weight = when (action) {
            KeyAction.Space -> 4.0f
            KeyAction.Shift, KeyAction.Backspace, KeyAction.Enter, is KeyAction.SwitchPage -> 1.5f
            KeyAction.SwitchIme -> 1.0f
            is KeyAction.Character -> 1.0f
        }

        // Fixed outer slot keeps exact 10-column symmetry across all rows
        val hGap = dp(3)
        val extraInnerGap = when (action) {
            KeyAction.Shift -> hGap
            KeyAction.Backspace -> hGap
            else -> 0
        }
        val cell = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight)
            setPadding(
                if (action == KeyAction.Backspace) hGap + extraInnerGap else hGap,
                0,
                if (action == KeyAction.Shift) hGap + extraInnerGap else hGap,
                0,
            )
        }

        val isPill = action is KeyAction.SwitchPage || action is KeyAction.Enter
        val isWhiteSurface = when (action) {
            KeyAction.Space, KeyAction.SwitchIme -> true
            is KeyAction.Character -> action.output != "," && action.output != "."
            else -> false
        }

        val normalFill = when {
            action is KeyAction.Enter && isActionEnter() -> palette.enterActionFill
            action is KeyAction.Shift && controller.shiftMode != ShiftMode.OFF -> palette.activeShiftFill
            isWhiteSurface -> palette.keyFill
            else -> palette.specialFill
        }
        val pressedFill = if (isWhiteSurface) palette.keyPressed else palette.specialPressed
        val shadowFill = if (isWhiteSurface) palette.keyShadow else palette.specialShadow
        val cornerRadius = if (isPill) dp(24).toFloat() else dp(8).toFloat()

        val keyCap = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            background = keyCapStateDrawable(
                fill = normalFill,
                pressed = pressedFill,
                shadow = shadowFill,
                radius = cornerRadius,
            )
            isClickable = true
            isFocusable = false
            isSoundEffectsEnabled = false
        }

        when (action) {
            KeyAction.Shift -> {
                val iv = ImageView(this).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setImageDrawable(
                        GboardGlyphDrawable(
                            type = GlyphType.SHIFT,
                            color = palette.iconTint,
                            shiftMode = controller.shiftMode,
                        ),
                    )
                }
                keyCap.addView(iv)
            }

            KeyAction.Backspace -> {
                val iv = ImageView(this).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setImageDrawable(GboardGlyphDrawable(GlyphType.BACKSPACE, palette.iconTint))
                }
                keyCap.addView(iv)
            }

            KeyAction.SwitchIme -> {
                val iv = ImageView(this).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setImageDrawable(GboardGlyphDrawable(GlyphType.GLOBE, palette.iconTint))
                }
                keyCap.addView(iv)
            }

            KeyAction.Enter -> {
                val iv = ImageView(this).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setImageDrawable(
                        GboardGlyphDrawable(
                            type = GlyphType.ENTER,
                            color = palette.iconTint,
                            imeAction = currentImeAction(),
                        ),
                    )
                }
                keyCap.addView(iv)
            }

            KeyAction.Space -> {
                // Intentionally clean blank Gboard spacebar pill
            }

            is KeyAction.SwitchPage -> {
                val tv = TextView(this).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    )
                    text = action.label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.primaryText)
                }
                keyCap.addView(tv)
            }

            is KeyAction.Character -> {
                if (hintDigit != null) {
                    val hintTv = TextView(this).apply {
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.TOP or Gravity.END,
                        ).apply {
                            topMargin = dp(2)
                            marginEnd = dp(4)
                        }
                        text = hintDigit
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                        setTextColor(palette.hintText)
                    }
                    keyCap.addView(hintTv)
                }

                val tv = TextView(this).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    )
                    text = action.label
                    val isPunct = action.output == "," || action.output == "."
                    val spSize = when {
                        isPunct -> 21f
                        action.label.length > 1 -> 16f
                        else -> 22f
                    }
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, spSize)
                    typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                    setTextColor(palette.primaryText)
                }
                keyCap.addView(tv)
            }
        }

        if (action == KeyAction.Backspace) {
            keyCap.setOnTouchListener { v, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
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
                        v.isPressed = false
                        repeatHandler.removeCallbacksAndMessages(null)
                    }
                }
                true
            }
        } else {
            keyCap.setOnClickListener { handleKeyAction(action) }
            if (hintDigit != null) {
                keyCap.setOnLongClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    commitQuickDigit(hintDigit)
                    true
                }
            }
        }

        cell.addView(keyCap)
        return cell
    }

    private fun commitQuickDigit(digit: String) {
        if (controller.clipboardPanelOpen && controller.isSearchTypingMode) {
            controller.appendSearchChar(digit)
            controller.onCharacterCommitted()
            updateSearchBarDisplay(paletteFor(resolveDarkTheme()))
            renderClipboardItems()
            if (controller.shiftMode == ShiftMode.OFF) renderKeys()
            return
        }
        currentInputConnection?.commitText(digit, 1)
        controller.onCharacterCommitted()
        if (controller.shiftMode == ShiftMode.OFF) {
            renderKeys()
        }
    }

    private fun handleKeyAction(action: KeyAction) {
        if (controller.clipboardPanelOpen && controller.isSearchTypingMode) {
            when (action) {
                is KeyAction.Character -> {
                    controller.appendSearchChar(action.output)
                    controller.onCharacterCommitted()
                    updateSearchBarDisplay(paletteFor(resolveDarkTheme()))
                    renderClipboardItems()
                    if (controller.shiftMode == ShiftMode.OFF) renderKeys()
                }
                KeyAction.Shift -> {
                    controller.toggleShift()
                    renderKeys()
                }
                KeyAction.Backspace -> {
                    controller.backspaceSearch()
                    updateSearchBarDisplay(paletteFor(resolveDarkTheme()))
                    renderClipboardItems()
                }
                is KeyAction.SwitchPage -> {
                    controller.switchPage(action.target)
                    renderKeys()
                }
                KeyAction.Space -> {
                    controller.appendSearchChar(" ")
                    updateSearchBarDisplay(paletteFor(resolveDarkTheme()))
                    renderClipboardItems()
                }
                KeyAction.Enter -> {
                    controller.isSearchTypingMode = false
                    updateSearchBarDisplay(paletteFor(resolveDarkTheme()))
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
            updateSearchBarDisplay(paletteFor(resolveDarkTheme()))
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
        val imeAction = currentImeAction()
        val multiLine = ((currentEditorInfo?.inputType ?: 0) and EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        if (!multiLine && imeAction != EditorInfo.IME_ACTION_NONE && imeAction != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(imeAction)
        } else {
            ic.commitText("\n", 1)
        }
    }

    private fun currentImeAction(): Int =
        (currentEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION

    private fun isActionEnter(): Boolean {
        val action = currentImeAction()
        return action == EditorInfo.IME_ACTION_SEARCH ||
            action == EditorInfo.IME_ACTION_SEND ||
            action == EditorInfo.IME_ACTION_GO ||
            action == EditorInfo.IME_ACTION_NEXT ||
            action == EditorInfo.IME_ACTION_DONE
    }

    private fun renderClipboardItems() {
        val list = clipboardListContainer ?: return
        list.removeAllViews()
        val palette = paletteFor(resolveDarkTheme())
        val filtered = controller.filterItems(syncManager.clipboardItems.value)

        if (filtered.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No matching clipboard entries.\nCopy text or an image on Android or Mac."
                gravity = Gravity.CENTER
                setTextColor(palette.hintText)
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
                background = roundedDrawable(palette.panelCardFill, dp(12).toFloat())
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
                        setBackgroundColor(palette.specialFill)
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
                ellipsize = TextUtils.TruncateAt.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(palette.primaryText)
            }
            val relTime = DateUtils.getRelativeTimeSpanString(
                item.createdAtEpochMs,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS,
            )
            val metaTv = TextView(this).apply {
                text = "${item.sourceDeviceName} · $relTime · ${item.syncState}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTextColor(palette.hintText)
            }
            textCol.addView(titleTv)
            textCol.addView(metaTv)
            card.addView(textCol)

            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            actions.addView(miniActionBtn("Paste", palette.panelChipActive, palette.panelChipActiveText) {
                pasteItemIntoFocusedField(item)
            })
            actions.addView(miniActionBtn("Copy", palette.specialFill, palette.primaryText) {
                serviceScope.launch {
                    syncManager.copyItemToSystemClipboard(item)
                    Toast.makeText(this@UniversalSyncInputMethodService, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                }
            })
            actions.addView(
                miniActionBtn(
                    if (item.isPinned) "★" else "☆",
                    palette.specialFill,
                    if (item.isPinned) Color.parseColor("#D97706") else palette.primaryText,
                ) {
                    serviceScope.launch { syncManager.togglePin(item) }
                },
            )
            actions.addView(
                miniActionBtn(
                    "✕",
                    if (palette.isDark) Color.parseColor("#3F2326") else Color.parseColor("#FEE2E2"),
                    if (palette.isDark) Color.parseColor("#FCA5A5") else Color.parseColor("#DC2626"),
                ) {
                    serviceScope.launch { syncManager.deleteItem(item) }
                },
            )

            card.addView(actions)
            list.addView(card)
        }
    }

    private fun miniActionBtn(label: String, bg: Int, fg: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(fg)
            background = roundedDrawable(bg, dp(10).toFloat())
            setPadding(dp(8), dp(5), dp(8), dp(5))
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

    private fun updateSearchBarDisplay(palette: GboardPalette) {
        val q = controller.searchQuery
        val tv = searchDisplayText
        if (q.isEmpty()) {
            tv?.text = if (controller.isSearchTypingMode) "Type below to filter..." else "Search synced items..."
            tv?.setTextColor(palette.hintText)
        } else {
            tv?.text = q
            tv?.setTextColor(palette.primaryText)
        }
        searchClearButton?.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
        searchDoneButton?.visibility = if (controller.isSearchTypingMode) View.VISIBLE else View.GONE
    }

    private fun updatePanelVisibility() {
        val palette = paletteFor(resolveDarkTheme())
        val showKeys = !controller.clipboardPanelOpen || controller.isSearchTypingMode
        keysContainer?.visibility = if (showKeys) View.VISIBLE else View.GONE
        clipboardPanelContainer?.visibility = if (controller.clipboardPanelOpen) View.VISIBLE else View.GONE
        val panelHeightDp = if (controller.isSearchTypingMode) {
            (130 * controller.heightScale).toInt()
        } else {
            (258 * controller.heightScale).toInt()
        }
        clipboardPanelContainer?.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(panelHeightDp),
        )
        gridToggleButton?.background = circleButtonStateDrawable(
            normal = if (controller.clipboardPanelOpen) palette.panelChipActive else Color.TRANSPARENT,
            pressed = palette.specialPressed,
            shadow = Color.TRANSPARENT,
            withShadow = false,
        )
        gridToggleButton?.setImageDrawable(
            GboardGlyphDrawable(
                GlyphType.GRID_TOOLS,
                if (controller.clipboardPanelOpen) palette.panelChipActiveText else palette.iconTint,
            ),
        )
        updateSearchBarDisplay(palette)
    }

    private fun updateQuickChip() {
        val palette = paletteFor(resolveDarkTheme())
        val latest = syncManager.clipboardItems.value.firstOrNull()
        quickChipTextView?.text = latest?.textPreview?.replace("\n", " ") ?: "Clipboard synced"

        val thumbIv = quickChipThumbView ?: return
        if (latest?.contentType == ClipboardContentType.IMAGE) {
            val path = latest.localThumbnailPath ?: latest.localImagePath
            val bmp = path?.let { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() }
            if (bmp != null) {
                thumbIv.setImageBitmap(bmp)
                thumbIv.background = roundedDrawable(palette.specialFill, dp(10).toFloat())
                thumbIv.clipToOutline = true
                return
            }
        }
        thumbIv.clipToOutline = false
        thumbIv.background = null
        thumbIv.setImageDrawable(GboardGlyphDrawable(GlyphType.CLIPBOARD, palette.hintText))
    }

    private fun updateStatusDot(status: ConnectionStatus) {
        val palette = paletteFor(resolveDarkTheme())
        val color = when (status) {
            ConnectionStatus.ONLINE, ConnectionStatus.SYNCING -> Color.parseColor("#22C55E")
            ConnectionStatus.PAUSED -> Color.parseColor("#F59E0B")
            ConnectionStatus.OFFLINE, ConnectionStatus.REVOKED -> Color.parseColor("#EF4444")
        }
        statusDotView?.background = dotWithRingDrawable(color, palette.topPillFill)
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

    private fun dpF(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun roundedDrawable(color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
        }

    private fun keyCapStateDrawable(
        fill: Int,
        pressed: Int,
        shadow: Int,
        radius: Float,
    ): StateListDrawable {
        val shadowPx = dpF(1.2f).toInt().coerceAtLeast(1)

        val shadowShape = GradientDrawable().apply {
            setColor(shadow)
            cornerRadius = radius
        }
        val faceShape = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radius
        }
        val normalLayer = LayerDrawable(arrayOf(shadowShape, faceShape)).apply {
            setLayerInset(1, 0, 0, 0, shadowPx)
        }

        val pressedFace = GradientDrawable().apply {
            setColor(pressed)
            cornerRadius = radius
        }
        val pressedLayer = LayerDrawable(arrayOf(shadowShape, pressedFace)).apply {
            setLayerInset(1, 0, shadowPx / 2, 0, shadowPx / 2)
        }

        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressedLayer)
            addState(intArrayOf(), normalLayer)
        }
    }

    private fun circleButtonStateDrawable(
        normal: Int,
        pressed: Int,
        shadow: Int,
        withShadow: Boolean,
    ): StateListDrawable {
        val shadowPx = dpF(1.0f).toInt().coerceAtLeast(1)
        val normalDrawable: Drawable = if (withShadow) {
            val s = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(shadow)
            }
            val f = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(normal)
            }
            LayerDrawable(arrayOf(s, f)).apply {
                setLayerInset(1, 0, 0, 0, shadowPx)
            }
        } else {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(normal)
            }
        }

        val pressedDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(pressed)
        }

        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressedDrawable)
            addState(intArrayOf(), normalDrawable)
        }
    }

    private fun dotWithRingDrawable(color: Int, ringColor: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(dpF(1.2f).toInt().coerceAtLeast(1), ringColor)
        }

    private inner class GboardGlyphDrawable(
        private val type: GlyphType,
        private val color: Int,
        private val shiftMode: ShiftMode = ShiftMode.OFF,
        private val imeAction: Int = EditorInfo.IME_ACTION_NONE,
    ) : Drawable() {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = this@GboardGlyphDrawable.color
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.9f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            this.color = this@GboardGlyphDrawable.color
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val size = min(b.width(), b.height()).toFloat()
            if (size <= 0f) return

            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val scale = size / 24f

            canvas.save()
            canvas.translate(cx - size / 2f, cy - size / 2f)
            canvas.scale(scale, scale)

            when (type) {
                GlyphType.GRID_TOOLS -> drawGrid(canvas)
                GlyphType.CLIPBOARD -> drawClipboard(canvas)
                GlyphType.SYNC -> drawSync(canvas)
                GlyphType.SHIFT -> drawShift(canvas)
                GlyphType.BACKSPACE -> drawBackspace(canvas)
                GlyphType.GLOBE -> drawGlobe(canvas)
                GlyphType.ENTER -> drawEnter(canvas)
            }

            canvas.restore()
        }

        private fun drawGrid(canvas: Canvas) {
            val r = 2.0f
            canvas.drawRoundRect(3.5f, 3.5f, 10.5f, 10.5f, r, r, fillPaint)
            canvas.drawRoundRect(13.5f, 3.5f, 20.5f, 10.5f, r, r, fillPaint)
            canvas.drawRoundRect(3.5f, 13.5f, 10.5f, 20.5f, r, r, fillPaint)
            canvas.drawRoundRect(13.5f, 13.5f, 20.5f, 20.5f, r, r, fillPaint)
        }

        private fun drawClipboard(canvas: Canvas) {
            strokePaint.strokeWidth = 1.8f
            canvas.drawRoundRect(5.5f, 4.8f, 18.5f, 20.2f, 2.2f, 2.2f, strokePaint)
            canvas.drawRoundRect(9.0f, 3.0f, 15.0f, 6.2f, 1.2f, 1.2f, fillPaint)
            canvas.drawLine(8.8f, 10.5f, 15.2f, 10.5f, strokePaint)
            canvas.drawLine(8.8f, 14.5f, 13.5f, 14.5f, strokePaint)
        }

        private fun drawSync(canvas: Canvas) {
            strokePaint.strokeWidth = 2.0f
            val oval = RectF(4.8f, 4.8f, 19.2f, 19.2f)
            canvas.drawArc(oval, -145f, 115f, false, strokePaint)
            canvas.drawArc(oval, 35f, 115f, false, strokePaint)

            val arrow = Path().apply {
                moveTo(17.5f, 4.8f)
                lineTo(18.9f, 8.9f)
                lineTo(14.8f, 8.3f)
                close()
                moveTo(6.5f, 19.2f)
                lineTo(5.1f, 15.1f)
                lineTo(9.2f, 15.7f)
                close()
            }
            canvas.drawPath(arrow, fillPaint)
        }

        private fun drawShift(canvas: Canvas) {
            val stemBottom = if (shiftMode == ShiftMode.CAPS_LOCK) 16.5f else 18.5f
            val arrow = Path().apply {
                moveTo(12f, 4.5f)
                lineTo(4.2f, 12.2f)
                lineTo(8.8f, 12.2f)
                lineTo(8.8f, stemBottom)
                lineTo(15.2f, stemBottom)
                lineTo(15.2f, 12.2f)
                lineTo(19.8f, 12.2f)
                close()
            }
            if (shiftMode == ShiftMode.OFF) {
                strokePaint.strokeWidth = 1.9f
                strokePaint.pathEffect = CornerPathEffect(1.0f)
                canvas.drawPath(arrow, strokePaint)
                strokePaint.pathEffect = null
            } else {
                fillPaint.pathEffect = CornerPathEffect(1.0f)
                canvas.drawPath(arrow, fillPaint)
                fillPaint.pathEffect = null
                if (shiftMode == ShiftMode.CAPS_LOCK) {
                    canvas.drawRoundRect(8.4f, 18.8f, 15.6f, 20.8f, 1.0f, 1.0f, fillPaint)
                }
            }
        }

        private fun drawBackspace(canvas: Canvas) {
            strokePaint.strokeWidth = 1.8f
            strokePaint.pathEffect = CornerPathEffect(1.8f)
            val outline = Path().apply {
                moveTo(8.4f, 5.8f)
                lineTo(20.4f, 5.8f)
                lineTo(20.4f, 18.2f)
                lineTo(8.4f, 18.2f)
                lineTo(3.2f, 12.0f)
                close()
            }
            canvas.drawPath(outline, strokePaint)
            strokePaint.pathEffect = null

            canvas.drawLine(11.3f, 9.4f, 16.3f, 14.6f, strokePaint)
            canvas.drawLine(16.3f, 9.4f, 11.3f, 14.6f, strokePaint)
        }

        private fun drawGlobe(canvas: Canvas) {
            strokePaint.strokeWidth = 1.65f
            canvas.drawCircle(12f, 12f, 8.2f, strokePaint)
            canvas.drawLine(3.8f, 12f, 20.2f, 12f, strokePaint)
            canvas.drawLine(12f, 3.8f, 12f, 20.2f, strokePaint)
            canvas.drawOval(7.6f, 3.8f, 16.4f, 20.2f, strokePaint)
        }

        private fun drawEnter(canvas: Canvas) {
            strokePaint.strokeWidth = 2.0f
            when (imeAction) {
                EditorInfo.IME_ACTION_SEARCH -> {
                    canvas.drawCircle(10.5f, 10.5f, 5.2f, strokePaint)
                    canvas.drawLine(14.3f, 14.3f, 19.2f, 19.2f, strokePaint)
                }
                EditorInfo.IME_ACTION_SEND -> {
                    val send = Path().apply {
                        moveTo(4.5f, 5.5f)
                        lineTo(20.0f, 12.0f)
                        lineTo(4.5f, 18.5f)
                        lineTo(7.4f, 12.8f)
                        lineTo(13.5f, 12.0f)
                        lineTo(7.4f, 11.2f)
                        close()
                    }
                    canvas.drawPath(send, fillPaint)
                }
                EditorInfo.IME_ACTION_DONE -> {
                    val check = Path().apply {
                        moveTo(5.2f, 12.6f)
                        lineTo(9.8f, 17.2f)
                        lineTo(18.8f, 7.8f)
                    }
                    canvas.drawPath(check, strokePaint)
                }
                EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_GO -> {
                    canvas.drawLine(5.2f, 12.0f, 18.4f, 12.0f, strokePaint)
                    val head = Path().apply {
                        moveTo(13.5f, 7.2f)
                        lineTo(18.6f, 12.0f)
                        lineTo(13.5f, 16.8f)
                    }
                    canvas.drawPath(head, strokePaint)
                }
                else -> {
                    strokePaint.pathEffect = CornerPathEffect(1.2f)
                    val ret = Path().apply {
                        moveTo(18.4f, 7.6f)
                        lineTo(18.4f, 13.6f)
                        lineTo(6.0f, 13.6f)
                    }
                    canvas.drawPath(ret, strokePaint)
                    strokePaint.pathEffect = null
                    val head = Path().apply {
                        moveTo(9.8f, 9.8f)
                        lineTo(5.8f, 13.6f)
                        lineTo(9.8f, 17.4f)
                    }
                    canvas.drawPath(head, strokePaint)
                }
            }
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            strokePaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        private val ROW1_HINT_DIGITS = arrayOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
    }
}
