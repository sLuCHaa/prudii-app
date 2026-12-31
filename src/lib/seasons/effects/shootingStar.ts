import type { Effect } from "../types";

export interface Star { x: number; y: number; vx: number; vy: number; life: number }

const rnd = (a: number, b: number) => a + Math.random() * (b - a);

export const nextDelay = (): number => rnd(500, 1400);

export function newStar(w: number, h: number): Star {
  return { x: rnd(w * 0.4, w), y: rnd(10, Math.max(11, h * 0.25)), vx: -rnd(8, 11), vy: rnd(2.5, 4), life: rnd(28, 40) };
}

export function stepStar(s: Star, dt: number): boolean {
  s.x += s.vx * dt;
  s.y += s.vy * dt;
  s.life -= dt;
  return s.life > 0;
}

export function createShootingStar(): Effect {
  let stars: Star[] = [];
  let wait = nextDelay();
  return {
    id: "shootingStar",
    step(ctx) {
      wait -= ctx.dt;
      if (wait <= 0) {
        wait = nextDelay();
        stars.push(newStar(ctx.w, ctx.h));
      }
      stars = stars.filter((s) => stepStar(s, ctx.dt));
    },
    draw(g) {
      for (const s of stars) {
        const grad = g.createLinearGradient(s.x, s.y, s.x - s.vx * 7, s.y - s.vy * 7);
        grad.addColorStop(0, "rgba(255,255,240,.95)");
        grad.addColorStop(1, "rgba(255,255,240,0)");
        g.save();
        g.globalAlpha = Math.min(1, s.life / 15);
        g.strokeStyle = grad;
        g.lineWidth = 1.6;
        g.beginPath();
        g.moveTo(s.x, s.y);
        g.lineTo(s.x - s.vx * 7, s.y - s.vy * 7);
        g.stroke();
        g.restore();
      }
    },
    count: () => stars.length,
    reset() {
      stars = [];
      wait = nextDelay();
    },
  };
}
