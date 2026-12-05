import { describe, it, expect } from "vitest";
import en from "../locales/en.json";
import de from "../locales/de.json";
import es from "../locales/es.json";
import fr from "../locales/fr.json";
import pt from "../locales/pt.json";
import ru from "../locales/ru.json";
import zh from "../locales/zh.json";

const CODES = [
  "name_has_other_address",
  "auth_fail",
  "lookalike_domain",
  "link_mismatch",
  "name_brand_mismatch",
  "reply_to_differs",
  "new_address_on_known_domain",
  "punycode_domain",
];

const KEYS = [
  "banner.warningTitle",
  "banner.cautionTitle",
  "banner.allow",
  "banner.moveToSpam",
  "badge",
  "moved",
  ...CODES.map((c) => `reasons.${c}`),
];

function lookup(block: unknown, path: string): unknown {
  return path.split(".").reduce<unknown>((node, part) => (node as Record<string, unknown> | undefined)?.[part], block);
}

describe("scam translations", () => {
  for (const [lang, data] of Object.entries({ en, de, es, fr, pt, ru, zh })) {
    it(`${lang} has every scam text`, () => {
      const block = (data as Record<string, unknown>).scam;
      expect(KEYS.filter((k) => typeof lookup(block, k) !== "string" || !(lookup(block, k) as string).trim())).toEqual([]);
    });
  }
});
