# Vendored Upstream Dependency: `tinyasr`

- **Repository:** https://github.com/dkaraush/tinyasr
- **Pinned Commit:** `c2e03f26442ab2e4b9e14c3919a85eede2f86d84` (2026-12-29)
- **API Version:** `10` (`TZF7` / Zapformer `arch=1` / Silero VAD v5 & v6)
- **License:** Apache-2.0 (see `LICENSE` in this directory)
- **Third-Party Dependencies:** None (pure Rust, zero external crates)

## Why Vendored Instead of `git = ...` or `crates.io`?
1. The upstream Git repository commits **~1.3 GB** of binary model packs under `models/`, which stalls `cargo` git fetches and wastes contributor/CI disk & bandwidth.
2. As of 2026-12-30, `tinyasr = "0.1.0"` on `crates.io` is an older **v9 / GPL-3.0-or-later** release lacking `Models::load_file()`, `DEFAULT_CONTEXT_SCORE`, `set_context_phrases()`, and v10 single-language APIs.
3. Vendoring only the pure-Rust crate source (~700 KB) keeps builds instant, offline-capable, reproducible, and Apache-2.0 compliant, while runtime model weights (`bn.tzf.gz`, `silero_vad.onnx.gz`) are downloaded on demand from Hugging Face into `config_dir()/models/`.

## Minor Adjustment
- `Cargo.toml`: `crate-type` set to `["rlib"]` (staticlib is unused in Tauri) and `[profile.release]` omitted (Cargo ignores dependency profiles).
