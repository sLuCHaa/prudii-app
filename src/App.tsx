import { lazy, Suspense, useEffect, useRef, useState } from "react";
const MotionLab = import.meta.env.DEV
  ? lazy(() => import("./components/motion/MotionLab").then((m) => ({ default: m.MotionLab })))
  : null;
import { QueryClient, QueryClientProvider, useQueryClient } from "@tanstack/react-query";
import { listen } from "@tauri-apps/api/event";
import { invoke } from "@tauri-apps/api/core";
import { getCurrentWindow } from "@tauri-apps/api/window";
// Separate chunks: the compose window must not parse the main layout, and
// the main window must not parse the editor.
const AppLayout = lazy(() =>
  import("./components/layout/AppLayout").then((m) => ({ default: m.AppLayout }))
);
import { DialogProvider } from "./components/ui/DialogProvider";
import { ErrorBoundary } from "./components/ui/ErrorBoundary";
import { UndoToast } from "./components/ui/UndoToast";
import { ToastContainer } from "./components/ui/Toast";
import { CommandPalette } from "./components/ui/CommandPalette";
import { ShortcutHelp } from "./components/ui/ShortcutHelp";
const ComposeWindow = lazy(() =>
  import("./components/compose/ComposeWindow").then((m) => ({ default: m.ComposeWindow }))
);
const BackupExportWindow = lazy(() =>
  import("./components/backup/BackupExportWindow").then((m) => ({ default: m.BackupExportWindow }))
);
import { useAppStore } from "./stores/appStore";
import { invalidateTaskQueries } from "./hooks/useTasks";
import { invalidateCalendarQueries } from "./hooks/useCalendar";
import { useSyncAll, useSyncAutomatic } from "./hooks/useSync";
import { runCategorization } from "./hooks/useCategories";
import { runScamAssessment } from "./hooks/useScam";
import { useAutoSync } from "./hooks/useAutoSync";
import { useFocusSync } from "./hooks/useFocusSync";
import { useConnectivity } from "./hooks/useConnectivity";
import { useMailExportEvents } from "./hooks/useMailExportEvents";
import { backfillBodies, bootstrapState, getAppSettings, checkLicenseStartup, getStartupMailto, getStartupCompose, checkSnoozedMails, listComposeAutosaves, deleteComposeAutosave, getSystemAccentColor } from "./lib/tauri";
import { useTeamNotifier } from "./hooks/useTeam";
import { seasonBus } from "./lib/seasons/bus";
import { isAccentHex, effectiveAccentHex } from "./lib/accents";
import { parseMailSort } from "./lib/mailSort";
import { checkForUpdate } from "./lib/updater";
import { installGlobalTooltips } from "./lib/globalTooltips";
import { resolveAppMode } from "./lib/appMode";
import { needsOAuth } from "./lib/pop3";
import { checkFirstHundredOnce, checkMailboxCheckHintOnce } from "./lib/achievements";
import { playSentSound } from "./lib/sounds";
import { useDialog } from "./components/ui/DialogProvider";
import { useTranslation } from "react-i18next";
import i18next from "i18next";
import type { BackfillProgress, BackupProgress, Folder, SyncProgress } from "./types";
import { isMacOS } from "./lib/platform";
import { MAIL_LIST_QUERY_KEYS, invalidateRestoredData } from "./lib/mailQueries";
import { MENU_ACTIONS, resolveGlobalShortcut } from "./lib/shortcuts";
import type { GlobalAction } from "./lib/shortcuts";

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      retry: 1,
      staleTime: 30_000,
      refetchOnReconnect: true,
      refetchOnWindowFocus: false,
    },
  },
});

// Refresh only the queries currently on screen; hidden views refetch when
// they next mount instead of all re-hitting the DB at once.
function refreshMailQueries(accountId: string) {
  queryClient.invalidateQueries({ queryKey: ["folders", accountId], refetchType: "active" });
  for (const key of MAIL_LIST_QUERY_KEYS) {
    if (key === "folders") continue;
    queryClient.invalidateQueries({ queryKey: [key], refetchType: "active" });
  }
}

function AppInner() {
  const [showHelp, setShowHelp] = useState(false);
  const [showMotionLab, setShowMotionLab] = useState(false);
  const themeMode = useAppStore((s) => s.themeMode);
  const setThemeMode = useAppStore((s) => s.setThemeMode);
  const setShowAccountWizard = useAppStore((s) => s.setShowAccountWizard);
  const accounts = useAppStore((s) => s.accounts);
  const syncAll = useSyncAll();
  const syncAutomatic = useSyncAutomatic();
  const queryClient = useQueryClient();
  const hasSynced = useRef(false);

  useAutoSync();

  useFocusSync(() => syncAutomatic.mutate());

  useConnectivity();

  useMailExportEvents();

  useEffect(() => {
    setThemeMode(themeMode);

    const mq = window.matchMedia("(prefers-color-scheme: dark)");
    const handler = () => {
      if (useAppStore.getState().themeMode === "system") {
        setThemeMode("system");
      }
    };
    mq.addEventListener("change", handler);
    return () => mq.removeEventListener("change", handler);
  }, []);

  const setAppSettings = useAppStore((s) => s.setAppSettings);
  useEffect(() => {
    getAppSettings().then((s) => {
      setAppSettings(s);
      if (s.sorting_enabled) runCategorization(queryClient).catch(() => {});
      runScamAssessment(queryClient).catch(() => {});
      // Theme boots from localStorage (no flash); once the DB value is known
      // it wins, so a backup restore brings the theme back. setThemeMode
      // also re-syncs localStorage.
      const store = useAppStore.getState();
      const dbTheme = s.theme_mode as "light" | "dark" | "system";
      if (dbTheme && dbTheme !== store.themeMode) {
        store.setThemeMode(dbTheme);
      }
    }).catch(console.error);
  }, []);

  const setLicenseInfo = useAppStore((s) => s.setLicenseInfo);
  useTeamNotifier();
  useEffect(() => {
    checkLicenseStartup().then((info) => setLicenseInfo(info)).catch(console.error);
    const interval = setInterval(() => {
      checkLicenseStartup().then((info) => setLicenseInfo(info)).catch(console.error);
    }, 12 * 60 * 60 * 1000);
    return () => clearInterval(interval);
  }, []);

  const appSettings = useAppStore((s) => s.appSettings);
  useEffect(() => {
    document.documentElement.setAttribute("data-accent", appSettings.accent_color);
    document.documentElement.setAttribute("data-density", appSettings.density);
    document.documentElement.toggleAttribute("data-system-font", appSettings.use_system_font);
  }, [appSettings.accent_color, appSettings.density, appSettings.use_system_font]);

  const systemAccentHex = useAppStore((s) => s.systemAccentHex);
  const setSystemAccentHex = useAppStore((s) => s.setSystemAccentHex);
  useEffect(() => {
    // Fetched regardless of the current accent so the Settings swatch has the
    // real OS colour from the start, not a blue placeholder until System is
    // picked; re-runs on every accent change so re-selecting System after an
    // OS colour change picks up the new value.
    getSystemAccentColor().then((hex) => setSystemAccentHex(isAccentHex(hex) ? hex : null)).catch(() => setSystemAccentHex(null));
  }, [appSettings.accent_color, setSystemAccentHex]);
  useEffect(() => {
    document.documentElement.style.setProperty("--c-accent-system", effectiveAccentHex(appSettings.accent_color, systemAccentHex));
  }, [appSettings.accent_color, systemAccentHex]);

  // Apply the native translucent-sidebar window effect (macOS vibrancy only;
  // Windows/Linux render the in-app SidebarAmbient tint instead).
  // Re-runs on toggle and theme change; data-vibrancy gates the CSS.
  const darkMode = useAppStore((s) => s.darkMode);
  useEffect(() => {
    invoke<boolean>("set_vibrancy", {
      enabled: appSettings.transparent_sidebar,
      dark: darkMode,
    })
      .then((supported) => {
        document.documentElement.toggleAttribute(
          "data-vibrancy",
          supported && appSettings.transparent_sidebar
        );
      })
      .catch(() => {});
  }, [appSettings.transparent_sidebar, darkMode]);

  useEffect(() => {
    if (!hasSynced.current && accounts.length > 0) {
      hasSynced.current = true;
      useAppStore.getState().revealSyncLine();
      syncAll.mutate();
    }
  }, [accounts.length]);

  useEffect(() => {
    const unlisten = listen<SyncProgress>("sync-progress", (event) => {
      const progress = event.payload;
      // "skipped" = sync lock rejected a duplicate request — ignore it
      if (progress.status === "skipped") return;
      if (progress.status === "done") {
        useAppStore.getState().setSyncProgress(progress.account_id, progress);
        refreshMailQueries(progress.account_id);
        queryClient.invalidateQueries({ queryKey: ["accounts"] });
        // A sync may have sorted out list mail, which changes the status in the reading pane and the check.
        queryClient.invalidateQueries({ queryKey: ["list-status"] });
        queryClient.invalidateQueries({ queryKey: ["newsletter-overview"] });
        queryClient.invalidateQueries({ queryKey: ["tracker-report"] });
        // Backfill mail bodies in the background for FTS search
        backfillBodies(progress.account_id).catch(() => {});
        if (useAppStore.getState().appSettings.sorting_enabled) {
          runCategorization(queryClient).catch(() => {});
        }
        runScamAssessment(queryClient).catch(() => {});
        const newMails = typeof progress.new_mails === "number" ? progress.new_mails : 0;
        if (newMails > 0) {
          useAppStore.getState().addToast(
            "success",
            i18next.t("sync.doneNew", { count: newMails }),
          );
          const celebrated = newMails >= 100 && checkFirstHundredOnce();
          if (celebrated) {
            useAppStore.getState().addToast(
              "success",
              i18next.t("achievements.firstHundredTitle"),
              i18next.t("achievements.firstHundredDesc"),
            );
          }
          // One celebration per sync; the hint waits for the next one.
          if (!celebrated && checkMailboxCheckHintOnce()) {
            useAppStore.getState().addToast(
              "info",
              i18next.t("mailboxCheck.hint.title"),
              i18next.t("mailboxCheck.hint.text"),
              10000,
              { label: i18next.t("mailboxCheck.hint.open"), onClick: () => useAppStore.getState().setShowMailboxCheck(true) },
            );
          }
        }
        setTimeout(() => {
          useAppStore.getState().setSyncProgress(progress.account_id, null);
        }, 2000);
      } else {
        useAppStore.getState().setSyncProgress(progress.account_id, progress);
      }
    });
    return () => {
      unlisten.then((fn) => fn());
    };
  }, [queryClient]);

  useEffect(() => {
    const unlistenProgress = listen<BackfillProgress>("backfill-progress", (event) => {
      useAppStore.getState().setBackfillProgress(event.payload.account_id, event.payload);
    });
    const unlistenDone = listen<{ account_id: string }>("backfill-done", (event) => {
      setTimeout(() => {
        useAppStore.getState().setBackfillProgress(event.payload.account_id, null);
      }, 2000);
    });
    return () => {
      unlistenProgress.then((fn) => fn());
      unlistenDone.then((fn) => fn());
    };
  }, []);

  useEffect(() => {
    const unlisten = listen<BackupProgress>("restore-progress", (event) => {
      if (event.payload.status === "done") {
        invalidateRestoredData(queryClient);
        getAppSettings()
          .then((s) => {
            runScamAssessment(queryClient).catch(() => {});
            if (s.sorting_enabled) return runCategorization(queryClient);
          })
          .catch(() => {});
      }
    });
    return () => {
      unlisten.then((fn) => fn());
    };
  }, [queryClient]);

  const dialog = useDialog();
  const { t } = useTranslation();
  useEffect(() => {
    const unlisten = listen<{ emails: string[] }>("restore-needs-passwords", (event) => {
      const emails = event.payload.emails;
      if (emails.length > 0) {
        const allAccounts = useAppStore.getState().accounts;
        const oauthEmails: string[] = [];
        const passwordEmails: string[] = [];
        for (const email of emails) {
          const acc = allAccounts.find((a) => a.email === email);
          if (acc && needsOAuth(acc)) {
            oauthEmails.push(email);
          } else {
            passwordEmails.push(email);
          }
        }
        let message = "";
        if (passwordEmails.length > 0) {
          message += t("backup.passwordsNeededDesc") + "\n" + passwordEmails.join("\n");
        }
        if (oauthEmails.length > 0) {
          if (message) message += "\n\n";
          message += t("backup.oauthNeededDesc") + "\n" + oauthEmails.join("\n");
        }
        dialog.alert({
          type: "info",
          title: t("backup.passwordsNeeded"),
          message,
        });
      }
    });
    return () => { unlisten.then((fn) => fn()); };
  }, [dialog, t]);

  // Listen for mailto: deep-links (when app is already running and another instance passes a mailto URL)
  useEffect(() => {
    const unlisten = listen<string>("mailto-open", (event) => {
      useAppStore.getState().openMailto(event.payload);
    });
    return () => { unlisten.then((fn) => fn()); };
  }, []);

  // Listen for --compose (when app is already running and another instance was launched with it,
  // e.g. from the Windows jump list)
  useEffect(() => {
    const unlisten = listen("compose-open", () => {
      useAppStore.getState().openCompose("new");
    });
    return () => { unlisten.then((fn) => fn()); };
  }, []);

  // --export-backup while the app is already running: no separate window, just
  // open Settings on the backup tab.
  useEffect(() => {
    const unlisten = listen("export-backup-open", () => {
      const s = useAppStore.getState();
      s.setSettingsTargetTab("backup");
      s.setShowSettings(true);
    });
    return () => { unlisten.then((fn) => fn()); };
  }, []);

  // Both the native menu bar and the keyboard land here; kept in a ref so the
  // one-time listeners below never see a stale syncAll/setter.
  const runGlobalActionRef = useRef<(action: GlobalAction) => void>(() => {});
  runGlobalActionRef.current = (action) => {
    const s = useAppStore.getState();
    const selected = s.mails.find((m) => m.id === s.selectedMailId) ?? null;
    switch (action) {
      case "newMessage": s.openCompose("new"); break;
      case "search": s.setSearchOpen(true); break;
      case "settings": s.setShowSettings(true); break;
      case "syncAll": s.revealSyncLine(); syncAll.mutate(); break;
      case "reply": if (selected) s.openCompose("reply", selected); break;
      case "replyAll": if (selected) s.openCompose("replyAll", selected); break;
      case "forward": if (selected) s.openCompose("forward", selected); break;
      case "addAccount": setShowAccountWizard(true); break;
      case "help": setShowHelp(true); break;
      case "openTasks": s.setShowTasks(true); break;
      case "newTask": s.setShowTasks(true); s.setOpenTaskId("new"); break;
      case "openCalendar": s.setShowCalendar(true); break;
      case "toggleFullscreen": {
        const win = getCurrentWindow();
        win.isFullscreen().then((full) => win.setFullscreen(!full)).catch(() => {});
        break;
      }
    }
  };

  // Dispatch native macOS menu bar actions (see src-tauri/src/lib.rs)
  useEffect(() => {
    const unlisten = listen<string>("menu", (event) => {
      const action = MENU_ACTIONS[event.payload];
      if (action) runGlobalActionRef.current(action);
    });
    return () => { unlisten.then((fn) => fn()); };
  }, []);

  useEffect(() => {
    const unlisten = listen<{ account_id: string; mail_id: string; folder_id: string }>(
      "notification-clicked",
      (event) => {
        const { account_id, mail_id, folder_id } = event.payload;
        useAppStore.getState().openMailById(account_id, mail_id, folder_id);
      },
    );
    return () => { unlisten.then((fn) => fn()); };
  }, []);

  // Rust shows/focuses the window for a task reminder click; this only opens the drawer.
  useEffect(() => {
    const unlisten = listen<{ task_id: string }>("task-open", (event) => {
      useAppStore.getState().openTaskById(event.payload.task_id);
    });
    return () => { unlisten.then((fn) => fn()); };
  }, []);

  // A saved draft is written straight to the local DB, so the list can refresh without
  // waiting for the sync that follows it.
  useEffect(() => {
    const unlisten = listen<{ account_id: string }>("mails-changed", (event) => {
      refreshMailQueries(event.payload.account_id);
    });
    return () => { unlisten.then((fn) => fn()); };
  }, []);

  // Backend emits this after every task mutation (create/update/move/checklist/links/attachments).
  useEffect(() => {
    const unlisten = listen("tasks-changed", () => {
      invalidateTaskQueries(queryClient);
    });
    return () => { unlisten.then((fn) => fn()); };
  }, []);

  // Backend emits this after every calendar mutation, restore and import.
  useEffect(() => {
    const unlisten = listen("calendar-changed", () => {
      invalidateCalendarQueries(queryClient);
    });
    return () => { unlisten.then((fn) => fn()); };
  }, []);

  // Rust shows/focuses the window for a reminder click; this only opens the event.
  useEffect(() => {
    const unlisten = listen<{ event_id: string; occurrence_key: string }>("event-open", (event) => {
      const { event_id, occurrence_key } = event.payload;
      useAppStore.getState().openEventById(event_id, occurrence_key, occurrence_key.slice(0, 10));
    });
    return () => { unlisten.then((fn) => fn()); };
  }, []);

  // Listen for undo-send-start from compose window → trigger undo-send in main window
  useEffect(() => {
    const unlisten = listen<{
      request: import("./types").SendMailRequest;
      mode: import("./components/compose/ComposeModal").ComposeMode;
      originalMail: import("./types").Mail | null;
      snapshot: import("./stores/appStore").ComposeSnapshot;
    }>("undo-send-start", (event) => {
      const { request, mode, originalMail, snapshot } = event.payload;
      useAppStore.getState().startUndoSend(request, mode, originalMail, snapshot);
    });
    return () => { unlisten.then((fn) => fn()); };
  }, []);

  useEffect(() => {
    getStartupMailto().then((url) => {
      if (url) useAppStore.getState().openMailto(url);
    }).catch(() => {});
  }, []);

  useEffect(() => {
    getStartupCompose().then((yes) => {
      if (yes) useAppStore.getState().openCompose("new");
    }).catch(() => {});
  }, []);

  // Offer restore of compose autosaves left behind by a crash or forced quit.
  // Waits for accounts so the reopened window has a working from-selector.
  const autosaveRestoreRan = useRef(false);
  useEffect(() => {
    if (autosaveRestoreRan.current || accounts.length === 0) return;
    autosaveRestoreRan.current = true;
    listComposeAutosaves().then(async (rows) => {
      if (rows.length === 0) return;
      const ok = await dialog.confirm({
        title: t("compose.restoreDraftsTitle"),
        message: t("compose.restoreDraftsMessage", { count: rows.length }),
        confirmLabel: t("undoSend.restore"),
        cancelLabel: t("common.discard"),
        replacedValue: true,
      });
      for (const row of rows) {
        if (ok) {
          try {
            const parsed = JSON.parse(row.payload) as {
              mode?: import("./components/compose/ComposeModal").ComposeMode;
              originalMail?: import("./types").Mail | null;
              snapshot: import("./stores/appStore").ComposeSnapshot;
            };
            useAppStore.getState().restoreComposeSnapshot(parsed.mode ?? "new", parsed.originalMail ?? null, parsed.snapshot);
            // composeWindow.ts swallows opens arriving within its 300ms
            // duplicate-open guard — space multiple restores out.
            await new Promise((resolve) => setTimeout(resolve, 600));
          } catch (err) {
            console.error("[autosave restore]", err);
          }
        }
        deleteComposeAutosave(row.id).catch(() => {});
      }
    }).catch(() => {});
  }, [accounts.length, dialog, t]);

  // Wake due snoozes every 5 minutes. Scheduled sends are handled by the
  // Rust-side timer (lib.rs), which also runs while the window is hidden.
  useEffect(() => {
    const interval = setInterval(() => {
      if (document.hidden) return;
      checkSnoozedMails().then((count) => {
        if (count > 0) {
          queryClient.invalidateQueries({ queryKey: ["mails"], refetchType: "active" });
          queryClient.invalidateQueries({ queryKey: ["all-inbox-mails"], refetchType: "active" });
          queryClient.invalidateQueries({ queryKey: ["combined-folder-mails"], refetchType: "active" });
        }
      }).catch(() => {});
    }, 5 * 60 * 1000);
    return () => clearInterval(interval);
  }, [queryClient]);

  // Listen for permanently failed scheduled sends → alert user
  useEffect(() => {
    const unlisten = listen<{ draft_id: string; subject: string; error: string }>(
      "scheduled-mail-failed",
      (event) => {
        const { subject, error } = event.payload;
        dialog.alert({
          type: "danger",
          title: t("scheduled.failedTitle"),
          message: `${t("scheduled.failedMessage", { subject })}\n\n${error}`,
        });
      },
    );
    return () => { unlisten.then((fn) => fn()); };
  }, [dialog, t]);

  // Send/schedule confirmations from compose windows — those windows destroy
  // themselves before the outcome is visible, so the feedback lives here.
  const addToast = useAppStore((s) => s.addToast);
  useEffect(() => {
    const sentFeedback = (message?: string) => {
      if (useAppStore.getState().appSettings.notification_sound) playSentSound();
      addToast("success", t("undoSend.messageSent"), message);
    };
    const unlistenSent = listen("mail-sent", () => {
      sentFeedback();
      const sent = document.querySelector('[data-season-anchor="sent"]')?.getBoundingClientRect();
      seasonBus.emit("plane", {
        from: { x: window.innerWidth - 40, y: window.innerHeight - 40, w: 0, h: 0 },
        to: sent ? { x: sent.left, y: sent.top, w: sent.width, h: sent.height } : null,
      });
    });
    const unlistenScheduled = listen<{ scheduled_at: string }>("mail-scheduled", (event) => {
      addToast(
        "success",
        t("scheduled.mailScheduled"),
        new Date(event.payload.scheduled_at).toLocaleString(),
      );
    });
    const unlistenScheduledSent = listen<{ subject: string; account_id: string }>("scheduled-mail-sent", (event) => {
      sentFeedback(event.payload.subject);
      refreshMailQueries(event.payload.account_id);
    });
    return () => {
      unlistenSent.then((fn) => fn());
      unlistenScheduled.then((fn) => fn());
      unlistenScheduledSent.then((fn) => fn());
    };
  }, [addToast, t]);

  // Mail was sent successfully via SMTP but saving to Sent folder failed.
  // Non-blocking warning so user knows (mail was delivered, just not archived locally).
  useEffect(() => {
    const unlisten = listen<{ account_id: string; error: string }>(
      "sent-folder-save-failed",
      (event) => {
        addToast(
          "warning",
          t("errors.sentFolderSaveTitle"),
          event.payload.error,
        );
      },
    );
    return () => { unlisten.then((fn) => fn()); };
  }, [addToast, t]);

  // Auto-check for updates: on startup, every 6 hours, and when network
  // connectivity is regained. A long-running desktop app (tray) may stay open
  // for days, so a one-shot startup check would never surface later releases.
  const setUpdateAvailable = useAppStore((s) => s.setUpdateAvailable);
  useEffect(() => {
    const RECHECK_INTERVAL = 6 * 60 * 60 * 1000;
    let cancelled = false;

    const runCheck = () => {
      checkForUpdate()
        .then((update) => { if (!cancelled && update) setUpdateAvailable(update); })
        .catch(() => {});
    };

    // Deferred so it never competes with startup work for the first paint —
    // an update check is not time-critical the way first render is.
    const timeout = window.setTimeout(runCheck, 10_000);
    const interval = window.setInterval(runCheck, RECHECK_INTERVAL);
    window.addEventListener("online", runCheck);

    return () => {
      cancelled = true;
      clearTimeout(timeout);
      clearInterval(interval);
      window.removeEventListener("online", runCheck);
    };
  }, [setUpdateAvailable]);

  useEffect(() => {
    function handleKeyDown(e: KeyboardEvent) {
      const target = e.target as HTMLElement;
      if (target.tagName === "INPUT" || target.tagName === "TEXTAREA" || target.isContentEditable) return;

      if (import.meta.env.DEV && e.key === "M" && e.ctrlKey && e.shiftKey) {
        e.preventDefault();
        setShowMotionLab((v) => !v);
        return;
      }

      const action = resolveGlobalShortcut(e, isMacOS);
      if (!action) return;
      e.preventDefault();
      runGlobalActionRef.current(action);
    }

    function handleOpenHelp() {
      setShowHelp(true);
    }

    window.addEventListener("keydown", handleKeyDown);
    window.addEventListener("prudii:open-help", handleOpenHelp);
    return () => {
      window.removeEventListener("keydown", handleKeyDown);
      window.removeEventListener("prudii:open-help", handleOpenHelp);
    };
  }, [setShowHelp]);

  // Warm the caches the accounts -> folders -> mails hook chain reads from,
  // in one Rust round trip, instead of first paint waiting on three of them
  // running sequentially. selectedFolderId isn't persisted across launches (appStore.ts
  // has no localStorage/persist for it), so there's nothing to read here —
  // null is passed and the backend falls back to the first inbox. A failure
  // (or the hooks simply winning the race) just leaves the normal chain to
  // fetch for itself; nothing here is required for correctness.
  const bootstrapped = useRef(false);
  useEffect(() => {
    if (bootstrapped.current) return;
    bootstrapped.current = true;
    bootstrapState(null).then((state) => {
      queryClient.setQueryData(["accounts"], state.accounts);
      const byAccount = new Map<string, Folder[]>();
      for (const f of state.folders) {
        const list = byAccount.get(f.account_id) ?? [];
        list.push(f);
        byAccount.set(f.account_id, list);
      }
      for (const [accountId, folders] of byAccount) {
        queryClient.setQueryData(["folders", accountId], folders);
      }
      if (state.folder_id) {
        // Must match useMails's queryKey exactly, filterKey included as undefined.
        queryClient.setQueryData(["mails", state.folder_id, undefined, parseMailSort(state.mail_sort)], {
          pages: [state.mails],
          pageParams: [0],
        });
      }
      // accounts/folders are mirrored into the store by effects in Sidebar.tsx
      // fed from useAccounts()/useFolders() — those hooks hydrate from the
      // cache just seeded above, so the store needs no direct write here.
    }).catch(() => { /* boot falls back to the normal 3-hop chain */ });
  }, []);

  return (
    <>
      <Suspense fallback={null}>
        <AppLayout />
      </Suspense>
      <UndoToast />
      <ToastContainer />
      <CommandPalette />
      <ShortcutHelp isOpen={showHelp} onClose={() => setShowHelp(false)} />
      {import.meta.env.DEV && showMotionLab && MotionLab && (
        <Suspense fallback={null}>
          <MotionLab onClose={() => setShowMotionLab(false)} />
        </Suspense>
      )}
    </>
  );
}

const appMode = resolveAppMode(window.location.search);

export default function App() {
  useEffect(() => installGlobalTooltips(), []);
  if (appMode === "compose") {
    return (
      <ErrorBoundary>
        <Suspense fallback={null}>
          <ComposeWindow />
        </Suspense>
      </ErrorBoundary>
    );
  }
  if (appMode === "backup") {
    return (
      <ErrorBoundary>
        <Suspense fallback={null}>
          <BackupExportWindow />
        </Suspense>
      </ErrorBoundary>
    );
  }

  return (
    <ErrorBoundary>
      <QueryClientProvider client={queryClient}>
        <DialogProvider>
          <AppInner />
        </DialogProvider>
      </QueryClientProvider>
    </ErrorBoundary>
  );
}
