// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh & Swaralipi contributors

import { useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { LANGUAGES } from "../constants/languages.js";
import {
  defaultModelForProvider,
  filterRegistryModels,
  formatModelOptionLabel,
  useModelRegistry,
} from "../hooks/useModelRegistry.js";
import "../views/HomeHistoryV2.css";

export function formatSecs(s) {
  if (!s || isNaN(s)) return "0:00";
  const m = Math.floor(s / 60);
  const sec = Math.floor(s % 60);
  return `${m}:${sec < 10 ? "0" : ""}${sec}`;
}

export function formatLatency(ms) {
  if (ms === null || ms === undefined || ms === 0) return "—";
  if (ms < 1000) return `${ms}ms`;
  return `${(ms / 1000).toFixed(1)}s`;
}

export function countWords(text) {
  if (!text) return 0;
  return text.trim().split(/\s+/).filter(Boolean).length;
}

export function calculateWpm(words, durationMs) {
  if (!words || !durationMs || durationMs < 600) return null;
  const secs = durationMs / 1000;
  const wpm = Math.round((words / secs) * 60);
  return wpm > 0 && wpm < 500 ? `${wpm} WPM` : null;
}

export function AppWindowIcon() {
  return (
    <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
      <rect x="2" y="3" width="20" height="14" rx="2" ry="2" />
      <line x1="8" y1="21" x2="16" y2="21" />
      <line x1="12" y1="17" x2="12" y2="21" />
    </svg>
  );
}

export function TrashIcon() {
  return (
    <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
      <path d="M3 6h18" />
      <path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6" />
      <path d="M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2" />
      <line x1="10" y1="11" x2="10" y2="17" />
      <line x1="14" y1="11" x2="14" y2="17" />
    </svg>
  );
}

export default function RecordingCardV2({
  rec,
  onTogglePin,
  onRequestDelete,
  onOpenRerunTrans,
  onOpenRerunPost,
}) {
  const { recording, transcription_tries, post_process_tries } = rec;
  const [activePhase, setActivePhase] = useState(
    post_process_tries && post_process_tries.length > 0 ? "phase2" : "phase1"
  );
  const [transTryIdx, setTransTryIdx] = useState(
    transcription_tries && transcription_tries.length > 0 ? transcription_tries.length - 1 : 0
  );
  const [postTryIdx, setPostTryIdx] = useState(
    post_process_tries && post_process_tries.length > 0 ? post_process_tries.length - 1 : 0
  );
  const [copied, setCopied] = useState(false);

  // Audio player state
  const [audioUrl, setAudioUrl] = useState(null);
  const [audioLoading, setAudioLoading] = useState(false);
  const [audioError, setAudioError] = useState("");
  const [audioState, setAudioState] = useState(rec.audio_state || "local");
  const [isPlaying, setIsPlaying] = useState(false);
  const [currentTime, setCurrentTime] = useState(0);
  const [audioDuration, setAudioDuration] = useState(recording.duration_ms / 1000);
  const audioRef = useRef(null);

  useEffect(() => {
    setAudioState(rec.audio_state || "local");
  }, [rec.audio_state]);

  async function togglePlayAudio() {
    if (!audioUrl) {
      setAudioLoading(true);
      setAudioError("");
      try {
        const dataUri = await invoke("get_recording_audio_bytes", {
          recordingId: recording.id,
        });
        setAudioUrl(dataUri);
        setAudioState("local");
        setTimeout(() => {
          if (audioRef.current) {
            audioRef.current.play().catch(() => {});
            setIsPlaying(true);
          }
        }, 50);
      } catch (err) {
        const msg = typeof err === "string" ? err : err?.message || "Audio unavailable";
        setAudioError(msg);
      } finally {
        setAudioLoading(false);
      }
      return;
    }

    if (audioRef.current) {
      if (isPlaying) {
        audioRef.current.pause();
        setIsPlaying(false);
      } else {
        audioRef.current.play().catch(() => {});
        setIsPlaying(true);
      }
    }
  }

  function handleAudioTimeUpdate() {
    if (audioRef.current) {
      setCurrentTime(audioRef.current.currentTime);
      if (audioRef.current.duration) setAudioDuration(audioRef.current.duration);
    }
  }

  function handleAudioEnded() {
    setIsPlaying(false);
    setCurrentTime(0);
  }

  const currentTransTry = transcription_tries[transTryIdx] || transcription_tries[0];
  const currentPostTry = post_process_tries[postTryIdx] || post_process_tries[0];

  const displayText =
    activePhase === "phase2" && currentPostTry
      ? currentPostTry.output_text
      : currentTransTry?.transcript_text || "";

  const words = countWords(displayText);
  const chars = displayText.length;
  const wpm = calculateWpm(words, recording.duration_ms);
  const appDisplay = recording.foreground_app_display || recording.foreground_app || null;

  const activeModel = activePhase === "phase2" ? currentPostTry?.model : currentTransTry?.model;
  const activeProvider = activePhase === "phase2" ? currentPostTry?.provider : currentTransTry?.provider;
  const activeLatency = activePhase === "phase2" ? currentPostTry?.latency_ms : currentTransTry?.latency_ms;

  async function copyToClipboard() {
    try {
      await navigator.clipboard.writeText(displayText);
      setCopied(true);
      setTimeout(() => setCopied(false), 1200);
    } catch (e) {
      console.error("copy failed", e);
    }
  }

  const dateObj = new Date(recording.created_at * 1000);
  const dateStr = dateObj.toLocaleDateString([], {
    month: "short",
    day: "numeric",
  });
  const timeStr = dateObj.toLocaleTimeString([], {
    hour: "2-digit",
    minute: "2-digit",
  });

  return (
    <div className={`history-card-v2 ${recording.is_pinned ? "pinned-card" : ""}`}>
      <div className="history-card-header">
        <div className="history-meta-left">
          <span className="history-time">{dateStr} · {timeStr}</span>
          {appDisplay && (
            <span className="history-app-pill" title={`Target Application: ${appDisplay}`}>
              <AppWindowIcon /> {appDisplay}
            </span>
          )}
          <span className="history-audio-duration">
            {(recording.duration_ms / 1000).toFixed(1)}s Audio
          </span>
          {recording.file_size_bytes > 0 && (
            <span className="history-audio-duration">
              {(recording.file_size_bytes / 1024).toFixed(0)} KB
            </span>
          )}
        </div>

        <div className="history-actions-right">
          <button
            type="button"
            className={`btn-icon-v2 ${recording.is_pinned ? "pinned" : ""}`}
            onClick={onTogglePin}
            title={recording.is_pinned ? "Unpin recording" : "Pin recording"}
          >
            {recording.is_pinned ? "★" : "☆"}
          </button>
          <button
            type="button"
            className="btn-icon-v2 danger"
            onClick={onRequestDelete}
            title="Delete recording"
          >
            <TrashIcon />
          </button>
        </div>
      </div>

      {/* Built-in Audio Player / Retention State */}
      {audioState === "text_only" && !audioUrl ? (
        <div className="audio-state-bar">
          <span>Text only · local audio pruned to save space</span>
        </div>
      ) : audioState === "cloud_only" && !audioUrl ? (
        <div className="audio-state-bar">
          <span>Stored in cloud backup (local audio pruned)</span>
          <button
            type="button"
            className="btn-rerun"
            disabled={audioLoading}
            onClick={togglePlayAudio}
          >
            {audioLoading ? "Downloading…" : "☁ Download & Play"}
          </button>
        </div>
      ) : (
        <div className="inline-audio-player">
          <button
            type="button"
            className="audio-play-btn"
            disabled={audioLoading}
            onClick={togglePlayAudio}
            title={isPlaying ? "Pause" : "Play recording"}
          >
            {audioLoading ? "…" : isPlaying ? "⏸" : "▶"}
          </button>

          <input
            type="range"
            min={0}
            max={audioDuration || 1}
            step={0.1}
            value={currentTime}
            onChange={(e) => {
              const t = parseFloat(e.target.value);
              setCurrentTime(t);
              if (audioRef.current) audioRef.current.currentTime = t;
            }}
            className="audio-track-slider"
          />

          <span className="audio-time-label">
            {formatSecs(currentTime)} / {formatSecs(audioDuration)}
          </span>

          {audioUrl && (
            <audio
              ref={audioRef}
              src={audioUrl}
              onTimeUpdate={handleAudioTimeUpdate}
              onEnded={handleAudioEnded}
            />
          )}
        </div>
      )}
      {audioError && <div className="audio-error-text">{audioError}</div>}

      {/* Phase selection and Try selector */}
      <div className="phase-selection-bar">
        <div className="phase-tabs">
          <button
            type="button"
            className={`phase-tab-btn ${activePhase === "phase1" ? "active-phase" : ""}`}
            onClick={() => setActivePhase("phase1")}
          >
            Phase 1: Transcribe ({transcription_tries.length})
          </button>
          {post_process_tries.length > 0 && (
            <button
              type="button"
              className={`phase-tab-btn ${activePhase === "phase2" ? "active-phase" : ""}`}
              onClick={() => setActivePhase("phase2")}
            >
              Phase 2: Formatted ({post_process_tries.length})
            </button>
          )}
        </div>

        {/* Multi-Try Version Pill Switcher */}
        {activePhase === "phase1" && transcription_tries.length > 1 && (
          <div className="try-switcher">
            <span className="muted x-small">Tries:</span>
            {transcription_tries.map((t, idx) => (
              <button
                key={t.id}
                type="button"
                className={`try-pill ${transTryIdx === idx ? "active-try" : ""}`}
                onClick={() => setTransTryIdx(idx)}
              >
                #{idx + 1}
              </button>
            ))}
          </div>
        )}

        {activePhase === "phase2" && post_process_tries.length > 1 && (
          <div className="try-switcher">
            <span className="muted x-small">Tries:</span>
            {post_process_tries.map((p, idx) => (
              <button
                key={p.id}
                type="button"
                className={`try-pill ${postTryIdx === idx ? "active-try" : ""}`}
                onClick={() => setPostTryIdx(idx)}
              >
                #{idx + 1}
              </button>
            ))}
          </div>
        )}
      </div>

      {/* Main Content Box */}
      <div className="history-content-box">
        <div className="content-top-badges">
          <div className="badge-info-cluster">
            {/* Prominent Model Badge */}
            {activeModel && (
              <span className="badge badge-model" title={`AI Model that generated this response: ${activeModel}`}>
                ✨ {activeModel}
              </span>
            )}

            {/* Provider */}
            {activeProvider && (
              <span className="badge badge-provider" title={`Provider: ${activeProvider}`}>
                {activeProvider.toUpperCase()}
              </span>
            )}

            {/* Smart Latency Display: <1000ms => Xms, >=1000ms => X.Xs */}
            {activeLatency !== undefined && (
              <span className="badge badge-latency" title={`Processing latency: ${activeLatency}ms`}>
                ⚡ {formatLatency(activeLatency)}
              </span>
            )}

            {/* Word count */}
            <span className="badge badge-stat" title="Total word count">
              📝 {words} {words === 1 ? "word" : "words"}
            </span>

            {/* Character count */}
            <span className="badge badge-stat" title="Total character count">
              🔤 {chars} chars
            </span>

            {/* Speech rate (Words Per Minute) */}
            {wpm && (
              <span className="badge badge-wpm" title="Speech speed pacing (Words Per Minute)">
                🎙️ {wpm}
              </span>
            )}

            {/* Phase 1 mode */}
            {activePhase === "phase1" && currentTransTry && (
              <span className="badge badge-phase1" title={`Mode: ${currentTransTry.mode}`}>
                {currentTransTry.mode.toUpperCase()}
              </span>
            )}

            {/* Phase 2 context info */}
            {activePhase === "phase2" && currentPostTry && (
              <>
                <span className="badge badge-active-glow" title="Context Mode">
                  {currentPostTry.mode_name}
                </span>
                {currentPostTry.thinking_level && (
                  <span className="badge badge-thinking" title="Thinking Level">
                    🧠 {currentPostTry.thinking_level}
                  </span>
                )}
              </>
            )}
          </div>

          <button
            type="button"
            className={`btn-action ${copied ? "copied" : ""}`}
            onClick={copyToClipboard}
            style={{ padding: "3px 8px", fontSize: "11px" }}
          >
            {copied ? "✓ Copied" : "Copy"}
          </button>
        </div>

        <div className="text-body-v2">
          {displayText || (transcription_tries.length === 0 ? "(No transcript captured — tap Re-Transcribe Audio to retry)" : "(Empty output)")}
        </div>

        {activePhase === "phase2" && currentPostTry?.prompt_snapshot && (
          <div className="prompt-snapshot-tag">
            <strong>Prompt Snapshot:</strong> {currentPostTry.prompt_snapshot}
          </div>
        )}
      </div>

      {/* Footer Actions: Re-Run Controls */}
      <div className="history-card-footer">
        <div className="rerun-actions">
          <button
            type="button"
            className="btn-rerun"
            onClick={onOpenRerunTrans}
            title="Re-run Phase 1 speech-to-text on this audio file"
          >
            🔄 Re-Transcribe Audio
          </button>
          {currentTransTry && (
            <button
              type="button"
              className="btn-rerun"
              onClick={() => onOpenRerunPost(currentTransTry)}
              title="Run Phase 2 LLM formatting on this transcript"
            >
              ✨ Re-Run LLM Post-Process
            </button>
          )}
        </div>
      </div>
    </div>
  );
}

export function RerunTranscribeModal({ rec, onClose, onSuccess }) {
  const { models } = useModelRegistry();
  const [provider, setProvider] = useState("gemini");
  const [model, setModel] = useState("gemini-auto-fallback");
  const [language, setLanguage] = useState("bn-IN");
  const [mode, setMode] = useState("smart");
  const [useActiveVocab, setUseActiveVocab] = useState(true);
  const [activeVocabTerms, setActiveVocabTerms] = useState([]);
  const [showPaidModels, setShowPaidModels] = useState(false);
  const [errorMsg, setErrorMsg] = useState("");
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    invoke("list_vocabulary_profiles")
      .then((profiles) => {
        const terms = [];
        for (const p of profiles || []) {
          if (!p.is_active) continue;
          for (const t of p.terms || []) {
            if (t && !terms.includes(t)) terms.push(t);
          }
        }
        setActiveVocabTerms(terms);
      })
      .catch(() => {});
  }, []);

  const modelOptions =
    provider === "tinyasr"
      ? []
      : filterRegistryModels(models, { provider, kind: "stt", showPaid: showPaidModels });

  async function handleRerun(e) {
    e.preventDefault();
    setErrorMsg("");
    try {
      setLoading(true);
      const res = await invoke("rerun_transcription", {
        recordingId: rec.recording.id,
        provider,
        model,
        mode,
        language,
        customVocabulary: useActiveVocab ? activeVocabTerms : [],
      });
      onSuccess(res);
    } catch (err) {
      console.error("Rerun transcription error:", err);
      setErrorMsg(String(err));
      setLoading(false);
    }
  }

  return (
    <div className="modal-backdrop" onClick={onClose}>
      <div className="modal-content" onClick={(e) => e.stopPropagation()} style={{ maxWidth: "500px" }}>
        <div className="modal-header">
          <h2>Re-Transcribe Audio</h2>
          <button type="button" className="modal-close-btn" onClick={onClose}>✕</button>
        </div>
        {errorMsg && <div className="inline-error-banner" role="alert">{errorMsg}</div>}
        <form onSubmit={handleRerun}>
          <div className="form-group-row">
            <div className="form-group flex-1">
              <label>Transcription Provider</label>
              <select
                value={provider}
                onChange={(e) => {
                  const p = e.target.value;
                  setProvider(p);
                  if (p === "gemini") {
                    setModel("gemini-auto-fallback");
                  } else if (p === "tinyasr") {
                    setModel("tinyasr:bn");
                    setLanguage("bn-IN");
                  } else {
                    setModel(defaultModelForProvider(models, "groq", "stt"));
                  }
                }}
              >
                <option value="gemini">Google Gemini (Bengali & Multilingual)</option>
                <option value="groq">Groq Whisper (English / Multilingual)</option>
                <option value="tinyasr">Local TinyASR (Offline Bengali · WAV only)</option>
              </select>
            </div>
            <div className="form-group" style={{ width: "170px" }}>
              <label>Language</label>
              <select value={language} onChange={(e) => setLanguage(e.target.value)}>
                {LANGUAGES.map((l) => (
                  <option key={l.code} value={l.code}>{l.label}</option>
                ))}
              </select>
            </div>
          </div>

          <div className="form-group">
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 6 }}>
              <label style={{ margin: 0 }}>Select Model</label>
              {provider === "gemini" && (
                <label className="paid-toggle-inline" style={{ margin: 0 }}>
                  <input
                    type="checkbox"
                    checked={showPaidModels}
                    onChange={(e) => setShowPaidModels(e.target.checked)}
                  />
                  Show paid-tier models
                </label>
              )}
            </div>
            {provider === "gemini" ? (
              <select value={model} onChange={(e) => setModel(e.target.value)}>
                <option value="gemini-auto-fallback">
                  ✨ Auto Fallback (3.5-transcribe → 4-hydrogen → 3.8-flash → 3.5-flash-lite)
                </option>
                {modelOptions.map((m) => (
                  <option key={m.id} value={m.id}>{formatModelOptionLabel(m)}</option>
                ))}
              </select>
            ) : provider === "groq" ? (
              <select value={model} onChange={(e) => setModel(e.target.value)}>
                {modelOptions.map((m) => (
                  <option key={m.id} value={m.id}>{formatModelOptionLabel(m)}</option>
                ))}
              </select>
            ) : (
              <div style={{ fontSize: "12px", color: "var(--text-muted)" }}>
                Uses installed local <code>bn.tzf</code> pack. (Opus re-decode support coming soon; works immediately for WAV files.)
              </div>
            )}
          </div>

          <div className="form-group">
            <label>Mode</label>
            <select value={mode} onChange={(e) => setMode(e.target.value)}>
              <option value="smart">SMART Mode (Punctuation, Disfluency removal)</option>
              <option value="verbatim">VERBATIM Mode (Raw word-for-word)</option>
            </select>
          </div>

          <div className="form-group" style={{ marginBottom: 8 }}>
            <label className="checkbox-label">
              <input
                type="checkbox"
                checked={useActiveVocab}
                onChange={(e) => setUseActiveVocab(e.target.checked)}
              />
              <span>Include active Vocabulary Profiles ({activeVocabTerms.length} terms)</span>
            </label>
          </div>

          <div className="modal-actions">
            <button type="button" className="btn-action" onClick={onClose}>Cancel</button>
            <button type="submit" className="btn-primary" disabled={loading}>
              {loading ? "Transcribing…" : "Run Phase 1 Again"}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}

export function RerunPostProcessModal({ rec, transTry, modes, onClose, onSuccess }) {
  const { models } = useModelRegistry();
  const initialMode = modes?.[0] || null;
  const initProvider = (initialMode?.phase2_provider || "gemini").toLowerCase();
  const initModel =
    initialMode?.phase2_model || defaultModelForProvider(models, initProvider, "llm");

  const [selectedModeId, setSelectedModeId] = useState(initialMode?.id ?? "");
  const [provider, setProvider] = useState(initProvider);
  const [model, setModel] = useState(initModel);
  const [customModel, setCustomModel] = useState(false);
  const [thinkingLevel, setThinkingLevel] = useState(initialMode?.thinking_level || "low");
  const [prompt, setPrompt] = useState(initialMode?.system_prompt || "");
  const [showPaidModels, setShowPaidModels] = useState(false);
  const [errorMsg, setErrorMsg] = useState("");
  const [loading, setLoading] = useState(false);

  const modelOptions = filterRegistryModels(models, {
    provider,
    kind: "llm",
    showPaid: showPaidModels,
  });

  function handleModeChange(id) {
    setSelectedModeId(id);
    const m = modes.find((item) => item.id === parseInt(id, 10));
    if (m) {
      const nextProv = (m.phase2_provider || "gemini").toLowerCase();
      setProvider(nextProv);
      setModel(m.phase2_model || defaultModelForProvider(models, nextProv, "llm"));
      setCustomModel(false);
      setThinkingLevel(m.thinking_level || "low");
      setPrompt(m.system_prompt || "");
    }
  }

  async function handleRerun(e) {
    e.preventDefault();
    setErrorMsg("");
    try {
      setLoading(true);
      const chosenMode = modes.find((m) => m.id === parseInt(selectedModeId, 10));
      const res = await invoke("rerun_post_process", {
        recordingId: rec.recording.id,
        transcriptionTryId: transTry.id,
        modeName: chosenMode ? chosenMode.name : "Custom",
        provider,
        model: model.trim() || defaultModelForProvider(models, provider, "llm"),
        thinkingLevel: provider === "gemini" ? thinkingLevel : null,
        prompt,
      });
      onSuccess(res);
    } catch (err) {
      console.error("Rerun post-processing error:", err);
      setErrorMsg(String(err));
      setLoading(false);
    }
  }

  return (
    <div className="modal-backdrop" onClick={onClose}>
      <div className="modal-content" onClick={(e) => e.stopPropagation()} style={{ maxWidth: "540px" }}>
        <div className="modal-header">
          <h2>Re-Run Phase 2 LLM Post-Processing</h2>
          <button type="button" className="modal-close-btn" onClick={onClose}>✕</button>
        </div>
        {errorMsg && <div className="inline-error-banner" role="alert">{errorMsg}</div>}
        <form onSubmit={handleRerun}>
          <div className="form-group">
            <label>Choose Context Preset</label>
            <select
              value={selectedModeId}
              onChange={(e) => handleModeChange(e.target.value)}
            >
              {modes.map((m) => (
                <option key={m.id} value={m.id}>
                  {m.icon} {m.name}
                </option>
              ))}
            </select>
          </div>

          <div className="form-group-row">
            <div className="form-group" style={{ width: "165px" }}>
              <label>Provider</label>
              <select
                value={provider}
                onChange={(e) => {
                  const p = e.target.value;
                  setProvider(p);
                  setCustomModel(false);
                  setModel(defaultModelForProvider(models, p, "llm"));
                }}
              >
                <option value="gemini">Google Gemini</option>
                <option value="groq">Groq</option>
                <option value="cerebras">Cerebras</option>
              </select>
            </div>
            <div className="form-group flex-1">
              <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 6 }}>
                <label style={{ margin: 0 }}>Model</label>
                {provider === "gemini" && (
                  <label className="paid-toggle-inline" style={{ margin: 0 }}>
                    <input
                      type="checkbox"
                      checked={showPaidModels}
                      onChange={(e) => setShowPaidModels(e.target.checked)}
                    />
                    Show paid
                  </label>
                )}
              </div>
              {customModel ? (
                <input
                  type="text"
                  value={model}
                  onChange={(e) => setModel(e.target.value)}
                  placeholder="Enter exact model ID…"
                />
              ) : (
                <select
                  value={model}
                  onChange={(e) => {
                    if (e.target.value === "__custom__") {
                      setCustomModel(true);
                    } else {
                      setModel(e.target.value);
                    }
                  }}
                >
                  {modelOptions.map((m) => (
                    <option key={m.id} value={m.id}>{formatModelOptionLabel(m)}</option>
                  ))}
                  {model && !modelOptions.some((m) => m.id === model) && (
                    <option value={model}>{model} (Current)</option>
                  )}
                  <option value="__custom__">Custom model ID…</option>
                </select>
              )}
            </div>
          </div>

          {provider === "gemini" && (
            <div className="form-group" style={{ maxWidth: "180px" }}>
              <label>Thinking Level</label>
              <select value={thinkingLevel} onChange={(e) => setThinkingLevel(e.target.value)}>
                <option value="minimal">Minimal (Fastest)</option>
                <option value="low">Low</option>
                <option value="medium">Medium</option>
                <option value="high">High (Deep reasoning)</option>
              </select>
            </div>
          )}

          <div className="form-group">
            <label>Prompt Instruction</label>
            <textarea
              rows={4}
              value={prompt}
              onChange={(e) => setPrompt(e.target.value)}
            />
          </div>

          <div className="modal-actions">
            <button type="button" className="btn-action" onClick={onClose}>Cancel</button>
            <button type="submit" className="btn-primary" disabled={loading}>
              {loading ? "Processing…" : "Run Phase 2 Again"}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
