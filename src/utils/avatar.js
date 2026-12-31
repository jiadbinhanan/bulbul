// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Swaralipi contributors

const DEFAULT_SIZE = 192;
const DEFAULT_QUALITY = 0.78;
const MAX_DATA_URL_LEN = 40000;

/**
 * Center-crops and resizes an uploaded image file to a compact square JPEG
 * data URL suitable for config.json and encrypted WebDAV credentials sync.
 */
export function resizeImageToAvatarDataUrl(
  file,
  size = DEFAULT_SIZE,
  quality = DEFAULT_QUALITY,
) {
  return new Promise((resolve, reject) => {
    if (!file || !file.type?.startsWith("image/")) {
      reject(new Error("Please choose a valid image file (PNG, JPG, or WebP)."));
      return;
    }
    const objectUrl = URL.createObjectURL(file);
    const img = new Image();
    img.onload = () => {
      try {
        const w = img.naturalWidth || img.width;
        const h = img.naturalHeight || img.height;
        if (!w || !h) {
          throw new Error("Could not read image dimensions.");
        }
        const side = Math.min(w, h);
        const sx = Math.floor((w - side) / 2);
        const sy = Math.floor((h - side) / 2);

        const canvas = document.createElement("canvas");
        canvas.width = size;
        canvas.height = size;
        const ctx = canvas.getContext("2d");
        if (!ctx) throw new Error("Canvas is unavailable in this browser.");
        ctx.imageSmoothingEnabled = true;
        ctx.imageSmoothingQuality = "high";
        // Fill white background so transparent PNGs convert cleanly to JPEG.
        ctx.fillStyle = "#1d1d20";
        ctx.fillRect(0, 0, size, size);
        ctx.drawImage(img, sx, sy, side, side, 0, 0, size, size);

        let dataUrl = canvas.toDataURL("image/jpeg", quality);
        if (dataUrl.length > MAX_DATA_URL_LEN) {
          dataUrl = canvas.toDataURL("image/jpeg", 0.58);
        }
        if (dataUrl.length > MAX_DATA_URL_LEN) {
          const smaller = document.createElement("canvas");
          smaller.width = 128;
          smaller.height = 128;
          const sctx = smaller.getContext("2d");
          sctx.drawImage(canvas, 0, 0, 128, 128);
          dataUrl = smaller.toDataURL("image/jpeg", 0.62);
        }
        resolve(dataUrl);
      } catch (err) {
        reject(err instanceof Error ? err : new Error(String(err)));
      } finally {
        URL.revokeObjectURL(objectUrl);
      }
    };
    img.onerror = () => {
      URL.revokeObjectURL(objectUrl);
      reject(new Error("Failed to load image file."));
    };
    img.src = objectUrl;
  });
}

/**
 * Returns 1–2 uppercase initials from a display name or username.
 */
export function getAvatarInitials(name) {
  const clean = (name || "").trim();
  if (!clean) return "U";
  const parts = clean.split(/[\s._-]+/).filter(Boolean);
  if (parts.length >= 2) {
    const a = Array.from(parts[0])[0] || "";
    const b = Array.from(parts[1])[0] || "";
    return (a + b).toUpperCase();
  }
  return Array.from(parts[0]).slice(0, 2).join("").toUpperCase();
}
