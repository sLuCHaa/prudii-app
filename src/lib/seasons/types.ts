export type SeasonId = "spring" | "summer" | "autumn" | "winter";
export type SeasonMode = "auto" | SeasonId;
export type OccasionId = "halloween" | "newyear" | "easter" | "none";
export type Intensity = "subtle" | "normal" | "lots";

export interface Rect { x: number; y: number; w: number; h: number }
export interface Point { x: number; y: number }
export interface Ledge { id: string; x: number; y: number; w: number; n: number; h: Float32Array }

export interface SceneGeometry {
  ledges: Ledge[];
  calm: Rect[];
  block: Rect[];
  slot: Rect | null;
  anchors: Record<string, Rect>;
}

export interface PointerState {
  x: number;
  y: number;
  vx: number;
  vy: number;
  speed: number;
  inside: boolean;
  idleMs: number;
}

export interface Palette {
  dark: boolean;
  flake: string;
  cap: string;
  capStroke: string;
  leaves: string[];
  petals: string[];
  fireworks: string[];
}

export type EffectId =
  | "snow" | "leaves" | "petals" | "butterfly" | "bubbles"
  | "fireflies" | "shootingStar" | "plane" | "fireworks" | "spider";

export interface FrameCtx {
  w: number;
  h: number;
  dt: number;
  now: number;
  pointer: PointerState | null;
  geo: SceneGeometry;
  palette: Palette;
  intensity: Intensity;
  dark: boolean;
}

export interface Effect {
  id: EffectId;
  event?: true;
  step(ctx: FrameCtx): void;
  draw(g: CanvasRenderingContext2D, ctx: FrameCtx): void;
  staticFrame?(g: CanvasRenderingContext2D, ctx: FrameCtx): void;
  count(): number;
  reset(): void;
  dispose?(): void;
}
