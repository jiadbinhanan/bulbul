// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

// Foreground service dedicated to active microphone capture + unified Rust
// transcription/post-processing + accessibility injection when triggered from
// the floating bubble. Supports instant Cancel (zero DB/file save) and live
// Transcribing / Polishing / Error phase feedback via SwaralipiBridge.getDictationPhase().

package com.swaralipi.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread

class SwaralipiForegroundService : Service() {

    private var recorder: AudioRecorder? = null
    private var inRecovery = false
    private var pendingAppPackage: String? = null
    private var recordStartMs = 0L
    @Volatile private var cancelled = false
    private val uiHandler = Handler(Looper.getMainLooper())

    private val ampPoller = object : Runnable {
        override fun run() {
            val r = recorder
            if (r != null && r.isRecording() && !cancelled) {
                SwaralipiAccessibilityService.updateBubbleAmplitude(r.amplitude)
                val secs = ((System.currentTimeMillis() - recordStartMs) / 1000L).coerceAtLeast(0L)
                SwaralipiAccessibilityService.updateBubbleElapsed(secs)
                uiHandler.postDelayed(this, 50L)
            } else {
                SwaralipiAccessibilityService.updateBubbleAmplitude(0f)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "foreground audio service created")
        SwaralipiBridge.ensureInitialized(this)
        createNotificationChannel()
        recorder = AudioRecorder(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_RECORDING -> {
                val targetPkg = intent.getStringExtra(EXTRA_TARGET_PKG)
                val fromTrampoline = intent.getBooleanExtra(EXTRA_FROM_TRAMPOLINE, false)
                handleStartRecording(targetPkg, fromTrampoline)
            }
            ACTION_STOP_RECORDING -> {
                handleStopRecording()
            }
            ACTION_CANCEL_RECORDING -> {
                handleCancelRecording()
            }
            else -> {
                finishServiceSession()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Log.i(TAG, "foreground audio service destroyed")
        uiHandler.removeCallbacksAndMessages(null)
        try { recorder?.cancel() } catch (_: Throwable) {}
        recorder = null
        recordingActive = false
        processingActive = false
        super.onDestroy()
    }

    private fun handleStartRecording(targetPkg: String?, fromTrampoline: Boolean) {
        if (recordingActive || processingActive) return
        cancelled = false

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            showPermissionRecovery("Microphone is off")
            SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.ERROR, "Mic permission off")
            uiHandler.postDelayed({
                SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.IDLE)
                finishServiceSession()
            }, 2200L)
            return
        }

        if (!promoteToForeground()) {
            if (!fromTrampoline) {
                Log.w(TAG, "startForeground rejected from background — launching MicRecorderStarterActivity")
                MicRecorderStarterActivity.launch(this, targetPkg)
            } else {
                showToast("Swaralipi: Microphone background access blocked by system")
                SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.ERROR, "Mic blocked")
                uiHandler.postDelayed({
                    SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.IDLE)
                    SwaralipiAccessibilityService.onDictationFinished()
                }, 2200L)
            }
            stopSelf()
            return
        }

        val r = recorder ?: AudioRecorder(this).also { recorder = it }
        if (r.start()) {
            pendingAppPackage = targetPkg ?: SwaralipiAccessibilityService.targetPackage
            recordStartMs = System.currentTimeMillis()
            recordingActive = true
            processingActive = false
            SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.RECORDING, elapsedSecs = 0L)
            uiHandler.removeCallbacks(ampPoller)
            uiHandler.post(ampPoller)
            restoreNormalNotification()
        } else if (!fromTrampoline) {
            Log.w(TAG, "AudioRecord start failed without foreground activity — trying trampoline")
            MicRecorderStarterActivity.launch(this, targetPkg)
            finishServiceSession(notifyDone = false)
        } else {
            Log.w(TAG, "AudioRecord failed even after trampoline")
            showPermissionRecovery("Microphone is off")
            SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.ERROR, "Mic unavailable")
            uiHandler.postDelayed({
                SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.IDLE)
                finishServiceSession()
            }, 2200L)
        }
    }

    private fun handleCancelRecording() {
        cancelled = true
        uiHandler.removeCallbacks(ampPoller)
        try { recorder?.cancel() } catch (_: Throwable) {}
        recordingActive = false
        processingActive = false
        SwaralipiAccessibilityService.updateBubbleAmplitude(0f)
        SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.IDLE)
        finishServiceSession()
    }

    private fun handleStopRecording() {
        val r = recorder
        if (r == null || !r.isRecording()) {
            recordingActive = false
            if (!processingActive) {
                SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.IDLE)
                finishServiceSession()
            }
            return
        }
        uiHandler.removeCallbacks(ampPoller)
        val durMs = r.elapsedMs()
        val peak = r.peakAmplitude
        val pcm = r.stopRawPcm()
        recordingActive = false
        SwaralipiAccessibilityService.updateBubbleAmplitude(0f)

        if (cancelled || pcm == null) {
            SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.IDLE)
            finishServiceSession()
            return
        }
        processCapturedAudio(pcm, durMs, peak)
    }

    private fun promoteToForeground(): Boolean {
        val notification = buildNotification(NORMAL_TEXT, recovery = false)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "promoteToForeground failed", t)
            false
        }
    }

    private fun finishServiceSession(notifyDone: Boolean = true) {
        recordingActive = false
        processingActive = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Throwable) {}
        if (notifyDone) {
            SwaralipiAccessibilityService.onDictationFinished()
        }
        stopSelf()
    }

    private fun showToast(msg: String, length: Int = Toast.LENGTH_SHORT) {
        uiHandler.post {
            Toast.makeText(this, msg, length).show()
        }
    }

    private fun processCapturedAudio(pcm: ByteArray, durationMs: Long, peakAmplitude: Float) {
        if (durationMs < MIN_DICTATION_MS || peakAmplitude < MIN_SPEECH_AMPLITUDE) {
            Log.i(TAG, "bubble audio skipped (dur=${durationMs}ms peak=$peakAmplitude)")
            SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.ERROR, "Too short / quiet")
            uiHandler.postDelayed({
                SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.IDLE)
                finishServiceSession()
            }, 1500L)
            return
        }

        val appPkg = pendingAppPackage
        processingActive = true
        SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.TRANSCRIBING, "Transcribing…")

        val doneFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val phasePoller = object : Runnable {
            override fun run() {
                if (doneFlag.get() || cancelled) return
                val p = SwaralipiBridge.safeGetDictationPhase()
                if (p == 2) {
                    SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.POLISHING, "Polishing…")
                } else if (p == 1) {
                    SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.TRANSCRIBING, "Transcribing…")
                }
                uiHandler.postDelayed(this, 120L)
            }
        }
        uiHandler.postDelayed(phasePoller, 120L)

        thread(name = "SwaralipiTranscribe", isDaemon = true) {
            var completedWithDelay = false
            try {
                val modes = try { SwaralipiBridge.fetchContextModes() } catch (_: Throwable) { emptyList() }
                val contextModeId = SwaralipiConfig.activeContextModeId(this)
                val mode = modes.find { it.id == contextModeId }
                val lang = mode?.language?.takeIf { it.isNotBlank() && it != "auto" }
                    ?: SwaralipiConfig.language(this)
                val sttProv = mode?.sttProvider?.takeIf { it.isNotBlank() && it != "auto" }
                    ?: SwaralipiConfig.sttProvider(this)
                val sttModel = mode?.sttModel?.takeIf { it.isNotBlank() }
                val p1Mode = mode?.defaultPhase1Mode?.takeIf { it.isNotBlank() }
                    ?: SwaralipiConfig.phase1Mode(this)
                val friendly = friendlyAppName(appPkg)
                val isLocal = sttProv == "tinyasr" || sttProv == "tinyasr_hybrid"
                val isHybrid = if (isLocal) {
                    sttProv == "tinyasr_hybrid" || mode?.hybridCleanupEnabled == true
                } else false

                val opts = ProcessAudioOptions(
                    language = lang,
                    contextModeId = contextModeId,
                    phase1Mode = p1Mode,
                    phase2Enabled = mode?.phase2Enabled,
                    phase2Provider = mode?.phase2Provider?.takeIf { it.isNotBlank() },
                    phase2Model = mode?.phase2Model?.takeIf { it.isNotBlank() },
                    sttProvider = sttProv,
                    sttModel = sttModel,
                    hybridCleanupEnabled = if (isLocal) isHybrid else false,
                    appPkg = appPkg ?: "android.bubble",
                    appName = friendly ?: "Floating Bubble",
                )

                val resJson = try {
                    SwaralipiBridge.processVoiceAudioWithOptions(
                        pcm,
                        AudioRecorder.SAMPLE_RATE_HZ,
                        opts.toJson(),
                    )
                } catch (t: Throwable) {
                    Log.e(TAG, "SwaralipiBridge.processVoiceAudioWithOptions failed", t)
                    """{"error":"${t.message?.replace("\"", "'") ?: "Processing failed"}"}"""
                }
                val result = ProcessAudioResult.fromJson(resJson)

                doneFlag.set(true)
                uiHandler.removeCallbacks(phasePoller)

                if (cancelled) return@thread

                if (result.activeText.isNotBlank()) {
                    val injected = TextInjector.inject(result.activeText)
                    Log.i(TAG, "bubble transcript len=${result.activeText.length} stt=$sttProv app=$friendly injected=$injected")

                    val words = result.activeText.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
                    Telemetry.track(this, "dictation_completed", org.json.JSONObject().apply {
                        put("mode", p1Mode)
                        put("language", lang)
                        put("surface", "bubble")
                        put("duration_bucket", Telemetry.durationBucket(durationMs))
                        put("word_count_bucket", Telemetry.wordCountBucket(words))
                    })

                    if (!injected) clipboardFallback(result.activeText)
                    completedWithDelay = true
                    SwaralipiAccessibilityService.updateOverlayPhase(
                        OverlayPhase.DONE,
                        if (injected) "Done ✓" else "Copied ✓",
                    )
                    uiHandler.postDelayed({
                        SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.IDLE)
                        finishServiceSession()
                    }, 850L)
                } else {
                    val rawErr = result.error.ifBlank { "No speech detected" }
                    val shortErr = if (rawErr.length > 26) rawErr.take(25) + "…" else rawErr
                    Log.i(TAG, "bubble transcript blank: $rawErr")
                    completedWithDelay = true
                    SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.ERROR, shortErr)
                    showToast("Swaralipi: $rawErr", Toast.LENGTH_LONG)
                    uiHandler.postDelayed({
                        SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.IDLE)
                        finishServiceSession()
                    }, 2600L)
                }
            } finally {
                doneFlag.set(true)
                uiHandler.removeCallbacks(phasePoller)
                if (!completedWithDelay) {
                    SwaralipiAccessibilityService.updateOverlayPhase(OverlayPhase.IDLE)
                    uiHandler.post { finishServiceSession() }
                }
            }
        }
    }

    private fun friendlyAppName(pkg: String?): String? {
        if (pkg.isNullOrBlank()) return null
        return try {
            val pm = packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Throwable) {
            pkg
        }
    }

    private fun clipboardFallback(text: String) {
        uiHandler.post {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Swaralipi", text))
                Toast.makeText(
                    this,
                    "Swaralipi: ইনপুট বক্সে পেস্ট হয়নি — ক্লিপবোর্ডে কপি করা হয়েছে",
                    Toast.LENGTH_LONG,
                ).show()
            } catch (t: Throwable) {
                Log.w(TAG, "clipboard fallback failed", t)
            }
        }
    }

    private fun buildNotification(text: String, recovery: Boolean): Notification {
        val target = if (recovery) SetupActivity::class.java else MainActivity::class.java
        val intent = Intent(this, target).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val contentIntent = PendingIntent.getActivity(this, if (recovery) 1 else 0, intent, piFlags)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(if (recovery) "Swaralipi is paused" else "Swaralipi listening")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun showPermissionRecovery(reason: String) {
        inRecovery = true
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification("$reason — tap to fix.", recovery = true))
        showToast("Swaralipi: $reason")
    }

    private fun restoreNormalNotification() {
        if (!inRecovery) return
        inRecovery = false
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(NORMAL_TEXT, recovery = false))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Swaralipi dictation",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Active microphone capture notification for the floating bubble"
            setShowBadge(false)
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "SwaralipiFG"
        private const val CHANNEL_ID = "swaralipi.bubble"
        private const val NOTIFICATION_ID = 1001
        private const val NORMAL_TEXT = "Tap the floating bubble again to stop"
        private const val MIN_DICTATION_MS = 350L
        private const val MIN_SPEECH_AMPLITUDE = 0.008f

        const val ACTION_START_RECORDING = "com.swaralipi.app.ACTION_START_RECORDING"
        const val ACTION_STOP_RECORDING = "com.swaralipi.app.ACTION_STOP_RECORDING"
        const val ACTION_CANCEL_RECORDING = "com.swaralipi.app.ACTION_CANCEL_RECORDING"
        const val EXTRA_TARGET_PKG = "target_pkg"
        const val EXTRA_FROM_TRAMPOLINE = "from_trampoline"

        @Volatile
        private var recordingActive = false

        @Volatile
        private var processingActive = false

        fun isRecordingActive(): Boolean = recordingActive
        fun isProcessingActive(): Boolean = processingActive

        fun startRecording(context: Context, targetPkg: String?) {
            val intent = Intent(context, SwaralipiForegroundService::class.java).apply {
                action = ACTION_START_RECORDING
                putExtra(EXTRA_TARGET_PKG, targetPkg)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (t: Throwable) {
                Log.w(TAG, "direct startForegroundService blocked — falling back to MicRecorderStarterActivity", t)
                MicRecorderStarterActivity.launch(context, targetPkg)
            }
        }

        fun stopRecording(context: Context) {
            val intent = Intent(context, SwaralipiForegroundService::class.java).apply {
                action = ACTION_STOP_RECORDING
            }
            try {
                context.startService(intent)
            } catch (t: Throwable) {
                Log.w(TAG, "stopRecording startService failed", t)
            }
        }

        fun cancelRecording(context: Context) {
            val intent = Intent(context, SwaralipiForegroundService::class.java).apply {
                action = ACTION_CANCEL_RECORDING
            }
            try {
                context.startService(intent)
            } catch (t: Throwable) {
                Log.w(TAG, "cancelRecording startService failed", t)
            }
        }

        fun stop(context: Context) {
            recordingActive = false
            processingActive = false
            try {
                context.stopService(Intent(context, SwaralipiForegroundService::class.java))
            } catch (_: Throwable) {}
        }
    }
}
