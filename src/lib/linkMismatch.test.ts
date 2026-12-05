import { describe, it, expect } from "vitest";
import { findLinkMismatches } from "./linkMismatch";
import { registrableDomain } from "./registrableDomain";

const link = (href: string, text: string) => `<p><a href="${href}">${text}</a></p>`;
const opts = { bulk: false };

describe("registrableDomain", () => {
  it("keeps the last two labels", () => {
    expect(registrableDomain("mail.shop.example")).toBe("shop.example");
    expect(registrableDomain("shop.example")).toBe("shop.example");
    expect(registrableDomain("Shop.Example.")).toBe("shop.example");
  });

  it("keeps three labels under second-level suffixes", () => {
    expect(registrableDomain("x.co.uk")).toBe("x.co.uk");
    expect(registrableDomain("a.b.x.co.uk")).toBe("x.co.uk");
    expect(registrableDomain("a.b.x.com.au")).toBe("x.com.au");
  });
});

describe("findLinkMismatches", () => {
  it("flags a link whose text shows another domain", () => {
    expect(findLinkMismatches(link("http://evil.example/x", "www.sparkasse.de/login"), opts)).toEqual([
      { code: "link_mismatch", params: { shown: "sparkasse.de", real: "evil.example" } },
    ]);
  });

  it("ignores links on the same registrable domain", () => {
    expect(findLinkMismatches(link("https://sparkasse.de/a", "https://www.sparkasse.de/b"), opts)).toEqual([]);
    expect(findLinkMismatches(link("https://login.sparkasse.de/a", "sparkasse.de"), opts)).toEqual([]);
  });

  it("flags an IP target when the text is no address", () => {
    expect(findLinkMismatches(link("http://192.0.2.7/x", "Hier klicken"), opts)).toEqual([
      { code: "link_mismatch", params: { shown: "", real: "192.0.2.7" } },
    ]);
  });

  it("flags an IP target when the text shows a domain", () => {
    expect(findLinkMismatches(link("http://192.0.2.7/x", "https://sparkasse.de"), opts)).toEqual([
      { code: "link_mismatch", params: { shown: "sparkasse.de", real: "192.0.2.7" } },
    ]);
  });

  it("ignores an IP target when the text shows the same IP", () => {
    expect(findLinkMismatches(link("http://192.0.2.7/x", "http://192.0.2.7/x"), opts)).toEqual([]);
    expect(findLinkMismatches(link("http://192.0.2.7:8080/x", "192.0.2.7"), opts)).toEqual([]);
  });

  it("ignores text without an address and non-web targets", () => {
    expect(findLinkMismatches(link("http://evil.example/x", "Jetzt ansehen"), opts)).toEqual([]);
    expect(findLinkMismatches(link("mailto:a@evil.example", "www.sparkasse.de"), opts)).toEqual([]);
    expect(findLinkMismatches(link("tel:+490000", "www.sparkasse.de"), opts)).toEqual([]);
    expect(findLinkMismatches(link("#top", "www.sparkasse.de"), opts)).toEqual([]);
    expect(findLinkMismatches(link("/relative", "www.sparkasse.de"), opts)).toEqual([]);
    expect(findLinkMismatches(link("javascript:void(0)", "www.sparkasse.de"), opts)).toEqual([]);
  });

  it("ignores text that only contains an address inside a sentence", () => {
    expect(findLinkMismatches(link("http://evil.example/x", "Mehr auf www.sparkasse.de lesen"), opts)).toEqual([]);
    expect(findLinkMismatches(link("http://evil.example/x", "Anna.Weber"), opts)).toEqual([]);
  });

  it("ignores targets on tracker domains", () => {
    expect(findLinkMismatches(link("https://click.sendgrid.net/ls/abc", "www.sparkasse.de"), opts)).toEqual([]);
    expect(findLinkMismatches(link("https://sendgrid.net/ls/abc", "www.sparkasse.de"), opts)).toEqual([]);
  });

  it("ignores targets on link protection hosts", () => {
    const text = "https://shop.example/angebot";
    expect(findLinkMismatches(link("https://eur01.safelinks.protection.outlook.com/?url=x", text), opts)).toEqual([]);
    expect(findLinkMismatches(link("https://urldefense.com/v3/__x__", text), opts)).toEqual([]);
    expect(findLinkMismatches(link("https://urldefense.proofpoint.com/v2/url?u=x", text), opts)).toEqual([]);
    expect(findLinkMismatches(link("https://protect-de.mimecast.com/s/abc", text), opts)).toEqual([]);
    expect(findLinkMismatches(link("https://mimecast.com/s/abc", text), opts)).toEqual([]);
    expect(findLinkMismatches(link("https://secure-web.sophos.com/x", text), opts)).toEqual([]);
  });

  it("still flags look-alike hosts of link protection services", () => {
    const text = "https://shop.example/angebot";
    expect(findLinkMismatches(link("https://safelinks.protection.outlook.com.evil.example/x", text), opts)).toHaveLength(1);
    expect(findLinkMismatches(link("https://notmimecast.com/x", text), opts)).toHaveLength(1);
  });

  it("ignores file names as link text", () => {
    for (const name of ["README.md", "main.py", "app.js", "build.sh", "lib.rs", "index.ts", "Main.hs"]) {
      expect(findLinkMismatches(link("http://evil.example/x", name), opts)).toEqual([]);
    }
  });

  it("still treats file-like text with scheme or www as an address", () => {
    expect(findLinkMismatches(link("http://evil.example/x", "https://shop.md/a"), opts)).toHaveLength(1);
    expect(findLinkMismatches(link("http://evil.example/x", "www.shop.py"), opts)).toHaveLength(1);
  });

  it("still treats other two-letter tlds without scheme as an address", () => {
    expect(findLinkMismatches(link("http://evil.example/x", "sparkasse.de"), opts)).toHaveLength(1);
  });

  it("reports nothing for bulk mail", () => {
    expect(findLinkMismatches(link("http://evil.example/x", "www.sparkasse.de"), { bulk: true })).toEqual([]);
    expect(findLinkMismatches(link("http://192.0.2.7/x", "Hier klicken"), { bulk: true })).toEqual([]);
  });

  it("survives non-latin text, broken markup and bad targets", () => {
    const html = [
      link("http://evil.example/x", "пример.рф/вход"),
      link("http://xn--e1afmkfd.xn--p1ai/", "пример.рф"),
      link("http://evil.example/x", "银行.中国"),
      link("http://", "www.sparkasse.de"),
      link("https://[::1/x", "www.sparkasse.de"),
      "<a href='http://evil.example'><b>www.sparkasse.de",
      "<<a href=>>></a><a>",
    ].join("");
    expect(() => findLinkMismatches(html, opts)).not.toThrow();
    const reasons = findLinkMismatches(html, opts);
    expect(reasons.every((r) => r.code === "link_mismatch")).toBe(true);
  });

  it("treats a cyrillic text domain equal to its punycode target as the same", () => {
    expect(findLinkMismatches(link("http://xn--e1afmkfd.xn--p1ai/", "пример.рф"), opts)).toEqual([]);
  });

  it("returns at most three distinct reasons", () => {
    const html = [
      link("http://a.example/x", "www.sparkasse.de"),
      link("http://a.example/y", "www.sparkasse.de"),
      link("http://b.example/x", "www.sparkasse.de"),
      link("http://c.example/x", "www.sparkasse.de"),
      link("http://d.example/x", "www.sparkasse.de"),
    ].join("");
    const reasons = findLinkMismatches(html, opts);
    expect(reasons).toHaveLength(3);
    expect(new Set(reasons.map((r) => r.params.real)).size).toBe(3);
  });

  it("checks only the first 500 links", () => {
    const harmless = Array.from({ length: 500 }, () => link("https://sparkasse.de/a", "Weiter")).join("");
    const html = harmless + link("http://evil.example/x", "www.sparkasse.de");
    expect(findLinkMismatches(html, opts)).toEqual([]);

    const many = Array.from({ length: 20000 }, (_, i) => link(`http://h${i}.example/x`, "www.sparkasse.de")).join("");
    const start = performance.now();
    expect(findLinkMismatches(many, opts)).toHaveLength(3);
    expect(performance.now() - start).toBeLessThan(2000);
  });
});
