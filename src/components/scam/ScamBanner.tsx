import { useQueryClient } from "@tanstack/react-query";
import { useTranslation } from "react-i18next";
import { ShieldAlert } from "../icons";
import { useAllowScamSender, useScamInfo } from "../../hooks/useScam";
import { scamLevel } from "../../lib/scam";
import { listFolders, moveMail } from "../../lib/tauri";
import { invalidateMailListQueries } from "../../lib/mailQueries";
import { useAppStore } from "../../stores/appStore";
import type { Folder, Mail } from "../../types";

export function ScamBanner({ mail }: { mail: Mail }) {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const level = scamLevel(mail);
  const { data: info } = useScamInfo(mail.id, level);
  const allow = useAllowScamSender();
  if (!level || !info || info.reasons.length === 0) return null;

  const warning = level === "warning";

  const moveToSpam = async () => {
    const { addToast } = useAppStore.getState();
    try {
      const folders = await queryClient.fetchQuery<Folder[]>({
        queryKey: ["folders", mail.account_id],
        queryFn: () => listFolders(mail.account_id),
      });
      const spam = folders.find((f) => f.folder_type === "spam");
      if (!spam) throw new Error(t("errors.generic"));
      await moveMail(mail.id, spam.id);
      invalidateMailListQueries(queryClient);
      addToast("success", t("scam.moved"));
    } catch (err) {
      addToast("error", t("errors.generic"), err instanceof Error ? err.message : String(err));
    }
  };

  return (
    <div
      role="alert"
      className={`px-4 py-3 mb-2 rounded-lg border text-xs ${
        warning ? "bg-danger/10 border-danger/40 text-text" : "bg-bg-secondary border-border text-text-secondary"
      }`}
    >
      <div className="flex items-center gap-2 text-sm font-medium">
        <ShieldAlert className={`w-4 h-4 shrink-0 ${warning ? "text-danger" : "text-warning-fg"}`} />
        <span>{warning ? t("scam.banner.warningTitle") : t("scam.banner.cautionTitle")}</span>
      </div>
      <ul className="mt-2 ml-6 list-disc space-y-0.5">
        {info.reasons.map((r, i) => (
          <li key={`${r.code}-${i}`}>{t(`scam.reasons.${r.code}`, r.params)}</li>
        ))}
      </ul>
      <div className="mt-2 ml-6 flex flex-wrap gap-2">
        {!info.allowed && (
          <button
            type="button"
            onClick={() => allow.mutate(mail.id)}
            disabled={allow.isPending}
            className="px-2 py-1 rounded hover:bg-hover transition-colors text-accent font-medium"
          >
            {t("scam.banner.allow")}
          </button>
        )}
        <button
          type="button"
          onClick={moveToSpam}
          className="px-2 py-1 rounded hover:bg-hover transition-colors text-accent font-medium"
        >
          {t("scam.banner.moveToSpam")}
        </button>
      </div>
    </div>
  );
}
