import { useEffect, useRef } from "react";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { useAppStore } from "../../stores/appStore";
import { SeasonEngine } from "../../lib/seasons/engine";
import { readGeometry } from "../../lib/seasons/geometry";
import { PointerTracker } from "../../lib/seasons/pointer";
import { EFFECT_FACTORIES, activeEffects, availableEffects } from "../../lib/seasons/registry";
import { useSeasonState } from "./useSeasonState";

const GEOMETRY_POLL_MS = 400;

export function SeasonLayer() {
  const st = useSeasonState();
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const engineRef = useRef<SeasonEngine | null>(null);
  const trackerRef = useRef<PointerTracker | null>(null);
  const folderId = useAppStore((s) => s.selectedFolderId);
  const mailId = useAppStore((s) => s.selectedMailId);
  const { enabled } = st;

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!enabled || !canvas) return;
    const engine = new SeasonEngine(canvas);
    engineRef.current = engine;
    const tracker = new PointerTracker();
    trackerRef.current = tracker;
    let prevGeo = readGeometry(document, { x: 0, y: 0 });
    let focusOff: (() => void) | null = null;
    let disposed = false;

    const resize = () => engine.resize(window.innerWidth, window.innerHeight, window.devicePixelRatio || 1);
    const measure = () => {
      prevGeo = readGeometry(document, { x: 0, y: 0 }, prevGeo);
      engine.setGeometry(prevGeo);
    };
    const onResize = () => {
      resize();
      measure();
    };
    const onVisibility = () => engine.setState({ hidden: document.hidden });
    onResize();
    onVisibility();
    engine.setState({ enabled: true });

    const win = getCurrentWindow();
    let focused = true;
    const setFocused = (f: boolean) => {
      focused = f;
      engine.setState({ focused: f });
      if (f) measure();
    };
    win
      .onFocusChanged(({ payload }) => setFocused(payload))
      .then((off) => {
        if (disposed) off();
        else focusOff = off;
      })
      .catch(() => {});
    const syncFocus = () =>
      win
        .isFocused()
        .then((f) => {
          if (!disposed) setFocused(f);
        })
        .catch(() => {});
    void syncFocus();
    window.addEventListener("focus", syncFocus);
    window.addEventListener("blur", syncFocus);

    window.addEventListener("resize", onResize);
    document.addEventListener("visibilitychange", onVisibility);
    const ro = new ResizeObserver(measure);
    ro.observe(document.body);
    const poll = window.setInterval(() => {
      if (!document.hidden && focused) measure();
    }, GEOMETRY_POLL_MS);

    return () => {
      disposed = true;
      focusOff?.();
      window.removeEventListener("focus", syncFocus);
      window.removeEventListener("blur", syncFocus);
      window.removeEventListener("resize", onResize);
      document.removeEventListener("visibilitychange", onVisibility);
      ro.disconnect();
      window.clearInterval(poll);
      tracker.detach();
      engine.destroy();
      engineRef.current = null;
      trackerRef.current = null;
    };
  }, [enabled]);

  const { season, occasion, dark, reducedMotion, intensity, pointer, settings } = st;
  useEffect(() => {
    const engine = engineRef.current;
    const tracker = trackerRef.current;
    if (!enabled || !engine || !tracker) return;
    engine.setPalette(dark);
    engine.setIntensity(intensity);
    engine.setState({ reducedMotion });
    if (pointer) {
      tracker.attach(window, (x, y) => ({ x, y, inside: x >= 0 && y >= 0 && x <= window.innerWidth && y <= window.innerHeight }));
      engine.setPointer(tracker);
    } else {
      tracker.detach();
      engine.setPointer(null);
    }
    const ids = activeEffects({ season, occasion, dark, settings, available: availableEffects() });
    engine.setEffects(ids.filter((id) => !(reducedMotion && id === "plane")).flatMap((id) => EFFECT_FACTORIES[id]?.() ?? []));
  }, [enabled, season, occasion, dark, reducedMotion, intensity, pointer, settings]);

  useEffect(() => {
    if (!enabled) return;
    const id = requestAnimationFrame(() => window.dispatchEvent(new Event("resize")));
    return () => cancelAnimationFrame(id);
  }, [enabled, folderId, mailId]);

  if (!enabled) return null;
  return (
    <canvas
      ref={canvasRef}
      aria-hidden="true"
      style={{ position: "fixed", inset: 0, width: "100vw", height: "100vh", pointerEvents: "none", zIndex: "var(--z-seasons)" }}
    />
  );
}
