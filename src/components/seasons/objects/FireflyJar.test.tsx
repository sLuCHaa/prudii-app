(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import i18n from "../../../lib/i18n";
import { seasonBus } from "../../../lib/seasons/bus";
import { useAppStore } from "../../../stores/appStore";
import { FireflyJar } from "./FireflyJar";

function stubReduced(reduced: boolean) {
  vi.stubGlobal("matchMedia", (q: string) => ({
    matches: reduced && q.includes("reduce"),
    addEventListener() {},
    removeEventListener() {},
  }));
}

describe("FireflyJar", () => {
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
    useAppStore.setState({ darkMode: false });
  });

  const click = () => act(() => { (host.querySelector("button") as HTMLElement).click(); });

  it("dark: releases 8 fireflies", () => {
    stubReduced(false);
    useAppStore.setState({ darkMode: true });
    act(() => root.render(<FireflyJar />));
    expect(host.querySelector("button")?.getAttribute("aria-label")).toBe("Release the fireflies");
    click();
    expect(seen.mock.calls[0][0]).toMatchObject({ kind: "firefly", n: 8 });
  });

  it("light: blows 6 bubbles", () => {
    stubReduced(false);
    useAppStore.setState({ darkMode: false });
    act(() => root.render(<FireflyJar />));
    expect(host.querySelector("button")?.getAttribute("aria-label")).toBe("Blow soap bubbles");
    click();
    expect(seen.mock.calls[0][0]).toMatchObject({ kind: "bubble", n: 6 });
  });

  it("emits nothing under reduced motion", () => {
    stubReduced(true);
    act(() => root.render(<FireflyJar />));
    click();
    expect(seen).not.toHaveBeenCalled();
  });
});
