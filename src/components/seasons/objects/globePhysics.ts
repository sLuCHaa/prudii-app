export const GLOBE_CX = 32;
export const GLOBE_CY = 29;
export const GLOBE_R = 24;
export const GLOBE_FLOOR = 44;

export interface GlobeFlake {
  x: number;
  y: number;
  vx: number;
  vy: number;
  r: number;
  rest: boolean;
}

export interface Globe {
  flakes: GlobeFlake[];
}

const rnd = (a: number, b: number) => a + Math.random() * (b - a);

export function createGlobe(n = 46): Globe {
  const flakes: GlobeFlake[] = [];
  for (let i = 0; i < n; i++) {
    flakes.push({ x: rnd(14, 50), y: GLOBE_FLOOR - rnd(0, 2), vx: 0, vy: 0, r: rnd(0.7, 1.6), rest: true });
  }
  return { flakes };
}

export function shake(g: Globe, k: number): void {
  for (const f of g.flakes) {
    f.rest = false;
    f.vx += rnd(-1, 1) * k;
    f.vy += rnd(-1.8, 0.3) * k;
  }
}

export function stepGlobe(g: Globe, dt: number): boolean {
  let moving = false;
  for (const f of g.flakes) {
    if (f.rest) continue;
    moving = true;
    f.vy += 0.018 * dt;
    f.vx *= 0.97;
    f.vy *= 0.975;
    f.x += f.vx * dt;
    f.y += f.vy * dt;
    const dx = f.x - GLOBE_CX;
    const dy = f.y - GLOBE_CY;
    const d = Math.hypot(dx, dy);
    if (d > GLOBE_R - 2) {
      f.x = GLOBE_CX + (dx / d) * (GLOBE_R - 2);
      f.y = GLOBE_CY + (dy / d) * (GLOBE_R - 2);
      f.vx *= -0.4;
      f.vy *= -0.4;
    }
    if (f.y >= GLOBE_FLOOR - f.r) {
      f.y = GLOBE_FLOOR - f.r - rnd(0, 1.5);
      if (Math.abs(f.vy) < 0.6) {
        f.rest = true;
        f.vx = 0;
        f.vy = 0;
      } else f.vy *= -0.3;
    }
  }
  return moving;
}
