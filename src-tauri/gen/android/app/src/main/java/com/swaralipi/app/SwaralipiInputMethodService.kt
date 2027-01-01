// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

package com.swaralipi.app

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.util.Log
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import android.view.HapticFeedbackConstants
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class VoiceKeyboardState {
    IDLE,
    RECORDING,
    PROCESSING
}

enum class DeckMode {
    VOICE,
    TYPING
}

enum class TypingLayoutMode {
    QWERTY,
    BENGALI,
    NUM_SYMBOLS
}

enum class ShiftState {
    OFF,
    ONCE,
    CAPS_LOCK
}

data class ContextModePreset(
    val id: Long,
    val title: String,
    val iconName: String
)

val DEFAULT_CONTEXT_MODES = listOf(
    ContextModePreset(1L, "Direct Smart", "mic"),
    ContextModePreset(2L, "Coding Prompt", "code"),
    ContextModePreset(3L, "Pro Email", "mail"),
    ContextModePreset(4L, "Natural Chat", "message"),
    ContextModePreset(5L, "Translate", "translate")
)

val LANGUAGE_OPTIONS = listOf(
    "auto" to "Auto",
    "bn-IN" to "বাংলা",
    "bn-IN-tech" to "Banglish Tech",
    "en" to "English",
    "hi" to "हिंदी"
)

val BENGALI_PUNCTUATION = listOf(
    "।", "?", "!", ",", "`", "\"", ":", "-"
)

data class LastDictationInfo(
    val recordingId: String,
    val phase1RawText: String,
    var phase2ProcessedText: String,
    var currentActiveText: String,
    val transcriptionTryId: Long,
    var lastInsertedLength: Int
)

data class EffectivePipelineConfig(
    val mode: ContextModeItem?,
    val modeId: Long,
    val modeName: String,
    val isModeOverridden: Boolean,
    val language: String,
    val isLanguageOverridden: Boolean,
    val sttProvider: String,
    val sttModel: String,
    val isEngineOverridden: Boolean,
    val isLocalStt: Boolean,
    val isHybridStt: Boolean,
    val showPhase1ModeChip: Boolean,
    val phase1Mode: String,
    val isPhase1Overridden: Boolean,
    val phase2Enabled: Boolean,
    val phase2Provider: String?,
    val phase2Model: String?,
    val isPhase2Overridden: Boolean,
    val phase2DisplayLabel: String,
    val engineDisplayLabel: String,
    val hasAnyOverride: Boolean
)

private fun shortModelName(modelId: String): String {
    val clean = modelId.trim().substringAfterLast('/')
    return when (clean.lowercase()) {
        "gemini-3.5-transcribe" -> "Gemini 3.5 Tr"
        "gemini-3.5-flash-lite" -> "3.5 Flash-Lite"
        "gemini-3.8-flash" -> "3.8 Flash"
        "gemini-3.5-flash" -> "3.5 Flash-Lite"
        "gemini-4-hydrogen" -> "4 Hydrogen"
        "whisper-large-v3-turbo" -> "Groq Whisper"
        "gpt-oss-120b" -> "GPT-OSS 120B"
        "gpt-oss-20b" -> "GPT-OSS 20B"
        "qwen3.8-27b" -> "Qwen 3.8 27B"
        "" -> ""
        else -> clean.take(14)
    }
}

/**
 * Advanced voice-first Android System Keyboard (IME) powered by Jetpack Compose
 * and the unified Swaralipi Rust Core (Milestone 5 complete).
 */
class SwaralipiInputMethodService : InputMethodService(),
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    companion object {
        private const val TAG = "SwaralipiIME"
    }

    private val lifecycleRegistry by lazy { LifecycleRegistry(this) }
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private val mViewModelStore by lazy { ViewModelStore() }
    override val viewModelStore: ViewModelStore get() = mViewModelStore

    private val savedStateRegistryController by lazy { SavedStateRegistryController.create(this) }
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var recorder: AudioRecorder? = null

    // State
    private val keyboardState = mutableStateOf(VoiceKeyboardState.IDLE)
    private val deckModeState = mutableStateOf(DeckMode.VOICE)
    private val audioAmplitudeState = mutableFloatStateOf(0f)
    private val activeContextModeId = mutableLongStateOf(1L)
    private val activeLanguage = mutableStateOf("auto")
    private val activeSttProvider = mutableStateOf("cloud")
    private val statusMessage = mutableStateOf<String?>(null)
    private val darkThemeState = mutableStateOf(true)
    private val livePreviewState = mutableStateOf("")
    private val elapsedSecsState = mutableLongStateOf(0L)
    private var liveStreamingActive = false
    private var liveChunkChannel: Channel<ByteArray>? = null
    private var liveWorkerJob: Job? = null

    // Ribbon Overrides (session-scoped only — NEVER mutate saved Context Mode or config.json!)
    private val sessionContextModeIdOverride = mutableStateOf<Long?>(null)
    private val sessionLanguageOverride = mutableStateOf<String?>(null)
    private val sessionSttProviderOverride = mutableStateOf<String?>(null)
    private val sessionSttModelOverride = mutableStateOf<String?>(null)
    private val sessionPhase1ModeOverride = mutableStateOf<String?>(null)
    private val sessionPhase2Override = mutableStateOf<String?>(null) // null = mode default | "off" | "gemini-lite" | "gemini-flash" | "gemini-hydrogen" | "groq" | "cerebras"
    private val vocabEnabledState = mutableStateOf(true)
    private val activeVocabProfileIdState = mutableStateOf<Long?>(null)

    private fun clearSessionOverrides(includeMode: Boolean = true) {
        if (includeMode) sessionContextModeIdOverride.value = null
        sessionLanguageOverride.value = null
        sessionSttProviderOverride.value = null
        sessionSttModelOverride.value = null
        sessionPhase1ModeOverride.value = null
        sessionPhase2Override.value = null
    }

    private fun resolveEffectivePipeline(): EffectivePipelineConfig {
        val effModeId = sessionContextModeIdOverride.value ?: activeContextModeId.longValue
        val mode = contextModesState.value.find { it.id == effModeId }
        val modeName = mode?.name
            ?: DEFAULT_CONTEXT_MODES.find { it.id == effModeId }?.title
            ?: "Default"

        val modeLang = mode?.language?.trim().orEmpty()
        val effLang = sessionLanguageOverride.value
            ?: if (modeLang.isNotEmpty() && modeLang != "auto") modeLang else activeLanguage.value

        val modeSttProv = mode?.sttProvider?.trim().orEmpty()
        val effSttProvRaw = sessionSttProviderOverride.value
            ?: if (modeSttProv.isNotEmpty() && modeSttProv != "auto") modeSttProv else activeSttProvider.value
        val effSttProv = effSttProvRaw.lowercase().ifBlank { "cloud" }
        val effSttModel = if (sessionSttProviderOverride.value != null) {
            sessionSttModelOverride.value.orEmpty()
        } else {
            mode?.sttModel?.trim().orEmpty()
        }

        val isLocal = effSttProv == "tinyasr" || effSttProv == "tinyasr_hybrid"
        val isHybrid = if (isLocal) {
            if (sessionSttProviderOverride.value != null) {
                effSttProv == "tinyasr_hybrid"
            } else {
                effSttProv == "tinyasr_hybrid" || mode?.hybridCleanupEnabled == true
            }
        } else false

        val isGeminiTranscribeModel = effSttModel.isBlank() || effSttModel.contains("transcribe", ignoreCase = true)
        val isLikelyGeminiStt = !isLocal && (
            effSttProv == "gemini" || (effSttProv == "cloud" && effLang != "en")
        )
        // P1 SMART/VERBATIM applies strictly to Gemini 3.5 Transcribe
        val showP1Chip = isLikelyGeminiStt && isGeminiTranscribeModel

        val modeP1 = mode?.defaultPhase1Mode?.lowercase()?.ifBlank { "smart" } ?: phase1ModeState.value
        val effP1 = sessionPhase1ModeOverride.value ?: modeP1

        val p2Ov = sessionPhase2Override.value
        val effP2Enabled: Boolean
        val effP2Provider: String?
        val effP2Model: String?
        val p2Label: String
        when (p2Ov) {
            "off" -> {
                effP2Enabled = false
                effP2Provider = null
                effP2Model = null
                p2Label = "P2: OFF*"
            }
            "gemini-lite" -> {
                effP2Enabled = true
                effP2Provider = "gemini"
                effP2Model = "gemini-3.5-flash-lite"
                p2Label = "P2: 3.5 Lite*"
            }
            "gemini-flash" -> {
                effP2Enabled = true
                effP2Provider = "gemini"
                effP2Model = "gemini-3.8-flash"
                p2Label = "P2: 3.8 Flash*"
            }
            "gemini-hydrogen" -> {
                effP2Enabled = true
                effP2Provider = "gemini"
                effP2Model = "gemini-4-hydrogen"
                p2Label = "P2: Hydrogen*"
            }
            "groq" -> {
                effP2Enabled = true
                effP2Provider = "groq"
                effP2Model = "openai/gpt-oss-120b"
                p2Label = "P2: Groq 120B*"
            }
            "cerebras" -> {
                effP2Enabled = true
                effP2Provider = "cerebras"
                effP2Model = SwaralipiConfig.cerebrasModel(this)
                p2Label = "P2: Cerebras*"
            }
            else -> {
                if (mode?.phase2Enabled == true) {
                    effP2Enabled = true
                    effP2Provider = mode.phase2Provider.ifBlank { "gemini" }
                    effP2Model = mode.phase2Model.ifBlank { "gemini-3.5-flash-lite" }
                    p2Label = "P2: ${shortModelName(effP2Model).ifBlank { effP2Provider }}"
                } else {
                    effP2Enabled = false
                    effP2Provider = null
                    effP2Model = null
                    p2Label = "P2: OFF"
                }
            }
        }

        val engineLabelBase = when (effSttProv) {
            "tinyasr" -> "TinyASR bn"
            "tinyasr_hybrid" -> "Hybrid (bn+LLM)"
            "gemini" -> if (effSttModel.isNotBlank()) shortModelName(effSttModel) else "Gemini 3.5 Tr"
            "groq" -> "Groq Whisper"
            else -> if (effSttModel.isNotBlank()) shortModelName(effSttModel) else "Cloud Auto"
        }
        val engineLabel = if (sessionSttProviderOverride.value != null) "$engineLabelBase*" else engineLabelBase

        val isModeOv = sessionContextModeIdOverride.value != null && sessionContextModeIdOverride.value != activeContextModeId.longValue
        val isLangOv = sessionLanguageOverride.value != null
        val isEngOv = sessionSttProviderOverride.value != null
        val isP1Ov = sessionPhase1ModeOverride.value != null
        val isP2Ov = sessionPhase2Override.value != null

        return EffectivePipelineConfig(
            mode = mode,
            modeId = effModeId,
            modeName = modeName,
            isModeOverridden = isModeOv,
            language = effLang,
            isLanguageOverridden = isLangOv,
            sttProvider = effSttProv,
            sttModel = effSttModel,
            isEngineOverridden = isEngOv,
            isLocalStt = isLocal,
            isHybridStt = isHybrid,
            showPhase1ModeChip = showP1Chip,
            phase1Mode = effP1,
            isPhase1Overridden = isP1Ov,
            phase2Enabled = effP2Enabled,
            phase2Provider = effP2Provider,
            phase2Model = effP2Model,
            isPhase2Overridden = isP2Ov,
            phase2DisplayLabel = p2Label,
            engineDisplayLabel = engineLabel,
            hasAnyOverride = isModeOv || isLangOv || isEngOv || isP1Ov || isP2Ov
        )
    }

    // Legacy synced global defaults (read-only on keyboard; never overwritten from ribbon)
    private val phase1ModeState = mutableStateOf("smart")

    // Selection Action State
    private val selectedTextState = mutableStateOf("")

    // Post-Dictation Contextual Magic Bar
    private val lastDictationState = mutableStateOf<LastDictationInfo?>(null)

    // Mini History Drawer
    private val showHistoryDrawerState = mutableStateOf(false)
    private val recentRecordingsState = mutableStateOf<List<HistoryItem>>(emptyList())
    private val vocabProfilesState = mutableStateOf<List<VocabProfileItem>>(emptyList())
    private val contextModesState = mutableStateOf<List<ContextModeItem>>(emptyList())

    override fun onCreate() {
        super.onCreate()
        SwaralipiBridge.ensureInitialized(this)
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        recorder = AudioRecorder(this)
        syncConfigState()
        loadDataFromRust()
        Log.i(TAG, "SwaralipiInputMethodService (Swaralipi UI) created")
    }

    private fun syncConfigState() {
        activeLanguage.value = SwaralipiConfig.language(this)
        activeContextModeId.longValue = SwaralipiConfig.activeContextModeId(this)
        activeSttProvider.value = SwaralipiConfig.sttProvider(this)
        phase1ModeState.value = SwaralipiConfig.phase1Mode(this)
        darkThemeState.value = SwaralipiConfig.keyboardDarkTheme(this)
    }

    override fun onWindowShown() {
        super.onWindowShown()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        syncConfigState()
        updateSelectedText()
        loadDataFromRust()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            SwaralipiBridge.safeUnloadLocalModel()
        }
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        if (keyboardState.value == VoiceKeyboardState.RECORDING) {
            val durMs = recorder?.elapsedMs() ?: 0L
            cancelRecording()
            if (durMs >= 600L) {
                Toast.makeText(
                    this,
                    "Swaralipi: keyboard closed before finishing — recording cancelled.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        showHistoryDrawerState.value = false
        clearSessionOverrides(includeMode = true)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelRecording()
        recorder = null
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        mViewModelStore.clear()
        Log.i(TAG, "SwaralipiInputMethodService destroyed")
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        updateSelectedText()
    }

    private fun updateSelectedText() {
        try {
            val ic = currentInputConnection
            val sel = ic?.getSelectedText(0)?.toString() ?: ""
            selectedTextState.value = sel
        } catch (_: Throwable) {
            selectedTextState.value = ""
        }
    }

    private fun loadDataFromRust() {
        serviceScope.launch(Dispatchers.IO) {
            try {
                val modes = SwaralipiBridge.fetchContextModes()
                if (modes.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        contextModesState.value = modes
                    }
                }
                val vocabs = SwaralipiBridge.fetchVocabularyProfiles()
                withContext(Dispatchers.Main) {
                    vocabProfilesState.value = vocabs
                }
                val recs = SwaralipiBridge.fetchRecentRecordings(20)
                withContext(Dispatchers.Main) {
                    recentRecordingsState.value = recs
                }
            } catch (t: Throwable) {
                Log.w(TAG, "loadDataFromRust non-fatal", t)
            }
        }
    }

    override fun onCreateInputView(): View {
        window?.window?.decorView?.let { decor ->
            decor.setViewTreeLifecycleOwner(this)
            decor.setViewTreeViewModelStoreOwner(this)
            decor.setViewTreeSavedStateRegistryOwner(this)
        }

        return ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@SwaralipiInputMethodService)
            setViewTreeViewModelStoreOwner(this@SwaralipiInputMethodService)
            setViewTreeSavedStateRegistryOwner(this@SwaralipiInputMethodService)

            setContent {
                val isDark = darkThemeState.value
                val effectivePipeline = resolveEffectivePipeline()
                SwaralipiKeyboardTheme(dark = isDark) {
                    SwaralipiKeyboardScreen(
                        darkTheme = isDark,
                        state = keyboardState.value,
                        deckMode = deckModeState.value,
                        audioAmplitude = audioAmplitudeState.floatValue,
                        elapsedSecs = elapsedSecsState.longValue,
                        livePreviewText = livePreviewState.value,
                        effective = effectivePipeline,
                        vocabEnabled = vocabEnabledState.value,
                        activeVocabProfileId = activeVocabProfileIdState.value,
                        phase2Override = sessionPhase2Override.value,
                        statusMessage = statusMessage.value,
                        selectedText = selectedTextState.value,
                        lastDictation = lastDictationState.value,
                        showHistoryDrawer = showHistoryDrawerState.value,
                        recentRecordings = recentRecordingsState.value,
                        vocabProfiles = vocabProfilesState.value,
                        contextModes = contextModesState.value,
                        onToggleTheme = {
                            val next = !darkThemeState.value
                            darkThemeState.value = next
                            SwaralipiConfig.setKeyboardDarkTheme(this@SwaralipiInputMethodService, next)
                        },
                        onCopyPreview = {
                            val txt = livePreviewState.value.ifBlank { lastDictationState.value?.currentActiveText.orEmpty() }
                            if (txt.isNotBlank()) {
                                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Swaralipi", txt))
                                Toast.makeText(this@SwaralipiInputMethodService, "Copied!", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onResetPreview = {
                            livePreviewState.value = ""
                            statusMessage.value = null
                            elapsedSecsState.longValue = 0L
                            lastDictationState.value = null
                        },
                        onDismissKeyboard = { requestHideSelf(0) },
                        onMicTap = { handleMicToggle() },
                        onToggleDeckMode = {
                            deckModeState.value = if (deckModeState.value == DeckMode.VOICE) DeckMode.TYPING else DeckMode.VOICE
                        },
                        onCharTap = { char ->
                            currentInputConnection?.commitText(char, 1)
                        },
                        onContextModeSelected = { modeId ->
                            // Temporary session Context Mode switch — clear all other overrides so every
                            // chip auto-populates straight from this mode's saved settings.
                            clearSessionOverrides(includeMode = false)
                            sessionContextModeIdOverride.value = if (modeId == activeContextModeId.longValue) null else modeId
                        },
                        onLanguageSelected = { lang ->
                            sessionLanguageOverride.value = lang
                        },
                        onSttEngineSelected = { provider, model ->
                            if (provider == null) {
                                sessionSttProviderOverride.value = null
                                sessionSttModelOverride.value = null
                            } else if (provider == "tinyasr" || provider == "tinyasr_hybrid") {
                                serviceScope.launch(Dispatchers.IO) {
                                    val installed = SwaralipiBridge.isLocalModelInstalled("bn")
                                    withContext(Dispatchers.Main) {
                                        if (installed) {
                                            sessionSttProviderOverride.value = provider
                                            sessionSttModelOverride.value = ""
                                            serviceScope.launch(Dispatchers.IO) {
                                                SwaralipiBridge.safePrewarmLocalModel("bn")
                                            }
                                        } else {
                                            Toast.makeText(
                                                this@SwaralipiInputMethodService,
                                                "Download Bengali TinyASR model in app Settings → Local Models first.",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                }
                            } else {
                                sessionSttProviderOverride.value = provider
                                sessionSttModelOverride.value = model.orEmpty()
                            }
                        },
                        onPhase1ModeToggle = {
                            val current = resolveEffectivePipeline().phase1Mode
                            sessionPhase1ModeOverride.value = if (current == "smart") "verbatim" else "smart"
                        },
                        onVocabToggle = {
                            vocabEnabledState.value = !vocabEnabledState.value
                        },
                        onVocabProfileSelected = { profileId ->
                            activeVocabProfileIdState.value = profileId
                        },
                        onPhase2OverrideSelected = { overrideVal ->
                            sessionPhase2Override.value = overrideVal
                        },
                        onResetSessionOverrides = {
                            clearSessionOverrides(includeMode = true)
                        },
                        onToggleHistoryDrawer = {
                            showHistoryDrawerState.value = !showHistoryDrawerState.value
                            if (showHistoryDrawerState.value) {
                                loadDataFromRust()
                            }
                        },
                        onHistoryItemClicked = { itemText ->
                            currentInputConnection?.commitText(itemText, 1)
                            showHistoryDrawerState.value = false
                        },
                        onTransformSelection = { action ->
                            handleTransformSelection(action)
                        },
                        onSwitchMagicBar = {
                            handleSwitchMagicBar()
                        },
                        onRetryMagicBar = { modeId, prov, model ->
                            handleRetryMagicBar(modeId, prov, model)
                        },
                        onDismissMagicBar = {
                            lastDictationState.value = null
                        },
                        onPunctuationTap = { punct ->
                            currentInputConnection?.commitText(punct, 1)
                        },
                        onMacroAction = { action ->
                            handleMacroAction(action)
                        },
                        onSpace = { handleSpace() },
                        onBackspace = { handleBackspace() },
                        onDeleteWord = { handleDeleteWord() },
                        onAction = { handleAction() },
                        onCursorMoveLeft = { handleCursorMoveLeft() },
                        onCursorMoveRight = { handleCursorMoveRight() },
                        onSwitchKeyboard = { handleSwitchKeyboard() },
                        onOpenKeyboardPicker = { handleOpenKeyboardPicker() },
                        onOpenSettings = { handleOpenSettings() }
                    )
                }
            }
        }
    }

    private fun handleMicToggle() {
        when (keyboardState.value) {
            VoiceKeyboardState.IDLE -> startRecording()
            VoiceKeyboardState.RECORDING -> stopRecordingAndProcess()
            VoiceKeyboardState.PROCESSING -> {}
        }
    }

    private fun startRecording() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Microphone permission required for Swaralipi", Toast.LENGTH_SHORT).show()
            val intent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(intent)
            return
        }

        val r = recorder ?: return
        val eff = resolveEffectivePipeline()
        val isLocal = eff.isLocalStt
        val wantLive = isLocal && SwaralipiConfig.androidLiveTyping(this) && selectedTextState.value.isBlank()

        if (isLocal) {
            serviceScope.launch(Dispatchers.IO) {
                val installed = SwaralipiBridge.isLocalModelInstalled("bn")
                withContext(Dispatchers.Main) {
                    if (!installed) {
                        statusMessage.value = "TinyASR bn model not installed"
                        Toast.makeText(
                            this@SwaralipiInputMethodService,
                            "TinyASR বাংলা মডেল ডাউনলোড করা নেই — Settings → Local Models থেকে ডাউনলোড করুন।",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        beginRecordingInternal(r, wantLive, eff.language)
                    }
                }
            }
        } else {
            beginRecordingInternal(r, false, eff.language)
        }
    }

    private fun beginRecordingInternal(r: AudioRecorder, enableLiveStream: Boolean, effLang: String) {
        livePreviewState.value = ""
        elapsedSecsState.longValue = 0L
        liveStreamingActive = false

        var chunkCallback: ((ByteArray) -> Unit)? = null
        if (enableLiveStream) {
            val lang = effLang.let { if (it == "auto") "bn" else it }
            val channel = Channel<ByteArray>(capacity = Channel.UNLIMITED)
            liveChunkChannel = channel
            liveStreamingActive = true
            chunkCallback = { bytes -> channel.trySend(bytes) }
            liveWorkerJob = serviceScope.launch(Dispatchers.IO) {
                val ok = SwaralipiBridge.safeStartLiveLocalSession(lang, emptyList())
                if (!ok) {
                    liveStreamingActive = false
                    return@launch
                }
                for (chunk in channel) {
                    val preview = SwaralipiBridge.safePushLiveAudioChunk(chunk, AudioRecorder.SAMPLE_RATE_HZ)
                    if (preview.isNotBlank()) {
                        withContext(Dispatchers.Main) {
                            livePreviewState.value = preview
                            if (keyboardState.value == VoiceKeyboardState.RECORDING) {
                                currentInputConnection?.setComposingText(preview, 1)
                            }
                        }
                    }
                }
            }
        }

        val started = r.start(chunkCallback)
        if (started) {
            keyboardState.value = VoiceKeyboardState.RECORDING
            val sel = selectedTextState.value
            statusMessage.value = if (sel.isNotBlank()) "Speak command for selection…" else "Tap to stop and process"
            serviceScope.launch {
                val startMs = System.currentTimeMillis()
                while (keyboardState.value == VoiceKeyboardState.RECORDING) {
                    audioAmplitudeState.floatValue = recorder?.amplitude ?: 0f
                    elapsedSecsState.longValue = (System.currentTimeMillis() - startMs) / 1000L
                    delay(50)
                }
                audioAmplitudeState.floatValue = 0f
            }
        } else {
            liveChunkChannel?.close()
            liveChunkChannel = null
            liveWorkerJob?.cancel()
            liveWorkerJob = null
            liveStreamingActive = false
            statusMessage.value = "Could not start mic"
            Toast.makeText(this, "Microphone unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopRecordingAndProcess() {
        val r = recorder ?: return
        keyboardState.value = VoiceKeyboardState.PROCESSING
        audioAmplitudeState.floatValue = 0f
        statusMessage.value = "Cleaning up your transcript"

        val selected = selectedTextState.value
        val eff = resolveEffectivePipeline()
        val vEnabled = vocabEnabledState.value
        val vId = activeVocabProfileIdState.value
        val wasLive = liveStreamingActive
        val ch = liveChunkChannel
        val worker = liveWorkerJob
        liveChunkChannel = null
        liveWorkerJob = null
        liveStreamingActive = false

        serviceScope.launch {
            val durMs = r.elapsedMs()
            val peak = r.peakAmplitude
            val pcm = withContext(Dispatchers.IO) {
                r.stopRawPcm()
            }

            // Finish any active TinyASR live streaming session cleanly (zero double-transcription).
            var preTranscribed = ""
            if (wasLive) {
                ch?.close()
                withContext(Dispatchers.IO) {
                    worker?.join()
                    preTranscribed = SwaralipiBridge.safeFinishLiveLocalSession()
                }
            }

            if ((pcm == null || pcm.isEmpty() || durMs < 350L || peak < 0.008f) && preTranscribed.isBlank()) {
                currentInputConnection?.finishComposingText()
                keyboardState.value = VoiceKeyboardState.IDLE
                statusMessage.value = "Too short or silent — try again"
                return@launch
            }

            val options = ProcessAudioOptions(
                language = eff.language,
                contextModeId = eff.modeId,
                phase1Mode = eff.phase1Mode,
                vocabEnabled = vEnabled,
                vocabProfileId = vId,
                phase2Enabled = eff.phase2Enabled,
                phase2Provider = eff.phase2Provider,
                phase2Model = eff.phase2Model,
                selectedText = if (selected.isNotBlank()) selected else null,
                sttProvider = eff.sttProvider,
                sttModel = eff.sttModel.ifBlank { null },
                hybridCleanupEnabled = if (eff.isLocalStt) eff.isHybridStt else false,
                preTranscribedText = preTranscribed.ifBlank { null },
                appPkg = currentInputEditorInfo?.packageName ?: "android.ime",
                appName = "Swaralipi Keyboard"
            )

            val resJson = withContext(Dispatchers.IO) {
                try {
                    SwaralipiBridge.processVoiceAudioWithOptions(
                        pcm ?: ByteArray(0),
                        AudioRecorder.SAMPLE_RATE_HZ,
                        options.toJson()
                    )
                } catch (t: Throwable) {
                    Log.e(TAG, "processVoiceAudioWithOptions failed", t)
                    "{}"
                }
            }

            val result = ProcessAudioResult.fromJson(resJson)

            if (result.activeText.isNotBlank()) {
                val ic = currentInputConnection
                if (wasLive) {
                    // Replace live composing span atomically in one step (no word-by-word backspace!).
                    ic?.setComposingText(result.activeText, 1)
                    ic?.finishComposingText()
                } else {
                    ic?.commitText(result.activeText, 1)
                }
                livePreviewState.value = result.activeText
                statusMessage.value = null

                lastDictationState.value = LastDictationInfo(
                    recordingId = result.recordingId,
                    phase1RawText = result.phase1RawText,
                    phase2ProcessedText = result.phase2ProcessedText,
                    currentActiveText = result.activeText,
                    transcriptionTryId = result.transcriptionTryId,
                    lastInsertedLength = result.activeText.length
                )
            } else {
                currentInputConnection?.finishComposingText()
                val errMsg = result.error.ifBlank { "No speech detected (or check API keys)" }
                statusMessage.value = errMsg
                Toast.makeText(this@SwaralipiInputMethodService, "Swaralipi: $errMsg", Toast.LENGTH_LONG).show()
            }

            keyboardState.value = VoiceKeyboardState.IDLE
            updateSelectedText()
        }
    }

    private fun handleTransformSelection(action: String) {
        val selected = selectedTextState.value
        if (selected.isBlank()) return

        keyboardState.value = VoiceKeyboardState.PROCESSING
        statusMessage.value = "Transforming with AI…"

        serviceScope.launch {
            val transformed = withContext(Dispatchers.IO) {
                try {
                    SwaralipiBridge.transformSelectedText(selected, action, null)
                } catch (t: Throwable) {
                    Log.e(TAG, "transformSelectedText failed", t)
                    selected
                }
            }

            if (transformed.isNotBlank()) {
                currentInputConnection?.commitText(transformed, 1)
                livePreviewState.value = transformed
                statusMessage.value = null
            } else {
                statusMessage.value = "Transform failed"
            }

            keyboardState.value = VoiceKeyboardState.IDLE
            updateSelectedText()
        }
    }

    private fun replaceLastInsertedSafely(last: LastDictationInfo, nextText: String): Boolean {
        val ic = currentInputConnection ?: return false
        val before = ic.getTextBeforeCursor(last.lastInsertedLength, 0)?.toString().orEmpty()
        if (before != last.currentActiveText) {
            Toast.makeText(this, "Cursor moved — copied replacement to clipboard instead.", Toast.LENGTH_SHORT).show()
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Swaralipi", nextText))
            return false
        }
        ic.deleteSurroundingText(last.lastInsertedLength, 0)
        ic.commitText(nextText, 1)
        return true
    }

    private fun handleSwitchMagicBar() {
        val last = lastDictationState.value ?: return

        val nextText = if (last.currentActiveText == last.phase2ProcessedText && last.phase1RawText.isNotBlank()) {
            last.phase1RawText
        } else if (last.phase2ProcessedText.isNotBlank()) {
            last.phase2ProcessedText
        } else {
            return
        }

        if (replaceLastInsertedSafely(last, nextText)) {
            last.currentActiveText = nextText
            last.lastInsertedLength = nextText.length
            livePreviewState.value = nextText
            lastDictationState.value = last.copy()
        }
    }

    private fun handleRetryMagicBar(modeId: Long, provider: String?, model: String?) {
        val last = lastDictationState.value ?: return

        keyboardState.value = VoiceKeyboardState.PROCESSING
        statusMessage.value = "Re-trying with ${model ?: provider ?: "AI"}…"

        serviceScope.launch {
            val newText = withContext(Dispatchers.IO) {
                try {
                    SwaralipiBridge.rerunPhase2(
                        last.recordingId,
                        last.transcriptionTryId,
                        modeId,
                        provider,
                        model,
                        null
                    )
                } catch (t: Throwable) {
                    Log.e(TAG, "rerunPhase2 failed", t)
                    ""
                }
            }

            if (newText.isNotBlank()) {
                if (replaceLastInsertedSafely(last, newText)) {
                    last.currentActiveText = newText
                    last.phase2ProcessedText = newText
                    last.lastInsertedLength = newText.length
                    livePreviewState.value = newText
                    lastDictationState.value = last.copy()
                }
                statusMessage.value = null
            } else {
                statusMessage.value = "Re-try failed"
            }

            keyboardState.value = VoiceKeyboardState.IDLE
        }
    }

    private fun handleMacroAction(action: String) {
        val ic = currentInputConnection ?: return
        when (action) {
            "Undo" -> ic.performContextMenuAction(android.R.id.undo)
            "Redo" -> ic.performContextMenuAction(android.R.id.redo)
            "Cut" -> ic.performContextMenuAction(android.R.id.cut)
            "Copy" -> ic.performContextMenuAction(android.R.id.copy)
            "Paste" -> ic.performContextMenuAction(android.R.id.paste)
            "Select All" -> ic.performContextMenuAction(android.R.id.selectAll)
            "Del Word" -> handleDeleteWord()
        }
    }

    private fun handleDeleteWord() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            return
        }
        val before = ic.getTextBeforeCursor(50, 0)?.toString() ?: ""
        if (before.isEmpty()) {
            ic.deleteSurroundingText(1, 0)
            return
        }
        var trimEnd = before.length
        while (trimEnd > 0 && before[trimEnd - 1].isWhitespace()) {
            trimEnd--
        }
        while (trimEnd > 0 && !before[trimEnd - 1].isWhitespace()) {
            trimEnd--
        }
        val toDelete = before.length - trimEnd
        if (toDelete > 0) {
            ic.deleteSurroundingText(toDelete, 0)
        } else {
            ic.deleteSurroundingText(1, 0)
        }
    }

    private fun handleCursorMoveLeft() {
        val ic = currentInputConnection ?: return
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT))
    }

    private fun handleCursorMoveRight() {
        val ic = currentInputConnection ?: return
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
    }

    private fun cancelRecording() {
        liveChunkChannel?.close()
        liveChunkChannel = null
        liveWorkerJob?.cancel()
        liveWorkerJob = null
        if (liveStreamingActive) {
            liveStreamingActive = false
            serviceScope.launch(Dispatchers.IO) {
                SwaralipiBridge.safeCancelLiveLocalSession()
            }
            currentInputConnection?.finishComposingText()
        }
        try {
            recorder?.cancel()
        } catch (_: Throwable) {}
        keyboardState.value = VoiceKeyboardState.IDLE
        audioAmplitudeState.floatValue = 0f
        elapsedSecsState.longValue = 0L
        statusMessage.value = null
    }

    private fun handleSpace() {
        currentInputConnection?.commitText(" ", 1)
    }

    private fun handleBackspace() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (selected.isNullOrEmpty()) {
            ic.deleteSurroundingText(1, 0)
        } else {
            ic.commitText("", 1)
        }
    }

    private fun handleAction() {
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val actionId = info.imeOptions and EditorInfo.IME_MASK_ACTION
        if (actionId != EditorInfo.IME_ACTION_NONE && actionId != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(actionId)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    private fun handleSwitchKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val windowToken = window?.window?.attributes?.token

        // 1-tap direct switch back to Gboard whenever enabled on device.
        try {
            val gboard = imm?.enabledInputMethodList?.firstOrNull { info ->
                info.packageName != packageName &&
                    (info.packageName == "com.google.android.inputmethod.latin" ||
                        info.packageName.startsWith("com.google.android.inputmethod"))
            }
            if (gboard != null) {
                switchInputMethod(gboard.id)
                return
            }
        } catch (t: Throwable) {
            Log.w(TAG, "direct Gboard switch failed — falling back to previous IME", t)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (!switchToPreviousInputMethod()) {
                if (windowToken != null && imm != null) {
                    imm.switchToNextInputMethod(windowToken, false)
                } else {
                    imm?.showInputMethodPicker()
                }
            }
        } else {
            if (windowToken != null && imm != null) {
                imm.switchToNextInputMethod(windowToken, false)
            } else {
                imm?.showInputMethodPicker()
            }
        }
    }

    private fun handleOpenKeyboardPicker() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showInputMethodPicker()
    }

    private fun handleOpenSettings() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(intent)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Compose Keyboard UI
// ─────────────────────────────────────────────────────────────────────────────

// ─────────────────────────────────────────────────────────────────────────────
// Swaralipi v0 Design System Palette (D:\Software Projects\swaralipi-keyboard-design)
// ─────────────────────────────────────────────────────────────────────────────

private data class SwaralipiPalette(
    val bg: Color,
    val panel: Color,
    val previewBg: Color,
    val border: Color,
    val key: Color,
    val outerDeck: Color,
    val navBg: Color,
    val ink: Color,
    val muted: Color,
    val accent: Color,
    val activeBg: Color,
    val activeInk: Color,
    val recording: Color,
    val processing: Color,
    val waveBar: Color
)

private val DarkSwaralipi = SwaralipiPalette(
    bg = Color(0xFF1D1D20),
    panel = Color(0xFF29292D),
    previewBg = Color(0xFF252528),
    border = Color(0xFF3A393D),
    key = Color(0xFF36363B),
    outerDeck = Color(0xFF171719),
    navBg = Color(0xFF111114),
    ink = Color(0xFFF7F3EE),
    muted = Color(0xFF9D9894),
    accent = Color(0xFFD7835D),
    activeBg = Color(0xFF433338),
    activeInk = Color(0xFFD7835D),
    recording = Color(0xFFB64F40),
    processing = Color(0xFF80635A),
    waveBar = Color(0xFFAD6450)
)

private val LightSwaralipi = SwaralipiPalette(
    bg = Color(0xFFF8F5F1),
    panel = Color(0xFFFFFFFF),
    previewBg = Color(0xFFFFFDFB),
    border = Color(0xFFE0DAD3),
    key = Color(0xFFFFFDFB),
    outerDeck = Color(0xFFE5E0DA),
    navBg = Color(0xFFD7D1CB),
    ink = Color(0xFF2C2927),
    muted = Color(0xFF6B6560),
    accent = Color(0xFFD7835D),
    activeBg = Color(0xFFF3DDD4),
    activeInk = Color(0xFFA9583D),
    recording = Color(0xFFB64F40),
    processing = Color(0xFF80635A),
    waveBar = Color(0xFFAD6450)
)

@Composable
fun SwaralipiKeyboardTheme(dark: Boolean = true, content: @Composable () -> Unit) {
    val p = if (dark) DarkSwaralipi else LightSwaralipi
    val colorScheme = if (dark) {
        darkColorScheme(
            primary = p.accent,
            onPrimary = Color.White,
            primaryContainer = p.activeBg,
            onPrimaryContainer = p.activeInk,
            secondaryContainer = p.activeBg,
            onSecondaryContainer = p.activeInk,
            surface = p.bg,
            onSurface = p.ink,
            surfaceVariant = p.panel,
            onSurfaceVariant = p.muted,
            error = p.recording
        )
    } else {
        lightColorScheme(
            primary = p.accent,
            onPrimary = Color.White,
            primaryContainer = p.activeBg,
            onPrimaryContainer = p.activeInk,
            secondaryContainer = p.activeBg,
            onSecondaryContainer = p.activeInk,
            surface = p.bg,
            onSurface = p.ink,
            surfaceVariant = p.panel,
            onSurfaceVariant = p.muted,
            error = p.recording
        )
    }

    MaterialTheme(colorScheme = colorScheme, content = content)
}

@Composable
fun SwaralipiKeyboardScreen(
    darkTheme: Boolean,
    state: VoiceKeyboardState,
    deckMode: DeckMode,
    audioAmplitude: Float,
    elapsedSecs: Long,
    livePreviewText: String,
    effective: EffectivePipelineConfig,
    vocabEnabled: Boolean,
    activeVocabProfileId: Long?,
    phase2Override: String?,
    statusMessage: String?,
    selectedText: String,
    lastDictation: LastDictationInfo?,
    showHistoryDrawer: Boolean,
    recentRecordings: List<HistoryItem>,
    vocabProfiles: List<VocabProfileItem>,
    contextModes: List<ContextModeItem>,
    onToggleTheme: () -> Unit,
    onCopyPreview: () -> Unit,
    onResetPreview: () -> Unit,
    onDismissKeyboard: () -> Unit,
    onMicTap: () -> Unit,
    onToggleDeckMode: () -> Unit,
    onCharTap: (String) -> Unit,
    onContextModeSelected: (Long) -> Unit,
    onLanguageSelected: (String?) -> Unit,
    onSttEngineSelected: (String?, String?) -> Unit,
    onPhase1ModeToggle: () -> Unit,
    onVocabToggle: () -> Unit,
    onVocabProfileSelected: (Long?) -> Unit,
    onPhase2OverrideSelected: (String?) -> Unit,
    onResetSessionOverrides: () -> Unit,
    onToggleHistoryDrawer: () -> Unit,
    onHistoryItemClicked: (String) -> Unit,
    onTransformSelection: (String) -> Unit,
    onSwitchMagicBar: () -> Unit,
    onRetryMagicBar: (Long, String?, String?) -> Unit,
    onDismissMagicBar: () -> Unit,
    onPunctuationTap: (String) -> Unit,
    onMacroAction: (String) -> Unit,
    onSpace: () -> Unit,
    onBackspace: () -> Unit,
    onDeleteWord: () -> Unit,
    onAction: () -> Unit,
    onCursorMoveLeft: () -> Unit,
    onCursorMoveRight: () -> Unit,
    onSwitchKeyboard: () -> Unit,
    onOpenKeyboardPicker: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val p = if (darkTheme) DarkSwaralipi else LightSwaralipi
    val context = LocalContext.current
    val density = LocalDensity.current
    // Exact physical 8 mm clearance at the bottom across all devices & all tabs.
    val bottomGap8mm = remember(density, context) {
        with(density) {
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_MM,
                8f,
                context.resources.displayMetrics
            ).toDp()
        }
    }
    // Single fixed height shared across Voice Deck, Typing Deck, and History Drawer.
    val fixedDeckHeight = 304.dp

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = p.bg
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.Bottom,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(fixedDeckHeight)
            ) {
                if (showHistoryDrawer) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        MiniHistoryDrawer(
                            recordings = recentRecordings,
                            onItemClick = onHistoryItemClicked,
                            onSwitchKeyboard = onSwitchKeyboard,
                            onClose = onToggleHistoryDrawer
                        )
                    }
                } else if (deckMode == DeckMode.VOICE) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            // ── 1. Compact Control Ribbon (single row, zero redundant brand header or preview box) ──
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(modifier = Modifier.weight(1f)) {
                                    LiveControlRibbon(
                                        deckMode = deckMode,
                                        onToggleDeckMode = onToggleDeckMode,
                                        effective = effective,
                                        vocabEnabled = vocabEnabled,
                                        activeVocabProfileId = activeVocabProfileId,
                                        phase2Override = phase2Override,
                                        vocabProfiles = vocabProfiles,
                                        contextModes = contextModes,
                                        onContextModeSelected = onContextModeSelected,
                                        onLanguageSelected = onLanguageSelected,
                                        onSttEngineSelected = onSttEngineSelected,
                                        onPhase1ModeToggle = onPhase1ModeToggle,
                                        onVocabToggle = onVocabToggle,
                                        onVocabProfileSelected = onVocabProfileSelected,
                                        onPhase2OverrideSelected = onPhase2OverrideSelected,
                                        onResetSessionOverrides = onResetSessionOverrides,
                                        onToggleHistoryDrawer = onToggleHistoryDrawer
                                    )
                                }
                                // Theme toggle (single dedicated button)
                                SwaralipiHeaderIconButton(
                                    p,
                                    label = if (darkTheme) "☀" else "☾",
                                    onClick = onToggleTheme
                                )
                            }

                            // ── 2. Dynamic Selection / Post-Dictation Bars ──
                            if (selectedText.isNotBlank()) {
                                Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
                                    SelectionActionBar(
                                        selectedText = selectedText,
                                        onTransform = onTransformSelection
                                    )
                                }
                            }
                            if (lastDictation != null) {
                                Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
                                    PostDictationMagicBar(
                                        last = lastDictation,
                                        contextModes = contextModes,
                                        onSwitch = onSwitchMagicBar,
                                        onRetry = onRetryMagicBar,
                                        onDismiss = onDismissMagicBar
                                    )
                                }
                            }
                        }

                        // ── 3. Center Hero Row (absorbs height evenly so bottom bar stays pinned!) ──
                        val sideAlpha by animateFloatAsState(
                            targetValue = if (state == VoiceKeyboardState.RECORDING) 0.55f else 1f,
                            animationSpec = tween(220),
                            label = "sideAlpha"
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                // Left Flank (Type Deck + History — single occurrence, zero duplicates)
                                Column(
                                    modifier = Modifier.alpha(sideAlpha),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    SwaralipiSideActionPill(
                                        p = p,
                                        onClick = onToggleDeckMode
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Keyboard,
                                            contentDescription = "Switch to Typing Deck",
                                            tint = p.ink,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    SwaralipiSideActionPill(
                                        p = p,
                                        onClick = onToggleHistoryDrawer
                                    ) {
                                        Text(text = "🕒", fontSize = 15.sp, color = p.ink)
                                    }
                                }

                                // Center: Circular Mic (IDLE, no logo) -> Expands smoothly into Logo + Live Wave Pill (RECORDING)
                                MorphingVoicePillButton(
                                    palette = p,
                                    state = state,
                                    audioAmplitude = audioAmplitude,
                                    elapsedSecs = elapsedSecs,
                                    onMicTap = onMicTap
                                )

                                // Right Flank (Hold-to-Delete Backspace + Enter/Send)
                                Column(
                                    modifier = Modifier.alpha(sideAlpha),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    RepeatingBackspacePill(
                                        p = p,
                                        modifier = Modifier.size(46.dp),
                                        cornerRadius = 14.dp,
                                        onBackspace = onBackspace,
                                        onDeleteWord = onDeleteWord
                                    )
                                    SwaralipiSideActionPill(
                                        p = p,
                                        containerColor = p.accent,
                                        onClick = onAction
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Send,
                                            contentDescription = "Enter / Send",
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            val p2Summary = effective.phase2DisplayLabel.removePrefix("P2: ").removeSuffix("*")
                            val captionText = when {
                                statusMessage != null && state == VoiceKeyboardState.IDLE -> statusMessage
                                state == VoiceKeyboardState.RECORDING -> "Listening (${effective.engineDisplayLabel}) · Tap pill to stop"
                                state == VoiceKeyboardState.PROCESSING -> "Finishing (${if (effective.phase2Enabled) p2Summary else effective.engineDisplayLabel})…"
                                else -> buildString {
                                    append(effective.engineDisplayLabel.removeSuffix("*"))
                                    append(" · P2 ")
                                    append(p2Summary)
                                    if (effective.hasAnyOverride) append(" · Temp")
                                }
                            }
                            Text(
                                text = captionText,
                                color = if (state == VoiceKeyboardState.RECORDING || statusMessage != null || effective.hasAnyOverride) p.accent else p.muted,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // ── 4. Bottom Deck pinned right above the 8 mm bottom gap ──
                        var spaceDragAccum by remember { mutableFloatStateOf(0f) }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(p.outerDeck)
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                listOf("।", "?", "!", ",", ".").forEach { punct ->
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(34.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(p.key)
                                            .clickable { onPunctuationTap(punct) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = punct,
                                            color = p.ink,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // 1-tap Gboard Switcher (Long-press opens full IME picker)
                                Box(
                                    modifier = Modifier
                                        .width(64.dp)
                                        .height(44.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(p.key)
                                        .border(1.dp, p.accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                        .pointerInput(Unit) {
                                            detectTapGestures(
                                                onTap = { onSwitchKeyboard() },
                                                onLongPress = { onOpenKeyboardPicker() }
                                            )
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Language,
                                            contentDescription = "Back to Gboard",
                                            tint = p.accent,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Text(
                                            text = "G",
                                            color = p.ink,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                // Swipe-cursor Spacebar
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(44.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(p.key)
                                        .pointerInput(Unit) {
                                            detectHorizontalDragGestures(
                                                onDragStart = { spaceDragAccum = 0f },
                                                onHorizontalDrag = { _, dragAmount ->
                                                    spaceDragAccum += dragAmount
                                                    val thresholdPx = 28f
                                                    while (spaceDragAccum > thresholdPx) {
                                                        onCursorMoveRight()
                                                        spaceDragAccum -= thresholdPx
                                                    }
                                                    while (spaceDragAccum < -thresholdPx) {
                                                        onCursorMoveLeft()
                                                        spaceDragAccum += thresholdPx
                                                    }
                                                }
                                            )
                                        }
                                        .clickable { onSpace() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Space  ⇄",
                                        color = p.muted,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }

                                // App Settings (single occurrence)
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(p.key)
                                        .clickable { onOpenSettings() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = "Settings",
                                        tint = p.ink,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Deck B: Full Virtual Typing Deck (exact same height & anchored directly above 8 mm gap!)
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(p.outerDeck)
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.Bottom
                    ) {
                        TypingDeckView(
                            onCharTap = onCharTap,
                            onSpace = onSpace,
                            onBackspace = onBackspace,
                            onDeleteWord = onDeleteWord,
                            onAction = onAction,
                            onCursorMoveLeft = onCursorMoveLeft,
                            onCursorMoveRight = onCursorMoveRight,
                            onSwitchKeyboard = onSwitchKeyboard,
                            onOpenKeyboardPicker = onOpenKeyboardPicker,
                            onVoiceTap = {
                                onToggleDeckMode()
                                if (state == VoiceKeyboardState.IDLE) {
                                    onMicTap()
                                }
                            }
                        )
                    }
                }
            }

            // Dedicated 8 mm bottom empty spacer on all tabs so nothing sits under system controls
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(bottomGap8mm)
                    .background(p.outerDeck)
            )
        }
    }
}

@Composable
private fun SwaralipiSideActionPill(
    p: SwaralipiPalette,
    containerColor: Color = p.panel,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(46.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(containerColor)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/// Reusable hold-to-delete Backspace button:
/// - Tap = delete 1 char immediately
/// - Hold >= 350ms = repeat every 52ms
/// - Hold >= 1.4s = accelerate to whole-word deletion!
@Composable
private fun RepeatingBackspacePill(
    p: SwaralipiPalette,
    modifier: Modifier = Modifier,
    cornerRadius: androidx.compose.ui.unit.Dp = 8.dp,
    onBackspace: () -> Unit,
    onDeleteWord: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(if (pressed) p.activeBg else p.panel)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        try { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) } catch (_: Throwable) {}
                        onBackspace()
                        val repeatJob = scope.launch {
                            delay(350L)
                            var count = 0
                            while (pressed) {
                                count++
                                if (count >= 18) {
                                    onDeleteWord()
                                    delay(95L)
                                } else {
                                    onBackspace()
                                    delay(52L)
                                }
                            }
                        }
                        try {
                            tryAwaitRelease()
                        } finally {
                            pressed = false
                            repeatJob.cancel()
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.Backspace,
            contentDescription = "Backspace (hold to delete)",
            tint = if (pressed) p.activeInk else p.ink,
            modifier = Modifier.size(19.dp)
        )
    }
}

/// Exact user-specified morphing voice pill button:
/// - IDLE: circular terracotta mic button (NO logo shown)
/// - RECORDING: smoothly expands into a pill — Left ~1/3 reveals animated Swaralipi logo,
///   Right ~2/3 runs a smooth audio-reactive Canvas sine wave (loud=tall, soft=gentle, silence=sleepy calm) + live timer!
/// - PROCESSING: sleek pill with animated rotating terracotta arc + logo.
@Composable
private fun MorphingVoicePillButton(
    palette: SwaralipiPalette,
    state: VoiceKeyboardState,
    audioAmplitude: Float,
    elapsedSecs: Long,
    onMicTap: () -> Unit
) {
    val targetWidth = when (state) {
        VoiceKeyboardState.IDLE -> 66.dp
        VoiceKeyboardState.RECORDING -> 218.dp
        VoiceKeyboardState.PROCESSING -> 152.dp
    }
    val pillWidth by animateDpAsState(
        targetValue = targetWidth,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "pillWidth"
    )
    val bgColor by animateColorAsState(
        targetValue = when (state) {
            VoiceKeyboardState.IDLE -> palette.accent
            VoiceKeyboardState.RECORDING -> Color(0xFF1A171C)
            VoiceKeyboardState.PROCESSING -> palette.processing
        },
        animationSpec = tween(240),
        label = "pillBg"
    )
    val logoAlpha by animateFloatAsState(
        targetValue = if (state == VoiceKeyboardState.IDLE) 0f else 1f,
        animationSpec = tween(240),
        label = "logoAlpha"
    )
    val logoScale by animateFloatAsState(
        targetValue = if (state == VoiceKeyboardState.IDLE) 0.4f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
        label = "logoScale"
    )
    // Perceptual nonlinear energy boost so soft speech still creates lively, glowing rays!
    val boostedTarget = if (state == VoiceKeyboardState.RECORDING) {
        val raw = audioAmplitude.coerceIn(0f, 1f)
        val perceptual = Math.pow(raw.toDouble(), 0.45).toFloat()
        (0.16f + perceptual * 0.84f).coerceIn(0.16f, 1f)
    } else 0f
    val smoothAmp by animateFloatAsState(
        targetValue = boostedTarget,
        animationSpec = tween(durationMillis = 55, easing = FastOutSlowInEasing),
        label = "smoothAmp"
    )

    val inf = rememberInfiniteTransition(label = "voiceWavePhase")
    val wavePhase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(780, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wavePhase"
    )
    val colorPhase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "colorPhase"
    )
    val spinDeg by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1050, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "spinDeg"
    )
    val idleBreath by inf.animateFloat(
        initialValue = 1f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(1150, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "idleBreath"
    )

    val glowPalette = remember {
        listOf(
            Color(0xFFFF7F5C), // warm coral
            Color(0xFFFFBA66), // amber gold
            Color(0xFFED6FA5), // soft rose
            Color(0xFF8C8CF5), // soft iris glow
            Color(0xFF56CFC6), // teal shimmer
            Color(0xFFFF8E6E)  // terracotta highlight
        )
    }

    val borderBrush = if (state == VoiceKeyboardState.RECORDING) {
        val shift = ((kotlin.math.sin(colorPhase.toDouble()) + 1.0) * 0.5).toFloat()
        Brush.horizontalGradient(
            colors = listOf(
                glowPalette[0].copy(alpha = 0.72f + smoothAmp * 0.28f),
                glowPalette[1].copy(alpha = 0.65f + shift * 0.35f),
                glowPalette[2].copy(alpha = 0.65f + (1f - shift) * 0.35f),
                glowPalette[4].copy(alpha = 0.65f + smoothAmp * 0.35f)
            )
        )
    } else {
        Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent))
    }

    Box(contentAlignment = Alignment.Center) {
        if (state == VoiceKeyboardState.IDLE) {
            Box(
                modifier = Modifier
                    .size(78.dp)
                    .scale(idleBreath)
                    .clip(CircleShape)
                    .background(palette.accent.copy(alpha = 0.16f))
            )
        } else if (state == VoiceKeyboardState.RECORDING) {
            // Soft outer multi-color glow aura radiating dynamically with speech energy
            Box(
                modifier = Modifier
                    .width(pillWidth + (10f + smoothAmp * 16f).dp)
                    .height((74f + smoothAmp * 10f).dp)
                    .clip(RoundedCornerShape(42.dp))
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                glowPalette[0].copy(alpha = 0.16f + smoothAmp * 0.22f),
                                glowPalette[1].copy(alpha = 0.12f + smoothAmp * 0.18f),
                                glowPalette[2].copy(alpha = 0.14f + smoothAmp * 0.20f),
                                glowPalette[4].copy(alpha = 0.14f + smoothAmp * 0.20f)
                            )
                        )
                    )
            )
        }
        Surface(
            modifier = Modifier
                .width(pillWidth)
                .height(66.dp)
                .clip(RoundedCornerShape(33.dp))
                .border(
                    width = if (state == VoiceKeyboardState.RECORDING) 1.6.dp else 0.dp,
                    brush = borderBrush,
                    shape = RoundedCornerShape(33.dp)
                )
                .clickable { onMicTap() },
            shape = RoundedCornerShape(33.dp),
            color = bgColor,
            shadowElevation = if (state == VoiceKeyboardState.RECORDING) 12.dp else 9.dp
        ) {
            when (state) {
                VoiceKeyboardState.IDLE -> {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = "Tap to talk",
                            tint = Color.White,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
                VoiceKeyboardState.RECORDING -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 8.dp, end = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Left ~1/3: Swaralipi Logo with subtle reactive pulse halo
                        Box(
                            modifier = Modifier.weight(0.95f),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size((42f + smoothAmp * 8f).dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.radialGradient(
                                            colors = listOf(
                                                glowPalette[0].copy(alpha = 0.35f + smoothAmp * 0.30f),
                                                Color.Transparent
                                            )
                                        )
                                    )
                            )
                            Image(
                                painter = painterResource(id = R.drawable.swaralipi_logo),
                                contentDescription = "Swaralipi listening",
                                modifier = Modifier
                                    .size(36.dp)
                                    .scale(logoScale + smoothAmp * 0.12f)
                                    .alpha(logoAlpha)
                                    .clip(CircleShape)
                            )
                        }

                        // Right ~2/3: Vibrant multi-ray glowing equalizer + harmonic ribbons + timer
                        Box(
                            modifier = Modifier
                                .weight(2.05f)
                                .height(50.dp)
                                .padding(start = 2.dp, end = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Canvas(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                            ) {
                                val w = size.width
                                val h = size.height
                                val mid = h / 2f
                                val maxRayH = h - 4f
                                val rayCount = 18
                                val stepX = w / rayCount
                                val coreW = (stepX * 0.42f).coerceIn(2.6f, 4.5f)
                                val speed = 1.25f + smoothAmp * 1.9f

                                // 1. Layered glowing multi-color vertical energy rays
                                for (i in 0 until rayCount) {
                                    val t = i.toFloat() / (rayCount - 1).toFloat()
                                    val env = kotlin.math.sin(t * Math.PI).toFloat().coerceAtLeast(0.20f)
                                    val w1 = kotlin.math.abs(
                                        kotlin.math.sin(i * 0.72 + wavePhase * speed).toFloat()
                                    )
                                    val w2 = kotlin.math.abs(
                                        kotlin.math.sin(i * 1.35 - wavePhase * (speed * 0.78) + colorPhase).toFloat()
                                    )
                                    val pulseFactor = 0.22f + (w1 * 0.62f + w2 * 0.38f) * (0.38f + smoothAmp * 1.15f)
                                    val rayH = (4.5f + maxRayH * env * pulseFactor).coerceIn(4.5f, maxRayH)
                                    val cx = stepX * (i + 0.5f)
                                    val topY = mid - rayH / 2f

                                    val cIdx = ((t * (glowPalette.size - 1)) +
                                        (kotlin.math.sin(colorPhase.toDouble()) * 0.5 + 0.5)).toFloat()
                                    val baseColor = glowPalette[cIdx.toInt().coerceIn(0, glowPalette.lastIndex)]

                                    // Soft wide translucent glow aura behind each ray
                                    drawRoundRect(
                                        color = baseColor.copy(alpha = (0.18f + smoothAmp * 0.22f).coerceIn(0.18f, 0.42f)),
                                        topLeft = Offset(cx - coreW * 1.15f, (topY - 2f).coerceAtLeast(0f)),
                                        size = Size(coreW * 2.3f, (rayH + 4f).coerceAtMost(h)),
                                        cornerRadius = CornerRadius(coreW * 1.2f, coreW * 1.2f)
                                    )
                                    // Crisp vibrant ray core
                                    drawRoundRect(
                                        brush = Brush.verticalGradient(
                                            colors = listOf(
                                                Color.White.copy(alpha = 0.72f + smoothAmp * 0.28f),
                                                baseColor.copy(alpha = 0.85f + smoothAmp * 0.15f),
                                                baseColor.copy(alpha = 0.55f)
                                            ),
                                            startY = topY,
                                            endY = topY + rayH
                                        ),
                                        topLeft = Offset(cx - coreW / 2f, topY),
                                        size = Size(coreW, rayH),
                                        cornerRadius = CornerRadius(coreW / 2f, coreW / 2f)
                                    )
                                }

                                // 2. Subtle flowing glowing harmonic ribbon weaving across the rays
                                val ribbon1 = Path()
                                val ribbon2 = Path()
                                val ampRibbon = (3f + smoothAmp * (mid - 4f)).coerceIn(3f, mid - 2f)
                                val steps = 34
                                for (s in 0..steps) {
                                    val t = s.toFloat() / steps.toFloat()
                                    val x = t * w
                                    val env = kotlin.math.sin(t * Math.PI).toFloat()
                                    val y1 = mid + kotlin.math.sin(t * 10.5 + wavePhase * speed).toFloat() * ampRibbon * env * 0.7f
                                    val y2 = mid + kotlin.math.sin(t * 7.5 - wavePhase * speed * 1.3 + 1.2).toFloat() * ampRibbon * env * 0.55f
                                    if (s == 0) {
                                        ribbon1.moveTo(x, y1)
                                        ribbon2.moveTo(x, y2)
                                    } else {
                                        ribbon1.lineTo(x, y1)
                                        ribbon2.lineTo(x, y2)
                                    }
                                }
                                drawPath(
                                    path = ribbon2,
                                    color = glowPalette[4].copy(alpha = 0.24f + smoothAmp * 0.26f),
                                    style = Stroke(width = 2.0f, cap = StrokeCap.Round)
                                )
                                drawPath(
                                    path = ribbon1,
                                    color = glowPalette[1].copy(alpha = 0.30f + smoothAmp * 0.30f),
                                    style = Stroke(width = 2.2f, cap = StrokeCap.Round)
                                )
                            }
                            val mins = elapsedSecs / 60L
                            val secs = elapsedSecs % 60L
                            Text(
                                text = String.format("%02d:%02d", mins, secs),
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White.copy(alpha = 0.88f),
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 2.dp)
                            )
                        }
                    }
                }
                VoiceKeyboardState.PROCESSING -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                            Image(
                                painter = painterResource(id = R.drawable.swaralipi_logo),
                                contentDescription = "Processing",
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                            )
                            Canvas(modifier = Modifier.size(36.dp)) {
                                drawArc(
                                    color = Color.White,
                                    startAngle = spinDeg,
                                    sweepAngle = 110f,
                                    useCenter = false,
                                    style = Stroke(width = 2.8f, cap = StrokeCap.Round),
                                    topLeft = Offset(1.5f, 1.5f),
                                    size = Size(size.width - 3f, size.height - 3f)
                                )
                            }
                        }
                        Text(
                            text = "Polishing…",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SwaralipiHeaderIconButton(p: SwaralipiPalette, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(p.panel)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, color = p.muted, fontSize = 13.sp)
    }
}

@Composable
private fun SwaralipiOptionKey(
    p: SwaralipiPalette,
    modifier: Modifier = Modifier,
    icon: String,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) p.activeBg else p.key)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = icon, fontSize = 12.sp, color = if (active) p.activeInk else p.ink)
            Text(text = label, fontSize = 8.sp, color = if (active) p.activeInk else p.muted, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LiveControlRibbon(
    deckMode: DeckMode,
    onToggleDeckMode: () -> Unit,
    effective: EffectivePipelineConfig,
    vocabEnabled: Boolean,
    activeVocabProfileId: Long?,
    phase2Override: String?,
    vocabProfiles: List<VocabProfileItem>,
    contextModes: List<ContextModeItem>,
    onContextModeSelected: (Long) -> Unit,
    onLanguageSelected: (String?) -> Unit,
    onSttEngineSelected: (String?, String?) -> Unit,
    onPhase1ModeToggle: () -> Unit,
    onVocabToggle: () -> Unit,
    onVocabProfileSelected: (Long?) -> Unit,
    onPhase2OverrideSelected: (String?) -> Unit,
    onResetSessionOverrides: () -> Unit,
    onToggleHistoryDrawer: () -> Unit
) {
    var modeMenuExpanded by remember { mutableStateOf(false) }
    var langMenuExpanded by remember { mutableStateOf(false) }
    var vocabMenuExpanded by remember { mutableStateOf(false) }
    var p2MenuExpanded by remember { mutableStateOf(false) }
    var engineMenuExpanded by remember { mutableStateOf(false) }

    val activeLangLabelBase = LANGUAGE_OPTIONS.find { it.first == effective.language }?.second ?: effective.language
    val activeLangLabel = if (effective.isLanguageOverridden) "$activeLangLabelBase*" else activeLangLabelBase

    val activeVocabName = if (!vocabEnabled) {
        "Vocab: OFF"
    } else if (activeVocabProfileId != null) {
        val p = vocabProfiles.find { it.id == activeVocabProfileId }
        if (p != null) "Vocab: ${p.name.take(8)}" else "Vocab: ON"
    } else {
        "Vocab: ON"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 1. Context Mode Chip (Single source of truth — picking a mode fills every chip below!)
        Box {
            FilterChip(
                selected = true,
                onClick = { modeMenuExpanded = true },
                label = {
                    Text(
                        if (effective.isModeOverridden) "${effective.modeName}*" else effective.modeName,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                border = null,
                shape = RoundedCornerShape(14.dp)
            )

            DropdownMenu(
                expanded = modeMenuExpanded,
                onDismissRequest = { modeMenuExpanded = false }
            ) {
                if (contextModes.isNotEmpty()) {
                    contextModes.forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(mode.name, fontWeight = if (mode.id == effective.modeId) FontWeight.Bold else FontWeight.Normal) },
                            onClick = {
                                onContextModeSelected(mode.id)
                                modeMenuExpanded = false
                            },
                            trailingIcon = if (mode.id == effective.modeId) {
                                { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                            } else null
                        )
                    }
                } else {
                    DEFAULT_CONTEXT_MODES.forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(mode.title, fontWeight = if (mode.id == effective.modeId) FontWeight.Bold else FontWeight.Normal) },
                            onClick = {
                                onContextModeSelected(mode.id)
                                modeMenuExpanded = false
                            },
                            trailingIcon = if (mode.id == effective.modeId) {
                                { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                            } else null
                        )
                    }
                }
            }
        }

        // Quick 1-tap reset chip whenever any temporary session override is active
        if (effective.hasAnyOverride) {
            FilterChip(
                selected = true,
                onClick = onResetSessionOverrides,
                label = { Text("↺ Reset", fontSize = 10.sp, fontWeight = FontWeight.Bold) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.22f),
                    selectedLabelColor = MaterialTheme.colorScheme.primary
                ),
                border = null,
                shape = RoundedCornerShape(14.dp)
            )
        }

        // 2. STT Engine / Model Chip (linked to Context Mode, temporary override allowed)
        Box {
            FilterChip(
                selected = effective.isEngineOverridden || effective.isLocalStt,
                onClick = { engineMenuExpanded = true },
                label = { Text(effective.engineDisplayLabel, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                border = null,
                shape = RoundedCornerShape(14.dp)
            )

            DropdownMenu(
                expanded = engineMenuExpanded,
                onDismissRequest = { engineMenuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Use Mode Default", fontWeight = if (!effective.isEngineOverridden) FontWeight.Bold else FontWeight.Normal) },
                    onClick = {
                        onSttEngineSelected(null, null)
                        engineMenuExpanded = false
                    },
                    trailingIcon = if (!effective.isEngineOverridden) {
                        { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null
                )
                listOf(
                    Triple("gemini", "gemini-3.5-transcribe", "Gemini 3.5 Transcribe"),
                    Triple("gemini", "gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite"),
                    Triple("gemini", "gemini-3.8-flash", "Gemini 3.8 Flash"),
                    Triple("groq", "whisper-large-v3-turbo", "Groq Whisper v3 Turbo"),
                    Triple("tinyasr", "", "Offline (TinyASR bn)"),
                    Triple("tinyasr_hybrid", "", "Smart Hybrid (TinyASR + LLM)")
                ).forEach { (prov, model, label) ->
                    val isCur = effective.isEngineOverridden &&
                        effective.sttProvider == prov &&
                        (model.isEmpty() || effective.sttModel == model)
                    DropdownMenuItem(
                        text = { Text(label, fontWeight = if (isCur) FontWeight.Bold else FontWeight.Normal) },
                        onClick = {
                            onSttEngineSelected(prov, model.ifBlank { null })
                            engineMenuExpanded = false
                        },
                        trailingIcon = if (isCur) {
                            { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        } else null
                    )
                }
            }
        }

        // 3. Phase 1 Mode Toggle (SMART vs VERBATIM) — ONLY shown for Gemini 3.5 Transcribe!
        if (effective.showPhase1ModeChip) {
            FilterChip(
                selected = effective.phase1Mode == "smart" || effective.isPhase1Overridden,
                onClick = onPhase1ModeToggle,
                label = {
                    val base = if (effective.phase1Mode == "smart") "P1: SMART" else "P1: VERBATIM"
                    Text(
                        if (effective.isPhase1Overridden) "$base*" else base,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = if (effective.isPhase1Overridden) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else MaterialTheme.colorScheme.surfaceVariant,
                    selectedLabelColor = if (effective.isPhase1Overridden) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else MaterialTheme.colorScheme.onSurfaceVariant
                ),
                border = null,
                shape = RoundedCornerShape(14.dp)
            )
        }

        // 4. Phase 2 Post-Processing Chip (clearly displays OFF or active mode model; temp override only!)
        Box {
            FilterChip(
                selected = effective.phase2Enabled || effective.isPhase2Overridden,
                onClick = { p2MenuExpanded = true },
                label = { Text(effective.phase2DisplayLabel, fontSize = 11.sp, fontWeight = FontWeight.Medium) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = if (effective.isPhase2Overridden) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else if (effective.phase2Enabled) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else MaterialTheme.colorScheme.surfaceVariant,
                    selectedLabelColor = if (effective.isPhase2Overridden) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else if (effective.phase2Enabled) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else MaterialTheme.colorScheme.onSurfaceVariant,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                border = null,
                shape = RoundedCornerShape(14.dp)
            )

            DropdownMenu(
                expanded = p2MenuExpanded,
                onDismissRequest = { p2MenuExpanded = false }
            ) {
                val modeDefaultHint = if (effective.mode?.phase2Enabled == true) {
                    "Use Mode Default (${shortModelName(effective.mode.phase2Model)})"
                } else {
                    "Use Mode Default (OFF)"
                }
                DropdownMenuItem(
                    text = { Text(modeDefaultHint, fontWeight = if (phase2Override == null) FontWeight.Bold else FontWeight.Normal) },
                    onClick = {
                        onPhase2OverrideSelected(null)
                        p2MenuExpanded = false
                    },
                    trailingIcon = if (phase2Override == null) {
                        { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null
                )
                listOf(
                    "off" to "Turn Phase 2 OFF (Raw Only)",
                    "gemini-lite" to "Gemini 3.5 Flash-Lite",
                    "gemini-flash" to "Gemini 3.8 Flash",
                    "gemini-hydrogen" to "Gemini 4 Hydrogen",
                    "groq" to "Groq GPT-OSS 120B",
                    "cerebras" to "Cerebras GPT-OSS 120B"
                ).forEach { (code, label) ->
                    DropdownMenuItem(
                        text = { Text(label, fontWeight = if (phase2Override == code) FontWeight.Bold else FontWeight.Normal) },
                        onClick = {
                            onPhase2OverrideSelected(code)
                            p2MenuExpanded = false
                        },
                        trailingIcon = if (phase2Override == code) {
                            { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        } else null
                    )
                }
            }
        }

        // 5. Language Selector Pill (linked to Context Mode, temporary override allowed)
        Box {
            FilterChip(
                selected = effective.isLanguageOverridden,
                onClick = { langMenuExpanded = true },
                label = { Text(activeLangLabel, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                border = null,
                shape = RoundedCornerShape(14.dp)
            )

            DropdownMenu(
                expanded = langMenuExpanded,
                onDismissRequest = { langMenuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Use Mode Default", fontWeight = if (!effective.isLanguageOverridden) FontWeight.Bold else FontWeight.Normal) },
                    onClick = {
                        onLanguageSelected(null)
                        langMenuExpanded = false
                    },
                    trailingIcon = if (!effective.isLanguageOverridden) {
                        { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null
                )
                LANGUAGE_OPTIONS.forEach { (code, label) ->
                    DropdownMenuItem(
                        text = { Text(label, fontWeight = if (effective.isLanguageOverridden && code == effective.language) FontWeight.Bold else FontWeight.Normal) },
                        onClick = {
                            onLanguageSelected(code)
                            langMenuExpanded = false
                        },
                        trailingIcon = if (effective.isLanguageOverridden && code == effective.language) {
                            { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        } else null
                    )
                }
            }
        }

        // 6. Vocabulary Selector Chip
        Box {
            FilterChip(
                selected = vocabEnabled,
                onClick = { vocabMenuExpanded = true },
                label = { Text(activeVocabName, fontSize = 11.sp, fontWeight = FontWeight.Medium) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = if (vocabEnabled) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.error.copy(alpha = 0.15f),
                    selectedLabelColor = if (vocabEnabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                ),
                border = null,
                shape = RoundedCornerShape(14.dp)
            )

            DropdownMenu(
                expanded = vocabMenuExpanded,
                onDismissRequest = { vocabMenuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text(if (vocabEnabled) "Disable Vocabulary" else "Enable Vocabulary", fontWeight = FontWeight.Bold) },
                    onClick = {
                        onVocabToggle()
                        vocabMenuExpanded = false
                    }
                )
                DropdownMenuItem(
                    text = { Text("All Active Profiles") },
                    onClick = {
                        onVocabProfileSelected(null)
                        vocabMenuExpanded = false
                    },
                    trailingIcon = if (activeVocabProfileId == null) {
                        { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null
                )
                vocabProfiles.forEach { profile ->
                    DropdownMenuItem(
                        text = { Text("${profile.name} (${profile.termCount})") },
                        onClick = {
                            onVocabProfileSelected(profile.id)
                            vocabMenuExpanded = false
                        },
                        trailingIcon = if (activeVocabProfileId == profile.id) {
                            { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        } else null
                    )
                }
            }
        }
    }
}

@Composable
private fun SelectionActionBar(
    selectedText: String,
    onTransform: (String) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Text(
                text = "Selection: \"${selectedText.take(24)}${if (selectedText.length > 24) "…" else ""}\"",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    "Polish" to "✨ Polish",
                    "Translate" to "🌐 Translate",
                    "Code" to "💻 Code",
                    "Email" to "✉️ Email"
                ).forEach { (actionKey, label) ->
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onTransform(actionKey) },
                        color = MaterialTheme.colorScheme.primary,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PostDictationMagicBar(
    last: LastDictationInfo,
    contextModes: List<ContextModeItem>,
    onSwitch: () -> Unit,
    onRetry: (Long, String?, String?) -> Unit,
    onDismiss: () -> Unit
) {
    var retryMenuExpanded by remember { mutableStateOf(false) }

    val isCurrentProcessed = last.currentActiveText == last.phase2ProcessedText
    val switchLabel = if (isCurrentProcessed) "⇄ Switch to Raw" else "⇄ Switch to Polished"

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // [⇄ Switch: Raw <-> Processed]
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onSwitch() },
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    text = switchLabel,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }

            // [↻ Re-Try]
            Box {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { retryMenuExpanded = true },
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = "↻ Re-Try",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }

                DropdownMenu(
                    expanded = retryMenuExpanded,
                    onDismissRequest = { retryMenuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Re-Try: Coding Prompt (3.8 Flash)") },
                        onClick = {
                            val mode = contextModes.find { it.name.lowercase().contains("code") || it.name.lowercase().contains("coding") }
                            onRetry(mode?.id ?: 2L, "gemini", "gemini-3.8-flash")
                            retryMenuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Re-Try: Pro Email (3.8 Flash)") },
                        onClick = {
                            val mode = contextModes.find { it.name.lowercase().contains("email") || it.name.lowercase().contains("mail") }
                            onRetry(mode?.id ?: 3L, "gemini", "gemini-3.8-flash")
                            retryMenuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Re-Try: Gemini 4 Hydrogen") },
                        onClick = {
                            onRetry(1L, "gemini", "gemini-4-hydrogen")
                            retryMenuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Re-Try: Groq GPT-OSS 120B") },
                        onClick = {
                            onRetry(1L, "groq", "openai/gpt-oss-120b")
                            retryMenuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Re-Try: Cerebras GPT-OSS 120B") },
                        onClick = {
                            onRetry(1L, "cerebras", "gpt-oss-120b")
                            retryMenuExpanded = false
                        }
                    )
                }
            }

            // Dismiss Button
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss Magic Bar",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun MacroEditingRow(
    onMacroAction: (String) -> Unit
) {
    val macros = listOf("Undo", "Redo", "Cut", "Copy", "Paste", "Select All", "Del Word")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        macros.forEach { action ->
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onMacroAction(action) },
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    text = action,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)
                )
            }
        }
    }
}

@Composable
private fun BilingualPunctuationRow(
    onPunctuationTap: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        BENGALI_PUNCTUATION.forEach { punct ->
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(32.dp)
                    .padding(horizontal = 2.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onPunctuationTap(punct) },
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(6.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = punct,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniHistoryDrawer(
    recordings: List<HistoryItem>,
    onItemClick: (String) -> Unit,
    onSwitchKeyboard: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(vertical = 2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Recent Dictations (${recordings.size})",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSwitchKeyboard() },
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "⇄ Gboard",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onClose() },
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "✕ Back to Mic",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (recordings.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No dictations found yet.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(recordings, key = { it.id }) { item ->
                    SwipeableHistoryCard(
                        item = item,
                        onItemClick = onItemClick
                    )
                }
            }
        }
    }
}

@Composable
private fun SwipeableHistoryCard(
    item: HistoryItem,
    onItemClick: (String) -> Unit
) {
    val versions = remember(item.id, item.versions, item.activeText, item.rawText) {
        if (item.versions.isNotEmpty()) {
            item.versions
        } else {
            buildList {
                if (item.activeText.isNotBlank()) {
                    add(
                        HistoryVersionItem(
                            label = item.mode.ifBlank { "Final" },
                            kind = if (item.rawText.isNotBlank() && item.rawText != item.activeText) "polished" else "raw",
                            provider = "",
                            model = "",
                            text = item.activeText
                        )
                    )
                }
                if (item.rawText.isNotBlank() && item.rawText != item.activeText) {
                    add(
                        HistoryVersionItem(
                            label = "Raw Transcript",
                            kind = "raw",
                            provider = "",
                            model = "",
                            text = item.rawText
                        )
                    )
                }
            }
        }
    }
    if (versions.isEmpty()) return

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { versions.size })
    val currentVer = versions[pagerState.currentPage.coerceIn(0, versions.lastIndex)]
    val isPolished = currentVer.kind == "polished"

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .border(
                width = if (versions.size > 1) 1.dp else 0.dp,
                color = if (isPolished) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f) else Color.Transparent,
                shape = RoundedCornerShape(10.dp)
            ),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isPolished) "✨ ${currentVer.label}" else "🎙 ${currentVer.label}",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isPolished) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (versions.size > 1) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            repeat(versions.size.coerceAtMost(5)) { idx ->
                                Box(
                                    modifier = Modifier
                                        .size(if (idx == pagerState.currentPage) 6.dp else 4.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (idx == pagerState.currentPage) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                            }
                                        )
                                )
                            }
                        }
                        Text(
                            text = "${pagerState.currentPage + 1}/${versions.size}",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        text = "${item.durationMs / 1000}s",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(3.dp))

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxWidth()
            ) { page ->
                val ver = versions[page]
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onItemClick(ver.text) }
                ) {
                    Text(
                        text = ver.text,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (versions.size > 1) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "← Swipe to compare versions · Tap to insert →",
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun VoiceHeroButton(
    palette: SwaralipiPalette,
    state: VoiceKeyboardState,
    statusMessage: String?,
    audioAmplitude: Float,
    onMicTap: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "waveTransition")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.14f,
        animationSpec = infiniteRepeatable(
            animation = tween(680, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAnim"
    )

    val buttonColor by animateColorAsState(
        targetValue = when (state) {
            VoiceKeyboardState.IDLE -> palette.accent
            VoiceKeyboardState.RECORDING -> palette.recording
            VoiceKeyboardState.PROCESSING -> palette.processing
        },
        label = "buttonColorAnim"
    )

    // 13 wave bars matching Swaralipi v0 design: [18, 28, 42, 24, 35, 52, 28, 44, 20, 37, 49, 27, 18]
    val baseHeights = listOf(18, 28, 42, 24, 35, 52, 28, 44, 20, 37, 49, 27, 18)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(width = 1.dp, color = palette.border.copy(alpha = 0.45f))
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(82.dp),
            contentAlignment = Alignment.Center
        ) {
            // 13 Audio-reactive wave bars behind the mic button
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                baseHeights.forEachIndexed { idx, bh ->
                    val dynamicH = when (state) {
                        VoiceKeyboardState.RECORDING -> {
                            val wobble = ((idx % 3) * 0.25f) + 0.55f
                            (bh * (0.45f + audioAmplitude * 0.9f * wobble)).coerceIn(8f, 54f)
                        }
                        VoiceKeyboardState.PROCESSING -> (bh * 0.42f * pulseScale).coerceIn(8f, 30f)
                        VoiceKeyboardState.IDLE -> (bh * 0.45f).coerceAtLeast(7f)
                    }
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(dynamicH.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(palette.waveBar.copy(alpha = if (state == VoiceKeyboardState.IDLE) 0.45f else 0.85f))
                    )
                }
            }

            // 66dp circular terracotta mic button with subtle translucent halo
            Box(
                modifier = Modifier
                    .size(78.dp)
                    .scale(if (state == VoiceKeyboardState.RECORDING) pulseScale * 0.96f else 1f)
                    .clip(CircleShape)
                    .background(buttonColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier
                        .size(66.dp)
                        .clip(CircleShape)
                        .clickable { onMicTap() },
                    shape = CircleShape,
                    color = buttonColor,
                    shadowElevation = 9.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        when (state) {
                            VoiceKeyboardState.IDLE -> {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = "Tap to talk",
                                    tint = Color.White,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                            VoiceKeyboardState.RECORDING -> {
                                Icon(
                                    imageVector = Icons.Default.Stop,
                                    contentDescription = "Stop recording",
                                    tint = Color.White,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                            VoiceKeyboardState.PROCESSING -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(26.dp),
                                    color = Color.White,
                                    strokeWidth = 2.8.dp
                                )
                            }
                        }
                    }
                }
            }
        }

        val labelText = when {
            statusMessage != null -> statusMessage
            state == VoiceKeyboardState.IDLE -> "Tap to talk"
            state == VoiceKeyboardState.RECORDING -> "Tap to stop and process"
            else -> "Cleaning up your transcript"
        }

        Text(
            text = labelText,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = if (state == VoiceKeyboardState.RECORDING) palette.accent else palette.muted
        )
    }
}

@Composable
private fun KeyboardBottomBar(
    onSpace: () -> Unit,
    onBackspace: () -> Unit,
    onAction: () -> Unit,
    onCursorMoveLeft: () -> Unit,
    onCursorMoveRight: () -> Unit,
    onSwitchKeyboard: () -> Unit,
    onOpenSettings: () -> Unit,
    onSwitchToTyping: () -> Unit
) {
    var dragAccumulator by remember { mutableFloatStateOf(0f) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Switch Keyboard (Globe)
        IconButton(
            onClick = onSwitchKeyboard,
            modifier = Modifier.size(40.dp),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        ) {
            Icon(
                imageVector = Icons.Default.Language,
                contentDescription = "Switch Keyboard",
                modifier = Modifier.size(19.dp)
            )
        }

        // Switch to Virtual Typing Deck Button (FlorisBoard dual-deck)
        IconButton(
            onClick = onSwitchToTyping,
            modifier = Modifier.size(40.dp),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.primary
            )
        ) {
            Icon(
                imageVector = Icons.Default.Keyboard,
                contentDescription = "Switch to Typing Keyboard",
                modifier = Modifier.size(19.dp)
            )
        }

        // Swipe Cursor Spacebar Pill
        Box(
            modifier = Modifier
                .weight(1f)
                .height(42.dp)
                .clip(RoundedCornerShape(21.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragAccumulator = 0f },
                        onHorizontalDrag = { _, dragAmount ->
                            dragAccumulator += dragAmount
                            val thresholdPx = 30f
                            while (dragAccumulator > thresholdPx) {
                                onCursorMoveRight()
                                dragAccumulator -= thresholdPx
                            }
                            while (dragAccumulator < -thresholdPx) {
                                onCursorMoveLeft()
                                dragAccumulator += thresholdPx
                            }
                        }
                    )
                }
                .clickable { onSpace() },
            contentAlignment = Alignment.Center
        ) {
            Text(
                "Space  ⇄",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        // Backspace
        IconButton(
            onClick = onBackspace,
            modifier = Modifier.size(40.dp),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Backspace,
                contentDescription = "Backspace",
                modifier = Modifier.size(19.dp)
            )
        }

        // Action / Enter
        IconButton(
            onClick = onAction,
            modifier = Modifier.size(40.dp),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            )
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Send,
                contentDescription = "Action / Enter",
                modifier = Modifier.size(19.dp)
            )
        }

        // Settings Shortcut
        IconButton(
            onClick = onOpenSettings,
            modifier = Modifier.size(40.dp),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        ) {
            Icon(
                imageVector = Icons.Default.Settings,
                contentDescription = "Settings",
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// FlorisBoard-Inspired Full Virtual Typing Deck & Modular Key Composables
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun KeyCap(
    text: String,
    modifier: Modifier = Modifier,
    keyHeight: Dp = 44.dp,
    fontSizeSp: Int = 17,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .height(keyHeight)
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() },
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp),
        tonalElevation = 2.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = text,
                fontSize = fontSizeSp.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun KeyRow(
    keys: List<String>,
    shiftState: ShiftState,
    keyHeight: Dp = 44.dp,
    fontSizeSp: Int = 17,
    onKeyClick: (String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        keys.forEach { key ->
            val display = if (shiftState != ShiftState.OFF) key.uppercase() else key.lowercase()
            KeyCap(
                text = display,
                modifier = Modifier.weight(1f),
                keyHeight = keyHeight,
                fontSizeSp = fontSizeSp,
                onClick = { onKeyClick(key) }
            )
        }
    }
}

@Composable
private fun BengaliKeyRow(
    keys: List<String>,
    keyHeight: Dp = 37.dp,
    onKeyClick: (String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        keys.forEach { key ->
            KeyCap(
                text = key,
                modifier = Modifier.weight(1f),
                keyHeight = keyHeight,
                fontSizeSp = 15,
                onClick = { onKeyClick(key) }
            )
        }
    }
}

@Composable
fun TypingDeckView(
    onCharTap: (String) -> Unit,
    onSpace: () -> Unit,
    onBackspace: () -> Unit,
    onDeleteWord: () -> Unit,
    onAction: () -> Unit,
    onCursorMoveLeft: () -> Unit,
    onCursorMoveRight: () -> Unit,
    onSwitchKeyboard: () -> Unit,
    onOpenKeyboardPicker: () -> Unit,
    onVoiceTap: () -> Unit
) {
    var layoutMode by remember { mutableStateOf(TypingLayoutMode.QWERTY) }
    var shiftState by remember { mutableStateOf(ShiftState.OFF) }
    val view = LocalView.current
    val numberRow = remember { listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0") }

    val hapticTap = {
        try {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        } catch (_: Throwable) {}
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(
            space = if (layoutMode == TypingLayoutMode.BENGALI) 3.dp else 5.dp,
            alignment = Alignment.Bottom
        )
    ) {
        when (layoutMode) {
            TypingLayoutMode.QWERTY -> {
                KeyRow(
                    keys = numberRow,
                    shiftState = ShiftState.OFF,
                    keyHeight = 38.dp,
                    fontSizeSp = 15,
                    onKeyClick = { hapticTap(); onCharTap(it) }
                )

                val row1 = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
                KeyRow(keys = row1, shiftState = shiftState, keyHeight = 46.dp, onKeyClick = {
                    hapticTap()
                    val char = if (shiftState != ShiftState.OFF) it.uppercase() else it.lowercase()
                    onCharTap(char)
                    if (shiftState == ShiftState.ONCE) shiftState = ShiftState.OFF
                })

                val row2 = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l")
                KeyRow(keys = row2, shiftState = shiftState, keyHeight = 46.dp, onKeyClick = {
                    hapticTap()
                    val char = if (shiftState != ShiftState.OFF) it.uppercase() else it.lowercase()
                    onCharTap(char)
                    if (shiftState == ShiftState.ONCE) shiftState = ShiftState.OFF
                })

                val row3 = listOf("z", "x", "c", "v", "b", "n", "m")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Shift Key
                    Surface(
                        modifier = Modifier
                            .weight(1.4f)
                            .height(46.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                hapticTap()
                                shiftState = when (shiftState) {
                                    ShiftState.OFF -> ShiftState.ONCE
                                    ShiftState.ONCE -> ShiftState.CAPS_LOCK
                                    ShiftState.CAPS_LOCK -> ShiftState.OFF
                                }
                            },
                        color = if (shiftState != ShiftState.OFF) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        tonalElevation = 2.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = when (shiftState) {
                                    ShiftState.OFF -> "⇧"
                                    ShiftState.ONCE -> "⬆"
                                    ShiftState.CAPS_LOCK -> "⇪"
                                },
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (shiftState != ShiftState.OFF) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    row3.forEach { key ->
                        KeyCap(
                            text = if (shiftState != ShiftState.OFF) key.uppercase() else key.lowercase(),
                            modifier = Modifier.weight(1f),
                            keyHeight = 46.dp,
                            onClick = {
                                hapticTap()
                                val char = if (shiftState != ShiftState.OFF) key.uppercase() else key.lowercase()
                                onCharTap(char)
                                if (shiftState == ShiftState.ONCE) shiftState = ShiftState.OFF
                            }
                        )
                    }

                    // Backspace Key (Hold-to-Delete!)
                    RepeatingBackspacePill(
                        p = DarkSwaralipi.copy(
                            panel = MaterialTheme.colorScheme.surfaceVariant,
                            activeBg = MaterialTheme.colorScheme.primaryContainer,
                            activeInk = MaterialTheme.colorScheme.onPrimaryContainer,
                            ink = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(46.dp),
                        cornerRadius = 8.dp,
                        onBackspace = onBackspace,
                        onDeleteWord = onDeleteWord
                    )
                }
            }

            TypingLayoutMode.BENGALI -> {
                KeyRow(
                    keys = numberRow,
                    shiftState = ShiftState.OFF,
                    keyHeight = 34.dp,
                    fontSizeSp = 14,
                    onKeyClick = { hapticTap(); onCharTap(it) }
                )

                val bnRow1 = listOf("ক", "খ", "গ", "ঘ", "ঙ", "চ", "ছ", "জ", "ঝ", "ঞ")
                val bnRow2 = listOf("ট", "ঠ", "ড", "ঢ", "ণ", "ত", "থ", "দ", "ধ", "ন")
                val bnRow3 = listOf("প", "ফ", "ব", "ভ", "ম", "য", "র", "ল", "শ", "স")
                val bnRow4a = listOf("া", "ি", "ী", "ু", "ূ", "ে", "ৈ", "ো", "ৌ", "্")
                val bnRow4b = listOf("হ", "ড়", "ঢ়", "য়", "ৎ", "ং", "ঃ", "ঁ")

                BengaliKeyRow(keys = bnRow1, keyHeight = 37.dp, onKeyClick = { hapticTap(); onCharTap(it) })
                BengaliKeyRow(keys = bnRow2, keyHeight = 37.dp, onKeyClick = { hapticTap(); onCharTap(it) })
                BengaliKeyRow(keys = bnRow3, keyHeight = 37.dp, onKeyClick = { hapticTap(); onCharTap(it) })
                BengaliKeyRow(keys = bnRow4a, keyHeight = 37.dp, onKeyClick = { hapticTap(); onCharTap(it) })

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    bnRow4b.forEach { key ->
                        KeyCap(
                            text = key,
                            modifier = Modifier.weight(1f),
                            keyHeight = 37.dp,
                            fontSizeSp = 15,
                            onClick = { hapticTap(); onCharTap(key) }
                        )
                    }
                    RepeatingBackspacePill(
                        p = DarkSwaralipi.copy(
                            panel = MaterialTheme.colorScheme.surfaceVariant,
                            activeBg = MaterialTheme.colorScheme.primaryContainer,
                            activeInk = MaterialTheme.colorScheme.onPrimaryContainer,
                            ink = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier
                            .weight(1.5f)
                            .height(37.dp),
                        cornerRadius = 8.dp,
                        onBackspace = onBackspace,
                        onDeleteWord = onDeleteWord
                    )
                }
            }

            TypingLayoutMode.NUM_SYMBOLS -> {
                val numRow1 = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
                val numRow2 = listOf("@", "#", "$", "%", "&", "-", "+", "(", ")", "/")
                val numRow3 = listOf("=", "*", "\"", "'", ":", ";", "!", "?")

                KeyRow(keys = numRow1, shiftState = ShiftState.OFF, keyHeight = 46.dp, onKeyClick = { hapticTap(); onCharTap(it) })
                KeyRow(keys = numRow2, shiftState = ShiftState.OFF, keyHeight = 46.dp, onKeyClick = { hapticTap(); onCharTap(it) })

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    numRow3.forEach { key ->
                        KeyCap(
                            text = key,
                            modifier = Modifier.weight(1f),
                            keyHeight = 46.dp,
                            onClick = { hapticTap(); onCharTap(key) }
                        )
                    }
                    RepeatingBackspacePill(
                        p = DarkSwaralipi.copy(
                            panel = MaterialTheme.colorScheme.surfaceVariant,
                            activeBg = MaterialTheme.colorScheme.primaryContainer,
                            activeInk = MaterialTheme.colorScheme.onPrimaryContainer,
                            ink = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(46.dp),
                        cornerRadius = 8.dp,
                        onBackspace = onBackspace,
                        onDeleteWord = onDeleteWord
                    )
                }
            }
        }

        // Bottom Bar of Typing Deck
        var dragAccumulator by remember { mutableFloatStateOf(0f) }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // ?123 / ABC Toggle
            Surface(
                modifier = Modifier
                    .weight(1.1f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        hapticTap()
                        layoutMode = if (layoutMode == TypingLayoutMode.NUM_SYMBOLS) {
                            TypingLayoutMode.QWERTY
                        } else {
                            TypingLayoutMode.NUM_SYMBOLS
                        }
                    },
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                tonalElevation = 2.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (layoutMode == TypingLayoutMode.NUM_SYMBOLS) "ABC" else "?123",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // বাংলা / EN Toggle
            Surface(
                modifier = Modifier
                    .weight(1.0f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        hapticTap()
                        layoutMode = if (layoutMode == TypingLayoutMode.BENGALI) {
                            TypingLayoutMode.QWERTY
                        } else {
                            TypingLayoutMode.BENGALI
                        }
                    },
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                tonalElevation = 2.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (layoutMode == TypingLayoutMode.BENGALI) "EN" else "বাং",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Quick Voice Trigger
            Surface(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .clickable {
                        hapticTap()
                        onVoiceTap()
                    },
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = CircleShape,
                tonalElevation = 2.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Quick Voice",
                        modifier = Modifier.size(19.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            // Spacebar with Swipe Cursor Control
            Box(
                modifier = Modifier
                    .weight(2.6f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = { dragAccumulator = 0f },
                            onHorizontalDrag = { _, dragAmount ->
                                dragAccumulator += dragAmount
                                val thresholdPx = 28f
                                while (dragAccumulator > thresholdPx) {
                                    onCursorMoveRight()
                                    dragAccumulator -= thresholdPx
                                }
                                while (dragAccumulator < -thresholdPx) {
                                    onCursorMoveLeft()
                                    dragAccumulator += thresholdPx
                                }
                            }
                        )
                    }
                    .clickable {
                        hapticTap()
                        onSpace()
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = when (layoutMode) {
                        TypingLayoutMode.BENGALI -> "স্পেস  ⇄"
                        TypingLayoutMode.NUM_SYMBOLS -> "Space  ⇄"
                        else -> "Space  ⇄"
                    },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Period / Bengali Dari
            Surface(
                modifier = Modifier
                    .weight(0.95f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        hapticTap()
                        val punct = if (layoutMode == TypingLayoutMode.BENGALI) "।" else "."
                        onCharTap(punct)
                    },
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                tonalElevation = 2.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (layoutMode == TypingLayoutMode.BENGALI) "।" else ".",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // 1-Tap Back to Gboard (Long-press opens full IME picker)
            Surface(
                modifier = Modifier
                    .weight(1.1f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                hapticTap()
                                onSwitchKeyboard()
                            },
                            onLongPress = {
                                hapticTap()
                                onOpenKeyboardPicker()
                            }
                        )
                    },
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                tonalElevation = 2.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "⇄ G",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Enter / Action Key
            Surface(
                modifier = Modifier
                    .weight(1.25f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        hapticTap()
                        onAction()
                    },
                color = MaterialTheme.colorScheme.primary,
                shape = RoundedCornerShape(8.dp),
                tonalElevation = 4.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send",
                        modifier = Modifier.size(19.dp),
                        tint = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }
    }
}
