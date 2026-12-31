import type { PointerState } from "./types";

type ToLocal = (x: number, y: number) => { x: number; y: number; inside: boolean };

export class PointerTracker {
  private s: PointerState = { x: -1000, y: -1000, vx: 0, vy: 0, speed: 0, inside: false, idleMs: 0 };
  private target: Window | null = null;
  private toLocal: ToLocal | null = null;
  private lastMove = 0;

  private onMove = (e: PointerEvent) => {
    if (!this.toLocal) return;
    const p = this.toLocal(e.clientX, e.clientY);
    const s = this.s;
    if (s.inside && p.inside) {
      s.vx = s.vx * 0.4 + (p.x - s.x) * 0.6;
      s.vy = s.vy * 0.4 + (p.y - s.y) * 0.6;
    }
    if (Math.abs(p.x - s.x) + Math.abs(p.y - s.y) > 0.5) this.lastMove = performance.now();
    s.x = p.x;
    s.y = p.y;
    s.inside = p.inside;
  };

  private onLeave = () => {
    this.s.inside = false;
  };

  attach(target: Window, toLocal: ToLocal): void {
    this.detach();
    this.target = target;
    this.toLocal = toLocal;
    this.lastMove = performance.now();
    target.addEventListener("pointermove", this.onMove, { passive: true });
    target.document.addEventListener("mouseleave", this.onLeave);
  }

  tick(dt: number): PointerState {
    const s = this.s;
    const k = Math.pow(0.86, dt);
    s.vx *= k;
    s.vy *= k;
    s.speed = Math.hypot(s.vx, s.vy);
    s.idleMs = performance.now() - this.lastMove;
    return s;
  }

  detach(): void {
    if (!this.target) return;
    this.target.removeEventListener("pointermove", this.onMove);
    this.target.document.removeEventListener("mouseleave", this.onLeave);
    this.target = null;
    this.toLocal = null;
  }
}
