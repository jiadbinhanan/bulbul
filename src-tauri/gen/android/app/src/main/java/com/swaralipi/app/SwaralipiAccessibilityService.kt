// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

// Swaralipi's accessibility service.
//
//   1. Renders and manages the floating bubble / expandable edge-anchored pill
//      directly via TYPE_ACCESSIBILITY_OVERLAY (falling back to
//      TYPE_APPLICATION_OVERLAY) when an editable field or soft keyboard is active.
//   2. Starts SwaralipiForegroundService (microphone FGS, with Android 14+
//      trampoline fallback if needed) ONLY when the user taps the bubble.
//   3. Supports instant Cancel (discards recording with zero DB/history save)
//      and live Transcribing / Polishing / Error pill states.
//   4. Injects finalized transcripts into the focused field via TextInjector.

package com.swaralipi.app

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import androidx.core.content.ContextCompat

class SwaralipiAccessibilityService : AccessibilityService() {

    private var overlay: FloatingBubbleOverlay? = null
    private var bubbleVisible = false

    @Volatile
    private var passwordFocused = false

    @Volatile
    private var focusedEditable = false

    @Volatile
    private var currentForegroundPkg: String? = null

    @Volatile
    private var dictationRunning = false

    private val handler = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable {
        if (bubbleVisible && !dictationRunning && overlay?.isQuickMenuOpen() != true) {
            Log.d(TAG, "hide grace expired — hiding floating bubble")
            overlay?.hide()
            bubbleVisible = false
        }
    }
    private val delayedRecheckRunnable = Runnable { reevaluateBubble() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "Swaralipi accessibility service connected")
        instance = this
        SwaralipiBridge.ensureInitialized(this)
        TextInjector.bind(this)
        overlay = FloatingBubbleOverlay(
            service = this,
            onTapAction = ::handleBubbleTap,
            onCancelAction = ::handleBubbleCancel,
            onSnoozedCallback = ::onSnoozed,
        )
        reevaluateBubble()
        scheduleDelayedRecheck()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        TextInjector.unbind()
        handler.removeCallbacks(hideRunnable)
        handler.removeCallbacks(delayedRecheckRunnable)
        overlay?.hideImmediate()
        overlay = null
        bubbleVisible = false
        dictationRunning = false
        SwaralipiForegroundService.stop(this)
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()
        val isOwnOverlayEvent = pkg == packageName &&
            (overlay?.isShowing() == true || overlay?.isQuickMenuOpen() == true || dictationRunning)
        val isTransientSystemEvent = pkg == "com.android.systemui" || pkg == currentImePackage()

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                if (isOwnOverlayEvent || isTransientSystemEvent) {
                    // Never let our own bubble/menu or system bars wipe editor focus state!
                    reevaluateBubble()
                    return
                }
                if (!pkg.isNullOrBlank()) {
                    currentForegroundPkg = pkg
                    trackForegroundApp(pkg)
                }
                val src = event.source
                val srcPw = try { src?.isPassword == true } catch (_: Throwable) { false }
                val srcEditable = try { src?.isEditable == true && !srcPw } catch (_: Throwable) { false }
                try { src?.recycle() } catch (_: Throwable) {}

                if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
                    passwordFocused = srcPw || currentFocusIsPassword()
                    focusedEditable = srcEditable || (!passwordFocused && isAnyWindowFocusEditable())
                } else {
                    passwordFocused = srcPw || currentFocusIsPassword()
                    // Keep editable true immediately on editable click; otherwise cross-check all app windows
                    // (not just rootInActiveWindow, which can briefly be a popup/tooltip!).
                    focusedEditable = if (srcEditable) {
                        true
                    } else if (passwordFocused) {
                        false
                    } else {
                        isAnyWindowFocusEditable() || isImeVisible()
                    }
                }
                reevaluateBubble()
                scheduleDelayedRecheck()
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                // Popups, tooltips, IME bars, and our own QuickMenu / expanded pill fire
                // TYPE_WINDOW_STATE_CHANGED where rootInActiveWindow returns null.
                // Never clear editor focus on those transient overlay/IME events.
                if (isOwnOverlayEvent || isTransientSystemEvent) {
                    reevaluateBubble()
                    return
                }
                if (!pkg.isNullOrBlank()) {
                    currentForegroundPkg = pkg
                    trackForegroundApp(pkg)
                }
                passwordFocused = currentFocusIsPassword()
                focusedEditable = !passwordFocused && isAnyWindowFocusEditable()
                reevaluateBubble()
                scheduleDelayedRecheck()
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                if (overlay?.isQuickMenuOpen() == true || dictationRunning) {
                    handler.removeCallbacks(hideRunnable)
                    return
                }
                if (!passwordFocused) {
                    focusedEditable = isAnyWindowFocusEditable()
                }
                reevaluateBubble()
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val source = event.source
                try {
                    CorrectionWatcher.onTextChanged(pkg, source)
                } catch (t: Throwable) {
                    Log.w(TAG, "forwarding text-changed event failed", t)
                } finally {
                    try { source?.recycle() } catch (_: Throwable) {}
                }
            }
        }
    }

    private fun scheduleDelayedRecheck() {
        handler.removeCallbacks(delayedRecheckRunnable)
        handler.postDelayed(delayedRecheckRunnable, 220L)
        handler.postDelayed(delayedRecheckRunnable, 550L)
    }

    private fun applyTextWatch(active: Boolean) {
        try {
            val info = serviceInfo ?: return
            info.eventTypes = if (active) {
                info.eventTypes or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
            } else {
                info.eventTypes and AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED.inv()
            }
            serviceInfo = info
        } catch (t: Throwable) {
            Log.w(TAG, "toggling text-change watch failed", t)
        }
    }

    private fun currentFocusIsPassword(): Boolean {
        try {
            findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let {
                val pw = it.isPassword
                it.recycle()
                return pw
            }
        } catch (_: Throwable) {}
        return try {
            windows?.any { w ->
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) {
                    false
                } else {
                    val f = w.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    val pw = f?.isPassword == true
                    try { f?.recycle() } catch (_: Throwable) {}
                    pw
                }
            } == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun isAnyWindowFocusEditable(): Boolean {
        try {
            findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let {
                val ok = it.isEditable && !it.isPassword
                it.recycle()
                if (ok) return true
            }
        } catch (_: Throwable) {}
        try {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let {
                val ok = it.isEditable && !it.isPassword
                it.recycle()
                if (ok) return true
            }
        } catch (_: Throwable) {}
        return try {
            windows?.any { w ->
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) {
                    false
                } else {
                    val f = w.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    val ok = f != null && f.isEditable && !f.isPassword
                    try { f?.recycle() } catch (_: Throwable) {}
                    ok
                }
            } == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun trackForegroundApp(pkg: String?) {
        if (pkg.isNullOrBlank()) return
        if (pkg == packageName || pkg == "com.android.systemui" || pkg == currentImePackage()) return
        targetPackage = pkg
    }

    private fun currentImePackage(): String? = try {
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/')
    } catch (_: Throwable) {
        null
    }

    override fun onInterrupt() {
        Log.d(TAG, "onInterrupt")
    }

    private fun reevaluateBubble() {
        val shouldShow = shouldShowBubble()
        if (shouldShow) {
            handler.removeCallbacks(hideRunnable)
            if (!bubbleVisible) {
                val ok = overlay?.show() == true
                bubbleVisible = ok
                if (!ok) {
                    Log.w(TAG, "reevaluateBubble: overlay show returned false")
                }
            } else {
                overlay?.applyAppearance()
            }
        } else {
            if (bubbleVisible && !dictationRunning && overlay?.isQuickMenuOpen() != true) {
                handler.removeCallbacks(hideRunnable)
                // Hide instantly when leaving an input box — transient system/overlay/IME
                // events are already filtered out in onAccessibilityEvent().
                overlay?.hide()
                bubbleVisible = false
            }
        }
    }

    private fun shouldShowBubble(): Boolean {
        if (dictationRunning || overlay?.isQuickMenuOpen() == true) return true
        if (passwordFocused) return false
        if (SwaralipiConfig.isSnoozed(this)) return false
        if (!SwaralipiConfig.isFloatingBubbleActive(this)) return false
        if (currentForegroundPkg == packageName && !SwaralipiConfig.onboardingCompleted(this)) {
            return false
        }
        return isImeVisible() || focusedEditable || isAnyWindowFocusEditable()
    }

    private fun handleBubbleTap() {
        if (SwaralipiForegroundService.isRecordingActive()) {
            SwaralipiForegroundService.stopRecording(this)
            return
        }
        if (SwaralipiForegroundService.isProcessingActive()) {
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(
                this,
                "Microphone permission needed — opening Swaralipi",
                Toast.LENGTH_SHORT,
            ).show()
            try {
                startActivity(Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                })
            } catch (_: Throwable) {}
            return
        }

        val sttProv = resolveEffectiveSttProvider()
        if ((sttProv == "tinyasr" || sttProv == "tinyasr_hybrid") &&
            !SwaralipiBridge.isLocalModelInstalled("bn")
        ) {
            overlay?.setPhase(OverlayPhase.ERROR, "TinyASR bn missing")
            handler.postDelayed({
                if (!dictationRunning) overlay?.setPhase(OverlayPhase.IDLE)
            }, 2600L)
            Toast.makeText(
                this,
                "TinyASR বাংলা মডেল ডাউনলোড করা নেই — Settings → Local Models থেকে ডাউনলোড করুন।",
                Toast.LENGTH_LONG,
            ).show()
            return
        }

        dictationRunning = true
        overlay?.setPhase(OverlayPhase.RECORDING)
        SwaralipiForegroundService.startRecording(this, targetPackage)
    }

    private fun handleBubbleCancel() {
        if (!dictationRunning && !SwaralipiForegroundService.isRecordingActive()) return
        SwaralipiForegroundService.cancelRecording(this)
        overlay?.setAmplitude(0f)
        overlay?.setPhase(OverlayPhase.IDLE)
        dictationRunning = false
        reevaluateBubble()
    }

    private fun resolveEffectiveSttProvider(): String {
        val modes = try { SwaralipiBridge.fetchContextModes() } catch (_: Throwable) { emptyList() }
        val modeId = SwaralipiConfig.activeContextModeId(this)
        val modeProv = modes.find { it.id == modeId }?.sttProvider?.trim().orEmpty()
        return if (modeProv.isNotEmpty() && modeProv != "auto") modeProv else SwaralipiConfig.sttProvider(this)
    }

    private fun onSnoozed() {
        handler.removeCallbacks(hideRunnable)
        bubbleVisible = false
        dictationRunning = false
    }

    private fun isImeVisible(): Boolean = try {
        windows?.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } == true
    } catch (t: Throwable) {
        Log.w(TAG, "windows lookup failed", t)
        false
    }

    companion object {
        private const val TAG = "SwaralipiA11y"

        @Volatile
        var targetPackage: String? = null

        @Volatile
        private var instance: SwaralipiAccessibilityService? = null

        fun setTextWatchActive(active: Boolean) {
            instance?.applyTextWatch(active)
        }

        fun notifySnoozed() {
            val svc = instance ?: return
            svc.handler.post {
                svc.overlay?.hide()
                svc.onSnoozed()
            }
        }

        fun refreshBubbleState() {
            val svc = instance ?: return
            svc.handler.post {
                svc.reevaluateBubble()
                svc.overlay?.applyAppearance()
            }
        }

        fun updateOverlayPhase(phase: OverlayPhase, message: String? = null, elapsedSecs: Long = 0L) {
            val svc = instance ?: return
            svc.handler.post {
                svc.overlay?.setPhase(phase, message, elapsedSecs)
            }
        }

        fun updateBubbleAmplitude(amplitude: Float) {
            instance?.overlay?.setAmplitude(amplitude)
        }

        fun updateBubbleElapsed(secs: Long) {
            instance?.overlay?.setElapsedSecs(secs)
        }

        fun onDictationFinished() {
            val svc = instance ?: return
            svc.handler.post {
                svc.dictationRunning = false
                svc.reevaluateBubble()
            }
        }

        private const val HIDE_GRACE_MS = 0L
    }
}
