# AGENTS.md — rules for every AI agent working in SWARALIPI

## Project

## Hard rules
1. Stay in scope: do exactly one phase. Never start the next one without reporting and confirming with the user.
2. When finished with a phase, append a PHASE REPORT to `PROGRESS.md` and show it.
3. Phase numbering per chat session: Within any single conversation / chat session, all phases must strictly follow session-scoped numbering. The first phase completed in that session establishes the base major phase number (e.g., `Phase 44`). All subsequent phases completed within that same chat session must use alphabetical sub-phase lettering: `44(a)`, `44(b)`, `44(c)`, etc. Never increment to a new major integer within the same chat session.
4. Modern technologies & web research: When designing, implementing, or updating features, always keep the current date / latest modern standards in mind. Actively research the internet and official documentation to identify and adopt the newest, most modern technologies, APIs, and best practices (e.g., modern Tauri, WebDAV, Gemini 3.5 Transcribe / Flash API, Android Kotlin IME, SQLite) rather than legacy patterns.
5. Phase-wise Report & Manual Git Approval Rule: After each phase is complete, write a clear phase report in English in `PROGRESS.md` and report to the user. NEVER automatically run `git commit` or `git push` on completion — always ask the user for explicit permission first and wait for their approval before committing or pushing. Never start the next phase until the previous phase has been reviewed and approved.
6. Windows Protection Rule: The Windows version must NEVER break or regress under any circumstances. All changes must be strictly isolated to Android or unified cross-platform layers without impacting Windows desktop operations.
7. Language Rule: All direct conversation, phase explanations, and user updates in chat MUST ALWAYS be delivered in the Bengali language (বাংলা ভাষায়).

## Motion & Animation Engineering Rules (Android + Windows)

Every UI transition across Android (Jetpack Compose IME, native Android Views/Overlays, Android WebView) and Windows (Tauri v2 + WebView2 React/CSS) must feel crisp, zero-jank at 120Hz, and tactile — never bouncy, sluggish, or half-animated.

### 1. Physics & Easing (No Rubber-Band Bounce)
- **Strictly NO overshoot/bounce** on utility controls, sheets, modals, keyboards, or overlays:
  - Jetpack Compose: NEVER use `dampingRatio < 0.88f` or `Spring.DampingRatioLowBouncy` / `MediumBouncy` / `HighBouncy` for panels, pills, or layout morphs. Use `Spring.DampingRatioNoBouncy` (`1.0f`) or `0.90f–0.95f` with `Spring.StiffnessMedium` (`1500f`) to `Spring.StiffnessMediumLow` only for micro-settles; prefer `stiffness = 700f–1200f` for snappy response.
  - Android Native Views: NEVER use `OvershootInterpolator`, `BounceInterpolator`, or default `AccelerateDecelerateInterpolator` for sheets/popups. Use `PathInterpolator(0.2f, 0f, 0f, 1f)` (Emphasized Decelerate) for enter and `PathInterpolator(0.3f, 0f, 1f, 1f)` (Emphasized Accelerate) for exit.
  - Windows / Web CSS: NEVER use `cubic-bezier` with any Y control point `> 1.0` (e.g., remove `1.05`, `1.2`). Centralize motion tokens in `src/theme.css`:
    - `--ease-enter: cubic-bezier(0.2, 0, 0, 1);`
    - `--ease-exit: cubic-bezier(0.3, 0, 1, 1);`
    - `--ease-standard: cubic-bezier(0.22, 1, 0.36, 1);`

### 2. Strict Duration Budgets (120Hz-Calibrated)
- **Micro-interactions** (key press scale, hover, button active state, icon swap): `70ms–110ms`
- **Enter / Open** (panels, drawers, popups, dropdowns, modals, bottom sheets): `160ms–220ms`
- **Exit / Close** (dismissing any of the above): `110ms–150ms` — **Exits MUST always be 25%–35% faster than enters.**
- Never exceed `260ms` for any interactive UI state change.

### 3. Symmetric Open & Close Lifecycle (Zero Snap-Disappear)
- **Every element with an enter animation MUST have a matching, interruptible exit animation:**
  - **Jetpack Compose (`SwaralipiInputMethodService.kt`):** NEVER toggle drawers, action bars, or deck modes with raw `if (...)` / `else if (...)` when visual continuity matters. Use `AnimatedVisibility(visible = ..., enter = ..., exit = ...)` or `AnimatedContent(targetState = ..., transitionSpec = ...)` with matching fade + subtle slide/scale.
  - **Android Native Views (`FloatingBubbleOverlay.kt`, `TransformActivity.kt`, `SetupActivity.kt`):** NEVER call `windowManager.removeView(v)`, `View.GONE`, or `finish()` immediately on dismiss. Cancel any running animator first, animate out (`alpha` + `translationY`/`scale`), and execute `removeView` / `View.GONE` / `finish()` strictly inside `.withEndAction { ... }` (guarded against double-triggering).
  - **Windows / React (`Overlay.jsx`, `ConfirmDialog.jsx`, `App.jsx`, `Combobox.jsx`):** NEVER unmount an animated modal, dropdown, or sheet immediately on `isOpen = false`. Use a reusable presence hook (e.g., `useAnimatedPresence` with states `closed → entering → open → exiting → closed`) that keeps the DOM mounted until `onAnimationEnd` / `onTransitionEnd` (with a safety timeout fallback).
  - **Tauri Window Resize/Hide Coordination (`Overlay.jsx` + `desktop.rs`):** When closing an overlay dropdown or collapsing the overlay window, ALWAYS play the CSS exit animation FIRST, and invoke `set_overlay_height` / `hide` ONLY after the exit animation completes (`~130ms`). On open, resize/show the window BEFORE triggering the enter animation.

### 4. GPU-Composited Properties Only (Zero Layout Thrashing)
- **Android WindowManager (`FloatingBubbleOverlay.kt`):** NEVER call `windowManager.updateViewLayout()` inside a `ValueAnimator` update loop to animate pill width/height. Keep the WindowManager container sized to the maximum interactive bounds (with transparent background and touch-pass-through/region handling as needed, or resize once at start/end) and animate the child view using GPU-accelerated `scaleX`, `scaleY`, `translationX`, `translationY`, `alpha`, or custom Canvas draw progress inside a single `View`.
- **Jetpack Compose (`SwaralipiInputMethodService.kt`):**
  - Prefer `Modifier.graphicsLayer { scaleX = ...; scaleY = ...; alpha = ...; translationY = ... }` over layout-triggering modifiers (`Modifier.alpha()`, `Modifier.scale()`, or frame-by-frame `animateDpAsState` width changes that force sibling re-layout).
  - **Gate infinite animations:** NEVER run `rememberInfiniteTransition` unconditionally when idle/hidden. Only instantiate infinite waveform/spinner composables inside the active `RECORDING` / `PROCESSING` branch so zero frames are wasted in `IDLE` state.
  - Keep `SwaralipiInputMethodService.kt` maintainable: extract shared keyboard motion specs and helpers into a dedicated `KeyboardMotion.kt` file rather than scattering inline `spring()` / `tween()` values across 4,000+ lines.
- **Windows / WebView2 CSS (`Overlay.css`, `App.css`, `ScratchpadWindow.css`):**
  - Animate ONLY `transform` (`translate3d`, `scale`, `scaleX`, `scaleY`) and `opacity` (plus lightweight color/border-color). NEVER transition `width`, `height`, `padding`, `margin`, `top`, `left`, or `box-shadow` on interactive panels/pills/progress bars.
  - NEVER animate `backdrop-filter`. On Windows transparent overlay windows (`Overlay.css`), keep `backdrop-filter` disabled or capped at `blur(8px–10px)` with a solid/high-opacity fallback surface, because high-radius blur (`20px`) over live desktop pixels stalls WebView2 composition.
  - Use `will-change: transform, opacity` selectively ONLY on active/frequently-toggled overlays and sheets, never globally.
  - Respect `@media (prefers-reduced-motion: reduce)` in `src/theme.css` (and Android's `Settings.Global.ANIMATOR_DURATION_SCALE` where applicable).

### 5. Interruptibility & Tactile Polish
- Every animation must be **immediately interruptible** if the user taps again mid-transition:
  - Compose: Use state-driven transitions (`animate*AsState`, `AnimatedVisibility`, `updateTransition`) which retarget smoothly from current velocity.
  - Native Views: Always call `view.animate().cancel()` or `animator?.cancel()` before starting a new transition.
  - Keyboard keys (`KeyCap` and action pills): Add subtle, instant press feedback (`scale(0.95f)` via `graphicsLayer` in `70ms` on press, crisp release) without delaying key commit latency.

### 6. Mandatory Animation Verification Before Phase Completion
Before reporting any UI/animation phase as PASS, the agent MUST audit its diff against these checks and list them in `PROGRESS.md`:
1. Zero overshoot curves (`dampingRatio < 0.88f`, `OvershootInterpolator`, `cubic-bezier` Y `> 1.0`).
2. Every newly added or touched open animation has a verified matching close/exit animation.
3. Zero `wm.updateViewLayout()` inside frame animators and zero CSS transitions on `width`/`height`/`padding` for panels/pills.
4. Zero unconditional `rememberInfiniteTransition` running while idle.
5. Windows build (`npm run build` / `cargo check`) untouched or verified clean per the Windows Protection Rule.

## PHASE REPORT format
- Phase / Status (PASS | FAIL | BLOCKED)
- Commands run (one line each)
- Key output (trimmed, no secrets)
- Files created or changed
- Deviations from the prompt
- Ready for next phase? (yes/no and why)

