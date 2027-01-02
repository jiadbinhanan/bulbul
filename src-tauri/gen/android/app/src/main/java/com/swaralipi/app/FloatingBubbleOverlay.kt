// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

package com.swaralipi.app

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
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
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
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
    private var hidingBubble = false
    private var snoozeTargetView: SnoozeTargetView? = null
    private var snoozeRemoving = false
    private var snoozeCenterX = 0
    private var snoozeCenterY = 0
    private var quickMenuView: View? = null
    private var quickMenuRemoving = false
    private var anchorX = 0
    private var anchorY = 0
    private var bubbleSizePx = 0
    private var currentPhase = OverlayPhase.IDLE
    private var widthAnimator: ValueAnimator? = null
    private val uiHandler = Handler(Looper.getMainLooper())

    fun isShowing(): Boolean = bubbleView != null && !hidingBubble
    fun isQuickMenuOpen(): Boolean = quickMenuView != null && !quickMenuRemoving

    fun show(): Boolean {
        val existing = bubbleView
        if (existing != null) {
            // Interrupt any in-flight hide exit animation cleanly.
            if (hidingBubble) {
                hidingBubble = false
                existing.animate().cancel()
                val targetAlpha = SwaralipiConfig.overlayOpacity(service)
                if (KeyboardMotion.reduceMotionEnabled(service)) {
                    existing.alpha = targetAlpha
                    existing.scaleX = 1f
                    existing.scaleY = 1f
                } else {
                    existing.animate()
                        .alpha(targetAlpha)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(KeyboardMotion.PILL_ENTER_MS.toLong())
                        .setInterpolator(KeyboardMotion.VIEW_EASE_ENTER)
                        .start()
                }
            }
            return true
        }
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
                    if (quickMenuView != null && !quickMenuRemoving) {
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
        val targetAlpha = SwaralipiConfig.overlayOpacity(service)
        val reduceMotion = KeyboardMotion.reduceMotionEnabled(service)
        view.alpha = if (reduceMotion) targetAlpha else 0f
        view.scaleX = if (reduceMotion) 1f else 0.85f
        view.scaleY = if (reduceMotion) 1f else 0.85f
        view.configureGeometry(bubbleSizePx, isRightAnchored = isRightAnchored())
        view.setPinnedVisualWidth(bubbleSizePx.toFloat(), isRightAnchored = isRightAnchored())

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
                hidingBubble = false
                if (!reduceMotion) {
                    view.animate()
                        .alpha(targetAlpha)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(KeyboardMotion.PILL_ENTER_MS.toLong())
                        .setInterpolator(KeyboardMotion.VIEW_EASE_ENTER)
                        .start()
                }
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
        if (hidingBubble) return
        if (KeyboardMotion.reduceMotionEnabled(service)) {
            hideImmediate()
            return
        }
        hidingBubble = true
        v.animate().cancel()
        var removed = false
        val finishRemove = {
            if (!removed && hidingBubble && bubbleView === v) {
                removed = true
                hidingBubble = false
                try {
                    windowManager?.removeView(v)
                } catch (t: Throwable) {
                    Log.w(TAG, "removeView failed", t)
                }
                bubbleView = null
                bubbleParams = null
            }
        }
        v.animate()
            .alpha(0f)
            .scaleX(0.85f)
            .scaleY(0.85f)
            .setDuration(KeyboardMotion.PILL_EXIT_MS.toLong())
            .setInterpolator(KeyboardMotion.VIEW_EASE_EXIT)
            .withEndAction { finishRemove() }
            .start()
    }

    /** Immediate teardown without exit animation (service destroy / reduced motion). */
    fun hideImmediate() {
        widthAnimator?.cancel()
        widthAnimator = null
        currentPhase = OverlayPhase.IDLE
        hidingBubble = false
        dismissQuickMenuImmediate()
        hideSnoozeTargetImmediate()
        val v = bubbleView ?: return
        v.animate().cancel()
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
            OverlayPhase.RECORDING -> dp(RECORDING_PILL_DP)
            OverlayPhase.TRANSCRIBING,
            OverlayPhase.POLISHING,
            OverlayPhase.DONE,
            OverlayPhase.ERROR,
            -> dp(STATUS_PILL_DP)
        }
        animateOverlayWidth(targetW, rightEdge)
    }

    fun setAmplitude(amp: Float) {
        bubbleView?.setAmplitude(amp)
    }

    fun setElapsedSecs(secs: Long) {
        bubbleView?.setElapsedSecs(secs)
    }

    /** Applies latest opacity & size settings live to an already-visible bubble. */
    fun applyAppearance() {
        val v = bubbleView ?: return
        if (hidingBubble) return
        val newOpacity = SwaralipiConfig.overlayOpacity(service)
        if (abs(v.alpha - newOpacity) > 0.005f) {
            v.alpha = newOpacity
        }
        val newSizePx = SwaralipiConfig.overlaySize(service).dp(service)
        if (newSizePx != bubbleSizePx && currentPhase == OverlayPhase.IDLE) {
            val screenW = service.resources.displayMetrics.widthPixels
            val screenH = service.resources.displayMetrics.heightPixels
            bubbleSizePx = newSizePx
            anchorX = anchorX.coerceIn(0, (screenW - bubbleSizePx).coerceAtLeast(0))
            anchorY = anchorY.coerceIn(0, (screenH - bubbleSizePx).coerceAtLeast(0))
            val rightEdge = isRightAnchored()
            v.configureGeometry(bubbleSizePx, isRightAnchored = rightEdge)
            v.setPinnedVisualWidth(bubbleSizePx.toFloat(), isRightAnchored = rightEdge)
            val p = bubbleParams
            val wm = windowManager
            if (p != null && wm != null) {
                p.width = bubbleSizePx
                p.height = bubbleSizePx
                p.x = anchorX
                p.y = anchorY
                try {
                    wm.updateViewLayout(v, p)
                } catch (t: Throwable) {
                    Log.w(TAG, "applyAppearance updateViewLayout failed", t)
                }
            }
            v.invalidate()
        }
    }

    private fun isRightAnchored(): Boolean {
        val screenW = service.resources.displayMetrics.widthPixels
        return (anchorX + bubbleSizePx / 2) > (screenW / 2)
    }

    /**
     * Animates pill expansion/collapse purely inside `BubbleView` (GPU Canvas draw)
     * with ZERO `wm.updateViewLayout()` calls inside the frame loop:
     * - Before expanding: resize WM container ONCE to `max(curWinW, targetW)`.
     * - During animation: ONLY update `visualWidthPx` pinned strictly to the anchor edge.
     * - After collapsing (`doOnEnd`): shrink WM container ONCE back to `targetW`
     *   so idle state leaves zero dead touch area over other apps.
     */
    private fun animateOverlayWidth(targetW: Int, rightAnchored: Boolean) {
        val wm = windowManager ?: return
        val v = bubbleView ?: return
        val p = bubbleParams ?: return
        widthAnimator?.cancel()
        widthAnimator = null

        val curWinW = if (p.width > 0) p.width else bubbleSizePx
        val startVisualW = v.currentVisualWidth().coerceAtLeast(bubbleSizePx.toFloat())
        val requiredWinW = maxOf(curWinW, targetW)

        // Resize WM container ONCE prior to animation only if we need more space.
        if (requiredWinW != curWinW) {
            v.setPinnedVisualWidth(startVisualW, rightAnchored)
            p.width = requiredWinW
            p.height = bubbleSizePx
            p.x = computeAnchoredX(requiredWinW, rightAnchored)
            p.y = anchorY
            try {
                wm.updateViewLayout(v, p)
            } catch (t: Throwable) {
                Log.w(TAG, "expand updateViewLayout failed", t)
            }
        }

        val shrinkWindowOnEnd = {
            if (bubbleView === v && bubbleParams === p && p.width != targetW) {
                p.width = targetW
                p.height = bubbleSizePx
                p.x = computeAnchoredX(targetW, rightAnchored)
                p.y = anchorY
                try {
                    wm.updateViewLayout(v, p)
                } catch (t: Throwable) {
                    Log.w(TAG, "collapse updateViewLayout failed", t)
                }
            }
            v.setPinnedVisualWidth(targetW.toFloat(), rightAnchored)
        }

        if (KeyboardMotion.reduceMotionEnabled(service) || abs(startVisualW - targetW.toFloat()) < 1f) {
            shrinkWindowOnEnd()
            return
        }

        val expanding = targetW.toFloat() > startVisualW
        var cancelled = false
        widthAnimator = ValueAnimator.ofFloat(startVisualW, targetW.toFloat()).apply {
            duration = if (expanding) {
                KeyboardMotion.PILL_ENTER_MS.toLong()
            } else {
                KeyboardMotion.PILL_EXIT_MS.toLong()
            }
            interpolator = if (expanding) {
                KeyboardMotion.VIEW_EASE_ENTER
            } else {
                KeyboardMotion.VIEW_EASE_EXIT
            }
            addUpdateListener { anim ->
                v.setPinnedVisualWidth(anim.animatedValue as Float, rightAnchored)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) {
                        shrinkWindowOnEnd()
                    }
                    if (widthAnimator === animation) {
                        widthAnimator = null
                    }
                }
            })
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
        if (quickMenuView != null && !quickMenuRemoving) {
            dismissQuickMenu()
            return
        }
        dismissQuickMenuImmediate()
        val wm = windowManager
            ?: (service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
            ?: return
        val menu = buildQuickMenuView()
        val screenW = service.resources.displayMetrics.widthPixels
        val screenH = service.resources.displayMetrics.heightPixels
        val menuW = dp(232)
        val menuH = dp(270)
        val alignRight = anchorX > screenW / 2
        val showAbove = anchorY > screenH / 2
        val posX = if (alignRight) {
            (anchorX - menuW + bubbleSizePx).coerceAtLeast(dp(12))
        } else {
            anchorX.coerceIn(dp(12), (screenW - menuW - dp(12)).coerceAtLeast(dp(12)))
        }
        val posY = if (showAbove) {
            (anchorY - menuH - dp(8)).coerceAtLeast(dp(24))
        } else {
            (anchorY + bubbleSizePx + dp(8)).coerceAtMost((screenH - menuH - dp(24)).coerceAtLeast(dp(24)))
        }

        val reduceMotion = KeyboardMotion.reduceMotionEnabled(service)
        menu.alpha = if (reduceMotion) 1f else 0f
        menu.scaleX = if (reduceMotion) 1f else 0.94f
        menu.scaleY = if (reduceMotion) 1f else 0.94f
        menu.pivotX = if (alignRight) menuW.toFloat() else 0f
        menu.pivotY = if (showAbove) menuH.toFloat() else 0f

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
                quickMenuRemoving = false
                if (!reduceMotion) {
                    menu.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(KeyboardMotion.POPUP_ENTER_MS.toLong())
                        .setInterpolator(KeyboardMotion.VIEW_EASE_ENTER)
                        .start()
                }
                return
            } catch (t: Throwable) {
                Log.w(TAG, "quick menu addView failed for type=$overlayType", t)
            }
        }
    }

    private fun dismissQuickMenu() {
        val v = quickMenuView ?: return
        if (quickMenuRemoving) return
        if (KeyboardMotion.reduceMotionEnabled(service)) {
            dismissQuickMenuImmediate()
            return
        }
        quickMenuRemoving = true
        v.animate().cancel()
        var removed = false
        v.animate()
            .alpha(0f)
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(KeyboardMotion.POPUP_EXIT_MS.toLong())
            .setInterpolator(KeyboardMotion.VIEW_EASE_EXIT)
            .withEndAction {
                if (!removed && quickMenuRemoving && quickMenuView === v) {
                    removed = true
                    quickMenuRemoving = false
                    try {
                        (windowManager ?: service.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                            .removeView(v)
                    } catch (_: Throwable) {}
                    quickMenuView = null
                }
            }
            .start()
    }

    private fun dismissQuickMenuImmediate() {
        val v = quickMenuView ?: return
        quickMenuRemoving = false
        v.animate().cancel()
        try {
            (windowManager ?: service.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                .removeView(v)
        } catch (_: Throwable) {}
        quickMenuView = null
    }

    private fun buildQuickMenuView(): View {
        val container = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(12)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5171A21"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#5500C8FF"))
            }
            elevation = dp(10).toFloat()
        }

        fun addChipRow(label: String, initialValue: String, onClick: () -> String) {
            val row = LinearLayout(service).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                lp.bottomMargin = dp(6)
                layoutParams = lp
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#FF232732"))
                    cornerRadius = dp(10).toFloat()
                }
            }
            val titleTv = TextView(service).apply {
                text = label
                textSize = 11f
                setTextColor(Color.parseColor("#FF9DA7B8"))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                )
            }
            val valTv = TextView(service).apply {
                text = initialValue
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#FF00D8FF"))
            }
            // Update chip value in-place so the menu never flickers/rebuilds.
            row.setOnClickListener {
                valTv.text = onClick()
            }
            row.addView(titleTv)
            row.addView(valTv)
            container.addView(row)
        }

        val modes = try { SwaralipiBridge.fetchContextModes() } catch (_: Throwable) { emptyList() }
        var activeModeId = SwaralipiConfig.activeContextModeId(service)
        val activeModeName = modes.find { it.id == activeModeId }?.name ?: "Default"
        addChipRow("Mode", "${activeModeName.take(15)} ▾") {
            if (modes.isNotEmpty()) {
                val idx = modes.indexOfFirst { it.id == activeModeId }
                val next = modes[(idx + 1) % modes.size]
                activeModeId = next.id
                SwaralipiConfig.setActiveContextModeId(service, next.id)
                showToast("Mode: ${next.name}")
                "${next.name.take(15)} ▾"
            } else {
                "${activeModeName.take(15)} ▾"
            }
        }

        val langs = listOf("bn-IN" to "বাংলা", "bn-IN-tech" to "Banglish Tech", "en" to "English", "auto" to "Auto")
        var curLang = SwaralipiConfig.language(service)
        val curLangLabel = langs.find { it.first == curLang }?.second ?: curLang
        addChipRow("Language", "$curLangLabel ▾") {
            val idx = langs.indexOfFirst { it.first == curLang }
            val next = langs[(idx + 1) % langs.size]
            curLang = next.first
            SwaralipiConfig.setLanguage(service, next.first)
            showToast("Language: ${next.second}")
            "${next.second} ▾"
        }

        val engines = listOf("tinyasr" to "Offline", "tinyasr_hybrid" to "Hybrid", "cloud" to "Cloud")
        var curEngine = SwaralipiConfig.sttProvider(service)
        val curEngineLabel = engines.find { it.first == curEngine }?.second ?: curEngine
        addChipRow("Engine", "$curEngineLabel ▾") {
            val idx = engines.indexOfFirst { it.first == curEngine }
            val next = engines[(idx + 1) % engines.size]
            curEngine = next.first
            SwaralipiConfig.setSttProvider(service, next.first)
            showToast("Engine: ${next.second}")
            "${next.second} ▾"
        }

        val actions = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2) }
        }
        fun actionBtn(text: String, bg: String, fg: String, onClick: () -> Unit): TextView =
            TextView(service).apply {
                this.text = text
                textSize = 11f
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(fg))
                setPadding(dp(6), dp(8), dp(6), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(bg))
                    cornerRadius = dp(9).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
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
        val existing = snoozeTargetView
        if (existing != null) {
            if (snoozeRemoving) {
                snoozeRemoving = false
                existing.animate().cancel()
                if (KeyboardMotion.reduceMotionEnabled(service)) {
                    existing.alpha = 1f
                    existing.scaleX = 1f
                    existing.scaleY = 1f
                } else {
                    existing.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(KeyboardMotion.POPUP_ENTER_MS.toLong())
                        .setInterpolator(KeyboardMotion.VIEW_EASE_ENTER)
                        .start()
                }
            }
            return
        }
        val wm = windowManager
            ?: (service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
            ?: return
        val size = dp(SNOOZE_TARGET_DP)
        val screenW = service.resources.displayMetrics.widthPixels
        val screenH = service.resources.displayMetrics.heightPixels
        snoozeCenterX = screenW / 2
        snoozeCenterY = screenH - dp(96) - size / 2
        val reduceMotion = KeyboardMotion.reduceMotionEnabled(service)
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
                val view = SnoozeTargetView(service).apply {
                    alpha = if (reduceMotion) 1f else 0f
                    scaleX = if (reduceMotion) 1f else 0.80f
                    scaleY = if (reduceMotion) 1f else 0.80f
                }
                wm.addView(view, params)
                snoozeTargetView = view
                snoozeRemoving = false
                if (!reduceMotion) {
                    view.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(KeyboardMotion.POPUP_ENTER_MS.toLong())
                        .setInterpolator(KeyboardMotion.VIEW_EASE_ENTER)
                        .start()
                }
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
        if (snoozeRemoving) return
        if (KeyboardMotion.reduceMotionEnabled(service)) {
            hideSnoozeTargetImmediate()
            return
        }
        snoozeRemoving = true
        v.animate().cancel()
        var removed = false
        v.animate()
            .alpha(0f)
            .scaleX(0.80f)
            .scaleY(0.80f)
            .setDuration(KeyboardMotion.POPUP_EXIT_MS.toLong())
            .setInterpolator(KeyboardMotion.VIEW_EASE_EXIT)
            .withEndAction {
                if (!removed && snoozeRemoving && snoozeTargetView === v) {
                    removed = true
                    snoozeRemoving = false
                    try {
                        (windowManager ?: service.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                            .removeView(v)
                    } catch (t: Throwable) {
                        Log.w(TAG, "snooze target removeView failed", t)
                    }
                    snoozeTargetView = null
                }
            }
            .start()
    }

    private fun hideSnoozeTargetImmediate() {
        val v = snoozeTargetView ?: return
        snoozeRemoving = false
        v.animate().cancel()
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
        private const val RECORDING_PILL_DP = 145
        private const val STATUS_PILL_DP = 136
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            setShadowLayer(dpf(3.5f), 0f, dpf(1.5f), Color.argb(125, 0, 0, 0))
        }
    }
    private val fallbackShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(48, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(1.25f)
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(2.2f)
        strokeCap = Paint.Cap.ROUND
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val timerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6F4FF")
        textSize = dpf(9.5f)
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dpf(10.5f)
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val cancelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF4A2128")
        style = Paint.Style.FILL
    }
    private val cancelRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66FF9BA6")
        style = Paint.Style.STROKE
        strokeWidth = dpf(1.0f)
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
    private val shadowRect = RectF()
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
    private var morphAnimator: ValueAnimator? = null
    private var cancelMorph = 0f
    private var bubbleSizePx = dpf(56f).toInt()
    private var visualWidthPx = dpf(56f)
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

    fun bind(p: WindowManager.LayoutParams, w: WindowManager) {
        params = p
        wm = w
    }

    fun configureGeometry(sizePx: Int, isRightAnchored: Boolean) {
        bubbleSizePx = sizePx
        rightAnchored = isRightAnchored
        if (visualWidthPx < sizePx.toFloat()) {
            visualWidthPx = sizePx.toFloat()
        }
        invalidate()
    }

    fun currentVisualWidth(): Float = visualWidthPx

    fun setPinnedVisualWidth(widthPx: Float, isRightAnchored: Boolean) {
        rightAnchored = isRightAnchored
        visualWidthPx = widthPx.coerceAtLeast(bubbleSizePx.toFloat())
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
            animateCancelMorph(if (newPhase == OverlayPhase.RECORDING) 1f else 0f)
            updateAnimator()
            invalidate()
        }
    }

    private fun animateCancelMorph(target: Float) {
        morphAnimator?.cancel()
        morphAnimator = null
        if (KeyboardMotion.reduceMotionEnabled(context) || abs(cancelMorph - target) < 0.01f) {
            cancelMorph = target
            invalidate()
            return
        }
        val toCancel = target > cancelMorph
        morphAnimator = ValueAnimator.ofFloat(cancelMorph, target).apply {
            duration = if (toCancel) 170L else 120L
            interpolator = if (toCancel) KeyboardMotion.VIEW_EASE_ENTER else KeyboardMotion.VIEW_EASE_EXIT
            addUpdateListener { anim ->
                cancelMorph = anim.animatedValue as Float
                invalidate()
            }
            start()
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

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        morphAnimator?.cancel()
        morphAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val pad = dpf(3.5f)
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (viewW <= pad * 2 || viewH <= pad * 2) return

        // Pin pill strictly to the anchor edge so expansion/collapse ONLY moves inward.
        val drawW = visualWidthPx.coerceIn(bubbleSizePx.toFloat(), viewW)
        val leftEdge = if (rightAnchored) viewW - drawW else 0f
        val rightEdge = if (rightAnchored) viewW else drawW
        pillRect.set(leftEdge + pad, pad, rightEdge - pad, viewH - pad)
        val corner = pillRect.height() / 2f
        val cy = pillRect.centerY()

        // Lightweight fallback drop shadow for API < 28 (zero software layer!)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            shadowRect.set(pillRect.left, pillRect.top + dpf(1.5f), pillRect.right, pillRect.bottom + dpf(1.5f))
            canvas.drawRoundRect(shadowRect, corner, corner, fallbackShadowPaint)
        }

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

        // Outer border: Swaralipi logo gradient, 50% thinner (1.25dp idle / 1.0dp expanded)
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
        borderPaint.strokeWidth = dpf(if (phase == OverlayPhase.IDLE) 1.25f else 1.0f)
        canvas.drawRoundRect(pillRect, corner, corner, borderPaint)
        borderPaint.shader = null

        val expandedFraction = ((drawW - bubbleSizePx) / (bubbleSizePx * 0.45f)).coerceIn(0f, 1f)
        val anchoredIconX = if (rightAnchored) pillRect.right - corner else pillRect.left + corner
        val logoCenterX = pillRect.centerX() + (anchoredIconX - pillRect.centerX()) * expandedFraction

        // 1. Swaralipi logo (cross-fades & scales down smoothly when morphing to Cancel X)
        val bmp = birdBitmap
        if (bmp != null && bmp.width > 0 && bmp.height > 0 && cancelMorph < 0.99f) {
            val logoFade = (1f - cancelMorph).coerceIn(0f, 1f)
            val logoSizeFactor = 1f - cancelMorph * 0.45f
            val maxSide = pillRect.height() * 0.60f * logoSizeFactor
            val scale = maxSide / maxOf(bmp.width, bmp.height)
            val hw = bmp.width * scale / 2f
            val hh = bmp.height * scale / 2f
            birdPaint.alpha = (logoFade * 255f).toInt().coerceIn(0, 255)
            birdDst.set(logoCenterX - hw, cy - hh, logoCenterX + hw, cy + hh)
            canvas.drawBitmap(bmp, null, birdDst, birdPaint)
            birdPaint.alpha = 255
        }

        // 2. Morphed Cancel '✕' button inside the SAME pinned logo slot during RECORDING
        if (cancelMorph > 0.01f) {
            val badgeR = pillRect.height() * 0.34f * (0.7f + 0.3f * cancelMorph)
            cancelBgPaint.alpha = (cancelMorph * 235f).toInt().coerceIn(0, 255)
            cancelRingPaint.alpha = (cancelMorph * 130f).toInt().coerceIn(0, 255)
            canvas.drawCircle(logoCenterX, cy, badgeR, cancelBgPaint)
            canvas.drawCircle(logoCenterX, cy, badgeR, cancelRingPaint)

            canvas.save()
            canvas.translate(logoCenterX, cy)
            canvas.rotate(-90f * (1f - cancelMorph))
            val s = 0.6f + 0.4f * cancelMorph
            canvas.scale(s, s)
            val xr = dpf(5.2f)
            cancelStrokePaint.alpha = (cancelMorph * 255f).toInt().coerceIn(0, 255)
            canvas.drawLine(-xr, -xr, xr, xr, cancelStrokePaint)
            canvas.drawLine(xr, -xr, -xr, xr, cancelStrokePaint)
            canvas.restore()
        }

        // Processing spinning arc around logo
        if (phase == OverlayPhase.TRANSCRIBING || phase == OverlayPhase.POLISHING) {
            val r = pillRect.height() * 0.39f
            arcRect.set(logoCenterX - r, cy - r, logoCenterX + r, cy + r)
            arcPaint.color = if (phase == OverlayPhase.POLISHING) COLOR_ORANGE else COLOR_CYAN
            val deg = (animPhase / (2f * Math.PI.toFloat())) * 360f
            canvas.drawArc(arcRect, deg, 115f, false, arcPaint)
        }

        cancelRect.setEmpty()
        if (drawW <= bubbleSizePx * 1.18f) return

        // Expanded content area (strictly inward from the pinned icon slot)
        val innerPad = dpf(7f)
        val contentLeft = if (rightAnchored) pillRect.left + innerPad else logoCenterX + corner * 0.72f
        val contentRight = if (rightAnchored) logoCenterX - corner * 0.72f else pillRect.right - innerPad
        if (contentRight <= contentLeft + dpf(24f)) return

        // Set generous cancel hit target on the pinned logo/X slot while recording.
        if (phase == OverlayPhase.RECORDING) {
            val hitR = corner + dpf(4f)
            cancelRect.set(logoCenterX - hitR, pillRect.top - dpf(2f), logoCenterX + hitR, pillRect.bottom + dpf(2f))
        }

        val contentAlpha = ((drawW - bubbleSizePx * 1.18f) / (bubbleSizePx * 0.55f)).coerceIn(0f, 1f)

        when (phase) {
            OverlayPhase.RECORDING -> {
                // Compact timer (00:00) adjacent to pinned Cancel icon
                val mins = elapsedSecs / 60L
                val secs = elapsedSecs % 60L
                val timerText = String.format("%02d:%02d", mins, secs)
                val timerWidth = dpf(29f)
                val timerCx = if (rightAnchored) {
                    contentRight - timerWidth / 2f
                } else {
                    contentLeft + timerWidth / 2f
                }
                timerPaint.alpha = (contentAlpha * 235f).toInt().coerceIn(0, 255)
                val fm = timerPaint.fontMetrics
                canvas.drawText(timerText, timerCx, cy - (fm.ascent + fm.descent) / 2f, timerPaint)

                // Crisp 3-layer audio-reactive wave filling remaining compact pill span
                val waveLeft = if (rightAnchored) contentLeft + dpf(2f) else timerCx + timerWidth / 2f + dpf(3f)
                val waveRight = if (rightAnchored) timerCx - timerWidth / 2f - dpf(3f) else contentRight - dpf(2f)
                val waveW = waveRight - waveLeft
                if (waveW > dpf(14f)) {
                    val perceptual = if (amplitude < 0.02f) 0f else amplitude.toDouble().pow(0.56).toFloat()
                    val maxAmp = (pillRect.height() * 0.30f)
                    val ampPx = (perceptual * maxAmp).coerceIn(0f, maxAmp)
                    val waveColors = intArrayOf(COLOR_ORANGE, COLOR_CYAN, COLOR_AQUA)
                    val freqs = floatArrayOf(6.8f, 5.2f, 8.6f)
                    val speeds = floatArrayOf(1.0f, -1.25f, 1.45f)
                    val scales = floatArrayOf(1.0f, 0.72f, 0.52f)
                    val widths = floatArrayOf(dpf(1.9f), dpf(1.5f), dpf(1.2f))
                    val steps = 24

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
                        val baseAlpha = if (perceptual < 0.01f) 130 else (200 + layer * 15).coerceAtMost(255)
                        wavePaint.alpha = (baseAlpha * contentAlpha).toInt().coerceIn(0, 255)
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
                val maxTextW = (contentRight - contentLeft - dpf(4f)).coerceAtLeast(dpf(20f))
                statusPaint.color = when (phase) {
                    OverlayPhase.DONE -> COLOR_AQUA
                    OverlayPhase.ERROR -> Color.parseColor("#FFFFA6B0")
                    OverlayPhase.POLISHING -> Color.parseColor("#FFFFB088")
                    else -> Color.parseColor("#FFE4F7FF")
                }
                statusPaint.alpha = (contentAlpha * 255f).toInt().coerceIn(0, 255)
                var label = statusMessage.take(18)
                while (label.length > 4 && statusPaint.measureText(label) > maxTextW) {
                    label = label.dropLast(2) + "…"
                }
                val fm = statusPaint.fontMetrics
                canvas.drawText(label, textCx, cy - (fm.ascent + fm.descent) / 2f, statusPaint)
            }
            OverlayPhase.IDLE -> {}
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val p = params ?: return super.onTouchEvent(event)
        val w = wm ?: return super.onTouchEvent(event)

        // Pass through touches outside the drawn pill during animated collapse.
        if (event.actionMasked == MotionEvent.ACTION_DOWN && !pillRect.isEmpty && !pillRect.contains(event.x, event.y)) {
            return false
        }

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
    private var activeProgress = 0f
    private var activeAnimator: ValueAnimator? = null
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            setShadowLayer(12f, 0f, 4f, Color.argb(120, 0, 0, 0))
        }
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val moonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun setActive(a: Boolean) {
        if (a == active) return
        active = a
        activeAnimator?.cancel()
        val target = if (a) 1f else 0f
        if (KeyboardMotion.reduceMotionEnabled(context)) {
            activeProgress = target
            invalidate()
            return
        }
        activeAnimator = ValueAnimator.ofFloat(activeProgress, target).apply {
            duration = KeyboardMotion.MICRO_MS.toLong()
            interpolator = KeyboardMotion.VIEW_EASE_STANDARD
            addUpdateListener {
                activeProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        activeAnimator?.cancel()
        activeAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = (width / 2f - 10f) * (0.86f + 0.14f * activeProgress)

        bgPaint.color = if (activeProgress > 0.5f) COLOR_ACTIVE else COLOR_IDLE
        canvas.drawCircle(cx, cy, r, bgPaint)
        ringPaint.color = if (activeProgress > 0.5f) Color.WHITE else COLOR_ACTIVE
        ringPaint.strokeWidth = 3f + activeProgress
        canvas.drawCircle(cx, cy, r, ringPaint)

        moonPaint.color = if (activeProgress > 0.5f) COLOR_ON_ACTIVE else COLOR_ACTIVE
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
