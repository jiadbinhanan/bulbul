// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

package com.swaralipi.app

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

data class ProcessAudioOptions(
    val language: String = "auto",
    val contextModeId: Long = 1L,
    val phase1Mode: String? = null,
    val vocabEnabled: Boolean = true,
    val vocabProfileId: Long? = null,
    val phase2Enabled: Boolean? = null,
    val phase2Provider: String? = null,
    val phase2Model: String? = null,
    val thinkingLevel: String? = null,
    val selectedText: String? = null,
    val sttProvider: String? = null,
    val sttModel: String? = null,
    val hybridCleanupEnabled: Boolean? = null,
    val preTranscribedText: String? = null,
    val appPkg: String? = null,
    val appName: String? = null
) {
    fun toJson(): String {
        val obj = JSONObject()
        obj.put("language", language)
        obj.put("context_mode_id", contextModeId)
        phase1Mode?.let { obj.put("phase1_mode", it) }
        obj.put("vocab_enabled", vocabEnabled)
        vocabProfileId?.let { obj.put("vocab_profile_id", it) }
        phase2Enabled?.let { obj.put("phase2_enabled", it) }
        phase2Provider?.let { obj.put("phase2_provider", it) }
        phase2Model?.let { obj.put("phase2_model", it) }
        thinkingLevel?.let { obj.put("thinking_level", it) }
        selectedText?.let { obj.put("selected_text", it) }
        sttProvider?.let { obj.put("stt_provider", it) }
        sttModel?.let { obj.put("stt_model", it) }
        hybridCleanupEnabled?.let { obj.put("hybrid_cleanup_enabled", it) }
        preTranscribedText?.let { obj.put("pre_transcribed_text", it) }
        appPkg?.let { obj.put("app_pkg", it) }
        appName?.let { obj.put("app_name", it) }
        return obj.toString()
    }
}

data class ProcessAudioResult(
    val recordingId: String,
    val phase1RawText: String,
    val phase2ProcessedText: String,
    val activeText: String,
    val transcriptionTryId: Long,
    val postProcessTryId: Long?,
    val error: String = ""
) {
    companion object {
        fun fromJson(jsonStr: String): ProcessAudioResult {
            val obj = try {
                JSONObject(jsonStr)
            } catch (_: Throwable) {
                JSONObject()
            }
            return ProcessAudioResult(
                recordingId = obj.optString("recording_id", ""),
                phase1RawText = obj.optString("phase1_raw_text", ""),
                phase2ProcessedText = obj.optString("phase2_processed_text", ""),
                activeText = obj.optString("active_text", ""),
                transcriptionTryId = obj.optLong("transcription_try_id", 0L),
                postProcessTryId = if (obj.has("post_process_try_id") && !obj.isNull("post_process_try_id")) {
                    obj.optLong("post_process_try_id")
                } else null,
                error = obj.optString("error", "")
            )
        }
    }
}

data class HistoryVersionItem(
    val label: String,
    val kind: String,
    val provider: String,
    val model: String,
    val text: String
)

data class HistoryItem(
    val id: String,
    val createdAt: String,
    val durationMs: Long,
    val activeText: String,
    val rawText: String,
    val mode: String,
    val isPinned: Boolean,
    val versions: List<HistoryVersionItem> = emptyList()
)

data class VocabProfileItem(
    val id: Long,
    val name: String,
    val description: String,
    val isActive: Boolean,
    val termCount: Int
)

data class ContextModeItem(
    val id: Long,
    val name: String,
    val description: String,
    val icon: String,
    val defaultPhase1Mode: String,
    val phase2Enabled: Boolean,
    val phase2Provider: String,
    val phase2Model: String,
    val thinkingLevel: String?,
    val language: String = "auto",
    val sttProvider: String = "auto",
    val sttModel: String = "",
    val hybridCleanupEnabled: Boolean = false
)

/**
 * JNI Bridge connecting Android services (InputMethodService, ForegroundService)
 * directly to the unified Swaralipi Rust Core (SQLite, Ogg Opus encoder, TinyASR live streaming,
 * Gemini/Groq/Cerebras, WebDAV sync).
 */
object SwaralipiBridge {
    private const val TAG = "SwaralipiBridge"

    init {
        try {
            System.loadLibrary("swaralipi_lib")
            Log.i(TAG, "Native library swaralipi_lib loaded successfully")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load native library swaralipi_lib", t)
        }
    }

    @JvmStatic
    external fun initDataDir(dirPath: String)

    fun ensureInitialized(context: android.content.Context) {
        try {
            val dir = SwaralipiConfig.dataDir(context)
            initDataDir(dir.absolutePath)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initDataDir", t)
        }
    }

    @JvmStatic
    external fun processVoiceAudio(
        pcmBytes: ByteArray,
        sampleRate: Int,
        language: String,
        contextModeId: Long
    ): String

    @JvmStatic
    external fun processVoiceAudioWithOptions(
        pcmBytes: ByteArray,
        sampleRate: Int,
        optionsJson: String
    ): String

    @JvmStatic
    external fun transformSelectedText(
        selectedText: String,
        actionType: String,
        customPrompt: String?
    ): String

    @JvmStatic
    external fun transformSelectedTextV2(
        selectedText: String,
        optionsJson: String
    ): String

    fun safeTransformSelectedTextV2(
        selectedText: String,
        action: String,
        sourceLang: String? = null,
        targetLang: String? = null,
        provider: String? = null,
        model: String? = null,
        customPrompt: String? = null
    ): String {
        return try {
            val obj = JSONObject()
            obj.put("action", action)
            sourceLang?.let { obj.put("source_lang", it) }
            targetLang?.let { obj.put("target_lang", it) }
            provider?.let { obj.put("provider", it) }
            model?.let { obj.put("model", it) }
            customPrompt?.let { obj.put("custom_prompt", it) }
            transformSelectedTextV2(selectedText, obj.toString())
        } catch (t: Throwable) {
            Log.w(TAG, "transformSelectedTextV2 failed, falling back", t)
            try { transformSelectedText(selectedText, action, customPrompt) } catch (_: Throwable) { selectedText }
        }
    }

    @JvmStatic
    external fun rerunPhase2(
        recordingId: String,
        transcriptionTryId: Long,
        modeId: Long,
        provider: String?,
        model: String?,
        thinkingLevel: String?
    ): String

    @JvmStatic
    external fun getRecentRecordings(limit: Int): String

    @JvmStatic
    external fun getVocabularyProfiles(): String

    @JvmStatic
    external fun toggleVocabularyProfile(id: Long, active: Boolean): Boolean

    @JvmStatic
    external fun getContextModes(): String

    @JvmStatic
    external fun getActiveContextModeId(): Long

    @JvmStatic
    external fun setActiveContextModeId(id: Long): Long

    fun safeGetActiveContextModeId(fallback: Long): Long = try {
        val id = getActiveContextModeId()
        if (id > 0L) id else fallback
    } catch (_: Throwable) {
        fallback
    }

    fun safeSetActiveContextModeId(id: Long): Long = try {
        val resolved = setActiveContextModeId(id)
        if (resolved > 0L) resolved else id
    } catch (_: Throwable) {
        id
    }

    @JvmStatic
    external fun getDictationPhase(): Int

    fun safeGetDictationPhase(): Int = try {
        getDictationPhase()
    } catch (_: Throwable) {
        0
    }

    @JvmStatic
    external fun getLocalModelStatus(packId: String): String

    @JvmStatic
    external fun unloadLocalModel(): Boolean

    @JvmStatic
    external fun prewarmLocalModel(packId: String)

    @JvmStatic
    external fun startLiveLocalSession(language: String, hotwordsJson: String): String

    @JvmStatic
    external fun pushLiveAudioChunk(pcmBytes: ByteArray, sampleRate: Int): String

    @JvmStatic
    external fun finishLiveLocalSession(): String

    @JvmStatic
    external fun cancelLiveLocalSession()

    @JvmStatic
    external fun syncWebdav(): String

    fun isLocalModelInstalled(packId: String = "bn"): Boolean {
        return try {
            val obj = JSONObject(getLocalModelStatus(packId))
            obj.optBoolean("installed", false)
        } catch (t: Throwable) {
            Log.w(TAG, "isLocalModelInstalled check failed", t)
            false
        }
    }

    fun safeUnloadLocalModel(): Boolean {
        return try {
            unloadLocalModel()
        } catch (t: Throwable) {
            Log.w(TAG, "unloadLocalModel failed", t)
            false
        }
    }

    fun safePrewarmLocalModel(packId: String = "bn") {
        try {
            prewarmLocalModel(packId)
        } catch (t: Throwable) {
            Log.w(TAG, "prewarmLocalModel failed", t)
        }
    }

    fun safeStartLiveLocalSession(language: String, hotwords: List<String> = emptyList()): Boolean {
        return try {
            val hwJson = JSONArray(hotwords).toString()
            startLiveLocalSession(language, hwJson) == "ok"
        } catch (t: Throwable) {
            Log.w(TAG, "startLiveLocalSession failed", t)
            false
        }
    }

    fun safePushLiveAudioChunk(pcmBytes: ByteArray, sampleRate: Int = AudioRecorder.SAMPLE_RATE_HZ): String {
        return try {
            pushLiveAudioChunk(pcmBytes, sampleRate)
        } catch (t: Throwable) {
            Log.w(TAG, "pushLiveAudioChunk failed", t)
            ""
        }
    }

    fun safeFinishLiveLocalSession(): String {
        return try {
            finishLiveLocalSession()
        } catch (t: Throwable) {
            Log.w(TAG, "finishLiveLocalSession failed", t)
            ""
        }
    }

    fun safeCancelLiveLocalSession() {
        try {
            cancelLiveLocalSession()
        } catch (t: Throwable) {
            Log.w(TAG, "cancelLiveLocalSession failed", t)
        }
    }

    fun fetchRecentRecordings(limit: Int = 20): List<HistoryItem> {
        return try {
            val jsonStr = getRecentRecordings(limit)
            val arr = JSONArray(jsonStr)
            val list = mutableListOf<HistoryItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val versionsList = mutableListOf<HistoryVersionItem>()
                val vArr = o.optJSONArray("versions")
                if (vArr != null) {
                    for (j in 0 until vArr.length()) {
                        val v = vArr.optJSONObject(j) ?: continue
                        val txt = v.optString("text", "")
                        if (txt.isNotBlank()) {
                            versionsList.add(
                                HistoryVersionItem(
                                    label = v.optString("label", "Version"),
                                    kind = v.optString("kind", "raw"),
                                    provider = v.optString("provider", ""),
                                    model = v.optString("model", ""),
                                    text = txt
                                )
                            )
                        }
                    }
                }
                val activeText = o.optString("active_text")
                val rawText = o.optString("raw_text")
                if (versionsList.isEmpty()) {
                    if (activeText.isNotBlank()) {
                        versionsList.add(
                            HistoryVersionItem(
                                label = o.optString("mode").ifBlank { "Final" },
                                kind = if (rawText.isNotBlank() && rawText != activeText) "polished" else "raw",
                                provider = "",
                                model = "",
                                text = activeText
                            )
                        )
                    }
                    if (rawText.isNotBlank() && rawText != activeText) {
                        versionsList.add(
                            HistoryVersionItem(
                                label = "Raw Transcript",
                                kind = "raw",
                                provider = "",
                                model = "",
                                text = rawText
                            )
                        )
                    }
                }
                list.add(
                    HistoryItem(
                        id = o.optString("id"),
                        createdAt = o.optString("created_at"),
                        durationMs = o.optLong("duration_ms"),
                        activeText = activeText,
                        rawText = rawText,
                        mode = o.optString("mode"),
                        isPinned = o.optBoolean("is_pinned", false),
                        versions = versionsList
                    )
                )
            }
            list
        } catch (t: Throwable) {
            Log.e(TAG, "fetchRecentRecordings failed", t)
            emptyList()
        }
    }

    fun fetchVocabularyProfiles(): List<VocabProfileItem> {
        return try {
            val jsonStr = getVocabularyProfiles()
            val arr = JSONArray(jsonStr)
            val list = mutableListOf<VocabProfileItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    VocabProfileItem(
                        id = o.optLong("id"),
                        name = o.optString("name"),
                        description = o.optString("description"),
                        isActive = o.optBoolean("is_active", false),
                        termCount = o.optInt("term_count", 0)
                    )
                )
            }
            list
        } catch (t: Throwable) {
            Log.e(TAG, "fetchVocabularyProfiles failed", t)
            emptyList()
        }
    }

    fun fetchContextModes(): List<ContextModeItem> {
        return try {
            val jsonStr = getContextModes()
            val arr = JSONArray(jsonStr)
            val list = mutableListOf<ContextModeItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    ContextModeItem(
                        id = o.optLong("id"),
                        name = o.optString("name"),
                        description = o.optString("description", ""),
                        icon = o.optString("icon", "⚡"),
                        defaultPhase1Mode = o.optString("default_phase1_mode", "smart"),
                        phase2Enabled = o.optBoolean("phase2_enabled", false),
                        phase2Provider = o.optString("phase2_provider", "gemini"),
                        phase2Model = o.optString("phase2_model", "gemini-3.8-flash"),
                        thinkingLevel = if (o.has("thinking_level") && !o.isNull("thinking_level")) o.optString("thinking_level") else null,
                        language = o.optString("language", "auto"),
                        sttProvider = o.optString("stt_provider", "auto"),
                        sttModel = o.optString("stt_model", ""),
                        hybridCleanupEnabled = o.optBoolean("hybrid_cleanup_enabled", false)
                    )
                )
            }
            list
        } catch (t: Throwable) {
            Log.e(TAG, "fetchContextModes failed", t)
            emptyList()
        }
    }
}
