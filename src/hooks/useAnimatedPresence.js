// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Romanch Roshan Singh

import { useCallback, useEffect, useRef, useState } from "react";

export function prefersReducedMotion() {
  if (typeof window === "undefined" || !window.matchMedia) return false;
  return window.matchMedia("(prefers-reduced-motion: reduce)").matches;
}

/**
 * Reusable presence hook keeping animated modals, drawers, sheets, and
 * dropdowns mounted until their exit animation finishes (or a safety timeout
 * elapses, guaranteeing nothing is ever stuck in the DOM).
 *
 * Lifecycle: closed -> entering -> open -> exiting -> closed
 */
export function useAnimatedPresence(isOpen, { exitDuration = 135, onExited } = {}) {
  const [phase, setPhase] = useState(isOpen ? "open" : "closed");
  const phaseRef = useRef(phase);
  phaseRef.current = phase;

  const timerRef = useRef(null);
  const rafRef = useRef(0);
  const onExitedRef = useRef(onExited);
  onExitedRef.current = onExited;

  const clearTimers = useCallback(() => {
    if (timerRef.current !== null) {
      clearTimeout(timerRef.current);
      timerRef.current = null;
    }
    if (rafRef.current) {
      cancelAnimationFrame(rafRef.current);
      rafRef.current = 0;
    }
  }, []);

  const finishExit = useCallback(() => {
    clearTimers();
    if (phaseRef.current !== "exiting") return;
    phaseRef.current = "closed";
    setPhase("closed");
    onExitedRef.current?.();
  }, [clearTimers]);

  useEffect(() => {
    clearTimers();
    if (isOpen) {
      if (prefersReducedMotion()) {
        phaseRef.current = "open";
        setPhase("open");
        return;
      }
      if (phaseRef.current !== "open") {
        phaseRef.current = "entering";
        setPhase("entering");
        rafRef.current = requestAnimationFrame(() => {
          rafRef.current = requestAnimationFrame(() => {
            if (phaseRef.current === "entering") {
              phaseRef.current = "open";
              setPhase("open");
            }
          });
        });
      }
    } else if (phaseRef.current !== "closed") {
      if (prefersReducedMotion()) {
        phaseRef.current = "closed";
        setPhase("closed");
        onExitedRef.current?.();
        return;
      }
      phaseRef.current = "exiting";
      setPhase("exiting");
      timerRef.current = setTimeout(finishExit, exitDuration + 45);
    }
    return clearTimers;
  }, [isOpen, exitDuration, clearTimers, finishExit]);

  const handleEnd = useCallback(
    (e) => {
      if (e && e.target !== e.currentTarget) return;
      if (phaseRef.current === "exiting") {
        finishExit();
      }
    },
    [finishExit],
  );

  return {
    mounted: phase !== "closed",
    phase,
    isClosing: phase === "exiting",
    isOpen: phase === "entering" || phase === "open",
    onAnimationEnd: handleEnd,
    onTransitionEnd: handleEnd,
  };
}
