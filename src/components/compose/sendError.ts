import type { TFunction } from "i18next";

export function sendErrorMessage(t: TFunction, raw: string): { text: string; detail?: string } {
  const msg = raw.toLowerCase();
  if (/failed to connect|connection (refused|timed out|reset)|timed out|dns|network|unreachable/.test(msg)) {
    return { text: t("compose.sendError.connect"), detail: raw };
  }
  if (/too large|message size|size limit|exceeds|\b552\b|\b413\b/.test(msg)) {
    return { text: t("compose.sendError.tooLarge"), detail: raw };
  }
  if (/sender|relay|not allowed|rejected|denied|\b55[03]\b|\b554\b/.test(msg)) {
    return { text: t("compose.sendError.rejected"), detail: raw };
  }
  return { text: t("compose.sendError.generic"), detail: raw };
}
