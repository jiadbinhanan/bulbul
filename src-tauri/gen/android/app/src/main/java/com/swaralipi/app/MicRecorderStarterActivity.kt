// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

package com.swaralipi.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat

/**
 * 1x1 invisible foreground Activity trampoline invoked ONLY when Android 14/15/16
 * background FGS restrictions block launching FOREGROUND_SERVICE_TYPE_MICROPHONE
 * directly from an AccessibilityService tap. Briefly enters resumed foreground state,
 * starts SwaralipiForegroundService legally under while-in-use rules, and closes
 * with zero animation (~140ms) without capturing focus from the user's editor.
 */
class MicRecorderStarterActivity : Activity() {

    private var dispatched = false
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.TOP or Gravity.START)
            setLayout(1, 1)
            addFlags(
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            )
        }
        setContentView(View(this))
    }

    override fun onResume() {
        super.onResume()
        if (dispatched) return
        dispatched = true
        val targetPkg = intent?.getStringExtra(SwaralipiForegroundService.EXTRA_TARGET_PKG)
        val svcIntent = Intent(this, SwaralipiForegroundService::class.java).apply {
            action = SwaralipiForegroundService.ACTION_START_RECORDING
            putExtra(SwaralipiForegroundService.EXTRA_TARGET_PKG, targetPkg)
            putExtra(SwaralipiForegroundService.EXTRA_FROM_TRAMPOLINE, true)
        }
        try {
            ContextCompat.startForegroundService(this, svcIntent)
        } catch (t: Throwable) {
            Log.e(TAG, "MicRecorderStarterActivity startForegroundService failed", t)
            SwaralipiAccessibilityService.onDictationFinished()
        }
        handler.postDelayed({
            if (!isFinishing) {
                finish()
                suppressTransition()
            }
        }, 140L)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun suppressTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        private const val TAG = "SwaralipiMicStarter"

        fun launch(context: Context, targetPkg: String?) {
            try {
                val i = Intent(context, MicRecorderStarterActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    )
                    putExtra(SwaralipiForegroundService.EXTRA_TARGET_PKG, targetPkg)
                }
                context.startActivity(i)
            } catch (t: Throwable) {
                Log.e(TAG, "launch failed", t)
                SwaralipiAccessibilityService.onDictationFinished()
            }
        }
    }
}
