// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Swaralipi contributors

import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import ConfirmDialog from "../components/ConfirmDialog.jsx";
import { LANGUAGES, languageShortLabel } from "../constants/languages.js";
import {
  defaultModelForProvider,
  filterRegistryModels,
  formatModelOptionLabel,
  providerDisplayName,
  useModelRegistry,
} from "../hooks/useModelRegistry.js";
import { useAnimatedPresence } from "../hooks/useAnimatedPresence.js";
import "./ContextModesView.css";

const PRESET_ICONS = ["⚡", "💻", "✉️", "💬", "🌐", "📝", "🎯", "🛠️", "💡", "🤖"];

export default function ContextModesView() {
  const [modes, setModes] = useState([]);
  const [activeId, setActiveId] = useState(1);
  const [loading, setLoading] = useState(true);
  const [editingMode, setEditingMode] = useState(null);
  const [cachedEditingMode, setCachedEditingMode] = useState(null);
  const modalPresence = useAnimatedPresence(Boolean(editingMode), { exitDuration: 125 });
  const modalMode = editingMode || cachedEditingMode;
  const [isNew, setIsNew] = useState(false);

  useEffect(() => {
    if (editingMode) setCachedEditingMode(editingMode);
  }, [editingMode]);
  const [showPaidModels, setShowPaidModels] = useState(false);
  const [sttRecs, setSttRecs] = useState([]);
  const [formError, setFormError] = useState("");
  const [pendingDeleteId, setPendingDeleteId] = useState(null);
  const [infoMsg, setInfoMsg] = useState("");
  const { models, refreshing, refreshRegistry } = useModelRegistry();

  useEffect(() => {
    loadData(false);
    const silentReload = () => loadData(true);
    const onVisibility = () => {
      if (document.visibilityState === "visible") silentReload();
    };
    const unModes = listen("context-modes-changed", silentReload);
    const unCfg = listen("config-changed", (e) => {
      const id = e?.payload?.active_context_mode_id;
      if (typeof id === "number" && id > 0) {
        setActiveId(id);
      } else {
        silentReload();
      }
    });
    window.addEventListener("swaralipi-app-resume", silentReload);
    window.addEventListener("swaralipi-context-mode-changed", silentReload);
    window.addEventListener("focus", silentReload);
    document.addEventListener("visibilitychange", onVisibility);
    return () => {
      unModes.then((f) => f());
      unCfg.then((f) => f());
      window.removeEventListener("swaralipi-app-resume", silentReload);
      window.removeEventListener("swaralipi-context-mode-changed", silentReload);
      window.removeEventListener("focus", silentReload);
      document.removeEventListener("visibilitychange", onVisibility);
    };
  }, []);

  useEffect(() => {
    if (!editingMode) return;
    let active = true;
    const lang = editingMode.language || "auto";
    invoke("get_stt_recommendations", { language: lang })
      .then((list) => {
        if (active && Array.isArray(list)) setSttRecs(list);
      })
      .catch(() => {
        if (active) setSttRecs([]);
      });
    return () => {
      active = false;
    };
  }, [editingMode?.language, editingMode?.id]);

  async function loadData(silent = false) {
    try {
      if (!silent) setLoading(true);
      const [modesList, cfg] = await Promise.all([
        invoke("list_context_modes"),
        invoke("get_config"),
      ]);
      const nextModes = modesList || [];
      setModes(nextModes);
      const rawId = cfg?.active_context_mode_id || 1;
      const valid = nextModes.some((m) => m.id === rawId);
      setActiveId(valid ? rawId : nextModes[0]?.id || 1);
    } catch (e) {
      console.error("Failed to load context modes:", e);
      if (!silent) setInfoMsg(`Failed to load context modes: ${e}`);
    } finally {
      if (!silent) setLoading(false);
    }
  }

  async function handleSetActive(id) {
    setInfoMsg("");
    try {
      const resolved = await invoke("set_active_context_mode", { id });
      setActiveId(typeof resolved === "number" && resolved > 0 ? resolved : id);
    } catch (e) {
      console.error("Failed to set active mode:", e);
      setInfoMsg(`Failed to set active mode: ${e}`);
    }
  }

  function handleCreateNew() {
    setFormError("");
    setIsNew(true);
    setEditingMode({
      id: null,
      name: "",
      icon: "💻",
      language: "auto",
      stt_provider: "auto",
      stt_model: "",
      hybrid_cleanup_enabled: false,
      system_prompt:
        "You are a professional assistant. Transform the user's spoken thoughts into clear, well-structured text. Preserve technical identifiers and terminology.",
      default_phase1_mode: "smart",
      phase2_enabled: true,
      phase2_provider: "gemini",
      phase2_model: defaultModelForProvider(models, "gemini", "llm"),
      thinking_level: "low",
      hotkey: "",
      sort_order: modes.length + 1,
    });
  }

  function handleEdit(mode) {
    setFormError("");
    setIsNew(false);
    setEditingMode({
      ...mode,
      language: mode.language || "auto",
      stt_provider: mode.stt_provider || "auto",
      stt_model: mode.stt_model || "",
      hybrid_cleanup_enabled: !!mode.hybrid_cleanup_enabled,
      default_phase1_mode: (mode.default_phase1_mode || "smart").toLowerCase(),
      phase2_provider: mode.phase2_provider || "gemini",
      phase2_model:
        mode.phase2_model || defaultModelForProvider(models, mode.phase2_provider || "gemini", "llm"),
      hotkey: mode.hotkey || "",
    });
  }

  function handleDuplicate(mode) {
    setFormError("");
    setIsNew(true);
    setEditingMode({
      ...mode,
      id: null,
      name: `${mode.name} (Copy)`,
      language: mode.language || "auto",
      stt_provider: mode.stt_provider || "auto",
      stt_model: mode.stt_model || "",
      hybrid_cleanup_enabled: !!mode.hybrid_cleanup_enabled,
      hotkey: "",
      sort_order: modes.length + 1,
    });
  }

  async function confirmDelete() {
    const id = pendingDeleteId;
    setPendingDeleteId(null);
    if (!id) return;
    if (modes.length <= 1) {
      setInfoMsg("At least one context mode must remain.");
      return;
    }
    try {
      await invoke("delete_context_mode", { id });
      if (activeId === id) {
        const remaining = modes.filter((m) => m.id !== id);
        if (remaining.length > 0) {
          await handleSetActive(remaining[0].id);
        }
      }
      await loadData(true);
    } catch (e) {
      console.error("Failed to delete context mode:", e);
      setInfoMsg(`Failed to delete mode: ${e}`);
    }
  }

  async function handleSaveModal(e) {
    e.preventDefault();
    setFormError("");
    if (!editingMode.name.trim()) {
      setFormError("Please enter a mode name.");
      return;
    }

    try {
      await invoke("save_context_mode", {
        id: editingMode.id,
        name: editingMode.name.trim(),
        icon: editingMode.icon || "💻",
        systemPrompt: editingMode.system_prompt || "",
        defaultPhase1Mode: editingMode.default_phase1_mode || "smart",
        phase2Enabled: Boolean(editingMode.phase2_enabled),
        phase2Provider: editingMode.phase2_provider || "gemini",
        phase2Model:
          editingMode.phase2_model ||
          defaultModelForProvider(models, editingMode.phase2_provider || "gemini", "llm"),
        thinkingLevel:
          editingMode.phase2_enabled && editingMode.phase2_provider === "gemini"
            ? editingMode.thinking_level || "low"
            : null,
        hotkey: editingMode.hotkey?.trim() ? editingMode.hotkey.trim() : null,
        sortOrder: editingMode.sort_order || 0,
        language: editingMode.language || "auto",
        sttProvider: editingMode.stt_provider || "auto",
        sttModel: editingMode.stt_model || "",
        hybridCleanupEnabled: Boolean(editingMode.hybrid_cleanup_enabled),
        appPatternsJson: editingMode.app_patterns_json || "[]",
      });

      setEditingMode(null);
      await loadData(true);
    } catch (err) {
      console.error("Failed to save context mode:", err);
      setFormError(`Error saving mode: ${err}`);
    }
  }

  const p2Provider = editingMode?.phase2_provider || "gemini";
  const p2ModelOptions = filterRegistryModels(models, {
    provider: p2Provider,
    kind: "llm",
    showPaid: showPaidModels,
  });
  const sttProv = editingMode?.stt_provider || "auto";
  const sttModelOptions =
    sttProv === "gemini" || sttProv === "groq"
      ? filterRegistryModels(models, {
          provider: sttProv,
          kind: "stt",
          showPaid: showPaidModels,
        })
      : [];

  return (
    <div className="page context-modes-page">
      <header className="page-header">
        <div className="header-text">
          <h1>Context Modes & AI Presets</h1>
          <p className="muted small">
            Single source of truth for every dictation. Each mode picks its language, STT engine (Local TinyASR / Gemini / Groq), and optional Phase 2 LLM post-processing.
          </p>
        </div>
        <div style={{ display: "flex", gap: "8px", alignItems: "center" }}>
          <button
            type="button"
            className="btn-action"
            disabled={refreshing}
            onClick={() => refreshRegistry().catch(() => {})}
            title="Fetch latest live models from your configured API keys"
          >
            {refreshing ? "Refreshing…" : "↻ Refresh Models"}
          </button>
          <button type="button" className="btn-primary new-mode-btn" onClick={handleCreateNew}>
            + New Mode
          </button>
        </div>
      </header>

      {infoMsg && (
        <div className="inline-error-banner" role="alert">
          {infoMsg}
          <button
            type="button"
            className="modal-close-btn"
            style={{ float: "right" }}
            onClick={() => setInfoMsg("")}
          >
            ✕
          </button>
        </div>
      )}

      {loading ? (
        <div className="modes-loading">Loading context modes...</div>
      ) : (
        <div className="modes-grid">
          {modes.map((mode) => {
            const isActive = activeId === mode.id;
            const mLang = mode.language && mode.language !== "auto" ? mode.language : null;
            const mStt = mode.stt_provider && mode.stt_provider !== "auto" ? mode.stt_provider : null;
            return (
              <div key={mode.id} className={`mode-card ${isActive ? "active-mode" : ""}`}>
                <div className="mode-card-header">
                  <div className="mode-title-wrap">
                    <span className="mode-icon">{mode.icon}</span>
                    <h3 className="mode-name">{mode.name}</h3>
                  </div>
                  {isActive ? (
                    <span className="badge badge-active-glow">Active Mode</span>
                  ) : (
                    <button
                      type="button"
                      className="btn-activate"
                      onClick={() => handleSetActive(mode.id)}
                    >
                      Set Active
                    </button>
                  )}
                </div>

                <div className="mode-badges-row">
                  <span className="badge badge-lang">
                    {mLang ? languageShortLabel(mLang) : "Auto Lang"}
                  </span>
                  <span className="badge badge-stt">
                    {mStt ? providerDisplayName(mStt) : "Auto Engine"}
                  </span>
                  <span className="badge badge-phase1">
                    P1: {(mode.default_phase1_mode || "SMART").toUpperCase()}
                  </span>
                  {mode.phase2_enabled ? (
                    <>
                      <span className="badge badge-provider">
                        {providerDisplayName(mode.phase2_provider)}
                      </span>
                      <span className="badge badge-model">{mode.phase2_model}</span>
                      {mode.phase2_provider === "gemini" && mode.thinking_level && (
                        <span className="badge badge-thinking">
                          Think: {mode.thinking_level}
                        </span>
                      )}
                    </>
                  ) : mode.hybrid_cleanup_enabled || mode.stt_provider === "tinyasr_hybrid" ? (
                    <span className="badge badge-thinking">Smart Hybrid Cleanup</span>
                  ) : (
                    <span className="badge badge-direct">Direct (Skip Phase 2)</span>
                  )}
                  {mode.hotkey && <span className="badge badge-hotkey">{mode.hotkey}</span>}
                </div>

                <div className="mode-prompt-preview">
                  <span className="prompt-label">System Instruction:</span>
                  <p className="prompt-text">
                    {mode.phase2_enabled && mode.system_prompt
                      ? mode.system_prompt
                      : "Pasted directly from Phase 1 STT at maximum speed."}
                  </p>
                </div>

                <div className="mode-card-actions">
                  <button type="button" className="btn-action" onClick={() => handleEdit(mode)}>
                    Edit
                  </button>
                  <button type="button" className="btn-action" onClick={() => handleDuplicate(mode)}>
                    Duplicate
                  </button>
                  {modes.length > 1 && (
                    <button
                      type="button"
                      className="btn-action btn-danger-action"
                      onClick={() => setPendingDeleteId(mode.id)}
                    >
                      Delete
                    </button>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      )}

      {modalPresence.mounted && modalMode && ((editingMode) => (
        <div
          className={`modal-backdrop ${modalPresence.isClosing ? "exiting" : ""}`}
          onAnimationEnd={modalPresence.onAnimationEnd}
          onClick={() => !modalPresence.isClosing && setEditingMode(null)}
        >
          <div className="modal-content mode-edit-modal" onClick={(e) => e.stopPropagation()}>
            <div className="modal-header">
              <h2>{isNew ? "Create Context Mode" : `Edit "${editingMode.name}"`}</h2>
              <button
                type="button"
                className="modal-close-btn"
                onClick={() => setEditingMode(null)}
              >
                ✕
              </button>
            </div>

            {formError && <div className="inline-error-banner" role="alert">{formError}</div>}

            <form onSubmit={handleSaveModal}>
              <div className="form-group-row">
                <div className="form-group flex-1">
                  <label>Mode Name</label>
                  <input
                    type="text"
                    required
                    value={editingMode.name}
                    onChange={(e) => setEditingMode({ ...editingMode, name: e.target.value })}
                    placeholder="e.g. Coding Agent Prompt, Email Polish"
                  />
                </div>
                <div className="form-group" style={{ width: "86px" }}>
                  <label>Icon</label>
                  <select
                    value={editingMode.icon}
                    onChange={(e) => setEditingMode({ ...editingMode, icon: e.target.value })}
                  >
                    {PRESET_ICONS.map((ic) => (
                      <option key={ic} value={ic}>{ic}</option>
                    ))}
                  </select>
                </div>
              </div>

              {/* STAGE 1: LANGUAGE & STT ENGINE */}
              <div className="stage-card">
                <div className="stage-card-header">
                  <h4 className="stage-card-title">Stage 1 · Language & Transcription</h4>
                  <label className="paid-toggle-inline">
                    <input
                      type="checkbox"
                      checked={showPaidModels}
                      onChange={(e) => setShowPaidModels(e.target.checked)}
                    />
                    Show paid-tier models
                  </label>
                </div>

                <div className="form-group-row">
                  <div className="form-group flex-1" style={{ marginBottom: 10 }}>
                    <label>Language</label>
                    <select
                      value={editingMode.language || "auto"}
                      onChange={(e) => setEditingMode({ ...editingMode, language: e.target.value })}
                    >
                      {LANGUAGES.map((l) => (
                        <option key={l.code} value={l.code}>{l.label}</option>
                      ))}
                    </select>
                  </div>
                  <div className="form-group flex-1" style={{ marginBottom: 10 }}>
                    <label>Phase 1 Style</label>
                    <select
                      value={(editingMode.default_phase1_mode || "smart").toLowerCase()}
                      onChange={(e) =>
                        setEditingMode({ ...editingMode, default_phase1_mode: e.target.value })
                      }
                    >
                      <option value="smart">SMART (Auto-punctuated, clean)</option>
                      <option value="verbatim">VERBATIM (Raw word-for-word)</option>
                    </select>
                  </div>
                </div>

                <div className="form-group" style={{ marginBottom: 10 }}>
                  <label>Speech Engine Source</label>
                  <div className="stt-rec-list">
                    <button
                      type="button"
                      className={`stt-rec-card ${sttProv === "auto" ? "selected" : ""}`}
                      onClick={() =>
                        setEditingMode({
                          ...editingMode,
                          stt_provider: "auto",
                          stt_model: "",
                          hybrid_cleanup_enabled: false,
                        })
                      }
                    >
                      <div className="stt-rec-top">
                        <span>Auto (Smart Default)</span>
                        <span className="pill-mini free">AUTO</span>
                      </div>
                      <div className="stt-rec-reason">
                        Automatically picks the best available engine for the selected language.
                      </div>
                    </button>

                    {(() => {
                      const localRec = sttRecs.find((r) => r.provider === "tinyasr");
                      const isLocal = sttProv === "tinyasr" || sttProv === "tinyasr_hybrid";
                      const badgeClass = localRec?.status === "ready" ? "local" : "warn";
                      const badgeText =
                        localRec?.status === "ready"
                          ? "INSTALLED"
                          : localRec?.status === "needs_download"
                            ? "DOWNLOAD 38MB"
                            : "BN ONLY";
                      return (
                        <button
                          type="button"
                          className={`stt-rec-card ${isLocal ? "selected" : ""}`}
                          onClick={() =>
                            setEditingMode({
                              ...editingMode,
                              stt_provider: editingMode.hybrid_cleanup_enabled
                                ? "tinyasr_hybrid"
                                : "tinyasr",
                              stt_model: "",
                            })
                          }
                        >
                          <div className="stt-rec-top">
                            <span>Offline Local (TinyASR)</span>
                            <span className={`pill-mini ${badgeClass}`}>{badgeText}</span>
                          </div>
                          <div className="stt-rec-reason">
                            100% on-device live streaming with zero API cost. Works best for Bengali.
                          </div>
                          {localRec?.warning && (
                            <div className="stt-rec-warn">⚠ {localRec.warning}</div>
                          )}
                        </button>
                      );
                    })()}

                    {(() => {
                      const isCloud = sttProv === "gemini" || sttProv === "groq";
                      return (
                        <button
                          type="button"
                          className={`stt-rec-card ${isCloud ? "selected" : ""}`}
                          onClick={() => {
                            const prefCloud =
                              sttProv === "gemini" || sttProv === "groq"
                                ? sttProv
                                : (editingMode.language || "").startsWith("bn")
                                  ? "gemini"
                                  : "groq";
                            setEditingMode({
                              ...editingMode,
                              stt_provider: prefCloud,
                              stt_model: "",
                              hybrid_cleanup_enabled: false,
                            });
                          }}
                        >
                          <div className="stt-rec-top">
                            <span>Cloud API (Gemini / Groq)</span>
                            <span className="pill-mini free">CLOUD</span>
                          </div>
                          <div className="stt-rec-reason">
                            Pick your cloud STT provider first, then choose its exact model below.
                          </div>
                        </button>
                      );
                    })()}
                  </div>
                </div>

                {(sttProv === "tinyasr" || sttProv === "tinyasr_hybrid") && (
                  <div className="form-group" style={{ marginBottom: 4 }}>
                    <label className="checkbox-label">
                      <input
                        type="checkbox"
                        checked={sttProv === "tinyasr_hybrid" || !!editingMode.hybrid_cleanup_enabled}
                        onChange={(e) =>
                          setEditingMode({
                            ...editingMode,
                            stt_provider: e.target.checked ? "tinyasr_hybrid" : "tinyasr",
                            hybrid_cleanup_enabled: e.target.checked,
                          })
                        }
                      />
                      <span>Enable Smart Hybrid Cleanup (Banglish spelling & punctuation via LLM)</span>
                    </label>
                  </div>
                )}

                {(sttProv === "gemini" || sttProv === "groq") && (
                  <div className="form-group-row" style={{ marginBottom: 0 }}>
                    <div className="form-group flex-1" style={{ marginBottom: 0 }}>
                      <label>Cloud STT Provider</label>
                      <select
                        value={sttProv}
                        onChange={(e) =>
                          setEditingMode({
                            ...editingMode,
                            stt_provider: e.target.value,
                            stt_model: "",
                          })
                        }
                      >
                        <option value="gemini">Google Gemini (Best for Bengali & Banglish)</option>
                        <option value="groq">Groq Whisper (Fastest for English & multilingual)</option>
                      </select>
                      {(() => {
                        const provRec = sttRecs.find((r) => r.provider === sttProv);
                        return provRec?.warning ? (
                          <div className="stt-rec-warn" style={{ marginTop: 4 }}>
                            ⚠ {provRec.warning}
                          </div>
                        ) : null;
                      })()}
                    </div>
                    <div className="form-group flex-1" style={{ marginBottom: 0 }}>
                      <label>STT Model</label>
                      <select
                        value={editingMode.stt_model || ""}
                        onChange={(e) =>
                          setEditingMode({ ...editingMode, stt_model: e.target.value })
                        }
                      >
                        <option value="">Default / Automatic fallback chain</option>
                        {sttModelOptions.map((m) => (
                          <option key={m.id} value={m.id}>
                            {formatModelOptionLabel(m)}
                          </option>
                        ))}
                      </select>
                    </div>
                  </div>
                )}
              </div>

              {/* STAGE 2: OPTIONAL POST-PROCESSING */}
              <div className="stage-card">
                <div className="stage-card-header">
                  <h4 className="stage-card-title">Stage 2 · Optional Post-Processing</h4>
                </div>

                <label className="checkbox-label" style={{ marginBottom: 8 }}>
                  <input
                    type="checkbox"
                    checked={Boolean(editingMode.phase2_enabled)}
                    onChange={(e) =>
                      setEditingMode({ ...editingMode, phase2_enabled: e.target.checked })
                    }
                  />
                  <span>Enable Phase 2 LLM Formatting / Prompt Transform</span>
                </label>

                {editingMode.phase2_enabled ? (
                  <div style={{ marginTop: 10 }}>
                    <div className="form-group-row">
                      <div className="form-group flex-1">
                        <label>LLM Provider</label>
                        <select
                          value={p2Provider}
                          onChange={(e) => {
                            const p = e.target.value;
                            setEditingMode({
                              ...editingMode,
                              phase2_provider: p,
                              phase2_model: defaultModelForProvider(models, p, "llm"),
                            });
                          }}
                        >
                          <option value="gemini">Google Gemini (Free tier)</option>
                          <option value="groq">Groq (Free tier · 10 RPM / 100 RPD)</option>
                          <option value="cerebras">Cerebras (Trial credit / Paid)</option>
                        </select>
                      </div>

                      <div className="form-group flex-1">
                        <label>Model</label>
                        <select
                          value={editingMode.phase2_model || ""}
                          onChange={(e) =>
                            setEditingMode({ ...editingMode, phase2_model: e.target.value })
                          }
                        >
                          {p2ModelOptions.map((m) => (
                            <option key={m.id} value={m.id}>{formatModelOptionLabel(m)}</option>
                          ))}
                          {editingMode.phase2_model &&
                            !p2ModelOptions.some((m) => m.id === editingMode.phase2_model) && (
                              <option value={editingMode.phase2_model}>
                                {editingMode.phase2_model} (Custom / Current)
                              </option>
                            )}
                        </select>
                      </div>

                      {p2Provider === "gemini" && (
                        <div className="form-group" style={{ width: "130px" }}>
                          <label>Thinking</label>
                          <select
                            value={editingMode.thinking_level || "low"}
                            onChange={(e) =>
                              setEditingMode({ ...editingMode, thinking_level: e.target.value })
                            }
                          >
                            <option value="minimal">Minimal</option>
                            <option value="low">Low (Fast)</option>
                            <option value="medium">Medium</option>
                            <option value="high">High</option>
                          </select>
                        </div>
                      )}
                    </div>

                    <div className="form-group" style={{ marginBottom: 0 }}>
                      <label>System / Formatting Prompt</label>
                      <textarea
                        rows={4}
                        value={editingMode.system_prompt}
                        onChange={(e) =>
                          setEditingMode({ ...editingMode, system_prompt: e.target.value })
                        }
                        placeholder="Instructions guiding how the LLM cleans, formats, or converts the raw transcript..."
                      />
                    </div>
                  </div>
                ) : (
                  <p className="mode-inline-hint">
                    Phase 2 disabled — raw Phase 1 output (plus Smart Hybrid cleanup if selected above) is inserted at maximum speed.
                  </p>
                )}
              </div>

              <div className="form-group" style={{ marginBottom: 4 }}>
                <label>Optional Mode Hotkey (e.g. Alt+Shift+1)</label>
                <input
                  type="text"
                  value={editingMode.hotkey || ""}
                  onChange={(e) => setEditingMode({ ...editingMode, hotkey: e.target.value })}
                  placeholder="Leave blank to use global hotkey"
                />
              </div>

              <div className="modal-actions">
                <button type="button" className="btn-action" onClick={() => setEditingMode(null)}>
                  Cancel
                </button>
                <button type="submit" className="btn-primary">
                  {isNew ? "Create Mode" : "Save Changes"}
                </button>
              </div>
            </form>
          </div>
        </div>
      ))(modalMode)}

      <ConfirmDialog
        open={pendingDeleteId !== null}
        title="Delete context mode?"
        message="This removes the preset from your list. Recordings created with it remain safe in History."
        confirmLabel="Delete"
        danger
        onConfirm={confirmDelete}
        onCancel={() => setPendingDeleteId(null)}
      />
    </div>
  );
}
