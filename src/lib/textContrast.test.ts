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
