const SECOND_LEVEL = new Set([
  "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "com.au", "net.au", "org.au", "co.jp", "ne.jp", "or.jp", "com.br", "net.br",
  "co.nz", "co.za", "com.mx", "com.tr", "com.cn", "co.in", "co.kr",
]);

/** Mirrors `registrable_domain` in `src-tauri/src/scam/domain.rs`; keep both lists identical. */
export function registrableDomain(host: string): string {
  const clean = host.trim().replace(/^\.+|\.+$/g, "").toLowerCase();
  const labels = clean.split(".");
  if (labels.length <= 2) return clean;
  const lastTwo = labels.slice(-2).join(".");
  return labels.slice(SECOND_LEVEL.has(lastTwo) ? -3 : -2).join(".");
}
