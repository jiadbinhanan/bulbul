// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

import { useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { openUrl } from "@tauri-apps/plugin-opener";
import { getVersion } from "@tauri-apps/api/app";
import { applyTheme } from "../theme.js";
import Combobox from "../components/Combobox.jsx";
import ConfirmDialog from "../components/ConfirmDialog.jsx";
import MouseButtonRecorder from "../components/MouseButtonRecorder.jsx";
import { LANGUAGES } from "../constants/languages.js";
import { useModelRegistry } from "../hooks/useModelRegistry.js";
import { useAnimatedPresence } from "../hooks/useAnimatedPresence.js";
import { AUTOSTART_LABEL, IS_ANDROID, IS_LINUX, IS_MAC, RELAUNCH_HINT, THEME_FOLLOW_HINT } from "../platform.js";
import { getAvatarInitials, resizeImageToAvatarDataUrl } from "../utils/avatar.js";
import swaralipiMark from "../assets/swaralipi-mark.png";

const THEMES = [
  { value: "dark", label: "Dark" },
  { value: "light", label: "Light" },
  { value: "system", label: "System" },
];

// Desktop only — the overlay pill is a WebView2/WebKit window positioned by
// the Rust backend (see desktop.rs's position_overlay); Android's "Overlay"
// section is a different, native floating bubble the user already drags
// anywhere. Same three dock points the pill itself snaps to when you drag
// it directly (see Overlay.jsx) — this is the non-drag way to reach them.
// A top anchor isn't offered: it would need the language-dropdown's
// grow-upward direction (and the pill's own bottom-justified layout) to
// flip too, not just a coordinate.
const OVERLAY_POSITIONS = [
  { value: "left", label: "Left" },
  { value: "bottom-center", label: "Bottom" },
  { value: "right", label: "Right" },
];

// Cleanup model is intentionally NOT a user picker (like the STT model, it's
// config-only). The groq.rs fallback chain — qwen → gpt-oss-20b → gpt-oss-120b
// → raw — manages it; `chat_model` stays a config.json field with a qwen
// default for power-user override.

const CATEGORIES = [
  { id: "general", label: "General" },
  { id: "account", label: "Account" },
  { id: "local_models", label: "Local Models" },
  { id: "cloud", label: "Cloud Sync" },
  { id: "hotkeys", label: "Hotkeys" },
  { id: "personalization", label: "Personalization" },
  { id: "startup", label: "Startup" },
  { id: "privacy", label: "Privacy" },
  { id: "about", label: "About" },
];

// Android settings sections (drill-down list). Each row's hint previews what's
// inside so the list reads as a menu, not a wall of controls.
const M_SECTIONS = [
  { id: "general", label: "General", hint: "Default language, appearance, active mode link" },
  { id: "account", label: "Account", hint: "Your Groq, Gemini & Cerebras API keys" },
  { id: "local_models", label: "Local Models", hint: "On-device TinyASR Bengali & Smart Hybrid" },
  { id: "cloud", label: "Cloud Sync", hint: "WebDAV backup, storage quota & 1-click recovery" },
  { id: "overlay", label: "Overlay", hint: "Dictation bubble opacity and size" },
  { id: "personalization", label: "Personalization", hint: "Your name and cleanup preferences" },
  { id: "privacy", label: "Privacy", hint: "Anonymous usage stats" },
  { id: "about", label: "About", hint: "Updates, help, and version" },
];

/**
 * Settings popup. Mount it once near the root; render is conditional
 * on `open`. The popup owns its own internal category nav (left) +
 * content pane (right). All the actual settings are split across
 * <Pane*> components below.
 */
export default function SettingsView({
  open,
  onClose,
  config,
  updateConfig,
  autostart,
  onAutostartChange,
  autostartError,
  onHideTrayChange,
  // Desktop only — App.jsx's Mode-B auto-update state. Undefined on the
  // Android sheet's own SettingsView instance, which never passes these
  // (checkUpdates already branches to "Open Play Store" there instead).
  stagedUpdate,
  installUpdate,
  installing,
  onOpenModes,
  // Android drill-down nav is lifted to App so the hardware-back handler can
  // step through it. null = the section list; a section id = its detail.
  section: mSection = null,
  onSectionChange: setMSection = () => {},
}) {
  const [active, setActive] = useState("general");
  const [draftKey, setDraftKey] = useState(config?.groq_api_key || "");
  const [keyState, setKeyState] = useState("idle");
  const [keyError, setKeyError] = useState("");
  const [draftGeminiKey, setDraftGeminiKey] = useState(config?.gemini_api_key || "");
  const [geminiKeyState, setGeminiKeyState] = useState("idle");
  const [geminiKeyError, setGeminiKeyError] = useState("");
  const [recordingHotkeyFor, setRecordingHotkeyFor] = useState(null);
  const [recordingError, setRecordingError] = useState("");
  const [updateState, setUpdateState] = useState({ state: "idle", message: "" });
  const paneRef = useRef(null);

  // Keep the draft keys in sync if the config changes externally (e.g.,
  // the user just finished onboarding or updated settings).
  useEffect(() => {
    if (open) {
      setDraftKey(config?.groq_api_key || "");
      setDraftGeminiKey(config?.gemini_api_key || "");
    }
  }, [open, config?.groq_api_key, config?.gemini_api_key]);

  // Reset the scroll position when the user switches categories so the
  // new content always starts from the top.
  useEffect(() => {
    if (paneRef.current) paneRef.current.scrollTop = 0;
  }, [active]);

  // ESC closes the popup. Capture phase + stopImmediatePropagation so
  // the global "ESC hides the window" handler in App.jsx doesn't fire
  // through. Skip when the user is recording a hotkey — that flow has
  // its own ESC-to-cancel handler, also in capture phase.
  useEffect(() => {
    if (!open) return;
    function onKey(e) {
      if (e.key !== "Escape") return;
      if (recordingHotkeyFor) return;
      e.stopImmediatePropagation();
      e.preventDefault();
      onClose?.();
    }
    window.addEventListener("keydown", onKey, true);
    return () => window.removeEventListener("keydown", onKey, true);
  }, [open, onClose, recordingHotkeyFor]);

  // Hotkey recording. Captures any key combo (incl. modifier-only chords
  // like Ctrl+Win) and writes it to either hotkey or polish_hotkey based
  // on which row called us.
  //
  // State machine, why it's not "just read e.code on keydown":
  //   * Modifier-only chords (Ctrl+Win, Alt+Win) have NO non-modifier
  //     key. To record one we have to watch the sequence — track which
  //     modifiers were held at peak, then commit on the final release
  //     IF the user never pressed a non-modifier in between.
  //   * Unrecognized keys (PrintScreen, ScrollLock, Eject, etc.) used
  //     to silently abort the recording, leaving the user thinking
  //     the feature was broken. Now we keep recording and surface the
  //     unsupported-key message inline.
  //   * Accidental single-modifier taps (the user hits Ctrl, thinks,
  //     then lifts) reset the peak instead of committing — committing
  //     a one-modifier chord would register a hotkey that triggers on
  //     every plain Ctrl press, which is unusable.
  useEffect(() => {
    if (!recordingHotkeyFor) return;
    setRecordingError("");
    // Peak modifier set (high-water mark; never decreases until the
    // sequence resets after a stray single-mod tap).
    let peak = { ctrl: false, shift: false, alt: false, meta: false };
    let nonModPressed = false;

    const reset = () => {
      peak = { ctrl: false, shift: false, alt: false, meta: false };
      nonModPressed = false;
    };

    const commit = (combo) => {
      const field = recordingHotkeyFor === "polish" ? "polish_hotkey" : "hotkey";
      updateConfig({ ...config, [field]: combo });
      setRecordingHotkeyFor(null);
      setRecordingError("");
    };

    const onKeyDown = (e) => {
      if (e.key === "Escape") {
        e.stopImmediatePropagation();
        e.preventDefault();
        setRecordingHotkeyFor(null);
        setRecordingError("");
        return;
      }
      e.preventDefault();
      e.stopImmediatePropagation();

      // Update high-water mark with the modifier state seen during
      // this event. Modifier keys themselves also set their flag on
      // e.<mod>Key during their own keydown.
      peak = {
        ctrl: e.ctrlKey || peak.ctrl,
        shift: e.shiftKey || peak.shift,
        alt: e.altKey || peak.alt,
        meta: e.metaKey || peak.meta,
      };

      if (["Control", "Shift", "Alt", "Meta"].includes(e.key)) {
        // Pure modifier press — wait for either a non-modifier press
        // (regular combo) or the final release (modifier-only chord).
        return;
      }

      nonModPressed = true;
      const k = domKeyToName(e.code);
      if (!k) {
        setRecordingError(
          `"${e.key || e.code}" isn't supported as a hotkey. Try a letter, digit, function key, arrow, or punctuation.`,
        );
        return;
      }
      const parts = [];
      if (peak.ctrl) parts.push("Ctrl");
      if (peak.shift) parts.push("Shift");
      if (peak.alt) parts.push("Alt");
      if (peak.meta) parts.push("Win");
      parts.push(k);
      commit(parts.join("+"));
    };

    const onKeyUp = (e) => {
      // If a non-modifier was pressed during this sequence, the combo
      // was already committed on keydown — ignore the trailing release.
      if (nonModPressed) return;
      // Only meaningful when all modifiers have just been released.
      const stillHeld = e.ctrlKey || e.shiftKey || e.altKey || e.metaKey;
      if (stillHeld) return;
      const count =
        (peak.ctrl ? 1 : 0) +
        (peak.shift ? 1 : 0) +
        (peak.alt ? 1 : 0) +
        (peak.meta ? 1 : 0);
      if (count < 2) {
        // Stray single-modifier tap — treat as noise and rearm so the
        // user can keep trying without re-clicking "Change".
        reset();
        return;
      }
      const parts = [];
      if (peak.ctrl) parts.push("Ctrl");
      if (peak.shift) parts.push("Shift");
      if (peak.alt) parts.push("Alt");
      if (peak.meta) parts.push("Win");
      commit(parts.join("+"));
    };

    window.addEventListener("keydown", onKeyDown, true);
    window.addEventListener("keyup", onKeyUp, true);
    return () => {
      window.removeEventListener("keydown", onKeyDown, true);
      window.removeEventListener("keyup", onKeyUp, true);
    };
  }, [recordingHotkeyFor, config, updateConfig]);

  const modalPresence = useAnimatedPresence(open, { exitDuration: 125 });

  if (!modalPresence.mounted || !config) return null;

  const hasKey = config.groq_api_key && config.groq_api_key.trim().length > 0;
  const hasGeminiKey = config.gemini_api_key && config.gemini_api_key.trim().length > 0;

  async function saveKey() {
    const trimmed = draftKey.trim();
    if (!trimmed) {
      await updateConfig({ ...config, groq_api_key: "" });
      setKeyState("valid");
      setKeyError("");
      return;
    }
    setKeyState("checking");
    setKeyError("");
    try {
      await invoke("validate_api_key", { apiKey: trimmed });
      await updateConfig({ ...config, groq_api_key: trimmed });
      setKeyState("valid");
      invoke("refresh_model_registry").catch(() => {});
    } catch (e) {
      setKeyState("invalid");
      setKeyError(String(e));
    }
  }

  async function saveGeminiKey() {
    const trimmed = draftGeminiKey.trim();
    if (!trimmed) {
      await updateConfig({ ...config, gemini_api_key: "" });
      setGeminiKeyState("valid");
      setGeminiKeyError("");
      return;
    }
    setGeminiKeyState("checking");
    setGeminiKeyError("");
    try {
      await invoke("list_gemini_models", { apiKey: trimmed });
      await updateConfig({ ...config, gemini_api_key: trimmed });
      setGeminiKeyState("valid");
      invoke("refresh_model_registry").catch(() => {});
    } catch (e) {
      setGeminiKeyState("invalid");
      setGeminiKeyError(String(e));
    }
  }

  // Android has no keyless way to ask "is there a newer version on Play"
  // (that needs the Google Play Developer API — real infra Swaralipi doesn't
  // have), and unlike desktop's GitHub-release channel, Play already
  // manages its own update rollout and notifications independently of the
  // app. So there's nothing to "check" here on Android — just open
  // Swaralipi's Play listing, where Play's own UI accurately shows
  // Update/Open. This also fixes what used to be actively wrong: the old
  // GitHub-based check pointed at a DIFFERENT package (GitHub ships
  // com.swaralipi.app; the Play build is com.swaralipi.app), so a Play
  // user "updating" that way would have tried to sideload a different app.
  async function checkUpdates() {
    if (IS_ANDROID) {
      // No Play Store listing exists yet for Swaralipi; GitHub releases carry APKs.
      openUrl("https://github.com/jiadbinhanan/swaralipi/releases/latest").catch(() => {});
      return;
    }
    setUpdateState({ state: "checking", message: "" });
    try {
      // A truthy result means check_for_updates has already downloaded and
      // staged it (see desktop.rs) — App.jsx's own "update-staged" listener
      // picks up stagedUpdate from here, which is what actually flips this
      // pane's button to "Install & restart" (see PaneAbout's `ready`).
      // Nothing to show locally in that case — reset back to idle rather
      // than tracking a redundant "available" state nothing renders.
      const result = await invoke("check_for_updates");
      setUpdateState(result ? { state: "idle", message: "" } : { state: "uptodate", message: "You're on the latest version." });
    } catch (e) {
      setUpdateState({ state: "error", message: String(e) });
    }
  }

  // Android: Settings is a full-screen page (not a centered popup) that opens
  // to a LIST of sections; tapping one drills into just that section's
  // controls, so the user isn't hit with every option at once. Hotkeys
  // becomes Overlay (opacity + size); Startup is dropped (autostart/tray/
  // open-on-launch are all desktop-only — Android restarts the accessibility
  // service on boot on its own).
  if (IS_ANDROID) {
    const current = M_SECTIONS.find((s) => s.id === mSection) || null;

    const renderPane = (id) => {
      switch (id) {
        case "general":
          return <PaneGeneral config={config} updateConfig={updateConfig} onOpenModes={onOpenModes} />;
        case "account":
          return (
            <PaneAccount
              config={config}
              updateConfig={updateConfig}
              hasKey={hasKey}
              draftKey={draftKey}
              setDraftKey={setDraftKey}
              saveKey={saveKey}
              keyState={keyState}
              keyError={keyError}
              setKeyState={setKeyState}
              hasGeminiKey={hasGeminiKey}
              draftGeminiKey={draftGeminiKey}
              setDraftGeminiKey={setDraftGeminiKey}
              saveGeminiKey={saveGeminiKey}
              geminiKeyState={geminiKeyState}
              geminiKeyError={geminiKeyError}
              setGeminiKeyState={setGeminiKeyState}
            />
          );
        case "local_models":
          return <PaneLocalModels config={config} updateConfig={updateConfig} />;
        case "cloud":
          return <PaneCloudSync config={config} updateConfig={updateConfig} />;
        case "overlay":
          return <PaneOverlay config={config} updateConfig={updateConfig} />;
        case "personalization":
          return <PanePersonalization config={config} updateConfig={updateConfig} />;
        case "privacy":
          return <PanePrivacy config={config} updateConfig={updateConfig} />;
        case "about":
          return (
            <PaneAbout
              checkUpdates={checkUpdates}
              updateState={updateState}
              onResetSetup={() => updateConfig({ ...config, onboarding_completed: false })}
            />
          );
        default:
          return null;
      }
    };

    return createPortal(
      <div className="m-settings-page" role="dialog" aria-modal="true" aria-label="Settings">
        <header className="m-settings-head">
          <button
            type="button"
            className="m-icon-btn"
            onClick={() => (current ? setMSection(null) : onClose())}
            aria-label="Back"
          >
            <BackIcon />
          </button>
          <span className="m-settings-title">{current ? current.label : "Settings"}</span>
          <span className="m-settings-head-spacer" />
        </header>
        {current ? (
          <div className="m-settings-scroll">
            <div className="m-settings-section-body">{renderPane(current.id)}</div>
          </div>
        ) : (
          <div className="m-settings-list">
            {M_SECTIONS.map((s) => (
              <button
                key={s.id}
                type="button"
                className="m-settings-row"
                onClick={() => setMSection(s.id)}
              >
                <span className="m-settings-row-icon"><CategoryIcon id={s.id} /></span>
                <span className="m-settings-row-text">
                  <span className="m-settings-row-label">{s.label}</span>
                  <span className="m-settings-row-hint">{s.hint}</span>
                </span>
                <span className="m-settings-row-chev"><ChevronIcon /></span>
              </button>
            ))}
          </div>
        )}
      </div>,
      document.body,
    );
  }

  return createPortal(
    <div
      className={`settings-backdrop ${modalPresence.isClosing ? "exiting" : ""}`}
      onAnimationEnd={modalPresence.onAnimationEnd}
      onMouseDown={(e) => {
        // Click on the dim area outside the modal closes — but only
        // when the click originated AND released on the backdrop, so a
        // drag-select that ends outside doesn't accidentally close.
        if (e.target === e.currentTarget && !modalPresence.isClosing) onClose?.();
      }}
      role="dialog"
      aria-modal="true"
      aria-label="Settings"
    >
      <div className="settings-modal" onMouseDown={(e) => e.stopPropagation()}>
        <header className="settings-modal-header">
          <h1 className="settings-modal-title">Settings</h1>
          <button
            type="button"
            className="settings-modal-close"
            onClick={onClose}
            aria-label="Close settings"
          >
            <CloseIcon />
          </button>
        </header>
        <div className="settings-modal-body">
          <aside className="settings-modal-nav">
            {CATEGORIES.map((c) => (
              <button
                key={c.id}
                type="button"
                className={`settings-nav-item ${active === c.id ? "active" : ""}`}
                onClick={() => setActive(c.id)}
              >
                <span className="settings-nav-icon"><CategoryIcon id={c.id} /></span>
                <span className="settings-nav-label">{c.label}</span>
              </button>
            ))}
          </aside>
          <main className="settings-modal-pane" ref={paneRef}>
            {active === "general" && (
              <PaneGeneral config={config} updateConfig={updateConfig} onOpenModes={onOpenModes} />
            )}
            {active === "account" && (
              <PaneAccount
                config={config}
                updateConfig={updateConfig}
                hasKey={hasKey}
                draftKey={draftKey}
                setDraftKey={setDraftKey}
                saveKey={saveKey}
                keyState={keyState}
                keyError={keyError}
                setKeyState={setKeyState}
                hasGeminiKey={hasGeminiKey}
                draftGeminiKey={draftGeminiKey}
                setDraftGeminiKey={setDraftGeminiKey}
                saveGeminiKey={saveGeminiKey}
                geminiKeyState={geminiKeyState}
                geminiKeyError={geminiKeyError}
                setGeminiKeyState={setGeminiKeyState}
              />
            )}
            {active === "local_models" && (
              <PaneLocalModels config={config} updateConfig={updateConfig} />
            )}
            {active === "cloud" && (
              <PaneCloudSync config={config} updateConfig={updateConfig} />
            )}
            {active === "hotkeys" && (
              <PaneHotkeys
                config={config}
                updateConfig={updateConfig}
                recordingHotkeyFor={recordingHotkeyFor}
                setRecordingHotkeyFor={setRecordingHotkeyFor}
                recordingError={recordingError}
                clearRecordingError={() => setRecordingError("")}
              />
            )}
            {active === "personalization" && (
              <PanePersonalization config={config} updateConfig={updateConfig} />
            )}
            {active === "startup" && (
              <PaneStartup
                config={config}
                updateConfig={updateConfig}
                autostart={autostart}
                onAutostartChange={onAutostartChange}
                autostartError={autostartError}
                onHideTrayChange={onHideTrayChange}
              />
            )}
            {active === "privacy" && (
              <PanePrivacy config={config} updateConfig={updateConfig} />
            )}
            {active === "about" && (
              <PaneAbout
                checkUpdates={checkUpdates}
                updateState={updateState}
                onResetSetup={() => updateConfig({ ...config, onboarding_completed: false })}
                stagedUpdate={stagedUpdate}
                installUpdate={installUpdate}
                installing={installing}
              />
            )}
          </main>
        </div>
      </div>
    </div>,
    document.body
  );
}

// ─────────────── Panes ───────────────

function PaneGeneral({ config, updateConfig, onOpenModes }) {
  const activeTheme = config.theme || "light";
  const activePosition = config.overlay_position || "bottom-center";
  return (
    <>
      <Row
        title="Cleanup & formatting mode"
        hint="Managed by your active Context Mode (single source of truth for language, STT engine, Phase 1 style, and Phase 2 LLM formatting)."
      >
        {onOpenModes ? (
          <button type="button" onClick={onOpenModes}>
            Edit Context Modes →
          </button>
        ) : (
          <span className="muted small">Context Modes</span>
        )}
      </Row>
      <Row
        title="Default fallback language"
        hint="Used when a Context Mode leaves Language on Auto. For Bengali/Banglish, Local TinyASR or Gemini 3.5 Transcribe is recommended."
      >
        <Combobox
          value={config.language || "auto"}
          options={LANGUAGES}
          onChange={(v) => updateConfig({ ...config, language: v })}
          width={240}
          ariaLabel="Default fallback language"
        />
      </Row>
      <Row title="Appearance" hint={THEME_FOLLOW_HINT}>
        <div className="segmented">
          {THEMES.map((t) => (
            <button
              key={t.value}
              type="button"
              className={`segmented-btn ${activeTheme === t.value ? "selected" : ""}`}
              onClick={() => {
                applyTheme(t.value);
                updateConfig({ ...config, theme: t.value });
              }}
            >
              {t.label}
            </button>
          ))}
        </div>
      </Row>
      {!IS_ANDROID && (
        <Row title="Pill position" hint="Where the dictation pill sits along the bottom of the screen.">
          <div className="segmented">
            {OVERLAY_POSITIONS.map((p) => (
              <button
                key={p.value}
                type="button"
                className={`segmented-btn ${activePosition === p.value ? "selected" : ""}`}
                onClick={() => updateConfig({ ...config, overlay_position: p.value })}
              >
                {p.label}
              </button>
            ))}
          </div>
        </Row>
      )}
    </>
  );
}

function PaneAccount({
  config,
  updateConfig,
  hasKey,
  draftKey,
  setDraftKey,
  saveKey,
  keyState,
  keyError,
  setKeyState,
  hasGeminiKey,
  draftGeminiKey,
  setDraftGeminiKey,
  saveGeminiKey,
  geminiKeyState,
  geminiKeyError,
  setGeminiKeyState,
}) {
  // Groq handles STT and cleanup for standard languages (qwen → gpt-oss-20b fallback).
  // Google Gemini 3.5 Transcribe handles Bengali (bn-IN) and Banglish Coding (bn-IN-tech)
  // in single-pass SMART mode with custom vocabulary biasing.

  const hasCerebrasKey = !!(config.cerebras_api_key && config.cerebras_api_key.trim().length > 0);
  const [draftCerebrasKey, setDraftCerebrasKey] = useState(config.cerebras_api_key || "");
  const [cerebrasState, setCerebrasState] = useState("idle");
  const [cerebrasError, setCerebrasError] = useState("");
  const [cerebrasModels, setCerebrasModels] = useState([]);
  const [refreshMsg, setRefreshMsg] = useState("");
  const { refreshing, refreshRegistry } = useModelRegistry();

  useEffect(() => {
    setDraftCerebrasKey(config.cerebras_api_key || "");
  }, [config.cerebras_api_key]);

  // Load Cerebras models automatically on mount when a key is already saved.
  useEffect(() => {
    const key = (config.cerebras_api_key || "").trim();
    if (!key) return;
    let alive = true;
    invoke("list_cerebras_models", { apiKey: key })
      .then((models) => {
        if (alive && Array.isArray(models)) setCerebrasModels(models);
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, [config.cerebras_api_key]);

  async function handleRefreshAllModels() {
    setRefreshMsg("");
    try {
      const snap = await refreshRegistry();
      const s = snap?.source_status || {};
      const ok = [
        s.gemini_live ? "Gemini" : null,
        s.groq_live ? "Groq" : null,
        s.cerebras_live ? "Cerebras" : null,
      ].filter(Boolean);
      setRefreshMsg(
        ok.length
          ? `Live model catalog refreshed: ${ok.join(", ")}.`
          : "No live keys configured yet — using curated Dec 2026 catalog.",
      );
    } catch (e) {
      setRefreshMsg(`Refresh failed: ${e}`);
    }
  }

  async function saveCerebrasKey() {
    const trimmed = draftCerebrasKey.trim();
    if (!trimmed) {
      await updateConfig({ ...config, cerebras_api_key: "", cerebras_model: "" });
      setCerebrasModels([]);
      setCerebrasState("valid");
      setCerebrasError("");
      return;
    }
    setCerebrasState("checking");
    setCerebrasError("");
    try {
      const models = await invoke("list_cerebras_models", { apiKey: trimmed });
      setCerebrasModels(Array.isArray(models) ? models : []);
      const nextModel =
        config.cerebras_model && models?.includes(config.cerebras_model)
          ? config.cerebras_model
          : models?.includes("gpt-oss-120b")
            ? "gpt-oss-120b"
            : models?.[0] || config.cerebras_model || "";
      await updateConfig({
        ...config,
        cerebras_api_key: trimmed,
        cerebras_model: nextModel,
      });
      setCerebrasState("valid");
    } catch (e) {
      setCerebrasState("invalid");
      setCerebrasError(String(e));
    }
  }

  return (
    <>
      <Row
        title="Groq API key"
        hint={hasKey
          ? "Connected. Used for speech-to-text and cleanup across English, Hindi, and standard languages."
          : "Swaralipi talks to Groq using your own key. Grab a free one from console.groq.com/keys."}
        stack
      >
        <div className="settings-key-row">
          <input
            type="password"
            value={draftKey}
            placeholder="gsk_…"
            onChange={(e) => { setDraftKey(e.target.value); setKeyState("idle"); }}
            spellCheck={false}
            autoComplete="off"
          />
          <button
            className="primary"
            disabled={(!draftKey.trim() && !hasKey) || keyState === "checking"}
            onClick={saveKey}
          >
            {keyState === "checking" ? "Checking…" : hasKey ? (draftKey.trim() ? "Update" : "Clear") : "Save"}
          </button>
        </div>
        {keyState === "valid" && <p className="ok small">Key validated and saved.</p>}
        {keyState === "invalid" && <p className="err small">{keyError}</p>}
        {!hasKey && (
          <p className="muted small">
            <a
              href="https://console.groq.com/keys"
              onClick={(e) => { e.preventDefault(); openUrl("https://console.groq.com/keys"); }}
            >
              Get a free key from console.groq.com →
            </a>
          </p>
        )}
      </Row>

      <Row
        title="Google Gemini API key"
        hint={hasGeminiKey
          ? "Connected. Powers Bengali (বাংলা) and Banglish Coding dictation via Gemini 3.5 Transcribe."
          : "Required for Bengali (বাংলা) & Banglish Coding dictation via Gemini 3.5 Transcribe. Get a key from aistudio.google.com."}
        stack
      >
        <div className="settings-key-row">
          <input
            type="password"
            value={draftGeminiKey}
            placeholder="AIzaSy…"
            onChange={(e) => { setDraftGeminiKey(e.target.value); setGeminiKeyState("idle"); }}
            spellCheck={false}
            autoComplete="off"
          />
          <button
            className="primary"
            disabled={(!draftGeminiKey.trim() && !hasGeminiKey) || geminiKeyState === "checking"}
            onClick={saveGeminiKey}
          >
            {geminiKeyState === "checking" ? "Saving…" : hasGeminiKey ? (draftGeminiKey.trim() ? "Update" : "Clear") : "Save"}
          </button>
        </div>
        {geminiKeyState === "valid" && <p className="ok small">Gemini API key saved.</p>}
        {geminiKeyState === "invalid" && <p className="err small">{geminiKeyError}</p>}
        <p className="muted small">
          <a
            href="https://aistudio.google.com/apikey"
            onClick={(e) => { e.preventDefault(); openUrl("https://aistudio.google.com/apikey"); }}
          >
            Get an API key from Google AI Studio →
          </a>
        </p>
      </Row>

      <Row
        title="Cerebras API key (optional)"
        hint={hasCerebrasKey
          ? "Connected. Ultra-fast cleanup provider for Smart Hybrid (TinyASR) and text transforms."
          : "Optional ultra-fast LLM cleanup provider for Smart Hybrid (TinyASR) Banglish correction."}
        stack
      >
        <div className="settings-key-row">
          <input
            type="password"
            value={draftCerebrasKey}
            placeholder="csk-…"
            onChange={(e) => { setDraftCerebrasKey(e.target.value); setCerebrasState("idle"); }}
            spellCheck={false}
            autoComplete="off"
          />
          <button
            className="primary"
            disabled={(!draftCerebrasKey.trim() && !hasCerebrasKey) || cerebrasState === "checking"}
            onClick={saveCerebrasKey}
          >
            {cerebrasState === "checking"
              ? "Checking…"
              : hasCerebrasKey
                ? (draftCerebrasKey.trim() ? "Update" : "Clear")
                : "Save"}
          </button>
        </div>
        {hasCerebrasKey && cerebrasModels.length > 0 && (
          <div style={{ marginTop: 8 }}>
            <Combobox
              value={config.cerebras_model || cerebrasModels[0]}
              options={cerebrasModels.map((id) => ({ code: id, label: id }))}
              onChange={(v) => updateConfig({ ...config, cerebras_model: v })}
              width={260}
              ariaLabel="Cerebras model"
            />
          </div>
        )}
        {cerebrasState === "valid" && <p className="ok small">Cerebras settings saved.</p>}
        {cerebrasState === "invalid" && <p className="err small">{cerebrasError}</p>}
        <p className="muted small">
          <a
            href="https://cloud.cerebras.ai/"
            onClick={(e) => { e.preventDefault(); openUrl("https://cloud.cerebras.ai/"); }}
          >
            Get an API key from Cerebras Cloud →
          </a>
        </p>
      </Row>

      <Row
        title="Live model catalog"
        hint="Refreshes available model dropdowns across Gemini, Groq, and Cerebras using your configured keys."
      >
        <button type="button" disabled={refreshing} onClick={handleRefreshAllModels}>
          {refreshing ? "Refreshing…" : "↻ Refresh All Models"}
        </button>
      </Row>
      {refreshMsg && <p className="muted small" style={{ marginTop: -8 }}>{refreshMsg}</p>}
    </>
  );
}

const IDLE_UNLOAD_OPTIONS = [
  { code: "0", label: "Keep warm in RAM" },
  { code: "300", label: "Unload after 5 min idle" },
  { code: "900", label: "Unload after 15 min idle" },
];

const UPCOMING_LOCAL_PACKS = [
  { id: "en", name: "English (TinyASR INT4)", note: "Planned offline pack for English dictation." },
  { id: "hi", name: "Hindi (TinyASR INT4)", note: "Planned offline pack for Hindi dictation." },
];

function formatBytesMB(bytes) {
  if (!bytes || bytes <= 0) return "0 MB";
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

function PaneLocalModels({ config, updateConfig }) {
  const [models, setModels] = useState([]);
  const [loadingStatus, setLoadingStatus] = useState(true);
  const [downloadingPack, setDownloadingPack] = useState(null);
  const [progress, setProgress] = useState(null);
  const [actionMsg, setActionMsg] = useState("");
  const [actionErr, setActionErr] = useState("");
  const [showImport, setShowImport] = useState(false);
  const [importFileId, setImportFileId] = useState("bn_asr");
  const [importPath, setImportPath] = useState("");
  const [pendingDeletePack, setPendingDeletePack] = useState(null);

  async function refreshStatus() {
    try {
      const list = await invoke("get_local_models_status");
      setModels(Array.isArray(list) ? list : []);
    } catch (e) {
      setActionErr(String(e));
    } finally {
      setLoadingStatus(false);
    }
  }

  useEffect(() => {
    refreshStatus();
    const un = listen("local-model-progress", (e) => {
      const p = e.payload;
      if (!p) return;
      setProgress(p);
      if (p.stage === "complete" || p.stage === "cancelled" || p.stage === "error") {
        setDownloadingPack(null);
        refreshStatus();
      }
    });
    return () => {
      un.then((f) => f());
    };
  }, []);

  async function handleDownload(packId) {
    setActionErr("");
    setActionMsg("");
    setDownloadingPack(packId);
    setProgress({ pack_id: packId, stage: "downloading", percent: 0, bytes_done: 0, bytes_total: null });
    try {
      await invoke("download_local_model", { packId });
      setActionMsg("Bengali TinyASR model installed and ready for offline use.");
      await refreshStatus();
    } catch (e) {
      const msg = String(e);
      if (/cancel/i.test(msg)) setActionMsg("Download cancelled.");
      else setActionErr(msg);
    } finally {
      setDownloadingPack(null);
    }
  }

  async function handleCancel() {
    try {
      await invoke("cancel_local_model_download");
    } catch (e) {
      setActionErr(String(e));
    }
  }

  async function handleUnload() {
    setActionErr("");
    setActionMsg("");
    try {
      const didUnload = await invoke("unload_local_model");
      setActionMsg(didUnload ? "Model unloaded from RAM." : "Model was not loaded.");
      await refreshStatus();
    } catch (e) {
      setActionErr(String(e));
    }
  }

  function handleDelete(packId) {
    setPendingDeletePack(packId);
  }

  async function confirmDeletePack() {
    const packId = pendingDeletePack;
    setPendingDeletePack(null);
    if (!packId) return;
    setActionErr("");
    setActionMsg("");
    try {
      await invoke("delete_local_model", { packId });
      setActionMsg("Model files deleted.");
      await refreshStatus();
    } catch (e) {
      setActionErr(String(e));
    }
  }

  async function handleImport(packId) {
    if (!importPath.trim()) return;
    setActionErr("");
    setActionMsg("");
    try {
      await invoke("import_local_model", {
        packId,
        fileId: importFileId,
        sourcePath: importPath.trim(),
      });
      setImportPath("");
      setActionMsg("Local model file imported successfully.");
      await refreshStatus();
    } catch (e) {
      setActionErr(String(e));
    }
  }

  const bnPack = models.find((m) => m.pack_id === "bn");

  return (
    <>
      <p className="muted small settings-note" style={{ marginTop: 0, marginBottom: 14 }}>
        Manage downloaded on-device speech models and CPU/RAM tuning here. To choose between{" "}
        <strong>Offline TinyASR</strong>, <strong>Smart Hybrid</strong>, or <strong>Cloud API</strong>{" "}
        per workflow, configure your <strong>Context Modes</strong>.
      </p>

      <Row
        title="Downloaded & available models"
        hint="TinyASR INT4 packs run 100% on-device with zero internet calls. Stored locally outside WebDAV sync."
        stack
      >
        <div className="local-model-card">
          {loadingStatus ? (
            <p className="muted small">Checking local model status…</p>
          ) : bnPack ? (
            <>
              <div className="local-model-head">
                <div>
                  <div className="local-model-title">{bnPack.display_name}</div>
                  <div className="muted small">
                    {bnPack.installed
                      ? `Installed (${formatBytesMB(bnPack.total_bytes)} on disk)`
                      : `Download size: ~${formatBytesMB(bnPack.approx_download_bytes)}`}
                  </div>
                </div>
                <span
                  className={`local-badge ${
                    bnPack.corrupt
                      ? "error"
                      : bnPack.loaded_in_ram
                        ? "loaded"
                        : bnPack.installed
                          ? "ready"
                          : "missing"
                  }`}
                >
                  {bnPack.corrupt
                    ? "Corrupt"
                    : bnPack.loaded_in_ram
                      ? "In RAM"
                      : bnPack.installed
                        ? "Ready"
                        : "Not installed"}
                </span>
              </div>

              {downloadingPack === bnPack.pack_id && progress && (
                <div className="local-model-progress-wrap">
                  <div className="local-model-progress-bar">
                    <div
                      className="local-model-progress-fill"
                      style={{
                        transform: `scaleX(${Math.min(1, Math.max(0, (progress.percent || 0) / 100))})`,
                      }}
                    />
                  </div>
                  <div className="muted small">
                    {progress.stage === "downloading"
                      ? `Downloading ${progress.filename || ""}… ${Math.round(progress.percent || 0)}%`
                      : progress.message || progress.stage}
                  </div>
                </div>
              )}

              <div className="local-model-actions">
                {downloadingPack === bnPack.pack_id ? (
                  <button type="button" onClick={handleCancel}>Cancel download</button>
                ) : (
                  <button
                    type="button"
                    className="primary"
                    onClick={() => handleDownload(bnPack.pack_id)}
                  >
                    {bnPack.installed ? "Re-download" : `Download (~${formatBytesMB(bnPack.approx_download_bytes)})`}
                  </button>
                )}
                {bnPack.loaded_in_ram && (
                  <button type="button" onClick={handleUnload}>Unload RAM</button>
                )}
                {bnPack.installed && downloadingPack !== bnPack.pack_id && (
                  <button type="button" onClick={() => handleDelete(bnPack.pack_id)}>Delete</button>
                )}
                {!IS_ANDROID && (
                  <button type="button" onClick={() => setShowImport((v) => !v)}>
                    {showImport ? "Hide import" : "Import local file"}
                  </button>
                )}
              </div>

              {!IS_ANDROID && showImport && (
                <div className="local-model-import">
                  <select
                    value={importFileId}
                    onChange={(e) => setImportFileId(e.target.value)}
                    aria-label="Model file type"
                  >
                    <option value="bn_asr">bn.tzf / bn.tzf.gz</option>
                    <option value="silero_vad">silero_vad.onnx / .gz</option>
                  </select>
                  <input
                    type="text"
                    value={importPath}
                    placeholder="Full path to local .tzf, .onnx, or .gz file"
                    onChange={(e) => setImportPath(e.target.value)}
                    spellCheck={false}
                  />
                  <button
                    type="button"
                    disabled={!importPath.trim()}
                    onClick={() => handleImport(bnPack.pack_id)}
                  >
                    Import
                  </button>
                </div>
              )}

              <div className="muted small" style={{ marginTop: 8, wordBreak: "break-all" }}>
                Folder: <code>{bnPack.models_dir}</code>
              </div>
            </>
          ) : (
            <p className="muted small">No local model packs available.</p>
          )}
        </div>
        {actionMsg && <p className="ok small">{actionMsg}</p>}
        {actionErr && <p className="err small">{actionErr}</p>}

        <div className="local-model-card" style={{ marginTop: 10, opacity: 0.72 }}>
          {UPCOMING_LOCAL_PACKS.map((p) => (
            <div key={p.id} className="local-model-head" style={{ padding: "4px 0" }}>
              <div>
                <div className="local-model-title" style={{ fontSize: 13 }}>{p.name}</div>
                <div className="muted small">{p.note}</div>
              </div>
              <span className="local-badge missing">Coming soon</span>
            </div>
          ))}
        </div>
      </Row>

      <Row
        title="Decoding accuracy (beam)"
        hint="Beam 4 gives better accuracy; Beam 1 (greedy) is faster on older CPUs."
      >
        <div className="segmented" style={{ width: 220 }}>
          <button
            type="button"
            className={`segmented-btn ${(config.tinyasr_beam ?? 4) >= 4 ? "selected" : ""}`}
            onClick={() => updateConfig({ ...config, tinyasr_beam: 4 })}
          >
            Accurate (4)
          </button>
          <button
            type="button"
            className={`segmented-btn ${(config.tinyasr_beam ?? 4) < 4 ? "selected" : ""}`}
            onClick={() => updateConfig({ ...config, tinyasr_beam: 1 })}
          >
            Fast (1)
          </button>
        </div>
      </Row>

      <ToggleRow
        title="Low CPU mode"
        hint="Forces greedy decoding to minimize CPU and battery usage."
        checked={config.tinyasr_low_cpu === true}
        onChange={(v) => updateConfig({ ...config, tinyasr_low_cpu: v })}
      />

      {IS_ANDROID && (
        <ToggleRow
          title="Live typing inside text fields"
          hint="Streams TinyASR Bengali text live via Android composing text while you speak. Turn off to insert only after you stop."
          checked={config.android_live_typing !== false}
          onChange={(v) => updateConfig({ ...config, android_live_typing: v })}
        />
      )}

      <Row
        title="Idle RAM unload"
        hint="Automatically release TinyASR weights (~100 MB) from RAM after inactivity."
      >
        <Combobox
          value={String(config.tinyasr_idle_unload_secs ?? 0)}
          options={IDLE_UNLOAD_OPTIONS}
          onChange={(v) => updateConfig({ ...config, tinyasr_idle_unload_secs: Number(v) })}
          width={210}
          ariaLabel="Idle RAM unload"
        />
      </Row>
      <ConfirmDialog
        open={pendingDeletePack !== null}
        title="Delete local model pack?"
        message="This removes the downloaded TinyASR Bengali files from disk. You can re-download them anytime."
        confirmLabel="Delete"
        danger
        onConfirm={confirmDeletePack}
        onCancel={() => setPendingDeletePack(null)}
      />
    </>
  );
}

function PaneCloudSync({ config, updateConfig }) {
  const [url, setUrl] = useState(config.webdav_url || "");
  const [username, setUsername] = useState(config.webdav_username || "");
  const [password, setPassword] = useState(config.webdav_password || "");
  const [remoteDir, setRemoteDir] = useState(config.webdav_remote_dir || "/DictationApp");
  const [showPassword, setShowPassword] = useState(false);

  const [testing, setTesting] = useState(false);
  const [testResult, setTestResult] = useState(null);
  const [testError, setTestError] = useState("");

  const [syncing, setSyncing] = useState(false);
  const [syncResult, setSyncResult] = useState(null);
  const [syncError, setSyncError] = useState("");

  const [restoring, setRestoring] = useState(false);
  const [restoreResult, setRestoreResult] = useState(null);
  const [restoreError, setRestoreError] = useState("");

  const [quota, setQuota] = useState(null);

  const [pruning, setPruning] = useState(false);
  const [pruneResult, setPruneResult] = useState(null);
  const [pruneError, setPruneError] = useState("");

  const [storageStats, setStorageStats] = useState(null);
  const [localPruning, setLocalPruning] = useState(false);
  const [localPruneMsg, setLocalPruneMsg] = useState(null);
  const [localPruneErr, setLocalPruneErr] = useState("");

  const refreshStorageStats = () => {
    invoke("get_audio_storage_stats")
      .then(setStorageStats)
      .catch(() => {});
  };

  const handlePruneLocalNow = async () => {
    setLocalPruning(true);
    setLocalPruneMsg(null);
    setLocalPruneErr("");
    try {
      const res = await invoke("prune_local_audio_now");
      const freedMb = ((res?.freed_bytes || 0) / (1024 * 1024)).toFixed(2);
      setLocalPruneMsg(
        `Deleted ${res?.deleted_files || 0} local audio file(s), freed ${freedMb} MB.`
      );
      refreshStorageStats();
    } catch (err) {
      setLocalPruneErr(typeof err === "string" ? err : err.message || "Local prune failed");
    } finally {
      setLocalPruning(false);
    }
  };

  const handlePruneUnpinned = async () => {
    if (!window.confirm("Delete unpinned audio files (.opus) from your WebDAV cloud? Transcripts and pinned audio will be preserved.")) {
      return;
    }
    setPruning(true);
    setPruneResult(null);
    setPruneError("");
    try {
      const count = await invoke("prune_unpinned_cloud_audio");
      setPruneResult(`Pruned ${count} unpinned audio file(s) from cloud.`);
      const res = await invoke("get_webdav_sync_status");
      if (res?.quota) setQuota(res.quota);
      refreshStorageStats();
    } catch (err) {
      setPruneError(typeof err === "string" ? err : err.message || "Prune failed");
    } finally {
      setPruning(false);
    }
  };

  useEffect(() => {
    refreshStorageStats();
    if (config.webdav_enabled) {
      invoke("get_webdav_sync_status")
        .then((res) => {
          if (res.quota) setQuota(res.quota);
        })
        .catch(() => {});
    }
  }, [config.webdav_enabled]);

  const handleSaveConnection = (enabled) => {
    updateConfig({
      ...config,
      webdav_enabled: enabled !== undefined ? enabled : config.webdav_enabled,
      webdav_url: url.trim(),
      webdav_username: username.trim(),
      webdav_password: password,
      webdav_remote_dir: remoteDir.trim() || "/DictationApp",
    });
  };

  const handleTestConnection = async () => {
    setTesting(true);
    setTestResult(null);
    setTestError("");
    try {
      const q = await invoke("test_webdav_connection", {
        url: url.trim(),
        username: username.trim(),
        password,
        remoteDir: remoteDir.trim() || "/DictationApp",
      });
      setTestResult("Connected successfully! Storage quota retrieved.");
      setQuota(q);
      handleSaveConnection(true);
    } catch (err) {
      setTestError(typeof err === "string" ? err : err.message || "Failed to connect to WebDAV server");
    } finally {
      setTesting(false);
    }
  };

  const handleSyncNow = async () => {
    setSyncing(true);
    setSyncResult(null);
    setSyncError("");
    try {
      const res = await invoke("sync_webdav_now");
      setSyncResult(res.message);
      if (res.quota) setQuota(res.quota);
      refreshStorageStats();
    } catch (err) {
      setSyncError(typeof err === "string" ? err : err.message || "Sync failed");
    } finally {
      setSyncing(false);
    }
  };

  const handleRestoreBackup = async () => {
    if (!url.trim() || !username.trim() || !password) {
      setRestoreError("Please enter Server URL, Username, and App Password first.");
      return;
    }
    setRestoring(true);
    setRestoreResult(null);
    setRestoreError("");
    try {
      const backup = await invoke("restore_webdav_backup", {
        url: url.trim(),
        username: username.trim(),
        password,
        remoteDir: remoteDir.trim() || "/DictationApp",
      });
      setRestoreResult(
        `Restored successfully! Recovered API keys, ${backup.vocabulary_profiles?.length || 0} vocabulary profiles, and ${backup.context_modes?.length || 0} context modes.`
      );
      setTimeout(() => {
        window.location.reload();
      }, 1500);
    } catch (err) {
      setRestoreError(typeof err === "string" ? err : err.message || "Restore failed. Verify password and server URL.");
    } finally {
      setRestoring(false);
    }
  };

  const formatBytes = (bytes) => {
    if (!bytes || bytes === 0) return "0 MB";
    const gb = bytes / (1024 * 1024 * 1024);
    if (gb >= 1) return `${gb.toFixed(2)} GB`;
    const mb = bytes / (1024 * 1024);
    return `${mb.toFixed(1)} MB`;
  };

  const quotaPercent = quota && quota.total_bytes > 0
    ? Math.min(100, Math.round((quota.used_bytes / quota.total_bytes) * 100))
    : 0;

  const presets = [
    { name: "Koofr (Free 10GB)", url: "https://app.koofr.net/dav/Koofr" },
    { name: "pCloud", url: "https://webdav.pcloud.com" },
    { name: "Nextcloud", url: "https://<your-domain>/remote.php/dav/files/<user>/" },
  ];

  return (
    <>
      <ToggleRow
        title="WebDAV Cloud Sync"
        hint="Sync dictation history, custom vocabulary, and context modes end-to-end encrypted with your WebDAV account."
        checked={config.webdav_enabled}
        onChange={(checked) => {
          handleSaveConnection(checked);
        }}
      />

      <Row
        title="Server presets"
        hint="Click to quick-fill your provider's WebDAV endpoint."
        stack
      >
        <div style={{ display: "flex", gap: "8px", flexWrap: "wrap", marginTop: "4px" }}>
          {presets.map((p) => (
            <button
              key={p.name}
              type="button"
              className="chip"
              onClick={() => {
                setUrl(p.url);
                handleSaveConnection();
              }}
            >
              {p.name}
            </button>
          ))}
        </div>
      </Row>

      <Row
        title="WebDAV server URL"
        hint="Root URL of your WebDAV service."
        stack
      >
        <div className="settings-key-row">
          <input
            type="text"
            value={url}
            placeholder="https://app.koofr.net/dav/Koofr"
            onChange={(e) => setUrl(e.target.value)}
            onBlur={() => handleSaveConnection()}
            spellCheck={false}
          />
        </div>
      </Row>

      <Row
        title="Username / Email"
        hint="Your account username or login email."
        stack
      >
        <div className="settings-key-row">
          <input
            type="text"
            value={username}
            placeholder="user@example.com"
            onChange={(e) => setUsername(e.target.value)}
            onBlur={() => handleSaveConnection()}
            spellCheck={false}
            autoComplete="off"
          />
        </div>
      </Row>

      <Row
        title="WebDAV App Password"
        hint="Generate an App Password in your cloud settings (do NOT use your master account password). This password is also used to derive your AES-256 encryption key."
        stack
      >
        <div className="settings-key-row">
          <input
            type={showPassword ? "text" : "password"}
            value={password}
            placeholder="••••••••••••••••"
            onChange={(e) => setPassword(e.target.value)}
            onBlur={() => handleSaveConnection()}
            spellCheck={false}
            autoComplete="off"
          />
          <button
            type="button"
            onClick={() => setShowPassword(!showPassword)}
            title={showPassword ? "Hide password" : "Show password"}
          >
            {showPassword ? "Hide" : "Show"}
          </button>
        </div>
      </Row>

      <Row
        title="Remote directory"
        hint="Folder path on your WebDAV server where Swaralipi stores data (default: /DictationApp)."
        stack
      >
        <div className="settings-key-row">
          <input
            type="text"
            value={remoteDir}
            placeholder="/DictationApp"
            onChange={(e) => setRemoteDir(e.target.value)}
            onBlur={() => handleSaveConnection()}
            spellCheck={false}
          />
        </div>
      </Row>

      <ToggleRow
        title="Sync audio recordings (.opus)"
        hint="Synchronize compressed Ogg Opus audio (~85% smaller) across your devices. Disable to sync text transcripts only."
        checked={config.webdav_sync_audio !== false}
        onChange={(checked) => {
          updateConfig({ ...config, webdav_sync_audio: checked });
        }}
      />

      <ToggleRow
        title="Automatic background sync"
        hint="Automatically synchronize new recordings after each dictation and when idle."
        checked={config.webdav_auto_sync !== false}
        onChange={(checked) => {
          updateConfig({ ...config, webdav_auto_sync: checked });
        }}
      />

      {quota && (
        <Row
          title="Cloud storage quota"
          hint={`RFC 4331 Quota: ${formatBytes(quota.used_bytes)} used of ${formatBytes(quota.total_bytes)} (${quotaPercent}%)`}
          stack
        >
          <div style={{ marginTop: "6px" }}>
            <div
              style={{
                width: "100%",
                height: "8px",
                borderRadius: "4px",
                background: "var(--border, rgba(0,0,0,0.1))",
                overflow: "hidden",
              }}
            >
              <div
                style={{
                  width: `${quotaPercent}%`,
                  height: "100%",
                  background: quotaPercent > 90 ? "var(--err, #e53e3e)" : "var(--primary, #3182ce)",
                  transition: "width 0.3s ease",
                }}
              />
            </div>
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                fontSize: "12px",
                marginTop: "4px",
                color: "var(--muted)",
              }}
            >
              <span>Used: {formatBytes(quota.used_bytes)}</span>
              <span>Available: {formatBytes(quota.available_bytes)}</span>
            </div>
          </div>
        </Row>
      )}

      <Row title="Actions" hint="Test your connection or trigger an immediate sync." stack>
        <div style={{ display: "flex", gap: "10px", marginTop: "4px" }}>
          <button
            type="button"
            disabled={testing || !url.trim() || !username.trim() || !password}
            onClick={handleTestConnection}
          >
            {testing ? "Testing…" : "Test Connection"}
          </button>
          <button
            type="button"
            className="primary"
            disabled={syncing || !config.webdav_enabled}
            onClick={handleSyncNow}
          >
            {syncing ? "Syncing…" : "Sync Now"}
          </button>
        </div>
        {testResult && <p className="ok small" style={{ marginTop: "6px" }}>{testResult}</p>}
        {testError && <p className="err small" style={{ marginTop: "6px" }}>{testError}</p>}
        {syncResult && <p className="ok small" style={{ marginTop: "6px" }}>{syncResult}</p>}
        {syncError && <p className="err small" style={{ marginTop: "6px" }}>{syncError}</p>}
      </Row>

      <Row
        title="1-Click New Device Recovery"
        hint="Setting up Swaralipi on a new computer or phone? Fill in your WebDAV credentials above and click 'Connect & Restore'. Swaralipi will decrypt credentials.json.enc, restoring your API keys, custom vocabulary, and context modes instantly, then fetch your history."
        stack
      >
        <div style={{ marginTop: "6px" }}>
          <button
            type="button"
            disabled={restoring || !url.trim() || !username.trim() || !password}
            onClick={handleRestoreBackup}
          >
            {restoring ? "Restoring…" : "Connect & Restore"}
          </button>
          {restoreResult && <p className="ok small" style={{ marginTop: "6px" }}>{restoreResult}</p>}
          {restoreError && <p className="err small" style={{ marginTop: "6px" }}>{restoreError}</p>}
        </div>
      </Row>

      <Row
        title="Delete unpinned cloud audio"
        hint="Free up cloud storage by removing audio files (.opus) for unpinned recordings from WebDAV. All text transcripts and pinned audio files remain intact."
        stack
      >
        <div style={{ marginTop: "6px" }}>
          <button
            type="button"
            disabled={pruning || !config.webdav_enabled}
            onClick={handlePruneUnpinned}
          >
            {pruning ? "Pruning…" : "Delete Unpinned Cloud Audio"}
          </button>
          {pruneResult && <p className="ok small" style={{ marginTop: "6px" }}>{pruneResult}</p>}
          {pruneError && <p className="err small" style={{ marginTop: "6px" }}>{pruneError}</p>}
        </div>
      </Row>

      <div className="divider" style={{ margin: "18px 0", borderTop: "1px solid var(--border, rgba(255,255,255,0.08))" }} />

      <ToggleRow
        title="Auto-prune old local audio files"
        hint="Keep only the newest audio recordings on this device. All transcripts, edits, and stats are preserved. Runs only on app launch/resume and after cloud sync — zero background battery drain."
        checked={config.audio_retention_enabled ?? false}
        onChange={(checked) =>
          updateConfig({ ...config, audio_retention_enabled: checked })
        }
      />

      <Row
        title="Max local audio files to keep"
        hint="Older audio files beyond this limit are removed from device storage. When WebDAV sync is enabled, auto-prune waits until recordings are safely uploaded first."
      >
        <select
          value={config.audio_retention_max_local_files ?? 20}
          onChange={(e) =>
            updateConfig({
              ...config,
              audio_retention_max_local_files: Number(e.target.value),
            })
          }
          style={{ minWidth: "130px" }}
        >
          {[10, 20, 50, 100].map((n) => (
            <option key={n} value={n}>
              Last {n} files
            </option>
          ))}
        </select>
      </Row>

      <ToggleRow
        title="Keep pinned recordings locally"
        hint="Never auto-delete local audio files for pinned recordings."
        checked={config.audio_retention_keep_pinned ?? true}
        onChange={(checked) =>
          updateConfig({ ...config, audio_retention_keep_pinned: checked })
        }
      />

      <Row
        title="Local Audio Storage"
        hint={
          storageStats
            ? `${storageStats.local_file_count} local file(s) (${formatBytes(
                storageStats.total_bytes
              )}) · ${storageStats.cloud_only_count} cloud-only · ${
                storageStats.text_only_count
              } text-only`
            : "Checking local audio storage…"
        }
        stack
      >
        <div style={{ display: "flex", gap: "10px", marginTop: "6px", alignItems: "center" }}>
          <button
            type="button"
            disabled={localPruning}
            onClick={handlePruneLocalNow}
          >
            {localPruning ? "Pruning…" : "Prune Now"}
          </button>
          <button
            type="button"
            onClick={refreshStorageStats}
            disabled={localPruning}
          >
            Refresh
          </button>
        </div>
        {localPruneMsg && (
          <p className="ok small" style={{ marginTop: "6px" }}>
            {localPruneMsg}
          </p>
        )}
        {localPruneErr && (
          <p className="err small" style={{ marginTop: "6px" }}>
            {localPruneErr}
          </p>
        )}
      </Row>
    </>
  );
}

function PaneHotkeys({
  config,
  updateConfig,
  recordingHotkeyFor,
  setRecordingHotkeyFor,
  recordingError,
  clearRecordingError,
}) {
  const startRecording = (which) => {
    clearRecordingError?.();
    setRecordingHotkeyFor(which);
  };
  const cancelRecording = () => {
    clearRecordingError?.();
    setRecordingHotkeyFor(null);
  };
  // macOS only: Mouse mode's event tap needs a system permission nothing
  // else in Swaralipi asks for (the hotkeys poll key state, the overlay polls
  // the cursor — neither is gated). Without it the tap never installs and
  // Mouse mode is silently inert while its toggle still reads "on". Poll
  // on roughly the same cadence the backend retries the tap, so this
  // clears itself once the grant lands instead of going stale until
  // Settings is reopened.
  const [mouseModeOk, setMouseModeOk] = useState(true);
  useEffect(() => {
    if (!IS_MAC) return;
    let active = true;
    const check = () => {
      invoke("mouse_mode_available")
        .then((ok) => {
          if (active) setMouseModeOk(ok);
        })
        .catch(() => {});
    };
    check();
    const id = setInterval(check, 4000);
    return () => {
      active = false;
      clearInterval(id);
    };
  }, []);
  return (
    <>
      <Row
        title="Dictation"
        hint="Hold to record. Release to transcribe with your current cleanup mode."
        stack
      >
        <HotkeyControl
          combo={config.hotkey}
          isRecording={recordingHotkeyFor === "dictation"}
          error={recordingHotkeyFor === "dictation" ? recordingError : ""}
          onStart={() => startRecording("dictation")}
          onCancel={cancelRecording}
        />
      </Row>
      <Row
        title="Polish dictation"
        hint="Hold to record. Release to transcribe with Polished mode forced — rewrites the transcript for clarity before pasting."
        stack
      >
        <HotkeyControl
          combo={config.polish_hotkey || "Shift+Alt+P"}
          isRecording={recordingHotkeyFor === "polish"}
          error={recordingHotkeyFor === "polish" ? recordingError : ""}
          onStart={() => startRecording("polish")}
          onCancel={cancelRecording}
        />
      </Row>
      <p className="muted small settings-note">
        Transform shortcuts ({IS_MAC ? <><kbd>⌘1</kbd>…<kbd>⌘6</kbd></> : <><kbd>Alt+1</kbd>…<kbd>Alt+6</kbd></>}) for rewriting selected text live on the Transforms page.
      </p>
      <ToggleRow
        title="Tap to talk"
        hint="Tap your hotkey once to start and tap again to stop. Holding longer than 500ms still works as hold-to-talk."
        checked={!!config.tap_to_talk}
        onChange={(v) => updateConfig({ ...config, tap_to_talk: v })}
      />
      <ToggleRow
        title="Mouse mode"
        hint="Use a dedicated mouse button to toggle dictation start/stop."
        checked={!!config.mouse_mode}
        onChange={(v) => updateConfig({ ...config, mouse_mode: v })}
      />
      {/* `stack` for the same reason the two hotkey rows above use it: this
          control can grow a validation message under the button, and the
          side-by-side layout gives the control column `flex-shrink: 0` while
          the title/hint column is `flex: 1; min-width: 0`. An unconstrained
          error string then wins the width fight outright and crushes the hint
          down toward zero, wrapping it one word per line. Stacked, there's no
          competition — hint and control each get the full row. */}
      <Row
        title="Mouse button"
        hint="Which button triggers Mouse mode (the sidebar toggle) — click to start dictating, click again to stop."
        stack
      >
        <MouseButtonRecorder
          value={config.mouse_button || "middle"}
          onChange={(v) => updateConfig({ ...config, mouse_button: v })}
        />
        {!mouseModeOk && config.mouse_mode && (
          <p className="err small" role="alert">
            macOS is blocking Mouse mode — it needs permission to watch mouse
            clicks.{" "}
            <button
              type="button"
              className="text-btn"
              onClick={() => {
                invoke("open_mac_settings_pane", { pane: "accessibility" }).catch(() =>
                  invoke("open_mac_settings_pane", { pane: "privacy" }).catch(() => {}),
                );
              }}
            >
              Open System Settings
            </button>{" "}
            and add Swaralipi under Accessibility (and Input Monitoring, if listed).
            It starts working within a few seconds — no restart needed.
          </p>
        )}
      </Row>
    </>
  );
}

// Android-only. The floating dictation bubble's look: how see-through it is
// and how big. Both persist to config.json; the Kotlin foreground service
// reads them the next time it draws the bubble.
const SNOOZE_OPTIONS = [
  { label: "30m", mins: 30 },
  { label: "1h", mins: 60 },
  { label: "2h", mins: 120 },
  { label: "4h", mins: 240 },
];

function PaneOverlay({ config, updateConfig }) {
  const opacityPct = Math.round((config.overlay_opacity ?? 0.65) * 100);
  const size = config.overlay_size ?? 52;
  const snoozeMins = config.overlay_snooze_minutes ?? 60;

  const [snoozedUntil, setSnoozedUntil] = useState(0);
  const [perms, setPerms] = useState({ microphone: false, overlay: false, accessibility: false });
  const [permBusy, setPermBusy] = useState(false);
  const refreshTimerRef = useRef(null);

  const scheduleBubbleRefresh = (immediate = false) => {
    if (refreshTimerRef.current) clearTimeout(refreshTimerRef.current);
    if (immediate) {
      invoke("refresh_floating_bubble").catch(() => {});
    } else {
      refreshTimerRef.current = setTimeout(() => {
        invoke("refresh_floating_bubble").catch(() => {});
      }, 80);
    }
  };

  useEffect(() => {
    return () => {
      if (refreshTimerRef.current) clearTimeout(refreshTimerRef.current);
    };
  }, []);

  async function refreshPerms(allowAutoEnable = false) {
    try {
      const p = await invoke("get_android_permissions_status");
      if (p) {
        const next = {
          microphone: !!p.microphone,
          overlay: !!p.overlay,
          accessibility: !!p.accessibility,
        };
        setPerms(next);
        if (
          allowAutoEnable &&
          next.accessibility &&
          config &&
          !config.floating_bubble_enabled &&
          !config.floating_bubble_user_off
        ) {
          await updateConfig({
            ...config,
            floating_bubble_enabled: true,
            floating_bubble_user_off: false,
          });
          await invoke("refresh_floating_bubble").catch(() => {});
        }
      }
    } catch {
      // Ignore on non-Android platforms
    }
  }

  useEffect(() => {
    invoke("get_overlay_snoozed_until").then(setSnoozedUntil).catch(() => {});
    refreshPerms(true);
    const onResume = () => {
      if (document.visibilityState === "visible") {
        refreshPerms(true);
        invoke("get_overlay_snoozed_until").then(setSnoozedUntil).catch(() => {});
      }
    };
    window.addEventListener("focus", onResume);
    document.addEventListener("visibilitychange", onResume);
    return () => {
      window.removeEventListener("focus", onResume);
      document.removeEventListener("visibilitychange", onResume);
    };
  }, [config?.floating_bubble_enabled, config?.floating_bubble_user_off]);

  const isSnoozed = snoozedUntil > Math.floor(Date.now() / 1000);
  const allGranted = perms.microphone && perms.overlay && perms.accessibility;

  async function resumeOverlay() {
    try {
      await invoke("resume_overlay");
      setSnoozedUntil(0);
      await invoke("refresh_floating_bubble").catch(() => {});
    } catch (e) {
      console.error("resume_overlay failed", e);
    }
  }

  async function handleToggleBubble(enabled) {
    await updateConfig({
      ...config,
      floating_bubble_enabled: enabled,
      floating_bubble_user_off: !enabled,
    });
    await invoke("refresh_floating_bubble").catch(() => {});
  }

  async function triggerPermission(cmd) {
    setPermBusy(true);
    try {
      await invoke(cmd);
    } catch (e) {
      console.error(cmd, e);
    } finally {
      setTimeout(() => {
        refreshPerms(true);
        setPermBusy(false);
      }, 600);
    }
  }

  return (
    <>
      <Row
        title="Required permissions for Floating Bubble"
        hint="Android requires Accessibility, Display over other apps, and Microphone so the bubble can appear and type into any app."
        stack
      >
        <div className="local-model-card" style={{ display: "flex", flexDirection: "column", gap: 10 }}>
          <div className="local-model-head">
            <div>
              <div className="local-model-title" style={{ fontSize: 13.5 }}>Accessibility Service</div>
              <div className="muted small">Detects text inputs and inserts dictated text into any app.</div>
            </div>
            <div style={{ display: "flex", gap: 8, alignItems: "center" }}>
              <span className={`local-badge ${perms.accessibility ? "ready" : "missing"}`}>
                {perms.accessibility ? "Enabled ✓" : "Off"}
              </span>
              {!perms.accessibility && (
                <button
                  type="button"
                  className="primary"
                  disabled={permBusy}
                  onClick={() => triggerPermission("open_accessibility_settings")}
                >
                  Open Settings
                </button>
              )}
            </div>
          </div>

          <div className="local-model-head">
            <div>
              <div className="local-model-title" style={{ fontSize: 13.5 }}>Display over other apps</div>
              <div className="muted small">Allows the floating Swaralipi bubble to sit above other apps.</div>
            </div>
            <div style={{ display: "flex", gap: 8, alignItems: "center" }}>
              <span className={`local-badge ${perms.overlay ? "ready" : "missing"}`}>
                {perms.overlay ? "Allowed ✓" : "Off"}
              </span>
              {!perms.overlay && (
                <button
                  type="button"
                  className="primary"
                  disabled={permBusy}
                  onClick={() => triggerPermission("open_overlay_settings")}
                >
                  Allow
                </button>
              )}
            </div>
          </div>

          <div className="local-model-head">
            <div>
              <div className="local-model-title" style={{ fontSize: 13.5 }}>Microphone</div>
              <div className="muted small">Captures your voice only when you tap the bubble.</div>
            </div>
            <div style={{ display: "flex", gap: 8, alignItems: "center" }}>
              <span className={`local-badge ${perms.microphone ? "ready" : "missing"}`}>
                {perms.microphone ? "Allowed ✓" : "Off"}
              </span>
              {!perms.microphone && (
                <button
                  type="button"
                  className="primary"
                  disabled={permBusy}
                  onClick={() => triggerPermission("request_microphone_permission")}
                >
                  Grant
                </button>
              )}
            </div>
          </div>
        </div>

        {allGranted && !config.floating_bubble_enabled && (
          <div className="settings-note" style={{ marginTop: 10, display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10 }}>
            <span className="small">
              All permissions are enabled, but the Floating Bubble toggle is currently <strong>OFF</strong>.
            </span>
            <button type="button" className="primary" onClick={() => handleToggleBubble(true)}>
              Turn On Bubble
            </button>
          </div>
        )}
      </Row>

      <ToggleRow
        title="Floating bubble overlay"
        hint="Single tap = start/stop dictation straight into the focused input. Long-press = quick menu (Mode, Language, Engine, Snooze, Settings)."
        checked={config.floating_bubble_enabled ?? false}
        onChange={handleToggleBubble}
      />
      <Row
        title="Live bubble preview"
        hint="Shows the exact diameter and opacity your floating bubble will use."
        stack
      >
        <div
          style={{
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            minHeight: "118px",
            padding: "14px",
            borderRadius: "12px",
            border: "1px dashed var(--border-strong, rgba(255,255,255,0.16))",
            background:
              "radial-gradient(circle at 20% 20%, rgba(0,224,255,0.08), transparent 55%), radial-gradient(circle at 80% 80%, rgba(0,153,255,0.08), transparent 55%), var(--surface-2, rgba(255,255,255,0.03))",
          }}
        >
          <div
            style={{
              width: `${size}px`,
              height: `${size}px`,
              borderRadius: "999px",
              opacity: opacityPct / 100,
              padding: "1.25px",
              background:
                "linear-gradient(135deg, #002D72, #0099FF, #00E0FF, #00F0E0, #0047A0)",
              boxShadow: "0 4px 12px rgba(0, 0, 0, 0.35)",
              display: "flex",
              alignItems: "center",
              justifyContent: "center",
              flexShrink: 0,
            }}
            aria-label={`Floating bubble preview (${size}dp, ${opacityPct}% opacity)`}
          >
            <div
              style={{
                width: "100%",
                height: "100%",
                borderRadius: "999px",
                background: "#121622",
                display: "flex",
                alignItems: "center",
                justifyContent: "center",
              }}
            >
              <img
                src={swaralipiMark}
                alt="Swaralipi bubble preview"
                style={{
                  width: `${Math.round(size * 0.56)}px`,
                  height: `${Math.round(size * 0.56)}px`,
                  objectFit: "contain",
                  display: "block",
                  pointerEvents: "none",
                }}
              />
            </div>
          </div>
        </div>
      </Row>
      <Row
        title="Bubble opacity"
        hint="How see-through the floating dictation bubble is."
        stack
      >
        <div className="settings-slider">
          <input
            type="range"
            min="30"
            max="100"
            step="5"
            value={opacityPct}
            onChange={(e) => {
              const nextOpacity = Number(e.target.value) / 100;
              updateConfig({ ...config, overlay_opacity: nextOpacity });
              scheduleBubbleRefresh(false);
            }}
            onPointerUp={() => scheduleBubbleRefresh(true)}
            aria-label="Bubble opacity"
          />
          <span className="settings-slider-val">{opacityPct}%</span>
        </div>
      </Row>
      <Row title="Bubble size" hint="Diameter of the floating dictation bubble." stack>
        <div className="settings-slider">
          <input
            type="range"
            min="44"
            max="96"
            step="4"
            value={size}
            onChange={(e) => {
              const nextSize = Number(e.target.value);
              updateConfig({ ...config, overlay_size: nextSize });
              scheduleBubbleRefresh(false);
            }}
            onPointerUp={() => scheduleBubbleRefresh(true)}
            aria-label="Bubble size"
          />
          <span className="settings-slider-val">{size}dp</span>
        </div>
      </Row>
      <Row
        title="Snooze duration"
        hint="Drag the bubble down onto the snooze circle to hide it for this long."
        stack
      >
        <div className="settings-segment">
          {SNOOZE_OPTIONS.map((o) => (
            <button
              key={o.mins}
              type="button"
              className={`settings-seg-btn ${snoozeMins === o.mins ? "active" : ""}`}
              onClick={() => updateConfig({ ...config, overlay_snooze_minutes: o.mins })}
            >
              {o.label}
            </button>
          ))}
        </div>
      </Row>
      <Row
        title="Overlay status"
        hint="Resume the bubble immediately instead of waiting for a snooze to end."
        stack
      >
        <div className="settings-resume">
          <span className="muted small">
            {isSnoozed
              ? `Snoozed until ${new Date(snoozedUntil * 1000).toLocaleTimeString([], {
                  hour: "2-digit",
                  minute: "2-digit",
                })}`
              : "Overlay is active."}
          </span>
          <button
            type="button"
            className="primary"
            onClick={resumeOverlay}
            disabled={!isSnoozed}
          >
            Resume now
          </button>
        </div>
      </Row>
      <p className="muted small settings-note">
        Opacity and size update live — adjust using the preview above.
      </p>
    </>
  );
}

function PanePersonalization({ config, updateConfig }) {
  const fileInputRef = useRef(null);
  const syncTimerRef = useRef(null);
  const [avatarBusy, setAvatarBusy] = useState(false);
  const [avatarErr, setAvatarErr] = useState("");
  const [syncBadge, setSyncBadge] = useState("");
  const initials = getAvatarInitials(config.display_name || config.webdav_username || "");

  function scheduleProfileBackup() {
    if (!config.webdav_enabled) return;
    if (syncTimerRef.current) clearTimeout(syncTimerRef.current);
    setSyncBadge("Syncing profile…");
    syncTimerRef.current = setTimeout(async () => {
      try {
        await invoke("backup_webdav_credentials");
        setSyncBadge("Synced to cloud ✓");
      } catch (err) {
        setSyncBadge(`Cloud backup pending (${err})`);
      }
    }, 1200);
  }

  useEffect(() => () => {
    if (syncTimerRef.current) clearTimeout(syncTimerRef.current);
  }, []);

  async function handleAvatarPick(e) {
    const file = e.target.files?.[0];
    e.target.value = "";
    if (!file) return;
    setAvatarErr("");
    setAvatarBusy(true);
    try {
      const dataUrl = await resizeImageToAvatarDataUrl(file);
      await updateConfig({ ...config, avatar_data_url: dataUrl });
      scheduleProfileBackup();
    } catch (err) {
      setAvatarErr(err instanceof Error ? err.message : String(err));
    } finally {
      setAvatarBusy(false);
    }
  }

  return (
    <>
      <Row
        title="Profile photo (DP)"
        hint="Shown on your Home welcome screen and Cloud login welcome screen. Resized locally to 192×192 JPEG and synced encrypted with WebDAV."
      >
        <div className="profile-avatar-control">
          <div className="profile-avatar-circle" aria-label="Profile photo preview">
            {config.avatar_data_url ? (
              <img src={config.avatar_data_url} alt="Profile photo" />
            ) : (
              <span>{initials}</span>
            )}
          </div>
          <input
            ref={fileInputRef}
            type="file"
            accept="image/*"
            style={{ display: "none" }}
            onChange={handleAvatarPick}
          />
          <button
            type="button"
            disabled={avatarBusy}
            onClick={() => fileInputRef.current?.click()}
          >
            {avatarBusy ? "Processing…" : config.avatar_data_url ? "Change" : "Upload"}
          </button>
          {config.avatar_data_url && (
            <button
              type="button"
              onClick={async () => {
                await updateConfig({ ...config, avatar_data_url: "" });
                scheduleProfileBackup();
              }}
            >
              Remove
            </button>
          )}
        </div>
      </Row>
      {avatarErr && <p className="err small" role="alert">{avatarErr}</p>}
      {syncBadge && <p className="muted small" style={{ marginTop: -4 }}>{syncBadge}</p>}

      <Row
        title="Your name"
        hint="Used to greet you on the home page and sign Compose drafts. Synced encrypted if WebDAV backup is enabled."
      >
        <input
          type="text"
          className="settings-text-input"
          value={config.display_name || ""}
          placeholder="First name"
          maxLength={48}
          spellCheck={false}
          autoComplete="off"
          onChange={(e) => updateConfig({ ...config, display_name: e.target.value })}
          onBlur={async (e) => {
            await updateConfig({ ...config, display_name: e.target.value.trim() });
            scheduleProfileBackup();
          }}
        />
      </Row>
      <ToggleRow
        title="Personalize cleanup from past dictations"
        hint="Show the model recent examples from the same app. Adds ~150 tokens per dictation."
        checked={config.personalize_cleanup === true}
        onChange={(v) => updateConfig({ ...config, personalize_cleanup: v })}
      />
      <ToggleRow
        title="Learn from my corrections"
        hint="When you edit what Swaralipi typed, it remembers and applies the same fix next time. Password fields are always skipped."
        checked={config.learn_corrections !== false}
        onChange={(v) => updateConfig({ ...config, learn_corrections: v })}
      />
    </>
  );
}

function PaneStartup({ config, updateConfig, autostart, onAutostartChange, autostartError, onHideTrayChange }) {
  return (
    <>
      <ToggleRow
        title={AUTOSTART_LABEL}
        hint="Boots silently in the tray on login."
        checked={autostart}
        onChange={onAutostartChange}
      />
      {autostartError && (
        <p className="err small" role="alert">{autostartError}</p>
      )}
      <ToggleRow
        title="Open this window when Swaralipi starts"
        hint="Off = land straight in the tray."
        checked={!!config.open_dashboard_on_launch}
        onChange={(v) => updateConfig({ ...config, open_dashboard_on_launch: v })}
      />
      <ToggleRow
        title="Hide tray icon"
        hint={`Swaralipi keeps running in the background and your hotkey still works. The pill only appears while you're dictating. ${RELAUNCH_HINT}`}
        checked={!!config.hide_tray}
        onChange={(v) => onHideTrayChange?.(v)}
      />
    </>
  );
}

function PanePrivacy({ config, updateConfig }) {
  return (
    <>
      <ToggleRow
        title="Share anonymous usage stats"
        hint="Counts, durations, error categories, mode/language. Never your transcripts, audio, dictionary, or which app you're typing into. On by default — flip off if you'd rather not share."
        checked={!!config.telemetry_enabled}
        onChange={(v) => updateConfig({ ...config, telemetry_enabled: v })}
      />

      <Row
        title="Local & Cloud data processing"
        hint="Offline TinyASR runs 100% on-device with zero internet calls. Cloud modes send audio/text only to the provider you select using your own API key (Google Gemini, Groq, or Cerebras). Note: Google Gemini's free API tier may review inputs to improve Google models. Recordings & settings only sync off-device if you enable optional WebDAV sync."
        stack
      >
        <div className="row" style={{ gap: "8px", flexWrap: "wrap" }}>
          <button onClick={() => openUrl("https://ai.google.dev/gemini-api/terms")}>
            Gemini API terms →
          </button>
          <button onClick={() => openUrl("https://groq.com/privacy-policy")}>
            Groq privacy policy →
          </button>
          <button onClick={() => openUrl("https://www.cerebras.ai/privacy-policy")}>
            Cerebras privacy policy →
          </button>
        </div>
      </Row>
    </>
  );
}

function PaneAbout({ checkUpdates, updateState, onResetSetup, stagedUpdate, installUpdate, installing }) {
  const [appVersion, setAppVersion] = useState("2.0.0");
  useEffect(() => {
    let active = true;
    getVersion()
      .then((v) => { if (active && v) setAppVersion(v); })
      .catch(() => {});
    return () => { active = false; };
  }, []);
  // Once an update is staged — by this same button (check_for_updates now
  // downloads eagerly, not just reports) or by the background watcher
  // finding one first — the button IS the install action, not a second
  // "check again" step. stagedUpdate comes from App.jsx and updates live
  // (the "update-staged" event), so this also reflects the watcher's own
  // finds without the user ever pressing Check for updates.
  const ready = !IS_ANDROID && !!stagedUpdate;
  return (
    <>
      <Row
        title="Updates"
        hint={
          IS_ANDROID
            ? "Check GitHub Releases for the latest Swaralipi APK."
            : ready
              ? "Downloaded. It installs automatically next time Swaralipi starts."
              : "Swaralipi checks GitHub releases on a schedule."
        }
        stack
      >
        <div className="row">
          {ready ? (
            <button onClick={installUpdate} disabled={installing}>
              {installing ? "Installing…" : `Install v${stagedUpdate} & restart now`}
            </button>
          ) : (
            <button onClick={checkUpdates} disabled={updateState.state === "checking"}>
              {IS_ANDROID
                ? "Open GitHub Releases"
                : updateState.state === "checking"
                  ? "Checking…"
                  : "Check for updates"}
            </button>
          )}
        </div>
        {!ready && !IS_ANDROID && updateState.state === "uptodate" && (
          <p className="muted small">{updateState.message}</p>
        )}
        {!IS_ANDROID && updateState.state === "error" && (
          <p className="err small">{updateState.message}</p>
        )}
      </Row>
      <Row title="Setup wizard" hint="Re-do the first-run flow." stack>
        <div className="row">
          <button onClick={onResetSetup}>Re-run setup wizard</button>
        </div>
      </Row>
      <Row
        title="Help & support"
        hint="Questions, bugs, or feedback — open an issue on GitHub."
        stack
      >
        <div
          className="row"
          style={{ display: "flex", gap: 8, flexWrap: "wrap", alignItems: "center" }}
        >
          <button onClick={() => openUrl("https://github.com/jiadbinhanan/swaralipi/issues/new")}>
            Report on GitHub
          </button>
        </div>
      </Row>
      <p className="muted small settings-note">
        Swaralipi v{appVersion} · GPL-3.0 · made with care
      </p>
    </>
  );
}

// ─────────────── Layout helpers ───────────────

/// One row inside a pane. Title + hint on the left, the control on
/// the right. `stack` flips it to two-row layout (control under the
/// hint) for wider controls like the API key field.
function Row({ title, hint, children, stack }) {
  return (
    <div className={`setting-row ${stack ? "setting-row-stack" : ""}`}>
      <div className="setting-row-meta">
        <div className="setting-row-title">{title}</div>
        {hint && <div className="setting-row-hint">{hint}</div>}
      </div>
      <div className="setting-row-control">{children}</div>
    </div>
  );
}

function ToggleRow({ title, hint, checked, onChange }) {
  return (
    <Row title={title} hint={hint}>
      <label className={`toggle ${checked ? "on" : ""}`}>
        <input
          type="checkbox"
          checked={checked}
          onChange={(e) => onChange(e.target.checked)}
        />
        <span className="toggle-thumb" />
      </label>
    </Row>
  );
}

function HotkeyControl({ combo, isRecording, error, onStart, onCancel }) {
  return (
    <div className="row hotkey-row">
      <div className="hotkey-display">
        {isRecording ? (
          error ? (
            <span className="hotkey-error">{error}</span>
          ) : (
            <span className="muted">
              {IS_LINUX
                ? "Press a key combo with a regular key (e.g. Ctrl+Alt+Space) — modifier-only chords can't be bound on Wayland. Esc to cancel."
                : "Press a key combo… Modifier-only chords (Ctrl+Win, Alt+Win) also work — just release the keys. Esc to cancel."}
            </span>
          )
        ) : (
          formatHotkey(combo).map((part, i) => (
            <span key={i}>
              {i > 0 && <span className="plus">+</span>}
              <kbd>{part}</kbd>
            </span>
          ))
        )}
      </div>
      <button onClick={isRecording ? onCancel : onStart}>
        {isRecording ? "Cancel" : "Change"}
      </button>
    </div>
  );
}

// ─────────────── Icons ───────────────

function CloseIcon() {
  return (
    <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
      <line x1="6" y1="6" x2="18" y2="18" />
      <line x1="18" y1="6" x2="6" y2="18" />
    </svg>
  );
}

function BackIcon() {
  return (
    <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
      <line x1="19" y1="12" x2="5" y2="12" />
      <polyline points="12 19 5 12 12 5" />
    </svg>
  );
}

function ChevronIcon() {
  return (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
      <polyline points="9 18 15 12 9 6" />
    </svg>
  );
}

function CategoryIcon({ id }) {
  const props = { width: 16, height: 16, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2, strokeLinecap: "round", strokeLinejoin: "round", "aria-hidden": true };
  switch (id) {
    case "general":
      return (
        <svg {...props}>
          <circle cx="12" cy="12" r="3" />
          <path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 0 1 0 2.83 2 2 0 0 1-2.83 0l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 0 1-2 2 2 2 0 0 1-2-2v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 0 1-2.83 0 2 2 0 0 1 0-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 0 1-2-2 2 2 0 0 1 2-2h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 0 1 0-2.83 2 2 0 0 1 2.83 0l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 0 1 2-2 2 2 0 0 1 2 2v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 0 1 2.83 0 2 2 0 0 1 0 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 0 1 2 2 2 2 0 0 1-2 2h-.09a1.65 1.65 0 0 0-1.51 1z" />
        </svg>
      );
    case "account":
      return (
        <svg {...props}>
          <path d="M21 2l-2 2m-7.61 7.61a5.5 5.5 0 1 1-7.778 7.778 5.5 5.5 0 0 1 7.777-7.777zm0 0L15.5 7.5m0 0l3 3L22 7l-3-3m-3.5 3.5L19 4" />
        </svg>
      );
    case "cloud":
      return (
        <svg {...props}>
          <path d="M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9Z" />
        </svg>
      );
    case "local_models":
      return (
        <svg {...props}>
          <rect x="4" y="4" width="16" height="16" rx="2" />
          <rect x="9" y="9" width="6" height="6" />
          <line x1="9" y1="2" x2="9" y2="4" />
          <line x1="15" y1="2" x2="15" y2="4" />
          <line x1="9" y1="20" x2="9" y2="22" />
          <line x1="15" y1="20" x2="15" y2="22" />
          <line x1="2" y1="9" x2="4" y2="9" />
          <line x1="2" y1="15" x2="4" y2="15" />
          <line x1="20" y1="9" x2="22" y2="9" />
          <line x1="20" y1="15" x2="22" y2="15" />
        </svg>
      );
    case "hotkeys":
      return (
        <svg {...props}>
          <rect x="2" y="6" width="20" height="12" rx="2" />
          <line x1="6" y1="10" x2="6" y2="10" />
          <line x1="10" y1="10" x2="10" y2="10" />
          <line x1="14" y1="10" x2="14" y2="10" />
          <line x1="18" y1="10" x2="18" y2="10" />
          <line x1="7" y1="14" x2="17" y2="14" />
        </svg>
      );
    case "overlay":
      return (
        <svg {...props}>
          <circle cx="12" cy="12" r="9" />
          <circle cx="12" cy="12" r="3" />
        </svg>
      );
    case "personalization":
      return (
        <svg {...props}>
          <path d="M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2" />
          <circle cx="12" cy="7" r="4" />
        </svg>
      );
    case "startup":
      return (
        <svg {...props}>
          <path d="M18.36 6.64a9 9 0 1 1-12.73 0" />
          <line x1="12" y1="2" x2="12" y2="12" />
        </svg>
      );
    case "privacy":
      return (
        <svg {...props}>
          <path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z" />
        </svg>
      );
    case "about":
      return (
        <svg {...props}>
          <circle cx="12" cy="12" r="10" />
          <line x1="12" y1="16" x2="12" y2="12" />
          <line x1="12" y1="8" x2="12.01" y2="8" />
        </svg>
      );
    default:
      return <svg {...props}><circle cx="12" cy="12" r="3" /></svg>;
  }
}

// ─────────────── Helpers ───────────────

const MOD_ORDER = ["Ctrl", "Shift", "Alt", "Win"];

function formatHotkey(s) {
  const parts = (s || "").split("+").map((p) => p.trim()).filter(Boolean);
  const mods = parts
    .filter((p) => MOD_ORDER.includes(p))
    .sort((a, b) => MOD_ORDER.indexOf(a) - MOD_ORDER.indexOf(b));
  const keys = parts.filter((p) => !MOD_ORDER.includes(p));
  return [...mods, ...keys];
}

// Map a DOM `KeyboardEvent.code` to the canonical key name that the Rust
// hotkey layer (hotkey.rs: normalize_key_name, key_name_to_code,
// key_name_to_vk) understands. Returning null means "this physical key
// isn't supported as a hotkey" — the recorder surfaces that to the user
// instead of silently aborting.
//
// The names produced here must round-trip through the backend's
// normalize_key_name unchanged, otherwise the saved config drifts
// away from what key_name_to_code can resolve.
function domKeyToName(code) {
  if (!code) return null;
  if (code.startsWith("Key")) return code.slice(3);
  if (code.startsWith("Digit")) return code.slice(5);
  if (/^F\d+$/.test(code)) return code;
  switch (code) {
    case "Space": return "Space";
    case "Enter": return "Enter";
    case "Backspace": return "Backspace";
    case "Tab": return "Tab";
    case "ArrowUp": return "Up";
    case "ArrowDown": return "Down";
    case "ArrowLeft": return "Left";
    case "ArrowRight": return "Right";
    case "Insert": return "Insert";
    case "Delete": return "Delete";
    case "Home": return "Home";
    case "End": return "End";
    case "PageUp": return "PageUp";
    case "PageDown": return "PageDown";
    case "Semicolon": return ";";
    case "Quote": return "'";
    case "Comma": return ",";
    case "Period": return ".";
    case "Slash": return "/";
    case "Backslash": return "\\";
    case "BracketLeft": return "[";
    case "BracketRight": return "]";
    case "Minus": return "-";
    case "Equal": return "=";
    case "Backquote": return "`";
    default: return null;
  }
}
