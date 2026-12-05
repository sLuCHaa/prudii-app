import { useTranslation } from "react-i18next";
import { ShieldAlert } from "../icons";
import { scamLevel } from "../../lib/scam";
import type { Mail } from "../../types";

export function ScamBadge({ mail }: { mail: Mail }) {
  const { t } = useTranslation();
  if (scamLevel(mail) !== "warning") return null;
  return (
    <span className="shrink-0 text-danger" title={t("scam.badge")}>
      <ShieldAlert className="w-3.5 h-3.5" />
    </span>
  );
}
