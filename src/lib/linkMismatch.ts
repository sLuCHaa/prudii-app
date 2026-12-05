import type { ScamReason } from "../types";
import { registrableDomain } from "./registrableDomain";
import trackerDomains from "./trackerDomains.json";

const MAX_LINKS = 500;
const MAX_REASONS = 3;
const MAX_TEXT = 300;

const TRACKER_DOMAINS = new Set(Object.keys(trackerDomains));
const COMMON_TLDS = new Set([
  "com", "net", "org", "info", "biz", "edu", "gov", "app", "dev", "online", "shop", "site", "xyz", "top",
]);
const FILE_EXTENSIONS = new Set(["js", "py", "md", "sh", "ts", "rs", "cc", "rb", "pl", "ps", "cs", "pm", "so", "sc", "vb", "rc", "ml", "hs"]);
const PROTECTION_HOSTS = [
  "safelinks.protection.outlook.com",
  "urldefense.com",
  "urldefense.proofpoint.com",
  "mimecast.com",
  "sophos.com",
];

const IPV4 = /^\d{1,3}(?:\.\d{1,3}){3}$/;
const IP_TEXT = /^(?:https?:\/\/)?(\d{1,3}(?:\.\d{1,3}){3})(?::\d+)?(?:[/?#]\S*)?$/i;
const ADDRESS_TEXT =
  /^(?:(https?:\/\/)|(www\.))?((?:[a-z0-9\u00a1-\uffff](?:[a-z0-9\u00a1-\uffff-]*[a-z0-9\u00a1-\uffff])?\.)+([a-z\u00a1-\uffff]{2,}))(?::\d+)?(?:[/?#]\S*)?$/i;

function isIp(host: string): boolean {
  return IPV4.test(host) || host.startsWith("[");
}

function isTrackerHost(host: string): boolean {
  const labels = host.split(".");
  for (let i = 0; i < labels.length - 1; i++) {
    if (TRACKER_DOMAINS.has(labels.slice(i).join("."))) return true;
  }
  return false;
}

function isProtectionHost(host: string): boolean {
  return PROTECTION_HOSTS.some((h) => host === h || host.endsWith(`.${h}`));
}

function targetHost(href: string): string | null {
  try {
    const url = new URL(href.trim());
    if (url.protocol !== "http:" && url.protocol !== "https:") return null;
    return url.hostname.toLowerCase() || null;
  } catch {
    return null;
  }
}

function shownHost(text: string): string | null {
  if (!text || text.length > MAX_TEXT) return null;
  const ip = IP_TEXT.exec(text);
  if (ip) return ip[1];
  const match = ADDRESS_TEXT.exec(text);
  if (!match) return null;
  const [, scheme, www, host, tld] = match;
  if (!scheme && !www) {
    const t = tld.toLowerCase();
    if (FILE_EXTENSIONS.has(t) || (t.length > 2 && !COMMON_TLDS.has(t))) return null;
  }
  try {
    return new URL(`http://${host}`).hostname.toLowerCase() || null;
  } catch {
    return null;
  }
}

export function findLinkMismatches(html: string, opts: { bulk: boolean }): ScamReason[] {
  if (opts.bulk || !html) return [];
  let anchors: HTMLAnchorElement[];
  try {
    const doc = new DOMParser().parseFromString(html, "text/html");
    anchors = Array.from(doc.querySelectorAll<HTMLAnchorElement>("a[href]")).slice(0, MAX_LINKS);
  } catch {
    return [];
  }

  const reasons: ScamReason[] = [];
  const seen = new Set<string>();
  for (const a of anchors) {
    const host = targetHost(a.getAttribute("href") ?? "");
    if (!host || isTrackerHost(host) || isProtectionHost(host)) continue;
    const text = (a.textContent ?? "").replace(/\s+/g, " ").trim();
    const shown = shownHost(text);
    const realIsIp = isIp(host);
    if (!shown && !realIsIp) continue;
    if (shown === host) continue;

    const real = realIsIp ? host : registrableDomain(host);
    const shownLabel = !shown ? "" : isIp(shown) ? shown : registrableDomain(shown);
    if (shownLabel === real) continue;

    const key = `${shownLabel}|${real}`;
    if (seen.has(key)) continue;
    seen.add(key);
    reasons.push({ code: "link_mismatch", params: { shown: shownLabel, real } });
    if (reasons.length >= MAX_REASONS) break;
  }
  return reasons;
}
