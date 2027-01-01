// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

package com.swaralipi.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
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
import android.widget.Toast

/**
 * Owns the floating bubble overlay window (`BubbleView`, `SnoozeTargetView`, and Quick Menu).
 * Bound directly to [SwaralipiAccessibilityService] so it draws via `TYPE_ACCESSIBILITY_OVERLAY`
 * whenever possible (requiring zero background Microphone FGS and bypassing Android 12–16
 * untrusted-touch occlusion blocks), falling back cleanly to `TYPE_APPLICATION_OVERLAY`.
 */
class FloatingBubbleOverlay(
    private val service: AccessibilityService,
    private val onTapAction: () -> Unit,
    private val onSnoozedCallback: () -> Unit,
) {
    private var windowManager: WindowManager? = null
    private var bubbleView: BubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var snoozeTargetView: SnoozeTargetView? = null
    private var snoozeCenterX = 0
    private var snoozeCenterY = 0
    private var quickMenuView: View? = null
    private val uiHandler = Handler(Looper.getMainLooper())

    fun isShowing(): Boolean = bubbleView != null

    fun show(): Boolean {
        if (bubbleView != null) return true
        val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        windowManager = wm

        val view = BubbleView(
            service,
            BubbleCallbacks(
                onTap = {
                    if (quickMenuView != null) {
                        dismissQuickMenu()
                    } else {
                        onTapAction()
                    }
                },
                onLongPressDown = { toggleQuickMenu() },
                onLongPressUp = {},
                onDragStart = ::showSnoozeTarget,
                onDragMove = ::onBubbleDragMove,
                onDragEnd = ::onBubbleDragEnd,
            ),
        )

        val sizePx = SwaralipiConfig.overlaySize(service).dp(service)
        view.alpha = SwaralipiConfig.overlayOpacity(service)
        val saved = loadBubblePosition(sizePx)
        val screenW = service.resources.displayMetrics.widthPixels
        val screenH = service.resources.displayMetrics.heightPixels

        val typesToTry = buildOverlayTypeOrder()
        for (overlayType in typesToTry) {
            val params = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (saved?.first ?: dp(24)).coerceIn(0, (screenW - sizePx).coerceAtLeast(0))
                y = (saved?.second ?: dp(140)).coerceIn(0, (screenH - sizePx).coerceAtLeast(0))
            }
            try {
                view.bind(params, wm)
                wm.addView(view, params)
                bubbleView = view
                bubbleParams = params
                Log.i(TAG, "show: addView succeeded type=$overlayType pos=(${params.x},${params.y})")
                return true
            } catch (t: Throwable) {
                Log.w(TAG, "show: addView failed for type=$overlayType", t)
            }
        }
        Log.e(TAG, "show: failed to add floating bubble for all overlay window types")
        return false
    }

    fun hide() {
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

    fun setRecording(active: Boolean) {
        bubbleView?.setRecording(active)
    }

    fun setProcessing(active: Boolean) {
        bubbleView?.setProcessing(active)
    }

    fun setDone(active: Boolean) {
        bubbleView?.setDone(active)
    }

    fun setAmplitude(amp: Float) {
        bubbleView?.setAmplitude(amp)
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
        val bp = bubbleParams ?: return
        val menu = buildQuickMenuView()
        val screenW = service.resources.displayMetrics.widthPixels
        val screenH = service.resources.displayMetrics.heightPixels
        val menuW = dp(228)
        val menuH = dp(270)
        val posX = if (bp.x > screenW / 2) {
            (bp.x - menuW + dp(48)).coerceAtLeast(dp(12))
        } else {
            bp.x.coerceIn(dp(12), (screenW - menuW - dp(12)).coerceAtLeast(dp(12)))
        }
        val posY = if (bp.y > screenH / 2) {
            (bp.y - menuH - dp(8)).coerceAtLeast(dp(24))
        } else {
            (bp.y + dp(62)).coerceAtMost((screenH - menuH - dp(24)).coerceAtLeast(dp(24)))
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
                setColor(Color.parseColor("#EE1D1D20"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#55D7835D"))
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
                    setColor(Color.parseColor("#FF29292D"))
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
                setTextColor(Color.parseColor("#FF9D9894"))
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
                setTextColor(Color.parseColor("#FFD7835D"))
            }
            row.addView(titleTv)
            row.addView(valTv)
            container.addView(row)
        }

        val modes = try { SwaralipiBridge.fetchContextModes() } catch (_: Throwable) { emptyList() }
        val activeModeId = SwaralipiConfig.activeContextModeId(service)
        val activeModeName = modes.find { it.id == activeModeId }?.name ?: "Default"
        addChipRow("Mode", activeModeName.take(16)) {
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
        addChipRow("Language", curLangLabel) {
            val idx = langs.indexOfFirst { it.first == curLang }
            val next = langs[(idx + 1) % langs.size]
            SwaralipiConfig.setLanguage(service, next.first)
            showToast("Language: ${next.second}")
        }

        val engines = listOf("tinyasr" to "Offline", "tinyasr_hybrid" to "Hybrid", "cloud" to "Cloud")
        val curEngine = SwaralipiConfig.sttProvider(service)
        val curEngineLabel = engines.find { it.first == curEngine }?.second ?: curEngine
        addChipRow("Engine", curEngineLabel) {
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

        actions.addView(actionBtn("Snooze", "#FF36363B", "#FFF7F3EE") { snoozeNow() })
        actions.addView(actionBtn("Settings", "#FF36363B", "#FFF7F3EE") {
            val intent = Intent(service, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            service.startActivity(intent)
        })
        actions.addView(actionBtn("✕", "#FF4D231C", "#FFFFB4A6") { })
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
        snoozeTargetView?.setActive(isOverSnooze(x, y))
    }

    private fun onBubbleDragEnd(x: Int, y: Int) {
        val over = isOverSnooze(x, y)
        hideSnoozeTarget()
        if (over) snoozeNow() else saveBubblePosition(x, y)
    }

    private fun isOverSnooze(bubbleX: Int, bubbleY: Int): Boolean {
        if (snoozeTargetView == null) return false
        val bs = bubbleParams?.width ?: dp(BUBBLE_SIZE_DP)
        val bcx = bubbleX + bs / 2
        val bcy = bubbleY + bs / 2
        val dx = (bcx - snoozeCenterX).toDouble()
        val dy = (bcy - snoozeCenterY).toDouble()
        val dist = kotlin.math.sqrt(dx * dx + dy * dy)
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
    val onLongPressDown: () -> Unit,
    val onLongPressUp: () -> Unit,
    val onDragStart: () -> Unit,
    val onDragMove: (x: Int, y: Int) -> Unit,
    val onDragEnd: (x: Int, y: Int) -> Unit,
)

private class BubbleView(context: Context, private val cb: BubbleCallbacks) : View(context) {
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_ESPRESSO
        style = Paint.Style.FILL
        setShadowLayer(12f, 0f, 4f, Color.argb(120, 0, 0, 0))
    }
    private val idleRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TERRACOTTA
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
    }
    private val birdBitmap: Bitmap? = try {
        BitmapFactory.decodeResource(context.resources, R.drawable.swaralipi_logo)
    } catch (t: Throwable) {
        Log.w(TAG, "bird bitmap decode failed", t)
        null
    }
    private val birdPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val birdDst = android.graphics.RectF()
    private val tileRect = android.graphics.RectF()
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_RECORDING
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TERRACOTTA
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }
    private var recording = false
    private var processing = false
    private var done = false
    private var amplitude = 0f
    private var pulse = 0f
    private var pulser: android.animation.ValueAnimator? = null

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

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
            if (!inLongPress) cb.onTap()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            inLongPress = true
            cb.onLongPressDown()
        }
    })

    fun bind(p: WindowManager.LayoutParams, w: WindowManager) {
        params = p
        wm = w
    }

    fun setRecording(active: Boolean) {
        post {
            recording = active
            if (active) { processing = false; done = false }
            updatePulser()
            invalidate()
        }
    }

    fun setProcessing(active: Boolean) {
        post {
            processing = active
            if (active) { recording = false; done = false }
            updatePulser()
            invalidate()
        }
    }

    fun setDone(active: Boolean) {
        post {
            done = active
            if (active) { recording = false; processing = false }
            updatePulser()
            invalidate()
        }
    }

    fun setAmplitude(amp: Float) {
        post {
            amplitude = amp.coerceIn(0f, 1f)
            if (recording) invalidate()
        }
    }

    private fun updatePulser() {
        pulser?.cancel(); pulser = null
        if (recording || processing) {
            pulser = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (recording) 950 else 1100
                repeatCount = android.animation.ValueAnimator.INFINITE
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { pulse = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val pad = 9f
        tileRect.set(pad, pad, width - pad, height - pad)
        val cx = tileRect.centerX()
        val cy = tileRect.centerY()
        val radius = tileRect.width() / 2f

        tilePaint.color = when {
            done -> COLOR_DONE_BG
            recording -> COLOR_RECORDING_BG
            processing -> COLOR_PROCESSING_BG
            else -> COLOR_ESPRESSO
        }
        canvas.drawCircle(cx, cy, radius, tilePaint)

        when {
            done -> {
                idleRingPaint.color = COLOR_DONE_RING
                canvas.drawCircle(cx, cy, radius, idleRingPaint)
            }
            !recording && !processing -> {
                idleRingPaint.color = COLOR_TERRACOTTA
                canvas.drawCircle(cx, cy, radius, idleRingPaint)
            }
        }

        val bmp = birdBitmap
        if (bmp != null && bmp.width > 0 && bmp.height > 0) {
            val maxSide = tileRect.width() * BIRD_TILE_FRACTION
            val scale = maxSide / maxOf(bmp.width, bmp.height)
            val hw = bmp.width * scale / 2f
            val hh = bmp.height * scale / 2f
            birdDst.set(cx - hw, cy - hh, cx + hw, cy + hh)
            canvas.drawBitmap(bmp, null, birdDst, birdPaint)
        }

        if (recording) {
            val grow = pulse * 4f + amplitude * 6f
            pulsePaint.color = COLOR_RECORDING
            pulsePaint.alpha = (110 + (1f - pulse) * 145).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, radius + grow * 0.65f, pulsePaint)
        } else if (processing) {
            val rr = android.graphics.RectF(
                tileRect.left - 3f, tileRect.top - 3f,
                tileRect.right + 3f, tileRect.bottom + 3f,
            )
            canvas.drawArc(rr, pulse * 360f, 110f, false, arcPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val p = params ?: return super.onTouchEvent(event)
        val w = wm ?: return super.onTouchEvent(event)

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
                if (!dragging && (kotlin.math.abs(dx) > TOUCH_SLOP_PX || kotlin.math.abs(dy) > TOUCH_SLOP_PX)) {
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
        private const val BIRD_TILE_FRACTION = 0.56f
        private val COLOR_ESPRESSO = Color.parseColor("#1D1D20")
        private val COLOR_TERRACOTTA = Color.parseColor("#D7835D")
        private val COLOR_RECORDING = Color.parseColor("#D7835D")
        private val COLOR_RECORDING_BG = Color.parseColor("#4D231C")
        private val COLOR_PROCESSING_BG = Color.parseColor("#3B2E29")
        private val COLOR_DONE_BG = Color.parseColor("#1D3B38")
        private val COLOR_DONE_RING = Color.parseColor("#5EC8C0")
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
        val moon = android.graphics.Path().apply {
            addCircle(cx, cy, mr, android.graphics.Path.Direction.CW)
        }
        val cut = android.graphics.Path().apply {
            addCircle(cx + mr * 0.55f, cy - mr * 0.35f, mr * 0.95f, android.graphics.Path.Direction.CW)
        }
        moon.op(cut, android.graphics.Path.Op.DIFFERENCE)
        canvas.drawPath(moon, moonPaint)
    }

    companion object {
        private val COLOR_IDLE = Color.parseColor("#22262B")
        private val COLOR_ACTIVE = Color.parseColor("#5EC8C0")
        private val COLOR_ON_ACTIVE = Color.parseColor("#0A1716")
    }
}

private fun Int.dp(context: Context): Int =
    (this * context.resources.displayMetrics.density).toInt()
