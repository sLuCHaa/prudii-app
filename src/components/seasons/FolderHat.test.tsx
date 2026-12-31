(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { useAppStore } from "../../stores/appStore";
import { FolderHat, InboxIcon } from "./FolderHat";

describe("FolderHat", () => {
  let host: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    vi.stubGlobal("matchMedia", (q: string) => ({
      matches: q.includes("reduce"),
      addEventListener() {},
      removeEventListener() {},
    }));
    host = document.createElement("div");
    document.body.appendChild(host);
    root = createRoot(host);
  });

  afterEach(() => {
    act(() => root.unmount());
    host.remove();
    vi.unstubAllGlobals();
  });

  it("renders winter hat", () => {
    act(() => root.render(<FolderHat season="winter" occasion="none" />));
    const svg = host.querySelector("svg");
    expect(svg?.getAttribute("data-hat")).toBe("winter");
    expect(svg?.getAttribute("aria-hidden")).toBe("true");
    expect(svg?.className.baseVal).toContain("pointer-events-none");
  });

  it("occasion wins over season", () => {
    act(() => root.render(<FolderHat season="winter" occasion="halloween" />));
    expect(host.querySelector("svg")?.getAttribute("data-hat")).toBe("halloween");
  });

  it("falls back to the season without a hat for the occasion", () => {
    act(() => root.render(<FolderHat season="spring" occasion="easter" />));
    expect(host.querySelector("svg")?.getAttribute("data-hat")).toBe("spring");
  });

  it("renders nothing when disabled", () => {
    const base = useAppStore.getState().appSettings;
    act(() => useAppStore.setState({ appSettings: { ...base, seasons_enabled: true, seasons_folder_hats: true } }));
    act(() => root.render(<InboxIcon />));
    expect(host.querySelector("[data-hat]")).not.toBeNull();
    act(() => useAppStore.setState({ appSettings: { ...base, seasons_enabled: true, seasons_folder_hats: false } }));
    expect(host.querySelector("[data-hat]")).toBeNull();
    act(() => useAppStore.setState({ appSettings: { ...base, seasons_enabled: false, seasons_folder_hats: true } }));
    expect(host.querySelector("[data-hat]")).toBeNull();
    act(() => useAppStore.setState({ appSettings: base }));
  });
});
