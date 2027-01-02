// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

// Swaralipi on Android (and eventually iOS).
//
// Phase 1: Tauri app that boots, opens the WebView, loads dist/index.html.
// Phase 2: stubbed the mount-time invoke commands so the loading screen
// advances to actual UI.
// Phase 3 (this): stub every command the React shell calls when the
// user navigates between dashboard pages, so each view renders its
// empty state cleanly instead of erroring in the console. Read
// commands return empty Vecs / zeroed shapes; mutating commands are
// no-ops; expensive commands (transforms, Groq round-trips) return an
// "not supported on Android yet" error that the UI already handles.
//
// Every stub is replaced with a real implementation as the
// corresponding feature lands on mobile — most of that work is in the
// floating-bubble overlay + AccessibilityService path, not the
// dashboard, so these stubs may stay in place for a while.
//
// What's deliberately NOT here:
//   - cpal-based audio capture (replaced by Kotlin AudioRecord + JNI)
//   - tauri-plugin-global-shortcut (no global hotkeys on Android)
//   - tauri-plugin-single-instance (Android process model handles this)
//   - tray icon / overlay window / hover-watcher (different on mobile)
//   - hotkey orchestrator, dictation pipeline (pulled in once audio
//     bridge is in place)

mod config;
mod db;
mod gemini;
mod groq;
mod local_asr;
mod model_config;
mod model_manager;
mod model_registry;
pub mod opus_encoder;
pub mod webdav;

use tauri::Emitter;

use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};
use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use config::Config;
use serde_json::{json, Value};
use tauri::Manager;

static REGEX_CACHE: OnceLock<db::RegexCache> = OnceLock::new();
static LIVE_LOCAL_SESSION: OnceLock<Mutex<Option<local_asr::LiveSessionHandle>>> = OnceLock::new();
static IDLE_REAPER_STARTED: OnceLock<()> = OnceLock::new();
static LEGACY_JSON_MIGRATED: OnceLock<()> = OnceLock::new();

fn regex_cache() -> &'static db::RegexCache {
    REGEX_CACHE.get_or_init(db::RegexCache::new)
}

fn live_session_slot() -> &'static Mutex<Option<local_asr::LiveSessionHandle>> {
    LIVE_LOCAL_SESSION.get_or_init(|| Mutex::new(None))
}

fn spawn_idle_model_reaper() {
    if IDLE_REAPER_STARTED.set(()).is_err() {
        return;
    }
    std::thread::Builder::new()
        .name("tinyasr-idle-reaper".to_string())
        .spawn(|| loop {
            std::thread::sleep(Duration::from_secs(30));
            let cfg = config::load();
            if cfg.tinyasr_idle_unload_secs > 0 {
                local_asr::unload_if_idle(Duration::from_secs(cfg.tinyasr_idle_unload_secs));
            }
        })
        .ok();
}

/// One-time idempotent migration from legacy Android JSON stores
/// (`context_modes.json`, `vocabulary_profiles.json`, `dictionary.json`,
/// `snippets.json`) into the single SQLite `swaralipi.db` source of truth.
/// Migrated files are renamed to `.migrated.bak` so deletions stay deleted.
fn ensure_legacy_json_migrated(app_dir: &std::path::Path, db: &db::Db) {
    if LEGACY_JSON_MIGRATED.get().is_some() {
        return;
    }
    let read_arr = |name: &str| -> Option<Vec<Value>> {
        let p = app_dir.join(name);
        if !p.exists() {
            return None;
        }
        let text = std::fs::read_to_string(&p).ok()?;
        serde_json::from_str::<Vec<Value>>(&text).ok()
    };
    let mark_migrated = |name: &str| {
        let src = app_dir.join(name);
        let dst = app_dir.join(format!("{name}.migrated.bak"));
        if src.exists() {
            let _ = std::fs::rename(src, dst);
        }
    };

    if let Some(modes) = read_arr("context_modes.json") {
        let existing = db::list_context_modes(db).unwrap_or_default();
        for m in modes {
            let name = m["name"].as_str().unwrap_or("").trim();
            if name.is_empty() || existing.iter().any(|e| e.name.eq_ignore_ascii_case(name)) {
                continue;
            }
            let icon = m["icon"].as_str().unwrap_or("⚡");
            let system_prompt = m["system_prompt"].as_str().unwrap_or("");
            let phase1 = m["default_phase1_mode"].as_str().unwrap_or("smart");
            let phase2_enabled = m["phase2_enabled"].as_bool().unwrap_or(true);
            let prov = m["phase2_provider"].as_str().unwrap_or("gemini");
            let raw_model = m["phase2_model"].as_str().unwrap_or("gemini-3.8-flash");
            let model = model_registry::migrate_legacy_model(prov, raw_model).unwrap_or(raw_model);
            let think = m["thinking_level"].as_str();
            let hotkey = m["hotkey"].as_str();
            let sort_order = m["sort_order"].as_i64().unwrap_or(0);
            let language = m["language"].as_str().unwrap_or("auto");
            let stt_provider = m["stt_provider"].as_str().unwrap_or("auto");
            let stt_model = m["stt_model"].as_str().unwrap_or("");
            let hybrid = m["hybrid_cleanup_enabled"].as_bool().unwrap_or(false);
            let app_patterns = m["app_patterns_json"].as_str().unwrap_or("[]");
            let _ = db::save_context_mode_full(
                db,
                None,
                name,
                icon,
                system_prompt,
                phase1,
                phase2_enabled,
                prov,
                model,
                think,
                hotkey,
                sort_order,
                language,
                stt_provider,
                stt_model,
                hybrid,
                app_patterns,
            );
        }
        mark_migrated("context_modes.json");
    }

    if let Some(profiles) = read_arr("vocabulary_profiles.json") {
        let existing = db::list_vocabulary_profiles(db).unwrap_or_default();
        for p in profiles {
            let name = p["name"].as_str().unwrap_or("").trim();
            if name.is_empty() || existing.iter().any(|e| e.name.eq_ignore_ascii_case(name)) {
                continue;
            }
            let desc = p["description"].as_str().unwrap_or("");
            let terms: Vec<String> = p["terms"]
                .as_array()
                .map(|arr| {
                    arr.iter()
                        .filter_map(|v| v.as_str().map(|s| s.to_string()))
                        .collect()
                })
                .unwrap_or_default();
            let is_active = p["is_active"].as_bool().unwrap_or(true);
            let _ = db::save_vocabulary_profile(db, None, name, desc, &terms, is_active);
        }
        mark_migrated("vocabulary_profiles.json");
    }

    if let Some(dict) = read_arr("dictionary.json") {
        let existing = db::list_dictionary(db).unwrap_or_default();
        for d in dict {
            let from = d["from_word"].as_str().unwrap_or("").trim();
            let to = d["to_word"].as_str().unwrap_or("").trim();
            if from.is_empty()
                || to.is_empty()
                || existing.iter().any(|e| e.from_word.eq_ignore_ascii_case(from))
            {
                continue;
            }
            let cs = d["case_sensitive"].as_bool().unwrap_or(false);
            let _ = db::add_dictionary_entry(db, from, to, cs);
        }
        mark_migrated("dictionary.json");
        regex_cache().invalidate_dictionary();
    }

    if let Some(snips) = read_arr("snippets.json") {
        let existing = db::list_snippets(db).unwrap_or_default();
        for s in snips {
            let trig = s["trigger"].as_str().unwrap_or("").trim();
            let exp = s["expansion"].as_str().unwrap_or("").trim();
            if trig.is_empty()
                || exp.is_empty()
                || existing.iter().any(|e| e.trigger.eq_ignore_ascii_case(trig))
            {
                continue;
            }
            let _ = db::add_snippet(db, trig, exp);
        }
        mark_migrated("snippets.json");
        regex_cache().invalidate_snippets();
    }

    let _ = LEGACY_JSON_MIGRATED.set(());
}

fn open_migrated_db(app: Option<&tauri::AppHandle>) -> Result<db::Db, String> {
    if let Some(a) = app {
        if let Ok(dir) = a.path().app_data_dir() {
            config::set_android_app_dir(dir.clone());
            let db = db::open().map_err(|e| format!("{e:#}"))?;
            ensure_legacy_json_migrated(&dir, &db);
            return Ok(db);
        }
    }
    let db = db::open().map_err(|e| format!("{e:#}"))?;
    if let Ok(dir) = config::config_dir() {
        ensure_legacy_json_migrated(&dir, &db);
    }
    Ok(db)
}

/// Where Swaralipi keeps mobile config on disk. Tauri's app_data_dir on
/// Android resolves to Context.getFilesDir() (i.e.
/// /data/data/com.swaralipi.app/files/), so reading the same path from
/// Kotlin via `filesDir` is the bridge that lets SwaralipiForegroundService
/// pick up the Groq API key the React Settings UI saves here.
const MOBILE_CONFIG_FILE: &str = "config.json";

fn mobile_config_defaults(mut cfg: Config) -> Config {
    // Privacy is acknowledged implicitly on mobile (no separate privacy
    // modal). Onboarding is deliberately NOT forced here: the React wizard
    // runs once on first launch — after the native permission screen —
    // and persists its completion via complete_onboarding.
    cfg.privacy_acknowledged = true;
    cfg
}

// ---------- Startup commands (App.jsx useEffect on mount) ----------

/// Reads the persisted config from app-private storage, applying the
/// mobile defaults (privacy acknowledged; onboarding driven by the real
/// persisted flag so the first-launch wizard runs exactly once).
#[tauri::command]
fn get_config(app: tauri::AppHandle) -> Config {
    if let Ok(dir) = app.path().app_data_dir() {
        config::set_android_app_dir(dir);
    }
    let mut cfg = read_config(&app).unwrap_or_default();
    if let Ok(db) = open_migrated_db(Some(&app)) {
        cfg.active_context_mode_id =
            db::resolve_active_context_mode_id(&db, cfg.active_context_mode_id);
    }
    mobile_config_defaults(cfg)
}

/// Writes the config as JSON to <app_data_dir>/config.json. The Kotlin
/// foreground service reads the same file to pick up the Groq API
/// key — no JNI needed because both sides agree on the path
/// (Android's Context.getFilesDir() == Tauri's app_data_dir on this
/// platform).
#[tauri::command]
fn save_config(app: tauri::AppHandle, mut new_cfg: Config) -> Result<(), String> {
    let dir = app.path().app_data_dir().map_err(|e| e.to_string())?;
    config::set_android_app_dir(dir.clone());
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    // Never allow a stale React snapshot to overwrite the authoritative SQLite active Context Mode.
    if let Ok(db) = open_migrated_db(Some(&app)) {
        new_cfg.active_context_mode_id =
            db::resolve_active_context_mode_id(&db, new_cfg.active_context_mode_id);
    }
    if local_asr::is_local_provider(&new_cfg.stt_provider)
        && model_manager::is_pack_installed(model_manager::BENGALI_PACK_ID)
    {
        local_asr::prewarm(model_manager::BENGALI_PACK_ID);
    } else if !local_asr::is_local_provider(&new_cfg.stt_provider) {
        local_asr::unload();
    }
    config::save(&new_cfg).map_err(|e| e.to_string())?;
    #[cfg(target_os = "android")]
    {
        let _ = jni_bridge::call_main_activity_static("refreshFloatingBubble");
    }
    let _ = app.emit(
        "config-changed",
        json!({
            "language": new_cfg.language,
            "stt_provider": new_cfg.stt_provider,
            "active_context_mode_id": new_cfg.active_context_mode_id,
            "android_live_typing": new_cfg.android_live_typing,
            "overlay_opacity": new_cfg.overlay_opacity,
            "overlay_size": new_cfg.overlay_size,
            "floating_bubble_enabled": new_cfg.floating_bubble_enabled,
        }),
    );
    Ok(())
}

fn read_config(app: &tauri::AppHandle) -> Option<Config> {
    let dir = app.path().app_data_dir().ok()?;
    config::set_android_app_dir(dir.clone());
    let path = dir.join(MOBILE_CONFIG_FILE);
    if !path.exists() {
        return None;
    }
    let text = std::fs::read_to_string(&path).ok()?;
    let cfg = serde_json::from_str::<Config>(&text).ok()?;
    // Sweeps a stale/retired chat_model (e.g. a Groq model decommissioned
    // after this config was saved) onto the current default, same as
    // desktop's config::load() and the Kotlin bubble's chatModel(). Without
    // this, the dashboard's Groq calls (Insights voice profile, Transforms)
    // kept leading with a dead model and failing outright.
    Some(config::migrate(cfg))
}

/// Autostart on Android is governed by the BOOT_COMPLETED broadcast,
/// not the Tauri autostart plugin. Always returns false for now.
#[tauri::command]
fn get_autostart() -> Result<bool, String> {
    Ok(false)
}

#[tauri::command]
fn set_autostart(_enabled: bool) -> Result<(), String> {
    Ok(())
}

/// Tray doesn't exist on Android — there's a foreground service
/// notification instead (added with the floating bubble work).
#[tauri::command]
fn set_tray_visible(_visible: bool) -> Result<(), String> {
    Ok(())
}

// ---------- Home + Insights (read-only stats) ----------

/// One JSON object per line, appended by the Kotlin foreground service
/// after each successful transcription (see recordHistory). File-as-IPC,
/// same pattern as config.json.
const HISTORY_FILE: &str = "history.jsonl";

fn history_rows(app: &tauri::AppHandle) -> Vec<Value> {
    if let Ok(db) = db::open() {
        let conn = db.lock();
        let _ = db::sync_legacy_dictations_from_recordings(&conn);
        let list: Vec<Value> = {
            if let Ok(mut stmt) = conn.prepare(
                "SELECT ts, raw_text, cleaned_text, mode, language, foreground_app, duration_ms, word_count, fix_count
                 FROM dictations
                 ORDER BY ts ASC",
            ) {
                if let Ok(rows) = stmt.query_map([], |row| {
                    Ok(json!({
                        "ts": row.get::<_, i64>(0)?,
                        "raw_text": row.get::<_, String>(1)?,
                        "cleaned_text": row.get::<_, String>(2)?,
                        "mode": row.get::<_, String>(3)?,
                        "language": row.get::<_, String>(4)?,
                        "foreground_app": row.get::<_, Option<String>>(5)?,
                        "duration_ms": row.get::<_, i64>(6)?,
                        "word_count": row.get::<_, i64>(7)?,
                        "fix_count": row.get::<_, i64>(8)?,
                    }))
                }) {
                    rows.filter_map(|r| r.ok()).collect()
                } else {
                    Vec::new()
                }
            } else {
                Vec::new()
            }
        };
        if !list.is_empty() {
            return list;
        }
    }

    let Ok(dir) = app.path().app_data_dir() else { return Vec::new() };
    let Ok(text) = std::fs::read_to_string(dir.join(HISTORY_FILE)) else { return Vec::new() };
    text.lines()
        .filter_map(|l| serde_json::from_str::<Value>(l).ok())
        .collect()
}

#[tauri::command]
fn get_home_stats() -> Result<db::HomeStats, String> {
    let db = db::open().map_err(|e| format!("{e:#}"))?;
    db::home_stats(&db).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
fn get_recent_dictations(app: tauri::AppHandle, limit: u32, offset: u32) -> Vec<Value> {
    let rows = history_rows(&app);
    rows.iter()
        .rev() // newest first
        .skip(offset as usize)
        .take(limit as usize)
        .map(|r| {
            json!({
                // ts doubles as the row's stable id — history.jsonl has no
                // dedicated id field (unlike desktop's SQLite autoincrement),
                // and a full dictation pipeline (STT + cleanup round-trip)
                // can't realistically complete twice within the same
                // second, so this is unique in practice. A read-time
                // position (offset+i) would shift under any delete/insert,
                // silently pointing a later delete_dictation at the wrong
                // row once the list had moved.
                "id": r["ts"].as_i64().unwrap_or(0),
                "ts": r["ts"],
                "cleaned_text": r["cleaned_text"],
                "foreground_app": r.get("foreground_app").cloned().unwrap_or(Value::Null),
                "mode": r.get("mode").cloned().unwrap_or(json!("clean")),
                "word_count": r["word_count"],
            })
        })
        .collect()
}

/// Removes the history.jsonl row whose ts matches [id] (see
/// get_recent_dictations for why ts is used as the row id) and rewrites the
/// file without it. Errors if the app_data_dir can't be resolved; a missing
/// id (already deleted, e.g. a stale UI list) is a silent no-op rather than
/// an error, matching desktop's DELETE-affects-zero-rows behavior.
#[tauri::command]
fn delete_dictation(app: tauri::AppHandle, id: i64) -> Result<(), String> {
    if let Ok(db) = open_migrated_db(Some(&app)) {
        let _ = db::delete_dictation(&db, id);
    }
    // Also clean any legacy history.jsonl row if present.
    if let Ok(dir) = app.path().app_data_dir() {
        let hist_path = dir.join(HISTORY_FILE);
        if hist_path.exists() {
            if let Ok(text) = std::fs::read_to_string(&hist_path) {
                let kept: Vec<&str> = text
                    .lines()
                    .filter(|l| {
                        serde_json::from_str::<Value>(l)
                            .ok()
                            .and_then(|v| v["ts"].as_i64())
                            != Some(id)
                    })
                    .collect();
                let mut out = kept.join("\n");
                if !kept.is_empty() {
                    out.push('\n');
                }
                let _ = std::fs::write(hist_path, out);
            }
        }
    }
    Ok(())
}

// ---------- File-backed stores (transforms, dictionary) ----------
//
// Desktop keeps these in SQLite; the mobile build doesn't pull in rusqlite,
// so each list is a JSON array on disk next to config.json / history.jsonl
// (the same app_data_dir file-as-IPC pattern). Seeded from defaults on
// first run — but only when the file is ABSENT, so deleting every entry
// stays deleted instead of respawning the seeds.

const TRANSFORMS_FILE: &str = "transforms.json";
const DICTIONARY_FILE: &str = "dictionary.json";

fn now_secs() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

fn read_json_array(app: &tauri::AppHandle, file: &str) -> Vec<Value> {
    let Ok(dir) = app.path().app_data_dir() else { return Vec::new() };
    match std::fs::read_to_string(dir.join(file)) {
        Ok(text) => serde_json::from_str::<Vec<Value>>(&text).unwrap_or_default(),
        Err(_) => Vec::new(),
    }
}

fn write_json_array(app: &tauri::AppHandle, file: &str, rows: &[Value]) -> Result<(), String> {
    let dir = app.path().app_data_dir().map_err(|e| e.to_string())?;
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let json = serde_json::to_string_pretty(rows).map_err(|e| e.to_string())?;
    std::fs::write(dir.join(file), json).map_err(|e| e.to_string())
}

fn next_id(rows: &[Value]) -> i64 {
    rows.iter().filter_map(|r| r["id"].as_i64()).max().unwrap_or(0) + 1
}

const VOICE_FILE: &str = "voice.json";

fn read_json_object(app: &tauri::AppHandle, file: &str) -> Option<Value> {
    let dir = app.path().app_data_dir().ok()?;
    let text = std::fs::read_to_string(dir.join(file)).ok()?;
    serde_json::from_str::<Value>(&text).ok()
}

fn write_json_object(app: &tauri::AppHandle, file: &str, obj: &Value) -> Result<(), String> {
    let dir = app.path().app_data_dir().map_err(|e| e.to_string())?;
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let json = serde_json::to_string_pretty(obj).map_err(|e| e.to_string())?;
    std::fs::write(dir.join(file), json).map_err(|e| e.to_string())
}

// Overlay runtime state shared with the Kotlin side (file-as-IPC, same as
// history/dictionary). Kept OUT of config.json so it isn't clobbered by the
// React settings save, which overwrites the whole config object. Holds the
// snooze deadline: `snoozed_until` is a unix-seconds timestamp (0 = active).
const OVERLAY_FILE: &str = "overlay.json";

/// Seconds-since-epoch until which the overlay bubble is snoozed (0/none if
/// not snoozed). The Kotlin service writes this when the user drops the bubble
/// on the snooze target; the Settings page reads it to show the state.
#[tauri::command]
fn get_overlay_snoozed_until(app: tauri::AppHandle) -> i64 {
    read_json_object(&app, OVERLAY_FILE)
        .and_then(|v| v.get("snoozed_until").and_then(Value::as_i64))
        .unwrap_or(0)
}

/// Resume the overlay immediately — clears any active snooze so the bubble
/// reappears the next time the user focuses a text field. Wired to the
/// "Resume now" button in Settings → Overlay.
#[tauri::command]
fn resume_overlay(app: tauri::AppHandle) -> Result<(), String> {
    write_json_object(&app, OVERLAY_FILE, &json!({ "snoozed_until": 0 }))
}

/// Groq reasoning models add latency + burn tokens unless disabled. Mirrors
/// desktop's `groq::reasoning_effort_for`, kept inline so the mobile build
/// stays independent of the desktop groq module: qwen fully disables reasoning
/// ("none"); gpt-oss accepts only low/medium/high (use "low"); others omit it.
fn reasoning_effort_for(model: &str) -> Option<&'static str> {
    if model.starts_with("qwen/") {
        Some("none")
    } else if model.starts_with("openai/gpt-oss") {
        Some("low")
    } else {
        None
    }
}

/// One-shot Groq chat completion. Mirrors `groq::chat` on desktop but kept
/// inline so the mobile build doesn't pull the whole desktop groq module.
/// Hard cap on attempts (1 initial + 3 retries) before giving up on a
/// rate-limited or transiently-failing Groq chat request. Mirrors groq.rs
/// (desktop), which mobile.rs otherwise deliberately doesn't import — kept
/// self-contained here for the same reason as the rest of this file.
const MOBILE_CHAT_MAX_ATTEMPTS: u32 = 4;

/// How long to wait before the next attempt: the server's `Retry-After`
/// header (seconds) if present, else exponential backoff (2s, 4s, 8s…)
/// capped at 30s.
fn mobile_retry_wait_secs(resp: &reqwest::Response, attempt: u32) -> u64 {
    if let Some(secs) = resp
        .headers()
        .get(reqwest::header::RETRY_AFTER)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.trim().parse::<u64>().ok())
    {
        return secs.clamp(1, 30);
    }
    2u64.saturating_pow(attempt).min(30)
}

async fn groq_chat(
    api_key: &str,
    model: &str,
    system: &str,
    user: &str,
    temperature: f32,
) -> Result<String, String> {
    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(30))
        .build()
        .map_err(|e| format!("HTTP client init failed: {e}"))?;
    let mut body = json!({
        "model": model,
        "temperature": temperature,
        "messages": [
            { "role": "system", "content": system },
            { "role": "user", "content": user },
        ],
    });
    if let Some(effort) = reasoning_effort_for(model) {
        body["reasoning_effort"] = json!(effort);
    }

    // Retry on 429 (rate limit) and 5xx with backoff, honoring Retry-After —
    // previously this was a single bare attempt, so any rate limit (or a
    // stale/retired model still in the config, see read_config's migrate
    // call) surfaced the raw Groq error straight to the Insights UI.
    let mut attempt = 0u32;
    let resp = loop {
        attempt += 1;
        let resp = client
            .post("https://api.groq.com/openai/v1/chat/completions")
            .bearer_auth(api_key)
            .json(&body)
            .send()
            .await
            .map_err(|e| format!("Network error: {e}"))?;
        let status = resp.status();
        if (status.as_u16() == 429 || status.is_server_error()) && attempt < MOBILE_CHAT_MAX_ATTEMPTS {
            let wait = mobile_retry_wait_secs(&resp, attempt);
            tokio::time::sleep(std::time::Duration::from_secs(wait)).await;
            continue;
        }
        break resp;
    };

    if !resp.status().is_success() {
        let status = resp.status();
        let text = resp.text().await.unwrap_or_default();
        if status.as_u16() == 429 {
            return Err(
                "The API is rate-limited right now. Wait a few seconds and try again.".to_string(),
            );
        }
        return Err(format!("Groq error ({status}): {text}"));
    }
    let v: Value = resp.json().await.map_err(|e| format!("parse error: {e}"))?;
    v["choices"][0]["message"]["content"]
        .as_str()
        .map(|s| s.to_string())
        .ok_or_else(|| "Groq returned an empty response".to_string())
}

/// Transform/cleanup model fallback chain, primary-first — mirrors desktop's
/// groq.rs CLEANUP_FALLBACK.
const CHAT_FALLBACK: &[&str] = &["qwen/qwen3.8-27b", "openai/gpt-oss-20b", "openai/gpt-oss-120b"];

/// Chat completion with model fallthrough: try the primary (chat_model), then
/// cached model_config chain, then CHAT_FALLBACK (deduped).
async fn groq_chat_chain(
    api_key: &str,
    primary: &str,
    system: &str,
    user: &str,
    temperature: f32,
) -> Result<String, String> {
    let remote = model_config::cached_cleanup_chain();
    let mut chain: Vec<String> = Vec::new();
    let p = primary.trim();
    if !p.is_empty() {
        chain.push(p.to_string());
    }
    if let Some(rc) = remote {
        for m in rc {
            if !chain.iter().any(|c| c == &m) {
                chain.push(m);
            }
        }
    }
    for &m in CHAT_FALLBACK {
        if !chain.iter().any(|c| c == m) {
            chain.push(m.to_string());
        }
    }
    let mut last_err = "no models in the fallback chain".to_string();
    for model in &chain {
        match groq_chat(api_key, model, system, user, temperature).await {
            Ok(out) => return Ok(out),
            Err(e) => last_err = e,
        }
    }
    Err(last_err)
}

/// Read a store, or seed + persist it if the file doesn't exist yet.
/// Keyed on file existence (not emptiness) so an emptied list stays empty.
fn load_store(app: &tauri::AppHandle, file: &str, seed: impl FnOnce() -> Vec<Value>) -> Vec<Value> {
    let absent = app
        .path()
        .app_data_dir()
        .ok()
        .map(|d| !d.join(file).exists())
        .unwrap_or(true);
    if absent {
        let seeded = seed();
        let _ = write_json_array(app, file, &seeded);
        seeded
    } else {
        read_json_array(app, file)
    }
}

/// Days-since-epoch → (year, month, day). Howard Hinnant's civil-from-days
/// algorithm — lets us bucket history by calendar month/day without pulling
/// a date crate into the mobile build.
fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = (if z >= 0 { z } else { z - 146_096 }) / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = (if mp < 10 { mp + 3 } else { mp - 9 }) as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

/// Same coarse WPM → percentile buckets the desktop uses (db.rs), so the
/// gauge reads identically across platforms.
fn wpm_percentile_estimate(wpm: f64) -> f64 {
    if wpm >= 200.0 { 0.1 }
    else if wpm >= 150.0 { 1.0 }
    else if wpm >= 120.0 { 5.0 }
    else if wpm >= 100.0 { 20.0 }
    else if wpm >= 80.0 { 50.0 }
    else if wpm >= 60.0 { 75.0 }
    else { 90.0 }
}

/// Real usage stats computed from history.jsonl (the same file Home reads).
/// Matches `db::UsageStats` shape. Fix counts stay 0 — mobile doesn't track
/// per-dictation fixes yet — and app_usage stays empty (the React Insights
/// page hides the "Desktop usage" panel on Android).
#[tauri::command]
fn get_insights_usage(app: tauri::AppHandle) -> Value {
    let rows = history_rows(&app);
    let now = now_secs();
    let today = now.div_euclid(86_400);

    let total_words: i64 = rows.iter().map(|r| r["word_count"].as_i64().unwrap_or(0)).sum();
    // fix_count per row is a raw-vs-final word-level diff (SwaralipiForegroundService
    // countFixes), same meaning as desktop's count_fixes — it folds in the
    // Cleanup LLM's edits together with dictionary substitutions. Split back
    // out below via dictionary_fixes (summed from dictionary.json hit_count,
    // same shape as desktop's SQL), mirroring db.rs::usage_stats exactly.
    let total_fixes: i64 = rows.iter().map(|r| r["fix_count"].as_i64().unwrap_or(0)).sum();
    let dictionary_fixes: i64 = open_migrated_db(Some(&app))
        .ok()
        .and_then(|db| db::list_dictionary(&db).ok())
        .map(|list| list.iter().map(|e| e.hit_count).sum())
        .unwrap_or(0);
    let ai_fixes = (total_fixes - dictionary_fixes).max(0);

    // WPM over the last 7 days — same window Home uses.
    let cutoff = now - 7 * 86_400;
    let (mut words_7d, mut ms_7d) = (0i64, 0i64);
    for r in &rows {
        if r["ts"].as_i64().unwrap_or(0) >= cutoff {
            words_7d += r["word_count"].as_i64().unwrap_or(0);
            ms_7d += r["duration_ms"].as_i64().unwrap_or(0);
        }
    }
    let wpm = if ms_7d > 0 { words_7d as f64 / (ms_7d as f64 / 60_000.0) } else { 0.0 };

    // Month-over-month words, by real calendar month.
    let (cy, cm, _) = civil_from_days(today);
    let (py, pm) = if cm == 1 { (cy - 1, 12) } else { (cy, cm - 1) };
    let (mut words_this_month, mut words_last_month) = (0i64, 0i64);
    for r in &rows {
        let (y, m, _) = civil_from_days(r["ts"].as_i64().unwrap_or(0).div_euclid(86_400));
        let w = r["word_count"].as_i64().unwrap_or(0);
        if y == cy && m == cm {
            words_this_month += w;
        } else if y == py && m == pm {
            words_last_month += w;
        }
    }
    let mom_change_pct = if words_last_month > 0 {
        Some((words_this_month - words_last_month) as f64 / words_last_month as f64 * 100.0)
    } else if words_this_month > 0 {
        None
    } else {
        Some(0.0)
    };

    // Streaks — distinct UTC days with at least one dictation.
    let mut days: Vec<i64> = rows
        .iter()
        .filter_map(|r| r["ts"].as_i64())
        .map(|ts| ts.div_euclid(86_400))
        .collect();
    days.sort_unstable();
    days.dedup();
    let mut day_streak = 0i64;
    while days.binary_search(&(today - day_streak)).is_ok() {
        day_streak += 1;
    }
    let (mut longest_streak, mut cur, mut prev) = (0i64, 0i64, None::<i64>);
    for &d in &days {
        cur = if prev == Some(d - 1) { cur + 1 } else { 1 };
        if cur > longest_streak {
            longest_streak = cur;
        }
        prev = Some(d);
    }

    // Heatmap: last 90 days as {date, count}. React keys by date string, so
    // order doesn't matter.
    let mut counts: std::collections::HashMap<i64, i64> = std::collections::HashMap::new();
    for r in &rows {
        *counts
            .entry(r["ts"].as_i64().unwrap_or(0).div_euclid(86_400))
            .or_insert(0) += 1;
    }
    let heatmap: Vec<Value> = (0..90)
        .map(|i| {
            let d = today - i;
            let (y, m, day) = civil_from_days(d);
            json!({
                "date": format!("{:04}-{:02}-{:02}", y, m, day),
                "count": counts.get(&d).copied().unwrap_or(0),
            })
        })
        .collect();

    json!({
        "wpm": wpm,
        "wpm_percentile": wpm_percentile_estimate(wpm),
        "total_words": total_words,
        "words_this_month": words_this_month,
        "words_last_month": words_last_month,
        "mom_change_pct": mom_change_pct,
        "total_fixes": total_fixes,
        "ai_fixes": ai_fixes,
        "dictionary_fixes": dictionary_fixes,
        "day_streak": day_streak,
        "longest_streak": longest_streak,
        "total_apps_used": 0,
        "app_usage": [],
        "heatmap": heatmap,
    })
}

/// Matches `db::VoiceStats` shape. The narrative fields stay null (the
/// Groq-generated voice profile isn't wired on mobile yet), but total_words
/// and has_api_key come from real state so the "Your Voice" tab shows the
/// correct "dictate N more words to unlock" progress instead of a dead 0.
#[tauri::command]
fn voice_stats_value(app: &tauri::AppHandle) -> Value {
    let rows = history_rows(app);
    let total_words: i64 = rows.iter().map(|r| r["word_count"].as_i64().unwrap_or(0)).sum();
    let has_api_key = read_config(app).map(|c| c.has_api_key()).unwrap_or(false);

    // Newest-first, capped at 500 — same recency window desktop's
    // pull_cleaned_texts/pull_text_pairs use (db.rs) for the word-frequency
    // stats below. history.jsonl is written oldest-line-first.
    let recent: Vec<&Value> = rows.iter().rev().take(500).collect();
    let texts: Vec<String> = recent
        .iter()
        .filter_map(|r| r["cleaned_text"].as_str())
        .map(|s| s.to_string())
        .collect();
    let pairs: Vec<(String, String)> = recent
        .iter()
        .filter_map(|r| Some((r["raw_text"].as_str()?.to_string(), r["cleaned_text"].as_str()?.to_string())))
        .collect();

    let most_used_word = top_meaningful_word(&texts);
    let most_corrected_word = top_corrected_word(&pairs);
    let catchphrase = top_catchphrase(&texts);

    // Peak (day-of-week, hour) bucket across all history. Rows written after
    // this fix carry real local "dow"/"hour" (SwaralipiForegroundService::
    // recordHistory, via the JVM's timezone database); older rows fall back
    // to a UTC-derived bucket from `ts` so they still count rather than
    // vanishing from the stat.
    let bucket_for = |r: &Value| -> Option<(i64, i64)> {
        let ts = r["ts"].as_i64()?;
        let dow = r.get("dow").and_then(|v| v.as_i64())
            .unwrap_or_else(|| (ts.div_euclid(86_400) + 4).rem_euclid(7));
        let hour = r.get("hour").and_then(|v| v.as_i64())
            .unwrap_or_else(|| ts.rem_euclid(86_400) / 3_600);
        Some((dow, hour))
    };
    let mut bucket_counts: std::collections::HashMap<(i64, i64), i64> = std::collections::HashMap::new();
    for r in &rows {
        if let Some(b) = bucket_for(r) {
            *bucket_counts.entry(b).or_insert(0) += 1;
        }
    }
    let peak_bucket = bucket_counts.into_iter().max_by_key(|(_, n)| *n).map(|(b, _)| b);

    let (peak_day_name, peak_hour_label, peak_app, peak_app_category) = match peak_bucket {
        Some((dow, hour)) => {
            let mut app_counts: std::collections::HashMap<String, i64> = std::collections::HashMap::new();
            for r in &rows {
                if bucket_for(r) != Some((dow, hour)) {
                    continue;
                }
                if let Some(a) = r["foreground_app"].as_str() {
                    *app_counts.entry(a.to_string()).or_insert(0) += 1;
                }
            }
            let peak_app = app_counts.into_iter().max_by_key(|(_, n)| *n).map(|(a, _)| a);
            let peak_app_category = peak_app.as_deref().map(|a| categorize_app_mobile(a).to_string());
            (Some(day_name(dow).to_string()), Some(format_hour(hour)), peak_app, peak_app_category)
        }
        None => (None, None, None, None),
    };

    let voice = read_json_object(app, VOICE_FILE);
    let field = |k: &str| {
        voice
            .as_ref()
            .and_then(|v| v[k].as_str())
            .filter(|s| !s.is_empty())
            .map(|s| s.to_string())
    };
    let last_generated_at = voice.as_ref().and_then(|v| v["last_generated_at"].as_i64());
    let words_at_gen = voice.as_ref().and_then(|v| v["words_at_gen"].as_i64()).unwrap_or(0);
    let words_since = (total_words - words_at_gen).max(0);

    json!({
        "most_used_word": most_used_word,
        "most_corrected_word": most_corrected_word,
        "catchphrase": catchphrase,
        "peak_day_name": peak_day_name,
        "peak_hour_label": peak_hour_label,
        "peak_app": peak_app,
        "peak_app_category": peak_app_category,
        "voice_narrative": field("voice_narrative"),
        "peak_narrative": field("peak_narrative"),
        "last_generated_at": last_generated_at,
        "words_since_last_gen": words_since,
        "min_words_to_refresh": 200,
        "total_words": total_words,
        "has_api_key": has_api_key,
    })
}

// ---------- Local voice-profile stats (ported from db.rs, JSON instead of
// SQL — mobile has no SQLite dependency; see the module doc comment) ----------

const VOICE_STOP_WORDS: &[&str] = &[
    "the", "a", "an", "and", "or", "but", "is", "are", "was", "were", "be", "been",
    "being", "have", "has", "had", "do", "does", "did", "will", "would", "could",
    "should", "may", "might", "must", "shall", "can", "of", "in", "on", "at", "to",
    "for", "with", "by", "from", "up", "about", "into", "through", "during", "before",
    "after", "above", "below", "between", "i", "you", "he", "she", "it", "we", "they",
    "me", "him", "her", "us", "them", "my", "your", "his", "its", "our", "their",
    "this", "that", "these", "those", "what", "which", "who", "whom", "whose", "where",
    "when", "why", "how", "all", "each", "every", "both", "few", "more", "most",
    "other", "some", "such", "no", "not", "only", "own", "same", "so", "than", "too",
    "very", "just", "as", "if", "any", "yes", "well", "okay", "ok", "yeah", "im",
    "youre", "theyre", "weve", "ive", "dont", "doesnt", "didnt", "wont", "cant",
    "isnt", "arent", "wasnt", "werent", "thats", "theres", "heres", "let", "lets",
    "go", "going", "get", "got", "really", "actually", "basically", "kind", "sort",
];

fn voice_tokenize_words(text: &str) -> Vec<String> {
    text.split(|c: char| !c.is_alphanumeric() && c != '\'')
        .filter(|w| !w.is_empty())
        .map(|w| w.to_lowercase())
        .collect()
}

fn voice_is_meaningful(word: &str) -> bool {
    word.len() > 2 && !VOICE_STOP_WORDS.contains(&word)
}

fn top_meaningful_word(texts: &[String]) -> Option<String> {
    let mut counts: std::collections::HashMap<String, i64> = std::collections::HashMap::new();
    for text in texts {
        for tok in voice_tokenize_words(text) {
            if voice_is_meaningful(&tok) {
                *counts.entry(tok).or_insert(0) += 1;
            }
        }
    }
    counts.into_iter().max_by_key(|(_, n)| *n).map(|(w, _)| w)
}

fn top_corrected_word(pairs: &[(String, String)]) -> Option<String> {
    let mut counts: std::collections::HashMap<String, i64> = std::collections::HashMap::new();
    for (raw, cleaned) in pairs {
        let raw_set: std::collections::HashSet<String> = voice_tokenize_words(raw).into_iter().collect();
        let cleaned_set: std::collections::HashSet<String> = voice_tokenize_words(cleaned).into_iter().collect();
        for token in raw_set.difference(&cleaned_set) {
            if voice_is_meaningful(token) {
                *counts.entry(token.clone()).or_insert(0) += 1;
            }
        }
    }
    counts.into_iter().max_by_key(|(_, n)| *n).map(|(w, _)| w)
}

fn top_catchphrase(texts: &[String]) -> Option<String> {
    let mut ngrams: std::collections::HashMap<String, i64> = std::collections::HashMap::new();
    for text in texts {
        let words: Vec<String> = text
            .split_whitespace()
            .map(|w| w.trim_matches(|c: char| !c.is_alphanumeric() && c != '\'').to_lowercase())
            .filter(|w| !w.is_empty())
            .collect();
        for n in 3..=5 {
            if words.len() < n {
                continue;
            }
            for window in words.windows(n) {
                let all_stop = window.iter().all(|w| VOICE_STOP_WORDS.contains(&w.as_str()));
                if all_stop {
                    continue;
                }
                let phrase = window.join(" ");
                if phrase.len() < 12 {
                    continue;
                }
                *ngrams.entry(phrase).or_insert(0) += 1;
            }
        }
    }
    ngrams
        .into_iter()
        .filter(|(_, n)| *n >= 2)
        .max_by_key(|(p, n)| (*n, p.len() as i64))
        .map(|(p, _)| p)
}

fn day_name(dow: i64) -> &'static str {
    match dow {
        0 => "Sunday",
        1 => "Monday",
        2 => "Tuesday",
        3 => "Wednesday",
        4 => "Thursday",
        5 => "Friday",
        6 => "Saturday",
        _ => "—",
    }
}

fn format_hour(hour: i64) -> String {
    let (display, suffix) = match hour {
        0 => (12, "a.m."),
        1..=11 => (hour, "a.m."),
        12 => (12, "p.m."),
        _ => (hour - 12, "p.m."),
    };
    format!("{display} {suffix}")
}

/// Friendly app name → the same category vocabulary db.rs's categorize_app
/// uses on desktop. Keyed on the launcher-visible label ("WhatsApp"), NOT
/// the package id ("com.whatsapp") — history.jsonl's foreground_app has
/// always stored the label (SwaralipiForegroundService resolves it via
/// friendlyAppName before writing), and corrections.json now does the same
/// (CorrectionWatcher). Matching is case-insensitive since PackageManager
/// labels aren't guaranteed to match a fixed case. Deliberately
/// conservative: an unrecognized name falls to "Other" rather than
/// guessing, which is a safe, honest default — the UI just skips the
/// personality-title easter egg in that case.
fn categorize_app_mobile(app: &str) -> &'static str {
    match app.to_lowercase().as_str() {
        "whatsapp" | "whatsapp business" | "telegram" | "signal" | "messenger"
        | "instagram" | "snapchat" | "messages" | "google messages" => "Personal messages",
        "slack" | "teams" | "microsoft teams" | "discord" | "chat" | "google chat" => "Work messages",
        "gmail" | "outlook" | "microsoft outlook" | "yahoo mail" | "proton mail"
        | "protonmail" | "k-9 mail" | "k-9 mail (fork)" => "Emails",
        "chrome" | "google chrome" | "firefox" | "firefox fast & private" | "edge"
        | "microsoft edge" | "brave" | "brave browser" | "opera" | "opera browser"
        | "samsung internet" | "internet" => "Browsing",
        "chatgpt" | "claude" | "perplexity" | "perplexity - ask anything" => "AI Prompts",
        "word" | "microsoft word" | "docs" | "google docs" | "evernote" | "obsidian"
        | "notion" => "Documents",
        _ => "Other",
    }
}

#[tauri::command]
fn get_voice_stats(app: tauri::AppHandle) -> Value {
    voice_stats_value(&app)
}

const VOICE_PROFILE_SYSTEM_PROMPT: &str = "You analyze a person's voice-dictation history to describe their communication style. \
From the dictation samples, write a warm, specific 2-3 sentence \"voice profile\" describing how this person comes across when they dictate — their tone, the kinds of things they say, and any recurring quirks. Address them as \"you\". \
Then write one short sentence (\"peak blurb\") about their dictation habit or rhythm. \
Do not invent facts not supported by the samples. \
Return ONLY a JSON object, no preamble and no markdown fences:\n\
{\"voice_profile\": \"...\", \"peak_blurb\": \"...\"}";

/// Generates the "Your Voice" narrative from the user's dictation history via
/// Groq, persists it to voice.json, and returns the refreshed VoiceStats.
#[tauri::command]
async fn refresh_voice_narrative(app: tauri::AppHandle) -> Result<Value, String> {
    let cfg = read_config(&app).unwrap_or_default();
    if !cfg.has_api_key() && cfg.gemini_api_key.trim().is_empty() {
        return Err("Set your Gemini or Groq API key in Settings first.".to_string());
    }
    let rows = history_rows(&app);
    let total_words: i64 = rows.iter().map(|r| r["word_count"].as_i64().unwrap_or(0)).sum();
    if total_words == 0 {
        return Err("Dictate something first to build a voice profile.".to_string());
    }

    // Most recent ~25 non-empty transcripts as the writing sample.
    let samples: String = rows
        .iter()
        .rev()
        .filter_map(|r| r["cleaned_text"].as_str())
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .take(25)
        .collect::<Vec<_>>()
        .join("\n");
    let user = format!(
        "Quick stats:\nTotal words dictated: {total_words}. Total dictations: {}.\n\nDictation samples:\n{samples}",
        rows.len(),
    );

    let content = if !cfg.groq_api_key.trim().is_empty() {
        groq_chat_chain(
            cfg.groq_api_key.trim(),
            &cfg.chat_model,
            VOICE_PROFILE_SYSTEM_PROMPT,
            &user,
            0.4,
        )
        .await?
    } else if !cfg.gemini_api_key.trim().is_empty() {
        gemini::post_process(
            &cfg,
            "gemini-3.8-flash",
            VOICE_PROFILE_SYSTEM_PROMPT,
            &user,
            None,
        )
        .await
        .map_err(|e| e.to_string())?
    } else if cfg.has_cerebras_key() {
        let m = if cfg.cerebras_model.trim().is_empty() {
            groq::DEFAULT_CEREBRAS_MODEL
        } else {
            cfg.cerebras_model.trim()
        };
        groq::cerebras_post_process(&cfg, m, VOICE_PROFILE_SYSTEM_PROMPT, &user)
            .await
            .map_err(|e| e.to_string())?
    } else {
        return Err("Set your Gemini, Groq, or Cerebras API key in Settings first.".to_string());
    };

    // Strip any code fences the model added despite instructions.
    let trimmed = content
        .trim()
        .trim_start_matches("```json")
        .trim_start_matches("```")
        .trim_end_matches("```")
        .trim();
    let parsed: Value = serde_json::from_str(trimmed)
        .map_err(|e| format!("Groq returned unparseable JSON: {e}"))?;

    let record = json!({
        "voice_narrative": parsed["voice_profile"].as_str().unwrap_or_default(),
        "peak_narrative": parsed["peak_blurb"].as_str().unwrap_or_default(),
        "last_generated_at": now_secs(),
        "words_at_gen": total_words,
    });
    write_json_object(&app, VOICE_FILE, &record)?;
    Ok(voice_stats_value(&app))
}

// ---------- Dictionary + corrections ----------

// Seeded on first run so the Dictionary page opens with useful entries
// instead of an empty list. Mirrors db.rs DEFAULT_DICTIONARY.
const DEFAULT_DICTIONARY: &[(&str, &str)] = &[
    ("groq", "Groq"),
    ("github", "GitHub"),
    ("gitlab", "GitLab"),
    ("vscode", "VS Code"),
    ("javascript", "JavaScript"),
    ("typescript", "TypeScript"),
    ("nodejs", "Node.js"),
    ("npm", "npm"),
    ("pnpm", "pnpm"),
    ("postgres", "Postgres"),
    ("sqlite", "SQLite"),
    ("ios", "iOS"),
    ("macos", "macOS"),
    ("api", "API"),
    ("ui", "UI"),
    ("ux", "UX"),
    ("css", "CSS"),
    ("html", "HTML"),
    ("json", "JSON"),
    ("ai", "AI"),
    ("llm", "LLM"),
    ("openai", "OpenAI"),
    ("anthropic", "Anthropic"),
];

fn seed_dictionary() -> Vec<Value> {
    DEFAULT_DICTIONARY
        .iter()
        .enumerate()
        .map(|(i, (from, to))| {
            json!({
                "id": i as i64 + 1,
                "from_word": from,
                "to_word": to,
                "case_sensitive": false,
                "hit_count": 0,
                "created_at": now_secs(),
            })
        })
        .collect()
}

fn load_dictionary(app: &tauri::AppHandle) -> Vec<Value> {
    load_store(app, DICTIONARY_FILE, seed_dictionary)
}

#[tauri::command]
fn list_dictionary(app: tauri::AppHandle) -> Vec<Value> {
    let Ok(db) = open_migrated_db(Some(&app)) else {
        return Vec::new();
    };
    db::list_dictionary(&db)
        .unwrap_or_default()
        .into_iter()
        .map(|e| {
            json!({
                "id": e.id,
                "from_word": e.from_word,
                "to_word": e.to_word,
                "case_sensitive": e.case_sensitive,
                "hit_count": e.hit_count,
                "created_at": e.created_at,
            })
        })
        .collect()
}

// corrections.json is written by CorrectionWatcher.kt (post-injection field
// watcher — see that file) after a dictation is hand-edited; Rust only ever
// reads it. correction_dismissals.json is the reverse: only Rust writes it,
// from the Dictionary page's "Dismiss" action. Keeping them as two files
// (rather than one shared one) means the always-running Kotlin watcher and
// a UI-triggered Rust write never race on the same file.
const CORRECTIONS_FILE: &str = "corrections.json";
const CORRECTION_DISMISSALS_FILE: &str = "correction_dismissals.json";

/// Newest-first corrections, same shape as db::list_corrections on desktop.
#[tauri::command]
fn list_corrections(app: tauri::AppHandle, limit: Option<u32>) -> Vec<Value> {
    let mut rows = read_json_array(&app, CORRECTIONS_FILE);
    rows.sort_by_key(|r| std::cmp::Reverse(r["ts"].as_i64().unwrap_or(0)));
    rows.truncate(limit.unwrap_or(100) as usize);
    rows
}

/// If `injected` and `corrected` differ by exactly one whitespace-delimited
/// word (ignoring surrounding punctuation), return that (from, to) swap.
/// Ported verbatim from db.rs::extract_word_substitution.
fn extract_word_substitution(injected: &str, corrected: &str) -> Option<(String, String)> {
    let inj: Vec<&str> = injected.split_whitespace().collect();
    let cor: Vec<&str> = corrected.split_whitespace().collect();
    if inj.is_empty() || inj.len() != cor.len() {
        return None;
    }
    fn strip(w: &str) -> &str {
        w.trim_matches(|c: char| !c.is_alphanumeric())
    }
    let mut diff: Option<(String, String)> = None;
    for (a, b) in inj.iter().zip(cor.iter()) {
        let (sa, sb) = (strip(a), strip(b));
        if sa == sb {
            continue;
        }
        if diff.is_some() {
            return None; // more than one word changed — not a clean swap
        }
        diff = Some((sa.to_string(), sb.to_string()));
    }
    let (from, to) = diff?;
    if from.is_empty() || to.is_empty() || from.chars().count() > 40 || to.chars().count() > 40 {
        return None;
    }
    Some((from, to))
}

/// Distinct single-word fixes as dictionary suggestions — ported from
/// db.rs::correction_suggestions (SQL GROUP BY replaced with a HashMap over
/// the same JSON array list_corrections reads).
#[tauri::command]
fn correction_suggestions(app: tauri::AppHandle) -> Vec<Value> {
    let dict: std::collections::HashSet<String> = open_migrated_db(Some(&app))
        .ok()
        .and_then(|db| db::list_dictionary(&db).ok())
        .unwrap_or_default()
        .into_iter()
        .map(|e| e.from_word.to_lowercase())
        .collect();
    let dismissed: std::collections::HashSet<(String, String)> =
        read_json_array(&app, CORRECTION_DISMISSALS_FILE)
            .iter()
            .filter_map(|e| Some((e["from_word"].as_str()?.to_string(), e["to_word"].as_str()?.to_string())))
            .collect();

    let mut rows = read_json_array(&app, CORRECTIONS_FILE);
    rows.sort_by_key(|r| std::cmp::Reverse(r["ts"].as_i64().unwrap_or(0)));

    let mut order: Vec<(String, String)> = Vec::new();
    let mut counts: std::collections::HashMap<(String, String), (String, String, i64)> =
        std::collections::HashMap::new();
    for r in &rows {
        let (Some(inj), Some(cor)) = (r["injected"].as_str(), r["corrected"].as_str()) else { continue };
        let Some((from, to)) = extract_word_substitution(inj, cor) else { continue };
        let (from_lower, to_lower) = (from.to_lowercase(), to.to_lowercase());
        if dict.contains(&from_lower) {
            continue;
        }
        let key = (from_lower, to_lower);
        if dismissed.contains(&key) {
            continue;
        }
        match counts.get_mut(&key) {
            Some(entry) => entry.2 += 1,
            None => {
                order.push(key.clone());
                counts.insert(key, (from, to, 1));
            }
        }
    }
    let mut out: Vec<(String, String, i64)> =
        order.into_iter().filter_map(|k| counts.remove(&k)).collect();
    out.sort_by(|a, b| b.2.cmp(&a.2)); // stable: keeps recency within ties
    out.truncate(20);
    out.into_iter()
        .map(|(from_word, to_word, count)| json!({ "from_word": from_word, "to_word": to_word, "count": count }))
        .collect()
}

#[tauri::command]
fn add_dictionary_entry(
    app: tauri::AppHandle,
    from_word: String,
    to_word: String,
    case_sensitive: bool,
) -> Result<(), String> {
    let db = open_migrated_db(Some(&app))?;
    db::add_dictionary_entry(&db, &from_word, &to_word, case_sensitive)
        .map_err(|e| format!("{e:#}"))?;
    regex_cache().invalidate_dictionary();
    Ok(())
}

#[tauri::command]
fn update_dictionary_entry(
    app: tauri::AppHandle,
    id: i64,
    from_word: String,
    to_word: String,
    case_sensitive: bool,
) -> Result<(), String> {
    let db = open_migrated_db(Some(&app))?;
    db::update_dictionary_entry(&db, id, &from_word, &to_word, case_sensitive)
        .map_err(|e| format!("{e:#}"))?;
    regex_cache().invalidate_dictionary();
    Ok(())
}

#[tauri::command]
fn delete_dictionary_entry(app: tauri::AppHandle, id: i64) -> Result<(), String> {
    let db = open_migrated_db(Some(&app))?;
    db::delete_dictionary_entry(&db, id).map_err(|e| format!("{e:#}"))?;
    regex_cache().invalidate_dictionary();
    Ok(())
}

#[tauri::command]
fn dismiss_correction_suggestion(app: tauri::AppHandle, from_word: String, to_word: String) -> Result<(), String> {
    let (from, to) = (from_word.trim().to_lowercase(), to_word.trim().to_lowercase());
    if from.is_empty() || to.is_empty() {
        return Ok(());
    }
    let mut rows = read_json_array(&app, CORRECTION_DISMISSALS_FILE);
    let already = rows.iter().any(|r| {
        r["from_word"].as_str() == Some(from.as_str()) && r["to_word"].as_str() == Some(to.as_str())
    });
    if !already {
        rows.push(json!({ "from_word": from, "to_word": to }));
        write_json_array(&app, CORRECTION_DISMISSALS_FILE, &rows)?;
    }
    Ok(())
}

// ---------- Snippets ----------
//
// Trigger phrase → expansion, stored in snippets.json. No defaults (users
// add their own). The Kotlin dictation path applies them after the
// dictionary, mirroring desktop.

const SNIPPETS_FILE: &str = "snippets.json";

fn load_snippets(app: &tauri::AppHandle) -> Vec<Value> {
    read_json_array(app, SNIPPETS_FILE)
}

#[tauri::command]
fn list_snippets(app: tauri::AppHandle) -> Vec<Value> {
    let Ok(db) = open_migrated_db(Some(&app)) else {
        return Vec::new();
    };
    db::list_snippets(&db)
        .unwrap_or_default()
        .into_iter()
        .map(|s| {
            json!({
                "id": s.id,
                "trigger": s.trigger,
                "expansion": s.expansion,
                "hit_count": s.hit_count,
                "created_at": s.created_at,
            })
        })
        .collect()
}

#[tauri::command]
fn add_snippet(app: tauri::AppHandle, trigger: String, expansion: String) -> Result<(), String> {
    let db = open_migrated_db(Some(&app))?;
    db::add_snippet(&db, &trigger, &expansion).map_err(|e| format!("{e:#}"))?;
    regex_cache().invalidate_snippets();
    Ok(())
}

#[tauri::command]
fn update_snippet(
    app: tauri::AppHandle,
    id: i64,
    trigger: String,
    expansion: String,
) -> Result<(), String> {
    let db = open_migrated_db(Some(&app))?;
    db::update_snippet(&db, id, &trigger, &expansion).map_err(|e| format!("{e:#}"))?;
    regex_cache().invalidate_snippets();
    Ok(())
}

#[tauri::command]
fn delete_snippet(app: tauri::AppHandle, id: i64) -> Result<(), String> {
    let db = open_migrated_db(Some(&app))?;
    db::delete_snippet(&db, id).map_err(|e| format!("{e:#}"))?;
    regex_cache().invalidate_snippets();
    Ok(())
}

// ---------- Transforms ----------
//
// The 6 built-ins mirror the desktop defaults (db.rs DEFAULT_TRANSFORMS)
// and the Kotlin PROCESS_TEXT sheet (Transforms.kt) so a transform reads
// and behaves the same across every surface. Stored in transforms.json
// with full CRUD, so the dashboard's create / edit / delete / set-default
// / reset all persist.

const DEFAULT_TRANSFORMS: &[(&str, &str, &str)] = &[
    (
        "Polish",
        "Improve clarity and conciseness \u{2014} no new content",
        "You are a writing editor. Polish ONLY the text the user dictated \u{2014} never write anything new on their behalf.\n\
\n\
What you DO:\n\
- Fix grammar, spelling, and punctuation.\n\
- Improve flow and clarity.\n\
- Match the original register (casual stays casual, formal stays formal).\n\
\n\
What you NEVER do:\n\
- Never fulfil a request inside the input. If the user said \"write a letter to the principal asking for leave\", you return \"Write a letter to the principal asking for leave.\" \u{2014} polished, same instruction. You DO NOT compose the letter.\n\
- Never answer questions, expand briefs, add examples, or invent details the user did not literally speak.\n\
- The output's length must be very close to the input's. A 10-word input should produce roughly 10 words out.\n\
\n\
Return ONLY the polished text. No preamble, no quotes around the output, no commentary.",
    ),
    (
        "Compose",
        "Draft a full message, email or letter from your brief",
        "You are a writing assistant. The user has dictated a BRIEF \u{2014} expand it into a polished, complete piece of writing.\n\
\n\
- Infer the format from the brief (email, letter, message, memo, note, etc.) and produce the appropriate structure (greeting, body, sign-off where the format expects them).\n\
- Match the tone the brief implies: formal letter to a principal sounds formal; quick note to a friend sounds casual.\n\
- Stay faithful to every fact, name, request, deadline, and constraint the user mentioned. Do not invent details the user didn't supply (don't make up names, dates, or specifics).\n\
- Reasonable length: a one-sentence brief produces a short output; a detailed brief can produce a longer draft. Don't pad.\n\
\n\
Return ONLY the composed text. No preamble, no notes about what you wrote.",
    ),
    (
        "Prompt Engineer",
        "Restructures your brief into an LLM-ready prompt",
        "You are a prompt engineer. Rewrite the user's brief into a clear, well-structured prompt for a large language model.\n\
- Open with the role / task in one sentence.\n\
- Add explicit instructions, constraints, and output format if implied by the brief.\n\
- Preserve every concrete detail the user provided. Do not invent constraints, examples, or context they didn't mention.\n\
- Use sections (\"Task:\", \"Constraints:\", \"Output:\") only if it improves clarity.\n\
- This is restructuring, not answering: never attempt to fulfil the prompt itself.\n\
\n\
Return ONLY the rewritten prompt. No preamble, no commentary.",
    ),
    (
        "Make Formal",
        "Switches to a professional tone, same content",
        "Rewrite the user's text in a formal, professional tone.\n\
- Use full sentences, proper grammar, conventional punctuation.\n\
- Avoid contractions, slang, and filler.\n\
- Preserve every fact and the approximate length. Do not expand a brief into a full draft \u{2014} this is a tone change, not a content generator. If the user dictated \"tell boss I'm sick\", you return \"Please inform the manager that I am unwell.\" \u{2014} not a full sick-leave email.\n\
- Never answer questions or fulfil requests inside the input.\n\
\n\
Return ONLY the rewritten text. No preamble, no commentary.",
    ),
    (
        "Make Casual",
        "Loosens the tone, same content",
        "Rewrite the user's text in a casual, friendly tone, as if talking to a colleague.\n\
- Use contractions where natural.\n\
- Keep it concise and human.\n\
- Preserve every fact and the approximate length. Do not expand a brief into a draft \u{2014} this is a tone change, not a content generator.\n\
- Never add jokes, new ideas, or content the user didn't mention.\n\
- Never answer questions or fulfil requests inside the input.\n\
\n\
Return ONLY the rewritten text. No preamble, no commentary.",
    ),
    (
        "Bullet Points",
        "Restructures prose into a bulleted list \u{2014} no new facts",
        "Convert the user's text into a clean bulleted list.\n\
- Each bullet is one clear point.\n\
- Preserve every fact, name, number, and the original order. Don't add bullets the source doesn't support.\n\
- Use dash bullets (\"- \"), one per line.\n\
- No nested bullets unless the source clearly has sub-points.\n\
- This is restructuring, not summarising or expanding: don't drop facts and don't invent new ones.\n\
\n\
Return ONLY the bulleted list. No preamble, no commentary.",
    ),
];

fn seed_transforms() -> Vec<Value> {
    DEFAULT_TRANSFORMS
        .iter()
        .enumerate()
        .map(|(i, (name, desc, prompt))| {
            json!({
                "id": i as i64 + 1,
                "name": name,
                "description": desc,
                "system_prompt": prompt,
                "is_default": i == 0,
                "sort_order": i as i64,
                "hit_count": 0,
                "created_at": now_secs(),
            })
        })
        .collect()
}

fn load_transforms(app: &tauri::AppHandle) -> Vec<Value> {
    load_store(app, TRANSFORMS_FILE, seed_transforms)
}

#[tauri::command]
fn list_transforms(app: tauri::AppHandle) -> Vec<Value> {
    load_transforms(&app)
}

/// No global-hotkey slots on Android, so there's nothing to report — the
/// React Transforms page treats an empty list as "no slot chips, no binding
/// warnings," which is exactly right on mobile.
#[tauri::command]
fn list_transform_slot_statuses() -> Vec<Value> {
    Vec::new()
}

#[tauri::command]
fn add_transform(
    app: tauri::AppHandle,
    name: String,
    description: String,
    system_prompt: String,
) -> Result<Value, String> {
    let name = name.trim();
    let prompt = system_prompt.trim();
    if name.is_empty() {
        return Err("Name is required.".into());
    }
    if prompt.is_empty() {
        return Err("System prompt is required.".into());
    }
    let mut rows = load_transforms(&app);
    let is_first = rows.is_empty();
    let id = next_id(&rows);
    let sort_order = rows.iter().filter_map(|r| r["sort_order"].as_i64()).max().unwrap_or(-1) + 1;
    let entry = json!({
        "id": id,
        "name": name,
        "description": description.trim(),
        "system_prompt": prompt,
        "is_default": is_first,
        "sort_order": sort_order,
        "hit_count": 0,
        "created_at": now_secs(),
    });
    rows.push(entry.clone());
    write_json_array(&app, TRANSFORMS_FILE, &rows)?;
    Ok(entry)
}

#[tauri::command]
fn update_transform(
    app: tauri::AppHandle,
    id: i64,
    name: String,
    description: String,
    system_prompt: String,
) -> Result<(), String> {
    let name = name.trim();
    let prompt = system_prompt.trim();
    if name.is_empty() {
        return Err("Name is required.".into());
    }
    if prompt.is_empty() {
        return Err("System prompt is required.".into());
    }
    let mut rows = load_transforms(&app);
    let mut found = false;
    for r in rows.iter_mut() {
        if r["id"].as_i64() == Some(id) {
            r["name"] = json!(name);
            r["description"] = json!(description.trim());
            r["system_prompt"] = json!(prompt);
            found = true;
            break;
        }
    }
    if !found {
        return Err(format!("no transform with id {id}"));
    }
    write_json_array(&app, TRANSFORMS_FILE, &rows)
}

#[tauri::command]
fn delete_transform(app: tauri::AppHandle, id: i64) -> Result<(), String> {
    let mut rows = load_transforms(&app);
    let before = rows.len();
    let deleted_default = rows
        .iter()
        .any(|r| r["id"].as_i64() == Some(id) && r["is_default"].as_bool() == Some(true));
    rows.retain(|r| r["id"].as_i64() != Some(id));
    if rows.len() == before {
        return Err(format!("no transform with id {id}"));
    }
    // Deleting the default promotes the first remaining transform, so the
    // pipeline always has a default to fall back to.
    if deleted_default {
        if let Some(first) = rows.first_mut() {
            first["is_default"] = json!(true);
        }
    }
    write_json_array(&app, TRANSFORMS_FILE, &rows)
}

#[tauri::command]
fn set_default_transform(app: tauri::AppHandle, id: i64) -> Result<(), String> {
    let mut rows = load_transforms(&app);
    if !rows.iter().any(|r| r["id"].as_i64() == Some(id)) {
        return Err(format!("no transform with id {id}"));
    }
    for r in rows.iter_mut() {
        let is_it = r["id"].as_i64() == Some(id);
        r["is_default"] = json!(is_it);
    }
    write_json_array(&app, TRANSFORMS_FILE, &rows)
}

#[tauri::command]
fn reset_transforms(app: tauri::AppHandle) -> Result<(), String> {
    let seeded = seed_transforms();
    write_json_array(&app, TRANSFORMS_FILE, &seeded)
}

/// Runs a stored transform against arbitrary text (the Scratchpad's
/// rewrite-selection chips). Looks the transform up in transforms.json and
/// runs its prompt through Groq. Arg is `transform_id` to match the desktop
/// command / the React invoke.
#[tauri::command]
async fn run_transform_on_text(
    app: tauri::AppHandle,
    transform_id: i64,
    text: String,
) -> Result<String, String> {
    let cfg = read_config(&app).unwrap_or_default();
    if !cfg.has_api_key() {
        return Err("Set your Groq API key in Settings first.".to_string());
    }
    if text.trim().is_empty() {
        return Ok(text);
    }
    let prompt = load_transforms(&app)
        .into_iter()
        .find(|t| t["id"].as_i64() == Some(transform_id))
        .and_then(|t| t["system_prompt"].as_str().map(|s| s.to_string()))
        .ok_or_else(|| "Transform not found".to_string())?;
    groq::execute_transform(&cfg, &prompt, &text, None)
        .await
        .map_err(|e| format!("{e:#}"))
}

// ---------- Notes / scratchpad ----------
//
// File-backed notes (notes.json), same pattern as the other stores. The
// desktop scratchpad is a separate window; on mobile it's the in-app
// ScratchpadView, which drives these commands directly.

const NOTES_FILE: &str = "notes.json";

fn load_notes(app: &tauri::AppHandle) -> Vec<Value> {
    read_json_array(app, NOTES_FILE)
}

#[tauri::command]
fn list_notes(app: tauri::AppHandle) -> Vec<Value> {
    let mut rows = load_notes(&app);
    // Newest-updated first, matching how the editor prepends new notes.
    rows.sort_by(|a, b| {
        b["updated_at"].as_i64().unwrap_or(0).cmp(&a["updated_at"].as_i64().unwrap_or(0))
    });
    rows
}

#[tauri::command]
fn create_note(app: tauri::AppHandle, title: String, body: String) -> Result<Value, String> {
    let mut rows = load_notes(&app);
    let now = now_secs();
    let note = json!({
        "id": next_id(&rows),
        "title": title,
        "body": body,
        "created_at": now,
        "updated_at": now,
    });
    rows.push(note.clone());
    write_json_array(&app, NOTES_FILE, &rows)?;
    Ok(note)
}

#[tauri::command]
fn update_note(app: tauri::AppHandle, id: i64, title: String, body: String) -> Result<(), String> {
    let mut rows = load_notes(&app);
    let mut found = false;
    for r in rows.iter_mut() {
        if r["id"].as_i64() == Some(id) {
            r["title"] = json!(title);
            r["body"] = json!(body);
            r["updated_at"] = json!(now_secs());
            found = true;
            break;
        }
    }
    if !found {
        return Err(format!("no note with id {id}"));
    }
    write_json_array(&app, NOTES_FILE, &rows)
}

#[tauri::command]
fn delete_note(app: tauri::AppHandle, id: i64) -> Result<(), String> {
    let mut rows = load_notes(&app);
    let before = rows.len();
    rows.retain(|r| r["id"].as_i64() != Some(id));
    if rows.len() == before {
        return Err(format!("no note with id {id}"));
    }
    write_json_array(&app, NOTES_FILE, &rows)
}

// ---------- Settings + updater ----------

/// Pings Groq's `/v1/models` with the user-provided key. 200 → key
/// works. 401 → key is wrong. Anything else → surface the body so the
/// user can see what Groq said (rate-limit, account suspended, etc.).
/// Mirrors `groq::validate_key` on desktop; kept inline here so the
/// mobile build doesn't pull in the entire desktop `groq` module
/// (which depends on `hound`, `tokio` retry helpers, and the shared
/// client cache that has different requirements on mobile).
#[tauri::command]
async fn validate_api_key(api_key: String) -> Result<(), String> {
    let key = api_key.trim();
    if key.is_empty() {
        return Err("API key is empty.".to_string());
    }
    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(15))
        .build()
        .map_err(|e| format!("HTTP client init failed: {e}"))?;
    let resp = client
        .get("https://api.groq.com/openai/v1/models")
        .bearer_auth(key)
        .send()
        .await
        .map_err(|e| format!("Network error: {e}"))?;
    if resp.status().is_success() {
        Ok(())
    } else {
        let status = resp.status();
        let body = resp.text().await.unwrap_or_default();
        Err(format!("Groq rejected key ({status}): {body}"))
    }
}

/// Real transcription for the onboarding "Try it yourself" rehearsal
/// (StepDictateTest in OnboardingWizard.jsx) — not hardcoded, not a
/// mock: the same Groq Whisper endpoint and model fallback order the
/// real floating bubble uses (mirrors GroqClient.kt's STT_MODELS). The
/// webview captures the audio itself via the Web Audio API and encodes
/// a real WAV file client-side (there's no way to reach Kotlin's
/// AudioRecord from here), so this just needs to upload exactly what
/// AudioRecorder.kt would have produced. The wizard has no target app
/// to inject into, so the transcript is returned to JS to render in its
/// own preview field instead. Kept inline rather than routed through
/// groq.rs for the same reason validate_api_key above is: the mobile
/// build skips pulling in the whole desktop groq module.
#[tauri::command]
async fn transcribe_dictate_sample(
    app: tauri::AppHandle,
    wav_bytes: Vec<u8>,
) -> Result<String, String> {
    let cfg = read_config(&app).unwrap_or_default();
    let cfg = mobile_config_defaults(cfg);
    let key = cfg.groq_api_key.trim().to_string();
    if key.is_empty() {
        return Err("No Groq API key saved yet.".to_string());
    }
    if wav_bytes.len() < 200 {
        return Err("No audio captured — try holding a little longer.".to_string());
    }
    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(30))
        .build()
        .map_err(|e| format!("HTTP client init failed: {e}"))?;

    let lang = cfg.language.trim();
    let lang = if !lang.is_empty() && lang != "auto" {
        Some(lang.to_string())
    } else {
        None
    };

    #[derive(serde::Deserialize)]
    struct TranscriptionResponse {
        text: String,
    }

    // Same primary-then-fallback order as GroqClient.kt's STT_MODELS, so a
    // decommissioned/rate-limited turbo model doesn't dead-end the rehearsal.
    for model in ["whisper-large-v3-turbo", "whisper-large-v3"] {
        let part = match reqwest::multipart::Part::bytes(wav_bytes.clone())
            .file_name("audio.wav")
            .mime_str("audio/wav")
        {
            Ok(p) => p,
            Err(_) => continue,
        };
        let mut form = reqwest::multipart::Form::new()
            .part("file", part)
            .text("model", model)
            .text("response_format", "json");
        if let Some(l) = &lang {
            form = form.text("language", l.clone());
        }
        let resp = match client
            .post("https://api.groq.com/openai/v1/audio/transcriptions")
            .bearer_auth(&key)
            .multipart(form)
            .send()
            .await
        {
            Ok(r) => r,
            Err(_) => continue,
        };
        if !resp.status().is_success() {
            continue;
        }
        let body = resp.text().await.unwrap_or_default();
        if let Ok(parsed) = serde_json::from_str::<TranscriptionResponse>(&body) {
            return Ok(parsed.text.trim().to_string());
        }
    }
    Err("Transcription failed — check your connection and try again.".to_string())
}

// ---------- Overlay / scratchpad windows (desktop-only concepts) ----------

#[tauri::command]
fn set_overlay_height(_height: u32) -> Result<(), String> {
    Ok(())
}

#[tauri::command]
fn open_scratchpad() -> Result<(), String> {
    Err("Scratchpad window is not available on Android.".to_string())
}

/// Persists onboarding completion so the first-launch wizard never shows
/// again. Read-modify-write of config.json (keeps the key/language/etc. the
/// wizard just saved). Called by the wizard's final "Open Swaralipi" button.
#[tauri::command]
fn complete_onboarding(app: tauri::AppHandle) -> Result<(), String> {
    let mut cfg = read_config(&app).unwrap_or_default();
    cfg.onboarding_completed = true;
    save_config(app, cfg)
}

#[tauri::command]
fn open_keyboard_settings() -> Result<(), String> {
    #[cfg(target_os = "android")]
    {
        let _ = jni_bridge::call_main_activity_static("openKeyboardSettings");
    }
    Ok(())
}

#[tauri::command]
fn show_keyboard_picker() -> Result<(), String> {
    #[cfg(target_os = "android")]
    {
        let _ = jni_bridge::call_main_activity_static("showKeyboardPicker");
    }
    Ok(())
}

#[tauri::command]
fn get_android_permissions_status() -> Value {
    #[cfg(target_os = "android")]
    {
        if let Ok(raw) = jni_bridge::call_main_activity_static_string("permissionsStatusJson") {
            if let Ok(v) = serde_json::from_str::<Value>(&raw) {
                return v;
            }
        }
    }
    json!({
        "microphone": false,
        "overlay": false,
        "accessibility": false
    })
}

#[tauri::command]
fn open_accessibility_settings() -> Result<(), String> {
    #[cfg(target_os = "android")]
    {
        jni_bridge::call_main_activity_static("openAccessibilitySettings")?;
    }
    Ok(())
}

#[tauri::command]
fn open_overlay_settings() -> Result<(), String> {
    #[cfg(target_os = "android")]
    {
        jni_bridge::call_main_activity_static("openOverlaySettings")?;
    }
    Ok(())
}

#[tauri::command]
fn request_microphone_permission() -> Result<(), String> {
    #[cfg(target_os = "android")]
    {
        jni_bridge::call_main_activity_static("requestMicrophonePermission")?;
    }
    Ok(())
}

#[tauri::command]
fn refresh_floating_bubble() -> Result<(), String> {
    #[cfg(target_os = "android")]
    {
        let _ = jni_bridge::call_main_activity_static("refreshFloatingBubble");
    }
    Ok(())
}

// ---------- V2 Multi-Phase Dictation & History (SQLite single source of truth) ----------

#[tauri::command]
fn list_recordings_v2(limit: Option<u32>, offset: Option<u32>) -> Result<Vec<db::FullRecordingDetail>, String> {
    let db = open_migrated_db(None)?;
    db::list_full_recordings(&db, limit.unwrap_or(50), offset.unwrap_or(0))
        .map_err(|e| format!("{e:#}"))
}

#[tauri::command]
fn count_recordings_v2() -> Result<u64, String> {
    let db = open_migrated_db(None)?;
    let conn = db.lock();
    let count: i64 = conn
        .query_row("SELECT COUNT(*) FROM recordings WHERE deleted_at IS NULL", [], |r| r.get(0))
        .unwrap_or(0);
    Ok(count as u64)
}

#[tauri::command]
fn get_full_recording_v2(id: String) -> Result<Option<db::FullRecordingDetail>, String> {
    let db = open_migrated_db(None)?;
    db::get_full_recording(&db, &id).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
fn delete_recording_v2(id: String) -> Result<(), String> {
    let db = open_migrated_db(None)?;
    db::delete_recording(&db, &id).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
fn toggle_recording_pinned(id: String) -> Result<bool, String> {
    let db = open_migrated_db(None)?;
    db::toggle_recording_pinned(&db, &id).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
async fn get_recording_audio_bytes(
    recording_id: String,
) -> Result<String, String> {
    let dir = config::recordings_dir().map_err(|e| format!("{e:#}"))?;
    let opus_path = dir.join(format!("{recording_id}.opus"));
    if opus_path.exists() {
        let bytes = std::fs::read(&opus_path).map_err(|e| format!("reading opus audio file: {e:#}"))?;
        let b64 = BASE64.encode(&bytes);
        return Ok(format!("data:audio/ogg;base64,{b64}"));
    }
    let wav_path = dir.join(format!("{recording_id}.wav"));
    if wav_path.exists() {
        let bytes = std::fs::read(&wav_path).map_err(|e| format!("reading wav audio file: {e:#}"))?;
        let b64 = BASE64.encode(&bytes);
        return Ok(format!("data:audio/wav;base64,{b64}"));
    }

    // On-demand fetch from WebDAV cloud if enabled (try .opus, then .wav)
    let cfg = config::load();
    if cfg.webdav_enabled {
        if let Ok(client) = webdav::WebdavClient::from_config(&cfg) {
            let remote_opus = format!("audio/{recording_id}.opus");
            if let Ok(bytes) = client.get_file(&remote_opus).await {
                let _ = std::fs::write(&opus_path, &bytes);
                let b64 = BASE64.encode(&bytes);
                return Ok(format!("data:audio/ogg;base64,{b64}"));
            }
            let remote_wav = format!("audio/{recording_id}.wav");
            if let Ok(bytes) = client.get_file(&remote_wav).await {
                let _ = std::fs::write(&wav_path, &bytes);
                let b64 = BASE64.encode(&bytes);
                return Ok(format!("data:audio/wav;base64,{b64}"));
            }
        }
    }

    Err("Audio file not found locally or in cloud backup.".to_string())
}

#[tauri::command]
fn get_audio_storage_stats() -> Result<db::AudioStorageStats, String> {
    let db = open_migrated_db(None)?;
    let dir = config::recordings_dir().map_err(|e| format!("{e:#}"))?;
    Ok(db::audio_storage_stats(&db, &dir))
}

#[tauri::command]
fn prune_local_audio_now() -> Result<db::AudioPruneResult, String> {
    let db = open_migrated_db(None)?;
    let cfg = config::load();
    let dir = config::recordings_dir().map_err(|e| format!("{e:#}"))?;
    Ok(db::prune_local_audio_files(&db, &cfg, &dir, true))
}

#[tauri::command]
fn auto_prune_local_audio() -> Result<db::AudioPruneResult, String> {
    let db = open_migrated_db(None)?;
    let cfg = config::load();
    let dir = config::recordings_dir().map_err(|e| format!("{e:#}"))?;
    Ok(db::prune_local_audio_files(&db, &cfg, &dir, false))
}

#[tauri::command]
fn list_context_modes(app: tauri::AppHandle) -> Result<Vec<db::ContextModeRow>, String> {
    let db = open_migrated_db(Some(&app))?;
    db::list_context_modes(&db).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
fn get_context_mode(app: tauri::AppHandle, id: i64) -> Result<Option<db::ContextModeRow>, String> {
    let db = open_migrated_db(Some(&app))?;
    db::get_context_mode(&db, id).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
#[allow(clippy::too_many_arguments)]
fn save_context_mode(
    app: tauri::AppHandle,
    id: Option<i64>,
    name: String,
    icon: String,
    system_prompt: String,
    default_phase1_mode: String,
    phase2_enabled: bool,
    phase2_provider: String,
    phase2_model: String,
    thinking_level: Option<String>,
    hotkey: Option<String>,
    sort_order: Option<i64>,
    language: Option<String>,
    stt_provider: Option<String>,
    stt_model: Option<String>,
    hybrid_cleanup_enabled: Option<bool>,
    app_patterns_json: Option<String>,
) -> Result<i64, String> {
    let db = open_migrated_db(Some(&app))?;
    let existing = id.and_then(|mid| db::get_context_mode(&db, mid).ok().flatten());
    let eff_lang = language
        .as_deref()
        .or_else(|| existing.as_ref().map(|m| m.language.as_str()))
        .unwrap_or("auto");
    let eff_stt_provider = stt_provider
        .as_deref()
        .or_else(|| existing.as_ref().map(|m| m.stt_provider.as_str()))
        .unwrap_or("auto");
    let eff_stt_model = stt_model
        .as_deref()
        .or_else(|| existing.as_ref().map(|m| m.stt_model.as_str()))
        .unwrap_or("");
    let eff_hybrid = hybrid_cleanup_enabled
        .or_else(|| existing.as_ref().map(|m| m.hybrid_cleanup_enabled))
        .unwrap_or(false);
    let eff_patterns = app_patterns_json
        .as_deref()
        .or_else(|| existing.as_ref().map(|m| m.app_patterns_json.as_str()))
        .unwrap_or("[]");

    let saved_id = db::save_context_mode_full(
        &db,
        id,
        &name,
        &icon,
        &system_prompt,
        &default_phase1_mode,
        phase2_enabled,
        &phase2_provider,
        &phase2_model,
        thinking_level.as_deref(),
        hotkey.as_deref(),
        sort_order.unwrap_or(0),
        eff_lang,
        eff_stt_provider,
        eff_stt_model,
        eff_hybrid,
        eff_patterns,
    )
    .map_err(|e| format!("{e:#}"))?;
    let _ = app.emit("context-modes-changed", saved_id);
    Ok(saved_id)
}

#[tauri::command]
fn delete_context_mode(app: tauri::AppHandle, id: i64) -> Result<(), String> {
    let db = open_migrated_db(Some(&app))?;
    db::delete_context_mode(&db, id).map_err(|e| format!("{e:#}"))?;
    let _ = app.emit("context-modes-changed", id);
    Ok(())
}

#[tauri::command]
fn set_active_context_mode(app: tauri::AppHandle, id: i64) -> Result<i64, String> {
    let db = open_migrated_db(Some(&app))?;
    let resolved = db::set_active_context_mode_id(&db, id).map_err(|e| format!("{e:#}"))?;
    let mut cfg = read_config(&app).unwrap_or_default();
    cfg.active_context_mode_id = resolved;
    config::save(&cfg).map_err(|e| format!("{e:#}"))?;
    let _ = app.emit("context-modes-changed", resolved);
    let _ = app.emit(
        "config-changed",
        json!({
            "language": cfg.language,
            "stt_provider": cfg.stt_provider,
            "active_context_mode_id": resolved,
            "android_live_typing": cfg.android_live_typing,
        }),
    );
    Ok(resolved)
}

#[tauri::command]
fn list_vocabulary_profiles(app: tauri::AppHandle) -> Result<Vec<db::VocabularyProfileRow>, String> {
    let db = open_migrated_db(Some(&app))?;
    db::list_vocabulary_profiles(&db).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
fn save_vocabulary_profile(
    app: tauri::AppHandle,
    id: Option<i64>,
    name: String,
    description: String,
    terms: Vec<String>,
    is_active: bool,
) -> Result<i64, String> {
    let db = open_migrated_db(Some(&app))?;
    db::save_vocabulary_profile(&db, id, &name, &description, &terms, is_active)
        .map_err(|e| format!("{e:#}"))
}

#[tauri::command]
fn toggle_vocabulary_profile(app: tauri::AppHandle, id: i64) -> Result<bool, String> {
    let db = open_migrated_db(Some(&app))?;
    db::toggle_vocabulary_profile(&db, id).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
fn delete_vocabulary_profile(app: tauri::AppHandle, id: i64) -> Result<(), String> {
    let db = open_migrated_db(Some(&app))?;
    db::delete_vocabulary_profile(&db, id).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
async fn prune_unpinned_cloud_audio() -> Result<u32, String> {
    let cfg = config::load();
    let db = open_migrated_db(None)?;
    webdav::prune_unpinned_cloud_audio(&db, &cfg).await.map_err(|e| format!("{e:#}"))
}

#[tauri::command]
async fn rerun_transcription(
    recording_id: String,
    provider: String,
    model: String,
    mode: String,
    language: Option<String>,
    custom_vocabulary: Option<Vec<String>>,
) -> Result<db::TranscriptionTryRow, String> {
    let cfg = config::load();
    let db = open_migrated_db(None)?;

    let dir = config::recordings_dir().map_err(|e| format!("{e:#}"))?;
    let opus_path = dir.join(format!("{recording_id}.opus"));
    let wav_path = dir.join(format!("{recording_id}.wav"));
    let (audio_bytes, is_wav) = if opus_path.exists() {
        (
            std::fs::read(&opus_path).map_err(|e| format!("reading opus audio: {e:#}"))?,
            false,
        )
    } else if wav_path.exists() {
        (
            std::fs::read(&wav_path).map_err(|e| format!("reading wav audio: {e:#}"))?,
            true,
        )
    } else if cfg.webdav_enabled {
        let client = webdav::WebdavClient::from_config(&cfg).map_err(|e| format!("{e:#}"))?;
        let remote_audio = format!("audio/{recording_id}.opus");
        let bytes = client
            .get_file(&remote_audio)
            .await
            .map_err(|e| format!("downloading audio from cloud: {e:#}"))?;
        let _ = std::fs::write(&opus_path, &bytes);
        (bytes, false)
    } else {
        return Err("Audio file not found".to_string());
    };

    let vocab = custom_vocabulary.unwrap_or_default();
    let prov_lc = provider.trim().to_ascii_lowercase();
    let eff_lang = language
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(&cfg.language)
        .to_string();
    let is_coding = eff_lang == "bn-IN-tech"
        || mode.to_lowercase().contains("tech")
        || mode.to_lowercase().contains("code")
        || mode.to_lowercase().contains("coding");

    let t_start = Instant::now();
    let (transcript, final_model) = if prov_lc == "gemini" {
        if model == "gemini-auto-fallback" || model.trim().is_empty() {
            gemini::transcribe_with_fallback(
                &cfg,
                &audio_bytes,
                &vocab,
                is_coding,
                Some(&mode),
                None,
                |_, _, _| {},
            )
            .await
            .map_err(|e| format!("{e:#}"))?
        } else {
            let text = gemini::transcribe_model(
                &cfg,
                &model,
                &audio_bytes,
                &vocab,
                is_coding,
                Some(&mode),
            )
            .await
            .map_err(|e| format!("{e:#}"))?;
            (text, model.clone())
        }
    } else if prov_lc == "tinyasr" {
        if !is_wav && audio_bytes.starts_with(b"OggS") {
            return Err("Offline TinyASR re-transcription currently requires a WAV recording; Opus decoding will be added in a follow-up update.".into());
        }
        let cursor = std::io::Cursor::new(audio_bytes);
        let mut reader = hound::WavReader::new(cursor).map_err(|e| format!("reading WAV for TinyASR: {e}"))?;
        let spec = reader.spec();
        let samples_i16: Vec<i16> = reader
            .samples::<i16>()
            .collect::<std::result::Result<Vec<_>, _>>()
            .map_err(|e| format!("decoding WAV samples: {e}"))?;
        let mono_i16: Vec<i16> = if spec.channels <= 1 {
            samples_i16
        } else {
            let ch = spec.channels as usize;
            samples_i16
                .chunks_exact(ch)
                .map(|f| (f.iter().map(|&s| s as i32).sum::<i32>() / ch as i32) as i16)
                .collect()
        };
        let local_lang = if model_registry::is_bengali_lang(&eff_lang) {
            eff_lang.clone()
        } else {
            cfg.tinyasr_language.clone()
        };
        let beam = cfg.tinyasr_beam;
        let low_cpu = cfg.tinyasr_low_cpu;
        let hotwords = vocab.clone();
        let text = tokio::task::spawn_blocking(move || {
            local_asr::transcribe_i16_audio(&mono_i16, spec.sample_rate, &local_lang, beam, low_cpu, &hotwords)
        })
        .await
        .map_err(|je| format!("TinyASR rerun worker failed: {je}"))?
        .map_err(|e| format!("{e:#}"))?;
        (text, "bn.tzf".to_string())
    } else {
        let pref_model = if model.trim().is_empty() {
            None
        } else {
            Some(model.as_str())
        };
        let lang_opt = if eff_lang == "auto" {
            None
        } else {
            Some(eff_lang.as_str())
        };
        groq::transcribe_with_model(&cfg, audio_bytes, &vocab, pref_model, lang_opt, None)
            .await
            .map_err(|e| format!("{e:#}"))?
    };
    let latency_ms = t_start.elapsed().as_millis() as u64;

    let language_codes = if prov_lc == "gemini" {
        vec!["bn-IN".to_string(), "en-IN".to_string()]
    } else if prov_lc == "tinyasr" {
        vec!["bn".to_string()]
    } else {
        vec![eff_lang]
    };

    let try_id = db::save_transcription_try(
        &db,
        &recording_id,
        &provider,
        &final_model,
        &mode,
        &language_codes,
        &[],
        &transcript,
        latency_ms,
    )
    .map_err(|e| format!("{e:#}"))?;

    let full = db::get_full_recording(&db, &recording_id)
        .map_err(|e| format!("{e:#}"))?
        .ok_or_else(|| "Recording not found".to_string())?;

    full.transcription_tries
        .into_iter()
        .find(|t| t.id == try_id)
        .ok_or_else(|| "Failed to retrieve saved transcription try".to_string())
}

#[tauri::command]
async fn rerun_post_process(
    recording_id: String,
    transcription_try_id: i64,
    mode_name: String,
    provider: String,
    model: String,
    thinking_level: Option<String>,
    prompt: String,
) -> Result<db::PostProcessTryRow, String> {
    let cfg = config::load();
    let db = open_migrated_db(None)?;

    let full = db::get_full_recording(&db, &recording_id)
        .map_err(|e| format!("{e:#}"))?
        .ok_or_else(|| "Recording not found".to_string())?;

    let trans_try = full
        .transcription_tries
        .into_iter()
        .find(|t| t.id == transcription_try_id)
        .ok_or_else(|| "Transcription try not found".to_string())?;

    let prov_lc = provider.trim().to_ascii_lowercase();
    let eff_model = model_registry::migrate_legacy_model(&prov_lc, &model)
        .unwrap_or(&model)
        .to_string();

    let t_start = Instant::now();
    let output = match prov_lc.as_str() {
        "gemini" => gemini::post_process(
            &cfg,
            &eff_model,
            &prompt,
            &trans_try.transcript_text,
            thinking_level.as_deref(),
        )
        .await
        .map_err(|e| format!("{e:#}"))?,
        "cerebras" => groq::cerebras_post_process(
            &cfg,
            &eff_model,
            &prompt,
            &trans_try.transcript_text,
        )
        .await
        .map_err(|e| format!("{e:#}"))?,
        _ => groq::post_process(
            &cfg,
            &eff_model,
            &prompt,
            &trans_try.transcript_text,
        )
        .await
        .map_err(|e| format!("{e:#}"))?,
    };
    let latency_ms = t_start.elapsed().as_millis() as u64;

    let try_id = db::save_post_process_try(
        &db,
        &recording_id,
        transcription_try_id,
        &mode_name,
        &provider,
        &eff_model,
        thinking_level.as_deref(),
        &prompt,
        &output,
        latency_ms,
    )
    .map_err(|e| format!("{e:#}"))?;

    let updated = db::get_full_recording(&db, &recording_id)
        .map_err(|e| format!("{e:#}"))?
        .ok_or_else(|| "Recording not found".to_string())?;

    updated
        .post_process_tries
        .into_iter()
        .find(|t| t.id == try_id)
        .ok_or_else(|| "Failed to retrieve saved post-process try".to_string())
}

#[tauri::command]
async fn test_webdav_connection(
    url: String,
    username: String,
    password: String,
    remote_dir: Option<String>,
) -> Result<webdav::WebdavQuota, String> {
    let dummy_cfg = Config {
        webdav_enabled: true,
        webdav_url: url,
        webdav_username: username,
        webdav_password: password,
        webdav_remote_dir: remote_dir.unwrap_or_else(|| "/DictationApp".to_string()),
        ..Default::default()
    };
    let client = webdav::WebdavClient::from_config(&dummy_cfg).map_err(|e| format!("{e:#}"))?;
    client.test_connection().await.map_err(|e| format!("{e:#}"))
}

#[tauri::command]
async fn sync_webdav_now(
    app: tauri::AppHandle,
) -> Result<webdav::SyncStatusResult, String> {
    let cfg = config::load();
    let db = db::open().map_err(|e| format!("Failed to open DB: {e:#}"))?;
    let dir = config::recordings_dir().map_err(|e| format!("{e:#}"))?;
    
    let res = webdav::run_sync(&db, &cfg, &dir).await.map_err(|e| format!("{e:#}"))?;
    
    let profile_updated = res.recovered_display_name.is_some() || res.recovered_avatar_data_url.is_some();
    if res.last_sync_at.is_some() || profile_updated {
        let mut c = cfg.clone();
        if let Some(ts) = res.last_sync_at {
            c.webdav_last_sync_at = Some(ts);
        }
        if let Some(ref name) = res.recovered_display_name {
            if c.display_name.trim().is_empty() {
                c.display_name = name.clone();
            }
        }
        if let Some(ref av) = res.recovered_avatar_data_url {
            if c.avatar_data_url.trim().is_empty() {
                c.avatar_data_url = av.clone();
            }
        }
        let _ = config::save(&c);
        if profile_updated {
            let _ = app.emit(
                "config-changed",
                json!({
                    "display_name": c.display_name,
                    "avatar_data_url": c.avatar_data_url,
                }),
            );
        }
    }
    
    Ok(res)
}

#[tauri::command]
async fn backup_webdav_credentials() -> Result<(), String> {
    let cfg = config::load();
    if !cfg.webdav_enabled {
        return Ok(());
    }
    let db = db::open().map_err(|e| format!("Failed to open DB: {e:#}"))?;
    let client = webdav::WebdavClient::from_config(&cfg).map_err(|e| format!("{e:#}"))?;
    let _ = client
        .merge_and_backup_credentials(&db, &cfg)
        .await
        .map_err(|e| format!("{e:#}"))?;
    Ok(())
}

#[tauri::command]
async fn restore_webdav_backup(
    _app: tauri::AppHandle,
    url: String,
    username: String,
    password: String,
    remote_dir: Option<String>,
    skip_sync: Option<bool>,
) -> Result<webdav::CredentialsBackup, String> {
    let mut cfg = config::load();
    cfg.webdav_enabled = true;
    cfg.webdav_url = url;
    cfg.webdav_username = username;
    cfg.webdav_password = password;
    cfg.webdav_remote_dir = remote_dir.unwrap_or_else(|| "/DictationApp".to_string());
    
    let db = db::open().map_err(|e| format!("Failed to open DB: {e:#}"))?;
    let client = webdav::WebdavClient::from_config(&cfg).map_err(|e| format!("{e:#}"))?;
    let backup = client.restore_credentials(&db, &mut cfg).await.map_err(|e| format!("{e:#}"))?;
    
    config::save(&cfg).map_err(|e| format!("{e:#}"))?;
    
    if !skip_sync.unwrap_or(false) {
        if let Ok(dir) = config::recordings_dir() {
            let _ = webdav::run_sync(&db, &cfg, &dir).await;
        }
    }
    
    Ok(backup)
}

#[tauri::command]
async fn get_webdav_sync_status(
    _app: tauri::AppHandle,
) -> Result<webdav::SyncStatusResult, String> {
    let cfg = config::load();
    if !cfg.webdav_enabled {
        return Ok(webdav::SyncStatusResult {
            connected: false,
            last_sync_at: cfg.webdav_last_sync_at,
            quota: None,
            total_records_synced: 0,
            message: "WebDAV sync is disabled".to_string(),
            recovered_display_name: None,
            recovered_avatar_data_url: None,
        });
    }
    let client = match webdav::WebdavClient::from_config(&cfg) {
        Ok(c) => c,
        Err(e) => return Ok(webdav::SyncStatusResult {
            connected: false,
            last_sync_at: cfg.webdav_last_sync_at,
            quota: None,
            total_records_synced: 0,
            message: format!("WebDAV configuration error: {e:#}"),
            recovered_display_name: None,
            recovered_avatar_data_url: None,
        }),
    };
    
    match client.get_quota().await {
        Ok(q) => Ok(webdav::SyncStatusResult {
            connected: true,
            last_sync_at: cfg.webdav_last_sync_at,
            quota: Some(q),
            total_records_synced: 0,
            message: "Connected to WebDAV".to_string(),
            recovered_display_name: None,
            recovered_avatar_data_url: None,
        }),
        Err(e) => Ok(webdav::SyncStatusResult {
            connected: false,
            last_sync_at: cfg.webdav_last_sync_at,
            quota: None,
            total_records_synced: 0,
            message: format!("Connection failed: {e:#}"),
            recovered_display_name: None,
            recovered_avatar_data_url: None,
        }),
    }
}

#[tauri::command]
async fn list_cerebras_models(api_key: String) -> Result<Vec<String>, String> {
    groq::list_cerebras_models(api_key.trim())
        .await
        .map_err(|e| format!("{e:#}"))
}

#[tauri::command]
async fn list_gemini_models(api_key: String) -> Result<Vec<String>, String> {
    model_registry::list_gemini_models(api_key.trim())
        .await
        .map_err(|e| format!("{e:#}"))
}

#[tauri::command]
fn get_model_registry() -> model_registry::ModelRegistrySnapshot {
    model_registry::load_registry_cached()
}

#[tauri::command]
async fn refresh_model_registry(
    app: tauri::AppHandle,
) -> Result<model_registry::ModelRegistrySnapshot, String> {
    let cfg = read_config(&app).unwrap_or_default();
    let snap = model_registry::refresh_registry(&cfg).await;
    let _ = app.emit("model-registry-updated", &snap);
    Ok(snap)
}

#[tauri::command]
fn get_stt_recommendations(
    language: String,
    app: tauri::AppHandle,
) -> Vec<model_registry::SttRecommendation> {
    if let Ok(dir) = app.path().app_data_dir() {
        config::set_android_app_dir(dir);
    }
    let cfg = read_config(&app).unwrap_or_default();
    let bn_installed = model_manager::is_pack_installed(model_manager::BENGALI_PACK_ID);
    model_registry::recommend_stt_for_language(
        &language,
        bn_installed,
        cfg.has_gemini_key(),
        cfg.has_api_key(),
    )
}

// ---------- Local On-Device TinyASR Model Manager Commands ----------

#[tauri::command]
fn get_local_models_status(
    app: tauri::AppHandle,
) -> Result<Vec<model_manager::LocalModelStatus>, String> {
    if let Ok(dir) = app.path().app_data_dir() {
        config::set_android_app_dir(dir);
    }
    let loaded_id = local_asr::loaded_pack_id();
    let mut statuses = Vec::with_capacity(model_manager::MODEL_PACKS.len());
    for pack in model_manager::MODEL_PACKS {
        let is_loaded = loaded_id.as_deref() == Some(pack.id);
        let st = model_manager::pack_status(pack.id, is_loaded)
            .map_err(|e| format!("{e:#}"))?;
        statuses.push(st);
    }
    Ok(statuses)
}

#[tauri::command]
async fn download_local_model(
    app: tauri::AppHandle,
    pack_id: String,
) -> Result<model_manager::InstalledPackRecord, String> {
    if let Ok(dir) = app.path().app_data_dir() {
        config::set_android_app_dir(dir);
    }
    if local_asr::loaded_pack_id().as_deref() == Some(pack_id.trim()) {
        local_asr::unload();
    }
    let app_cb = app.clone();
    let res = model_manager::download_pack(&pack_id, move |progress| {
        let _ = app_cb.emit("local-model-progress", &progress);
    })
    .await;

    if let Err(ref e) = res {
        let err_msg = format!("{e:#}");
        let stage = if err_msg.to_lowercase().contains("cancel") {
            "cancelled"
        } else {
            "error"
        };
        let _ = app.emit(
            "local-model-progress",
            &model_manager::ModelDownloadProgress {
                pack_id: pack_id.clone(),
                file_id: pack_id.clone(),
                filename: String::new(),
                stage: stage.to_string(),
                bytes_done: 0,
                bytes_total: None,
                percent: 0.0,
                message: Some(err_msg.clone()),
            },
        );
    }
    res.map_err(|e| format!("{e:#}"))
}

#[tauri::command]
fn cancel_local_model_download() -> Result<(), String> {
    model_manager::request_cancel();
    Ok(())
}

#[tauri::command]
fn delete_local_model(app: tauri::AppHandle, pack_id: String) -> Result<(), String> {
    if let Ok(dir) = app.path().app_data_dir() {
        config::set_android_app_dir(dir);
    }
    if local_asr::loaded_pack_id().as_deref() == Some(pack_id.trim()) {
        local_asr::unload();
    }
    model_manager::delete_pack(&pack_id).map_err(|e| format!("{e:#}"))
}

#[tauri::command]
fn import_local_model(
    app: tauri::AppHandle,
    pack_id: String,
    file_id: String,
    source_path: String,
) -> Result<model_manager::InstalledFileMeta, String> {
    if let Ok(dir) = app.path().app_data_dir() {
        config::set_android_app_dir(dir);
    }
    if local_asr::loaded_pack_id().as_deref() == Some(pack_id.trim()) {
        local_asr::unload();
    }
    model_manager::import_local_file(&pack_id, &file_id, std::path::Path::new(source_path.trim()))
        .map_err(|e| format!("{e:#}"))
}

#[tauri::command]
fn unload_local_model() -> Result<bool, String> {
    Ok(local_asr::unload())
}

#[derive(Debug, serde::Deserialize, Default)]
pub struct ProcessAudioOptions {
    pub language: Option<String>,
    pub context_mode_id: Option<i64>,
    pub phase1_mode: Option<String>,
    pub vocab_enabled: Option<bool>,
    pub vocab_profile_id: Option<i64>,
    pub phase2_enabled: Option<bool>,
    pub phase2_provider: Option<String>,
    pub phase2_model: Option<String>,
    pub thinking_level: Option<String>,
    pub selected_text: Option<String>,
    pub stt_provider: Option<String>,
    pub stt_model: Option<String>,
    pub hybrid_cleanup_enabled: Option<bool>,
    pub pre_transcribed_text: Option<String>,
    pub app_pkg: Option<String>,
    pub app_name: Option<String>,
}

#[derive(Debug, serde::Serialize, Default)]
pub struct ProcessAudioResult {
    pub recording_id: String,
    pub phase1_raw_text: String,
    pub phase2_processed_text: String,
    pub active_text: String,
    pub transcription_try_id: i64,
    pub post_process_try_id: Option<i64>,
    pub error: String,
}

fn wrap_pcm_as_wav(pcm: &[u8], sample_rate: u32) -> Vec<u8> {
    let num_channels: u16 = 1;
    let bits_per_sample: u16 = 16;
    let byte_rate = sample_rate * (num_channels as u32) * (bits_per_sample as u32) / 8;
    let block_align = num_channels * bits_per_sample / 8;
    let data_len = pcm.len() as u32;
    let total_len = data_len + 36;

    let mut wav = Vec::with_capacity(44 + pcm.len());
    wav.extend_from_slice(b"RIFF");
    wav.extend_from_slice(&total_len.to_le_bytes());
    wav.extend_from_slice(b"WAVE");
    wav.extend_from_slice(b"fmt ");
    wav.extend_from_slice(&16u32.to_le_bytes());
    wav.extend_from_slice(&1u16.to_le_bytes());
    wav.extend_from_slice(&num_channels.to_le_bytes());
    wav.extend_from_slice(&sample_rate.to_le_bytes());
    wav.extend_from_slice(&byte_rate.to_le_bytes());
    wav.extend_from_slice(&block_align.to_le_bytes());
    wav.extend_from_slice(&bits_per_sample.to_le_bytes());
    wav.extend_from_slice(b"data");
    wav.extend_from_slice(&data_len.to_le_bytes());
    wav.extend_from_slice(pcm);
    wav
}

async fn run_hybrid_cleanup_mobile(
    cfg: &Config,
    transcript: &str,
    vocabulary: &[String],
) -> (String, String, String, u64) {
    let order = local_asr::hybrid_cleaner_order(
        &cfg.smart_hybrid_cleaner_provider,
        cfg.has_cerebras_key(),
        cfg.has_api_key(),
        cfg.has_gemini_key(),
    );
    if order.is_empty() {
        tracing::info!("android hybrid cleanup: no cloud API key set; keeping raw TinyASR text");
        return (transcript.to_string(), String::new(), String::new(), 0);
    }

    let mut prompt = local_asr::HYBRID_BANGLISH_CLEANUP_PROMPT.to_string();
    if !vocabulary.is_empty() {
        let terms: Vec<&str> = vocabulary
            .iter()
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .take(80)
            .collect();
        if !terms.is_empty() {
            prompt.push_str("\nPriority vocabulary spellings: ");
            prompt.push_str(&terms.join(", "));
        }
    }

    let t0 = Instant::now();
    for prov in order {
        let res = match prov {
            "cerebras" => groq::cerebras_cleanup_with_prompt(cfg, &prompt, transcript).await,
            "groq" => groq::cleanup_with_prompt(cfg, &prompt, transcript).await,
            "gemini" => {
                gemini::post_process(cfg, "gemini-3.8-flash", &prompt, transcript, Some("minimal")).await
            }
            _ => continue,
        };
        match res {
            Ok(out) if !out.trim().is_empty() => {
                let model_used = match prov {
                    "cerebras" => {
                        let m = cfg.cerebras_model.trim();
                        if m.is_empty() { groq::DEFAULT_CEREBRAS_MODEL.to_string() } else { m.to_string() }
                    }
                    "groq" => cfg.chat_model.clone(),
                    "gemini" => "gemini-3.8-flash".to_string(),
                    _ => prov.to_string(),
                };
                return (out.trim().to_string(), prov.to_string(), model_used, t0.elapsed().as_millis() as u64);
            }
            Ok(_) => tracing::warn!("android hybrid cleanup via {prov} returned empty; trying next"),
            Err(e) => tracing::warn!("android hybrid cleanup via {prov} failed ({e:#}); trying next"),
        }
    }
    (transcript.to_string(), String::new(), String::new(), t0.elapsed().as_millis() as u64)
}

/// Live dictation stage for Android UI polling:
/// 0 = idle, 1 = transcribing (Phase 1), 2 = polishing (Phase 2 / Hybrid cleanup).
static DICTATION_PHASE: std::sync::atomic::AtomicU8 = std::sync::atomic::AtomicU8::new(0);

struct DictationPhaseGuard;
impl Drop for DictationPhaseGuard {
    fn drop(&mut self) {
        DICTATION_PHASE.store(0, std::sync::atomic::Ordering::Relaxed);
    }
}

async fn process_android_audio(
    pcm_bytes: Vec<u8>,
    sample_rate: u32,
    opts: ProcessAudioOptions,
) -> ProcessAudioResult {
    // Ensure rustls has a crypto provider installed for this process/thread
    let _ = rustls::crypto::ring::default_provider().install_default();
    DICTATION_PHASE.store(1, std::sync::atomic::Ordering::Relaxed);
    let _phase_guard = DictationPhaseGuard;

    let pre_text = opts
        .pre_transcribed_text
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| s.to_string());

    if pcm_bytes.is_empty() && pre_text.is_none() {
        return ProcessAudioResult {
            error: "No audio captured.".to_string(),
            ..Default::default()
        };
    }

    let samples: Vec<i16> = pcm_bytes
        .chunks_exact(2)
        .map(|c| i16::from_le_bytes([c[0], c[1]]))
        .collect();

    let duration_ms = if sample_rate > 0 && !samples.is_empty() {
        ((samples.len() as u64) * 1000) / (sample_rate as u64)
    } else {
        0
    };

    let cfg = config::load();
    let db = match open_migrated_db(None) {
        Ok(d) => d,
        Err(e) => {
            tracing::error!("failed to open db on android: {e:#}");
            return ProcessAudioResult {
                error: format!("Database error: {e}"),
                ..Default::default()
            };
        }
    };

    let recording_id = uuid::Uuid::new_v4().to_string();
    let active_mode_id = opts
        .context_mode_id
        .unwrap_or_else(|| db::resolve_active_context_mode_id(&db, cfg.active_context_mode_id));
    let context_mode = db::get_context_mode(&db, active_mode_id)
        .ok()
        .flatten()
        .or_else(|| db::list_context_modes(&db).ok().and_then(|modes| modes.into_iter().next()));

    // Resolve vocabulary based on options
    let (mut vocabulary, active_vocab_ids) = if opts.vocab_enabled.unwrap_or(true) {
        if let Some(prof_id) = opts.vocab_profile_id {
            if prof_id > 0 {
                if let Ok(profiles) = db::list_vocabulary_profiles(&db) {
                    if let Some(p) = profiles.into_iter().find(|p| p.id == prof_id) {
                        (p.terms, vec![prof_id])
                    } else {
                        db::get_active_vocabulary_terms(&db).unwrap_or_default()
                    }
                } else {
                    db::get_active_vocabulary_terms(&db).unwrap_or_default()
                }
            } else {
                db::get_active_vocabulary_terms(&db).unwrap_or_default()
            }
        } else {
            db::get_active_vocabulary_terms(&db).unwrap_or_default()
        }
    } else {
        (Vec::new(), Vec::new())
    };

    if opts.vocab_enabled.unwrap_or(true) {
        if let Ok(dict) = db::list_dictionary(&db) {
            for entry in dict {
                if !vocabulary.contains(&entry.to_word) {
                    vocabulary.push(entry.to_word);
                }
            }
        }
    }

    // Mode-centric Phase 1 resolution (explicit option > active context mode > global config)
    let mode_lang = context_mode
        .as_ref()
        .map(|m| m.language.as_str())
        .filter(|s| !s.trim().is_empty() && *s != "auto");
    let lang = opts
        .language
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty() && *s != "auto")
        .or(mode_lang)
        .unwrap_or(cfg.language.as_str());

    let mode_stt_provider = context_mode
        .as_ref()
        .map(|m| m.stt_provider.as_str())
        .filter(|s| !s.trim().is_empty() && *s != "auto");
    let requested_provider = opts
        .stt_provider
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty() && *s != "auto")
        .or(mode_stt_provider)
        .unwrap_or(cfg.stt_provider.as_str());

    let requested_stt_model = opts
        .stt_model
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .or_else(|| {
            context_mode
                .as_ref()
                .map(|m| m.stt_model.as_str())
                .filter(|s| !s.trim().is_empty())
        });

    let use_local = pre_text.is_some() || local_asr::is_local_provider(requested_provider);
    let use_hybrid = if use_local {
        if let Some(explicit_hy) = opts.hybrid_cleanup_enabled {
            explicit_hy
        } else if let Some(req) = opts
            .stt_provider
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty() && *s != "auto")
        {
            local_asr::is_hybrid_provider(req)
        } else {
            local_asr::is_hybrid_provider(requested_provider)
                || context_mode
                    .as_ref()
                    .map(|m| m.hybrid_cleanup_enabled)
                    .unwrap_or(false)
        }
    } else {
        false
    };

    let has_gemini = cfg.has_gemini_key();
    let has_groq = cfg.has_api_key();

    // Only explicit Bengali tags prefer Gemini unconditionally; "auto" respects whichever key is configured
    // so Groq-only users are never blocked trying to call Gemini without a key.
    let is_explicit_bengali = !use_local && model_registry::is_bengali_lang(lang);
    let use_gemini = if use_local {
        false
    } else if requested_provider.eq_ignore_ascii_case("gemini") {
        has_gemini || !has_groq
    } else if requested_provider.eq_ignore_ascii_case("groq") {
        false
    } else if is_explicit_bengali {
        has_gemini
    } else {
        has_gemini && !has_groq
    };

    let mode_name_lc = context_mode
        .as_ref()
        .map(|m| m.name.to_lowercase())
        .unwrap_or_default();
    let is_coding = lang == "bn-IN-tech"
        || mode_name_lc.contains("code")
        || mode_name_lc.contains("coding")
        || mode_name_lc.contains("tech");
    let phase1_mode = opts
        .phase1_mode
        .as_deref()
        .unwrap_or_else(|| {
            context_mode
                .as_ref()
                .map(|m| m.default_phase1_mode.as_str())
                .unwrap_or("smart")
        });

    let app_pkg = opts
        .app_pkg
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("android.ime");
    let app_name = opts
        .app_name
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Swaralipi Keyboard");

    // Defer db::save_recording until STT finishes (and write local audio BEFORE inserting)
    // so opening Swaralipi mid-Gemini never displays a ghost "(Empty output)" / unplayable card.
    // Encode audio immediately ONLY when uploading to cloud STT; local TinyASR paths
    // defer archival Opus encoding off the critical text-insertion path.
    let cloud_audio: Option<Vec<u8>> = if !use_local && !samples.is_empty() {
        let opus = if sample_rate == 16000 {
            opus_encoder::encode_pcm_to_ogg_opus(&samples).unwrap_or_default()
        } else {
            Vec::new()
        };
        if !opus.is_empty() {
            Some(opus)
        } else {
            Some(wrap_pcm_as_wav(&pcm_bytes, sample_rate))
        }
    } else {
        None
    };

    let t_stt_start = Instant::now();
    let mut model_used = if use_local {
        "bn.tzf".to_string()
    } else if use_gemini {
        requested_stt_model
            .unwrap_or("gemini-3.5-transcribe")
            .to_string()
    } else {
        requested_stt_model
            .unwrap_or("whisper-large-v3-turbo")
            .to_string()
    };
    let mut used_provider_name = if use_local {
        "tinyasr"
    } else if use_gemini {
        "gemini"
    } else {
        "groq"
    };

    let transcript = if let Some(ready) = pre_text {
        local_asr::normalize_bengali_punctuation(&ready)
    } else if use_local {
        if !model_manager::is_pack_installed(model_manager::BENGALI_PACK_ID) {
            return ProcessAudioResult {
                recording_id,
                error: "Bengali TinyASR model is not installed yet. Download it from Settings → Local Models.".to_string(),
                ..Default::default()
            };
        }
        let local_lang = match local_asr::normalize_tinyasr_lang(lang) {
            Ok(l) => l.to_string(),
            Err(_) => cfg.tinyasr_language.clone(),
        };
        let pcm_f32 = local_asr::resample_to_16k_f32(&samples, sample_rate);
        let beam = cfg.tinyasr_beam;
        let low_cpu = cfg.tinyasr_low_cpu;
        let hotwords = vocabulary.clone();
        match tokio::task::spawn_blocking(move || {
            local_asr::transcribe_pcm_16k(&pcm_f32, &local_lang, beam, low_cpu, &hotwords)
        })
        .await
        {
            Ok(Ok(t)) => local_asr::normalize_bengali_punctuation(&t),
            Ok(Err(e)) => {
                tracing::error!("Android TinyASR failed: {e:#}");
                return ProcessAudioResult {
                    recording_id,
                    error: format!("TinyASR error: {e}"),
                    ..Default::default()
                };
            }
            Err(je) => {
                tracing::error!("Android TinyASR worker failed: {je}");
                return ProcessAudioResult {
                    recording_id,
                    error: format!("TinyASR worker error: {je}"),
                    ..Default::default()
                };
            }
        }
    } else if use_gemini {
        if !has_gemini {
            return ProcessAudioResult {
                recording_id,
                error: "Gemini API key is missing. Add it in Settings or switch engine.".to_string(),
                ..Default::default()
            };
        }
        let audio_bytes = cloud_audio.as_deref().unwrap_or(&[]);
        let gemini_pref_model = requested_stt_model.map(|m| {
            model_registry::migrate_legacy_model("gemini", m).unwrap_or(m)
        });
        match gemini::transcribe_with_fallback(
            &cfg,
            audio_bytes,
            &vocabulary,
            is_coding,
            Some(phase1_mode),
            gemini_pref_model,
            |failed, next, code| {
                tracing::warn!("Android Gemini fallback: {failed} failed ({code}), trying {next}...");
            },
        )
        .await
        {
            Ok((t, m)) => {
                model_used = m;
                used_provider_name = "gemini";
                t
            }
            Err(e) => {
                tracing::error!("Android Gemini STT fallback chain exhausted: {e:#}");
                if !is_explicit_bengali && has_groq {
                    let lang_opt = if lang == "auto" { None } else { Some(lang) };
                    match groq::transcribe_with_model(
                        &cfg,
                        audio_bytes.to_vec(),
                        &vocabulary,
                        requested_stt_model,
                        lang_opt,
                        None,
                    )
                    .await
                    {
                        Ok((t, gm)) => {
                            model_used = gm;
                            used_provider_name = "groq";
                            t
                        }
                        Err(ge) => {
                            tracing::error!("Android Groq fallback also failed: {ge:#}");
                            return ProcessAudioResult {
                                recording_id,
                                error: format!("Gemini failed ({e}); Groq fallback failed ({ge})"),
                                ..Default::default()
                            };
                        }
                    }
                } else {
                    return ProcessAudioResult {
                        recording_id,
                        error: format!("Gemini transcription failed: {e}"),
                        ..Default::default()
                    };
                }
            }
        }
    } else {
        if !has_groq {
            return ProcessAudioResult {
                recording_id,
                error: "Groq API key is missing. Add it in Settings or switch engine.".to_string(),
                ..Default::default()
            };
        }
        let audio_bytes = cloud_audio.as_deref().unwrap_or(&[]);
        let lang_opt = if lang == "auto" { None } else { Some(lang) };
        match groq::transcribe_with_model(
            &cfg,
            audio_bytes.to_vec(),
            &vocabulary,
            requested_stt_model,
            lang_opt,
            None,
        )
        .await
        {
            Ok((t, gm)) => {
                model_used = gm;
                used_provider_name = "groq";
                t
            }
            Err(e) => {
                tracing::warn!("Android Groq STT failed ({e:#}), trying Gemini fallback if available");
                if has_gemini {
                    let gemini_pref_model = requested_stt_model.map(|m| {
                        model_registry::migrate_legacy_model("gemini", m).unwrap_or(m)
                    });
                    match gemini::transcribe_with_fallback(
                        &cfg,
                        audio_bytes,
                        &vocabulary,
                        is_coding,
                        Some(phase1_mode),
                        gemini_pref_model,
                        |_, _, _| {},
                    )
                    .await
                    {
                        Ok((t, m)) => {
                            model_used = m;
                            used_provider_name = "gemini";
                            t
                        }
                        Err(ge) => {
                            tracing::error!("Android Gemini fallback also failed: {ge:#}");
                            return ProcessAudioResult {
                                recording_id,
                                error: format!("Groq failed ({e}); Gemini fallback failed ({ge})"),
                                ..Default::default()
                            };
                        }
                    }
                } else {
                    return ProcessAudioResult {
                        recording_id,
                        error: format!("Groq transcription failed: {e}"),
                        ..Default::default()
                    };
                }
            }
        }
    };

    let t_stt_ms = t_stt_start.elapsed().as_millis() as u64;

    // Apply post-STT dictionary replacements & snippets from SQLite RegexCache.
    let (after_dict, dict_hits) = regex_cache().apply_dictionary(&db, &transcript);
    let _ = db::bump_dictionary_hits(&db, &dict_hits);
    let (after_snips, _snip_hits) = regex_cache().apply_snippets(&db, &after_dict);
    let transcript = after_snips;

    let language_codes = if used_provider_name == "tinyasr" {
        vec![cfg.tinyasr_language.clone()]
    } else if used_provider_name == "gemini" {
        vec!["bn-IN".to_string(), "en-IN".to_string()]
    } else {
        vec![lang.to_string()]
    };

    // Persist audio file FIRST so the recording is immediately playable locally the moment its DB row exists.
    let (saved_audio_name, saved_audio_size) = if let Some(ref pre) = cloud_audio {
        let is_wav = pre.starts_with(b"RIFF");
        let fname = if is_wav {
            format!("{recording_id}.wav")
        } else {
            format!("{recording_id}.opus")
        };
        let mut sz = 0u64;
        if let Ok(dir) = config::recordings_dir() {
            let _ = std::fs::create_dir_all(&dir);
            if std::fs::write(dir.join(&fname), pre).is_ok() {
                sz = pre.len() as u64;
            }
        }
        (fname, sz)
    } else {
        (format!("{recording_id}.opus"), 0u64)
    };

    let _ = db::save_recording(
        &db,
        &recording_id,
        &saved_audio_name,
        duration_ms,
        saved_audio_size,
        false,
        Some(app_pkg),
        Some(app_name),
    );

    let transcription_try_id = db::save_transcription_try(
        &db,
        &recording_id,
        used_provider_name,
        &model_used,
        phase1_mode,
        &language_codes,
        &active_vocab_ids,
        &transcript,
        t_stt_ms,
    )
    .unwrap_or(0);

    // For local TinyASR paths (where cloud_audio was deferred), encode & write audio off the critical path.
    // For cloud paths, audio is already written above — only trigger optional WebDAV sync.
    if cloud_audio.is_none() && !samples.is_empty() {
        let rec_id_bg = recording_id.clone();
        let db_bg = db.clone();
        let cfg_bg = cfg.clone();
        tauri::async_runtime::spawn(async move {
            let (bytes, is_wav) = tokio::task::spawn_blocking(move || {
                let opus = if sample_rate == 16000 {
                    opus_encoder::encode_pcm_to_ogg_opus(&samples).unwrap_or_default()
                } else {
                    Vec::new()
                };
                if !opus.is_empty() {
                    (opus, false)
                } else {
                    (wrap_pcm_as_wav(&pcm_bytes, sample_rate), true)
                }
            })
            .await
            .unwrap_or_else(|_| (Vec::new(), false));
            if !bytes.is_empty() {
                if let Ok(dir) = config::recordings_dir() {
                    let _ = std::fs::create_dir_all(&dir);
                    let fname = if is_wav {
                        format!("{rec_id_bg}.wav")
                    } else {
                        format!("{rec_id_bg}.opus")
                    };
                    if std::fs::write(dir.join(&fname), &bytes).is_ok() {
                        let sz = bytes.len() as i64;
                        let conn = db_bg.lock();
                        let _ = conn.execute(
                            "UPDATE recordings SET audio_file_path = ?, file_size_bytes = ? WHERE id = ?",
                            rusqlite::params![fname, sz, rec_id_bg],
                        );
                    }
                    if cfg_bg.webdav_enabled && cfg_bg.webdav_auto_sync {
                        let _ = webdav::run_sync(&db_bg, &cfg_bg, &dir).await;
                    }
                }
            }
        });
    } else if cloud_audio.is_some() && cfg.webdav_enabled && cfg.webdav_auto_sync {
        let db_bg = db.clone();
        let cfg_bg = cfg.clone();
        tauri::async_runtime::spawn(async move {
            if let Ok(dir) = config::recordings_dir() {
                let _ = webdav::run_sync(&db_bg, &cfg_bg, &dir).await;
            }
        });
    }

    if transcript.trim().is_empty()
        || (used_provider_name == "groq" && groq::is_likely_hallucination(&transcript))
    {
        return ProcessAudioResult {
            recording_id,
            transcription_try_id,
            ..Default::default()
        };
    }

    let phase1_raw_text = transcript.clone();
    let mut post_process_try_id = None;
    let mut phase2_processed_text = String::new();

    // Honor explicit P2: OFF even on selection voice-edit.
    let allow_p2 = opts.phase2_enabled.unwrap_or(true);
    if let (true, Some(sel)) = (
        allow_p2,
        opts.selected_text.as_deref().filter(|s| !s.trim().is_empty()),
    ) {
        DICTATION_PHASE.store(2, std::sync::atomic::Ordering::Relaxed);
        let meta_prompt = "You are an expert editor. Follow the user's spoken instruction to transform the input text. Output ONLY the transformed text without preamble or quotes.";
        let input_content = format!("User Instruction: {}\n\nInput Text:\n{}", transcript, sel);
        let provider = opts
            .phase2_provider
            .as_deref()
            .or_else(|| context_mode.as_ref().map(|m| m.phase2_provider.as_str()))
            .unwrap_or("gemini");
        let prov_lc = provider.trim().to_ascii_lowercase();
        let raw_model = opts
            .phase2_model
            .as_deref()
            .or_else(|| context_mode.as_ref().map(|m| m.phase2_model.as_str()))
            .unwrap_or(if prov_lc == "cerebras" {
                groq::DEFAULT_CEREBRAS_MODEL
            } else if prov_lc == "groq" {
                "openai/gpt-oss-120b"
            } else {
                "gemini-3.8-flash"
            });
        let eff_model = model_registry::migrate_legacy_model(&prov_lc, raw_model)
            .unwrap_or(raw_model)
            .to_string();
        let t_p2 = Instant::now();

        let p2_res = match prov_lc.as_str() {
            "gemini" => {
                gemini::post_process(
                    &cfg,
                    &eff_model,
                    meta_prompt,
                    &input_content,
                    opts.thinking_level.as_deref(),
                )
                .await
            }
            "cerebras" => groq::cerebras_post_process(&cfg, &eff_model, meta_prompt, &input_content).await,
            _ => groq::post_process(&cfg, &eff_model, meta_prompt, &input_content).await,
        };
        let p2_lat = t_p2.elapsed().as_millis() as u64;

        if let Ok(out) = p2_res {
            if !out.trim().is_empty() {
                let pid = db::save_post_process_try(
                    &db,
                    &recording_id,
                    transcription_try_id,
                    "Voice Edit Selection",
                    provider,
                    &eff_model,
                    opts.thinking_level.as_deref(),
                    meta_prompt,
                    &out,
                    p2_lat,
                )
                .unwrap_or(0);
                post_process_try_id = Some(pid);
                phase2_processed_text = out;
            }
        }
    } else {
        let should_post_process = opts.phase2_enabled.unwrap_or_else(|| {
            context_mode.as_ref().map(|m| m.phase2_enabled).unwrap_or(false)
        });

        if should_post_process {
            DICTATION_PHASE.store(2, std::sync::atomic::Ordering::Relaxed);
            let cm = context_mode.as_ref();
            let provider = opts
                .phase2_provider
                .as_deref()
                .or_else(|| cm.map(|m| m.phase2_provider.as_str()))
                .unwrap_or("gemini");
            let prov_lc = provider.trim().to_ascii_lowercase();
            let raw_model = opts
                .phase2_model
                .as_deref()
                .or_else(|| cm.map(|m| m.phase2_model.as_str()))
                .unwrap_or(if prov_lc == "cerebras" {
                    groq::DEFAULT_CEREBRAS_MODEL
                } else if prov_lc == "groq" {
                    "openai/gpt-oss-120b"
                } else {
                    "gemini-3.8-flash"
                });
            let eff_model = model_registry::migrate_legacy_model(&prov_lc, raw_model)
                .unwrap_or(raw_model)
                .to_string();
            let think = opts
                .thinking_level
                .as_deref()
                .or_else(|| cm.and_then(|m| m.thinking_level.as_deref()));
            let prompt = cm
                .map(|m| m.system_prompt.as_str())
                .unwrap_or("Clean up and format this text nicely.");
            let mode_name = cm.map(|m| m.name.as_str()).unwrap_or("Custom");

            let t_p2 = Instant::now();
            let p2_res = match prov_lc.as_str() {
                "gemini" => gemini::post_process(&cfg, &eff_model, prompt, &transcript, think).await,
                "cerebras" => groq::cerebras_post_process(&cfg, &eff_model, prompt, &transcript).await,
                _ => groq::post_process(&cfg, &eff_model, prompt, &transcript).await,
            };
            let p2_lat = t_p2.elapsed().as_millis() as u64;

            if let Ok(out) = p2_res {
                if !out.trim().is_empty() {
                    let pid = db::save_post_process_try(
                        &db,
                        &recording_id,
                        transcription_try_id,
                        mode_name,
                        provider,
                        &eff_model,
                        think,
                        prompt,
                        &out,
                        p2_lat,
                    )
                    .unwrap_or(0);
                    post_process_try_id = Some(pid);
                    phase2_processed_text = out;
                }
            }
        } else if use_hybrid {
            DICTATION_PHASE.store(2, std::sync::atomic::Ordering::Relaxed);
            let (hy_out, hy_prov, hy_model, hy_ms) =
                run_hybrid_cleanup_mobile(&cfg, &transcript, &vocabulary).await;
            if !hy_prov.is_empty() && hy_out != transcript {
                let pid = db::save_post_process_try(
                    &db,
                    &recording_id,
                    transcription_try_id,
                    "Smart Hybrid Banglish Cleanup",
                    &hy_prov,
                    &hy_model,
                    None,
                    local_asr::HYBRID_BANGLISH_CLEANUP_PROMPT,
                    &hy_out,
                    hy_ms,
                )
                .unwrap_or(0);
                post_process_try_id = Some(pid);
                phase2_processed_text = hy_out;
            }
        }
    }

    let active_text = if !phase2_processed_text.is_empty() {
        phase2_processed_text.clone()
    } else {
        phase1_raw_text.clone()
    };

    // Synchronize to dictations table so Home/Insights stats update immediately
    {
        let conn = db.lock();
        let _ = db::sync_legacy_dictations_from_recordings(&conn);
    }
    #[cfg(target_os = "android")]
    {
        let _ = jni_bridge::call_main_activity_static("notifyRecordingsChanged");
    }

    ProcessAudioResult {
        recording_id,
        phase1_raw_text,
        phase2_processed_text,
        active_text,
        transcription_try_id,
        post_process_try_id,
        error: String::new(),
    }
}

fn get_action_prompt(action: &str) -> String {
    match action.to_lowercase().as_str() {
        "polish" => "You are an expert editor. Polish and improve this text for clarity, grammar, and natural flow while preserving its original meaning and tone. Output ONLY the polished text without preamble or quotes.".to_string(),
        "translate" => "Translate this text accurately. If it is English, translate into natural Bengali (বাংলা). If it is Bengali or another language, translate into fluent English. Output ONLY the translated text without preamble or quotes.".to_string(),
        "code" => "You are an expert software engineer. Refactor, format, or improve this code snippet. Output ONLY the transformed code directly without markdown code block fences if meant for inline insertion.".to_string(),
        "email" => "You are a professional assistant. Rewrite this text into a polished, clear, and professional email message. Output ONLY the email body without preamble or quotes.".to_string(),
        _ => "Improve and format this text nicely. Output ONLY the result without preamble or quotes.".to_string(),
    }
}

#[derive(Debug, Default, serde::Deserialize)]
struct TransformSelectionOptions {
    #[serde(default)]
    action: String,
    #[serde(default)]
    source_lang: Option<String>,
    #[serde(default)]
    target_lang: Option<String>,
    #[serde(default)]
    provider: Option<String>,
    #[serde(default)]
    model: Option<String>,
    #[serde(default)]
    custom_prompt: Option<String>,
}

fn friendly_lang_name(code: &str) -> &str {
    let trimmed = code.trim();
    match trimmed.to_ascii_lowercase().as_str() {
        "bn" | "bn-in" => "Bengali (বাংলা)",
        "en" | "en-us" | "en-in" => "English",
        "hi" | "hi-in" => "Hindi (हिन्दी)",
        "ar" => "Arabic (العربية)",
        "es" => "Spanish (Español)",
        "fr" => "French (Français)",
        "de" => "German (Deutsch)",
        "auto" | "" => "the detected source language",
        _ => trimmed,
    }
}

async fn transform_android_selection_v2(
    selected_text: String,
    opts: TransformSelectionOptions,
) -> String {
    if selected_text.trim().is_empty() {
        return selected_text;
    }
    let cfg = config::load();
    let prompt = if let Some(cp) = opts.custom_prompt.as_deref().filter(|s| !s.trim().is_empty()) {
        cp.to_string()
    } else if opts.action.eq_ignore_ascii_case("translate") {
        let src = friendly_lang_name(opts.source_lang.as_deref().unwrap_or("auto"));
        let dst = friendly_lang_name(opts.target_lang.as_deref().unwrap_or("en"));
        format!(
            "Translate the following text accurately and naturally from {src} into {dst}. Output ONLY the translated text without quotes, preamble, or explanations."
        )
    } else {
        get_action_prompt(&opts.action)
    };

    let req_prov = opts
        .provider
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty() && *s != "auto")
        .map(|s| s.to_ascii_lowercase());
    let req_model = opts
        .model
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty());

    if let Some(prov) = req_prov {
        let res = match prov.as_str() {
            "gemini" if cfg.has_gemini_key() => {
                let raw_m = req_model.unwrap_or("gemini-3.8-flash");
                let m = model_registry::migrate_legacy_model("gemini", raw_m).unwrap_or(raw_m);
                gemini::post_process(&cfg, m, &prompt, &selected_text, None).await
            }
            "groq" if cfg.has_api_key() => {
                let m = req_model.unwrap_or("openai/gpt-oss-120b");
                groq::post_process(&cfg, m, &prompt, &selected_text).await
            }
            "cerebras" if cfg.has_cerebras_key() => {
                let m = req_model.unwrap_or_else(|| {
                    if cfg.cerebras_model.trim().is_empty() {
                        groq::DEFAULT_CEREBRAS_MODEL
                    } else {
                        cfg.cerebras_model.trim()
                    }
                });
                groq::cerebras_post_process(&cfg, m, &prompt, &selected_text).await
            }
            _ => Err(anyhow::anyhow!("Requested provider unavailable")),
        };
        if let Ok(out) = res {
            if !out.trim().is_empty() {
                return out;
            }
        }
    }

    transform_android_selection(selected_text, opts.action, Some(prompt)).await
}

async fn transform_android_selection(
    selected_text: String,
    action_type: String,
    custom_prompt: Option<String>,
) -> String {
    if selected_text.trim().is_empty() {
        return selected_text;
    }
    let cfg = config::load();
    let prompt = if let Some(cp) = custom_prompt {
        if !cp.trim().is_empty() {
            cp
        } else {
            get_action_prompt(&action_type)
        }
    } else {
        get_action_prompt(&action_type)
    };

    if cfg.has_gemini_key() {
        match gemini::post_process(&cfg, "gemini-3.8-flash", &prompt, &selected_text, None).await {
            Ok(out) if !out.trim().is_empty() => out,
            _ => selected_text,
        }
    } else if cfg.has_api_key() {
        match groq::post_process(&cfg, "openai/gpt-oss-120b", &prompt, &selected_text).await {
            Ok(out) if !out.trim().is_empty() => out,
            _ => selected_text,
        }
    } else if cfg.has_cerebras_key() {
        let m = if cfg.cerebras_model.trim().is_empty() {
            groq::DEFAULT_CEREBRAS_MODEL
        } else {
            cfg.cerebras_model.trim()
        };
        match groq::cerebras_post_process(&cfg, m, &prompt, &selected_text).await {
            Ok(out) if !out.trim().is_empty() => out,
            _ => selected_text,
        }
    } else {
        selected_text
    }
}

async fn rerun_android_phase2(
    recording_id: String,
    transcription_try_id: i64,
    mode_id: i64,
    provider_override: Option<String>,
    model_override: Option<String>,
    thinking_level: Option<String>,
) -> String {
    let cfg = config::load();
    let db = match open_migrated_db(None) {
        Ok(d) => d,
        Err(_) => return String::new(),
    };

    let full = match db::get_full_recording(&db, &recording_id) {
        Ok(Some(f)) => f,
        _ => return String::new(),
    };

    let trans_try = match full.transcription_tries.into_iter().find(|t| t.id == transcription_try_id) {
        Some(t) => t,
        None => return String::new(),
    };

    let mode = db::get_context_mode(&db, mode_id)
        .ok()
        .flatten()
        .or_else(|| db::list_context_modes(&db).ok().and_then(|ms| ms.into_iter().next()));

    let mode_name = mode.as_ref().map(|m| m.name.clone()).unwrap_or_else(|| "Custom".to_string());
    let provider = provider_override
        .or_else(|| mode.as_ref().map(|m| m.phase2_provider.clone()))
        .unwrap_or_else(|| "gemini".to_string());
    let prov_lc = provider.trim().to_ascii_lowercase();
    let raw_model = model_override
        .or_else(|| mode.as_ref().map(|m| m.phase2_model.clone()))
        .unwrap_or_else(|| {
            if prov_lc == "cerebras" {
                groq::DEFAULT_CEREBRAS_MODEL.to_string()
            } else if prov_lc == "groq" {
                "openai/gpt-oss-120b".to_string()
            } else {
                "gemini-3.8-flash".to_string()
            }
        });
    let model = model_registry::migrate_legacy_model(&prov_lc, &raw_model)
        .unwrap_or(&raw_model)
        .to_string();
    let think = thinking_level.or_else(|| mode.as_ref().and_then(|m| m.thinking_level.clone()));
    let prompt = mode
        .as_ref()
        .map(|m| m.system_prompt.clone())
        .unwrap_or_else(|| "Clean up and format this text nicely.".to_string());

    let t_start = Instant::now();
    let res = match prov_lc.as_str() {
        "gemini" => gemini::post_process(&cfg, &model, &prompt, &trans_try.transcript_text, think.as_deref()).await,
        "cerebras" => groq::cerebras_post_process(&cfg, &model, &prompt, &trans_try.transcript_text).await,
        _ => groq::post_process(&cfg, &model, &prompt, &trans_try.transcript_text).await,
    };
    let lat = t_start.elapsed().as_millis() as u64;

    match res {
        Ok(out) if !out.trim().is_empty() => {
            let _ = db::save_post_process_try(
                &db,
                &recording_id,
                transcription_try_id,
                &mode_name,
                &provider,
                &model,
                think.as_deref(),
                &prompt,
                &out,
                lat,
            );
            out
        }
        _ => trans_try.transcript_text,
    }
}

fn get_recent_recordings_json(limit: u32) -> String {
    let db = match db::open() {
        Ok(d) => d,
        Err(_) => return "[]".to_string(),
    };
    let recs = db::list_full_recordings(&db, limit, 0).unwrap_or_default();
    let mut list = Vec::new();
    for r in recs {
        let active_text = r.post_process_tries.last().map(|p| p.output_text.clone())
            .or_else(|| r.transcription_tries.last().map(|t| t.transcript_text.clone()))
            .unwrap_or_default();
        let raw_text = r.transcription_tries.last().map(|t| t.transcript_text.clone()).unwrap_or_default();
        let mode = r.post_process_tries.last().map(|p| p.mode_name.clone())
            .or_else(|| r.transcription_tries.last().map(|t| t.mode.clone()))
            .unwrap_or_else(|| "Voice".to_string());

        let mut versions: Vec<Value> = Vec::new();
        let mut seen_texts: Vec<String> = Vec::new();

        // Latest polished/post-processed outputs first so page 0 is always the active final text.
        for p in r.post_process_tries.iter().rev() {
            let trimmed = p.output_text.trim().to_string();
            if trimmed.is_empty() || seen_texts.iter().any(|s| s == &trimmed) {
                continue;
            }
            seen_texts.push(trimmed);
            let short_model = p.model.split('/').last().unwrap_or(&p.model);
            let label = if p.mode_name.trim().is_empty() {
                format!("Polished · {short_model}")
            } else {
                format!("{} · {short_model}", p.mode_name.trim())
            };
            versions.push(json!({
                "label": label,
                "kind": "polished",
                "provider": p.provider,
                "model": p.model,
                "text": p.output_text,
            }));
        }

        // Raw Phase 1 transcription tries (latest first).
        for t in r.transcription_tries.iter().rev() {
            let trimmed = t.transcript_text.trim().to_string();
            if trimmed.is_empty() || seen_texts.iter().any(|s| s == &trimmed) {
                continue;
            }
            seen_texts.push(trimmed);
            let short_model = t.model.split('/').last().unwrap_or(&t.model);
            versions.push(json!({
                "label": format!("Raw · {short_model}"),
                "kind": "raw",
                "provider": t.provider,
                "model": t.model,
                "text": t.transcript_text,
            }));
        }

        list.push(json!({
            "id": r.recording.id,
            "created_at": r.recording.created_at,
            "duration_ms": r.recording.duration_ms,
            "active_text": active_text,
            "raw_text": raw_text,
            "mode": mode,
            "is_pinned": r.recording.is_pinned,
            "versions": versions
        }));
    }
    serde_json::to_string(&list).unwrap_or_else(|_| "[]".to_string())
}

fn get_vocabulary_profiles_json() -> String {
    let db = match db::open() {
        Ok(d) => d,
        Err(_) => return "[]".to_string(),
    };
    let profiles = db::list_vocabulary_profiles(&db).unwrap_or_default();
    let list: Vec<Value> = profiles.into_iter().map(|p| {
        json!({
            "id": p.id,
            "name": p.name,
            "description": p.description,
            "is_active": p.is_active,
            "term_count": p.terms.len(),
        })
    }).collect();
    serde_json::to_string(&list).unwrap_or_else(|_| "[]".to_string())
}

fn toggle_vocabulary_profile_jni(id: i64) -> bool {
    let db = match db::open() {
        Ok(d) => d,
        Err(_) => return false,
    };
    db::toggle_vocabulary_profile(&db, id).is_ok()
}

fn get_context_modes_json() -> String {
    let db = match open_migrated_db(None) {
        Ok(d) => d,
        Err(_) => return "[]".to_string(),
    };
    let modes = db::list_context_modes(&db).unwrap_or_default();
    let list: Vec<Value> = modes
        .into_iter()
        .map(|m| {
            json!({
                "id": m.id,
                "name": m.name,
                "icon": m.icon,
                "default_phase1_mode": m.default_phase1_mode,
                "phase2_enabled": m.phase2_enabled,
                "phase2_provider": m.phase2_provider,
                "phase2_model": m.phase2_model,
                "thinking_level": m.thinking_level,
                "language": m.language,
                "stt_provider": m.stt_provider,
                "stt_model": m.stt_model,
                "hybrid_cleanup_enabled": m.hybrid_cleanup_enabled,
            })
        })
        .collect();
    serde_json::to_string(&list).unwrap_or_else(|_| "[]".to_string())
}

#[cfg(target_os = "android")]
pub mod jni_bridge {
    use super::*;
    use jni::objects::{JByteArray, JClass, JString};
    use jni::sys::{jboolean, jint, jlong, jstring};
    use jni::JNIEnv;

    static JVM: std::sync::OnceLock<jni::JavaVM> = std::sync::OnceLock::new();

    pub fn call_main_activity_static(method: &str) -> Result<(), String> {
        let vm = JVM.get().ok_or_else(|| "JavaVM not initialized yet".to_string())?;
        let mut env = vm.attach_current_thread().map_err(|e| e.to_string())?;
        let class = env.find_class("com/swaralipi/app/MainActivity").map_err(|e| e.to_string())?;
        env.call_static_method(class, method, "()V", &[]).map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn call_main_activity_static_string(method: &str) -> Result<String, String> {
        let vm = JVM.get().ok_or_else(|| "JavaVM not initialized yet".to_string())?;
        let mut env = vm.attach_current_thread().map_err(|e| e.to_string())?;
        let class = env.find_class("com/swaralipi/app/MainActivity").map_err(|e| e.to_string())?;
        let val = env
            .call_static_method(class, method, "()Ljava/lang/String;", &[])
            .map_err(|e| e.to_string())?;
        let obj = val.l().map_err(|e| e.to_string())?;
        let jstr = JString::from(obj);
        let out: String = env.get_string(&jstr).map_err(|e| e.to_string())?.into();
        Ok(out)
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_initDataDir(
        mut env: JNIEnv,
        _class: JClass,
        dir_path: JString,
    ) {
        // Guarantee rustls has an active crypto provider for any background Android service
        let _ = rustls::crypto::ring::default_provider().install_default();

        if let Ok(vm) = env.get_java_vm() {
            let _ = JVM.set(vm);
        }
        if let Ok(p) = env.get_string(&dir_path) {
            let s: String = p.into();
            if !s.trim().is_empty() {
                let pb = std::path::PathBuf::from(s);
                config::set_android_app_dir(pb.clone());
                if let Ok(db) = db::open() {
                    ensure_legacy_json_migrated(&pb, &db);
                }
                spawn_idle_model_reaper();
                let cfg = config::load();
                if local_asr::is_local_provider(&cfg.stt_provider)
                    && model_manager::is_pack_installed(model_manager::BENGALI_PACK_ID)
                {
                    local_asr::prewarm(model_manager::BENGALI_PACK_ID);
                }
            }
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_processVoiceAudio(
        mut env: JNIEnv,
        _class: JClass,
        pcm_bytes: JByteArray,
        sample_rate: jint,
        language: JString,
        context_mode_id: jlong,
    ) -> jstring {
        let pcm_vec = env.convert_byte_array(&pcm_bytes).unwrap_or_default();
        let lang: String = env
            .get_string(&language)
            .map(|s| s.into())
            .unwrap_or_else(|_| "auto".to_string());

        let opts = ProcessAudioOptions {
            language: Some(lang),
            context_mode_id: Some(context_mode_id),
            ..Default::default()
        };

        let res = tauri::async_runtime::block_on(async move {
            process_android_audio(pcm_vec, sample_rate as u32, opts).await
        });

        let out = env.new_string(&res.active_text).unwrap_or_else(|_| env.new_string("").unwrap());
        out.into_raw()
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_processVoiceAudioWithOptions(
        mut env: JNIEnv,
        _class: JClass,
        pcm_bytes: JByteArray,
        sample_rate: jint,
        options_json: JString,
    ) -> jstring {
        let pcm_vec = env.convert_byte_array(&pcm_bytes).unwrap_or_default();
        let opt_str: String = env
            .get_string(&options_json)
            .map(|s| s.into())
            .unwrap_or_default();

        let opts: ProcessAudioOptions = serde_json::from_str(&opt_str).unwrap_or_default();

        let res = tauri::async_runtime::block_on(async move {
            process_android_audio(pcm_vec, sample_rate as u32, opts).await
        });

        let json_str = serde_json::to_string(&res).unwrap_or_else(|_| "{}".to_string());
        let out = env.new_string(&json_str).unwrap_or_else(|_| env.new_string("").unwrap());
        out.into_raw()
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_transformSelectedText(
        mut env: JNIEnv,
        _class: JClass,
        selected_text: JString,
        action_type: JString,
        custom_prompt: JString,
    ) -> jstring {
        let sel: String = env.get_string(&selected_text).map(|s| s.into()).unwrap_or_default();
        let act: String = env.get_string(&action_type).map(|s| s.into()).unwrap_or_default();
        let prompt: Option<String> = env.get_string(&custom_prompt).ok().map(|s| s.into()).filter(|s: &String| !s.trim().is_empty());

        let transformed = tauri::async_runtime::block_on(async move {
            transform_android_selection(sel, act, prompt).await
        });

        let out = env.new_string(&transformed).unwrap_or_else(|_| env.new_string("").unwrap());
        out.into_raw()
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_transformSelectedTextV2(
        mut env: JNIEnv,
        _class: JClass,
        selected_text: JString,
        options_json: JString,
    ) -> jstring {
        let sel: String = env.get_string(&selected_text).map(|s| s.into()).unwrap_or_default();
        let opt_str: String = env.get_string(&options_json).map(|s| s.into()).unwrap_or_default();
        let opts: TransformSelectionOptions = serde_json::from_str(&opt_str).unwrap_or_default();

        let transformed = tauri::async_runtime::block_on(async move {
            transform_android_selection_v2(sel, opts).await
        });

        let out = env.new_string(&transformed).unwrap_or_else(|_| env.new_string("").unwrap());
        out.into_raw()
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_rerunPhase2(
        mut env: JNIEnv,
        _class: JClass,
        recording_id: JString,
        transcription_try_id: jlong,
        mode_id: jlong,
        provider: JString,
        model: JString,
        thinking_level: JString,
    ) -> jstring {
        let rec_id: String = env.get_string(&recording_id).map(|s| s.into()).unwrap_or_default();
        let prov: Option<String> = env.get_string(&provider).ok().map(|s| s.into()).filter(|s: &String| !s.trim().is_empty());
        let mdl: Option<String> = env.get_string(&model).ok().map(|s| s.into()).filter(|s: &String| !s.trim().is_empty());
        let think: Option<String> = env.get_string(&thinking_level).ok().map(|s| s.into()).filter(|s: &String| !s.trim().is_empty());

        let res = tauri::async_runtime::block_on(async move {
            rerun_android_phase2(rec_id, transcription_try_id, mode_id, prov, mdl, think).await
        });

        let out = env.new_string(&res).unwrap_or_else(|_| env.new_string("").unwrap());
        out.into_raw()
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_getRecentRecordings(
        env: JNIEnv,
        _class: JClass,
        limit: jint,
    ) -> jstring {
        let json_str = get_recent_recordings_json(limit as u32);
        let out = env.new_string(&json_str).unwrap_or_else(|_| env.new_string("").unwrap());
        out.into_raw()
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_getVocabularyProfiles(
        env: JNIEnv,
        _class: JClass,
    ) -> jstring {
        let json_str = get_vocabulary_profiles_json();
        let out = env.new_string(&json_str).unwrap_or_else(|_| env.new_string("").unwrap());
        out.into_raw()
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_toggleVocabularyProfile(
        _env: JNIEnv,
        _class: JClass,
        id: jlong,
        _active: jboolean,
    ) -> jboolean {
        if toggle_vocabulary_profile_jni(id) {
            1
        } else {
            0
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_getContextModes(
        env: JNIEnv,
        _class: JClass,
    ) -> jstring {
        let json_str = get_context_modes_json();
        let out = env.new_string(&json_str).unwrap_or_else(|_| env.new_string("").unwrap());
        out.into_raw()
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_getActiveContextModeId(
        _env: JNIEnv,
        _class: JClass,
    ) -> jlong {
        let cfg = config::load();
        match open_migrated_db(None) {
            Ok(db) => db::resolve_active_context_mode_id(&db, cfg.active_context_mode_id) as jlong,
            Err(_) => cfg.active_context_mode_id.max(1) as jlong,
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_setActiveContextModeId(
        _env: JNIEnv,
        _class: JClass,
        id: jlong,
    ) -> jlong {
        let mut cfg = config::load();
        let resolved = match open_migrated_db(None) {
            Ok(db) => db::set_active_context_mode_id(&db, id as i64).unwrap_or(id as i64),
            Err(_) => id as i64,
        };
        cfg.active_context_mode_id = resolved;
        let _ = config::save(&cfg);
        let _ = call_main_activity_static("notifyContextModeChanged");
        resolved as jlong
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_getDictationPhase(
        _env: JNIEnv,
        _class: JClass,
    ) -> jint {
        DICTATION_PHASE.load(std::sync::atomic::Ordering::Relaxed) as jint
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_getLocalModelStatus(
        mut env: JNIEnv,
        _class: JClass,
        pack_id: JString,
    ) -> jstring {
        let id: String = env
            .get_string(&pack_id)
            .map(|s| s.into())
            .unwrap_or_else(|_| model_manager::BENGALI_PACK_ID.to_string());
        let is_loaded = local_asr::loaded_pack_id().as_deref() == Some(id.as_str());
        let json_str = match model_manager::pack_status(&id, is_loaded) {
            Ok(st) => serde_json::to_string(&st).unwrap_or_else(|_| "{}".to_string()),
            Err(_) => "{}".to_string(),
        };
        let out = env.new_string(&json_str).unwrap_or_else(|_| env.new_string("{}").unwrap());
        out.into_raw()
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_unloadLocalModel(
        _env: JNIEnv,
        _class: JClass,
    ) -> jboolean {
        if local_asr::unload() { 1 } else { 0 }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_prewarmLocalModel(
        mut env: JNIEnv,
        _class: JClass,
        pack_id: JString,
    ) {
        let id: String = env
            .get_string(&pack_id)
            .map(|s| s.into())
            .unwrap_or_else(|_| model_manager::BENGALI_PACK_ID.to_string());
        if model_manager::is_pack_installed(&id) {
            local_asr::prewarm(&id);
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_startLiveLocalSession(
        mut env: JNIEnv,
        _class: JClass,
        language: JString,
        hotwords_json: JString,
    ) -> jstring {
        // Cancel any lingering session cleanly before starting a fresh one.
        if let Ok(mut guard) = live_session_slot().lock() {
            if let Some(prev) = guard.take() {
                prev.cancel();
            }
        }
        let cfg = config::load();
        let raw_lang: String = env
            .get_string(&language)
            .map(|s| s.into())
            .unwrap_or_else(|_| cfg.tinyasr_language.clone());
        let norm_lang = match local_asr::normalize_tinyasr_lang(&raw_lang) {
            Ok(l) => l.to_string(),
            Err(_) => cfg.tinyasr_language.clone(),
        };
        let hw_str: String = env
            .get_string(&hotwords_json)
            .map(|s| s.into())
            .unwrap_or_default();
        let hotwords: Vec<String> = serde_json::from_str(&hw_str).unwrap_or_default();

        let status = match local_asr::LiveSessionHandle::start(
            &norm_lang,
            cfg.tinyasr_beam,
            cfg.tinyasr_low_cpu,
            hotwords,
        ) {
            Ok(handle) => {
                if let Ok(mut guard) = live_session_slot().lock() {
                    *guard = Some(handle);
                }
                "ok".to_string()
            }
            Err(e) => format!("error:{e}"),
        };
        let out = env
            .new_string(&status)
            .unwrap_or_else(|_| env.new_string("error:jni").unwrap());
        out.into_raw()
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_pushLiveAudioChunk(
        env: JNIEnv,
        _class: JClass,
        pcm_bytes: JByteArray,
        sample_rate: jint,
    ) -> jstring {
        let bytes = env.convert_byte_array(&pcm_bytes).unwrap_or_default();
        let samples: Vec<i16> = bytes
            .chunks_exact(2)
            .map(|c| i16::from_le_bytes([c[0], c[1]]))
            .collect();
        let preview = if let Ok(guard) = live_session_slot().lock() {
            if let Some(handle) = guard.as_ref() {
                handle.push_chunk(samples, sample_rate.max(8000) as u32)
            } else {
                String::new()
            }
        } else {
            String::new()
        };
        let out = env
            .new_string(&preview)
            .unwrap_or_else(|_| env.new_string("").unwrap());
        out.into_raw()
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_finishLiveLocalSession(
        env: JNIEnv,
        _class: JClass,
    ) -> jstring {
        let handle = live_session_slot().lock().ok().and_then(|mut g| g.take());
        let text = match handle {
            Some(h) => h.finish().unwrap_or_default(),
            None => String::new(),
        };
        let out = env
            .new_string(&text)
            .unwrap_or_else(|_| env.new_string("").unwrap());
        out.into_raw()
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_cancelLiveLocalSession(
        _env: JNIEnv,
        _class: JClass,
    ) {
        if let Ok(mut guard) = live_session_slot().lock() {
            if let Some(h) = guard.take() {
                h.cancel();
            }
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_swaralipi_app_SwaralipiBridge_syncWebdav(
        env: JNIEnv,
        _class: JClass,
    ) -> jstring {
        let status = tauri::async_runtime::block_on(async move {
            let cfg = config::load();
            if !cfg.webdav_enabled {
                return "WebDAV sync disabled".to_string();
            }
            if let Ok(dir) = config::recordings_dir() {
                if let Ok(db) = db::open() {
                    match webdav::run_sync(&db, &cfg, &dir).await {
                        Ok(res) => res.message,
                        Err(e) => format!("Sync error: {e:#}"),
                    }
                } else {
                    "Database init failed".to_string()
                }
            } else {
                "Recordings dir unavailable".to_string()
            }
        });

        let out = env.new_string(&status).unwrap_or_else(|_| env.new_string("").unwrap());
        out.into_raw()
    }
}

// ---------- Entry point ----------

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    // rustls 0.23 (transitively pulled in by reqwest's rustls-tls
    // feature) refuses to operate until a CryptoProvider is installed
    // in the process-default registry. On Windows + macOS reqwest
    // falls back to a native TLS backend so this never trips, but on
    // Android there is no native backend — the first reqwest call
    // (which Tauri's IPC layer makes internally on the first
    // invoke) panics with "No provider set" and aborts the process.
    // Install ring early; .ok() so a re-init from a hot-reload or a
    // duplicate caller doesn't itself panic.
    let _ = rustls::crypto::ring::default_provider().install_default();

    tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_notification::init())
        .setup(|app| {
            if let Ok(dir) = app.path().app_data_dir() {
                config::set_android_app_dir(dir.clone());
                if let Ok(db) = db::open() {
                    ensure_legacy_json_migrated(&dir, &db);
                }
            }
            spawn_idle_model_reaper();
            // Live model discovery on Android is handled by `model_registry.rs`
            // (the legacy `model_config::spawn_model_config_watcher` is desktop-only).
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            // Startup
            get_config,
            save_config,
            get_autostart,
            set_autostart,
            set_tray_visible,
            // Home + Insights
            get_home_stats,
            get_recent_dictations,
            delete_dictation,
            get_insights_usage,
            get_voice_stats,
            refresh_voice_narrative,
            // Dictionary + corrections
            list_dictionary,
            correction_suggestions,
            list_corrections,
            add_dictionary_entry,
            update_dictionary_entry,
            delete_dictionary_entry,
            dismiss_correction_suggestion,
            // Snippets
            list_snippets,
            add_snippet,
            update_snippet,
            delete_snippet,
            // Transforms
            list_transforms,
            list_transform_slot_statuses,
            add_transform,
            update_transform,
            delete_transform,
            set_default_transform,
            reset_transforms,
            run_transform_on_text,
            // Notes / scratchpad
            list_notes,
            create_note,
            update_note,
            delete_note,
            // Settings
            validate_api_key,
            list_cerebras_models,
            list_gemini_models,
            get_model_registry,
            refresh_model_registry,
            get_stt_recommendations,
            get_local_models_status,
            download_local_model,
            cancel_local_model_download,
            delete_local_model,
            import_local_model,
            unload_local_model,
            transcribe_dictate_sample,
            get_overlay_snoozed_until,
            resume_overlay,
            // Overlay / scratchpad windows
            set_overlay_height,
            open_scratchpad,
            complete_onboarding,
            open_keyboard_settings,
            show_keyboard_picker,
            get_android_permissions_status,
            open_accessibility_settings,
            open_overlay_settings,
            request_microphone_permission,
            refresh_floating_bubble,
            // V2 Multi-Phase Dictation & History
            list_recordings_v2,
            count_recordings_v2,
            get_full_recording_v2,
            delete_recording_v2,
            toggle_recording_pinned,
            get_recording_audio_bytes,
            get_audio_storage_stats,
            prune_local_audio_now,
            auto_prune_local_audio,
            list_context_modes,
            get_context_mode,
            save_context_mode,
            delete_context_mode,
            set_active_context_mode,
            list_vocabulary_profiles,
            save_vocabulary_profile,
            toggle_vocabulary_profile,
            delete_vocabulary_profile,
            rerun_transcription,
            rerun_post_process,
            // WebDAV Cloud Sync
            test_webdav_connection,
            sync_webdav_now,
            backup_webdav_credentials,
            restore_webdav_backup,
            get_webdav_sync_status,
            prune_unpinned_cloud_audio,
        ])
        .run(tauri::generate_context!())
        .expect("error while running Swaralipi on mobile");
}
