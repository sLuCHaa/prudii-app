import { describe, it, expect } from "vitest";
import de from "../locales/de.json";
import en from "../locales/en.json";
import es from "../locales/es.json";
import fr from "../locales/fr.json";
import pt from "../locales/pt.json";
import ru from "../locales/ru.json";
import zh from "../locales/zh.json";
import { compareVersions, displayVersion, pendingRelease, readSeen, RELEASES, SEEN_KEY, type WhatsNewRelease } from "./whatsNew";

const rel = (version: string): WhatsNewRelease => ({ version, items: [{ icon: "calendar", tone: "blue", key: `whatsNew.v${version.replace(/\./g, "_")}.x` }] });
const list = [rel("1.7.0"), rel("1.8.0"), rel("1.6.0")];

describe("compareVersions", () => {
  it("orders by major, minor and patch and ignores suffixes", () => {
    expect(compareVersions("1.7.0", "1.6.11")).toBeGreaterThan(0);
    expect(compareVersions("1.7.0", "1.10.0")).toBeLessThan(0);
    expect(compareVersions("1.7.0-beta.1", "1.7.0")).toBe(0);
    expect(compareVersions("2.0", "1.99.99")).toBeGreaterThan(0);
  });
});

describe("displayVersion", () => {
  it("drops a zero patch and keeps any other", () => {
    expect(displayVersion("1.7.0")).toBe("1.7");
    expect(displayVersion("1.8.2")).toBe("1.8.2");
    expect(displayVersion("1.10.3")).toBe("1.10.3");
  });
});

describe("readSeen", () => {
  it("reads the stored version and reports unreadable storage", () => {
    expect(readSeen({ getItem: (k) => (k === SEEN_KEY ? "1.6.11" : null) })).toBe("1.6.11");
    expect(readSeen({ getItem: () => null })).toBeNull();
    expect(readSeen(null)).toBeUndefined();
    expect(readSeen({ getItem: () => { throw new Error("denied"); } })).toBeUndefined();
  });
});

describe("pendingRelease", () => {
  it("fresh_install_stores_silently", () => {
    expect(pendingRelease("1.7.0", null, false, list)).toEqual({ release: null, store: "1.7.0" });
  });

  it("shows the newest release up to the current version for existing users without a stored value", () => {
    expect(pendingRelease("1.7.0", null, true, list).release?.version).toBe("1.7.0");
  });

  it("shows only the newest release after skipped versions", () => {
    expect(pendingRelease("1.8.2", "1.6.11", true, list)).toEqual({ release: list[1], store: null });
  });

  it("falls back to the last release with highlights after a patch without its own entry", () => {
    expect(pendingRelease("1.7.1", "1.6.11", true, list).release?.version).toBe("1.7.0");
  });

  it("stores silently when no release in range has highlights", () => {
    expect(pendingRelease("1.7.3", "1.7.0", true, list)).toEqual({ release: null, store: "1.7.3" });
  });

  it("does nothing once seen, on the same version or after a downgrade", () => {
    expect(pendingRelease("1.7.0", "1.7.0", true, list)).toEqual({ release: null, store: null });
    expect(pendingRelease("1.7.0", "1.8.0", true, list)).toEqual({ release: null, store: null });
  });

  it("unreadable_storage_shows_nothing", () => {
    expect(pendingRelease("1.7.0", undefined, true, list)).toEqual({ release: null, store: null });
  });

  it("treats a garbled stored value as never seen", () => {
    expect(pendingRelease("1.7.0", "abc", true, list).release?.version).toBe("1.7.0");
  });
});

describe("RELEASES", () => {
  it("shows 1.9.9 with only its own highlights", () => {
    expect(RELEASES.map((r) => r.version)).toEqual(["1.9.9"]);
    expect(RELEASES[0].items.map((i) => i.key)).toEqual([
      "whatsNew.v1_9_9.design",
      "whatsNew.v1_9_9.pop3",
      "whatsNew.v1_9_9.keyboard",
      "whatsNew.v1_9_9.security",
    ]);
    expect(RELEASES[0].items.map((i) => i.icon)).toEqual(["sparkles", "trash", "star", "shield"]);
  });
});

describe("locale texts", () => {
  it("has title and text for every RELEASES item in all seven locales", () => {
    const locales: Record<string, { whatsNew: Record<string, unknown> }> = { de, en, es, fr, pt, ru, zh };
    for (const [name, data] of Object.entries(locales)) {
      for (const item of RELEASES.flatMap((r) => r.items)) {
        const [, version, id] = item.key.split(".");
        const entry = (data.whatsNew[version] as Record<string, { title?: string; text?: string }> | undefined)?.[id];
        expect(entry?.title, `${name} ${item.key}.title`).toBeTruthy();
        expect(entry?.text, `${name} ${item.key}.text`).toBeTruthy();
      }
    }
  });
});
