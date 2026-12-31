// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Swaralipi contributors

import { useCallback, useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";

/**
 * Fallback curated catalog (Dec 2026) used only if an older/mobile backend
 * hasn't exposed `get_model_registry` yet.
 */
export const FALLBACK_MODELS = [
  { id: "tinyasr:bn", provider: "tinyasr", display_name: "TinyASR Bengali (Offline, ~38 MB)", category: "stt", tier: "local", supports_bengali: true, supports_thinking: false, is_live: true, is_default: true },
  { id: "gemini-3.5-transcribe", provider: "gemini", display_name: "Gemini 3.5 Transcribe", category: "stt", tier: "free", supports_bengali: true, supports_thinking: false, is_live: false, is_default: true },
  { id: "gemini-3.5-flash-lite", provider: "gemini", display_name: "Gemini 3.5 Flash-Lite", category: "multimodal", tier: "free", supports_bengali: true, supports_thinking: true, is_live: false, is_default: true },
  { id: "gemini-3.8-flash", provider: "gemini", display_name: "Gemini 3.8 Flash", category: "multimodal", tier: "free", supports_bengali: true, supports_thinking: true, is_live: false, is_default: false },
  { id: "gemini-4-hydrogen", provider: "gemini", display_name: "Gemini 4 Hydrogen", category: "multimodal", tier: "free", supports_bengali: true, supports_thinking: true, is_live: false, is_default: false },
  { id: "gemini-4-neon", provider: "gemini", display_name: "Gemini 4 Neon", category: "llm", tier: "paid", supports_bengali: true, supports_thinking: true, is_live: false, is_default: false },
  { id: "gemini-4-carbon", provider: "gemini", display_name: "Gemini 4 Carbon", category: "llm", tier: "paid", supports_bengali: true, supports_thinking: true, is_live: false, is_default: false },
  { id: "whisper-large-v3-turbo", provider: "groq", display_name: "Whisper Large v3 Turbo", category: "stt", tier: "free", supports_bengali: false, supports_thinking: false, is_live: false, is_default: true },
  { id: "whisper-large-v3", provider: "groq", display_name: "Whisper Large v3", category: "stt", tier: "free", supports_bengali: false, supports_thinking: false, is_live: false, is_default: false },
  { id: "qwen/qwen3.8-27b", provider: "groq", display_name: "Qwen 3.8 27B", category: "llm", tier: "free", supports_bengali: true, supports_thinking: false, is_live: false, is_default: true },
  { id: "openai/gpt-oss-20b", provider: "groq", display_name: "GPT-OSS 20B", category: "llm", tier: "free", supports_bengali: true, supports_thinking: false, is_live: false, is_default: false },
  { id: "openai/gpt-oss-120b", provider: "groq", display_name: "GPT-OSS 120B", category: "llm", tier: "free", supports_bengali: true, supports_thinking: false, is_live: false, is_default: false },
  { id: "gpt-oss-120b", provider: "cerebras", display_name: "GPT-OSS 120B (Cerebras)", category: "llm", tier: "trial", supports_bengali: true, supports_thinking: false, is_live: false, is_default: true },
  { id: "qwen-3.8-27b", provider: "cerebras", display_name: "Qwen 3.8 27B (Cerebras)", category: "llm", tier: "trial", supports_bengali: true, supports_thinking: false, is_live: false, is_default: false },
  { id: "inkling-2-small", provider: "cerebras", display_name: "Inkling 2 Small (Preview)", category: "llm", tier: "trial", supports_bengali: true, supports_thinking: false, is_live: false, is_default: false },
];

export function tierTag(tier) {
  switch ((tier || "").toLowerCase()) {
    case "local": return "LOCAL";
    case "free": return "FREE";
    case "trial": return "TRIAL";
    case "paid": return "PAID";
    case "deprecated": return "LEGACY";
    default: return "";
  }
}

export function formatModelOptionLabel(m) {
  const tag = tierTag(m.tier);
  const liveDot = m.is_live && m.provider !== "tinyasr" ? " ●" : "";
  return `${m.display_name || m.id}${tag ? ` [${tag}]` : ""}${liveDot}`;
}

export function defaultModelForProvider(models, provider, kind = "llm") {
  const pool = filterRegistryModels(models, { provider, kind, showPaid: false });
  return (
    pool.find((m) => m.is_default)?.id ||
    pool[0]?.id ||
    (provider === "gemini"
      ? kind === "stt" ? "gemini-3.5-transcribe" : "gemini-3.5-flash-lite"
      : provider === "cerebras"
        ? "gpt-oss-120b"
        : provider === "tinyasr"
          ? "tinyasr:bn"
          : kind === "stt" ? "whisper-large-v3-turbo" : "qwen/qwen3.8-27b")
  );
}

export function filterRegistryModels(models, { provider, kind = "llm", showPaid = false }) {
  const list = Array.isArray(models) && models.length > 0 ? models : FALLBACK_MODELS;
  return list.filter((m) => {
    if (provider && m.provider !== provider) return false;
    if (m.tier === "deprecated") return false;
    if (!showPaid && m.tier === "paid") return false;
    if (kind === "stt") {
      return m.category === "stt" || m.category === "multimodal";
    }
    return m.category === "llm" || m.category === "multimodal";
  });
}

export function providerDisplayName(provider) {
  switch ((provider || "").toLowerCase()) {
    case "gemini": return "Google Gemini";
    case "groq": return "Groq";
    case "cerebras": return "Cerebras";
    case "tinyasr": return "Local TinyASR";
    case "tinyasr_hybrid": return "Smart Hybrid";
    case "auto": return "Auto";
    default: return provider || "Auto";
  }
}

export function useModelRegistry() {
  const [snapshot, setSnapshot] = useState({
    models: FALLBACK_MODELS,
    updated_at: null,
    source_status: { gemini_live: false, groq_live: false, cerebras_live: false, last_error: null },
  });
  const [refreshing, setRefreshing] = useState(false);

  useEffect(() => {
    let active = true;
    invoke("get_model_registry")
      .then((snap) => {
        if (active && snap?.models?.length) setSnapshot(snap);
      })
      .catch(() => {});

    const un = listen("model-registry-updated", (e) => {
      if (e.payload?.models?.length) setSnapshot(e.payload);
    });
    return () => {
      active = false;
      un.then((f) => f());
    };
  }, []);

  const refreshRegistry = useCallback(async () => {
    setRefreshing(true);
    try {
      const snap = await invoke("refresh_model_registry");
      if (snap?.models?.length) setSnapshot(snap);
      return snap;
    } finally {
      setRefreshing(false);
    }
  }, []);

  return {
    models: snapshot.models || FALLBACK_MODELS,
    updatedAt: snapshot.updated_at,
    sourceStatus: snapshot.source_status || {},
    refreshing,
    refreshRegistry,
  };
}
