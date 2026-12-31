(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import i18n from "../../lib/i18n";
import { useAppStore } from "../../stores/appStore";
import { InboxZeroState } from "../ui/EmptyState";
import { EmptyScene } from "./EmptyScene";
import type { OccasionId, SeasonId } from "../../lib/seasons/types";

describe("EmptyScene", () => {
  let host: HTMLDivElement;
  let root: Root;

  beforeEach(async () => {
    await i18n.changeLanguage("en");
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

  const show = (season: SeasonId, occasion: OccasionId = "none") =>
    act(() => root.render(<EmptyScene season={season} occasion={occasion} />));

  it.each(["winter", "summer", "autumn", "spring"] as const)("shows the %s scene", (season) => {
    show(season);
    expect(host.querySelector(`[data-scene="${season}"]`)).not.toBeNull();
  });

  it("halloween adds the pumpkin face", () => {
    show("autumn");
    expect(host.querySelector('[data-part="face"]')).toBeNull();
    show("autumn", "halloween");
    expect(host.querySelector('[data-part="face"]')).not.toBeNull();
  });

  it("falls back to the default illustration when disabled", () => {
    const base = useAppStore.getState().appSettings;
    useAppStore.setState({ appSettings: { ...base, seasons_enabled: true, seasons_empty_scene: false } });
    act(() => root.render(<InboxZeroState />));
    expect(host.querySelector("[data-scene]")).toBeNull();
    useAppStore.setState({ appSettings: { ...base, seasons_enabled: true, seasons_empty_scene: true } });
    act(() => root.render(<InboxZeroState />));
    expect(host.querySelector("[data-scene]")).not.toBeNull();
    useAppStore.setState({ appSettings: base });
  });
});
