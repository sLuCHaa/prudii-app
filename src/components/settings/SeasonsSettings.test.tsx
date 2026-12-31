(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import i18n from "../../lib/i18n";
import { SeasonsSettings } from "./SeasonsSettings";
import { useAppStore } from "../../stores/appStore";

const base = useAppStore.getState().appSettings;

describe("SeasonsSettings", () => {
  let host: HTMLDivElement;
  let root: Root;

  beforeEach(async () => {
    await i18n.changeLanguage("de");
    host = document.createElement("div");
    document.body.appendChild(host);
    root = createRoot(host);
  });

  afterEach(() => {
    act(() => root.unmount());
    host.remove();
  });

  it("renders sub rows disabled while main switch is off", () => {
    const onChange = vi.fn();
    act(() => root.render(<SeasonsSettings settings={{ ...base, seasons_enabled: false }} onChange={onChange} />));
    const rows = host.querySelectorAll(".settings-row");
    expect(rows.length).toBeGreaterThan(1);
    expect(rows[0].getAttribute("aria-disabled")).toBeNull();
    for (const row of Array.from(rows).slice(1)) expect(row.getAttribute("aria-disabled")).toBe("true");
    act(() => (host.querySelector('[role="switch"]') as HTMLButtonElement).click());
    expect(onChange).toHaveBeenCalledWith("seasons_enabled", true);
  });

  it("enables the sub rows once the main switch is on", () => {
    act(() => root.render(<SeasonsSettings settings={{ ...base, seasons_enabled: true }} onChange={vi.fn()} />));
    expect(host.querySelectorAll('.settings-row[aria-disabled="true"]').length).toBe(0);
  });
});
