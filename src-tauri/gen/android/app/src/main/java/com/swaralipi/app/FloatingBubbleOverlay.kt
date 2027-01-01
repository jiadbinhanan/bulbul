// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

package com.swaralipi.app

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class OverlayPhase {
    IDLE,
    RECORDING,
    TRANSCRIBING,
    POLISHING,
    DONE,
    ERROR,
}

/**
 * Owns the floating bubble / edge-anchored expanding pill (`BubbleView`,
 * `SnoozeTargetView`, and Quick Menu). Draws directly via `TYPE_ACCESSIBILITY_OVERLAY`
 * (falling back cleanly to `TYPE_APPLICATION_OVERLAY`).
 */
class FloatingBubbleOverlay(
    private val service: AccessibilityService,
    private val onTapAction: () -> Unit,
    private val onCancelAction: () -> Unit,
    private val onSnoozedCallback: () -> Unit,
) {
    private var windowManager: WindowManager? = null
    private var bubbleView: BubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var snoozeTargetView: SnoozeTargetView? = null
    private var snoozeCenterX = 0
    private var snoozeCenterY = 0
    private var quickMenuView: View? = null
    private var anchorX = 0
    private var anchorY = 0
    private var bubbleSizePx = 0
    private var currentPhase = OverlayPhase.IDLE
    private var widthAnimator: ValueAnimator? = null
    private val uiHandler = Handler(Looper.getMainLooper())

    fun isShowing(): Boolean = bubbleView != null
    fun isQuickMenuOpen(): Boolean = quickMenuView != null

    fun show(): Boolean {
        if (bubbleView != null) return true
        val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        windowManager = wm

        bubbleSizePx = SwaralipiConfig.overlaySize(service).dp(service)
        val saved = loadBubblePosition(bubbleSizePx)
        val screenW = service.resources.displayMetrics.widthPixels
        val screenH = service.resources.displayMetrics.heightPixels
        anchorX = (saved?.first ?: dp(20)).coerceIn(0, (screenW - bubbleSizePx).coerceAtLeast(0))
        anchorY = (saved?.second ?: dp(160)).coerceIn(0, (screenH - bubbleSizePx).coerceAtLeast(0))

        val view = BubbleView(
            service,
            BubbleCallbacks(
                onTap = {
                    if (quickMenuView != null) {
                        dismissQuickMenu()
                    } else if (currentPhase == OverlayPhase.ERROR) {
                        setPhase(OverlayPhase.IDLE)
                    } else {
                        onTapAction()
                    }
                },
                onCancel = {
                    onCancelAction()
                },
                onLongPressDown = {
                    if (currentPhase == OverlayPhase.IDLE) toggleQuickMenu()
                },
                onLongPressUp = {},
                onDragStart = {
                    if (currentPhase == OverlayPhase.IDLE) showSnoozeTarget()
                },
                onDragMove = ::onBubbleDragMove,
                onDragEnd = ::onBubbleDragEnd,
            ),
        )
        view.alpha = SwaralipiConfig.overlayOpacity(service)
        view.configureGeometry(bubbleSizePx, isRightAnchored = isRightAnchored())

        val typesToTry = buildOverlayTypeOrder()
        for (overlayType in typesToTry) {
            val params = WindowManager.LayoutParams(
                bubbleSizePx,
                bubbleSizePx,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = anchorX
                y = anchorY
            }
            try {
                view.bind(params, wm)
                wm.addView(view, params)
                bubbleView = view
                bubbleParams = params
                Log.i(TAG, "show: addView succeeded type=$overlayType pos=($anchorX,$anchorY)")
                return true
            } catch (t: Throwable) {
                Log.w(TAG, "show: addView failed for type=$overlayType", t)
            }
        }
        Log.e(TAG, "show: failed to add floating bubble for all overlay window types")
        return false
    }

    fun hide() {
        widthAnimator?.cancel()
        widthAnimator = null
        currentPhase = OverlayPhase.IDLE
        dismissQuickMenu()
        hideSnoozeTarget()
        val v = bubbleView ?: return
        try {
            windowManager?.removeView(v)
        } catch (t: Throwable) {
            Log.w(TAG, "removeView failed", t)
        }
        bubbleView = null
        bubbleParams = null
    }

    fun setPhase(phase: OverlayPhase, message: String? = null, elapsedSecs: Long = 0L) {
        currentPhase = phase
        if (phase != OverlayPhase.IDLE) dismissQuickMenu()
        val view = bubbleView ?: return
        val rightEdge = isRightAnchored()
        view.configureGeometry(bubbleSizePx, isRightAnchored = rightEdge)
        view.setPhaseState(phase, message, elapsedSecs)

        val targetW = when (phase) {
            OverlayPhase.IDLE -> bubbleSizePx
            OverlayPhase.RECORDING -> dp(242)
            OverlayPhase.TRANSCRIBING,
            OverlayPhase.POLISHING,
            OverlayPhase.DONE,
            OverlayPhase.ERROR,
            -> dp(212)
        }
        animateOverlayWidth(targetW, rightEdge)
    }

    fun setAmplitude(amp: Float) {
        bubbleView?.setAmplitude(amp)
    }

    fun setElapsedSecs(secs: Long) {
        bubbleView?.setElapsedSecs(secs)
    }

    private fun isRightAnchored(): Boolean {
        val screenW = service.resources.displayMetrics.widthPixels
        return (anchorX + bubbleSizePx / 2) > (screenW / 2)
    }

    private fun animateOverlayWidth(targetW: Int, rightAnchored: Boolean) {
        val wm = windowManager ?: return
        val v = bubbleView ?: return
        val p = bubbleParams ?: return
        val startW = if (p.width > 0) p.width else bubbleSizePx
        if (startW == targetW) {
            val fixedX = computeAnchoredX(targetW, rightAnchored)
            if (p.x != fixedX) {
                p.x = fixedX
                try { wm.updateViewLayout(v, p) } catch (_: Throwable) {}
            }
            return
        }

        widthAnimator?.cancel()
        widthAnimator = ValueAnimator.ofInt(startW, targetW).apply {
            duration = 230L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val curW = anim.animatedValue as Int
                p.width = curW
                p.height = bubbleSizePx
                p.x = computeAnchoredX(curW, rightAnchored)
                p.y = anchorY
                try {
                    wm.updateViewLayout(v, p)
                } catch (_: Throwable) {}
            }
            start()
        }
    }

    private fun computeAnchoredX(curW: Int, rightAnchored: Boolean): Int {
        val screenW = service.resources.displayMetrics.widthPixels
        return if (rightAnchored) {
            (anchorX + bubbleSizePx - curW).coerceIn(dp(4), (screenW - curW).coerceAtLeast(dp(4)))
        } else {
            anchorX.coerceIn(dp(4), (screenW - curW - dp(4)).coerceAtLeast(dp(4)))
        }
    }

    private fun buildOverlayTypeOrder(): List<Int> {
        val list = mutableListOf<Int>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            list.add(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        }
        if (Settings.canDrawOverlays(service)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                list.add(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            } else {
                @Suppress("DEPRECATION")
                list.add(WindowManager.LayoutParams.TYPE_PHONE)
            }
        }
        return list
    }

    private fun toggleQuickMenu() {
        if (quickMenuView != null) {
            dismissQuickMenu()
            return
        }
        val wm = windowManager
            ?: (service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
            ?: return
        val menu = buildQuickMenuView()
        val screenW = service.resources.displayMetrics.widthPixels
        val screenH = service.resources.displayMetrics.heightPixels
        val menuW = dp(232)
        val menuH = dp(270)
        val posX = if (anchorX > screenW / 2) {
            (anchorX - menuW + bubbleSizePx).coerceAtLeast(dp(12))
        } else {
            anchorX.coerceIn(dp(12), (screenW - menuW - dp(12)).coerceAtLeast(dp(12)))
        }
        val posY = if (anchorY > screenH / 2) {
            (anchorY - menuH - dp(8)).coerceAtLeast(dp(24))
        } else {
            (anchorY + bubbleSizePx + dp(8)).coerceAtMost((screenH - menuH - dp(24)).coerceAtLeast(dp(24)))
        }

        for (overlayType in buildOverlayTypeOrder()) {
            val params = WindowManager.LayoutParams(
                menuW,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = posX
                y = posY
            }
            try {
                wm.addView(menu, params)
                quickMenuView = menu
                return
            } catch (t: Throwable) {
                Log.w(TAG, "quick menu addView failed for type=$overlayType", t)
            }
        }
    }

    private fun dismissQuickMenu() {
        val v = quickMenuView ?: return
        try {
            (windowManager ?: service.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                .removeView(v)
        } catch (_: Throwable) {}
        quickMenuView = null
    }

    private fun buildQuickMenuView(): View {
        val container = android.widget.LinearLayout(service).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = dp(12)
            setPadding(pad, pad, pad, pad)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#F2171A21"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#6600C8FF"))
            }
            elevation = dp(10).toFloat()
        }

        fun addChipRow(label: String, value: String, onClick: () -> Unit) {
            val row = android.widget.LinearLayout(service).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val lp = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                lp.bottomMargin = dp(6)
                layoutParams = lp
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.parseColor("#FF232732"))
                    cornerRadius = dp(10).toFloat()
                }
                setOnClickListener {
                    onClick()
                    dismissQuickMenu()
                    toggleQuickMenu()
                }
            }
            val titleTv = android.widget.TextView(service).apply {
                text = label
                textSize = 11f
                setTextColor(Color.parseColor("#FF9DA7B8"))
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    0,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                )
            }
            val valTv = android.widget.TextView(service).apply {
                text = value
                textSize = 12f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(Color.parseColor("#FF00D8FF"))
            }
            row.addView(titleTv)
            row.addView(valTv)
            container.addView(row)
        }

        val modes = try { SwaralipiBridge.fetchContextModes() } catch (_: Throwable) { emptyList() }
        val activeModeId = SwaralipiConfig.activeContextModeId(service)
        val activeModeName = modes.find { it.id == activeModeId }?.name ?: "Default"
        addChipRow("Mode", "${activeModeName.take(15)} ▾") {
            if (modes.isNotEmpty()) {
                val idx = modes.indexOfFirst { it.id == activeModeId }
                val next = modes[(idx + 1) % modes.size]
                SwaralipiConfig.setActiveContextModeId(service, next.id)
                showToast("Mode: ${next.name}")
            }
        }

        val langs = listOf("bn-IN" to "বাংলা", "bn-IN-tech" to "Banglish Tech", "en" to "English", "auto" to "Auto")
        val curLang = SwaralipiConfig.language(service)
        val curLangLabel = langs.find { it.first == curLang }?.second ?: curLang
        addChipRow("Language", "$curLangLabel ▾") {
            val idx = langs.indexOfFirst { it.first == curLang }
            val next = langs[(idx + 1) % langs.size]
            SwaralipiConfig.setLanguage(service, next.first)
            showToast("Language: ${next.second}")
        }

        val engines = listOf("tinyasr" to "Offline", "tinyasr_hybrid" to "Hybrid", "cloud" to "Cloud")
        val curEngine = SwaralipiConfig.sttProvider(service)
        val curEngineLabel = engines.find { it.first == curEngine }?.second ?: curEngine
        addChipRow("Engine", "$curEngineLabel ▾") {
            val idx = engines.indexOfFirst { it.first == curEngine }
            val next = engines[(idx + 1) % engines.size]
            SwaralipiConfig.setSttProvider(service, next.first)
            showToast("Engine: ${next.second}")
        }

        val actions = android.widget.LinearLayout(service).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2) }
        }
        fun actionBtn(text: String, bg: String, fg: String, onClick: () -> Unit): android.widget.TextView =
            android.widget.TextView(service).apply {
                this.text = text
                textSize = 11f
                gravity = Gravity.CENTER
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(Color.parseColor(fg))
                setPadding(dp(6), dp(8), dp(6), dp(8))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.parseColor(bg))
                    cornerRadius = dp(9).toFloat()
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    0,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { marginEnd = dp(4) }
                setOnClickListener {
                    dismissQuickMenu()
                    onClick()
                }
            }

        actions.addView(actionBtn("Snooze", "#FF2A3140", "#FFF2F7FF") { snoozeNow() })
        actions.addView(actionBtn("Settings", "#FF2A3140", "#FFF2F7FF") {
            val intent = Intent(service, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            service.startActivity(intent)
        })
        actions.addView(actionBtn("✕", "#FF4A2128", "#FFFFB0BA") { })
        container.addView(actions)
        return container
    }

    private fun showSnoozeTarget() {
        if (snoozeTargetView != null) return
        val wm = windowManager
            ?: (service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
            ?: return
        val size = dp(SNOOZE_TARGET_DP)
        val screenW = service.resources.displayMetrics.widthPixels
        val screenH = service.resources.displayMetrics.heightPixels
        snoozeCenterX = screenW / 2
        snoozeCenterY = screenH - dp(96) - size / 2
        for (overlayType in buildOverlayTypeOrder()) {
            val params = WindowManager.LayoutParams(
                size,
                size,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = snoozeCenterX - size / 2
                y = snoozeCenterY - size / 2
            }
            try {
                val view = SnoozeTargetView(service)
                wm.addView(view, params)
                snoozeTargetView = view
                return
            } catch (t: Throwable) {
                Log.w(TAG, "snooze target addView failed for type=$overlayType", t)
            }
        }
    }

    private fun onBubbleDragMove(x: Int, y: Int) {
        anchorX = x
        anchorY = y
        snoozeTargetView?.setActive(isOverSnooze(x, y))
    }

    private fun onBubbleDragEnd(x: Int, y: Int) {
        val over = isOverSnooze(x, y)
        hideSnoozeTarget()
        if (over) {
            snoozeNow()
        } else {
            val screenW = service.resources.displayMetrics.widthPixels
            val screenH = service.resources.displayMetrics.heightPixels
            anchorX = x.coerceIn(0, (screenW - bubbleSizePx).coerceAtLeast(0))
            anchorY = y.coerceIn(0, (screenH - bubbleSizePx).coerceAtLeast(0))
            bubbleView?.configureGeometry(bubbleSizePx, isRightAnchored = isRightAnchored())
            saveBubblePosition(anchorX, anchorY)
        }
    }

    private fun isOverSnooze(bubbleX: Int, bubbleY: Int): Boolean {
        if (snoozeTargetView == null) return false
        val bs = bubbleSizePx.takeIf { it > 0 } ?: dp(BUBBLE_SIZE_DP)
        val bcx = bubbleX + bs / 2
        val bcy = bubbleY + bs / 2
        val dx = (bcx - snoozeCenterX).toDouble()
        val dy = (bcy - snoozeCenterY).toDouble()
        val dist = sqrt(dx * dx + dy * dy)
        return dist < dp(SNOOZE_TARGET_DP) / 2.0 + bs / 2.0 + dp(12)
    }

    private fun hideSnoozeTarget() {
        val v = snoozeTargetView ?: return
        try {
            (windowManager ?: service.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                .removeView(v)
        } catch (t: Throwable) {
            Log.w(TAG, "snooze target removeView failed", t)
        }
        snoozeTargetView = null
    }

    private fun snoozeNow() {
        val minutes = SwaralipiConfig.snoozeMinutes(service)
        val untilSecs = System.currentTimeMillis() / 1000 + minutes * 60L
        SwaralipiConfig.setSnoozedUntil(service, untilSecs)
        showToast("Swaralipi snoozed for ${snoozeLabel(minutes)}")
        hide()
        onSnoozedCallback()
    }

    private fun snoozeLabel(min: Int): String = when {
        min < 60 -> "${min}m"
        min % 60 == 0 -> "${min / 60}h"
        else -> "${min / 60}h ${min % 60}m"
    }

    private fun saveBubblePosition(x: Int, y: Int) {
        service.getSharedPreferences(BUBBLE_PREFS, Context.MODE_PRIVATE).edit().apply {
            putInt(BUBBLE_X, x)
            putInt(BUBBLE_Y, y)
            apply()
        }
    }

    private fun loadBubblePosition(sizePx: Int): Pair<Int, Int>? {
        val prefs = service.getSharedPreferences(BUBBLE_PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(BUBBLE_X)) return null
        val x = prefs.getInt(BUBBLE_X, 0)
        val y = prefs.getInt(BUBBLE_Y, 0)
        val screenW = service.resources.displayMetrics.widthPixels
        val screenH = service.resources.displayMetrics.heightPixels
        if (x < 0 || y < 0 || x + sizePx > screenW || y + sizePx > screenH) {
            prefs.edit().remove(BUBBLE_X).remove(BUBBLE_Y).apply()
            return null
        }
        return x to y
    }

    private fun showToast(msg: String) {
        uiHandler.post {
            Toast.makeText(service, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun dp(value: Int): Int =
        (value * service.resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "SwaralipiOverlay"
        private const val BUBBLE_PREFS = "swaralipi_bubble"
        private const val BUBBLE_X = "x"
        private const val BUBBLE_Y = "y"
        private const val BUBBLE_SIZE_DP = 56
        private const val SNOOZE_TARGET_DP = 68
    }
}

private data class BubbleCallbacks(
    val onTap: () -> Unit,
    val onCancel: () -> Unit,
    val onLongPressDown: () -> Unit,
    val onLongPressUp: () -> Unit,
    val onDragStart: () -> Unit,
    val onDragMove: (x: Int, y: Int) -> Unit,
    val onDragEnd: (x: Int, y: Int) -> Unit,
)

private class BubbleView(context: Context, private val cb: BubbleCallbacks) : View(context) {
    private val density = context.resources.displayMetrics.density
    private fun dpf(v: Float): Float = v * density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_DARK_SURFACE
        style = Paint.Style.FILL
        setShadowLayer(dpf(4f), 0f, dpf(2f), Color.argb(135, 0, 0, 0))
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(2.2f)
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(2.6f)
        strokeCap = Paint.Cap.ROUND
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val timerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6F4FF")
        textSize = dpf(10f)
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dpf(12f)
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val cancelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF3B2630")
        style = Paint.Style.FILL
    }
    private val cancelStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFF9BA6")
        style = Paint.Style.STROKE
        strokeWidth = dpf(1.9f)
        strokeCap = Paint.Cap.ROUND
    }
    private val birdBitmap: Bitmap? = try {
        BitmapFactory.decodeResource(context.resources, R.drawable.swaralipi_logo)
    } catch (t: Throwable) {
        Log.w(TAG, "bird bitmap decode failed", t)
        null
    }
    private val birdPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val pillRect = RectF()
    private val birdDst = RectF()
    private val arcRect = RectF()
    private val cancelRect = RectF()
    private val wavePath = Path()

    private var phase = OverlayPhase.IDLE
    private var statusMessage: String = ""
    private var elapsedSecs: Long = 0L
    private var amplitude = 0f
    private var animPhase = 0f
    private var animator: ValueAnimator? = null
    private var bubbleSizePx = dpf(54f).toInt()
    private var rightAnchored = false

    private var params: WindowManager.LayoutParams? = null
    private var wm: WindowManager? = null
    private var dragInitialX = 0
    private var dragInitialY = 0
    private var dragInitialTouchX = 0f
    private var dragInitialTouchY = 0f
    private var dragging = false
    private var inLongPress = false

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (!inLongPress) {
                if (phase == OverlayPhase.RECORDING && cancelRect.contains(e.x, e.y)) {
                    cb.onCancel()
                } else {
                    cb.onTap()
                }
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (phase == OverlayPhase.IDLE) {
                inLongPress = true
                cb.onLongPressDown()
            }
        }
    })

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun bind(p: WindowManager.LayoutParams, w: WindowManager) {
        params = p
        wm = w
    }

    fun configureGeometry(sizePx: Int, isRightAnchored: Boolean) {
        bubbleSizePx = sizePx
        rightAnchored = isRightAnchored
        invalidate()
    }

    fun setPhaseState(newPhase: OverlayPhase, message: String?, secs: Long) {
        post {
            phase = newPhase
            statusMessage = message ?: when (newPhase) {
                OverlayPhase.TRANSCRIBING -> "Transcribing…"
                OverlayPhase.POLISHING -> "Polishing…"
                OverlayPhase.DONE -> "Done ✓"
                OverlayPhase.ERROR -> "Error"
                else -> ""
            }
            if (newPhase == OverlayPhase.RECORDING) {
                elapsedSecs = secs
            } else if (newPhase == OverlayPhase.IDLE) {
                amplitude = 0f
                elapsedSecs = 0L
            }
            updateAnimator()
            invalidate()
        }
    }

    fun setAmplitude(amp: Float) {
        post {
            val target = amp.coerceIn(0f, 1f)
            // Fast rise, gentle fall so loudness reacts crisply without jitter
            amplitude = if (target > amplitude) {
                amplitude + (target - amplitude) * 0.65f
            } else {
                amplitude + (target - amplitude) * 0.35f
            }
            if (phase == OverlayPhase.RECORDING) invalidate()
        }
    }

    fun setElapsedSecs(secs: Long) {
        post {
            if (elapsedSecs != secs) {
                elapsedSecs = secs
                if (phase == OverlayPhase.RECORDING) invalidate()
            }
        }
    }

    private fun updateAnimator() {
        animator?.cancel()
        animator = null
        if (phase != OverlayPhase.IDLE && phase != OverlayPhase.DONE && phase != OverlayPhase.ERROR) {
            animator = ValueAnimator.ofFloat(0f, (2.0 * Math.PI).toFloat()).apply {
                duration = if (phase == OverlayPhase.RECORDING) 900L else 1100L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    animPhase = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val pad = dpf(4f)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= pad * 2 || h <= pad * 2) return

        pillRect.set(pad, pad, w - pad, h - pad)
        val corner = pillRect.height() / 2f
        val cy = pillRect.centerY()

        // Background fill
        bgPaint.color = when (phase) {
            OverlayPhase.DONE -> COLOR_DONE_BG
            OverlayPhase.ERROR -> COLOR_ERROR_BG
            OverlayPhase.RECORDING -> COLOR_RECORDING_BG
            OverlayPhase.TRANSCRIBING -> COLOR_DARK_SURFACE
            OverlayPhase.POLISHING -> Color.parseColor("#1D212B")
            OverlayPhase.IDLE -> COLOR_DARK_SURFACE
        }
        canvas.drawRoundRect(pillRect, corner, corner, bgPaint)

        // Outer border: Swaralipi logo gradient colors!
        borderPaint.shader = when (phase) {
            OverlayPhase.DONE -> null
            OverlayPhase.ERROR -> null
            else -> LinearGradient(
                pillRect.left, pillRect.top, pillRect.right, pillRect.bottom,
                LOGO_GRADIENT_COLORS,
                null,
                Shader.TileMode.CLAMP,
            )
        }
        if (phase == OverlayPhase.DONE) borderPaint.color = COLOR_AQUA
        if (phase == OverlayPhase.ERROR) borderPaint.color = COLOR_ERROR_RING
        borderPaint.strokeWidth = dpf(if (phase == OverlayPhase.IDLE) 2.5f else 2.0f)
        canvas.drawRoundRect(pillRect, corner, corner, borderPaint)
        borderPaint.shader = null

        val expanded = w > bubbleSizePx * 1.25f
        val logoCenterX = if (!expanded) {
            pillRect.centerX()
        } else if (rightAnchored) {
            pillRect.right - corner
        } else {
            pillRect.left + corner
        }

        // Draw Swaralipi logo icon
        val bmp = birdBitmap
        if (bmp != null && bmp.width > 0 && bmp.height > 0) {
            val maxSide = pillRect.height() * 0.60f
            val scale = maxSide / maxOf(bmp.width, bmp.height)
            val hw = bmp.width * scale / 2f
            val hh = bmp.height * scale / 2f
            birdDst.set(logoCenterX - hw, cy - hh, logoCenterX + hw, cy + hh)
            canvas.drawBitmap(bmp, null, birdDst, birdPaint)
        }

        // Processing spinning arc around logo
        if (phase == OverlayPhase.TRANSCRIBING || phase == OverlayPhase.POLISHING) {
            val r = pillRect.height() * 0.40f
            arcRect.set(logoCenterX - r, cy - r, logoCenterX + r, cy + r)
            arcPaint.color = if (phase == OverlayPhase.POLISHING) COLOR_ORANGE else COLOR_CYAN
            val deg = (animPhase / (2f * Math.PI.toFloat())) * 360f
            canvas.drawArc(arcRect, deg, 115f, false, arcPaint)
        }

        cancelRect.setEmpty()
        if (!expanded) return

        // Expanded content area (inward from edge-pinned logo!)
        val innerPad = dpf(6f)
        val contentLeft = if (rightAnchored) pillRect.left + innerPad else logoCenterX + corner * 0.72f
        val contentRight = if (rightAnchored) logoCenterX - corner * 0.72f else pillRect.right - innerPad
        if (contentRight <= contentLeft + dpf(24f)) return

        when (phase) {
            OverlayPhase.RECORDING -> {
                val cancelBtnSize = dpf(28f)
                val cancelCx = if (rightAnchored) {
                    contentLeft + cancelBtnSize / 2f
                } else {
                    contentRight - cancelBtnSize / 2f
                }
                cancelRect.set(
                    cancelCx - cancelBtnSize / 2f - dpf(4f),
                    cy - cancelBtnSize / 2f - dpf(4f),
                    cancelCx + cancelBtnSize / 2f + dpf(4f),
                    cy + cancelBtnSize / 2f + dpf(4f),
                )
                canvas.drawCircle(cancelCx, cy, cancelBtnSize / 2f, cancelBgPaint)
                val xr = dpf(5f)
                canvas.drawLine(cancelCx - xr, cy - xr, cancelCx + xr, cy + xr, cancelStrokePaint)
                canvas.drawLine(cancelCx + xr, cy - xr, cancelCx - xr, cy + xr, cancelStrokePaint)

                // Timer text beside cancel button
                val mins = elapsedSecs / 60L
                val secs = elapsedSecs % 60L
                val timerText = String.format("%02d:%02d", mins, secs)
                val timerWidth = dpf(34f)
                val timerCx = if (rightAnchored) {
                    cancelCx + cancelBtnSize / 2f + timerWidth / 2f + dpf(2f)
                } else {
                    cancelCx - cancelBtnSize / 2f - timerWidth / 2f - dpf(2f)
                }
                val fm = timerPaint.fontMetrics
                canvas.drawText(timerText, timerCx, cy - (fm.ascent + fm.descent) / 2f, timerPaint)

                // Smooth thin audio-reactive wave (flat on silence, louder = taller!)
                val waveLeft = if (rightAnchored) timerCx + timerWidth / 2f + dpf(4f) else contentLeft + dpf(2f)
                val waveRight = if (rightAnchored) contentRight - dpf(2f) else timerCx - timerWidth / 2f - dpf(4f)
                val waveW = waveRight - waveLeft
                if (waveW > dpf(16f)) {
                    val perceptual = if (amplitude < 0.02f) 0f else amplitude.toDouble().pow(0.58).toFloat()
                    val maxAmp = (pillRect.height() * 0.31f)
                    val ampPx = (perceptual * maxAmp).coerceIn(0f, maxAmp)
                    val waveColors = intArrayOf(COLOR_ORANGE, COLOR_CYAN, COLOR_AQUA)
                    val freqs = floatArrayOf(7.2f, 5.4f, 9.0f)
                    val speeds = floatArrayOf(1.0f, -1.25f, 1.45f)
                    val scales = floatArrayOf(1.0f, 0.72f, 0.52f)
                    val widths = floatArrayOf(dpf(2.0f), dpf(1.6f), dpf(1.3f))
                    val steps = 28

                    for (layer in 0..2) {
                        wavePath.reset()
                        for (i in 0..steps) {
                            val t = i.toFloat() / steps.toFloat()
                            val x = waveLeft + t * waveW
                            val env = sin(t * Math.PI).toFloat()
                            val y = cy + sin(t * freqs[layer] + animPhase * speeds[layer] + layer * 0.9f).toFloat() *
                                ampPx * scales[layer] * env
                            if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                        }
                        wavePaint.strokeWidth = widths[layer]
                        wavePaint.color = waveColors[layer]
                        wavePaint.alpha = if (perceptual < 0.01f) 135 else (200 + layer * 15).coerceAtMost(255)
                        canvas.drawPath(wavePath, wavePaint)
                    }
                }
            }
            OverlayPhase.TRANSCRIBING,
            OverlayPhase.POLISHING,
            OverlayPhase.DONE,
            OverlayPhase.ERROR,
            -> {
                val textCx = (contentLeft + contentRight) / 2f
                statusPaint.color = when (phase) {
                    OverlayPhase.DONE -> COLOR_AQUA
                    OverlayPhase.ERROR -> Color.parseColor("#FFFFA6B0")
                    OverlayPhase.POLISHING -> Color.parseColor("#FFFFB088")
                    else -> Color.parseColor("#FFE4F7FF")
                }
                val fm = statusPaint.fontMetrics
                canvas.drawText(
                    statusMessage.take(20),
                    textCx,
                    cy - (fm.ascent + fm.descent) / 2f,
                    statusPaint,
                )
            }
            OverlayPhase.IDLE -> {}
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val p = params ?: return super.onTouchEvent(event)
        val w = wm ?: return super.onTouchEvent(event)

        if (phase != OverlayPhase.IDLE) {
            gestures.onTouchEvent(event)
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragInitialX = p.x
                dragInitialY = p.y
                dragInitialTouchX = event.rawX
                dragInitialTouchY = event.rawY
                dragging = false
                inLongPress = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - dragInitialTouchX
                val dy = event.rawY - dragInitialTouchY
                if (!dragging && (abs(dx) > TOUCH_SLOP_PX || abs(dy) > TOUCH_SLOP_PX)) {
                    dragging = true
                    cb.onDragStart()
                }
                if (dragging) {
                    p.x = dragInitialX + dx.toInt()
                    p.y = dragInitialY + dy.toInt()
                    try {
                        w.updateViewLayout(this, p)
                    } catch (t: Throwable) {
                        Log.w(TAG, "updateViewLayout failed", t)
                    }
                    cb.onDragMove(p.x, p.y)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (inLongPress) {
                    cb.onLongPressUp()
                    inLongPress = false
                }
                if (dragging) {
                    cb.onDragEnd(p.x, p.y)
                    dragging = false
                }
            }
        }
        gestures.onTouchEvent(event)
        return true
    }

    companion object {
        private const val TAG = "SwaralipiBubble"
        private const val TOUCH_SLOP_PX = 12
        private val COLOR_DARK_SURFACE = Color.parseColor("#FF121622")
        private val COLOR_RECORDING_BG = Color.parseColor("#FF101826")
        private val COLOR_DONE_BG = Color.parseColor("#FF0F2B2E")
        private val COLOR_ERROR_BG = Color.parseColor("#FF331820")
        private val COLOR_ERROR_RING = Color.parseColor("#FFFF6B7A")
        private val COLOR_ORANGE = Color.parseColor("#FFEB8552")
        private val COLOR_CYAN = Color.parseColor("#FF00D4FF")
        private val COLOR_AQUA = Color.parseColor("#FF00F0DC")
        private val LOGO_GRADIENT_COLORS = intArrayOf(
            Color.parseColor("#FF002D72"), // Deep Royal Navy from swaralipi_logo.png
            Color.parseColor("#FF0099FF"), // Ocean Blue from logo
            Color.parseColor("#FF00E0FF"), // Sky Cyan from logo
            Color.parseColor("#FF00F0E0"), // Bright Aqua Mint from logo
            Color.parseColor("#FF0047A0"), // Deep Blue loop
        )
    }
}

private class SnoozeTargetView(context: Context) : View(context) {
    private var active = false
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        setShadowLayer(12f, 0f, 4f, Color.argb(120, 0, 0, 0))
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val moonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun setActive(a: Boolean) {
        if (a == active) return
        active = a
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = (width / 2f - 10f) * (if (active) 1f else 0.86f)

        bgPaint.color = if (active) COLOR_ACTIVE else COLOR_IDLE
        canvas.drawCircle(cx, cy, r, bgPaint)
        ringPaint.color = if (active) Color.WHITE else COLOR_ACTIVE
        ringPaint.strokeWidth = if (active) 4f else 3f
        canvas.drawCircle(cx, cy, r, ringPaint)

        moonPaint.color = if (active) COLOR_ON_ACTIVE else COLOR_ACTIVE
        val mr = r * 0.42f
        val moon = Path().apply {
            addCircle(cx, cy, mr, Path.Direction.CW)
        }
        val cut = Path().apply {
            addCircle(cx + mr * 0.55f, cy - mr * 0.35f, mr * 0.95f, Path.Direction.CW)
        }
        moon.op(cut, Path.Op.DIFFERENCE)
        canvas.drawPath(moon, moonPaint)
    }

    companion object {
        private val COLOR_IDLE = Color.parseColor("#22262B")
        private val COLOR_ACTIVE = Color.parseColor("#00E0FF")
        private val COLOR_ON_ACTIVE = Color.parseColor("#0A1716")
    }
}

private fun Int.dp(context: Context): Int =
    (this * context.resources.displayMetrics.density).toInt()
