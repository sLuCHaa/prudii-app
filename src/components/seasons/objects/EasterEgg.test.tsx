(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import i18n from "../../../lib/i18n";
import { seasonBus } from "../../../lib/seasons/bus";
import { EasterEgg } from "./EasterEgg";

describe("EasterEgg", () => {
  let host: HTMLDivElement;
  let root: Root;
  const seen = vi.fn();
  let off: () => void;

  beforeEach(async () => {
    await i18n.changeLanguage("en");
    vi.stubGlobal("matchMedia", () => ({ matches: false, addEventListener() {}, removeEventListener() {} }));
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

  it("a click bursts 24 petals and the egg is gone for the session", () => {
    act(() => root.render(<EasterEgg />));
    const btn = host.querySelector("button") as HTMLElement;
    expect(btn.getAttribute("aria-label")).toBe("An Easter egg");
    act(() => { btn.click(); });
    expect(seen).toHaveBeenCalledTimes(1);
    expect(seen.mock.calls[0][0]).toMatchObject({ kind: "petal", n: 24 });
    expect(host.querySelector("button")).toBeNull();
    act(() => root.render(<EasterEgg key="again" />));
    expect(host.querySelector("button")).toBeNull();
  });
});
