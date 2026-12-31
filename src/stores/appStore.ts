import { create } from "zustand";
import { setWindowTheme, updateAppSettings } from "../lib/tauri";
import type { Account, AppSettings, BackfillProgress, ExportProgress, ExportSummary, Folder, LicenseInfo, Mail, MailFlag, SendMailRequest, SyncProgress } from "../types";
import type { ComposeMode } from "../components/compose/ComposeModal";
import { parseMailtoUrl, type MailtoParams } from "../lib/mailtoParser";
import type { Update } from "../lib/updater";
import type { ToastAction, ToastData, ToastType } from "../components/ui/Toast";
import { prefers24HourClock } from "../lib/localeDefaults";
import type { MailSort } from "../lib/mailSort";
import type { CalendarViewKind, EventDraft, EventEditorTarget } from "../types/calendar";
import { isoDate } from "../lib/calendar/dates";
import { REVEAL_WINDOW_MS } from "../lib/syncLine";
import { SIDEBAR_FOLDS_KEY, readFolds, toggleFold, type SidebarFolds } from "../lib/sidebarFolds";

export interface ComposeSnapshot {
  to: string[];
  cc: string[];
  bcc: string[];
  subject: string;
  bodyHtml: string;
  bodyText: string;
  fromAccountId: string;
  attachments: { name: string; size: number; type: string; data: string }[];
  quotedHtml?: string;
  highPriority?: boolean;
}

export interface UndoSendState {
  active: boolean;
  request: SendMailRequest | null;
  composeMode: ComposeMode;
  composeMail: Mail | null;
  composeSnapshot: ComposeSnapshot | null;
}

type ThemeMode = "light" | "dark" | "system";

export interface MailExportState {
  running: boolean;
  progress: ExportProgress | null;
  result: ExportSummary | null;
}

export type MailFilter = "starred" | MailFlag | null;
export type FolderFilter = "all" | "unread" | "starred" | "attachments";
export type NetworkStatus = "online" | "offline" | "checking";
export type TasksViewMode = "board" | "list";

function getStoredThemeMode(): ThemeMode {
  return (localStorage.getItem("prudii-theme-mode") as ThemeMode) || "system";
}

function getStoredTasksViewMode(): TasksViewMode {
  try {
    return localStorage.getItem("prudii-tasks-view-mode") === "list" ? "list" : "board";
  } catch {
    return "board";
  }
}

const CALENDAR_VIEWS: CalendarViewKind[] = ["month", "week", "workweek", "day", "agenda"];

function getStoredCalendarView(): CalendarViewKind {
  try {
    const v = localStorage.getItem("prudii-calendar-view") as CalendarViewKind | null;
    return v && CALENDAR_VIEWS.includes(v) ? v : "week";
  } catch {
    return "week";
  }
}

function getStoredFlag(key: string, fallback: boolean): boolean {
  try {
    const v = localStorage.getItem(key);
    return v === null ? fallback : v === "true";
  } catch {
    return fallback;
  }
}

function storeValue(key: string, value: string) {
  try { localStorage.setItem(key, value); } catch { /* private-mode storage may reject writes */ }
}

// The reset every exclusive content view applies when it takes over the main area.
function exclusiveViewReset() {
  return {
    showSnoozed: false, showScheduled: false, showAttachmentBrowser: false, showMailboxCheck: false, showTasks: false, showAssigned: false,
    showAllInboxes: false, selectedFolderId: null, activeFilter: null, activeCombinedFolder: null, activeCategory: null,
    selectedMailId: null, selectedMailIndex: -1, folderFilter: "all" as FolderFilter, selectedMailIds: new Set<string>(),
    multiSelectMode: false, lastSelectedMailId: null,
  };
}

function resolveTheme(mode: ThemeMode): boolean {
  if (mode === "system") return window.matchMedia("(prefers-color-scheme: dark)").matches;
  return mode === "dark";
}

let themeApplied = false;

// One crossfade instead of ~200 colour transitions finishing at different times.
function switchTheme(dark: boolean, apply: () => void) {
  const root = document.documentElement;
  const visible = themeApplied && root.classList.contains("dark") !== dark;
  themeApplied = true;
  if (!visible) {
    apply();
    return;
  }
  const run = async () => {
    root.classList.add("theme-switching");
    apply();
    // Lets React commit the store change before transitions come back.
    await new Promise((r) => setTimeout(r, 0));
    void root.offsetHeight;
    root.classList.remove("theme-switching");
  };
  const reduce = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  if (typeof document.startViewTransition === "function" && !reduce) document.startViewTransition(run);
  else void run();
}

function applyTheme(mode: ThemeMode, dark: boolean) {
  document.documentElement.classList.toggle("dark", dark);
  // followsSystem: in system mode the native appearance must stay unpinned —
  // pinning feeds back into prefers-color-scheme and would freeze "System"
  // on the pinned value (real OS theme only re-detected after restart).
  setWindowTheme(dark, mode === "system", "--c-sidebar").catch(() => {});
}

interface AppState {
  accounts: Account[];
  selectedAccountId: string | null;
  setAccounts: (accounts: Account[]) => void;
  setSelectedAccountId: (id: string | null) => void;

  folders: Folder[];
  selectedFolderId: string | null;
  setFolders: (folders: Folder[]) => void;
  setSelectedFolderId: (id: string | null) => void;

  mails: Mail[];
  selectedMailId: string | null;
  folderSelection: Record<string, string>;
  selectedMailIndex: number;
  activeFilter: MailFilter;
  showAllInboxes: boolean;
  activeCombinedFolder: string | null;
  activeCategory: string | null;
  setMails: (mails: Mail[] | ((prev: Mail[]) => Mail[])) => void;
  setSelectedMailId: (id: string | null) => void;
  setSelectedMailIndex: (index: number) => void;
  setActiveFilter: (filter: MailFilter) => void;
  setShowAllInboxes: (show: boolean) => void;
  setActiveCombinedFolder: (folderType: string | null) => void;
  setActiveCategory: (category: string | null) => void;
  openCategory: (category: string, inboxFolderId: string | null, accountId?: string) => void;
  // Shared by the notification-clicked handler (App.tsx) and LinkedMails — jumps to
  // a specific mail on a specific account, clearing every other exclusive view state.
  openMailById: (accountId: string, mailId: string, folderId?: string | null) => void;
  // Set by openMailById: an externally opened mail (task link, notification) may sit
  // beyond the folder's first page, so MailList must not validate it away.
  pinnedMailId: string | null;

  folderFilter: FolderFilter;
  setFolderFilter: (f: FolderFilter) => void;

  selectedMailIds: Set<string>;
  multiSelectMode: boolean;
  lastSelectedMailId: string | null;
  toggleMailSelection: (mailId: string) => void;
  selectMailRange: (toMailId: string, visibleMails: Mail[]) => void;
  setSelectionSpan: (ids: string[], anchorId: string) => void;
  selectAllMails: (mailIds: string[]) => void;
  clearSelection: () => void;
  setLastSelectedMailId: (id: string | null) => void;

  // Animation coordination: rows sweeping out of the mail list. Empty at rest;
  // one id for a single delete, the whole selection for a bulk one.
  pendingRemoveIds: string[];
  setPendingRemoveIds: (ids: string[]) => void;
  // Mails whose move the server has not confirmed: the cache still holds them.
  unconfirmedMoveIds: string[];
  holdMovedMails: (ids: string[]) => void;
  releaseMovedMails: (ids: string[]) => void;

  syncProgress: Record<string, SyncProgress>;
  setSyncProgress: (accountId: string, progress: SyncProgress | null) => void;
  /** Until then the sync line shows every account at once, not only syncs past the push threshold. */
  syncRevealUntil: number;
  revealSyncLine: () => void;

  backfillProgress: Record<string, BackfillProgress>;
  setBackfillProgress: (accountId: string, progress: BackfillProgress | null) => void;

  licenseInfo: LicenseInfo | null;
  setLicenseInfo: (info: LicenseInfo | null) => void;

  showSnoozed: boolean;
  setShowSnoozed: (show: boolean) => void;

  showScheduled: boolean;
  setShowScheduled: (show: boolean) => void;

  showAttachmentBrowser: boolean;
  setShowAttachmentBrowser: (show: boolean) => void;

  showMailboxCheck: boolean;
  setShowMailboxCheck: (show: boolean) => void;

  showTasks: boolean;
  setShowTasks: (show: boolean) => void;

  showAssigned: boolean;
  setShowAssigned: (show: boolean) => void;
  tasksViewMode: TasksViewMode;
  setTasksViewMode: (mode: TasksViewMode) => void;
  openTaskId: string | null;
  setOpenTaskId: (id: string | null) => void;
  // Reminder click ("task-open" event): open the Tasks view and its drawer in one go.
  openTaskById: (id: string) => void;
  // One-shot flag raised by the command palette: the title bar opens the QuickAdd
  // popover on it and QuickAdd's input clears it, so a later ordinary open of the
  // same (possibly remounted) row doesn't steal focus again.
  quickAddFocusRequested: boolean;
  requestQuickAddFocus: () => void;
  consumeQuickAddFocus: () => void;
  showCalendar: boolean;
  setShowCalendar: (show: boolean) => void;
  calendarView: CalendarViewKind;
  setCalendarView: (view: CalendarViewKind) => void;
  /** Local date (YYYY-MM-DD) the calendar views are anchored on. */
  calendarAnchor: string;
  setCalendarAnchor: (date: string) => void;
  eventEditor: EventEditorTarget | null;
  setEventEditor: (target: EventEditorTarget | null) => void;
  openEventById: (eventId: string, occurrenceKey: string | null, anchorDate?: string) => void;
  openNewEvent: (draft: EventDraft) => void;
  agendaRailOpen: boolean;
  setAgendaRailOpen: (open: boolean) => void;
  showTasksInCalendar: boolean;
  setShowTasksInCalendar: (show: boolean) => void;

  showAccountWizard: boolean;
  setShowAccountWizard: (show: boolean) => void;
  showSettings: boolean;
  setShowSettings: (show: boolean) => void;
  settingsAccountId: string | null;
  openAccountSettings: (accountId: string) => void;
  settingsLastTab: string;
  setSettingsLastTab: (tab: string) => void;
  settingsTargetTab: string | null;
  setSettingsTargetTab: (tab: string | null) => void;

  mailExport: MailExportState;
  setMailExport: (patch: Partial<MailExportState>) => void;
  mailExportPreselect: string | null;
  openMailExport: (accountId: string | null) => void;

  searchQuery: string;
  searchOpen: boolean;
  setSearchQuery: (query: string) => void;
  setSearchOpen: (open: boolean) => void;

  composeOpen: boolean;
  composeMode: ComposeMode;
  composeMail: Mail | null;
  composeMailtoParams: MailtoParams | null;
  composeAiReplyText: string | null;
  composeSnapshot: ComposeSnapshot | null;
  openCompose: (mode: ComposeMode, mail?: Mail | null, aiReplyText?: string | null) => void;
  openMailto: (url: string) => void;
  closeCompose: () => void;
  restoreComposeSnapshot: (mode: ComposeMode, mail: Mail | null, snapshot: ComposeSnapshot) => void;

  undoSend: UndoSendState;
  startUndoSend: (request: SendMailRequest, mode: ComposeMode, mail: Mail | null, snapshot: ComposeSnapshot) => void;
  cancelUndoSend: () => void;
  clearUndoSend: () => void;

  sidebarCollapsed: boolean;
  toggleSidebar: () => void;
  accountExpandedStates: Record<string, boolean>;
  toggleAccountExpanded: (accountId: string) => void;
  sidebarFolds: SidebarFolds;
  toggleSidebarFold: (key: string, openByDefault: boolean) => void;

  themeMode: ThemeMode;
  darkMode: boolean;
  setThemeMode: (mode: ThemeMode) => void;
  /** A user's choice: applies it and stores it in the app settings, unlike
   *  setThemeMode, which the boot path and the settings sync call. */
  chooseThemeMode: (mode: ThemeMode) => void;
  chooseMailSort: (sort: MailSort) => void;

  updateAvailable: Update | null;
  setUpdateAvailable: (update: Update | null) => void;

  appSettings: AppSettings;
  /** False until the database values replaced the defaults below. */
  appSettingsLoaded: boolean;
  setAppSettings: (settings: AppSettings) => void;

  systemAccentHex: string | null;
  setSystemAccentHex: (hex: string | null) => void;

  networkStatus: NetworkStatus;
  setNetworkStatus: (status: NetworkStatus) => void;

  trackersBlockedCount: number;
  incrementTrackersBlocked: (n: number) => void;
  resetTrackersBlocked: () => void;

  toasts: ToastData[];
  addToast: (type: ToastType, title: string, message?: string, duration?: number, action?: ToastAction, sticky?: boolean) => void;
  removeToast: (id: string) => void;
}

const initialThemeMode = getStoredThemeMode();
// Before the first render, so the first frame already has the right theme. index.html's
// boot background has done its job by now and must not outlive a later theme switch.
document.documentElement.classList.toggle("dark", resolveTheme(initialThemeMode));
delete document.documentElement.dataset.boot;

export const useAppStore = create<AppState>((set, get) => ({
  accounts: [],
  selectedAccountId: null,
  setAccounts: (accounts) => set({ accounts }),
  setSelectedAccountId: (selectedAccountId) => set({ selectedAccountId }),

  folders: [],
  selectedFolderId: null,
  setFolders: (folders) => set({ folders }),
  // Restores the folder's remembered selection instead of leaving the previous folder's mail selected.
  setSelectedFolderId: (selectedFolderId) => set((state) => ({
    selectedFolderId,
    selectedMailId: selectedFolderId ? state.folderSelection[selectedFolderId] ?? null : null,
    selectedMailIndex: -1,
    activeCategory: null,
    showSnoozed: false, showScheduled: false, showAttachmentBrowser: false, showMailboxCheck: false, showTasks: false, showCalendar: false, showAssigned: false,
    folderFilter: "all", selectedMailIds: new Set(), multiSelectMode: false, lastSelectedMailId: null,
  })),

  mails: [],
  selectedMailId: null,
  folderSelection: {} as Record<string, string>,
  selectedMailIndex: -1,
  activeFilter: null,
  showAllInboxes: false,
  activeCombinedFolder: null,
  setMails: (mails) => set((state) => ({
    mails: typeof mails === "function" ? mails(state.mails) : mails,
  })),
  pinnedMailId: null,
  setSelectedMailId: (selectedMailId) => set((state) => {
    let folderSelection = state.folderSelection;
    if (state.selectedFolderId) {
      if (selectedMailId) {
        folderSelection = { ...folderSelection, [state.selectedFolderId]: selectedMailId };
      } else if (state.selectedFolderId in folderSelection) {
        // Purge on clear so a since-moved mail (e.g. trashed) isn't restored into this folder later.
        folderSelection = { ...folderSelection };
        delete folderSelection[state.selectedFolderId];
      }
    }
    return {
      selectedMailId,
      pinnedMailId: state.pinnedMailId === selectedMailId ? state.pinnedMailId : null,
      selectedMailIds: new Set(),
      multiSelectMode: false,
      lastSelectedMailId: selectedMailId,
      folderSelection,
    };
  }),
  setSelectedMailIndex: (selectedMailIndex) => set({ selectedMailIndex }),
  setActiveFilter: (activeFilter) => set((state) => ({
    activeFilter,
    // Only clear selectedFolderId when setting a filter, not when clearing it
    selectedFolderId: activeFilter ? null : state.selectedFolderId,
    selectedMailId: null,
    selectedMailIndex: -1,
    showAllInboxes: false,
    activeCombinedFolder: null,
    activeCategory: null,
    showSnoozed: false,
    showScheduled: false,
    showAttachmentBrowser: false, showMailboxCheck: false,
    showTasks: false, showCalendar: false,
    showAssigned: false,
    folderFilter: "all",
    selectedMailIds: new Set(),
    multiSelectMode: false,
    lastSelectedMailId: null,
  })),
  setShowAllInboxes: (showAllInboxes) => set({ showAllInboxes, showSnoozed: false, showScheduled: false, showAttachmentBrowser: false, showMailboxCheck: false, showTasks: false, showCalendar: false, showAssigned: false, selectedFolderId: null, activeFilter: null, activeCombinedFolder: null, activeCategory: null, selectedMailId: null, selectedMailIndex: -1, folderFilter: "all", selectedMailIds: new Set(), multiSelectMode: false, lastSelectedMailId: null }),
  setActiveCombinedFolder: (activeCombinedFolder) => set({ activeCombinedFolder, showAllInboxes: false, showSnoozed: false, showScheduled: false, showAttachmentBrowser: false, showMailboxCheck: false, showTasks: false, showCalendar: false, showAssigned: false, selectedFolderId: null, activeFilter: null, activeCategory: null, selectedMailId: null, selectedMailIndex: -1, folderFilter: "all", selectedMailIds: new Set(), multiSelectMode: false, lastSelectedMailId: null }),
  activeCategory: null,
  setActiveCategory: (activeCategory) => set({ activeCategory, showSnoozed: false, showScheduled: false, showAttachmentBrowser: false, showMailboxCheck: false, showTasks: false, showCalendar: false, showAssigned: false, selectedMailId: null, selectedMailIndex: -1, folderFilter: "all", selectedMailIds: new Set(), multiSelectMode: false, lastSelectedMailId: null }),
  openCategory: (category, inboxFolderId, accountId) => set({ ...(accountId ? { selectedAccountId: accountId } : {}), ...(inboxFolderId === null ? { showAllInboxes: true, selectedFolderId: null } : { showAllInboxes: false, selectedFolderId: inboxFolderId }), showSnoozed: false, showScheduled: false, showAttachmentBrowser: false, showMailboxCheck: false, showTasks: false, showCalendar: false, showAssigned: false, activeFilter: null, activeCombinedFolder: null, activeCategory: category, selectedMailId: null, selectedMailIndex: -1, folderFilter: "all", selectedMailIds: new Set(), multiSelectMode: false, lastSelectedMailId: null }),
  openMailById: (accountId, mailId, folderId = null) => set({
    selectedAccountId: accountId,
    showAllInboxes: false,
    activeCombinedFolder: null,
    activeFilter: null,
    activeCategory: null,
    showSnoozed: false,
    showScheduled: false,
    showAttachmentBrowser: false, showMailboxCheck: false,
    showTasks: false, showCalendar: false,
    showAssigned: false,
    selectedFolderId: folderId,
    selectedMailId: mailId,
    pinnedMailId: mailId,
    selectedMailIndex: -1,
    folderFilter: "all",
    selectedMailIds: new Set(),
    multiSelectMode: false,
    lastSelectedMailId: null,
  }),

  folderFilter: "all" as FolderFilter,
  setFolderFilter: (folderFilter) => set({ folderFilter }),

  selectedMailIds: new Set<string>(),
  multiSelectMode: false,
  lastSelectedMailId: null,
  toggleMailSelection: (mailId) => set((state) => {
    const next = new Set(state.selectedMailIds);
    if (next.has(mailId)) {
      next.delete(mailId);
    } else {
      next.add(mailId);
    }
    return {
      selectedMailIds: next,
      multiSelectMode: next.size > 0,
      lastSelectedMailId: next.has(mailId) ? mailId : state.lastSelectedMailId,
    };
  }),
  selectMailRange: (toMailId, visibleMails) => set((state) => {
    const fromId = state.lastSelectedMailId;
    const fromIdx = fromId ? visibleMails.findIndex((m) => m.id === fromId) : -1;
    const toIdx = visibleMails.findIndex((m) => m.id === toMailId);
    if (toIdx === -1) return {};
    if (fromIdx === -1) {
      const next = new Set(state.selectedMailIds);
      next.add(toMailId);
      return { selectedMailIds: next, multiSelectMode: true, lastSelectedMailId: toMailId };
    }
    const start = Math.min(fromIdx, toIdx);
    const end = Math.max(fromIdx, toIdx);
    const next = new Set(state.selectedMailIds);
    for (let i = start; i <= end; i++) {
      next.add(visibleMails[i].id);
    }
    return { selectedMailIds: next, multiSelectMode: true };
  }),
  // Keyboard ranges replace the selection (a range shrinks again when the
  // cursor walks back), unlike shift-click which adds to it.
  setSelectionSpan: (ids, anchorId) => set({
    selectedMailIds: new Set(ids),
    multiSelectMode: ids.length > 0,
    lastSelectedMailId: anchorId,
  }),
  selectAllMails: (mailIds) => set({
    selectedMailIds: new Set(mailIds),
    multiSelectMode: mailIds.length > 0,
    lastSelectedMailId: null,
  }),
  clearSelection: () => set({
    selectedMailIds: new Set<string>(),
    multiSelectMode: false,
    lastSelectedMailId: null,
  }),
  setLastSelectedMailId: (lastSelectedMailId) => set({ lastSelectedMailId }),

  // Animation coordination
  pendingRemoveIds: [],
  setPendingRemoveIds: (pendingRemoveIds) => set({ pendingRemoveIds }),
  unconfirmedMoveIds: [],
  holdMovedMails: (ids) => set((state) => ({ unconfirmedMoveIds: [...state.unconfirmedMoveIds, ...ids] })),
  releaseMovedMails: (ids) => set((state) => ({
    unconfirmedMoveIds: state.unconfirmedMoveIds.filter((id) => !ids.includes(id)),
  })),

  syncProgress: {},
  setSyncProgress: (accountId, progress) =>
    set((state) => {
      const next = { ...state.syncProgress };
      if (progress) {
        next[accountId] = progress;
      } else {
        delete next[accountId];
      }
      return { syncProgress: next };
    }),
  syncRevealUntil: 0,
  revealSyncLine: () => set({ syncRevealUntil: performance.now() + REVEAL_WINDOW_MS }),

  backfillProgress: {},
  setBackfillProgress: (accountId, progress) =>
    set((state) => {
      const next = { ...state.backfillProgress };
      if (progress) {
        next[accountId] = progress;
      } else {
        delete next[accountId];
      }
      return { backfillProgress: next };
    }),

  licenseInfo: null,
  setLicenseInfo: (licenseInfo) => set({ licenseInfo }),

  showSnoozed: false,
  setShowSnoozed: (showSnoozed) => set({ showSnoozed, showScheduled: false, showAttachmentBrowser: false, showMailboxCheck: false, showTasks: false, showCalendar: false, showAssigned: false, showAllInboxes: false, selectedFolderId: null, activeFilter: null, activeCombinedFolder: null, activeCategory: null, selectedMailId: null, selectedMailIndex: -1, folderFilter: "all", selectedMailIds: new Set(), multiSelectMode: false, lastSelectedMailId: null }),

  showScheduled: false,
  setShowScheduled: (showScheduled) => set({ showScheduled, showSnoozed: false, showAttachmentBrowser: false, showMailboxCheck: false, showTasks: false, showCalendar: false, showAssigned: false, showAllInboxes: false, selectedFolderId: null, activeFilter: null, activeCombinedFolder: null, activeCategory: null, selectedMailId: null, selectedMailIndex: -1, folderFilter: "all", selectedMailIds: new Set(), multiSelectMode: false, lastSelectedMailId: null }),

  showAttachmentBrowser: false, showMailboxCheck: false,
  setShowAttachmentBrowser: (showAttachmentBrowser) => set({ showAttachmentBrowser, showMailboxCheck: false, showSnoozed: false, showScheduled: false, showTasks: false, showCalendar: false, showAssigned: false, showAllInboxes: false, selectedFolderId: null, activeFilter: null, activeCombinedFolder: null, activeCategory: null, selectedMailId: null, selectedMailIndex: -1, folderFilter: "all", selectedMailIds: new Set(), multiSelectMode: false, lastSelectedMailId: null }),
  setShowMailboxCheck: (showMailboxCheck) => set({ showMailboxCheck, showAttachmentBrowser: false, showSnoozed: false, showScheduled: false, showTasks: false, showCalendar: false, showAssigned: false, showAllInboxes: false, selectedFolderId: null, activeFilter: null, activeCombinedFolder: null, activeCategory: null, selectedMailId: null, selectedMailIndex: -1, folderFilter: "all", selectedMailIds: new Set(), multiSelectMode: false, lastSelectedMailId: null }),

  showTasks: false, showCalendar: false,
  setShowTasks: (showTasks) => set({ showTasks, showCalendar: false, showSnoozed: false, showScheduled: false, showAttachmentBrowser: false, showMailboxCheck: false, showAssigned: false, showAllInboxes: false, selectedFolderId: null, activeFilter: null, activeCombinedFolder: null, activeCategory: null, selectedMailId: null, selectedMailIndex: -1, folderFilter: "all", selectedMailIds: new Set(), multiSelectMode: false, lastSelectedMailId: null }),
  showAssigned: false,
  setShowAssigned: (showAssigned) => set({ showAssigned, showSnoozed: false, showScheduled: false, showAttachmentBrowser: false, showMailboxCheck: false, showTasks: false, showCalendar: false, showAllInboxes: false, selectedFolderId: null, activeFilter: null, activeCombinedFolder: null, activeCategory: null, selectedMailId: null, selectedMailIndex: -1, folderFilter: "all", selectedMailIds: new Set(), multiSelectMode: false, lastSelectedMailId: null }),
  tasksViewMode: getStoredTasksViewMode(),
  setTasksViewMode: (tasksViewMode) => {
    try { localStorage.setItem("prudii-tasks-view-mode", tasksViewMode); } catch { /* private-mode storage may reject writes */ }
    set({ tasksViewMode });
  },
  openTaskId: null,
  setOpenTaskId: (openTaskId) => set({ openTaskId }),
  openTaskById: (id) => set({ openTaskId: id, showTasks: true, showCalendar: false, showSnoozed: false, showScheduled: false, showAttachmentBrowser: false, showMailboxCheck: false, showAssigned: false, showAllInboxes: false, selectedFolderId: null, activeFilter: null, activeCombinedFolder: null, activeCategory: null, selectedMailId: null, selectedMailIndex: -1, folderFilter: "all", selectedMailIds: new Set(), multiSelectMode: false, lastSelectedMailId: null }),
  quickAddFocusRequested: false,
  requestQuickAddFocus: () => set({ quickAddFocusRequested: true }),
  consumeQuickAddFocus: () => set({ quickAddFocusRequested: false }),
  setShowCalendar: (showCalendar) => set({ ...exclusiveViewReset(), showCalendar }),
  calendarView: getStoredCalendarView(),
  setCalendarView: (calendarView) => {
    storeValue("prudii-calendar-view", calendarView);
    set({ calendarView });
  },
  calendarAnchor: isoDate(new Date()),
  setCalendarAnchor: (calendarAnchor) => set({ calendarAnchor }),
  eventEditor: null,
  setEventEditor: (eventEditor) => set({ eventEditor }),
  openEventById: (eventId, occurrenceKey, anchorDate) =>
    set((s) => ({
      ...exclusiveViewReset(),
      showCalendar: true,
      calendarAnchor: anchorDate ?? s.calendarAnchor,
      eventEditor: { mode: "edit", eventId, occurrenceKey },
    })),
  openNewEvent: (draft) =>
    set({
      ...exclusiveViewReset(),
      showCalendar: true,
      calendarAnchor: draft.times.all_day ? draft.times.start : isoDate(new Date(draft.times.start)),
      eventEditor: { mode: "new", draft },
    }),
  agendaRailOpen: getStoredFlag("prudii-agenda-rail", false),
  setAgendaRailOpen: (agendaRailOpen) => {
    storeValue("prudii-agenda-rail", String(agendaRailOpen));
    set({ agendaRailOpen });
  },
  showTasksInCalendar: getStoredFlag("prudii-calendar-tasks", true),
  setShowTasksInCalendar: (showTasksInCalendar) => {
    storeValue("prudii-calendar-tasks", String(showTasksInCalendar));
    set({ showTasksInCalendar });
  },

  showAccountWizard: false,
  setShowAccountWizard: (showAccountWizard) => set({ showAccountWizard }),
  showSettings: false,
  setShowSettings: (showSettings) => set({ showSettings }),
  settingsAccountId: null,
  openAccountSettings: (settingsAccountId) => set({ showSettings: true, settingsAccountId }),
  settingsLastTab: "general",
  setSettingsLastTab: (settingsLastTab) => set({ settingsLastTab }),
  settingsTargetTab: null,
  setSettingsTargetTab: (settingsTargetTab) => set({ settingsTargetTab }),

  mailExport: { running: false, progress: null, result: null },
  setMailExport: (patch) => set((state) => ({ mailExport: { ...state.mailExport, ...patch } })),
  mailExportPreselect: null,
  openMailExport: (accountId) => set({ showSettings: true, settingsLastTab: "backup", mailExportPreselect: accountId }),

  searchQuery: "",
  searchOpen: false,
  setSearchQuery: (searchQuery) => set({ searchQuery }),
  setSearchOpen: (searchOpen) => set(searchOpen ? { searchOpen } : { searchOpen, searchQuery: "" }),

  composeOpen: false,
  composeMode: "new" as ComposeMode,
  composeMail: null,
  composeMailtoParams: null,
  composeAiReplyText: null,
  composeSnapshot: null,
  openCompose: (mode, mail = null, aiReplyText = null) => set({ composeOpen: true, composeMode: mode, composeMail: mail, composeMailtoParams: null, composeAiReplyText: aiReplyText, composeSnapshot: null }),
  openMailto: (url) => set({ composeOpen: true, composeMode: "new" as ComposeMode, composeMail: null, composeMailtoParams: parseMailtoUrl(url), composeAiReplyText: null, composeSnapshot: null }),
  closeCompose: () => set({ composeOpen: false, composeMail: null, composeMailtoParams: null, composeAiReplyText: null, composeSnapshot: null }),
  restoreComposeSnapshot: (mode, mail, snapshot) => set({
    composeOpen: true,
    composeMode: mode,
    composeMail: mail,
    composeMailtoParams: null,
    composeAiReplyText: null,
    composeSnapshot: snapshot,
  }),

  // composeSnapshot here backs only the pending send; a compose opened meanwhile must not inherit it.
  undoSend: { active: false, request: null, composeMode: "new" as ComposeMode, composeMail: null, composeSnapshot: null },
  startUndoSend: (request, mode, mail, snapshot) => set({
    composeOpen: false,
    composeMail: null,
    undoSend: { active: true, request, composeMode: mode, composeMail: mail, composeSnapshot: snapshot },
  }),
  cancelUndoSend: () => set((state) => ({
    composeOpen: true,
    composeMode: state.undoSend.composeMode,
    composeMail: state.undoSend.composeMail,
    composeMailtoParams: null,
    composeAiReplyText: null,
    composeSnapshot: state.undoSend.composeSnapshot,
    undoSend: { active: false, request: null, composeMode: "new" as ComposeMode, composeMail: null, composeSnapshot: null },
  })),
  clearUndoSend: () => set({
    undoSend: { active: false, request: null, composeMode: "new" as ComposeMode, composeMail: null, composeSnapshot: null },
  }),

  sidebarCollapsed: localStorage.getItem("prudii-sidebar-collapsed") === "true",
  toggleSidebar: () => set((state) => {
    const next = !state.sidebarCollapsed;
    localStorage.setItem("prudii-sidebar-collapsed", String(next));
    return { sidebarCollapsed: next };
  }),
  accountExpandedStates: (() => {
    try { return JSON.parse(localStorage.getItem("prudii-account-expanded") || "{}"); } catch { return {}; }
  })(),
  toggleAccountExpanded: (accountId) => set((state) => {
    const current = state.accountExpandedStates[accountId] ?? true;
    const next = { ...state.accountExpandedStates, [accountId]: !current };
    localStorage.setItem("prudii-account-expanded", JSON.stringify(next));
    return { accountExpandedStates: next };
  }),
  sidebarFolds: (() => {
    try { return readFolds(localStorage.getItem(SIDEBAR_FOLDS_KEY)); } catch { return {}; }
  })(),
  toggleSidebarFold: (key, openByDefault) => set((state) => {
    const next = toggleFold(state.sidebarFolds, key, openByDefault);
    storeValue(SIDEBAR_FOLDS_KEY, JSON.stringify(next));
    return { sidebarFolds: next };
  }),

  themeMode: initialThemeMode,
  darkMode: resolveTheme(initialThemeMode),
  setThemeMode: (mode) => {
    localStorage.setItem("prudii-theme-mode", mode);
    const dark = resolveTheme(mode);
    switchTheme(dark, () => {
      applyTheme(mode, dark);
      set({ themeMode: mode, darkMode: dark });
    });
  },
  chooseMailSort: (sort) => {
    const next = { ...get().appSettings, mail_sort: sort };
    set({ appSettings: next });
    if (!get().appSettingsLoaded) return;
    updateAppSettings(next).catch(() => {});
  },
  chooseThemeMode: (mode) => {
    get().setThemeMode(mode);
    // Before the settings are loaded, persisting would overwrite the database
    // with the defaults; the next start would then still win with its value.
    if (!get().appSettingsLoaded) return;
    const persisted = { ...get().appSettings, theme_mode: mode };
    updateAppSettings(persisted)
      .then(() => set({ appSettings: persisted }))
      .catch(() => { /* localStorage keeps the value; the next settings save catches up */ });
  },

  updateAvailable: null,
  setUpdateAvailable: (update) => {
    const prev = get().updateAvailable;
    if (prev && prev !== update) { void prev.close(); }
    set({ updateAvailable: update });
  },

  appSettings: {
    launch_on_startup: false,
    show_in_tray: true,
    use_24h_clock: prefers24HourClock(),
    show_all_unread_counts: false,
    show_cleanup_counts: true,
    show_starred_count: false,
    notifications_enabled: true,
    notification_sound: true,
    language: "system",
    density: "comfortable",
    accent_color: "terracotta",
    ai_enabled: false,
    ollama_url: "http://localhost:11434",
    ai_model: "",
    undo_send_delay: 5,
    theme_mode: "system",
    transparent_sidebar: true,
    strip_tracking_params: true,
    use_system_font: false,
    compose_font: "prudii",
    compose_font_size: 11,
    mail_sort: "date_desc",
    thread_view: "classic",
    sorting_enabled: true,
    hidden_categories: [],
    hide_starred_in_inbox: false,
    compose_docked: false,
    mail_text_size: 100,
    seasons_enabled: false,
    seasons_mode: "auto",
    seasons_intensity: "normal",
    seasons_pointer: true,
    seasons_sidebar_object: true,
    seasons_send_plane: true,
    seasons_empty_scene: true,
    seasons_occasions: true,
    seasons_folder_hats: true,
  },
  appSettingsLoaded: false,
  setAppSettings: (appSettings) => {
    const category = get().activeCategory;
    const categoryGone = category !== null && (!appSettings.sorting_enabled || appSettings.hidden_categories.includes(category));
    set({ appSettings, appSettingsLoaded: true, ...(categoryGone ? { activeCategory: null, selectedMailId: null, selectedMailIndex: -1 } : {}) });
  },

  systemAccentHex: null,
  setSystemAccentHex: (hex) => set({ systemAccentHex: hex }),

  networkStatus: navigator.onLine ? "online" : "offline",
  setNetworkStatus: (status) => set({ networkStatus: status }),

  trackersBlockedCount: 0,
  incrementTrackersBlocked: (n) => set((state) => ({ trackersBlockedCount: state.trackersBlockedCount + n })),
  resetTrackersBlocked: () => set({ trackersBlockedCount: 0 }),

  toasts: [],
  addToast: (type, title, message, duration, action, sticky) => {
    const id = `toast-${Date.now()}-${Math.random()}`;
    const toast: ToastData = { id, type, title, message, duration, action, sticky };
    set((state) => ({ toasts: [...state.toasts, toast] }));
  },
  removeToast: (id) => {
    set((state) => ({ toasts: state.toasts.filter((t) => t.id !== id) }));
  },
}));
