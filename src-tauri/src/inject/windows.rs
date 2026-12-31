// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

use anyhow::{Context, Result};
use std::thread;
use std::time::Duration;
use windows::Win32::UI::Input::KeyboardAndMouse::{
    GetAsyncKeyState, SendInput, INPUT, INPUT_0, INPUT_KEYBOARD, KEYBDINPUT, KEYBD_EVENT_FLAGS,
    KEYEVENTF_EXTENDEDKEY, KEYEVENTF_KEYUP, KEYEVENTF_UNICODE, VIRTUAL_KEY, VK_BACK, VK_C,
    VK_CONTROL, VK_LCONTROL, VK_LEFT, VK_LMENU, VK_LSHIFT, VK_LWIN, VK_MENU, VK_RCONTROL,
    VK_RETURN, VK_RMENU, VK_RSHIFT, VK_RWIN, VK_SHIFT, VK_V,
};

/// Inject text into the focused application via clipboard + Ctrl+V.
/// This is more reliable than per-character SendInput across web apps,
/// autocomplete-aware editors (VS Code, Notion), and rich-text fields.
pub fn inject_text(text: &str) -> Result<()> {
    if text.is_empty() {
        return Ok(());
    }

    let mut clipboard = arboard::Clipboard::new().context("opening clipboard")?;
    // Best-effort: preserve previous text clipboard content and restore after paste.
    let previous = clipboard.get_text().ok();

    let payload = text.to_string();
    clipboard
        .set_text(payload.clone())
        .context("writing to clipboard")?;

    // Give the OS and Electron/Chromium apps enough time to settle the
    // clipboard before firing Ctrl+V so a previously copied item (e.g. a
    // prompt) is never pasted by mistake.
    thread::sleep(Duration::from_millis(80));

    send_ctrl_v().context("sending Ctrl+V")?;

    // Restore previous clipboard contents in the background so the caller
    // (and the perf log) don't block on the 150ms settle window. Safety
    // guard: only restore if the clipboard still holds *our* paste — that
    // way a user who copied something new in the meantime (or a second
    // dictation that fired before we finished) wins. We never overwrite
    // user-initiated clipboard content.
    drop(clipboard);
    if let Some(prev) = previous {
        thread::spawn(move || {
            thread::sleep(Duration::from_millis(650));
            let Ok(mut cb) = arboard::Clipboard::new() else {
                return;
            };
            match cb.get_text() {
                Ok(current) if current == payload => {
                    let _ = cb.set_text(prev);
                }
                _ => {}
            }
        });
    }

    Ok(())
}

pub fn send_ctrl_v() -> Result<()> {
    send_ctrl_combo(VK_V)
}

/// Returns true while the user is physically holding Alt so live Unicode
/// typing never triggers unintended `Alt+<char>` menu shortcuts.
pub fn is_alt_physically_down() -> bool {
    (unsafe { GetAsyncKeyState(VK_MENU.0 as i32) } as u16 & 0x8000) != 0
}

fn send_inputs_batched(events: &[INPUT]) -> Result<()> {
    const CHUNK: usize = 512;
    for batch in events.chunks(CHUNK) {
        let sent = unsafe { SendInput(batch, std::mem::size_of::<INPUT>() as i32) };
        if sent as usize != batch.len() {
            return Err(anyhow::anyhow!(
                "SendInput delivered {sent}/{} events",
                batch.len()
            ));
        }
    }
    Ok(())
}

/// Types arbitrary UTF-8 text (including Bengali Unicode!) straight into the
/// focused input box using `SendInput(KEYEVENTF_UNICODE)` without touching the
/// clipboard or modifier keys. All events are tagged `LLKHF_INJECTED` by Windows
/// so our keyboard hook ignores them cleanly.
pub fn type_unicode(text: &str) -> Result<()> {
    if text.is_empty() {
        return Ok(());
    }
    let mut events = Vec::with_capacity(text.len() * 2);
    for ch in text.chars() {
        if ch == '\r' {
            continue;
        }
        if ch == '\n' {
            events.push(key_input(VK_RETURN, false));
            events.push(key_input(VK_RETURN, true));
            continue;
        }
        let mut buf = [0u16; 2];
        for &u in ch.encode_utf16(&mut buf).iter() {
            events.push(unicode_input(u, false));
            events.push(unicode_input(u, true));
        }
    }
    send_inputs_batched(&events)
}

/// Sends `count` Backspace (`VK_BACK`) keystrokes to erase trailing characters
/// during live diff updates or final post-processing replacement.
/// In Chromium/Electron/VS Code/Edit controls on Windows, each `VK_BACK`
/// deletes one Unicode scalar value (`char`) for BMP scripts including Bengali.
pub fn send_backspaces(count: usize) -> Result<()> {
    if count == 0 {
        return Ok(());
    }
    let mut events = Vec::with_capacity(count * 2);
    for _ in 0..count {
        events.push(key_input(VK_BACK, false));
        events.push(key_input(VK_BACK, true));
    }
    send_inputs_batched(&events)
}

/// Waits briefly for physically held hotkey modifiers (Alt/Ctrl/Shift/Win)
/// to be released so synthetic `Ctrl+V` never degrades into `Alt+Ctrl+V` or `Ctrl+Shift+V`.
fn wait_for_modifiers_up(max_ms: u64) {
    let deadline = std::time::Instant::now() + Duration::from_millis(max_ms);
    let mods = [
        VK_MENU, VK_LMENU, VK_RMENU, VK_CONTROL, VK_LCONTROL, VK_RCONTROL, VK_SHIFT, VK_LSHIFT,
        VK_RSHIFT, VK_LWIN, VK_RWIN,
    ];
    while std::time::Instant::now() < deadline {
        let any_down = mods
            .iter()
            .any(|vk| (unsafe { GetAsyncKeyState(vk.0 as i32) } as u16 & 0x8000) != 0);
        if !any_down {
            return;
        }
        thread::sleep(Duration::from_millis(10));
    }
}

fn push_all_modifier_ups(events: &mut Vec<INPUT>) {
    for vk in [
        VK_LWIN, VK_RWIN, VK_LMENU, VK_RMENU, VK_MENU, VK_LCONTROL, VK_RCONTROL, VK_CONTROL,
        VK_LSHIFT, VK_RSHIFT, VK_SHIFT,
    ] {
        events.push(key_input(vk, true));
    }
}

fn set_clipboard_verified(payload: &str) -> Result<Option<String>> {
    let mut clipboard = arboard::Clipboard::new().context("opening clipboard")?;
    let previous = clipboard.get_text().ok();
    for attempt in 0..3 {
        if clipboard.set_text(payload.to_string()).is_ok() {
            thread::sleep(Duration::from_millis(20));
            if matches!(clipboard.get_text(), Ok(cur) if cur == payload) {
                drop(clipboard);
                return Ok(previous);
            }
        }
        if attempt < 2 {
            thread::sleep(Duration::from_millis(25));
        }
    }
    drop(clipboard);
    Err(anyhow::anyhow!("failed to verify clipboard payload before paste"))
}

/// Fast single-frame replacement for large live-typed blocks (e.g. post-processing
/// rewrite of 100–1000+ chars). Selects the trailing `prev_chars` characters with
/// extended `Shift+Left`, verifies the clipboard payload, waits for hotkey
/// modifiers to settle, and pastes atomically via `Ctrl+V`.
pub fn replace_block_fast(prev_chars: usize, new_text: &str) -> Result<()> {
    if new_text.is_empty() {
        return Ok(());
    }
    if prev_chars == 0 {
        return inject_text(new_text);
    }

    // 1. Wait briefly for physical Alt+X (or other stop chord) to release.
    wait_for_modifiers_up(250);

    // 2. Write & verify clipboard BEFORE touching the existing selection so we
    //    never wipe streamed text with an empty or stale clipboard.
    let previous = set_clipboard_verified(new_text)?;
    let payload = new_text.to_string();

    // 3. Release any synthetic/leftover modifiers, select `prev_chars` backwards
    //    with EXTENDED `VK_LEFT`, then cleanly release both Shift keys.
    let mut events = Vec::with_capacity(prev_chars * 2 + 16);
    push_all_modifier_ups(&mut events);
    events.push(key_input(VK_LSHIFT, false));
    for _ in 0..prev_chars {
        events.push(ext_key_input(VK_LEFT, false));
        events.push(ext_key_input(VK_LEFT, true));
    }
    events.push(key_input(VK_LSHIFT, true));
    events.push(key_input(VK_SHIFT, true));
    send_inputs_batched(&events)?;

    // 4. Scale settle wait gently with selection length so Chromium/Electron
    //    finishes applying all queued Shift+Left events before Ctrl+V arrives.
    let settle_ms = (85 + (prev_chars as u64 / 8)).min(220);
    thread::sleep(Duration::from_millis(settle_ms));

    // Re-confirm clipboard still holds our payload right before pasting.
    let still_ok = arboard::Clipboard::new()
        .and_then(|mut cb| cb.get_text())
        .map(|cur| cur == payload)
        .unwrap_or(false);
    if !still_ok {
        let _ = set_clipboard_verified(&payload)?;
    }

    send_ctrl_v().context("pasting replacement block")?;

    tracing::info!(
        "replace_block_fast: replaced {prev_chars} chars with {} chars (settle={settle_ms}ms)",
        payload.chars().count()
    );

    if let Some(prev) = previous {
        thread::spawn(move || {
            // Give Electron/rich-text apps plenty of time to finish reading Ctrl+V.
            thread::sleep(Duration::from_millis(750));
            let Ok(mut cb) = arboard::Clipboard::new() else {
                return;
            };
            if matches!(cb.get_text(), Ok(current) if current == payload) {
                let _ = cb.set_text(prev);
            }
        });
    }
    Ok(())
}

/// Diffs `prev` against `next` at the Unicode scalar-value boundary and updates
/// the focused input box in place by erasing only the differing suffix and
/// typing only the new suffix.
pub fn replace_suffix(prev: &str, next: &str) -> Result<()> {
    if prev == next {
        return Ok(());
    }
    let mut common_chars = 0usize;
    let mut next_byte = 0usize;
    for (a, b) in prev.chars().zip(next.chars()) {
        if a == b {
            common_chars += 1;
            next_byte += b.len_utf8();
        } else {
            break;
        }
    }
    let erase_chars = prev.chars().count().saturating_sub(common_chars);
    let to_type = &next[next_byte..];
    if erase_chars > 0 {
        send_backspaces(erase_chars)?;
        if !to_type.is_empty() {
            thread::sleep(Duration::from_millis(2));
        }
    }
    if !to_type.is_empty() {
        type_unicode(to_type)?;
    }
    Ok(())
}

fn unicode_input(code_unit: u16, key_up: bool) -> INPUT {
    let flags = if key_up {
        KEYEVENTF_UNICODE | KEYEVENTF_KEYUP
    } else {
        KEYEVENTF_UNICODE
    };
    INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT {
                wVk: VIRTUAL_KEY(0),
                wScan: code_unit,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

/// Simulate Ctrl+C so the OS copies the current selection into the clipboard.
pub fn send_ctrl_c() -> Result<()> {
    send_ctrl_combo(VK_C)
}

fn send_ctrl_combo(vk: VIRTUAL_KEY) -> Result<()> {
    // Force-release any modifier keys the user is still holding from the
    // hotkey that triggered us (e.g. Win+Alt+1 / Alt+X), then send a crisp
    // Ctrl+<key> chord with tiny pauses so Chromium/Electron never drops it.
    let mut release = Vec::with_capacity(12);
    push_all_modifier_ups(&mut release);
    send_inputs_batched(&release)?;
    thread::sleep(Duration::from_millis(8));

    let down_ctrl = [key_input(VK_LCONTROL, false)];
    send_inputs_batched(&down_ctrl)?;
    thread::sleep(Duration::from_millis(8));

    let press_key = [key_input(vk, false), key_input(vk, true)];
    send_inputs_batched(&press_key)?;
    thread::sleep(Duration::from_millis(8));

    let up_ctrl = [key_input(VK_LCONTROL, true), key_input(VK_CONTROL, true)];
    send_inputs_batched(&up_ctrl)?;
    Ok(())
}

fn ext_key_input(vk: VIRTUAL_KEY, key_up: bool) -> INPUT {
    let flags: KEYBD_EVENT_FLAGS = if key_up {
        KEYEVENTF_EXTENDEDKEY | KEYEVENTF_KEYUP
    } else {
        KEYEVENTF_EXTENDEDKEY
    };
    INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT {
                wVk: vk,
                wScan: 0,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

fn key_input(vk: VIRTUAL_KEY, key_up: bool) -> INPUT {
    let flags: KEYBD_EVENT_FLAGS = if key_up {
        KEYEVENTF_KEYUP
    } else {
        KEYBD_EVENT_FLAGS(0)
    };
    INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT {
                wVk: vk,
                wScan: 0,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}
