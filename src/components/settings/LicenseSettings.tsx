import { useState, useEffect } from "react";
import { Key, LogOut, Monitor, Users, ExternalLink, Copy, Check, Shield, AlertTriangle, RefreshCw } from "../icons";
import { LightThread } from "../motion/LightThread";
import { useTranslation } from "react-i18next";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { licenseLogin, licenseLogout, getLicenseInfo, verifyLicense, activateLicenseKey, getDeviceId } from "../../lib/tauri";
import { useTeamSnapshot } from "../../hooks/useTeam";
import { useAppStore } from "../../stores/appStore";
import { Button } from "../ui/Button";
import { SettingsGroup, SettingsBlock } from "./SettingsGroup";
import type { LicenseInfo } from "../../types";

type LicenseView = "main" | "login" | "activate";

export function LicenseSettings() {
  const { t } = useTranslation();
  const addToast = useAppStore((s) => s.addToast);
  const [license, setLicenseLocal] = useState<LicenseInfo | null>(null);
  const [view, setView] = useState<LicenseView>("main");
  const [error, setError] = useState("");
  const queryClient = useQueryClient();

  // Sync license to local state, global store, AND the query cache so
  // revisiting the tab within staleTime shows the post-action state.
  function setLicense(info: LicenseInfo | null) {
    setLicenseLocal(info);
    useAppStore.getState().setLicenseInfo(info);
    if (info) queryClient.setQueryData(["license-info"], info);
  }

  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [loginLoading, setLoginLoading] = useState(false);

  const [licenseKey, setLicenseKey] = useState("");
  const [activateEmail, setActivateEmail] = useState("");
  const [activateLoading, setActivateLoading] = useState(false);

  const [copied, setCopied] = useState(false);

  const licenseQuery = useQuery({
    queryKey: ["license-info"],
    queryFn: getLicenseInfo,
    staleTime: 300_000,
    retry: false,
  });
  const { data: deviceId = "" } = useQuery({
    queryKey: ["device-id"],
    queryFn: getDeviceId,
    staleTime: Infinity,
    retry: false,
  });
  const loading = licenseQuery.isLoading;
  const { snapshot: teamSnapshot } = useTeamSnapshot();

  useEffect(() => {
    const info = licenseQuery.data;
    if (!info) return;
    setLicense(info);
    if (info.logged_in) setView("main");
    // Prefill the email so re-login after a session expiry is one step.
    if (info.session_expired && info.user_email) setEmail(info.user_email);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [licenseQuery.data]);

  useEffect(() => {
    if (licenseQuery.isError) {
      const err = licenseQuery.error;
      addToast("error", t("errors.licenseLoad"), err instanceof Error ? err.message : String(err));
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [licenseQuery.isError]);

  async function handleLogin() {
    if (!email || !password) return;
    setLoginLoading(true);
    setError("");
    try {
      const info = await licenseLogin(email, password);
      setLicense(info);
      setView("main");
      setEmail("");
      setPassword("");
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setLoginLoading(false);
    }
  }

  async function handleLogout() {
    try {
      await licenseLogout();
      setLicense(null);
      await queryClient.refetchQueries({ queryKey: ["license-info"] });
    } catch (err) {
      addToast("error", t("errors.licenseLogout"), err instanceof Error ? err.message : String(err));
    }
  }

  async function handleActivate() {
    if (!licenseKey || !activateEmail) return;
    setActivateLoading(true);
    setError("");
    try {
      const info = await activateLicenseKey(licenseKey, activateEmail);
      setLicense(info);
      setView("main");
      setLicenseKey("");
      setActivateEmail("");
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setActivateLoading(false);
    }
  }

  const [verifyLoading, setVerifyLoading] = useState(false);
  const [verifySuccess, setVerifySuccess] = useState(false);

  async function handleVerify() {
    setVerifyLoading(true);
    setVerifySuccess(false);
    setError("");
    try {
      const info = await verifyLicense();
      setLicense(info);
      setVerifySuccess(true);
      setTimeout(() => setVerifySuccess(false), 3000);
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
      // A 401 clears the token on the backend; re-read so the UI reflects the
      // expired session (locked features + re-login prompt) right away.
      try {
        const info = await getLicenseInfo();
        setLicense(info);
        if (info.session_expired && info.user_email) setEmail(info.user_email);
      } catch { /* ignore */ }
    } finally {
      setVerifyLoading(false);
    }
  }

  function copyKey() {
    if (license?.license_key) {
      navigator.clipboard.writeText(license.license_key);
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    }
  }

  function getPlanIcon() {
    if (!license) return <Shield className="w-5 h-5" />;
    switch (license.plan) {
      case "team": return <Users className="w-5 h-5" />;
      default: return <Shield className="w-5 h-5" />;
    }
  }

  function getPlanColor() {
    if (!license) return "text-text-tertiary";
    switch (license.plan) {
      case "team": return "text-success";
      default: return "text-text-tertiary";
    }
  }

  if (loading) {
    return (
      <div className="flex items-center justify-center py-12">
        <LightThread form="area" label={t("common.loading")} />
      </div>
    );
  }

  if (view === "login") {
    return (
      <SettingsGroup title={t("settings.license.loginTitle")} icon={<Key className="w-4 h-4" />}>
        <SettingsBlock description={t("settings.license.loginDesc")} />

        <SettingsBlock className="space-y-3">
          {license?.session_expired && (
            <div className="flex items-center gap-2 p-3 rounded-lg bg-warning/10">
              <AlertTriangle className="w-4 h-4 text-warning shrink-0" />
              <p className="text-xs text-warning">{t("settings.license.sessionExpired")}</p>
            </div>
          )}
          {license?.clock_warning && (
            <div className="flex items-center gap-2 p-3 rounded-lg bg-warning/10">
              <AlertTriangle className="w-4 h-4 text-warning shrink-0" />
              <p className="text-xs text-warning">{t("settings.license.clockWarning")}</p>
            </div>
          )}

          {error && (
            <div role="alert" className="flex items-center gap-2 p-3 rounded-lg bg-danger/10">
              <AlertTriangle className="w-4 h-4 text-danger shrink-0" />
              <p className="text-xs text-danger">{error}</p>
            </div>
          )}

          <div>
            <label htmlFor="license-login-email" className="text-xs text-text-tertiary mb-1 block">{t("settings.license.email")}</label>
            <input
              id="license-login-email"
              autoComplete="email"
              type="email"
              value={email}
              onChange={(e) => setEmail(e.target.value)}
              placeholder="name@example.com"
              className="w-full px-3 py-2 rounded-control inset-shadow-field border border-border bg-bg-secondary text-text text-sm focus:border-accent"
              onKeyDown={(e) => e.key === "Enter" && handleLogin()}
            />
          </div>
          <div>
            <label htmlFor="license-login-password" className="text-xs text-text-tertiary mb-1 block">{t("settings.license.password")}</label>
            <input
              id="license-login-password"
              autoComplete="current-password"
              type="password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              className="w-full px-3 py-2 rounded-control inset-shadow-field border border-border bg-bg-secondary text-text text-sm focus:border-accent"
              onKeyDown={(e) => e.key === "Enter" && handleLogin()}
            />
          </div>
          <div className="flex gap-2">
            <Button
              variant="primary"
              size="sm"
              loading={loginLoading}
              onClick={handleLogin}
            >
              {t("settings.license.login")}
            </Button>
            <Button
              variant="secondary"
              size="sm"
              onClick={() => { setView("main"); setError(""); }}
            >
              {t("common.cancel")}
            </Button>
          </div>
        </SettingsBlock>

        <SettingsBlock>
          <button
            onClick={() => { setView("activate"); setError(""); }}
            className="text-xs text-accent hover:underline"
          >
            {t("settings.license.activateKeyInstead")}
          </button>
        </SettingsBlock>
      </SettingsGroup>
    );
  }

  if (view === "activate") {
    return (
      <SettingsGroup title={t("settings.license.activateTitle")} icon={<Key className="w-4 h-4" />}>
        <SettingsBlock description={t("settings.license.activateDesc")} />

        <SettingsBlock className="space-y-3">
          {error && (
            <div role="alert" className="flex items-center gap-2 p-3 rounded-lg bg-danger/10">
              <AlertTriangle className="w-4 h-4 text-danger shrink-0" />
              <p className="text-xs text-danger">{error}</p>
            </div>
          )}

          <div>
            <label htmlFor="license-activate-key" className="text-xs text-text-tertiary mb-1 block">{t("settings.license.licenseKey")}</label>
            <input
              id="license-activate-key"
              autoComplete="off"
              type="text"
              value={licenseKey}
              onChange={(e) => setLicenseKey(e.target.value.toUpperCase())}
              placeholder="PRUDII-XXXXX-XXXXX-XXXXX-XXXXX"
              className="w-full px-3 py-2 rounded-control inset-shadow-field border border-border bg-bg-secondary text-text text-sm font-mono focus:border-accent"
            />
          </div>
          <div>
            <label htmlFor="license-activate-email" className="text-xs text-text-tertiary mb-1 block">{t("settings.license.email")}</label>
            <input
              id="license-activate-email"
              autoComplete="email"
              type="email"
              value={activateEmail}
              onChange={(e) => setActivateEmail(e.target.value)}
              placeholder="name@example.com"
              className="w-full px-3 py-2 rounded-control inset-shadow-field border border-border bg-bg-secondary text-text text-sm focus:border-accent"
            />
          </div>
          <div className="flex gap-2">
            <Button
              variant="primary"
              size="sm"
              loading={activateLoading}
              onClick={handleActivate}
              icon={<Key />}
            >
              {t("settings.license.activate")}
            </Button>
            <Button
              variant="secondary"
              size="sm"
              onClick={() => { setView("main"); setError(""); }}
            >
              {t("common.cancel")}
            </Button>
          </div>
        </SettingsBlock>

        <SettingsBlock>
          <button
            onClick={() => { setView("login"); setError(""); }}
            className="text-xs text-accent hover:underline"
          >
            {t("settings.license.loginInstead")}
          </button>
        </SettingsBlock>
      </SettingsGroup>
    );
  }

  return (
    <>
      <SettingsGroup title={t("settings.license.title")} icon={<Key className="w-4 h-4" />}>
        <SettingsBlock description={t("settings.license.description")} />

        {!license?.logged_in && (
          <SettingsBlock>
            <div className="flex items-center gap-3 mb-3">
              <Shield className="w-5 h-5 text-text-tertiary" />
              <div>
                <div className="text-sm font-medium text-text">{t("settings.license.freePlan")}</div>
                <div className="text-xs text-text-tertiary">{t("settings.license.freePlanDesc")}</div>
              </div>
            </div>
            <div className="flex gap-2">
              <Button variant="primary" size="sm" onClick={() => setView("login")}>
                {t("settings.license.login")}
              </Button>
              <Button variant="secondary" size="sm" onClick={() => setView("activate")} icon={<Key />}>
                {t("settings.license.activateKey")}
              </Button>
            </div>
          </SettingsBlock>
        )}

        {license?.logged_in && (
          <>
            {/* Auth token expired/rejected — a soft hint. Paid features stay available
                under the grace period; signing in again just refreshes the session. */}
            {license.session_expired && (
              <SettingsBlock>
                <div className="p-3 rounded-lg bg-warning/10 space-y-3">
                  <div className="flex items-center gap-2">
                    <AlertTriangle className="w-4 h-4 text-warning shrink-0" />
                    <p className="text-xs text-warning">{t("settings.license.sessionExpired")}</p>
                  </div>
                  <Button variant="primary" size="sm" onClick={() => { setError(""); setView("login"); }}>
                    {t("settings.license.login")}
                  </Button>
                </div>
              </SettingsBlock>
            )}

            <SettingsBlock>
              <div className="flex items-center justify-between">
                <div className="flex items-center gap-3">
                  <span className={getPlanColor()}>{getPlanIcon()}</span>
                  <div>
                    <div className="text-sm font-medium text-text capitalize">{license.plan}</div>
                    <div className="text-xs text-text-tertiary">{license.user_email}</div>
                  </div>
                </div>
                {license.plan === "free" && (
                  <a
                    href="https://prudii.com/#pricing"
                    target="_blank"
                    rel="noopener noreferrer"
                    className="text-xs text-accent hover:underline flex items-center gap-1"
                  >
                    {t("settings.license.upgrade")}
                    <ExternalLink className="w-3 h-3" />
                  </a>
                )}
              </div>
            </SettingsBlock>

            {license.plan !== "free" && (
              <SettingsBlock className="space-y-2">
                {license.license_key && (
                  <div className="flex items-center justify-between">
                    <span className="text-xs text-text-tertiary">{t("settings.license.licenseKey")}</span>
                    <div className="flex items-center gap-1">
                      <span className="text-xs font-mono text-text">{license.license_key}</span>
                      <button onClick={copyKey} className="p-1 hover:bg-hover rounded">
                        {copied ? <Check className="w-3 h-3 text-success" /> : <Copy className="w-3 h-3 text-text-tertiary" />}
                      </button>
                    </div>
                  </div>
                )}
                {license.valid_until && (
                  <div className="flex items-center justify-between">
                    <span className="text-xs text-text-tertiary">{t("settings.license.validUntil")}</span>
                    <span className="text-xs text-text">{new Date(license.valid_until).toLocaleDateString()}</span>
                  </div>
                )}
                {teamSnapshot && (
                  <div className="flex items-center justify-between">
                    <span className="text-xs text-text-tertiary">{t("team.title")}</span>
                    <span className="text-xs text-text">
                      {t("team.members", { count: teamSnapshot.members.length })} · {t("team.online", { count: teamSnapshot.members.filter((m) => m.online).length })}
                    </span>
                  </div>
                )}
                <div className="pt-2">
                  <a
                    href="https://prudii.com/dashboard/billing"
                    target="_blank"
                    rel="noopener noreferrer"
                    className="text-xs text-accent hover:underline flex items-center gap-1"
                  >
                    {t("settings.license.manageBilling")}
                    <ExternalLink className="w-3 h-3" />
                  </a>
                  {teamSnapshot?.team.is_owner && (
                    <a
                      href="https://prudii.com/dashboard/team"
                      target="_blank"
                      rel="noopener noreferrer"
                      className="mt-1 text-xs text-accent hover:underline flex items-center gap-1"
                    >
                      {t("team.manage")}
                      <ExternalLink className="w-3 h-3" />
                    </a>
                  )}
                </div>
              </SettingsBlock>
            )}
          </>
        )}
      </SettingsGroup>

      {license?.logged_in && (
        <>
          <SettingsGroup title={t("settings.license.device")} icon={<Monitor className="w-4 h-4" />}>
            <SettingsBlock>
              <div className="text-xs text-text-tertiary font-mono">{deviceId || license.device_id}</div>
            </SettingsBlock>
            <SettingsBlock className="space-y-2">
              <div className="flex items-center justify-between">
                <span className="text-xs text-text-tertiary">{t("settings.license.lastVerified")}</span>
                <span className="text-xs text-text">
                  {license.last_verified ? new Date(license.last_verified).toLocaleString() : "—"}
                </span>
              </div>
              {error && (
                <div role="alert" className="flex items-center gap-2 p-2 rounded bg-danger/10">
                  <AlertTriangle className="w-3 h-3 text-danger shrink-0" />
                  <p className="text-xs text-danger">{error}</p>
                </div>
              )}
              {verifySuccess && (
                <div className="flex items-center gap-2 p-2 rounded bg-success/10">
                  <Check className="w-3 h-3 text-success shrink-0" />
                  <p className="text-xs text-success">{t("settings.license.verifySuccess")}</p>
                </div>
              )}
              <Button variant="secondary" size="sm" loading={verifyLoading} onClick={handleVerify} icon={<RefreshCw />}>
                {t("settings.license.refreshLicense")}
              </Button>
            </SettingsBlock>
            <SettingsBlock>
              <Button variant="secondary" size="sm" onClick={handleLogout} icon={<LogOut />}>
                {t("settings.license.logout")}
              </Button>
            </SettingsBlock>
          </SettingsGroup>
        </>
      )}
    </>
  );
}
