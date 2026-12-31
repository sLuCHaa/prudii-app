import { useEffect, useRef } from "react";
import type { KeyboardEvent, PointerEvent } from "react";
import { useTranslation } from "react-i18next";
import { useSeasonState } from "../useSeasonState";
import { createGlobe, shake, stepGlobe, type Globe } from "./globePhysics";

const MAX_TILT = 14;
const SIZE = 64;

const ART = (
  <svg viewBox="0 0 64 70" width={SIZE} height={70} aria-hidden="true">
    <defs>
      <radialGradient id="seasons-globe-q" cx="40%" cy="35%">
        <stop offset="0" stopColor="#3B5B8C" />
        <stop offset="1" stopColor="#1B2A47" />
      </radialGradient>
      <linearGradient id="seasons-globe-b" x1="0" x2="0" y1="0" y2="1">
        <stop offset="0" stopColor="#B4522E" />
        <stop offset="1" stopColor="#7A3418" />
      </linearGradient>
    </defs>
    <circle cx="32" cy="29" r="24" fill="url(#seasons-globe-q)" />
    <path d="M12 44h40v-3c-6-3-12-4-20-4s-14 1-20 4z" fill="#EAF0F8" />
    <path d="M22 42v-8l6-5 6 5v8z" fill="#F4E3C3" />
    <path d="M20 35l8-7 8 7" fill="none" stroke="#B4522E" strokeWidth="2" />
    <rect x="26" y="37" width="4" height="5" fill="#E8A33D" />
    <path d="M42 42l-4-0 4-8 4 8z" fill="#2F6B4F" />
    <path d="M42 36l-3 0 3-6 3 6z" fill="#3D8A63" />
    <circle cx="32" cy="29" r="24" fill="none" stroke="rgba(255,255,255,.55)" strokeWidth="1.5" />
    <path d="M18 18a18 18 0 0 1 10-7" stroke="rgba(255,255,255,.7)" strokeWidth="2.5" fill="none" strokeLinecap="round" />
    <path d="M12 50h40l3 10H9z" fill="url(#seasons-globe-b)" />
    <rect x="9" y="60" width="46" height="4" rx="2" fill="#5C2610" />
  </svg>
);

export function SnowGlobe() {
  const { t } = useTranslation();
  const { reducedMotion } = useSeasonState();
  const btnRef = useRef<HTMLButtonElement>(null);
  const cvsRef = useRef<HTMLCanvasElement>(null);
  const globe = useRef<Globe>(createGlobe());
  const rot = useRef(0);
  const raf = useRef<number | null>(null);
  const drag = useRef<{ x: number; y: number; moved: number } | null>(null);
  const reduced = useRef(reducedMotion);
  reduced.current = reducedMotion;

  const paint = () => {
    const cvs = cvsRef.current;
    const g = cvs?.getContext("2d");
    if (!cvs || !g) return;
    g.setTransform(cvs.width / SIZE, 0, 0, cvs.height / SIZE, 0, 0);
    g.clearRect(0, 0, SIZE, SIZE);
    g.fillStyle = "#fff";
    g.globalAlpha = 0.9;
    for (const f of globe.current.flakes) {
      g.beginPath();
      g.arc(f.x, f.y, f.r, 0, 6.3);
      g.fill();
    }
  };

  const loop = () => {
    raf.current = null;
    const moving = stepGlobe(globe.current, 1);
    rot.current *= 0.88;
    const tilting = Math.abs(rot.current) > 0.1;
    if (btnRef.current) btnRef.current.style.transform = tilting ? `rotate(${rot.current.toFixed(2)}deg)` : "";
    paint();
    if (moving || tilting) raf.current = requestAnimationFrame(loop);
  };

  const kick = () => {
    if (raf.current === null) raf.current = requestAnimationFrame(loop);
  };

  useEffect(() => {
    const cvs = cvsRef.current;
    if (cvs) {
      const d = Math.min(2, window.devicePixelRatio || 1);
      cvs.width = cvs.height = SIZE * d;
    }
    paint();
    return () => {
      if (raf.current !== null) cancelAnimationFrame(raf.current);
      raf.current = null;
    };
  }, []);

  const doShake = (k: number) => {
    if (reduced.current) return;
    shake(globe.current, k);
    kick();
  };

  const onDown = (e: PointerEvent<HTMLButtonElement>) => {
    drag.current = { x: e.clientX, y: e.clientY, moved: 0 };
    e.currentTarget.setPointerCapture?.(e.pointerId);
  };

  const onMove = (e: PointerEvent<HTMLButtonElement>) => {
    const d = drag.current;
    if (!d || reduced.current) return;
    const dx = e.clientX - d.x;
    const dy = e.clientY - d.y;
    d.x = e.clientX;
    d.y = e.clientY;
    d.moved += Math.abs(dx) + Math.abs(dy);
    rot.current = Math.max(-MAX_TILT, Math.min(MAX_TILT, rot.current + dx * 0.8));
    doShake(Math.min(2.2, (Math.abs(dx) + Math.abs(dy)) * 0.08));
    kick();
  };

  const onUp = (e: PointerEvent<HTMLButtonElement>) => {
    const d = drag.current;
    drag.current = null;
    if (!d || d.moved >= 4 || reduced.current) return;
    doShake(2.4);
    const el = e.currentTarget;
    el.classList.remove("seasons-wob");
    void el.offsetWidth;
    el.classList.add("seasons-wob");
  };

  const onKey = (e: KeyboardEvent<HTMLButtonElement>) => {
    if (e.key !== "Enter" && e.key !== " ") return;
    e.preventDefault();
    doShake(2.4);
  };

  return (
    <button
      ref={btnRef}
      type="button"
      aria-label={t("seasons.globe")}
      onPointerDown={onDown}
      onPointerMove={onMove}
      onPointerUp={onUp}
      onKeyDown={onKey}
      className="absolute left-1/2 top-1 -ml-8 block cursor-pointer border-0 bg-transparent p-0 outline-none focus-visible:ring-2 focus-visible:ring-accent"
      style={{ width: SIZE, height: 70, touchAction: "none", transformOrigin: "50% 90%" }}
    >
      {ART}
      <canvas ref={cvsRef} aria-hidden="true" className="pointer-events-none absolute left-0 top-0" style={{ width: SIZE, height: SIZE }} />
    </button>
  );
}
