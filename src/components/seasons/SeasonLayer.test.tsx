(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { useAppStore } from "../../stores/appStore";
import { SeasonLayer } from "./SeasonLayer";
import { SeasonSlot } from "./SeasonSlot";

const isFocused = vi.hoisted(() => vi.fn(() => Promise.resolve(true)));

vi.mock("@tauri-apps/api/window", () => ({
  getCurrentWindow: () => ({ onFocusChanged: () => Promise.resolve(() => {}), isFocused }),
}));

class RO {
  observe() {}
  disconnect() {}
}

function setEnabled(on: boolean) {
  useAppStore.setState((s) => ({ appSettings: { ...s.appSettings, seasons_enabled: on, seasons_sidebar_object: true } }));
}

describe("seasons mount", () => {
  let host: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    vi.stubGlobal("ResizeObserver", RO);
    vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue(null);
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

  it("SeasonLayer canvas has pointer-events none and aria-hidden", () => {
    setEnabled(true);
    act(() => root.render(<SeasonLayer />));
    const canvas = host.querySelector("canvas") as HTMLCanvasElement;
    expect(canvas.style.pointerEvents).toBe("none");
    expect(canvas.getAttribute("aria-hidden")).toBe("true");
  });

  it("SeasonLayer asks the window for its focus when it starts", () => {
    isFocused.mockClear();
    setEnabled(true);
    act(() => root.render(<SeasonLayer />));
    expect(isFocused).toHaveBeenCalledTimes(1);
  });

  it("renders nothing when disabled", () => {
    setEnabled(false);
    act(() => root.render(<SeasonLayer />));
    expect(host.querySelector("canvas")).toBeNull();
  });

  it("SeasonSlot renders nothing when the object is switched off", () => {
    setEnabled(true);
    useAppStore.setState((s) => ({ appSettings: { ...s.appSettings, seasons_mode: "summer", seasons_sidebar_object: false } }));
    act(() => root.render(<SeasonSlot />));
    expect(host.querySelector("[data-season-slot]")).toBeNull();
  });

  it("SeasonSlot shows the jar in summer", () => {
    setEnabled(true);
    useAppStore.setState((s) => ({ appSettings: { ...s.appSettings, seasons_mode: "summer" } }));
    act(() => root.render(<SeasonSlot />));
    expect(host.querySelector("[data-season-slot] button")).not.toBeNull();
  });

  it("SeasonSlot shows the snow globe in winter", () => {
    setEnabled(true);
    useAppStore.setState((s) => ({ appSettings: { ...s.appSettings, seasons_mode: "winter" } }));
    act(() => root.render(<SeasonSlot />));
    expect(host.querySelector("[data-season-slot] button")).not.toBeNull();
  });

  it("SeasonSlot reserves space for the leaf pile in autumn", () => {
    setEnabled(true);
    useAppStore.setState((s) => ({ appSettings: { ...s.appSettings, seasons_mode: "autumn" } }));
    act(() => root.render(<SeasonSlot />));
    expect(host.querySelector("[data-season-slot]")).not.toBeNull();
  });
});
