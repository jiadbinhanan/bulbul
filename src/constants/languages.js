// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Swaralipi contributors

/**
 * Single source of truth for supported dictation languages across Settings,
 * Context Modes, History Re-Transcribe, Overlay Pill, and Onboarding.
 */
export const LANGUAGES = [
  { code: "auto", label: "Auto-detect (English-leaning)", short: "ALL" },
  { code: "en", label: "English", short: "EN" },
  { code: "hi", label: "Hindi / Hinglish", short: "HI" },
  { code: "bn-IN", label: "Bengali - India (বাংলা - প্রমিত)", short: "BN" },
  { code: "bn-IN-tech", label: "Bengali - Coding (বাংলিশ টেক)", short: "BN+" },
  { code: "es", label: "Spanish", short: "ES" },
  { code: "fr", label: "French", short: "FR" },
  { code: "de", label: "German", short: "DE" },
  { code: "it", label: "Italian", short: "IT" },
  { code: "pt", label: "Portuguese", short: "PT" },
  { code: "nl", label: "Dutch", short: "NL" },
  { code: "ru", label: "Russian", short: "RU" },
  { code: "ja", label: "Japanese", short: "JA" },
  { code: "ko", label: "Korean", short: "KO" },
  { code: "zh", label: "Chinese", short: "ZH" },
  { code: "ar", label: "Arabic", short: "AR" },
  { code: "tr", label: "Turkish", short: "TR" },
  { code: "pl", label: "Polish", short: "PL" },
  { code: "uk", label: "Ukrainian", short: "UK" },
  { code: "sv", label: "Swedish", short: "SV" },
  { code: "fi", label: "Finnish", short: "FI" },
  { code: "id", label: "Indonesian", short: "ID" },
  { code: "vi", label: "Vietnamese", short: "VI" },
  { code: "th", label: "Thai", short: "TH" },
  { code: "he", label: "Hebrew", short: "HE" },
  { code: "el", label: "Greek", short: "EL" },
];

export const OTHER_LANGUAGES = LANGUAGES.filter(
  (l) => l.code !== "auto" && l.code !== "en" && l.code !== "hi",
).sort((a, b) => a.label.localeCompare(b.label));

export const OTHER_LANGUAGE_CODES = OTHER_LANGUAGES.map((l) => l.code);

export function isBengaliLanguage(code) {
  if (!code) return false;
  const norm = String(code).trim().toLowerCase().replace("_", "-");
  return (
    norm === "bn" ||
    norm === "bn-in" ||
    norm === "bn-in-tech" ||
    norm === "bn-bd" ||
    norm === "bengali" ||
    norm === "bangla"
  );
}

export function languageShortLabel(code) {
  if (!code || code === "auto") return "ALL";
  const found = LANGUAGES.find((l) => l.code === code);
  return found?.short || String(code).toUpperCase();
}
