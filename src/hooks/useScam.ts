import { useMutation, useQuery, useQueryClient, type QueryClient } from "@tanstack/react-query";
import { allowScamSender, assessPendingScamMails, getScamInfo } from "../lib/tauri";
import { invalidateMailListQueries } from "../lib/mailQueries";
import type { ScamInfo } from "../types";
import i18n from "../lib/i18n";
import { useAppStore } from "../stores/appStore";

export function useScamInfo(mailId: string | null, level: string | null) {
  return useQuery<ScamInfo | null>({
    queryKey: ["scam-info", mailId, level],
    queryFn: () => getScamInfo(mailId!),
    enabled: !!mailId && !!level,
  });
}

export function useAllowScamSender() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (mailId: string) => allowScamSender(mailId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ["scam-info"] });
      invalidateMailListQueries(queryClient);
    },
    onError: (err) => {
      useAppStore.getState().addToast("error", i18n.t("errors.generic"), err instanceof Error ? err.message : String(err));
    },
  });
}

export async function runScamAssessment(queryClient: QueryClient): Promise<number> {
  const n = await assessPendingScamMails();
  if (n > 0) {
    queryClient.invalidateQueries({ queryKey: ["scam-info"] });
    invalidateMailListQueries(queryClient);
  }
  return n;
}
