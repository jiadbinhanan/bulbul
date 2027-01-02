// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

package com.swaralipi.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.core.app.ActivityCompat

class MainActivity : TauriActivity() {
  companion object {
    @JvmStatic
    var instance: MainActivity? = null

    @JvmStatic
    fun openKeyboardSettings() {
      instance?.let { ctx ->
        val intent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
          flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        ctx.startActivity(intent)
      }
    }

    @JvmStatic
    fun showKeyboardPicker() {
      instance?.let { ctx ->
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showInputMethodPicker()
      }
    }

    @JvmStatic
    fun openAccessibilitySettings() {
      instance?.let { ctx ->
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
          flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        ctx.startActivity(intent)
      }
    }

    @JvmStatic
    fun openOverlaySettings() {
      instance?.let { ctx ->
        val intent = Intent(
          Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
          android.net.Uri.parse("package:${ctx.packageName}"),
        ).apply {
          flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        ctx.startActivity(intent)
      }
    }

    @JvmStatic
    fun requestMicrophonePermission() {
      instance?.let { ctx ->
        ctx.runOnUiThread {
          ActivityCompat.requestPermissions(ctx, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
        }
      }
    }

    @JvmStatic
    fun permissionsStatusJson(): String {
      val ctx = instance ?: return """{"microphone":false,"overlay":false,"accessibility":false}"""
      val mic = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
      val overlay = Settings.canDrawOverlays(ctx)
      val a11y = SetupActivity.isAccessibilityServiceEnabled(
        ctx, SwaralipiAccessibilityService::class.java,
      )
      return """{"microphone":$mic,"overlay":$overlay,"accessibility":$a11y}"""
    }

    @JvmStatic
    fun refreshFloatingBubble() {
      SwaralipiAccessibilityService.refreshBubbleState()
    }

    @JvmStatic
    fun notifyRecordingsChanged() {
      val ctx = instance ?: return
      ctx.runOnUiThread {
        ctx.webView?.evaluateJavascript(
          "window.dispatchEvent(new Event('swaralipi-recordings-changed'));",
          null,
        )
      }
    }

    @JvmStatic
    fun notifyContextModeChanged() {
      val ctx = instance ?: return
      ctx.runOnUiThread {
        ctx.webView?.evaluateJavascript(
          "window.dispatchEvent(new Event('swaralipi-context-mode-changed'));",
          null,
        )
      }
    }
  }

  private var configObserver: FileObserver? = null
  private var permissionBanner: View? = null
  private var webView: WebView? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    instance = this
    SwaralipiBridge.ensureInitialized(this)

    // Smooth runtime request for mic if not yet granted
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
      PackageManager.PERMISSION_GRANTED) {
      ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
    }

    applyBarAppearance()
    startConfigWatch()
    Telemetry.track(this, "app_opened", org.json.JSONObject())
  }

  /// WryActivity's hook for when the Tauri webview is created (see
  /// WryActivity.setWebView in the vendored wry source) — the only way to
  /// get a reference to it, since it's a private field on the base class.
  ///
  /// This exists to fix the bottom nav bar's spacing. CSS env(safe-area-
  /// inset-bottom) is unreliable in this WebView (see the .m-tabbar CSS
  /// comment) — RustWebView does no inset handling of its own at all — so
  /// the bottom padding was a flat guessed value. That guess can't match
  /// every device: gesture nav's real reserved strip is usually smaller
  /// than the guess (wasted gap), while some 3-button-nav devices reserve
  /// MORE than the guess (the system bar overlapping the app's own tab
  /// bar). Reading the real navigationBars() inset here and pushing it
  /// into the page as a CSS variable — which the OS re-delivers on its own
  /// whenever it actually changes (rotation, switching nav mode in
  /// Settings) — replaces the guess with the true per-device, per-mode
  /// value.
  override fun onWebViewCreate(webView: WebView) {
    super.onWebViewCreate(webView)
    this.webView = webView
    val contentRoot = findViewById<View>(android.R.id.content)
    ViewCompat.setOnApplyWindowInsetsListener(contentRoot) { v, insets ->
      applyWindowInsets(v, insets)
      insets
    }
    ViewCompat.setOnApplyWindowInsetsListener(webView) { v, insets ->
      applyWindowInsets(v, insets)
      insets
    }
    ViewCompat.requestApplyInsets(contentRoot)
    ViewCompat.requestApplyInsets(webView)
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (!hasFocus) return
    ViewCompat.getRootWindowInsets(window.decorView)?.let { applyWindowInsets(window.decorView, it) }
  }

  private fun applyWindowInsets(view: View, insets: WindowInsetsCompat) {
    val navBottomPx = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
    val imeBottomPx = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
    val imeVisible = imeBottomPx > 0
    // Under edge-to-edge (Android 15+/targetSdk 36), adjustResize alone does not
    // shrink the WebView when the soft keyboard opens. Pad the root content view
    // by the IME height so focused API-key & WebDAV inputs always lift above the
    // keyboard across both Onboarding and Settings screens.
    val contentRoot = findViewById<View>(android.R.id.content)
    if (contentRoot != null && contentRoot.paddingBottom != imeBottomPx) {
      contentRoot.setPadding(
        contentRoot.paddingLeft,
        contentRoot.paddingTop,
        contentRoot.paddingRight,
        imeBottomPx,
      )
    }
    val density = view.resources.displayMetrics.density
    val effectiveNavDp = if (imeVisible) 0f else navBottomPx / density
    val imeDp = imeBottomPx / density
    val js = """
      document.documentElement.style.setProperty('--android-nav-inset', '${effectiveNavDp}px');
      document.documentElement.style.setProperty('--android-ime-inset', '${imeDp}px');
      document.documentElement.classList.toggle('ime-open', $imeVisible);
    """.trimIndent()
    Log.d("SwaralipiNavInset", "nav=${navBottomPx}px ime=${imeBottomPx}px imeVisible=$imeVisible")
    webView?.evaluateJavascript(js, null)
  }

  override fun onResume() {
    super.onResume()
    applyBarAppearance()
    // System keyboard (IME) is primary and does not require accessibility or overlay.
    hidePermissionBanner()
    webView?.evaluateJavascript(
      "window.dispatchEvent(new Event('swaralipi-app-resume'));",
      null,
    )
  }

  override fun onDestroy() {
    if (instance == this) instance = null
    configObserver?.stopWatching()
    configObserver = null
    super.onDestroy()
  }

  /// Resolves the app's effective theme to dark/light. "system" defers to
  /// the current OS night-mode; explicit prefs win.
  private fun isAppDark(): Boolean = when (SwaralipiConfig.theme(this)) {
    "dark" -> true
    "light" -> false
    else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
      Configuration.UI_MODE_NIGHT_YES
  }

  /// Light app background → dark system-bar icons, and vice-versa.
  private fun applyBarAppearance() {
    val dark = isAppDark()
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    controller.isAppearanceLightStatusBars = !dark
    controller.isAppearanceLightNavigationBars = !dark
  }

  /// Watches config.json for writes so an in-app theme toggle (which the
  /// React side persists via save_config) updates the bar icons live —
  /// no wait for the next resume. Watches the directory rather than the
  /// file so it still fires if config.json is created after us.
  private fun startConfigWatch() {
    val dir = SwaralipiConfig.dataDir(this)
    val handler = Handler(Looper.getMainLooper())
    @Suppress("DEPRECATION")
    configObserver = object : FileObserver(dir.absolutePath, CLOSE_WRITE or MODIFY) {
      override fun onEvent(event: Int, path: String?) {
        if (path == "config.json") handler.post { applyBarAppearance() }
      }
    }.also { it.startWatching() }
  }

  /// Dismissible in-app banner shown at the top of the webview when a
  /// required permission is missing. Offers a one-tap "Fix" into the setup
  /// walker; "✕" dismisses it for now (it returns on the next resume if the
  /// permission is still missing). Built in code rather than XML so it
  /// doesn't depend on a layout resource in the generated Android project.
  private fun showPermissionBanner() {
    if (permissionBanner != null) return
    val dark = isAppDark()
    val density = resources.displayMetrics.density
    fun dp(v: Int): Int = (v * density).toInt()

    val row = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setBackgroundColor(if (dark) 0xFF3A2E1A.toInt() else 0xFFFDECC8.toInt())
      setPadding(dp(16), dp(12), dp(8), dp(12))
      // Under edge-to-edge the banner would slide under the status bar, so
      // pad its top by the status-bar inset to keep the text clear of it.
      ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
        val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
        v.setPadding(v.paddingLeft, dp(12) + top, v.paddingRight, v.paddingBottom)
        insets
      }
    }

    val label = TextView(this).apply {
      text = "Swaralipi needs ${missingPermissionsLabel()} to work."
      setTextColor(if (dark) 0xFFF1E9D8.toInt() else 0xFF3A2E1A.toInt())
      textSize = 14f
      layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    val fix = Button(this).apply {
      text = "Fix"
      isAllCaps = false
      setOnClickListener { startActivity(Intent(this@MainActivity, SetupActivity::class.java)) }
    }
    val dismiss = Button(this).apply {
      text = "✕"
      isAllCaps = false
      setOnClickListener { hidePermissionBanner() }
    }
    row.addView(label)
    row.addView(fix)
    row.addView(dismiss)

    findViewById<FrameLayout>(android.R.id.content).addView(
      row,
      FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.TOP,
      ),
    )
    permissionBanner = row
    ViewCompat.requestApplyInsets(row)
  }

  private fun hidePermissionBanner() {
    val banner = permissionBanner ?: return
    (banner.parent as? ViewGroup)?.removeView(banner)
    permissionBanner = null
  }

  /// Human-readable list of the permissions still missing, for the banner
  /// copy (e.g. "microphone and accessibility").
  private fun missingPermissionsLabel(): String {
    val missing = mutableListOf<String>()
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
      PackageManager.PERMISSION_GRANTED) {
      missing.add("microphone")
    }
    if (!Settings.canDrawOverlays(this)) missing.add("screen overlay")
    if (!SetupActivity.isAccessibilityServiceEnabled(
        this, SwaralipiAccessibilityService::class.java,
      )) {
      missing.add("accessibility")
    }
    return when (missing.size) {
      0 -> "permissions"
      1 -> missing[0]
      2 -> "${missing[0]} and ${missing[1]}"
      else -> "${missing.dropLast(1).joinToString(", ")}, and ${missing.last()}"
    }
  }

  private fun hasAllPermissions(): Boolean {
    val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
      PackageManager.PERMISSION_GRANTED
    val overlay = Settings.canDrawOverlays(this)
    val a11y = SetupActivity.isAccessibilityServiceEnabled(
      this, SwaralipiAccessibilityService::class.java,
    )
    return mic && overlay && a11y
  }
}
