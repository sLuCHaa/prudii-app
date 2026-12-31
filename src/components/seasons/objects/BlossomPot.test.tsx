(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import i18n from "../../../lib/i18n";
import { seasonBus } from "../../../lib/seasons/bus";
import { BlossomPot } from "./BlossomPot";

function stubReduced(reduced: boolean) {
  vi.stubGlobal("matchMedia", (q: string) => ({
    matches: reduced && q.includes("reduce"),
    addEventListener() {},
    removeEventListener() {},
  }));
}

describe("BlossomPot", () => {
  let host: HTMLDivElement;
  let root: Root;
  const seen = vi.fn();
  let off: () => void;

  beforeEach(async () => {
    await i18n.changeLanguage("en");
    seen.mockClear();
    off = seasonBus.on("burst", seen);
    host = document.createElement("div");
    document.body.appendChild(host);
    root = createRoot(host);
  });

  afterEach(() => {
    off();
    act(() => root.unmount());
    host.remove();
    vi.unstubAllGlobals();
  });

  const click = () => act(() => { (host.querySelector("button") as HTMLElement).click(); });

  it("a click blows 18 petals from the pot", () => {
    stubReduced(false);
    act(() => root.render(<BlossomPot />));
    expect(host.querySelector("button")?.getAttribute("aria-label")).toBe("Blow blossoms from the flower pot");
    click();
    expect(seen).toHaveBeenCalledTimes(1);
    expect(seen.mock.calls[0][0]).toMatchObject({ kind: "petal", n: 18 });
    expect(seen.mock.calls[0][0].from).toHaveProperty("w");
  });

  it("emits nothing under reduced motion", () => {
    stubReduced(true);
    act(() => root.render(<BlossomPot />));
    click();
    expect(seen).not.toHaveBeenCalled();
  });
});
