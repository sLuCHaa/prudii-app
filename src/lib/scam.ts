import type { Mail } from "../types";

export type { ScamInfo, ScamReason } from "../types";

export function scamLevel(mail: Mail): "caution" | "warning" | null {
  return mail.scam_level === "caution" || mail.scam_level === "warning" ? mail.scam_level : null;
}
