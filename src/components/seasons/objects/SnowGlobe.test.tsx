(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import i18n from "../../../lib/i18n";
import { SnowGlobe } from "./SnowGlobe";

const shakeMock = vi.hoisted(() => vi.fn());
vi.mock("./globePhysics", async (orig) => ({ ...(await orig<typeof import("./globePhysics")>()), shake: shakeMock }));

function stubReduced(reduced: boolean) {
  vi.stubGlobal("matchMedia", (q: string) => ({
    matches: reduced && q.includes("reduce"),
    addEventListener() {},
    removeEventListener() {},
  }));
}

describe("SnowGlobe", () => {
  let host: HTMLDivElement;
  let root: Root;

  beforeEach(async () => {
    await i18n.changeLanguage("en");
    shakeMock.mockClear();
    vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue(null);
    vi.stubGlobal("requestAnimationFrame", () => 1);
    vi.stubGlobal("cancelAnimationFrame", () => {});
    host = document.createElement("div");
    document.body.appendChild(host);
    root = createRoot(host);
  });

  afterEach(() => {
    act(() => root.unmount());
    host.remove();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  const key = (el: Element, k: string) => act(() => { el.dispatchEvent(new KeyboardEvent("keydown", { key: k, bubbles: true })); });

  it("is a labelled button that shakes on Enter", () => {
    stubReduced(false);
    act(() => root.render(<SnowGlobe />));
    const btn = host.querySelector("button");
    expect(btn).not.toBeNull();
    expect(btn?.getAttribute("aria-label")).toBe("Shake the snow globe");
    key(btn as Element, "Enter");
    expect(shakeMock).toHaveBeenCalledTimes(1);
    key(btn as Element, "x");
    expect(shakeMock).toHaveBeenCalledTimes(1);
  });

  it("does not shake under reduced motion", () => {
    stubReduced(true);
    act(() => root.render(<SnowGlobe />));
    key(host.querySelector("button") as Element, "Enter");
    expect(shakeMock).not.toHaveBeenCalled();
  });
});
