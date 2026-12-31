import type { Rect } from "./types";

export interface BusEvents {
  burst: { kind: "petal" | "bubble" | "firefly"; from: Rect; n: number };
  plane: { from: Rect; to: Rect | null };
}

type Handler<K extends keyof BusEvents> = (p: BusEvents[K]) => void;

const handlers: { [K in keyof BusEvents]: Set<Handler<K>> } = { burst: new Set(), plane: new Set() };

let active = true;

export const seasonBus = {
  setActive(on: boolean): void {
    active = on;
  },
  emit<K extends keyof BusEvents>(type: K, p: BusEvents[K]): void {
    if (!active) return;
    for (const fn of handlers[type] as Set<Handler<K>>) fn(p);
  },
  on<K extends keyof BusEvents>(type: K, fn: Handler<K>): () => void {
    (handlers[type] as Set<Handler<K>>).add(fn);
    return () => {
      (handlers[type] as Set<Handler<K>>).delete(fn);
    };
  },
};
