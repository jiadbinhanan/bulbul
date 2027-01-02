// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

import { useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { LANGUAGES, languageShortLabel } from "./constants/languages.js";
import { providerDisplayName } from "./hooks/useModelRegistry.js";
import { useAnimatedPresence } from "./hooks/useAnimatedPresence.js";
import "./Overlay.css";

const COMPACT_HEIGHT = 48;
const DROPDOWN_HEIGHT = 260;

// Values match config.rs's `overlay_position` / desktop.rs's
// nearest_overlay_zone exactly — "left"/"right" dock to a screen edge with
// a vertical layout, anything else (the default "bottom-center") is the
// original bottom-anchored horizontal pill.
function isVerticalAnchor(pos) {
  return pos === "left" || pos === "right";
}

const ZONE_LABEL = { "bottom-center": "Bottom", left: "Left", right: "Right" };

export default function Overlay() {
  const [status, setStatus] = useState({ state: "idle", message: null });
  const [hovered, setHovered] = useState(false);
  const [lang, setLang] = useState("auto");
  const [sttProvider, setSttProvider] = useState("cloud");
  const [langOpen, setLangOpen] = useState(false);
  const [contextModes, setContextModes] = useState([]);
  const [activeModeId, setActiveModeId] = useState(1);
  const [modeOpen, setModeOpen] = useState(false);
  // Swaralipi's pipeline emits state="idle" with a message string for the
  // two silent-rejection paths ("Too short, ignored." and "Silence —
  // nothing to transcribe."). Without inflating those into a distinct
  // transient state, the overlay swallows them — the pill just shrinks
  // back to its dot with no clue why nothing was typed. Many dictation
  // apps silently fail this same way; we surface a brief amber pill
  // instead so users can self-diagnose.
  const [transientReject, setTransientReject] = useState(null);
  // Which edge the pill is currently docked to — drives the resting
  // capsule's rotated (9x40 vs 40x9) sizing in Overlay.css. Kept in sync
  // with the backend (the source of truth, since dragging and the
  // Settings picker both write it there) via the overlay-position-changed
  // event, not written locally.
  const [dockAnchor, setDockAnchor] = useState("bottom-center");
  // Drag-to-reposition state (see start_overlay_drag/end_overlay_drag in
  // desktop.rs). `dragZone` mirrors whichever of the three dock points is
  // currently nearest, live, for the "release here" hint.
  const [dragging, setDragging] = useState(false);
  const [dragZone, setDragZone] = useState(null);

  useEffect(() => {
    document.body.style.background = "transparent";
    document.documentElement.style.background = "transparent";

    invoke("get_config")
      .then((cfg) => {
        setLang(cfg.language || "auto");
        setSttProvider(cfg.stt_provider || "cloud");
        setDockAnchor(cfg.overlay_position || "bottom-center");
        setActiveModeId(cfg.active_context_mode_id || 1);
      })
      .catch(() => {});

    invoke("list_context_modes")
      .then((modes) => setContextModes(modes || []))
      .catch(() => {});

    const un1 = listen("swaralipi-status", (e) => {
      const payload = e.payload || { state: "idle", message: null };
      setStatus(payload);
      if (payload.state === "idle" && payload.message) {
        let kind = null;
        if (/too short/i.test(payload.message)) kind = "too_short";
        else if (/(silence|no speech|too quiet|quiet)/i.test(payload.message)) kind = "silent";
        if (kind) setTransientReject({ kind, message: payload.message });
      }
    });
    const un2 = listen("overlay-hover", async (e) => {
      setHovered(e.payload);
      if (e.payload) {
        try {
          const [cfg, modes] = await Promise.all([
            invoke("get_config"),
            invoke("list_context_modes"),
          ]);
          setLang(cfg.language || "auto");
          setSttProvider(cfg.stt_provider || "cloud");
          setActiveModeId(cfg.active_context_mode_id || 1);
          setContextModes(modes || []);
        } catch {}
      }
    });
    const un3 = listen("overlay-position-changed", (e) => setDockAnchor(e.payload));
    const un4 = listen("overlay-drag-zone", (e) => setDragZone(e.payload));
    const un5 = listen("overlay-config-changed", (e) => {
      if (typeof e.payload === "string") setSttProvider(e.payload);
    });
    const un6 = listen("context-modes-changed", () => {
      invoke("list_context_modes").then((m) => setContextModes(m || [])).catch(() => {});
      invoke("get_config").then((cfg) => setActiveModeId(cfg.active_context_mode_id || 1)).catch(() => {});
    });
    const un7 = listen("config-changed", (e) => {
      const p = e.payload || {};
      if (typeof p.language === "string") setLang(p.language);
      if (typeof p.stt_provider === "string") setSttProvider(p.stt_provider);
      if (typeof p.active_context_mode_id === "number") setActiveModeId(p.active_context_mode_id);
    });
    return () => {
      un1.then((f) => f());
      un2.then((f) => f());
      un3.then((f) => f());
      un4.then((f) => f());
      un5.then((f) => f());
      un6.then((f) => f());
      un7.then((f) => f());
    };
  }, []);

  // Auto-clear the transient rejection pill after a brief dwell. 2.2s
  // matches the wizard's "done" celebration dwell — long enough to read
  // a short label, short enough not to obstruct the next attempt.
  useEffect(() => {
    if (!transientReject) return;
    const t = setTimeout(() => setTransientReject(null), 2200);
    return () => clearTimeout(t);
  }, [transientReject]);

  // When a transient reject is showing, treat it as the active visible
  // state for the overlay's expand/collapse + render decisions, but
  // keep `status` (true backend state) untouched.
  const effectiveState = transientReject ? transientReject.kind : status.state;
  const effectiveMessage = transientReject ? transientReject.message : status.message;

  // Close dropdown when cursor leaves or a dictation starts.
  useEffect(() => {
    if (!hovered || effectiveState !== "idle") {
      if (langOpen) setLangOpen(false);
      if (modeOpen) setModeOpen(false);
    }
  }, [hovered, effectiveState]);

  // Close on a click anywhere else in the overlay
  useEffect(() => {
    if (!langOpen && !modeOpen) return;
    function handlePointerDown(e) {
      const dropdown = document.querySelector(".lang-dropdown");
      const btn = document.querySelector(".lang-btn");
      const modeBtn = document.querySelector(".mode-btn");
      if (
        dropdown &&
        !dropdown.contains(e.target) &&
        !(btn && btn.contains(e.target)) &&
        !(modeBtn && modeBtn.contains(e.target))
      ) {
        setLangOpen(false);
        setModeOpen(false);
      }
    }
    document.addEventListener("pointerdown", handlePointerDown, true);
    return () => document.removeEventListener("pointerdown", handlePointerDown, true);
  }, [langOpen, modeOpen]);

  // Keep overlay window tall until dropdown exit animation finishes (~115ms),
  // and grow window BEFORE triggering enter animation on open.
  const langPresence = useAnimatedPresence(langOpen, { exitDuration: 115 });
  const modePresence = useAnimatedPresence(modeOpen, { exitDuration: 115 });
  const wasTallRef = useRef(false);
  const anyDropdownOpen = langOpen || modeOpen;
  const anyDropdownMounted = langPresence.mounted || modePresence.mounted;

  useEffect(() => {
    if (anyDropdownOpen) {
      wasTallRef.current = true;
      invoke("set_overlay_height", { height: DROPDOWN_HEIGHT }).catch(() => {});
    } else if (!anyDropdownMounted && wasTallRef.current) {
      wasTallRef.current = false;
      invoke("set_overlay_height", { height: COMPACT_HEIGHT }).catch(() => {});
    }
  }, [anyDropdownOpen, anyDropdownMounted]);

  async function selectLanguage(code) {
    try {
      const cfg = await invoke("get_config");
      await invoke("save_config", { newCfg: { ...cfg, language: code } });
      setLang(code);
    } finally {
      setLangOpen(false);
    }
  }

  async function selectContextMode(id) {
    try {
      await invoke("set_active_context_mode", { id });
      setActiveModeId(id);
    } catch (e) {
      console.error("Failed to set active context mode:", e);
    } finally {
      setModeOpen(false);
    }
  }

  const vertical = isVerticalAnchor(dockAnchor);
  const showSatellites = hovered && effectiveState === "idle";
  const expanded = showSatellites || effectiveState !== "idle";
  const activeMode = contextModes.find((m) => m.id === activeModeId) || contextModes[0];

  // Drag-to-reposition: press on the resting pill
  function onPillPointerDown(e) {
    if (effectiveState !== "idle" || e.button !== 0) return;
    e.currentTarget.setPointerCapture(e.pointerId);
    setDragging(true);
    invoke("start_overlay_drag").catch(() => setDragging(false));
  }
  function onPillPointerUp(e) {
    if (!dragging) return;
    e.currentTarget.releasePointerCapture(e.pointerId);
    setDragging(false);
    setDragZone(null);
    invoke("end_overlay_drag").catch(() => {});
  }

  return (
    <div
      className={`overlay ${expanded ? "expanded" : "collapsed"} ${hovered ? "hovered" : ""} ${vertical ? "vertical" : ""} dock-${dockAnchor} ${dragging ? "dragging" : ""}`}
    >
      {langPresence.mounted && (
        <div
          className={`lang-dropdown ${langPresence.isClosing ? "exiting" : ""}`}
          role="listbox"
          onAnimationEnd={langPresence.onAnimationEnd}
        >
          {LANGUAGES.map((l) => (
            <div
              key={l.code}
              className={`lang-option ${lang === l.code ? "active" : ""}`}
              onClick={() => selectLanguage(l.code)}
              role="option"
              aria-selected={lang === l.code}
            >
              <span className="lang-code">{l.code === "auto" ? "—" : l.code.toUpperCase()}</span>
              <span className="lang-name">{l.label}</span>
            </div>
          ))}
        </div>
      )}

      {modePresence.mounted && (
        <div
          className={`lang-dropdown ${modePresence.isClosing ? "exiting" : ""}`}
          role="listbox"
          style={{ width: "230px" }}
          onAnimationEnd={modePresence.onAnimationEnd}
        >
          <div style={{ padding: "6px 10px", fontSize: "11px", fontWeight: 600, color: "rgba(255,255,255,0.65)", borderBottom: "1px solid rgba(255,255,255,0.12)" }}>
            Select Active AI Mode:
          </div>
          {contextModes.map((m) => (
            <div
              key={m.id}
              className={`lang-option ${activeModeId === m.id ? "active" : ""}`}
              onClick={() => selectContextMode(m.id)}
              role="option"
              aria-selected={activeModeId === m.id}
            >
              <span className="lang-code" style={{ fontSize: "14px" }}>{m.icon}</span>
              <span className="lang-name">{m.name}</span>
            </div>
          ))}
        </div>
      )}

      <div className="pill-row">
        {showSatellites && (
          <button
            className={`sat mode-btn ${modeOpen ? "open" : ""}`}
            title={`Active Mode: ${activeMode?.name || "Direct Dictation"}`}
            onClick={() => {
              setModeOpen((v) => !v);
              setLangOpen(false);
            }}
          >
            {activeMode?.icon || "⚡"}
          </button>
        )}

        {showSatellites && (() => {
          const modeProv = activeMode?.stt_provider && activeMode.stt_provider !== "auto"
            ? activeMode.stt_provider
            : sttProvider;
          const effLang = activeMode?.language && activeMode.language !== "auto"
            ? activeMode.language
            : lang;
          const badge = modeProv === "tinyasr"
            ? "LOCAL"
            : modeProv === "tinyasr_hybrid"
              ? "HYBRID"
              : modeProv === "gemini"
                ? "GEMINI"
                : modeProv === "groq"
                  ? "GROQ"
                  : languageShortLabel(effLang);
          const isLocal = modeProv === "tinyasr" || modeProv === "tinyasr_hybrid";
          return (
            <button
              className={`sat lang-btn ${langOpen ? "open" : ""}`}
              title={`Engine: ${providerDisplayName(modeProv)} · Language: ${effLang}${isLocal ? " (switch mode for cloud languages)" : ""}`}
              onClick={() => {
                if (isLocal) {
                  setModeOpen((v) => !v);
                  setLangOpen(false);
                } else {
                  setLangOpen((v) => !v);
                  setModeOpen(false);
                }
              }}
            >
              {badge}
            </button>
          );
        })()}

        <div
          className={`pill pill-${effectiveState} ${dragging ? "drag-hint" : ""}`}
          onPointerDown={onPillPointerDown}
          onPointerUp={onPillPointerUp}
          // Vertical dock never shows the label text (see below) — a tall,
          // narrow pill has no room for a sentence without either
          // overflowing or being rotated unreadably small. The native
          // title tooltip keeps that text reachable (hover to read it)
          // instead of silently dropping it, which matters for the
          // states that carry real information (why a take was
          // rejected, how long a rate-limit backoff is), not just a
          // decorative state name.
          title={
            vertical && expanded && effectiveState !== "idle"
              ? (effectiveMessage || label(effectiveState))
              : (effectiveMessage || undefined)
          }
        >
          {dragging ? (
            <span className="pill-label drag-label">{ZONE_LABEL[dragZone] || "…"}</span>
          ) : (
            <>
              <span className="pill-icon">{renderIcon(effectiveState, hovered)}</span>
              {expanded && effectiveState !== "idle" && !vertical && (
                <span className="pill-label">
                  {effectiveMessage || label(effectiveState)}
                </span>
              )}
            </>
          )}
        </div>

        {showSatellites && (
          <button
            className="sat scratch-btn"
            title="Open Scratchpad"
            onClick={() => invoke("open_scratchpad").catch(() => {})}
          >
            <NoteIcon />
          </button>
        )}

        {showSatellites && (
          <button
            className="sat hide-btn"
            title="Hide pill (Settings > Startup > Hide tray icon to bring it back)"
            // Same command, same config field the Settings toggle uses —
            // there's no separate "pill hidden" flag to keep in sync,
            // this just flips hide_tray directly. set_tray_visible(false)
            // already hides the overlay itself immediately (not just the
            // tray icon), so no extra call is needed here.
            onClick={() => invoke("set_tray_visible", { visible: false }).catch(() => {})}
          >
            <EyeOffIcon />
          </button>
        )}
      </div>
    </div>
  );
}

function EyeOffIcon() {
  return (
    <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
      <path d="M9.88 9.88a3 3 0 1 0 4.24 4.24" />
      <path d="M10.73 5.08A10.43 10.43 0 0 1 12 5c7 0 10 7 10 7a13.16 13.16 0 0 1-1.67 2.68" />
      <path d="M6.61 6.61A13.53 13.53 0 0 0 2 12s3 7 10 7a9.74 9.74 0 0 0 5.39-1.61" />
      <line x1="2" x2="22" y1="2" y2="22" />
    </svg>
  );
}

function NoteIcon() {
  return (
    <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
      <path d="M14 4H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-8" />
      <path d="m18 2 4 4-10 10H8v-4z" />
    </svg>
  );
}

function renderIcon(state, hovered) {
  switch (state) {
    case "listening":
      return (
        <div className="bars" aria-hidden>
          <span /><span /><span /><span />
        </div>
      );
    case "processing":
    case "injecting":
    case "rate_limited":
      return <div className="spinner" aria-hidden />;
    case "done":
      return <span className="glyph">✓</span>;
    case "error":
      return <span className="glyph">!</span>;
    case "too_short":
    case "silent":
      return <span className="glyph">!</span>;
    default:
      return hovered ? <MicIcon /> : null;
  }
}

function MicIcon() {
  return (
    <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
      <path d="M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3Z" />
      <path d="M19 10v2a7 7 0 0 1-14 0v-2" />
      <line x1="12" x2="12" y1="19" y2="22" />
    </svg>
  );
}

function label(state) {
  switch (state) {
    case "listening": return "Listening";
    case "processing": return "Transcribing";
    case "injecting": return "Inserting";
    case "done": return "Done";
    case "error": return "Error";
    case "too_short": return "Too short — try again";
    case "silent": return "No audio — check mic";
    default: return "";
  }
}


