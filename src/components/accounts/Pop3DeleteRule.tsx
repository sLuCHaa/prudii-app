import { useId } from "react";
import { Trans, useTranslation } from "react-i18next";
import { clampDeleteDays, describePop3Rule, type Pop3Rule } from "../../lib/pop3";
import type { Pop3DeleteMode } from "../../types";
import { AlertTriangle } from "../icons";
import { Switch } from "../ui/Switch";

const MODES: { value: Pop3DeleteMode; labelKey: string }[] = [
  { value: "keep", labelKey: "pop3.mode.keep" },
  { value: "after_fetch", labelKey: "pop3.mode.afterFetch" },
  { value: "after_days", labelKey: "pop3.mode.afterDays" },
];

interface Pop3DeleteRuleProps {
  rule: Pop3Rule;
  onChange: (rule: Pop3Rule) => void;
  hideTitle?: boolean;
  fallbackDays?: number;
}

export function Pop3DeleteRule({ rule, onChange, hideTitle, fallbackDays }: Pop3DeleteRuleProps) {
  const { t } = useTranslation();
  const id = useId();
  const daysId = `${id}-days`;
  const withLocalId = `${id}-with-local`;
  const days = clampDeleteDays(rule.days, fallbackDays);

  return (
    <div className="space-y-2">
      {!hideTitle && <span className="block text-sm font-medium text-text-secondary">{t("pop3.ruleTitle")}</span>}
      <p className="text-sm text-text">
        {describePop3Rule(t, { ...rule, days })}
      </p>
      <div role="group" aria-label={t("pop3.ruleTitle")} className="flex flex-col gap-2">
        {MODES.map((mode) => (
          <button
            key={mode.value}
            type="button"
            aria-pressed={rule.mode === mode.value}
            onClick={() => onChange({ ...rule, mode: mode.value })}
            className={`px-3 py-2 rounded-lg border text-sm font-medium transition-colors ${
              rule.mode === mode.value
                ? "border-accent bg-accent/10 text-accent"
                : "border-border text-text-secondary hover:bg-hover"
            }`}
          >
            {t(mode.labelKey, { count: days })}
          </button>
        ))}
      </div>
      {rule.mode !== "keep" && (
        <div className="flex items-start gap-2 p-3 rounded-lg bg-warning/10 text-sm text-warning-fg">
          <AlertTriangle className="w-4 h-4 shrink-0 mt-0.5" />
          <p>
            {rule.mode === "after_days" ? (
              <Trans i18nKey="pop3.rule.localOnlyDays" count={days} components={{ b: <strong /> }} />
            ) : (
              t("pop3.rule.localOnly")
            )}
          </p>
        </div>
      )}
      {rule.mode === "after_days" && (
        <div>
          <label htmlFor={daysId} className="block text-sm font-medium text-text-secondary mb-1">
            {t("pop3.days")}
          </label>
          {/* NaN stands for an emptied field until blur */}
          <input
            id={daysId}
            type="number"
            min={1}
            max={365}
            value={Number.isNaN(rule.days) ? "" : rule.days}
            onChange={(e) => onChange({ ...rule, days: e.target.value === "" ? NaN : Number(e.target.value) })}
            onBlur={() => onChange({ ...rule, days: clampDeleteDays(rule.days, fallbackDays) })}
            className="w-28 px-3 py-2 rounded-control inset-shadow-field border border-border bg-surface text-text focus:border-accent"
          />
        </div>
      )}
      <div className="flex items-center justify-between gap-3">
        <span id={withLocalId} className="text-sm text-text-secondary">
          {t("pop3.withLocal")}
        </span>
        <Switch
          checked={rule.withLocal}
          onChange={(withLocal) => onChange({ ...rule, withLocal })}
          aria-labelledby={withLocalId}
          className="shrink-0"
        />
      </div>
    </div>
  );
}
