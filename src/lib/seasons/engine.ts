import { seasonBus } from "./bus";
import { MAX_DPR, MAX_DT } from "./config";
import { paletteFor } from "./palette";
import { PointerTracker } from "./pointer";
import type { Effect, FrameCtx, Intensity, Palette, SceneGeometry } from "./types";

export interface RunState {
  enabled: boolean;
  reducedMotion: boolean;
  hidden: boolean;
  focused: boolean;
}

export function shouldRun(s: RunState & { hasEffects: boolean }): boolean {
  return s.enabled && !s.reducedMotion && !s.hidden && s.focused && s.hasEffects;
}

interface Deps {
  raf?: (cb: FrameRequestCallback) => number;
  caf?: (id: number) => void;
}

const EMPTY_GEO: SceneGeometry = { ledges: [], calm: [], block: [], slot: null, anchors: {} };

export class SeasonEngine {
  private effects: Effect[] = [];
  private state: RunState = { enabled: true, reducedMotion: false, hidden: false, focused: true };
  private geo: SceneGeometry = EMPTY_GEO;
  private palette: Palette = paletteFor(false);
  private intensity: Intensity = "normal";
  private pointer: PointerTracker | null = null;
  private rafId: number | null = null;
  private lastT: number | null = null;
  private w = 0;
  private h = 0;
  private readonly raf: (cb: FrameRequestCallback) => number;
  private readonly caf: (id: number) => void;
  private readonly g: CanvasRenderingContext2D | null;

  constructor(private canvas: HTMLCanvasElement, deps: Deps = {}) {
    this.raf = deps.raf ?? ((cb) => requestAnimationFrame(cb));
    this.caf = deps.caf ?? ((id) => cancelAnimationFrame(id));
    this.g = canvas.getContext("2d");
  }

  setEffects(e: Effect[]): void {
    for (const old of this.effects) if (!e.includes(old)) old.dispose?.();
    this.effects = e;
    this.sync();
  }

  setState(p: Partial<RunState>): void {
    this.state = { ...this.state, ...p };
    this.sync();
  }

  setGeometry(g: SceneGeometry): void {
    this.geo = g;
    this.paintStatic();
  }

  setPalette(dark: boolean): void {
    this.palette = paletteFor(dark);
    this.paintStatic();
  }

  setIntensity(i: Intensity): void {
    this.intensity = i;
    this.paintStatic();
  }

  setPointer(p: PointerTracker | null): void {
    this.pointer = p;
  }

  resize(w: number, h: number, dpr: number): void {
    this.w = w;
    this.h = h;
    const d = Math.min(dpr, MAX_DPR);
    this.canvas.width = Math.round(w * d);
    this.canvas.height = Math.round(h * d);
    this.g?.setTransform(d, 0, 0, d, 0, 0);
    this.paintStatic();
  }

  isRunning(): boolean {
    return this.rafId !== null;
  }

  destroy(): void {
    this.stop();
    seasonBus.setActive(true);
    for (const old of this.effects) old.dispose?.();
    this.effects = [];
    this.pointer = null;
  }

  private sync(): void {
    const run = shouldRun({ ...this.state, hasEffects: this.effects.length > 0 });
    seasonBus.setActive(run);
    if (run && this.rafId === null) {
      this.lastT = null;
      this.rafId = this.raf(this.frame);
    } else if (!run) {
      this.stop();
      this.g?.clearRect(0, 0, this.w, this.h);
      this.paintStatic();
    }
  }

  private paintStatic(): void {
    const g = this.g;
    const s = this.state;
    if (!g || this.rafId !== null || !s.enabled || !s.reducedMotion || s.hidden) return;
    g.clearRect(0, 0, this.w, this.h);
    const ctx = this.ctx(0, 0);
    for (const e of this.effects) {
      if (!e.staticFrame) continue;
      this.clipped(g, e, () => e.staticFrame?.(g, ctx));
    }
  }

  private clipped(g: CanvasRenderingContext2D, e: Effect, paint: () => void): void {
    const block = this.geo.block;
    const clip = !e.event && block.length > 0;
    if (clip) {
      g.save();
      g.beginPath();
      g.rect(0, 0, this.w, this.h);
      for (const r of block) g.rect(r.x, r.y, r.w, r.h);
      g.clip("evenodd");
    }
    paint();
    if (clip) g.restore();
  }

  private stop(): void {
    if (this.rafId !== null) this.caf(this.rafId);
    this.rafId = null;
    this.lastT = null;
  }

  private ctx(dt: number, now: number): FrameCtx {
    return {
      w: this.w,
      h: this.h,
      dt,
      now,
      pointer: this.pointer ? this.pointer.tick(dt) : null,
      geo: this.geo,
      palette: this.palette,
      intensity: this.intensity,
      dark: this.palette.dark,
    };
  }

  private frame = (t: number): void => {
    const dt = this.lastT === null ? 1 : Math.min(MAX_DT, (t - this.lastT) / 16.667);
    this.lastT = t;
    this.render(this.ctx(dt, t));
    if (this.rafId !== null) this.rafId = this.raf(this.frame);
  };

  private render(ctx: FrameCtx): void {
    const g = this.g;
    for (const e of this.effects) e.step(ctx);
    if (!g) return;
    g.clearRect(0, 0, this.w, this.h);
    for (const e of this.effects) this.clipped(g, e, () => e.draw(g, ctx));
  }
}
