import { useState, useEffect, useRef } from "react";
import { motion } from "motion/react";
import { useFocusTrap } from "../../hooks/useFocusTrap";
import { useModalExit } from "../motion/modalExit";
import { X, Sun, Moon, Monitor, Trash2, ChevronRight, ArrowLeft, Save, RefreshCw, Server, Palette, Clock, FolderOpen, Power, AppWindow, Globe, Bell, Volume2, Image, Settings2, Users, Database, Filter, Info, Sparkles, Mail, Key, FileType, Send, Download, Eye, EyeOff, Plus, PanelLeft, Shield, Star, Type, CalendarDays, Tags, Lock, Pencil } from "../icons";
import { invalidateMailListQueries } from "../../lib/mailQueries";
import { CalendarSettingsPanel } from "../calendar/CalendarSettings";
import { useTranslation } from "react-i18next";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { runCategorization } from "../../hooks/useCategories";
import { useAppStore } from "../../stores/appStore";
import { useShallow } from "zustand/react/shallow";
import { useAccounts } from "../../hooks/useAccounts";
import { useRemoveAccount } from "../../hooks/useRemoveAccount";
import { useScroller } from "../../hooks/useScroller";
import { updateAccountSignature, updateAccountSyncInterval, updateAccountSettings, storeAccountPassword, syncAccount, getAppSettings, updateAppSettings, registerMailtoHandler, unregisterMailtoHandler, isMailtoHandler, credentialStorageStatus } from "../../lib/tauri";
import { changeLanguage, getLanguagePreference, type AppLanguage } from "../../lib/i18n";
import { AccountSignatureSection } from "./AccountSignatureSection";
import { BackupRestore } from "./BackupRestore";
import { MailExportSection } from "./MailExportSection";
import { RulesPanel } from "./RulesPanel";
import { AiSettings } from "./AiSettings";
import { SortingSettings } from "./SortingSettings";
import { PrivacySettings } from "./PrivacySettings";
import { LicenseSettings } from "./LicenseSettings";
import { SignaturesPanel } from "./SignaturesPanel";
import { TemplatesPanel } from "./TemplatesPanel";
import { UpdatePanel } from "./UpdatePanel";
import { VacationSection } from "./VacationSection";
import { Switch } from "../ui/Switch";
import { SettingsGroup, SettingsBlock, SettingsRow } from "./SettingsGroup";
import { SeasonsSettings } from "./SeasonsSettings";
import { getVersion } from "@tauri-apps/api/app";
import { Button, IconButton } from "../ui/Button";
import { TabButton } from "../ui/TabButton";
import { SegmentedControl } from "../ui/SegmentedControl";
import { useDialog } from "../ui/DialogProvider";
import { isMacOS } from "../../lib/platform";
import type { Account, IncomingSecurity, IncomingSettings, SmtpSecurity } from "../../types";
import { accountSetupError, defaultPop3Port, pop3RuleChangeHints, clampDeleteDays, ruleFromAccount, ruleToSettings, switchPop3Port, type Pop3Rule } from "../../lib/pop3";
import { Pop3DeleteRule } from "../accounts/Pop3DeleteRule";

type ThemeMode = "light" | "dark" | "system";
type SettingsView = "main" | "account";
type SettingsTab = "general" | "privacy" | "accounts" | "signatures" | "calendar" | "rules" | "sorting" | "templates" | "backup" | "ai" | "license" | "update" | "info";

const SETTINGS_TABS: { id: SettingsTab; labelKey: string; icon: typeof Settings2 }[] = [
  { id: "general", labelKey: "settings.tabs.general", icon: Settings2 },
  { id: "privacy", labelKey: "settings.tabs.privacy", icon: Shield },
  { id: "accounts", labelKey: "settings.tabs.accounts", icon: Users },
  { id: "signatures", labelKey: "settings.tabs.signatures", icon: Pencil },
  { id: "calendar", labelKey: "settings.tabs.calendar", icon: CalendarDays },
  { id: "rules", labelKey: "settings.tabs.rules", icon: Filter },
  { id: "sorting", labelKey: "settings.tabs.sorting", icon: Tags },
  { id: "templates", labelKey: "settings.tabs.templates", icon: FileType },
  { id: "backup", labelKey: "settings.tabs.backup", icon: Database },
  { id: "ai", labelKey: "settings.tabs.ai", icon: Sparkles },
  { id: "license", labelKey: "settings.tabs.license", icon: Key },
  { id: "update", labelKey: "settings.tabs.update", icon: Download },
  { id: "info", labelKey: "settings.tabs.info", icon: Info },
];

const THEME_OPTIONS: { mode: ThemeMode; labelKey: string; icon: typeof Sun }[] = [
  { mode: "light", labelKey: "settings.appearance.light", icon: Sun },
  { mode: "dark", labelKey: "settings.appearance.dark", icon: Moon },
  { mode: "system", labelKey: "settings.appearance.system", icon: Monitor },
];

const SYNC_INTERVAL_OPTIONS = [
  { value: 0, labelKey: "settings.account.syncManual" },
  { value: 1, labelKey: "settings.account.syncEveryMinute" },
  { value: 5, labelKey: "settings.account.syncEvery5Min" },
  { value: 15, labelKey: "settings.account.syncEvery15Min" },
  { value: 30, labelKey: "settings.account.syncEvery30Min" },
  { value: 60, labelKey: "settings.account.syncEveryHour" },
];

const LANGUAGE_OPTIONS: { value: AppLanguage; labelKey: string }[] = [
  { value: "system", labelKey: "settings.language.system" },
  { value: "en", labelKey: "settings.language.en" },
  { value: "de", labelKey: "settings.language.de" },
  { value: "es", labelKey: "settings.language.es" },
  { value: "fr", labelKey: "settings.language.fr" },
  { value: "pt", labelKey: "settings.language.pt" },
  { value: "zh", labelKey: "settings.language.zh" },
  { value: "ru", labelKey: "settings.language.ru" },
];

import type { DensityMode, ThreadViewMode } from "../../types";
import { MAIL_TEXT_SIZES, normalizeMailTextSize } from "../../lib/mailTextSize";
import { ACCENT_OPTIONS, DEFAULT_ACCENT_HEX } from "../../lib/accents";
import { COMPOSE_FONTS, COMPOSE_FONT_SIZES, composeTypography, type ComposeFontId } from "../../lib/outgoingHtml";

const DENSITY_OPTIONS: { id: DensityMode; labelKey: string }[] = [
  { id: "compact", labelKey: "settings.density.compact" },
  { id: "comfortable", labelKey: "settings.density.comfortable" },
  { id: "spacious", labelKey: "settings.density.spacious" },
];

const THREAD_VIEW_OPTIONS: { id: ThreadViewMode; labelKey: string }[] = [
  { id: "classic", labelKey: "settings.threadView.classic" },
  { id: "chat", labelKey: "settings.threadView.chat" },
];

const UNDO_SEND_OPTIONS = [
  { value: 0, labelKey: "settings.undoSendOff" },
  { value: 3, label: "3s" },
  { value: 5, label: "5s" },
  { value: 10, label: "10s" },
  { value: 15, label: "15s" },
  { value: 30, label: "30s" },
];

const ACCOUNT_COLORS = [
  "#3b82f6", // blue
  "#8b5cf6", // purple
  "#ec4899", // pink
  "#ef4444", // red
  "#f97316", // orange
  "#eab308", // yellow
  "#22c55e", // green
  "#14b8a6", // teal
  "#06b6d4", // cyan
  "#6b7280", // gray
];

export function AccountSettings({
  account,
  onBack,
  onEditSignature,
  dirtyRef,
}: {
  account: Account;
  onBack: () => void;
  onEditSignature: (signatureId: string) => void;
  dirtyRef: React.MutableRefObject<boolean>;
}) {
  const { t } = useTranslation();
  const { host: scrollHostRef, viewport: scrollRef } = useScroller<HTMLDivElement>();
  const addToast = useAppStore((s) => s.addToast);
  const queryClient = useQueryClient();
  const dialog = useDialog();
  const isPop3 = account.incoming_protocol === "pop3";
  const { data: storageStatus } = useQuery({
    queryKey: ["credential-storage-status"],
    queryFn: credentialStorageStatus,
    staleTime: Infinity,
  });

  const [displayName, setDisplayName] = useState(account.display_name);
  const [color, setColor] = useState(account.color);
  const [imapHost, setImapHost] = useState(account.imap_host);
  const [imapPort, setImapPort] = useState(account.imap_port);
  const [smtpHost, setSmtpHost] = useState(account.smtp_host);
  const [smtpPort, setSmtpPort] = useState(account.smtp_port);
  const [smtpSecurity, setSmtpSecurity] = useState<SmtpSecurity>(account.smtp_security);
  const [loadExternalImages, setLoadExternalImages] = useState(account.load_external_images || "always");
  const [incomingSecurity, setIncomingSecurity] = useState<IncomingSecurity>(account.incoming_security);
  const [rule, setRule] = useState<Pop3Rule>(() => ruleFromAccount(account));

  const [signatureId, setSignatureId] = useState(account.signature_id);
  const [signatureOnCompose, setSignatureOnCompose] = useState(account.signature_on_compose);
  const [signatureOnReply, setSignatureOnReply] = useState(account.signature_on_reply);
  const [syncInterval, setSyncInterval] = useState(account.sync_interval_minutes);

  const [password, setPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);

  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useState(false);

  // The account prop is not refreshed after a save.
  const [stored, setStored] = useState(() => ({
    host: account.imap_host,
    port: account.imap_port,
    rule: ruleFromAccount(account),
  }));

  // Snapshot of the editable fields at mount — dirty = current differs from
  // snapshot (password counts as dirty when non-empty). No per-handler flags.
  const snapshot = useRef(JSON.stringify({
    displayName: account.display_name,
    color: account.color,
    imapHost: account.imap_host,
    imapPort: account.imap_port,
    smtpHost: account.smtp_host,
    smtpPort: account.smtp_port,
    smtpSecurity: account.smtp_security,
    incomingSecurity: account.incoming_security,
    rule: ruleFromAccount(account),
    loadExternalImages: account.load_external_images || "always",
    signatureId: account.signature_id,
    signatureOnCompose: account.signature_on_compose,
    signatureOnReply: account.signature_on_reply,
    syncInterval: account.sync_interval_minutes,
  }));

  const isDirty = password.trim() !== "" || JSON.stringify({
    displayName, color, imapHost, imapPort, smtpHost, smtpPort, smtpSecurity,
    incomingSecurity, rule, loadExternalImages, signatureId, signatureOnCompose,
    signatureOnReply, syncInterval,
  }) !== snapshot.current;

  // Expose dirty state to the parent panel's close guard without re-renders.
  dirtyRef.current = isDirty;
  useEffect(() => () => { dirtyRef.current = false; }, [dirtyRef]);

  async function leaveConfirmed() {
    if (!isDirty) return true;
    return dialog.danger({
      title: t("settings.discardTitle"),
      message: t("settings.discardMessage"),
      confirmLabel: t("common.discard"),
      cancelLabel: t("common.cancel"),
    });
  }

  async function requestBack() {
    if (await leaveConfirmed()) onBack();
  }

  async function requestEditSignature(id: string) {
    if (await leaveConfirmed()) onEditSignature(id);
  }

  const isOAuth = !isPop3 && (account.provider === "google" || account.provider === "microsoft");
  const serverChanged =
    imapHost.trim().toLowerCase() !== stored.host.trim().toLowerCase() || imapPort !== stored.port;

  async function handleSave() {
    setSaving(true);
    setSaved(false);
    try {
      const incoming: [Partial<IncomingSettings>?] = isPop3
        ? [{ incoming_security: incomingSecurity, ...ruleToSettings(rule, stored.rule.days) }]
        : [];
      await updateAccountSettings(
        account.id,
        displayName,
        color,
        imapHost,
        imapPort,
        smtpHost,
        smtpPort,
        smtpSecurity,
        loadExternalImages,
        ...incoming
      );
      // The delete warnings read the store, so it must learn the saved switch even if a later step fails.
      const { accounts, setAccounts } = useAppStore.getState();
      setAccounts(accounts.map((a) => (a.id === account.id ? { ...a, ...incoming[0] } : a)));
      queryClient.invalidateQueries({ queryKey: ["accounts"] });
      const savedRule = { ...rule, days: clampDeleteDays(rule.days, stored.rule.days) };
      setStored({ host: imapHost, port: imapPort, rule: savedRule });
      setRule(savedRule);
      if (password.trim()) {
        await storeAccountPassword(account.id, password);
        setPassword("");
        // Without a sync the account keeps its error marker until the next interval.
        useAppStore.getState().revealSyncLine();
        syncAccount(account.id).catch(console.error);
      }
      await updateAccountSignature(account.id, signatureId, signatureOnCompose, signatureOnReply);
      await updateAccountSyncInterval(account.id, syncInterval);
      queryClient.invalidateQueries({ queryKey: ["accounts"] });
      setSaved(true);
      snapshot.current = JSON.stringify({
        displayName, color, imapHost, imapPort, smtpHost, smtpPort, smtpSecurity,
        incomingSecurity, rule: savedRule, loadExternalImages, signatureId, signatureOnCompose,
        signatureOnReply, syncInterval,
      });
      setTimeout(() => setSaved(false), 2000);
    } catch (err) {
      const raw = err instanceof Error ? err.message : String(err);
      addToast("error", t("settings.account.saveFailed"), accountSetupError(t, raw, account.incoming_protocol, []));
    } finally {
      setSaving(false);
    }
  }

  function handleSyncIntervalChange(value: number) {
    setSyncInterval(value);
    setSaved(false);
  }

  return (
    <>
      <div className="flex items-center gap-3 p-4 border-b border-border">
        <IconButton
          icon={<ArrowLeft />}
          aria-label={t("common.back")}
          onClick={requestBack}
        />
        <div className="flex-1 min-w-0">
          <h2 className="text-lg font-semibold text-text truncate">
            {displayName}
          </h2>
          <p className="text-xs text-text-tertiary truncate">{account.email}</p>
        </div>
        <Button
          variant={saved ? "success" : "primary"}
          size="sm"
          icon={<Save />}
          loading={saving}
          onClick={handleSave}
        >
          {saved ? t("common.saved") : t("common.saveAll")}
        </Button>
      </div>

      <div ref={scrollHostRef} className="flex flex-1 min-h-0">
        <div ref={scrollRef} className="overflow-y-auto flex-1 settings-canvas">
          <div className="p-4 space-y-5">
            {isPop3 && (
              <SettingsGroup title={t("pop3.ruleTitle")} icon={<Mail className="w-4 h-4" />}>
                <SettingsBlock>
                  <Pop3DeleteRule
                    hideTitle
                    rule={rule}
                    fallbackDays={stored.rule.days}
                    onChange={(r) => { setRule(r); setSaved(false); }}
                  />
                  {pop3RuleChangeHints(stored.rule, rule).map((key) => (
                    <p key={key} className="mt-2 p-2 rounded-lg bg-yellow-500/10 text-xs text-warning-fg">{t(key)}</p>
                  ))}
                </SettingsBlock>
              </SettingsGroup>
            )}

            <SettingsGroup title={t("settings.account.displayName")}>
              <SettingsBlock description={t("settings.account.displayNameDesc")}>
                <input
                  type="text"
                  value={displayName}
                  onChange={(e) => { setDisplayName(e.target.value); setSaved(false); }}
                  className="w-full px-3 py-2 rounded-control inset-shadow-field border border-border bg-bg-secondary text-text text-sm focus:border-accent"
                />
              </SettingsBlock>
            </SettingsGroup>

            <SettingsGroup title={t("settings.account.accountColor")} icon={<Palette className="w-4 h-4" />}>
              <SettingsBlock description={t("settings.account.accountColorDesc")}>
                <div className="flex gap-2 flex-wrap">
                  {ACCOUNT_COLORS.map((c) => (
                    <button
                      key={c}
                      onClick={() => { setColor(c); setSaved(false); }}
                      className={`w-8 h-8 rounded-full transition-all ${
                        color === c ? "ring-2 ring-offset-2 ring-accent scale-110" : "hover:scale-105"
                      }`}
                      style={{ backgroundColor: c }}
                      title={c}
                    />
                  ))}
                </div>
              </SettingsBlock>
            </SettingsGroup>

            <SettingsGroup title={t("settings.account.autoSync")} icon={<RefreshCw className="w-4 h-4" />}>
              <SettingsBlock description={t("settings.account.autoSyncDesc")}>
                <div className="grid grid-cols-3 gap-2">
                  {SYNC_INTERVAL_OPTIONS.map((option) => (
                    <button
                      key={option.value}
                      type="button"
                      aria-pressed={syncInterval === option.value}
                      onClick={() => handleSyncIntervalChange(option.value)}
                      className="option-tile px-3 py-2 rounded-control text-xs"
                    >
                      {t(option.labelKey)}
                    </button>
                  ))}
                </div>
                {syncInterval === 1 && (
                  <p className="mt-2 text-xs text-warning">
                    {t("settings.account.syncWarning1Min")}
                  </p>
                )}
              </SettingsBlock>
            </SettingsGroup>

            {!isPop3 && !isOAuth && account.auth_type === "password" && (
              <VacationSection accountId={account.id} />
            )}

            <SettingsGroup title={t("settings.account.loadExternalImages")} icon={<Image className="w-4 h-4" />}>
              <SettingsBlock description={t("settings.account.loadExternalImagesDesc")}>
                <SegmentedControl
                  aria-label={t("settings.account.loadExternalImages")}
                  value={loadExternalImages}
                  onChange={(v) => { setLoadExternalImages(v); setSaved(false); }}
                  options={[
                    { value: "always", label: t("settings.account.loadImagesAlways") },
                    { value: "never", label: t("settings.account.loadImagesNever") },
                  ]}
                />
              </SettingsBlock>
            </SettingsGroup>

            {!isOAuth && (
              <SettingsGroup title={t("settings.account.password")} icon={<Lock className="w-4 h-4" />}>
                <SettingsBlock description={t("settings.account.passwordDesc")}>
                  <div className="relative">
                    <input
                      type={showPassword ? "text" : "password"}
                      value={password}
                      onChange={(e) => { setPassword(e.target.value); setSaved(false); }}
                      placeholder={t("settings.account.passwordPlaceholder")}
                      className="w-full px-3 py-2 pr-10 rounded-control inset-shadow-field border border-border bg-bg-secondary text-text text-sm font-mono focus:border-accent"
                    />
                    <button
                      type="button"
                      onClick={() => setShowPassword(!showPassword)}
                      className="absolute right-2 top-1/2 -translate-y-1/2 text-text-tertiary hover:text-text"
                    >
                      {showPassword ? <EyeOff className="w-4 h-4" /> : <Eye className="w-4 h-4" />}
                    </button>
                  </div>
                </SettingsBlock>
              </SettingsGroup>
            )}

            {isOAuth && (
              <SettingsGroup title={t("settings.account.password")} icon={<Lock className="w-4 h-4" />}>
                <SettingsBlock>
                  <div className="flex items-start gap-2">
                    <Info className="w-4 h-4 text-accent shrink-0 mt-0.5" />
                    <p className="text-xs text-text-secondary">
                      {t("settings.account.oauthHint")}
                    </p>
                  </div>
                </SettingsBlock>
              </SettingsGroup>
            )}

            {storageStatus === "unprotected" && (
              <div className="flex items-start gap-2 px-1" role="note">
                <Shield className="w-4 h-4 text-accent shrink-0 mt-0.5" />
                <p className="text-xs text-text-secondary">{t("settings.account.storageUnprotected")}</p>
              </div>
            )}

            <SettingsGroup title={t("settings.account.serverSettings")} icon={<Server className="w-4 h-4" />}>
              <SettingsBlock description={t(isPop3 ? "pop3.serverSettingsDesc" : "settings.account.serverSettingsDesc")}>
                <div className="space-y-3">
                  <div className="grid grid-cols-[1fr,80px] gap-2">
                    <div>
                      <label className="text-xs text-text-tertiary mb-1 block">{t(isPop3 ? "pop3.host" : "settings.account.imapServer")}</label>
                      <input
                        type="text"
                        value={imapHost}
                        onChange={(e) => { setImapHost(e.target.value); setSaved(false); }}
                        className="w-full px-3 py-2 rounded-control inset-shadow-field border border-border bg-bg-secondary text-text text-sm font-mono focus:border-accent"
                      />
                    </div>
                    <div>
                      <label className="text-xs text-text-tertiary mb-1 block">{t("settings.account.port")}</label>
                      <input
                        type="number"
                        value={imapPort}
                        onChange={(e) => { setImapPort(parseInt(e.target.value) || (isPop3 ? defaultPop3Port(incomingSecurity) : 993)); setSaved(false); }}
                        className="w-full px-3 py-2 rounded-control inset-shadow-field border border-border bg-bg-secondary text-text text-sm font-mono focus:border-accent"
                      />
                    </div>
                  </div>
                  {isPop3 && (
                    <div>
                      <label className="text-xs text-text-tertiary mb-1 block">{t("pop3.security")}</label>
                      <SegmentedControl
                        aria-label={t("pop3.security")}
                        value={incomingSecurity}
                        onChange={(v) => {
                          setIncomingSecurity(v);
                          setImapPort(switchPop3Port(imapPort, v));
                          setSaved(false);
                        }}
                        options={[
                          { value: "ssl", label: "SSL/TLS (Port 995)" },
                          { value: "starttls", label: "STARTTLS (Port 110)" },
                        ]}
                      />
                      {serverChanged && (
                        <p className="mt-2 p-2 rounded-lg bg-yellow-500/10 text-xs text-warning-fg">{t("pop3.serverChangeHint")}</p>
                      )}
                    </div>
                  )}
                  <div className="grid grid-cols-[1fr,80px] gap-2">
                    <div>
                      <label className="text-xs text-text-tertiary mb-1 block">{t("settings.account.smtpServer")}</label>
                      <input
                        type="text"
                        value={smtpHost}
                        onChange={(e) => { setSmtpHost(e.target.value); setSaved(false); }}
                        className="w-full px-3 py-2 rounded-control inset-shadow-field border border-border bg-bg-secondary text-text text-sm font-mono focus:border-accent"
                      />
                    </div>
                    <div>
                      <label className="text-xs text-text-tertiary mb-1 block">{t("settings.account.port")}</label>
                      <input
                        type="number"
                        value={smtpPort}
                        onChange={(e) => { setSmtpPort(parseInt(e.target.value) || 587); setSaved(false); }}
                        className="w-full px-3 py-2 rounded-control inset-shadow-field border border-border bg-bg-secondary text-text text-sm font-mono focus:border-accent"
                      />
                    </div>
                  </div>
                  <div>
                    <label className="text-xs text-text-tertiary mb-1 block">{t("settings.account.smtpSecurity")}</label>
                    <SegmentedControl
                      aria-label={t("settings.account.smtpSecurity")}
                      value={smtpSecurity}
                      onChange={(v) => {
                        setSmtpSecurity(v);
                        if (v === "ssl" && smtpPort === 587) setSmtpPort(465);
                        if (v === "starttls" && smtpPort === 465) setSmtpPort(587);
                        setSaved(false);
                      }}
                      options={[
                        { value: "ssl", label: "SSL/TLS (Port 465)" },
                        { value: "starttls", label: "STARTTLS (Port 587)" },
                      ]}
                    />
                  </div>
                  <div className="p-2 rounded bg-bg-secondary">
                    <span className="text-xs text-text-tertiary">{t("settings.account.provider")}: </span>
                    <span className="text-xs text-text capitalize">{account.provider}</span>
                    {isPop3 && (
                      <p className="text-xs text-text-tertiary">
                        {t("pop3.protocol")}: <span className="text-text">POP3</span>
                      </p>
                    )}
                  </div>
                </div>
              </SettingsBlock>
            </SettingsGroup>

            <SettingsGroup title={t("settings.account.signature")}>
              <AccountSignatureSection
                accountId={account.id}
                signatureId={signatureId}
                onSignatureChange={(id) => { setSignatureId(id); setSaved(false); }}
                onCompose={signatureOnCompose}
                onReply={signatureOnReply}
                onComposeChange={(v) => { setSignatureOnCompose(v); setSaved(false); }}
                onReplyChange={(v) => { setSignatureOnReply(v); setSaved(false); }}
                onEdit={requestEditSignature}
              />
            </SettingsGroup>
          </div>
        </div>
      </div>
    </>
  );
}

function InfoPanel() {
  const { t } = useTranslation();
  const { data: version = "" } = useQuery({
    queryKey: ["app-version"],
    queryFn: getVersion,
    staleTime: Infinity,
  });

  return (
    <SettingsGroup title={t("settings.info.title")}>
      <SettingsBlock description={t("settings.info.description")} />
      <SettingsRow as="div" title={t("settings.info.version")} control={<span className="text-sm font-mono text-text-secondary">{version}</span>} />
      <SettingsRow as="div" title={t("settings.info.appName")} control={<span className="text-sm text-text-secondary">Prudii Mail</span>} />
      <SettingsRow
        as="div"
        title={t("settings.info.website")}
        control={
          <a
            href="https://prudii.com"
            target="_blank"
            rel="noopener noreferrer"
            className="text-sm text-accent hover:underline"
          >
            prudii.com
          </a>
        }
      />
    </SettingsGroup>
  );
}

export function SettingsPanel() {
  const { t } = useTranslation();
  const { host: scrollHostRef, viewport: scrollRef } = useScroller<HTMLDivElement>();
  const trapRef = useFocusTrap<HTMLDivElement>(true);
  const modalExit = useModalExit();
  const queryClient = useQueryClient();
  // useShallow-scoped: an unselected useAppStore() re-renders the whole
  // settings panel on every store write (sync ticks, toasts, selection).
  const { setShowSettings, setShowAccountWizard, themeMode, chooseThemeMode, settingsAccountId, settingsTargetTab, appSettings, setAppSettings, systemAccentHex } = useAppStore(
    useShallow((s) => ({
      setShowSettings: s.setShowSettings,
      setShowAccountWizard: s.setShowAccountWizard,
      themeMode: s.themeMode,
      chooseThemeMode: s.chooseThemeMode,
      settingsAccountId: s.settingsAccountId,
      settingsTargetTab: s.settingsTargetTab,
      appSettings: s.appSettings,
      setAppSettings: s.setAppSettings,
      systemAccentHex: s.systemAccentHex,
    }))
  );
  const addToast = useAppStore((s) => s.addToast);
  const { data: accounts, refetch: refetchAccounts } = useAccounts();
  const removeAccount = useRemoveAccount();
  const dialog = useDialog();
  const [view, setView] = useState<SettingsView>("main");
  const [activeTab, setActiveTabState] = useState<SettingsTab>(() => {
    const last = useAppStore.getState().settingsLastTab;
    return (SETTINGS_TABS.some((tab) => tab.id === last) ? last : "general") as SettingsTab;
  });

  function confirmDiscard() {
    return dialog.danger({
      title: t("settings.discardTitle"),
      message: t("settings.discardMessage"),
      confirmLabel: t("common.discard"),
      cancelLabel: t("common.cancel"),
    });
  }

  async function setActiveTab(tab: SettingsTab) {
    // The signature draft lives in its panel and would vanish with the tab.
    if (activeTab === "signatures" && tab !== "signatures" && signaturesDirty && !(await confirmDiscard())) return;
    if (tab !== "signatures") setSignatureToOpen(null);
    setActiveTabState(tab);
    useAppStore.getState().setSettingsLastTab(tab);
  }

  const [selectedAccount, setSelectedAccount] = useState<Account | null>(null);

  const [localSettings, setLocalSettings] = useState(appSettings);
  const [settingsSaved, setSettingsSaved] = useState(true);
  const [languagePref, setLanguagePref] = useState(getLanguagePreference());
  const [isDefaultMailApp, setIsDefaultMailApp] = useState(false);
  const accountDirtyRef = useRef(false);
  const [signaturesDirty, setSignaturesDirty] = useState(false);
  const [signatureToOpen, setSignatureToOpen] = useState<string | null>(null);
  const signaturesSaveRef = useRef<(() => Promise<boolean>) | null>(null);

  // Reset content scroll when switching tabs — otherwise a short tab can
  // render pre-scrolled after leaving a long one.
  useEffect(() => {
    if (scrollRef.current) scrollRef.current.scrollTop = 0;
  }, [activeTab, view]);

  // Entry point for openAccountSettings (e.g. sidebar account menu): jump
  // straight into that account's view once accounts have loaded.
  useEffect(() => {
    if (!settingsAccountId || !accounts) return;
    const account = accounts.find((a) => a.id === settingsAccountId);
    if (account) {
      setSelectedAccount(account);
      setView("account");
    }
    useAppStore.setState({ settingsAccountId: null });
  }, [settingsAccountId, accounts]);

  // Entry point for callers that need a specific tab (e.g. --export-backup while
  // the app is running): works even when the panel is already open.
  useEffect(() => {
    if (!settingsTargetTab) return;
    if (SETTINGS_TABS.some((tab) => tab.id === settingsTargetTab)) {
      setActiveTab(settingsTargetTab as SettingsTab);
      setView("main");
    }
    useAppStore.setState({ settingsTargetTab: null });
  }, [settingsTargetTab]);

  async function requestClose() {
    const dirty = !settingsSaved || accountDirtyRef.current || signaturesDirty;
    if (dirty && !(await confirmDiscard())) return;
    setShowSettings(false);
  }

  useEffect(() => {
    getAppSettings().then((s) => {
      setLocalSettings(s);
      setAppSettings(s);
      const lang = s.language as AppLanguage;
      setLanguagePref(lang);
      changeLanguage(lang);
    }).catch(console.error);
    isMailtoHandler().then(setIsDefaultMailApp).catch(() => {});
  }, []);

  // Esc closes the panel (guarded). No dependency array on purpose: the
  // listener re-binds every render so its closure always sees the current
  // dialog.isOpen / dirty state. Do not "optimize" with a deps array.
  useEffect(() => {
    function onKeyDown(e: KeyboardEvent) {
      // While the shared confirm dialog is open, Esc belongs to DialogProvider —
      // don't re-enter requestClose (stopPropagation can't stop sibling
      // document-level listeners, so we must bail explicitly).
      if (dialog.isOpen) return;
      if (e.key === "Escape") {
        // Capture + preventDefault: the panel sits above the mail view and the task
        // drawer, which must not close along with it.
        e.preventDefault();
        requestClose();
      }
    }
    document.addEventListener("keydown", onKeyDown, true);
    return () => document.removeEventListener("keydown", onKeyDown, true);
  });

  async function handleSaveAppSettings() {
    try {
      const settingsToSave = { ...localSettings, language: languagePref };
      const sortingTurnedOn = settingsToSave.sorting_enabled && !appSettings.sorting_enabled;
      await updateAppSettings(settingsToSave);
      setAppSettings(settingsToSave);
      if (sortingTurnedOn) runCategorization(queryClient).catch(() => {});
      if (settingsToSave.hide_starred_in_inbox !== appSettings.hide_starred_in_inbox) invalidateMailListQueries(queryClient);
      setSettingsSaved(true);
    } catch (err) {
      addToast("error", t("errors.settingsSave"), err instanceof Error ? err.message : String(err));
    }
  }

  async function handleSaveAll() {
    if (!settingsSaved) await handleSaveAppSettings();
    if (signaturesDirty) await signaturesSaveRef.current?.();
  }

  const composeTypo = composeTypography(localSettings.compose_font, localSettings.compose_font_size);

  function updateLocalSetting<K extends keyof typeof localSettings>(key: K, value: typeof localSettings[K]) {
    setLocalSettings((prev) => ({ ...prev, [key]: value }));
    setSettingsSaved(false);
  }

  function handleLanguageChange(lang: AppLanguage) {
    setLanguagePref(lang);
    changeLanguage(lang);
    setSettingsSaved(false);
  }

  function handleThemeChange(mode: ThemeMode) {
    // The store persists against the committed settings, not the working
    // copy, so pending edits stay discardable; the copy only mirrors the mode.
    chooseThemeMode(mode);
    setLocalSettings((prev) => ({ ...prev, theme_mode: mode }));
  }

  function handleAccountClick(account: Account) {
    setSelectedAccount(account);
    setView("account");
  }

  function handleBack() {
    setView("main");
    setSelectedAccount(null);
    // Refetch accounts to get updated signature
    refetchAccounts();
  }

  function handleEditSignature(signatureId: string) {
    handleBack();
    setSignatureToOpen(signatureId);
    void setActiveTab("signatures");
  }

  return (
    <motion.div
      exit={modalExit.overlay}
      className="fixed inset-0 modal-backdrop flex items-center justify-center z-50"
      onClick={(e) => { if (e.target === e.currentTarget) requestClose(); }}
    >
      <motion.div
        ref={trapRef}
        exit={modalExit.panel}
        role="dialog"
        aria-modal="true"
        aria-label={t("settings.title")}
        className="bg-surface rounded-xl w-full max-w-6xl mx-4 overflow-hidden h-[80vh] flex flex-col shadow-[var(--shadow-lg)] inset-shadow-edge modal-panel-enter"
      >
        {view === "account" && selectedAccount ? (
          <AccountSettings account={selectedAccount} onBack={handleBack} onEditSignature={handleEditSignature} dirtyRef={accountDirtyRef} />
        ) : (
          <>
            <div className="flex items-center justify-between p-4 border-b border-border shrink-0">
              <h2 className="text-lg font-semibold text-text">{t("settings.title")}</h2>
              <div className="flex items-center gap-2">
                {(!settingsSaved || signaturesDirty) && (
                  <Button size="sm" variant="primary" onClick={handleSaveAll}>
                    {t("common.save")}
                  </Button>
                )}
                <IconButton
                  icon={<X />}
                  aria-label={t("common.close")}
                  onClick={requestClose}
                />
              </div>
            </div>

            <div className="border-b border-border shrink-0">
              <div className="px-4 py-2">
                <div role="tablist" className="segmented-track flex-wrap">
                {SETTINGS_TABS.map(({ id, labelKey, icon: Icon }) => (
                  <TabButton
                    key={id}
                    selected={activeTab === id}
                    onClick={() => setActiveTab(id)}
                    className="gap-1.5 whitespace-nowrap"
                  >
                    <Icon className="w-4 h-4" />
                    {t(labelKey)}
                  </TabButton>
                ))}
                </div>
              </div>
            </div>

            <div ref={scrollHostRef} className="flex flex-1 min-h-0">
              <div ref={scrollRef} className="overflow-y-auto flex-1 settings-canvas">
                {/* Keyed on the tab so switching crossfades like the rest of the
                    app instead of hard-cutting. */}
                <motion.div
                  key={activeTab}
                  initial={{ opacity: 0, y: 4 }}
                  animate={{ opacity: 1, y: 0 }}
                  transition={{ duration: 0.15, ease: "easeOut" }}
                  className="p-4 space-y-5"
                >

                {activeTab === "general" && (
                  <>
                    <SettingsGroup title={t("settings.appearance.title")}>
                      <SettingsBlock description={t("settings.appearance.description")}>
                        <div className="flex gap-2">
                          {THEME_OPTIONS.map(({ mode, labelKey, icon: Icon }) => (
                            <button
                              key={mode}
                              onClick={() => handleThemeChange(mode)}
                              type="button"
                              aria-pressed={themeMode === mode}
                              className="option-tile flex-1 flex flex-col items-center gap-2 p-3 rounded-control"
                            >
                              <Icon className="w-5 h-5" />
                              <span className="text-xs">{t(labelKey)}</span>
                            </button>
                          ))}
                        </div>
                      </SettingsBlock>
                      <SettingsRow
                        icon={<PanelLeft className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t(isMacOS ? "settings.appearance.transparentSidebar" : "settings.appearance.ambientSidebar")}
                        description={t(isMacOS ? "settings.appearance.transparentSidebarDesc" : "settings.appearance.ambientSidebarDesc")}
                        control={<Switch checked={localSettings.transparent_sidebar} onChange={(v) => updateLocalSetting("transparent_sidebar", v)} />}
                      />
                      <SettingsRow
                        icon={<Type className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t("settings.appearance.systemFont")}
                        description={t("settings.appearance.systemFontDesc")}
                        control={<Switch checked={localSettings.use_system_font} onChange={(v) => updateLocalSetting("use_system_font", v)} />}
                      />
                    </SettingsGroup>

                    <SeasonsSettings
                      settings={localSettings}
                      onChange={(key, value) => updateLocalSetting(key, value as never)}
                    />

                    <SettingsGroup title={t("settings.language.title")} icon={<Globe className="w-4 h-4" />}>
                      <SettingsBlock description={t("settings.language.description")}>
                        <div className="grid grid-cols-4 gap-2">
                          {LANGUAGE_OPTIONS.map(({ value, labelKey }) => (
                            <button
                              key={value}
                              type="button"
                              aria-pressed={languagePref === value}
                              onClick={() => handleLanguageChange(value)}
                              className="option-tile px-3 py-2 rounded-control text-xs"
                            >
                              {t(labelKey)}
                            </button>
                          ))}
                        </div>
                      </SettingsBlock>
                    </SettingsGroup>

                    <SettingsGroup title={t("settings.appSettings.title")}>
                      <SettingsBlock description={t("settings.appSettings.description")} />
                      <SettingsRow
                        icon={<Power className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t("settings.appSettings.launchOnStartup")}
                        description={t("settings.appSettings.launchOnStartupDesc")}
                        control={<Switch checked={localSettings.launch_on_startup} onChange={(v) => updateLocalSetting("launch_on_startup", v)} />}
                      />

                      <SettingsRow
                        icon={<AppWindow className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t("settings.appSettings.showInTray")}
                        description={t("settings.appSettings.showInTrayDesc")}
                        control={<Switch checked={localSettings.show_in_tray} onChange={(v) => updateLocalSetting("show_in_tray", v)} />}
                      />

                      <SettingsRow
                        icon={<Clock className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t("settings.appSettings.use24hClock")}
                        description={t("settings.appSettings.use24hClockDesc")}
                        control={<Switch checked={localSettings.use_24h_clock} onChange={(v) => updateLocalSetting("use_24h_clock", v)} />}
                      />

                      <SettingsRow
                        icon={<FolderOpen className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t("settings.appSettings.showAllUnreadCounts")}
                        description={t("settings.appSettings.showAllUnreadCountsDesc")}
                        control={<Switch checked={localSettings.show_all_unread_counts} onChange={(v) => updateLocalSetting("show_all_unread_counts", v)} />}
                      />

                      <SettingsRow
                        icon={<Trash2 className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t("settings.appSettings.showCleanupCounts")}
                        description={t("settings.appSettings.showCleanupCountsDesc")}
                        control={<Switch checked={localSettings.show_cleanup_counts} onChange={(v) => updateLocalSetting("show_cleanup_counts", v)} />}
                      />

                      <SettingsRow
                        icon={<Star className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t("settings.appSettings.showStarredCount")}
                        description={t("settings.appSettings.showStarredCountDesc")}
                        control={<Switch checked={localSettings.show_starred_count} onChange={(v) => updateLocalSetting("show_starred_count", v)} />}
                      />

                      <SettingsRow
                        icon={<Star className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t("settings.appSettings.hideStarredInInbox")}
                        description={t("settings.appSettings.hideStarredInInboxDesc")}
                        control={<Switch checked={localSettings.hide_starred_in_inbox} onChange={(v) => updateLocalSetting("hide_starred_in_inbox", v)} />}
                      />

                      <SettingsRow
                        icon={<AppWindow className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t("settings.appSettings.composeDocked")}
                        description={t("settings.appSettings.composeDockedDesc")}
                        control={<Switch checked={localSettings.compose_docked} onChange={(v) => updateLocalSetting("compose_docked", v)} />}
                      />

                      <SettingsRow
                        icon={<Bell className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t("settings.appSettings.notifications")}
                        description={t("settings.appSettings.notificationsDesc")}
                        control={<Switch checked={localSettings.notifications_enabled} onChange={(v) => updateLocalSetting("notifications_enabled", v)} />}
                      />

                      <SettingsRow
                        icon={<Volume2 className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t("settings.appSettings.notificationSound")}
                        description={t("settings.appSettings.notificationSoundDesc")}
                        control={<Switch checked={localSettings.notification_sound} onChange={(v) => updateLocalSetting("notification_sound", v)} />}
                      />

                      <SettingsRow
                        icon={<Mail className="w-4 h-4 text-text-tertiary shrink-0" />}
                        title={t("settings.appSettings.defaultMailApp")}
                        description={t("settings.appSettings.defaultMailAppDesc")}
                        control={
                          <Switch
                            checked={isDefaultMailApp}
                            onChange={async (wantChecked) => {
                              try {
                                if (wantChecked) {
                                  await registerMailtoHandler();
                                } else {
                                  await unregisterMailtoHandler();
                                }
                                setIsDefaultMailApp(wantChecked);
                              } catch (err) {
                                addToast("error", t("settings.mailtoFailed"), err instanceof Error ? err.message : String(err));
                                // Re-read actual OS state so the switch reflects reality.
                                isMailtoHandler().then(setIsDefaultMailApp).catch(() => {});
                              }
                            }}
                          />
                        }
                      />
                    </SettingsGroup>

                    <SettingsGroup title={t("settings.undoSendDelay")} icon={<Send className="w-4 h-4" />}>
                      <SettingsBlock description={t("settings.undoSendDelayDesc")}>
                        <div className="grid grid-cols-6 gap-2">
                          {UNDO_SEND_OPTIONS.map((option) => (
                            <button
                              key={option.value}
                              type="button"
                              aria-pressed={localSettings.undo_send_delay === option.value}
                              onClick={() => updateLocalSetting("undo_send_delay", option.value)}
                              className="option-tile px-3 py-2 rounded-control text-xs"
                            >
                              {"labelKey" in option ? t(option.labelKey as string) : option.label}
                            </button>
                          ))}
                        </div>
                      </SettingsBlock>
                    </SettingsGroup>

                    <SettingsGroup title={t("settings.composeFont.title")} icon={<Type className="w-4 h-4" />}>
                      <SettingsBlock description={t("settings.composeFont.description")}>
                        <div className="flex gap-2 flex-wrap">
                          {(Object.keys(COMPOSE_FONTS) as ComposeFontId[]).map((id) => (
                            <button
                              key={id}
                              type="button"
                              aria-pressed={composeTypo.fontStack === COMPOSE_FONTS[id].stack}
                              onClick={() => updateLocalSetting("compose_font", id)}
                              style={{ fontFamily: COMPOSE_FONTS[id].stack }}
                              className="option-tile px-3 py-2 rounded-control text-sm"
                            >
                              {id === "prudii" ? t("settings.composeFont.default") : COMPOSE_FONTS[id].label}
                            </button>
                          ))}
                        </div>
                        <div className="flex gap-2 mt-3">
                          {COMPOSE_FONT_SIZES.map((size) => (
                            <button
                              key={size}
                              type="button"
                              aria-pressed={composeTypo.fontSizePt === size}
                              onClick={() => updateLocalSetting("compose_font_size", size)}
                              className="option-tile flex-1 px-3 py-2 rounded-control text-xs"
                            >
                              {size} pt
                            </button>
                          ))}
                        </div>
                        <p
                          className="mt-3 p-3 rounded-lg border border-border bg-bg-secondary text-text"
                          style={{ fontFamily: composeTypo.fontStack, fontSize: `${composeTypo.fontSizePt}pt`, lineHeight: 1.5 }}
                        >
                          {t("settings.composeFont.sample")}
                        </p>
                      </SettingsBlock>
                    </SettingsGroup>

                    <SettingsGroup title={t("settings.accentColor.title")} icon={<Palette className="w-4 h-4" />}>
                      <SettingsBlock description={t("settings.accentColor.description")}>
                        <div className="flex gap-2 flex-wrap">
                          {ACCENT_OPTIONS.map(({ id, hex, labelKey }) => {
                            const swatchColor = id === "system" ? systemAccentHex ?? DEFAULT_ACCENT_HEX : hex ?? DEFAULT_ACCENT_HEX;
                            return (
                              <button
                                key={id}
                                onClick={() => updateLocalSetting("accent_color", id)}
                                className="relative w-8 h-8 rounded-full transition-all hover:scale-110"
                                style={{
                                  backgroundColor: swatchColor,
                                  outline: localSettings.accent_color === id ? `2px solid ${swatchColor}` : "none",
                                  outlineOffset: "3px",
                                }}
                                title={t(labelKey)}
                              >
                                {id === "system" && (
                                  <Monitor className="w-3.5 h-3.5 text-white absolute inset-0 m-auto" strokeWidth={2.5} />
                                )}
                              </button>
                            );
                          })}
                        </div>
                      </SettingsBlock>
                    </SettingsGroup>

                    <SettingsGroup title={t("settings.density.title")}>
                      <SettingsBlock description={t("settings.density.description")}>
                        <SegmentedControl
                          aria-label={t("settings.density.title")}
                          value={localSettings.density}
                          onChange={(id) => updateLocalSetting("density", id)}
                          options={DENSITY_OPTIONS.map(({ id, labelKey }) => ({ value: id, label: t(labelKey) }))}
                        />
                      </SettingsBlock>
                    </SettingsGroup>

                    <SettingsGroup title={t("settings.mailTextSize.title")}>
                      <SettingsBlock description={t("settings.mailTextSize.description")}>
                        <SegmentedControl
                          aria-label={t("settings.mailTextSize.title")}
                          value={String(normalizeMailTextSize(localSettings.mail_text_size))}
                          onChange={(id) => updateLocalSetting("mail_text_size", normalizeMailTextSize(Number(id)))}
                          options={MAIL_TEXT_SIZES.map((size) => ({ value: String(size), label: `${size}%` }))}
                        />
                      </SettingsBlock>
                    </SettingsGroup>

                    <SettingsGroup title={t("settings.threadView.title")}>
                      <SettingsBlock description={t("settings.threadView.description")}>
                        <SegmentedControl
                          aria-label={t("settings.threadView.title")}
                          value={localSettings.thread_view}
                          onChange={(id) => updateLocalSetting("thread_view", id)}
                          options={THREAD_VIEW_OPTIONS.map(({ id, labelKey }) => ({ value: id, label: t(labelKey) }))}
                        />
                      </SettingsBlock>
                    </SettingsGroup>
                  </>
                )}

                {activeTab === "privacy" && (
                  <PrivacySettings
                    localSettings={localSettings}
                    updateLocalSetting={updateLocalSetting}
                  />
                )}

                {activeTab === "accounts" && (
                  <SettingsGroup
                    title={t("settings.accounts.title")}
                    action={
                      <Button
                        variant="secondary"
                        size="sm"
                        icon={<Plus className="w-3.5 h-3.5" />}
                        onClick={async () => {
                          // Guarded: pending edits must not be lost silently.
                          await requestClose();
                          // Only open the wizard if the panel actually closed.
                          if (!useAppStore.getState().showSettings) {
                            setShowAccountWizard(true);
                          }
                        }}
                      >
                        {t("sidebar.addAccount")}
                      </Button>
                    }
                  >
                    <SettingsBlock description={t("settings.accounts.description")} />
                    {accounts && accounts.length > 0 ? (
                      accounts.map((account) => (
                        <SettingsRow
                          key={account.id}
                          as="div"
                          icon={
                            <span
                              className="w-3 h-3 rounded-full shrink-0"
                              style={{ backgroundColor: account.color }}
                            />
                          }
                          title={<span className="block truncate">{account.display_name}</span>}
                          titleId={`account-row-${account.id}`}
                          description={<span className="block truncate">{account.email}</span>}
                          onClick={() => handleAccountClick(account)}
                          control={
                            <div className="flex items-center gap-1 shrink-0">
                              <IconButton
                                icon={<Trash2 />}
                                aria-label={t("settings.accounts.removeAccount")}
                                className="hover:text-danger"
                                onClick={(e) => {
                                  e.stopPropagation();
                                  void removeAccount(account.id);
                                }}
                              />
                              <ChevronRight className="w-4 h-4 text-text-tertiary" />
                            </div>
                          }
                        />
                      ))
                    ) : (
                      <SettingsBlock>
                        <p className="text-sm text-text-tertiary">{t("settings.accounts.noAccounts")}</p>
                      </SettingsBlock>
                    )}
                  </SettingsGroup>
                )}

                {activeTab === "signatures" && (
                  <SignaturesPanel initialSignatureId={signatureToOpen} onDirtyChange={setSignaturesDirty} saveRef={signaturesSaveRef} />
                )}

                {activeTab === "calendar" && <CalendarSettingsPanel />}

                {activeTab === "rules" && <RulesPanel />}

                {activeTab === "sorting" && (
                  <SortingSettings
                    localSettings={localSettings}
                    updateLocalSetting={updateLocalSetting}
                  />
                )}

                {activeTab === "templates" && <TemplatesPanel />}

                {activeTab === "backup" && (
                  <>
                    <BackupRestore />
                    <MailExportSection />
                  </>
                )}

                {activeTab === "ai" && (
                  <AiSettings
                    localSettings={localSettings}
                    updateLocalSetting={updateLocalSetting}
                  />
                )}

                {activeTab === "license" && (
                  <LicenseSettings />
                )}

                {activeTab === "update" && (
                  <UpdatePanel />
                )}

                {activeTab === "info" && (
                  <InfoPanel />
                )}
                </motion.div>
              </div>
            </div>
          </>
        )}
      </motion.div>
    </motion.div>
  );
}
