// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

use anyhow::{Context, Result};
use std::thread;
use std::time::Duration;
use windows::Win32::UI::Input::KeyboardAndMouse::{
    GetAsyncKeyState, SendInput, INPUT, INPUT_0, INPUT_KEYBOARD, KEYBDINPUT, KEYBD_EVENT_FLAGS,
    KEYEVENTF_KEYUP, KEYEVENTF_UNICODE, VIRTUAL_KEY, VK_BACK, VK_C, VK_CONTROL, VK_LEFT, VK_LWIN,
    VK_MENU, VK_RETURN, VK_RWIN, VK_SHIFT, VK_V,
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
            thread::sleep(Duration::from_millis(150));
            let Ok(mut cb) = arboard::Clipboard::new() else {
                return;
            };
            match cb.get_text() {
                Ok(current) if current == payload => {
                    let _ = cb.set_text(prev);
                }
                _ => {
                    // Clipboard was touched by user or another flow — leave
                    // their content alone.
                }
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

/// Fast single-frame replacement for large live-typed blocks (e.g. post-processing
/// rewrite of 100–1000+ chars). Selects the trailing `prev_chars` characters with
/// batched `Shift+Left` and swaps them in one atomic `Ctrl+V` clipboard paste —
/// avoiding slow character-by-character backspace + Unicode typing.
pub fn replace_block_fast(prev_chars: usize, new_text: &str) -> Result<()> {
    if prev_chars == 0 {
        return inject_text(new_text);
    }
    let mut clipboard = arboard::Clipboard::new().context("opening clipboard")?;
    let previous = clipboard.get_text().ok();
    let payload = new_text.to_string();
    clipboard
        .set_text(payload.clone())
        .context("writing replacement to clipboard")?;

    // Release any held modifiers from the hotkey, then select `prev_chars` backwards.
    let mut events = Vec::with_capacity(prev_chars * 2 + 6);
    events.push(key_input(VK_LWIN, true));
    events.push(key_input(VK_RWIN, true));
    events.push(key_input(VK_MENU, true));
    events.push(key_input(VK_CONTROL, true));
    events.push(key_input(VK_SHIFT, false));
    for _ in 0..prev_chars {
        events.push(key_input(VK_LEFT, false));
        events.push(key_input(VK_LEFT, true));
    }
    events.push(key_input(VK_SHIFT, true));
    send_inputs_batched(&events)?;

    // Let selection & clipboard settle cleanly, then overwrite in a single Ctrl+V.
    thread::sleep(Duration::from_millis(45));
    send_ctrl_v().context("pasting replacement block")?;

    drop(clipboard);
    if let Some(prev) = previous {
        thread::spawn(move || {
            thread::sleep(Duration::from_millis(200));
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
    // hotkey that triggered us (e.g. Win+Alt+1). Without this, the OS sees
    // Win+Alt+Ctrl+C and the foreground app doesn't interpret that as copy.
    let mut inputs = [
        key_input(VK_LWIN, true),
        key_input(VK_RWIN, true),
        key_input(VK_MENU, true),
        key_input(VK_SHIFT, true),
        key_input(VK_CONTROL, false),
        key_input(vk, false),
        key_input(vk, true),
        key_input(VK_CONTROL, true),
    ];
    let sent = unsafe { SendInput(&mut inputs, std::mem::size_of::<INPUT>() as i32) };
    if sent as usize != inputs.len() {
        return Err(anyhow::anyhow!(
            "SendInput delivered {sent}/{} events",
            inputs.len()
        ));
    }
    Ok(())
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
