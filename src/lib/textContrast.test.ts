import { describe, expect, it } from "vitest";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";

const css = readFileSync(resolve(__dirname, "../index.css"), "utf8");

type Rgb = [number, number, number];

function block(selector: RegExp): string {
  const start = css.search(selector);
  return css.slice(start, start + css.slice(start).search(/\r?\n\}/));
}

function token(scope: string, name: string): string {
  const m = scope.match(new RegExp(`${name}:\\s*(#[0-9a-fA-F]{6})`));
  if (!m) throw new Error(`token ${name} missing`);
  return m[1];
}

const rgb = (hex: string): Rgb => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16)) as Rgb;
const over = (fg: Rgb, bg: Rgb, a: number): Rgb => fg.map((v, i) => v * a + bg[i] * (1 - a)) as Rgb;

function lum(c: Rgb): number {
  const [r, g, b] = c.map((v) => {
    const s = v / 255;
    return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function ratio(a: Rgb, b: Rgb): number {
  const [hi, lo] = [lum(a), lum(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
}

const accents = ["#3b82f6", "#B4522E", "#E0764C", "#f97316"].map(rgb);

describe.each([
  ["light", /^:root\s*\{/m],
  ["dark", /^\.dark\s*\{/m],
])("reading text in the %s theme", (_name, selector) => {
  const scope = block(selector);
  const t = (n: string) => rgb(token(scope, n));
  const bg = t("--c-bg");

  it("keeps tertiary text readable on the plain surfaces", () => {
    for (const surface of ["--c-bg", "--c-tile", "--c-bg-secondary"]) {
      expect(ratio(t("--c-text-tertiary"), t(surface))).toBeGreaterThanOrEqual(4.5);
    }
  });

  it("keeps the list preview line readable on hover and selection rows", () => {
    const fg = t("--c-text-secondary");
    expect(ratio(fg, t("--c-hover"))).toBeGreaterThanOrEqual(4.5);
    for (const a of accents) expect(ratio(fg, over(a, bg, 0.15))).toBeGreaterThanOrEqual(4.5);
  });

  it("keeps the active view toggle readable on the accent tint", () => {
    for (const a of accents) expect(ratio(t("--c-text"), over(a, bg, 0.2))).toBeGreaterThanOrEqual(4.5);
  });

  it("keeps tertiary text no brighter than secondary", () => {
    const sign = lum(bg) > 0.5 ? -1 : 1;
    expect(sign * (lum(t("--c-text-tertiary")) - lum(t("--c-text-secondary")))).toBeLessThanOrEqual(0);
  });
});

const named = ["terracotta", "blue", "purple", "green", "teal", "orange", "pink", "red", "amber"];

function accentHex(name: string, dark: boolean): string {
  const light = token(block(new RegExp(`^\\[data-accent="${name}"\\]\\s*\\{`, "m")), "--c-accent");
  if (!dark) return light;
  const m = css.match(new RegExp(`^\\.dark \\[data-accent="${name}"\\][^{]*\\{[^}]*?--c-accent:\\s*(#[0-9a-fA-F]{6})`, "m"));
  return m ? m[1] : light;
}

describe.each([
  ["light", /^:root\s*\{/m, false],
  ["dark", /^\.dark\s*\{/m, true],
])("accent text in the %s theme", (_name, selector, dark) => {
  const scope = block(selector);
  const t = (n: string) => rgb(token(scope, n));

  it.each(named)("reads on the surfaces and the tint with accent %s", (name) => {
    const accent = rgb(accentHex(name, dark));
    const text = accent.map((v) => (dark ? v * 0.65 + 255 * 0.35 : v * 0.55)) as Rgb;
    for (const surface of ["--c-bg", "--c-bg-secondary", "--c-hover"]) {
      expect(ratio(text, t(surface))).toBeGreaterThanOrEqual(4.5);
    }
    expect(ratio(text, over(accent, t("--c-bg"), 0.12))).toBeGreaterThanOrEqual(4.5);
  });

  it.each(named)("reads in the sidebar count pill with accent %s", (name) => {
    const accent = rgb(accentHex(name, dark));
    const text = accent.map((v) => (dark ? v * 0.65 + 255 * 0.35 : v * 0.55)) as Rgb;
    expect(ratio(text, over(accent, t("--c-sidebar"), 0.2))).toBeGreaterThanOrEqual(4.5);
  });

  it("defines the text token per theme", () => {
    expect(scope).toContain(dark ? "--c-accent-text: color-mix(in srgb, var(--c-accent) 65%, white)" : "--c-accent-text: color-mix(in srgb, var(--c-accent) 55%, black)");
  });
});

describe("unread stripe colour", () => {
  const start = css.indexOf(".mail-stripe-read {");
  const area = css.slice(start, css.indexOf(".mail-stripe-star {", start));

  it("uses the fixed blue only as the amber and orange fallbacks", () => {
    expect(area.match(/#3b82f6/gi)).toHaveLength(2);
    expect(area).toContain('[data-accent="amber"] { --c-unread: #3b82f6; }');
    expect(area).toContain('[data-accent="orange"] { --c-unread: #3b82f6; }');
  });
});
