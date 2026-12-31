// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Swaralipi contributors

//! Cross-platform model manager for on-device TinyASR packs.
//!
//! Stores unpacked runtime files (`.tzf` and `silero_vad.onnx`) plus a local
//! `manifest.json` inside `config::config_dir()?.join("models")` so:
//!   - Models are never bundled inside the APK or Windows installer.
//!   - Models sit strictly outside `recordings/` and are never uploaded via WebDAV.
//!   - Path resolution stays dynamic and rebrand-safe (no hardcoded app folder names).
//!
//! Downloads stream into `.gz.part`, verify optional SHA-256 checksums,
//! decompress via `flate2` into `.tmp`, and atomically swap into place so a
//! failed or cancelled download can never corrupt an installed working model.

use crate::config::config_dir;
use anyhow::{anyhow, Context, Result};
use flate2::read::GzDecoder;
use futures::StreamExt;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::OnceLock;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

/// Exact `dkaraush/tinyasr` git revision pinned in `src-tauri/Cargo.toml`.
pub const PINNED_TINYASR_REV: &str = "c2e03f26442ab2e4b9e14c3919a85eede2f86d84";

/// Official Hugging Face runtime model directory for TinyASR.
pub const HF_MODELS_BASE_URL: &str =
    "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models";

/// Initial Bengali pack ID (dedicated `bn.tzf.gz` + shared `silero_vad.onnx.gz`).
pub const BENGALI_PACK_ID: &str = "bn";

/// Current manifest schema version.
pub const MANIFEST_SCHEMA_VERSION: u32 = 1;

const MANIFEST_FILE: &str = "manifest.json";
const DOWNLOAD_TIMEOUT: Duration = Duration::from_secs(300);
const CONNECT_TIMEOUT: Duration = Duration::from_secs(20);

/// Specification for a single downloadable runtime model file.
#[derive(Clone, Debug)]
pub struct ModelFileSpec {
    pub id: &'static str,
    pub filename_gz: &'static str,
    pub filename: &'static str,
    pub download_url: &'static str,
    pub min_bytes_gz: u64,
    pub approx_bytes_gz: u64,
    /// Optional pinned SHA-256 hex digest of the compressed `.gz` archive.
    pub expected_sha256_compressed: Option<&'static str>,
    /// Optional pinned SHA-256 hex digest of the unpacked runtime file.
    pub expected_sha256_uncompressed: Option<&'static str>,
}

/// Specification for a logical language model pack.
#[derive(Clone, Debug)]
pub struct ModelPackSpec {
    pub id: &'static str,
    pub display_name: &'static str,
    pub languages: &'static [&'static str],
    pub asr_filename: &'static str,
    pub vad_filename: &'static str,
    pub files: &'static [ModelFileSpec],
}

static BENGALI_PACK_FILES: &[ModelFileSpec] = &[
    ModelFileSpec {
        id: "bn_asr",
        filename_gz: "bn.tzf.gz",
        filename: "bn.tzf",
        download_url: "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/bn.tzf.gz",
        min_bytes_gz: 10 * 1024 * 1024,
        approx_bytes_gz: 35_834_382, // 35.8 MB
        expected_sha256_compressed: None,
        expected_sha256_uncompressed: None,
    },
    ModelFileSpec {
        id: "silero_vad",
        filename_gz: "silero_vad.onnx.gz",
        filename: "silero_vad.onnx",
        download_url: "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/silero_vad.onnx.gz",
        min_bytes_gz: 500 * 1024,
        approx_bytes_gz: 1_936_861, // 1.94 MB
        expected_sha256_compressed: None,
        expected_sha256_uncompressed: None,
    },
];

/// Available TinyASR model packs. Phase 7 ships Bengali only; future phases
/// can append optional packs (e.g. `en-es-it-pt`, `tinylid`) to this slice.
pub static MODEL_PACKS: &[ModelPackSpec] = &[ModelPackSpec {
    id: BENGALI_PACK_ID,
    display_name: "Bengali (TinyASR INT4)",
    languages: &["bn"],
    asr_filename: "bn.tzf",
    vad_filename: "silero_vad.onnx",
    files: BENGALI_PACK_FILES,
}];

/// Metadata persisted for each installed unpacked file inside `manifest.json`.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct InstalledFileMeta {
    pub id: String,
    pub filename: String,
    pub bytes: u64,
    pub sha256: String,
}

/// Persisted manifest describing installed local TinyASR packs.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct ModelManifest {
    pub schema_version: u32,
    pub tinyasr_rev: String,
    pub packs: Vec<InstalledPackRecord>,
}

impl Default for ModelManifest {
    fn default() -> Self {
        Self {
            schema_version: MANIFEST_SCHEMA_VERSION,
            tinyasr_rev: PINNED_TINYASR_REV.to_string(),
            packs: Vec::new(),
        }
    }
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct InstalledPackRecord {
    pub pack_id: String,
    pub installed_at_unix: i64,
    pub files: Vec<InstalledFileMeta>,
}

/// Progress update emitted during model download / extraction.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct ModelDownloadProgress {
    pub pack_id: String,
    pub file_id: String,
    pub filename: String,
    pub stage: String, // "downloading" | "verifying" | "extracting" | "complete" | "cancelled" | "error"
    pub bytes_done: u64,
    pub bytes_total: Option<u64>,
    pub percent: f32,
    pub message: Option<String>,
}

/// Status snapshot surfaced to Settings UI (Windows & Android).
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct LocalModelStatus {
    pub pack_id: String,
    pub display_name: String,
    pub languages: Vec<String>,
    pub installed: bool,
    pub corrupt: bool,
    pub total_bytes: u64,
    pub approx_download_bytes: u64,
    pub loaded_in_ram: bool,
    pub models_dir: String,
    pub missing_files: Vec<String>,
    pub installed_at_unix: Option<i64>,
    pub tinyasr_rev: String,
}

static CANCEL_DOWNLOAD: OnceLock<AtomicBool> = OnceLock::new();

fn cancel_flag() -> &'static AtomicBool {
    CANCEL_DOWNLOAD.get_or_init(|| AtomicBool::new(false))
}

pub fn request_cancel() {
    cancel_flag().store(true, Ordering::SeqCst);
}

pub fn reset_cancel() {
    cancel_flag().store(false, Ordering::SeqCst);
}

pub fn is_cancelled() -> bool {
    cancel_flag().load(Ordering::SeqCst)
}

/// Dynamic models directory derived from `config::config_dir()`.
/// Strictly outside `recordings/` so WebDAV never syncs model weights.
pub fn models_dir() -> Result<PathBuf> {
    let dir = config_dir()?.join("models");
    fs::create_dir_all(&dir).with_context(|| format!("creating models dir {:?}", dir))?;
    Ok(dir)
}

pub fn pack_spec(pack_id: &str) -> Result<&'static ModelPackSpec> {
    let id = pack_id.trim().to_ascii_lowercase();
    MODEL_PACKS
        .iter()
        .find(|p| p.id == id)
        .ok_or_else(|| anyhow!("Unknown local ASR model pack: '{pack_id}'"))
}

pub fn pack_paths(pack_id: &str) -> Result<(PathBuf, PathBuf)> {
    let spec = pack_spec(pack_id)?;
    let dir = models_dir()?;
    Ok((dir.join(spec.asr_filename), dir.join(spec.vad_filename)))
}

pub fn manifest_path(dir: &Path) -> PathBuf {
    dir.join(MANIFEST_FILE)
}

pub fn load_manifest_from(dir: &Path) -> ModelManifest {
    let path = manifest_path(dir);
    let Ok(text) = fs::read_to_string(&path) else {
        return ModelManifest::default();
    };
    serde_json::from_str(&text).unwrap_or_default()
}

pub fn save_manifest_to(dir: &Path, manifest: &ModelManifest) -> Result<()> {
    fs::create_dir_all(dir).with_context(|| format!("creating dir {:?}", dir))?;
    let path = manifest_path(dir);
    let tmp = dir.join(format!("{MANIFEST_FILE}.tmp"));
    let json = serde_json::to_string_pretty(manifest).context("serializing model manifest")?;
    {
        let mut f = File::create(&tmp).with_context(|| format!("creating {:?}", tmp))?;
        f.write_all(json.as_bytes())?;
        f.sync_all()?;
    }
    atomic_replace_file(&tmp, &path)?;
    Ok(())
}

/// Checks if every file required by `pack_id` exists and is non-empty on disk.
pub fn is_pack_installed_in(dir: &Path, pack_id: &str) -> bool {
    let Ok(spec) = pack_spec(pack_id) else {
        return false;
    };
    spec.files.iter().all(|f| {
        let p = dir.join(f.filename);
        fs::metadata(&p).map(|m| m.is_file() && m.len() > 0).unwrap_or(false)
    })
}

pub fn is_pack_installed(pack_id: &str) -> bool {
    models_dir()
        .map(|dir| is_pack_installed_in(&dir, pack_id))
        .unwrap_or(false)
}

/// Builds a status report for a model pack without touching the network.
pub fn pack_status_in(dir: &Path, pack_id: &str, loaded_in_ram: bool) -> Result<LocalModelStatus> {
    let spec = pack_spec(pack_id)?;
    let manifest = load_manifest_from(dir);
    let record = manifest.packs.iter().find(|p| p.pack_id == spec.id);

    let mut missing_files = Vec::new();
    let mut total_bytes = 0u64;
    let mut corrupt = false;

    for file in spec.files {
        let path = dir.join(file.filename);
        match fs::metadata(&path) {
            Ok(meta) if meta.is_file() && meta.len() > 0 => {
                total_bytes += meta.len();
                if let Some(rec) = record {
                    if let Some(expected) = rec.files.iter().find(|f| f.filename == file.filename) {
                        if expected.bytes != meta.len() {
                            corrupt = true;
                        }
                    }
                }
            }
            _ => missing_files.push(file.filename.to_string()),
        }
    }

    let approx_download_bytes: u64 = spec.files.iter().map(|f| f.approx_bytes_gz).sum();
    let installed = missing_files.is_empty() && !corrupt;

    Ok(LocalModelStatus {
        pack_id: spec.id.to_string(),
        display_name: spec.display_name.to_string(),
        languages: spec.languages.iter().map(|s| s.to_string()).collect(),
        installed,
        corrupt,
        total_bytes,
        approx_download_bytes,
        loaded_in_ram,
        models_dir: dir.to_string_lossy().to_string(),
        missing_files,
        installed_at_unix: record.map(|r| r.installed_at_unix),
        tinyasr_rev: PINNED_TINYASR_REV.to_string(),
    })
}

pub fn pack_status(pack_id: &str, loaded_in_ram: bool) -> Result<LocalModelStatus> {
    let dir = models_dir()?;
    pack_status_in(&dir, pack_id, loaded_in_ram)
}

/// Streams a model pack from Hugging Face into `models_dir()`, verifies
/// archive integrity, gunzips atomically, and updates `manifest.json`.
pub async fn download_pack<F>(pack_id: &str, mut on_progress: F) -> Result<InstalledPackRecord>
where
    F: FnMut(ModelDownloadProgress),
{
    let spec = pack_spec(pack_id)?;
    let dir = models_dir()?;
    download_pack_to(&dir, spec, &mut on_progress).await
}

async fn download_pack_to<F>(
    dir: &Path,
    spec: &ModelPackSpec,
    on_progress: &mut F,
) -> Result<InstalledPackRecord>
where
    F: FnMut(ModelDownloadProgress),
{
    fs::create_dir_all(dir).with_context(|| format!("creating dir {:?}", dir))?;
    reset_cancel();

    let client = reqwest::Client::builder()
        .connect_timeout(CONNECT_TIMEOUT)
        .timeout(DOWNLOAD_TIMEOUT)
        .build()
        .context("building HTTP client for model download")?;

    let mut installed_files = Vec::with_capacity(spec.files.len());
    let total_approx: u64 = spec.files.iter().map(|f| f.approx_bytes_gz).sum();
    let mut completed_approx = 0u64;

    for file_spec in spec.files {
        if is_cancelled() {
            on_progress(ModelDownloadProgress {
                pack_id: spec.id.to_string(),
                file_id: file_spec.id.to_string(),
                filename: file_spec.filename_gz.to_string(),
                stage: "cancelled".to_string(),
                bytes_done: completed_approx,
                bytes_total: Some(total_approx),
                percent: pct(completed_approx, total_approx),
                message: Some("Download cancelled.".to_string()),
            });
            return Err(anyhow!("Model download cancelled"));
        }

        let part_path = dir.join(format!("{}.part", file_spec.filename_gz));
        let tmp_path = dir.join(format!("{}.tmp", file_spec.filename));
        let final_path = dir.join(file_spec.filename);

        let dl_result = download_and_extract_one(
            &client,
            spec.id,
            file_spec,
            &part_path,
            &tmp_path,
            &final_path,
            completed_approx,
            total_approx,
            on_progress,
        )
        .await;

        // Always remove temp artifacts so partial bytes never accumulate on disk.
        let _ = fs::remove_file(&part_path);
        let _ = fs::remove_file(&tmp_path);

        let meta = dl_result?;
        completed_approx += file_spec.approx_bytes_gz;
        installed_files.push(meta);
    }

    let record = InstalledPackRecord {
        pack_id: spec.id.to_string(),
        installed_at_unix: now_unix_secs(),
        files: installed_files,
    };

    let mut manifest = load_manifest_from(dir);
    manifest.schema_version = MANIFEST_SCHEMA_VERSION;
    manifest.tinyasr_rev = PINNED_TINYASR_REV.to_string();
    manifest.packs.retain(|p| p.pack_id != spec.id);
    manifest.packs.push(record.clone());
    save_manifest_to(dir, &manifest)?;

    on_progress(ModelDownloadProgress {
        pack_id: spec.id.to_string(),
        file_id: spec.id.to_string(),
        filename: spec.asr_filename.to_string(),
        stage: "complete".to_string(),
        bytes_done: total_approx,
        bytes_total: Some(total_approx),
        percent: 100.0,
        message: Some("Model installed and ready for offline use.".to_string()),
    });

    Ok(record)
}

#[allow(clippy::too_many_arguments)]
async fn download_and_extract_one<F>(
    client: &reqwest::Client,
    pack_id: &str,
    file_spec: &ModelFileSpec,
    part_path: &Path,
    tmp_path: &Path,
    final_path: &Path,
    completed_approx: u64,
    total_approx: u64,
    on_progress: &mut F,
) -> Result<InstalledFileMeta>
where
    F: FnMut(ModelDownloadProgress),
{
    let resp = client
        .get(file_spec.download_url)
        .send()
        .await
        .with_context(|| format!("downloading {}", file_spec.filename_gz))?;

    let status = resp.status();
    if !status.is_success() {
        return Err(anyhow!(
            "HTTP {status} while downloading {}",
            file_spec.filename_gz
        ));
    }

    let content_len = resp.content_length();
    let mut stream = resp.bytes_stream();
    let mut hasher = Sha256::new();
    let mut out = File::create(part_path)
        .with_context(|| format!("creating temp archive {:?}", part_path))?;
    let mut downloaded = 0u64;
    let mut last_emit = 0u64;

    while let Some(chunk_res) = stream.next().await {
        if is_cancelled() {
            drop(out);
            return Err(anyhow!("Model download cancelled"));
        }
        let chunk = chunk_res.with_context(|| format!("reading stream for {}", file_spec.filename_gz))?;
        out.write_all(&chunk)
            .with_context(|| format!("writing {:?}", part_path))?;
        hasher.update(&chunk);
        downloaded += chunk.len() as u64;

        // Throttle UI progress callbacks (~256 KB steps) to keep IPC smooth.
        if downloaded - last_emit >= 256 * 1024 || content_len == Some(downloaded) {
            last_emit = downloaded;
            let file_total = content_len.unwrap_or(file_spec.approx_bytes_gz);
            let global_done = completed_approx + downloaded.min(file_total);
            on_progress(ModelDownloadProgress {
                pack_id: pack_id.to_string(),
                file_id: file_spec.id.to_string(),
                filename: file_spec.filename_gz.to_string(),
                stage: "downloading".to_string(),
                bytes_done: global_done,
                bytes_total: Some(total_approx.max(global_done)),
                percent: pct(global_done, total_approx.max(global_done)).min(95.0),
                message: None,
            });
        }
    }

    out.sync_all().with_context(|| format!("flushing {:?}", part_path))?;
    drop(out);

    if downloaded < file_spec.min_bytes_gz {
        return Err(anyhow!(
            "Downloaded {} is unexpectedly small ({downloaded} bytes)",
            file_spec.filename_gz
        ));
    }
    if let Some(expected_len) = content_len {
        if downloaded != expected_len {
            return Err(anyhow!(
                "Incomplete download for {}: got {downloaded} of {expected_len} bytes",
                file_spec.filename_gz
            ));
        }
    }

    on_progress(ModelDownloadProgress {
        pack_id: pack_id.to_string(),
        file_id: file_spec.id.to_string(),
        filename: file_spec.filename_gz.to_string(),
        stage: "verifying".to_string(),
        bytes_done: completed_approx + downloaded,
        bytes_total: Some(total_approx.max(completed_approx + downloaded)),
        percent: 96.0,
        message: Some(format!("Verifying {}...", file_spec.filename_gz)),
    });

    let gz_sha256 = hex_encode(&hasher.finalize());
    if let Some(expected_hex) = file_spec.expected_sha256_compressed {
        if !gz_sha256.eq_ignore_ascii_case(expected_hex) {
            return Err(anyhow!(
                "SHA-256 mismatch for {}: expected {expected_hex}, got {gz_sha256}",
                file_spec.filename_gz
            ));
        }
    }

    on_progress(ModelDownloadProgress {
        pack_id: pack_id.to_string(),
        file_id: file_spec.id.to_string(),
        filename: file_spec.filename.to_string(),
        stage: "extracting".to_string(),
        bytes_done: completed_approx + downloaded,
        bytes_total: Some(total_approx.max(completed_approx + downloaded)),
        percent: 98.0,
        message: Some(format!("Extracting {}...", file_spec.filename)),
    });

    let (unpacked_bytes, unpacked_sha256) = gunzip_file_to_path(part_path, tmp_path)
        .with_context(|| format!("extracting {}", file_spec.filename_gz))?;

    if unpacked_bytes == 0 {
        return Err(anyhow!("Extracted {} is empty", file_spec.filename));
    }
    if let Some(expected_hex) = file_spec.expected_sha256_uncompressed {
        if !unpacked_sha256.eq_ignore_ascii_case(expected_hex) {
            return Err(anyhow!(
                "SHA-256 mismatch for extracted {}: expected {expected_hex}, got {unpacked_sha256}",
                file_spec.filename
            ));
        }
    }

    atomic_replace_file(tmp_path, final_path)?;

    Ok(InstalledFileMeta {
        id: file_spec.id.to_string(),
        filename: file_spec.filename.to_string(),
        bytes: unpacked_bytes,
        sha256: unpacked_sha256,
    })
}

/// Imports a user-supplied local model file (either `.gz` archive or raw
/// `.tzf`/`.onnx`) into `models_dir()` for offline sideloading.
pub fn import_local_file(
    pack_id: &str,
    file_id: &str,
    source_path: &Path,
) -> Result<InstalledFileMeta> {
    let dir = models_dir()?;
    import_local_file_to(&dir, pack_id, file_id, source_path)
}

pub fn import_local_file_to(
    dir: &Path,
    pack_id: &str,
    file_id: &str,
    source_path: &Path,
) -> Result<InstalledFileMeta> {
    let spec = pack_spec(pack_id)?;
    let file_spec = spec
        .files
        .iter()
        .find(|f| f.id == file_id || f.filename == file_id || f.filename_gz == file_id)
        .ok_or_else(|| anyhow!("Unknown file '{file_id}' in pack '{pack_id}'"))?;

    if !source_path.is_file() {
        return Err(anyhow!("Model source file not found: {:?}", source_path));
    }

    fs::create_dir_all(dir).with_context(|| format!("creating dir {:?}", dir))?;
    let tmp_path = dir.join(format!("{}.import.tmp", file_spec.filename));
    let final_path = dir.join(file_spec.filename);

    let is_gz = source_path
        .extension()
        .and_then(|e| e.to_str())
        .is_some_and(|e| e.eq_ignore_ascii_case("gz"));

    let res = if is_gz {
        gunzip_file_to_path(source_path, &tmp_path)
    } else {
        copy_and_hash_file(source_path, &tmp_path)
    };

    let (bytes, sha256) = match res {
        Ok(v) if v.0 > 0 => v,
        Ok(_) => {
            let _ = fs::remove_file(&tmp_path);
            return Err(anyhow!("Imported file {:?} produced 0 bytes", source_path));
        }
        Err(e) => {
            let _ = fs::remove_file(&tmp_path);
            return Err(e);
        }
    };

    if let Err(e) = atomic_replace_file(&tmp_path, &final_path) {
        let _ = fs::remove_file(&tmp_path);
        return Err(e);
    }

    let meta = InstalledFileMeta {
        id: file_spec.id.to_string(),
        filename: file_spec.filename.to_string(),
        bytes,
        sha256,
    };

    // Update manifest entry for this pack incrementally.
    let mut manifest = load_manifest_from(dir);
    manifest.schema_version = MANIFEST_SCHEMA_VERSION;
    manifest.tinyasr_rev = PINNED_TINYASR_REV.to_string();
    if let Some(rec) = manifest.packs.iter_mut().find(|p| p.pack_id == spec.id) {
        rec.files.retain(|f| f.filename != meta.filename);
        rec.files.push(meta.clone());
        rec.installed_at_unix = now_unix_secs();
    } else {
        manifest.packs.push(InstalledPackRecord {
            pack_id: spec.id.to_string(),
            installed_at_unix: now_unix_secs(),
            files: vec![meta.clone()],
        });
    }
    save_manifest_to(dir, &manifest)?;

    Ok(meta)
}

/// Removes a model pack's files from disk while keeping shared files (like
/// `silero_vad.onnx`) if another installed pack still references them.
pub fn delete_pack(pack_id: &str) -> Result<()> {
    let dir = models_dir()?;
    delete_pack_in(&dir, pack_id)
}

pub fn delete_pack_in(dir: &Path, pack_id: &str) -> Result<()> {
    let spec = pack_spec(pack_id)?;
    let mut manifest = load_manifest_from(dir);
    manifest.packs.retain(|p| p.pack_id != spec.id);

    for file_spec in spec.files {
        let still_needed = manifest.packs.iter().any(|rec| {
            rec.files.iter().any(|f| f.filename == file_spec.filename)
        });
        if !still_needed {
            let p = dir.join(file_spec.filename);
            if p.exists() {
                fs::remove_file(&p).with_context(|| format!("removing {:?}", p))?;
            }
        }
    }

    save_manifest_to(dir, &manifest)?;
    Ok(())
}

/// Decompresses a `.gz` file to `dst` while computing its uncompressed SHA-256.
pub fn gunzip_file_to_path(src: &Path, dst: &Path) -> Result<(u64, String)> {
    let input = File::open(src).with_context(|| format!("opening gzip {:?}", src))?;
    let mut decoder = GzDecoder::new(io::BufReader::new(input));
    let mut out = File::create(dst).with_context(|| format!("creating {:?}", dst))?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 64 * 1024];
    let mut total = 0u64;

    loop {
        let n = decoder.read(&mut buf).context("decompressing gzip stream")?;
        if n == 0 {
            break;
        }
        out.write_all(&buf[..n]).with_context(|| format!("writing {:?}", dst))?;
        hasher.update(&buf[..n]);
        total += n as u64;
    }

    out.sync_all().with_context(|| format!("syncing {:?}", dst))?;
    Ok((total, hex_encode(&hasher.finalize())))
}

fn copy_and_hash_file(src: &Path, dst: &Path) -> Result<(u64, String)> {
    let mut input = File::open(src).with_context(|| format!("opening {:?}", src))?;
    let mut out = File::create(dst).with_context(|| format!("creating {:?}", dst))?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 64 * 1024];
    let mut total = 0u64;

    loop {
        let n = input.read(&mut buf).with_context(|| format!("reading {:?}", src))?;
        if n == 0 {
            break;
        }
        out.write_all(&buf[..n]).with_context(|| format!("writing {:?}", dst))?;
        hasher.update(&buf[..n]);
        total += n as u64;
    }

    out.sync_all().with_context(|| format!("syncing {:?}", dst))?;
    Ok((total, hex_encode(&hasher.finalize())))
}

/// Replaces `dst` with `tmp` safely on Windows (where `rename` does not
/// overwrite an existing file) and POSIX: moves any existing `dst` aside to
/// `.bak`, renames `tmp` -> `dst`, restores `.bak` on failure, then deletes `.bak`.
pub fn atomic_replace_file(tmp: &Path, dst: &Path) -> Result<()> {
    if !dst.exists() {
        fs::rename(tmp, dst).with_context(|| format!("renaming {:?} -> {:?}", tmp, dst))?;
        return Ok(());
    }

    let backup = dst.with_extension(format!(
        "{}.bak",
        dst.extension().and_then(|e| e.to_str()).unwrap_or("old")
    ));
    let _ = fs::remove_file(&backup);
    fs::rename(dst, &backup).with_context(|| format!("backing up {:?}", dst))?;
    match fs::rename(tmp, dst) {
        Ok(()) => {
            let _ = fs::remove_file(&backup);
            Ok(())
        }
        Err(e) => {
            let _ = fs::rename(&backup, dst);
            Err(e).with_context(|| format!("replacing {:?} with {:?}", dst, tmp))
        }
    }
}

fn hex_encode(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

fn pct(done: u64, total: u64) -> f32 {
    if total == 0 {
        0.0
    } else {
        ((done as f64 / total as f64) * 100.0).clamp(0.0, 100.0) as f32
    }
}

fn now_unix_secs() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::write::GzEncoder;
    use flate2::Compression;

    fn temp_dir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "swaralipi_mm_test_{}_{}_{}",
            name,
            std::process::id(),
            now_unix_secs()
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn pack_spec_lookup_and_bengali_files() {
        let spec = pack_spec("bn").expect("bn pack exists");
        assert_eq!(spec.languages, &["bn"]);
        assert_eq!(spec.asr_filename, "bn.tzf");
        assert_eq!(spec.vad_filename, "silero_vad.onnx");
        assert_eq!(spec.files.len(), 2);
        assert!(pack_spec("unknown-pack").is_err());
    }

    #[test]
    fn gunzip_and_sha256_roundtrip() {
        let dir = temp_dir("gunzip");
        let gz_path = dir.join("sample.tzf.gz");
        let out_path = dir.join("sample.tzf");
        let payload = b"TINYASR_TEST_PAYLOAD_1234567890";

        let mut enc = GzEncoder::new(File::create(&gz_path).unwrap(), Compression::default());
        enc.write_all(payload).unwrap();
        enc.finish().unwrap();

        let (bytes, sha) = gunzip_file_to_path(&gz_path, &out_path).unwrap();
        assert_eq!(bytes, payload.len() as u64);
        assert_eq!(fs::read(&out_path).unwrap(), payload);

        let expected_sha = hex_encode(&Sha256::digest(payload));
        assert_eq!(sha, expected_sha);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn atomic_replace_overwrites_existing_file() {
        let dir = temp_dir("replace");
        let dst = dir.join("bn.tzf");
        let tmp = dir.join("bn.tzf.tmp");
        fs::write(&dst, b"old-data").unwrap();
        fs::write(&tmp, b"new-verified-data").unwrap();

        atomic_replace_file(&tmp, &dst).unwrap();
        assert_eq!(fs::read(&dst).unwrap(), b"new-verified-data");
        assert!(!tmp.exists());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn import_manifest_status_and_delete_lifecycle() {
        let dir = temp_dir("lifecycle");
        let src_asr_gz = dir.join("incoming_bn.tzf.gz");
        let src_vad = dir.join("incoming_silero.onnx");

        let mut enc = GzEncoder::new(File::create(&src_asr_gz).unwrap(), Compression::default());
        enc.write_all(b"fake-bn-tzf-data").unwrap();
        enc.finish().unwrap();
        fs::write(&src_vad, b"fake-vad-onnx-data").unwrap();

        assert!(!is_pack_installed_in(&dir, "bn"));
        let st_before = pack_status_in(&dir, "bn", false).unwrap();
        assert!(!st_before.installed);
        assert_eq!(st_before.missing_files.len(), 2);

        import_local_file_to(&dir, "bn", "bn_asr", &src_asr_gz).unwrap();
        import_local_file_to(&dir, "bn", "silero_vad", &src_vad).unwrap();

        assert!(is_pack_installed_in(&dir, "bn"));
        let st_after = pack_status_in(&dir, "bn", true).unwrap();
        assert!(st_after.installed);
        assert!(!st_after.corrupt);
        assert!(st_after.loaded_in_ram);
        assert_eq!(st_after.total_bytes, (b"fake-bn-tzf-data".len() + b"fake-vad-onnx-data".len()) as u64);

        delete_pack_in(&dir, "bn").unwrap();
        assert!(!is_pack_installed_in(&dir, "bn"));

        let _ = fs::remove_dir_all(&dir);
    }
}
