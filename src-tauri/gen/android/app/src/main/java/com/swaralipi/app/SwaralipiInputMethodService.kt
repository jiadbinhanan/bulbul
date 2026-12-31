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
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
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
import androidx.compose.ui.platform.LocalView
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

    // Ribbon Overrides
    private val phase1ModeState = mutableStateOf("smart") // "smart" or "verbatim"
    private val vocabEnabledState = mutableStateOf(true)
    private val activeVocabProfileIdState = mutableStateOf<Long?>(null)
    private val phase2OverrideState = mutableStateOf<String?>("auto") // "auto", "off", "gemini-flash", "gemini-hydrogen", "groq", "cerebras"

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
                SwaralipiKeyboardTheme(dark = isDark) {
                    SwaralipiKeyboardScreen(
                        darkTheme = isDark,
                        state = keyboardState.value,
                        deckMode = deckModeState.value,
                        audioAmplitude = audioAmplitudeState.floatValue,
                        elapsedSecs = elapsedSecsState.longValue,
                        livePreviewText = livePreviewState.value,
                        contextModeId = activeContextModeId.longValue,
                        language = activeLanguage.value,
                        sttProvider = activeSttProvider.value,
                        phase1Mode = phase1ModeState.value,
                        vocabEnabled = vocabEnabledState.value,
                        activeVocabProfileId = activeVocabProfileIdState.value,
                        phase2Override = phase2OverrideState.value,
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
                            activeContextModeId.longValue = modeId
                            SwaralipiConfig.setActiveContextModeId(this@SwaralipiInputMethodService, modeId)
                        },
                        onLanguageSelected = { lang ->
                            activeLanguage.value = lang
                            SwaralipiConfig.setLanguage(this@SwaralipiInputMethodService, lang)
                        },
                        onSttProviderSelected = { provider ->
                            if (provider != "cloud") {
                                serviceScope.launch(Dispatchers.IO) {
                                    val installed = SwaralipiBridge.isLocalModelInstalled("bn")
                                    withContext(Dispatchers.Main) {
                                        if (installed) {
                                            activeSttProvider.value = provider
                                            SwaralipiConfig.setSttProvider(this@SwaralipiInputMethodService, provider)
                                            serviceScope.launch(Dispatchers.IO) {
                                                SwaralipiBridge.safePrewarmLocalModel("bn")
                                            }
                                        } else {
                                            activeSttProvider.value = "cloud"
                                            SwaralipiConfig.setSttProvider(this@SwaralipiInputMethodService, "cloud")
                                            Toast.makeText(
                                                this@SwaralipiInputMethodService,
                                                "Download Bengali TinyASR model in app Settings → Local Models first.",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                }
                            } else {
                                activeSttProvider.value = "cloud"
                                SwaralipiConfig.setSttProvider(this@SwaralipiInputMethodService, "cloud")
                                serviceScope.launch(Dispatchers.IO) {
                                    SwaralipiBridge.safeUnloadLocalModel()
                                }
                            }
                        },
                        onPhase1ModeToggle = {
                            val next = if (phase1ModeState.value == "smart") "verbatim" else "smart"
                            phase1ModeState.value = next
                            SwaralipiConfig.setPhase1Mode(this@SwaralipiInputMethodService, next)
                        },
                        onVocabToggle = {
                            vocabEnabledState.value = !vocabEnabledState.value
                        },
                        onVocabProfileSelected = { profileId ->
                            activeVocabProfileIdState.value = profileId
                        },
                        onPhase2OverrideSelected = { overrideVal ->
                            phase2OverrideState.value = overrideVal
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
                        onAction = { handleAction() },
                        onCursorMoveLeft = { handleCursorMoveLeft() },
                        onCursorMoveRight = { handleCursorMoveRight() },
                        onSwitchKeyboard = { handleSwitchKeyboard() },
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

    private fun effectiveSttProvider(): String {
        val mode = contextModesState.value.find { it.id == activeContextModeId.longValue }
        val modeProv = mode?.sttProvider?.trim().orEmpty()
        return if (modeProv.isNotEmpty() && modeProv != "auto") modeProv else activeSttProvider.value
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
        val effStt = effectiveSttProvider()
        val isLocal = effStt == "tinyasr" || effStt == "tinyasr_hybrid"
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
                        beginRecordingInternal(r, wantLive)
                    }
                }
            }
        } else {
            beginRecordingInternal(r, false)
        }
    }

    private fun beginRecordingInternal(r: AudioRecorder, enableLiveStream: Boolean) {
        livePreviewState.value = ""
        elapsedSecsState.longValue = 0L
        liveStreamingActive = false

        var chunkCallback: ((ByteArray) -> Unit)? = null
        if (enableLiveStream) {
            val lang = activeLanguage.value.let { if (it == "auto") "bn" else it }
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
        val lang = activeLanguage.value
        val sttProv = activeSttProvider.value
        val modeId = activeContextModeId.longValue
        val p1 = phase1ModeState.value
        val vEnabled = vocabEnabledState.value
        val vId = activeVocabProfileIdState.value
        val wasLive = liveStreamingActive
        val ch = liveChunkChannel
        val worker = liveWorkerJob
        liveChunkChannel = null
        liveWorkerJob = null
        liveStreamingActive = false

        var p2Enabled: Boolean? = null
        var p2Prov: String? = null
        var p2Model: String? = null
        when (phase2OverrideState.value) {
            "off" -> p2Enabled = false
            "gemini-flash" -> {
                p2Enabled = true
                p2Prov = "gemini"
                p2Model = "gemini-3.8-flash"
            }
            "gemini-hydrogen" -> {
                p2Enabled = true
                p2Prov = "gemini"
                p2Model = "gemini-4-hydrogen"
            }
            "groq" -> {
                p2Enabled = true
                p2Prov = "groq"
                p2Model = "openai/gpt-oss-120b"
            }
            "cerebras" -> {
                p2Enabled = true
                p2Prov = "cerebras"
                p2Model = SwaralipiConfig.cerebrasModel(this)
            }
            else -> {}
        }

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
                language = lang,
                contextModeId = modeId,
                phase1Mode = p1,
                vocabEnabled = vEnabled,
                vocabProfileId = vId,
                phase2Enabled = p2Enabled,
                phase2Provider = p2Prov,
                phase2Model = p2Model,
                selectedText = if (selected.isNotBlank()) selected else null,
                sttProvider = sttProv,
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
    contextModeId: Long,
    language: String,
    sttProvider: String,
    phase1Mode: String,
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
    onLanguageSelected: (String) -> Unit,
    onSttProviderSelected: (String) -> Unit,
    onPhase1ModeToggle: () -> Unit,
    onVocabToggle: () -> Unit,
    onVocabProfileSelected: (Long?) -> Unit,
    onPhase2OverrideSelected: (String?) -> Unit,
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
    onAction: () -> Unit,
    onCursorMoveLeft: () -> Unit,
    onCursorMoveRight: () -> Unit,
    onSwitchKeyboard: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val p = if (darkTheme) DarkSwaralipi else LightSwaralipi

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
        color = p.bg
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.Top,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (showHistoryDrawer) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    MiniHistoryDrawer(
                        recordings = recentRecordings,
                        onItemClick = onHistoryItemClicked,
                        onClose = onToggleHistoryDrawer
                    )
                }
            } else if (deckMode == DeckMode.VOICE) {
                // ── Header: Swaralipi · Voice keyboard ──
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Terracotta rounded wave mark
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(p.accent),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                listOf(7, 13, 10, 15, 8).forEach { h ->
                                    Box(
                                        modifier = Modifier
                                            .width(2.2.dp)
                                            .height(h.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(Color.White)
                                    )
                                }
                            }
                        }
                        Column {
                            Text("Swaralipi", color = p.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text("Voice keyboard", color = p.muted, fontSize = 9.sp)
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SwaralipiHeaderIconButton(p, label = if (darkTheme) "☀" else "☾", onClick = onToggleTheme)
                        SwaralipiHeaderIconButton(p, label = "🕒", onClick = onToggleHistoryDrawer)
                        SwaralipiHeaderIconButton(p, label = "⌨", onClick = onToggleDeckMode)
                    }
                }

                // ── VOICE INPUT Live Preview Card ──
                val previewContent = when {
                    livePreviewText.isNotBlank() -> livePreviewText
                    selectedText.isNotBlank() -> "Selected: ${selectedText.take(64)}"
                    statusMessage != null && state == VoiceKeyboardState.IDLE -> statusMessage
                    state == VoiceKeyboardState.RECORDING -> "শুনছি… আপনার কথা এখানে লেখা হবে"
                    state == VoiceKeyboardState.PROCESSING -> "প্রসেস হচ্ছে…"
                    else -> "আপনার কথা এখানে লেখা হবে"
                }
                val cursorTransition = rememberInfiniteTransition(label = "cursorBlink")
                val cursorAlpha by cursorTransition.animateFloat(
                    initialValue = 1f,
                    targetValue = 0f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(550, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "cursorAlpha"
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.previewBg)
                        .border(1.dp, p.border, RoundedCornerShape(14.dp))
                        .padding(horizontal = 13.dp, vertical = 10.dp)
                ) {
                    Column {
                        Text(
                            text = if (selectedText.isNotBlank()) "VOICE EDIT SELECTION" else "VOICE INPUT",
                            color = p.accent,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 1.2.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = previewContent,
                                color = if (livePreviewText.isNotBlank()) p.ink else p.muted,
                                fontSize = 14.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Box(
                                modifier = Modifier
                                    .width(1.5.dp)
                                    .height(15.dp)
                                    .background(p.accent.copy(alpha = if (state == VoiceKeyboardState.RECORDING) cursorAlpha else 0.7f))
                            )
                        }
                    }
                }

                // ── Persistent Control Ribbon (Mode, Language, Engine, P2, Vocab) ──
                Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                    LiveControlRibbon(
                        deckMode = deckMode,
                        onToggleDeckMode = onToggleDeckMode,
                        contextModeId = contextModeId,
                        language = language,
                        sttProvider = sttProvider,
                        phase1Mode = phase1Mode,
                        vocabEnabled = vocabEnabled,
                        activeVocabProfileId = activeVocabProfileId,
                        phase2Override = phase2Override,
                        vocabProfiles = vocabProfiles,
                        contextModes = contextModes,
                        onContextModeSelected = onContextModeSelected,
                        onLanguageSelected = onLanguageSelected,
                        onSttProviderSelected = onSttProviderSelected,
                        onPhase1ModeToggle = onPhase1ModeToggle,
                        onVocabToggle = onVocabToggle,
                        onVocabProfileSelected = onVocabProfileSelected,
                        onPhase2OverrideSelected = onPhase2OverrideSelected,
                        onToggleHistoryDrawer = onToggleHistoryDrawer
                    )
                }

                // ── SMART | VERBATIM Switch + Timer / Status ──
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(p.navBg)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        val smartSelected = phase1Mode == "smart"
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (smartSelected) p.activeBg else Color.Transparent)
                                .clickable { if (!smartSelected) onPhase1ModeToggle() }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                "SMART",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (smartSelected) p.activeInk else p.muted
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (!smartSelected) p.activeBg else Color.Transparent)
                                .clickable { if (smartSelected) onPhase1ModeToggle() }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                "VERBATIM",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (!smartSelected) p.activeInk else p.muted
                            )
                        }
                    }

                    val mins = elapsedSecs / 60L
                    val secs = elapsedSecs % 60L
                    val rightLabel = when (state) {
                        VoiceKeyboardState.PROCESSING -> "Processing"
                        VoiceKeyboardState.RECORDING -> String.format("%02d:%02d", mins, secs)
                        VoiceKeyboardState.IDLE -> "Ready"
                    }
                    Text(
                        text = rightLabel,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state == VoiceKeyboardState.IDLE) p.muted else p.accent
                    )
                }

                // ── Dynamic Selection Bar ──
                if (selectedText.isNotBlank()) {
                    Box(modifier = Modifier.padding(horizontal = 10.dp)) {
                        SelectionActionBar(
                            selectedText = selectedText,
                            onTransform = onTransformSelection
                        )
                    }
                }

                // ── Center Voice Hero Panel (13 animated wave bars + 66dp terracotta mic) ──
                VoiceHeroButton(
                    palette = p,
                    state = state,
                    statusMessage = statusMessage,
                    audioAmplitude = audioAmplitude,
                    onMicTap = onMicTap
                )

                // ── Post-Dictation Contextual Magic Bar ──
                if (lastDictation != null) {
                    Box(modifier = Modifier.padding(horizontal = 10.dp)) {
                        PostDictationMagicBar(
                            last = lastDictation,
                            contextModes = contextModes,
                            onSwitch = onSwitchMagicBar,
                            onRetry = onRetryMagicBar,
                            onDismiss = onDismissMagicBar
                        )
                    }
                }

                // ── Bottom Rounded Option Deck & Navigation Bar (from v0 design) ──
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(p.outerDeck)
                        .padding(start = 8.dp, end = 8.dp, top = 7.dp, bottom = 0.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    BilingualPunctuationRow(onPunctuationTap = onPunctuationTap)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        SwaralipiOptionKey(p, modifier = Modifier.weight(1f), icon = "📋", label = "Copy", onClick = onCopyPreview)
                        SwaralipiOptionKey(p, modifier = Modifier.weight(1f), icon = "↺", label = "Reset", onClick = onResetPreview)
                        SwaralipiOptionKey(p, modifier = Modifier.weight(1f), icon = "⌫", label = "Erase", onClick = onBackspace)
                        SwaralipiOptionKey(p, modifier = Modifier.weight(1f), icon = "⚙", label = "Settings", onClick = onOpenSettings)
                        SwaralipiOptionKey(p, modifier = Modifier.weight(1f), icon = "🌐", label = "IME", onClick = onSwitchKeyboard)
                    }
                    KeyboardBottomBar(
                        onSpace = onSpace,
                        onBackspace = onBackspace,
                        onAction = onAction,
                        onCursorMoveLeft = onCursorMoveLeft,
                        onCursorMoveRight = onCursorMoveRight,
                        onSwitchKeyboard = onSwitchKeyboard,
                        onOpenSettings = onOpenSettings,
                        onSwitchToTyping = onToggleDeckMode
                    )
                    // Dismiss pill nav bar
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .background(p.navBg)
                            .clickable { onDismissKeyboard() },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .width(64.dp)
                                .height(4.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(p.muted.copy(alpha = 0.55f))
                        )
                    }
                }
            } else {
                // Deck B: Full Virtual Typing Deck (harmonized with Swaralipi palette)
                Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                    LiveControlRibbon(
                        deckMode = deckMode,
                        onToggleDeckMode = onToggleDeckMode,
                        contextModeId = contextModeId,
                        language = language,
                        sttProvider = sttProvider,
                        phase1Mode = phase1Mode,
                        vocabEnabled = vocabEnabled,
                        activeVocabProfileId = activeVocabProfileId,
                        phase2Override = phase2Override,
                        vocabProfiles = vocabProfiles,
                        contextModes = contextModes,
                        onContextModeSelected = onContextModeSelected,
                        onLanguageSelected = onLanguageSelected,
                        onSttProviderSelected = onSttProviderSelected,
                        onPhase1ModeToggle = onPhase1ModeToggle,
                        onVocabToggle = onVocabToggle,
                        onVocabProfileSelected = onVocabProfileSelected,
                        onPhase2OverrideSelected = onPhase2OverrideSelected,
                        onToggleHistoryDrawer = onToggleHistoryDrawer
                    )
                    TypingDeckView(
                        onCharTap = onCharTap,
                        onSpace = onSpace,
                        onBackspace = onBackspace,
                        onAction = onAction,
                        onCursorMoveLeft = onCursorMoveLeft,
                        onCursorMoveRight = onCursorMoveRight,
                        onSwitchKeyboard = onSwitchKeyboard,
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
    contextModeId: Long,
    language: String,
    sttProvider: String,
    phase1Mode: String,
    vocabEnabled: Boolean,
    activeVocabProfileId: Long?,
    phase2Override: String?,
    vocabProfiles: List<VocabProfileItem>,
    contextModes: List<ContextModeItem>,
    onContextModeSelected: (Long) -> Unit,
    onLanguageSelected: (String) -> Unit,
    onSttProviderSelected: (String) -> Unit,
    onPhase1ModeToggle: () -> Unit,
    onVocabToggle: () -> Unit,
    onVocabProfileSelected: (Long?) -> Unit,
    onPhase2OverrideSelected: (String?) -> Unit,
    onToggleHistoryDrawer: () -> Unit
) {
    var modeMenuExpanded by remember { mutableStateOf(false) }
    var langMenuExpanded by remember { mutableStateOf(false) }
    var vocabMenuExpanded by remember { mutableStateOf(false) }
    var p2MenuExpanded by remember { mutableStateOf(false) }
    var engineMenuExpanded by remember { mutableStateOf(false) }

    val activeEngineLabel = when (sttProvider) {
        "tinyasr" -> "Offline"
        "tinyasr_hybrid" -> "Hybrid"
        else -> "Cloud"
    }

    val activeModeName = contextModes.find { it.id == contextModeId }?.name
        ?: DEFAULT_CONTEXT_MODES.find { it.id == contextModeId }?.title
        ?: "Direct Smart"
    val activeLangLabel = LANGUAGE_OPTIONS.find { it.first == language }?.second ?: "Auto"

    val activeVocabName = if (!vocabEnabled) {
        "Vocab: OFF"
    } else if (activeVocabProfileId != null) {
        val p = vocabProfiles.find { it.id == activeVocabProfileId }
        if (p != null) "Vocab: ${p.name.take(8)}" else "Vocab: ON"
    } else {
        "Vocab: ON"
    }

    val p2Label = when (phase2Override) {
        "off" -> "P2: OFF"
        "gemini-flash" -> "P2: 3.8 Flash"
        "gemini-hydrogen" -> "P2: Hydrogen"
        "groq" -> "P2: Groq"
        "cerebras" -> "P2: Cerebras"
        else -> "P2: Auto"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 0. Deck Switcher Pill (Voice vs Typing)
        FilterChip(
            selected = deckMode == DeckMode.TYPING,
            onClick = onToggleDeckMode,
            label = {
                Text(
                    if (deckMode == DeckMode.VOICE) "⌨️ Type" else "🎙️ Voice",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primary,
                selectedLabelColor = Color.White,
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                labelColor = MaterialTheme.colorScheme.primary
            ),
            border = null,
            shape = RoundedCornerShape(14.dp)
        )

        // 1. Context Mode Chip
        Box {
            FilterChip(
                selected = true,
                onClick = { modeMenuExpanded = true },
                label = { Text(activeModeName, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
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
                            text = { Text(mode.name, fontWeight = if (mode.id == contextModeId) FontWeight.Bold else FontWeight.Normal) },
                            onClick = {
                                onContextModeSelected(mode.id)
                                modeMenuExpanded = false
                            },
                            trailingIcon = if (mode.id == contextModeId) {
                                { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                            } else null
                        )
                    }
                } else {
                    DEFAULT_CONTEXT_MODES.forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(mode.title, fontWeight = if (mode.id == contextModeId) FontWeight.Bold else FontWeight.Normal) },
                            onClick = {
                                onContextModeSelected(mode.id)
                                modeMenuExpanded = false
                            },
                            trailingIcon = if (mode.id == contextModeId) {
                                { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                            } else null
                        )
                    }
                }
            }
        }

        // 2. Phase 1 Mode Toggle (SMART vs VERBATIM)
        FilterChip(
            selected = phase1Mode == "smart",
            onClick = onPhase1ModeToggle,
            label = {
                Text(
                    if (phase1Mode == "smart") "P1: SMART" else "P1: VERBATIM",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                selectedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            border = null,
            shape = RoundedCornerShape(14.dp)
        )

        // 3. Vocabulary Selector Chip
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

        // 4. Phase 2 Override Chip
        Box {
            FilterChip(
                selected = phase2Override != "off",
                onClick = { p2MenuExpanded = true },
                label = { Text(p2Label, fontSize = 11.sp, fontWeight = FontWeight.Medium) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    selectedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                border = null,
                shape = RoundedCornerShape(14.dp)
            )

            DropdownMenu(
                expanded = p2MenuExpanded,
                onDismissRequest = { p2MenuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Auto (Mode Default)") },
                    onClick = {
                        onPhase2OverrideSelected("auto")
                        p2MenuExpanded = false
                    },
                    trailingIcon = if (phase2Override == "auto") {
                        { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null
                )
                DropdownMenuItem(
                    text = { Text("Turn Phase 2 OFF (Raw Only)") },
                    onClick = {
                        onPhase2OverrideSelected("off")
                        p2MenuExpanded = false
                    },
                    trailingIcon = if (phase2Override == "off") {
                        { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null
                )
                DropdownMenuItem(
                    text = { Text("Gemini 3.8 Flash") },
                    onClick = {
                        onPhase2OverrideSelected("gemini-flash")
                        p2MenuExpanded = false
                    },
                    trailingIcon = if (phase2Override == "gemini-flash") {
                        { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null
                )
                DropdownMenuItem(
                    text = { Text("Gemini 4 Hydrogen") },
                    onClick = {
                        onPhase2OverrideSelected("gemini-hydrogen")
                        p2MenuExpanded = false
                    },
                    trailingIcon = if (phase2Override == "gemini-hydrogen") {
                        { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null
                )
                DropdownMenuItem(
                    text = { Text("Groq GPT-OSS 120B") },
                    onClick = {
                        onPhase2OverrideSelected("groq")
                        p2MenuExpanded = false
                    },
                    trailingIcon = if (phase2Override == "groq") {
                        { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null
                )
                DropdownMenuItem(
                    text = { Text("Cerebras GPT-OSS 120B") },
                    onClick = {
                        onPhase2OverrideSelected("cerebras")
                        p2MenuExpanded = false
                    },
                    trailingIcon = if (phase2Override == "cerebras") {
                        { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null
                )
            }
        }

        // 5. Language Selector Pill
        Box {
            FilterChip(
                selected = false,
                onClick = { langMenuExpanded = true },
                label = { Text(activeLangLabel, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                colors = FilterChipDefaults.filterChipColors(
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
                LANGUAGE_OPTIONS.forEach { (code, label) ->
                    DropdownMenuItem(
                        text = { Text(label, fontWeight = if (code == language) FontWeight.Bold else FontWeight.Normal) },
                        onClick = {
                            onLanguageSelected(code)
                            langMenuExpanded = false
                        },
                        trailingIcon = if (code == language) {
                            { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        } else null
                    )
                }
            }
        }

        // 5b. STT Engine Selector Pill (Cloud / Offline TinyASR / Smart Hybrid)
        Box {
            FilterChip(
                selected = sttProvider != "cloud",
                onClick = { engineMenuExpanded = true },
                label = { Text("Engine: $activeEngineLabel", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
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
                listOf(
                    "cloud" to "Cloud (Gemini / Groq)",
                    "tinyasr" to "Offline (TinyASR bn)",
                    "tinyasr_hybrid" to "Smart Hybrid (TinyASR + LLM)"
                ).forEach { (code, label) ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                label,
                                fontWeight = if (code == sttProvider) FontWeight.Bold else FontWeight.Normal
                            )
                        },
                        onClick = {
                            onSttProviderSelected(code)
                            engineMenuExpanded = false
                        },
                        trailingIcon = if (code == sttProvider) {
                            { Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        } else null
                    )
                }
            }
        }

        // 6. Mini History Drawer Toggle Button
        FilterChip(
            selected = false,
            onClick = onToggleHistoryDrawer,
            label = { Text("🕒 History", fontSize = 11.sp, fontWeight = FontWeight.Medium) },
            colors = FilterChipDefaults.filterChipColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                labelColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            border = null,
            shape = RoundedCornerShape(14.dp)
        )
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
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(260.dp)
            .padding(vertical = 4.dp)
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
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(recordings) { item ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onItemClick(item.activeText) },
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = item.mode,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "${item.durationMs / 1000}s",
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = item.activeText,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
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
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() },
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp),
        tonalElevation = 2.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = text,
                fontSize = 17.sp,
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
                onClick = { onKeyClick(key) }
            )
        }
    }
}

@Composable
private fun BengaliKeyRow(
    keys: List<String>,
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
    onAction: () -> Unit,
    onCursorMoveLeft: () -> Unit,
    onCursorMoveRight: () -> Unit,
    onSwitchKeyboard: () -> Unit,
    onVoiceTap: () -> Unit
) {
    var layoutMode by remember { mutableStateOf(TypingLayoutMode.QWERTY) }
    var shiftState by remember { mutableStateOf(ShiftState.OFF) }
    val view = LocalView.current

    val hapticTap = {
        try {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        } catch (_: Throwable) {}
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        when (layoutMode) {
            TypingLayoutMode.QWERTY -> {
                val row1 = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
                KeyRow(keys = row1, shiftState = shiftState, onKeyClick = {
                    hapticTap()
                    val char = if (shiftState != ShiftState.OFF) it.uppercase() else it.lowercase()
                    onCharTap(char)
                    if (shiftState == ShiftState.ONCE) shiftState = ShiftState.OFF
                })

                val row2 = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l")
                KeyRow(keys = row2, shiftState = shiftState, onKeyClick = {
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
                            .height(44.dp)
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
                            onClick = {
                                hapticTap()
                                val char = if (shiftState != ShiftState.OFF) key.uppercase() else key.lowercase()
                                onCharTap(char)
                                if (shiftState == ShiftState.ONCE) shiftState = ShiftState.OFF
                            }
                        )
                    }

                    // Backspace Key
                    Surface(
                        modifier = Modifier
                            .weight(1.4f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                hapticTap()
                                onBackspace()
                            },
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        tonalElevation = 2.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Backspace,
                                contentDescription = "Backspace",
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            TypingLayoutMode.BENGALI -> {
                val bnRow1 = listOf("ক", "খ", "গ", "ঘ", "ঙ", "চ", "ছ", "জ", "ঝ", "ঞ")
                val bnRow2 = listOf("ট", "ঠ", "ড", "ঢ", "ণ", "ত", "থ", "দ", "ধ", "ন")
                val bnRow3 = listOf("প", "ফ", "ব", "ভ", "ম", "য", "র", "ল", "শ", "স")
                val bnRow4 = listOf("া", "ি", "ী", "ু", "ূ", "ে", "ৈ", "ো", "ৌ", "্", "ৎ", "ং", "ঃ", "ঁ")

                BengaliKeyRow(keys = bnRow1, onKeyClick = { hapticTap(); onCharTap(it) })
                BengaliKeyRow(keys = bnRow2, onKeyClick = { hapticTap(); onCharTap(it) })

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    bnRow3.forEach { key ->
                        KeyCap(
                            text = key,
                            modifier = Modifier.weight(1f),
                            onClick = { hapticTap(); onCharTap(key) }
                        )
                    }
                    Surface(
                        modifier = Modifier
                            .weight(1.3f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { hapticTap(); onBackspace() },
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        tonalElevation = 2.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Backspace,
                                contentDescription = "Backspace",
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    bnRow4.forEach { sign ->
                        Surface(
                            modifier = Modifier
                                .height(38.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { hapticTap(); onCharTap(sign) },
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(6.dp),
                            tonalElevation = 2.dp
                        ) {
                            Box(modifier = Modifier.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    text = sign,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }

            TypingLayoutMode.NUM_SYMBOLS -> {
                val numRow1 = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
                val numRow2 = listOf("@", "#", "$", "%", "&", "-", "+", "(", ")", "/")
                val numRow3 = listOf("=", "*", "\"", "'", ":", ";", "!", "?")

                KeyRow(keys = numRow1, shiftState = ShiftState.OFF, onKeyClick = { hapticTap(); onCharTap(it) })
                KeyRow(keys = numRow2, shiftState = ShiftState.OFF, onKeyClick = { hapticTap(); onCharTap(it) })

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    numRow3.forEach { key ->
                        KeyCap(
                            text = key,
                            modifier = Modifier.weight(1f),
                            onClick = { hapticTap(); onCharTap(key) }
                        )
                    }
                    Surface(
                        modifier = Modifier
                            .weight(1.4f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { hapticTap(); onBackspace() },
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        tonalElevation = 2.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Backspace,
                                contentDescription = "Backspace",
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Bottom Bar of Typing Deck
        var dragAccumulator by remember { mutableFloatStateOf(0f) }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // ?123 / ABC Toggle
            Surface(
                modifier = Modifier
                    .weight(1.3f)
                    .height(44.dp)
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
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // বাংলা / EN Toggle
            Surface(
                modifier = Modifier
                    .weight(1.3f)
                    .height(44.dp)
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
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Quick Voice Trigger
            Surface(
                modifier = Modifier
                    .size(44.dp)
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
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            // Spacebar with Swipe Cursor Control
            Box(
                modifier = Modifier
                    .weight(3.5f)
                    .height(44.dp)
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
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Period / Bengali Dari
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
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

            // Enter / Action Key
            Surface(
                modifier = Modifier
                    .weight(1.4f)
                    .height(44.dp)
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
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }
    }
}
