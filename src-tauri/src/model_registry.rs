// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Swaralipi contributors

//! Shared cross-platform Model Registry for Swaralipi (Desktop + Android).
//!
//! Combines a curated late-December 2026 catalog (accurate Free / Trial / Paid
//! tier metadata, Bengali support, thinking capability) with best-effort live
//! discovery against Gemini (`/v1beta/models`), Groq (`/openai/v1/models`), and
//! Cerebras (`/v1/models`). Cached locally at `{config_dir}/model_registry.json`
//! so startup and dictation never block on network calls.

use crate::config::{self, Config};
use anyhow::{anyhow, Context, Result};
use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use std::sync::OnceLock;
use std::time::{SystemTime, UNIX_EPOCH};

const GEMINI_BASE_URL: &str = "https://generativelanguage.googleapis.com/v1beta";

fn shared_client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .timeout(std::time::Duration::from_secs(15))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct ModelInfo {
    pub id: String,
    /// "tinyasr" | "gemini" | "groq" | "cerebras"
    pub provider: String,
    pub display_name: String,
    /// "stt" | "llm" | "multimodal"
    pub category: String,
    /// "local" | "free" | "trial" | "paid" | "deprecated"
    pub tier: String,
    pub supports_bengali: bool,
    pub supports_thinking: bool,
    pub recommended_for: Vec<String>,
    pub notes: String,
    pub is_live: bool,
    pub is_default: bool,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct RegistrySourceStatus {
    pub gemini_live: bool,
    pub groq_live: bool,
    pub cerebras_live: bool,
    pub last_error: Option<String>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct ModelRegistrySnapshot {
    pub models: Vec<ModelInfo>,
    pub updated_at: Option<i64>,
    pub source_status: RegistrySourceStatus,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct SttRecommendation {
    /// "tinyasr" | "tinyasr_hybrid" | "gemini" | "groq"
    pub provider: String,
    pub model: String,
    pub label: String,
    /// "local" | "free" | "trial" | "paid"
    pub tier: String,
    pub recommended: bool,
    /// "ready" | "needs_download" | "needs_key" | "unsupported_pack"
    pub status: String,
    pub warning: Option<String>,
    pub reason: String,
}

fn cache_path() -> Result<PathBuf> {
    Ok(config::config_dir()?.join("model_registry.json"))
}

fn now_unix() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

/// Curated late-December 2026 baseline catalog covering active free-tier,
/// trial, paid-only, and on-device models across all supported providers.
pub fn curated_models() -> Vec<ModelInfo> {
    vec![
        // ─── On-device TinyASR ───
        ModelInfo {
            id: "tinyasr:bn".into(),
            provider: "tinyasr".into(),
            display_name: "TinyASR Bengali (Offline, ~38 MB)".into(),
            category: "stt".into(),
            tier: "local".into(),
            supports_bengali: true,
            supports_thinking: false,
            recommended_for: vec!["bn-IN".into(), "bn-IN-tech".into()],
            notes: "100% offline live streaming, unlimited, zero API key required.".into(),
            is_live: true,
            is_default: true,
        },
        // ─── Google Gemini (Free Tier active Dec 2026) ───
        ModelInfo {
            id: "gemini-3.5-transcribe".into(),
            provider: "gemini".into(),
            display_name: "Gemini 3.5 Transcribe".into(),
            category: "stt".into(),
            tier: "free".into(),
            supports_bengali: true,
            supports_thinking: false,
            recommended_for: vec!["bn-IN".into(), "bn-IN-tech".into(), "auto".into()],
            notes: "Dedicated STT with custom vocabulary biasing (free tier available).".into(),
            is_live: false,
            is_default: true,
        },
        ModelInfo {
            id: "gemini-3.5-flash-lite".into(),
            provider: "gemini".into(),
            display_name: "Gemini 3.5 Flash-Lite".into(),
            category: "multimodal".into(),
            tier: "free".into(),
            supports_bengali: true,
            supports_thinking: true,
            recommended_for: vec!["fast-cleanup".into(), "chat".into(), "email".into()],
            notes: "Fastest free-tier Gemini (~15 RPM / ~500 RPD). Official 2.5-flash successor.".into(),
            is_live: false,
            is_default: true,
        },
        ModelInfo {
            id: "gemini-3.8-flash".into(),
            provider: "gemini".into(),
            display_name: "Gemini 3.8 Flash".into(),
            category: "multimodal".into(),
            tier: "free".into(),
            supports_bengali: true,
            supports_thinking: true,
            recommended_for: vec!["coding".into(), "reasoning".into(), "fallback-stt".into()],
            notes: "Balanced reasoning + audio fallback on free tier (~5 RPM).".into(),
            is_live: false,
            is_default: false,
        },
        ModelInfo {
            id: "gemini-4-hydrogen".into(),
            provider: "gemini".into(),
            display_name: "Gemini 4 Hydrogen".into(),
            category: "multimodal".into(),
            tier: "free".into(),
            supports_bengali: true,
            supports_thinking: true,
            recommended_for: vec!["coding".into(), "fallback-stt".into(), "reasoning".into()],
            notes: "Latest Gemini 4 fast multimodal (1M ctx, audio + text, free tier).".into(),
            is_live: false,
            is_default: false,
        },
        // ─── Google Gemini (Paid-only Dec 2026) ───
        ModelInfo {
            id: "gemini-4-neon".into(),
            provider: "gemini".into(),
            display_name: "Gemini 4 Neon".into(),
            category: "llm".into(),
            tier: "paid".into(),
            supports_bengali: true,
            supports_thinking: true,
            recommended_for: vec!["complex-rewrite".into()],
            notes: "Paid API tier only — frontier reasoning.".into(),
            is_live: false,
            is_default: false,
        },
        ModelInfo {
            id: "gemini-4-carbon".into(),
            provider: "gemini".into(),
            display_name: "Gemini 4 Carbon".into(),
            category: "llm".into(),
            tier: "paid".into(),
            supports_bengali: true,
            supports_thinking: true,
            recommended_for: vec!["complex-rewrite".into()],
            notes: "Paid API tier only — flagship heavy reasoning.".into(),
            is_live: false,
            is_default: false,
        },
        // ─── Groq (Free Tier active Dec 2026: 10 RPM / 100 RPD) ───
        ModelInfo {
            id: "whisper-large-v3-turbo".into(),
            provider: "groq".into(),
            display_name: "Whisper Large v3 Turbo".into(),
            category: "stt".into(),
            tier: "free".into(),
            supports_bengali: false,
            supports_thinking: false,
            recommended_for: vec!["en".into(), "auto".into()],
            notes: "Fastest cloud STT for English/Latin languages (lower Bengali accuracy).".into(),
            is_live: false,
            is_default: true,
        },
        ModelInfo {
            id: "whisper-large-v3".into(),
            provider: "groq".into(),
            display_name: "Whisper Large v3".into(),
            category: "stt".into(),
            tier: "free".into(),
            supports_bengali: false,
            supports_thinking: false,
            recommended_for: vec!["en".into(), "multilingual".into()],
            notes: "Higher-accuracy multilingual Whisper fallback on Groq.".into(),
            is_live: false,
            is_default: false,
        },
        ModelInfo {
            id: "qwen/qwen3.8-27b".into(),
            provider: "groq".into(),
            display_name: "Qwen 3.8 27B".into(),
            category: "llm".into(),
            tier: "free".into(),
            supports_bengali: true,
            supports_thinking: false,
            recommended_for: vec!["fast-cleanup".into(), "translation".into()],
            notes: "Fastest Groq cleanup (reasoning disabled). Free tier: 10 RPM / 100 RPD.".into(),
            is_live: false,
            is_default: true,
        },
        ModelInfo {
            id: "openai/gpt-oss-20b".into(),
            provider: "groq".into(),
            display_name: "GPT-OSS 20B".into(),
            category: "llm".into(),
            tier: "free".into(),
            supports_bengali: true,
            supports_thinking: false,
            recommended_for: vec!["fast-cleanup".into()],
            notes: "Production model (~1,000 tok/s). Free tier: 10 RPM / 100 RPD.".into(),
            is_live: false,
            is_default: false,
        },
        ModelInfo {
            id: "openai/gpt-oss-120b".into(),
            provider: "groq".into(),
            display_name: "GPT-OSS 120B".into(),
            category: "llm".into(),
            tier: "free".into(),
            supports_bengali: true,
            supports_thinking: false,
            recommended_for: vec!["coding".into(), "email".into(), "translation".into()],
            notes: "Highest-quality production Groq model (~500 tok/s).".into(),
            is_live: false,
            is_default: false,
        },
        // ─── Cerebras (Trial credit only, Dec 2026) ───
        ModelInfo {
            id: "gpt-oss-120b".into(),
            provider: "cerebras".into(),
            display_name: "GPT-OSS 120B (Cerebras)".into(),
            category: "llm".into(),
            tier: "trial".into(),
            supports_bengali: true,
            supports_thinking: false,
            recommended_for: vec!["fast-cleanup".into(), "coding".into()],
            notes: "Ultra-fast inference. $5/30-day trial credit (no perpetual free tier).".into(),
            is_live: false,
            is_default: true,
        },
        ModelInfo {
            id: "qwen-3.8-27b".into(),
            provider: "cerebras".into(),
            display_name: "Qwen 3.8 27B (Cerebras)".into(),
            category: "llm".into(),
            tier: "trial".into(),
            supports_bengali: true,
            supports_thinking: false,
            recommended_for: vec!["fast-cleanup".into(), "translation".into()],
            notes: "Ultra-fast Cerebras model ($5/30-day trial credit).".into(),
            is_live: false,
            is_default: false,
        },
        ModelInfo {
            id: "inkling-2-small".into(),
            provider: "cerebras".into(),
            display_name: "Inkling 2 Small (Preview)".into(),
            category: "llm".into(),
            tier: "trial".into(),
            supports_bengali: true,
            supports_thinking: false,
            recommended_for: vec!["fast-cleanup".into()],
            notes: "Preview Cerebras model (trial credit / pay-as-you-go).".into(),
            is_live: false,
            is_default: false,
        },
    ]
}

/// Maps deprecated or retired provider model IDs to their active Dec 2026 replacements.
pub fn migrate_legacy_model(provider: &str, model: &str) -> Option<&'static str> {
    let p = provider.trim().to_ascii_lowercase();
    let m = model.trim().to_ascii_lowercase();
    match p.as_str() {
        "groq" => match m.as_str() {
            "llama-3.3-70b-versatile"
            | "llama-3.1-8b-instant"
            | "qwen-2.5-32b"
            | "deepseek-r1-distill-llama-70b"
            | "qwen/qwen3.6-27b" => Some("qwen/qwen3.8-27b"),
            _ => None,
        },
        "gemini" => match m.as_str() {
            "gemini-2.5-flash" | "gemini-3.5-flash" | "gemini-3.6-flash" => {
                Some("gemini-3.5-flash-lite")
            }
            "gemini-2.5-pro" => Some("gemini-3.8-flash"),
            _ => None,
        },
        _ => None,
    }
}

/// Returns whether a language tag targets Bengali/Banglish dictation.
pub fn is_bengali_lang(lang: &str) -> bool {
    let l = lang.trim().to_ascii_lowercase().replace('_', "-");
    matches!(
        l.as_str(),
        "bn" | "bn-in" | "bn-in-tech" | "bn-bd" | "bengali" | "bangla"
    )
}

/// Builds language-aware STT engine recommendations for Context Modes & UI pickers.
pub fn recommend_stt_for_language(
    language: &str,
    bn_installed: bool,
    has_gemini: bool,
    has_groq: bool,
) -> Vec<SttRecommendation> {
    if is_bengali_lang(language) {
        vec![
            SttRecommendation {
                provider: "tinyasr".into(),
                model: "tinyasr:bn".into(),
                label: "Local TinyASR (Offline Bengali)".into(),
                tier: "local".into(),
                recommended: true,
                status: if bn_installed {
                    "ready".into()
                } else {
                    "needs_download".into()
                },
                warning: None,
                reason: "Live streaming right in your input box, unlimited, zero API key.".into(),
            },
            SttRecommendation {
                provider: "tinyasr_hybrid".into(),
                model: "tinyasr:bn".into(),
                label: "Smart Hybrid (TinyASR + Fast LLM)".into(),
                tier: "local".into(),
                recommended: true,
                status: if !bn_installed {
                    "needs_download".into()
                } else if !has_gemini && !has_groq {
                    "needs_key".into()
                } else {
                    "ready".into()
                },
                warning: None,
                reason: "Instant local Bengali typing + Banglish English-term cleanup.".into(),
            },
            SttRecommendation {
                provider: "gemini".into(),
                model: "gemini-3.5-transcribe".into(),
                label: "Gemini 3.5 Transcribe (Cloud)".into(),
                tier: "free".into(),
                recommended: true,
                status: if has_gemini {
                    "ready".into()
                } else {
                    "needs_key".into()
                },
                warning: None,
                reason: "Highest Bengali/Banglish cloud accuracy with custom vocabulary.".into(),
            },
            SttRecommendation {
                provider: "groq".into(),
                model: "whisper-large-v3-turbo".into(),
                label: "Groq Whisper v3 Turbo".into(),
                tier: "free".into(),
                recommended: false,
                status: if has_groq {
                    "ready".into()
                } else {
                    "needs_key".into()
                },
                warning: Some("Lower accuracy for Bengali/Banglish compared to TinyASR or Gemini.".into()),
                reason: "Best reserved for English or European languages.".into(),
            },
        ]
    } else {
        vec![
            SttRecommendation {
                provider: "groq".into(),
                model: "whisper-large-v3-turbo".into(),
                label: "Groq Whisper v3 Turbo".into(),
                tier: "free".into(),
                recommended: true,
                status: if has_groq {
                    "ready".into()
                } else {
                    "needs_key".into()
                },
                warning: None,
                reason: "Fastest cloud transcription for English & multilingual speech.".into(),
            },
            SttRecommendation {
                provider: "gemini".into(),
                model: "gemini-3.5-transcribe".into(),
                label: "Gemini 3.5 Transcribe".into(),
                tier: "free".into(),
                recommended: true,
                status: if has_gemini {
                    "ready".into()
                } else {
                    "needs_key".into()
                },
                warning: None,
                reason: "High-accuracy cloud STT across 85+ languages with custom vocab.".into(),
            },
            SttRecommendation {
                provider: "tinyasr".into(),
                model: "tinyasr:bn".into(),
                label: "Local TinyASR (Bengali pack only)".into(),
                tier: "local".into(),
                recommended: false,
                status: "unsupported_pack".into(),
                warning: Some("Only the Bengali offline pack is bundled right now.".into()),
                reason: "Switch language to Bengali/Banglish to use offline TinyASR.".into(),
            },
        ]
    }
}

/// Loads the cached model registry snapshot from disk, falling back to curated defaults.
pub fn load_registry_cached() -> ModelRegistrySnapshot {
    if let Ok(path) = cache_path() {
        if let Ok(raw) = std::fs::read_to_string(path) {
            if let Ok(mut snap) = serde_json::from_str::<ModelRegistrySnapshot>(&raw) {
                if !snap.models.is_empty() {
                    // Always merge any newly added curated models (e.g. after app update).
                    for curated in curated_models() {
                        if !snap
                            .models
                            .iter()
                            .any(|m| m.provider == curated.provider && m.id == curated.id)
                        {
                            snap.models.push(curated);
                        }
                    }
                    return snap;
                }
            }
        }
    }
    ModelRegistrySnapshot {
        models: curated_models(),
        updated_at: None,
        source_status: RegistrySourceStatus::default(),
    }
}

fn save_registry_snapshot(snap: &ModelRegistrySnapshot) -> Result<()> {
    let path = cache_path()?;
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent).ok();
    }
    let bytes = serde_json::to_vec_pretty(snap).context("serializing model registry")?;
    let tmp = path.with_extension("json.tmp");
    std::fs::write(&tmp, &bytes).context("writing temp model_registry.json")?;
    if path.exists() {
        let _ = std::fs::remove_file(&path);
    }
    std::fs::rename(&tmp, &path).context("replacing model_registry.json")?;
    Ok(())
}

/// Fetches Google Gemini's live model catalog via `GET /v1beta/models?key=...`,
/// validating the API key and filtering down to `generateContent`-capable
/// speech/text/multimodal models.
pub async fn list_gemini_models(api_key: &str) -> Result<Vec<String>> {
    let key = api_key.trim();
    if key.is_empty() {
        return Err(anyhow!("Gemini API key is empty"));
    }
    let url = format!("{GEMINI_BASE_URL}/models?pageSize=200&key={key}");
    let resp = shared_client()
        .get(&url)
        .send()
        .await
        .context("GET Gemini /v1beta/models")?;
    if !resp.status().is_success() {
        let status = resp.status();
        let body = resp.text().await.unwrap_or_default();
        return Err(anyhow!("Gemini rejected key ({status}): {body}"));
    }
    let body = resp.text().await.context("reading Gemini models body")?;
    parse_gemini_models_json(&body)
}

fn parse_gemini_models_json(body: &str) -> Result<Vec<String>> {
    let val: serde_json::Value =
        serde_json::from_str(body).context("parsing Gemini /v1beta/models JSON")?;
    let arr = val["models"]
        .as_array()
        .ok_or_else(|| anyhow!("Gemini response missing 'models' array"))?;
    let mut out = Vec::new();
    for entry in arr {
        let Some(name) = entry["name"].as_str() else {
            continue;
        };
        let methods = entry["supportedGenerationMethods"].as_array();
        let supports_gen = methods
            .map(|ms| {
                ms.iter()
                    .any(|m| m.as_str() == Some("generateContent"))
            })
            .unwrap_or(false);
        if !supports_gen {
            continue;
        }
        let id = name.strip_prefix("models/").unwrap_or(name).trim();
        let lower = id.to_ascii_lowercase();
        // Exclude non-dictation specialized endpoints.
        if lower.contains("embedding")
            || lower.contains("imagen")
            || lower.contains("veo")
            || lower.contains("aqa")
            || lower.contains("-tts")
            || lower.contains("robotics")
            || lower.contains("computer-use")
        {
            continue;
        }
        if !out.iter().any(|x| x == id) {
            out.push(id.to_string());
        }
    }
    out.sort();
    Ok(out)
}

fn infer_live_tier(provider: &str, id: &str) -> &'static str {
    let l = id.to_ascii_lowercase();
    if migrate_legacy_model(provider, id).is_some() {
        return "deprecated";
    }
    match provider {
        "cerebras" => "trial",
        "gemini" => {
            if l.contains("carbon") || l.contains("neon") || l.contains("-pro") || l.contains("argon")
            {
                "paid"
            } else {
                "free"
            }
        }
        _ => "free",
    }
}

fn infer_live_category(provider: &str, id: &str) -> &'static str {
    let l = id.to_ascii_lowercase();
    if l.contains("whisper") || l.contains("transcribe") {
        "stt"
    } else if provider == "gemini" && (l.contains("flash") || l.contains("hydrogen")) {
        "multimodal"
    } else {
        "llm"
    }
}

fn should_skip_groq_live_id(id: &str) -> bool {
    let l = id.to_ascii_lowercase();
    l.contains("prompt-guard") || l.contains("safeguard") || l.contains("orpheus")
}

/// Refreshes the cached model registry against live APIs for every configured key
/// (Gemini, Groq, Cerebras) and persists `model_registry.json`.
pub async fn refresh_registry(cfg: &Config) -> ModelRegistrySnapshot {
    let mut models = curated_models();
    let mut status = RegistrySourceStatus::default();
    let mut errors: Vec<String> = Vec::new();

    let gemini_key = cfg.gemini_api_key.trim().to_string();
    let groq_key = cfg.groq_api_key.trim().to_string();
    let cerebras_key = cfg.cerebras_api_key.trim().to_string();

    let (gem_res, groq_res, cer_res) = tokio::join!(
        async {
            if gemini_key.is_empty() {
                None
            } else {
                Some(list_gemini_models(&gemini_key).await)
            }
        },
        async {
            if groq_key.is_empty() {
                None
            } else {
                Some(crate::groq::list_groq_models(&groq_key).await)
            }
        },
        async {
            if cerebras_key.is_empty() {
                None
            } else {
                Some(crate::groq::list_cerebras_models(&cerebras_key).await)
            }
        }
    );

    if let Some(res) = gem_res {
        match res {
            Ok(ids) => {
                status.gemini_live = true;
                merge_live_ids(&mut models, "gemini", &ids);
            }
            Err(e) => errors.push(format!("Gemini: {e:#}")),
        }
    }
    if let Some(res) = groq_res {
        match res {
            Ok(ids) => {
                status.groq_live = true;
                let filtered: Vec<String> = ids
                    .into_iter()
                    .filter(|id| !should_skip_groq_live_id(id))
                    .collect();
                merge_live_ids(&mut models, "groq", &filtered);
            }
            Err(e) => errors.push(format!("Groq: {e:#}")),
        }
    }
    if let Some(res) = cer_res {
        match res {
            Ok(ids) => {
                status.cerebras_live = true;
                merge_live_ids(&mut models, "cerebras", &ids);
            }
            Err(e) => errors.push(format!("Cerebras: {e:#}")),
        }
    }

    if !errors.is_empty() {
        status.last_error = Some(errors.join(" | "));
    }

    let snap = ModelRegistrySnapshot {
        models,
        updated_at: Some(now_unix()),
        source_status: status,
    };
    if let Err(e) = save_registry_snapshot(&snap) {
        tracing::warn!("model_registry: failed to save cache: {e:#}");
    }
    snap
}

fn merge_live_ids(models: &mut Vec<ModelInfo>, provider: &str, live_ids: &[String]) {
    for m in models.iter_mut() {
        if m.provider == provider {
            m.is_live = live_ids.iter().any(|id| id.eq_ignore_ascii_case(&m.id));
        }
    }
    for id in live_ids {
        if migrate_legacy_model(provider, id).is_some() {
            continue;
        }
        if !models
            .iter()
            .any(|m| m.provider == provider && m.id.eq_ignore_ascii_case(id))
        {
            models.push(ModelInfo {
                id: id.clone(),
                provider: provider.to_string(),
                display_name: id.clone(),
                category: infer_live_category(provider, id).to_string(),
                tier: infer_live_tier(provider, id).to_string(),
                supports_bengali: !id.to_ascii_lowercase().contains("whisper"),
                supports_thinking: provider == "gemini"
                    && !id.to_ascii_lowercase().contains("transcribe"),
                recommended_for: Vec::new(),
                notes: "Discovered live from provider /models API.".into(),
                is_live: true,
                is_default: false,
            });
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn curated_catalog_excludes_retired_models_and_has_defaults() {
        let catalog = curated_models();
        for m in &catalog {
            assert!(
                migrate_legacy_model(&m.provider, &m.id).is_none(),
                "curated catalog must not list retired model {} / {}",
                m.provider,
                m.id
            );
        }
        assert!(catalog.iter().any(|m| m.id == "tinyasr:bn" && m.tier == "local"));
        assert!(catalog.iter().any(|m| m.id == "gemini-4-hydrogen" && m.tier == "free"));
        assert!(catalog.iter().any(|m| m.id == "gemini-4-neon" && m.tier == "paid"));
        assert!(catalog.iter().any(|m| m.id == "qwen/qwen3.8-27b" && m.provider == "groq"));
        assert!(catalog.iter().any(|m| m.id == "gpt-oss-120b" && m.provider == "cerebras"));
    }

    #[test]
    fn migrates_legacy_models_cleanly() {
        assert_eq!(
            migrate_legacy_model("groq", "llama-3.3-70b-versatile"),
            Some("qwen/qwen3.8-27b")
        );
        assert_eq!(
            migrate_legacy_model("gemini", "gemini-2.5-flash"),
            Some("gemini-3.5-flash-lite")
        );
        assert_eq!(
            migrate_legacy_model("gemini", "gemini-2.5-pro"),
            Some("gemini-3.8-flash")
        );
        assert_eq!(migrate_legacy_model("gemini", "gemini-3.8-flash"), None);
    }

    #[test]
    fn parses_gemini_models_json_and_filters_non_dictation() {
        let sample = r#"{
            "models": [
                {"name": "models/gemini-3.5-transcribe", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-4-hydrogen", "supportedGenerationMethods": ["generateContent", "countTokens"]},
                {"name": "models/text-embedding-004", "supportedGenerationMethods": ["embedContent"]},
                {"name": "models/gemini-embedding-exp", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-tts", "supportedGenerationMethods": ["generateContent"]}
            ]
        }"#;
        let ids = parse_gemini_models_json(sample).unwrap();
        assert_eq!(ids, vec!["gemini-3.5-transcribe", "gemini-4-hydrogen"]);
    }

    #[test]
    fn recommendations_match_bengali_vs_english() {
        let bn = recommend_stt_for_language("bn-IN", true, true, true);
        assert_eq!(bn[0].provider, "tinyasr");
        assert_eq!(bn[0].status, "ready");
        assert!(bn[0].recommended);
        assert!(!bn[3].recommended);
        assert!(bn[3].warning.is_some());

        let en = recommend_stt_for_language("en", true, true, true);
        assert_eq!(en[0].provider, "groq");
        assert!(en[0].recommended);
        assert_eq!(en[2].provider, "tinyasr");
        assert_eq!(en[2].status, "unsupported_pack");
    }
}
