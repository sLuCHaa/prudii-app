import { Fragment, useEffect, useState, useRef } from "react";
import { CategorySidebarEntries } from "../categories/CategorySidebarEntries";
import { createPortal } from "react-dom";
import { FileText, AlertOctagon, Folder, Plus, ChevronDown, ChevronRight, FolderPlus, Download, Pencil, HardDrive, Cloud, X, Check, Clock, CalendarClock, PanelLeftClose, PanelLeftOpen, AlertCircle, Palette, RefreshCw, RotateCcw, Settings, UserCheck, Archive, Flag, Inbox, Send, Star, StarIcon, Trash2, TrashIcon } from "../icons";
import { InboxIcon } from "../seasons/FolderHat";
import gsap from "gsap";
import { prefersReducedMotion } from "../motion/tokens";
import { DROP_FLIGHT_MS, noteDropTarget } from "../motion/dropFlight";
import { useAppStore, type MailFilter } from "../../stores/appStore";
import { useAccounts, useFolders, prefetchFolderMails, useStarredCount } from "../../hooks/useAccounts";
import { parseMailSort } from "../../lib/mailSort";
import { useSyncAccount, useSyncAll } from "../../hooks/useSync";
import { useRemoveAccount } from "../../hooks/useRemoveAccount";
import { useTeamSnapshot, useTeamAssignments } from "../../hooks/useTeam";
import { holdUntilMoved, invalidateMailListQueries } from "../../lib/mailQueries";
import { cleanupCount, formatCleanupCount, isCleanupFolder } from "../../lib/cleanupCount";
import { openAssignedTo } from "../../lib/team";
import { TeamSection } from "./TeamSection";
import { ComposeButton } from "../compose/ComposeButton";
import { ThemeToggle } from "../ui/ThemeToggle";
import { AnimatedSyncButton } from "../ui/AnimatedSyncButton";
import { Scroller } from "../ui/Scroller";
import { Button, IconButton } from "../ui/Button";
import { CardButton } from "../ui/TabButton";
import { useDialog } from "../ui/DialogProvider";
import { ContextMenu } from "../ui/ContextMenu";
import type { MenuEntry } from "../../lib/menuModel";
import { SidebarAmbient } from "./SidebarAmbient";
import { MailExportProgress } from "./MailExportProgress";
import { Collapse } from "../motion/Collapse";
import { requestMailSweep, SWEEP_DURATION_MS } from "../motion/sweepMails";
import { createFolder, deleteFolder, renameFolder, updateFolderColor, moveMail, emptyTrash, emptySpam, prefetchFolder, countFolderMails, countCombinedFolderMails, emptyAllTrash, emptyAllSpam, countSnoozedMails, listScheduledMails, forceResyncAccount, syncFolder } from "../../lib/tauri";
import { useQueryClient } from "@tanstack/react-query";
import type { FolderType, Account as AccountType, Folder as FolderT, MailFlag } from "../../types";
import { MAIL_FLAG_COLORS } from "../../types";
import { useTranslation } from "react-i18next";
import { toastError, causeMessage } from "../../lib/errorToast";
import { syncFolderLine, syncStatusKey } from "../../lib/syncProgress";
import { lineChip, linePercentShown, lineSegments, type LineSegment } from "../../lib/syncLine";
import { SyncLineContext, useSyncLine, useSyncLineSource } from "../../hooks/useSyncLine";
import { isMailDrag, readMailDrag } from "../../lib/mailDrag";
import { Tooltip } from "../ui/Tooltip";
import { SidebarTools } from "./SidebarTools";
import { SeasonSlot } from "../seasons/SeasonSlot";
import { takesCopy } from "../../lib/moveTargets";
import { copyToOtherAccount } from "../../lib/copyMail";
import { useMailDeleteGuard } from "../../hooks/useMailDeleteGuard";
import { withServerDeleteWarning } from "../../lib/pop3Delete";
import { accountCategoriesStartOpen, categoriesFoldKey, isFoldOpen, ownFoldersFoldKey, splitFolders } from "../../lib/sidebarFolds";
import { visibleCategories } from "../../lib/categories";

// Throttles on-demand syncs of Gmail's "All Mail" archive folder (excluded from
// routine sync) so opening it repeatedly doesn't re-trigger a full folder sync.
const lastArchiveSync = new Map<string, number>();
const ARCHIVE_SYNC_THROTTLE_MS = 5 * 60 * 1000;

/** The light edge: one segment per syncing account, in that account's colour. */
function SyncEdge({ accounts, className = "" }: { accounts: AccountType[]; className?: string }) {
  const { state, now } = useSyncLine();
  const segments = lineSegments(state, accounts.map((a) => a.id), now);
  // The last segments stay rendered while the edge fades out instead of blinking away.
  const lastSegments = useRef<LineSegment[]>([]);
  if (segments.length > 0) lastSegments.current = segments;
  const shown = segments.length > 0 ? segments : lastSegments.current;
  const colors = new Map(accounts.map((a) => [a.id, a.color]));
  return (
    <div aria-hidden="true" className={`sync-edge ${segments.length > 0 ? "is-on" : ""} ${className}`}>
      {shown.map((s) => (
        <span
          key={s.accountId}
          className={`sync-seg ${s.state === "running" && s.percent === null ? "indeterminate" : ""}`}
          data-state={s.state}
          style={{ "--seg": colors.get(s.accountId) ?? "var(--c-accent)" } as React.CSSProperties}
        >
          <i style={s.percent !== null ? { width: `${s.percent}%` } : undefined} />
        </span>
      ))}
    </div>
  );
}

/** A light sweep runs over the wordmark whenever a sync brings new mail. */
function SidebarTitle() {
  const { sweepKey } = useSyncLine();
  const [sweeping, setSweeping] = useState(false);
  useEffect(() => {
    if (sweepKey > 0 && !prefersReducedMotion()) setSweeping(true);
  }, [sweepKey]);
  return (
    <h1
      key={sweepKey}
      className={`text-lg font-bold text-text tracking-tight ${sweeping ? "title-sweep" : ""}`}
      onAnimationEnd={() => setSweeping(false)}
    >
      Prudii Mail
    </h1>
  );
}

const FOLDER_ICONS: Record<FolderType, React.ReactNode> = {
  inbox: <InboxIcon />,
  sent: <Send className="w-4 h-4" />,
  drafts: <FileText className="w-4 h-4" />,
  trash: <TrashIcon size={16} />,
  spam: <AlertOctagon className="w-4 h-4" />,
  archive: <Archive className="w-4 h-4" />,
  custom: <Folder className="w-4 h-4" />,
};

const FOLDER_COLORS = [
  { id: "", nameKey: "folderColors.none", bg: "transparent" },
  { id: "red", nameKey: "folderColors.red", bg: "#ef4444" },
  { id: "orange", nameKey: "folderColors.orange", bg: "#f97316" },
  { id: "yellow", nameKey: "folderColors.yellow", bg: "#eab308" },
  { id: "green", nameKey: "folderColors.green", bg: "#22c55e" },
  { id: "blue", nameKey: "folderColors.blue", bg: "#3b82f6" },
  { id: "purple", nameKey: "folderColors.purple", bg: "#8b5cf6" },
  { id: "pink", nameKey: "folderColors.pink", bg: "#ec4899" },
  { id: "gray", nameKey: "folderColors.gray", bg: "#6b7280" },
];

function FolderContextMenu({
  folder,
  localOnly,
  position,
  onClose,
  onRename,
  onDelete,
  onColorChange,
  onEmpty,
}: {
  folder: FolderT;
  localOnly: boolean;
  position: { x: number; y: number };
  onClose: () => void;
  onRename: () => void;
  onDelete: () => void;
  onColorChange: (color: string) => void;
  onEmpty: () => void;
}) {
  const { t } = useTranslation();

  const canModify = folder.folder_type === "custom";
  const canEmpty = folder.folder_type === "trash" || folder.folder_type === "spam";

  const colorEntries: MenuEntry[] = FOLDER_COLORS.map((c) => ({
    kind: "item",
    id: `color-${c.id || "none"}`,
    label: t(c.nameKey),
    icon: <span className={`w-3 h-3 rounded-full inline-block ${c.id === "" ? "border border-border-light" : ""}`} style={{ backgroundColor: c.bg }} />,
    selected: (folder.color ?? "") === c.id,
    onSelect: () => onColorChange(c.id),
  }));

  const isLocal = localOnly || folder.is_local;

  const entries: MenuEntry[] = [
    { kind: "header", label: isLocal ? t("folder.localFolder") : t("folder.serverFolder"), icon: isLocal ? <HardDrive className="w-3 h-3" /> : <Cloud className="w-3 h-3" /> },
    { kind: "separator" },
    ...(canEmpty ? [{ kind: "item" as const, id: "empty", label: folder.folder_type === "trash" ? t("folder.emptyTrash") : t("folder.emptySpam"), icon: <Trash2 className="w-4 h-4" />, danger: true, onSelect: onEmpty }, { kind: "separator" as const }] : []),
    { kind: "item", id: "color", label: t("folder.folderColor"), icon: <Palette className="w-4 h-4" />, submenu: colorEntries },
    ...(canModify
      ? [{ kind: "separator" as const },
         { kind: "item" as const, id: "rename", label: t("common.rename"), icon: <Pencil className="w-4 h-4" />, onSelect: onRename },
         { kind: "item" as const, id: "delete", label: t("common.delete"), icon: <Trash2 className="w-4 h-4" />, danger: true, onSelect: onDelete }]
      : [{ kind: "separator" as const }, { kind: "header" as const, label: t("folder.systemFolderHint") }]),
  ];
  return <ContextMenu entries={entries} x={position.x} y={position.y} onClose={onClose} />;
}

function CreateFolderDialog({
  accountId,
  localOnly,
  onClose,
}: {
  accountId: string;
  localOnly: boolean;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const [name, setName] = useState("");
  const [isLocal, setIsLocal] = useState(localOnly);
  const [creating, setCreating] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const queryClient = useQueryClient();
  const inputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    inputRef.current?.focus();
  }, []);

  async function handleCreate() {
    if (!name.trim()) return;
    setCreating(true);
    setError(null);
    try {
      await createFolder(accountId, name.trim(), isLocal);
      queryClient.invalidateQueries({ queryKey: ["folders", accountId] });
      onClose();
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setCreating(false);
    }
  }

  // Portal to <body>: the sidebar root is a positioned element with `isolate`
  // (.glass-sidebar relative isolate), which creates its own stacking context.
  // Rendered in place, this "full-screen" modal would be trapped inside the
  // ~240px sidebar column (and clipped by its overflow-hidden wrapper) instead
  // of covering the viewport. Portaling escapes that stacking context — same
  // as the context menus.
  return createPortal(
    <div
      className="fixed inset-0 modal-backdrop flex items-center justify-center z-50"
      onClick={(e) => { if (e.target === e.currentTarget) onClose(); }}
    >
      <div className="bg-surface rounded-xl p-4 w-80 shadow-lg inset-shadow-edge modal-panel-enter">
        <div className="flex items-center justify-between mb-4">
          <h3 className="text-sm font-semibold text-text">{t("folder.newFolder")}</h3>
          <IconButton
            icon={<X />}
            aria-label={t("common.close")}
            onClick={onClose}
          />
        </div>

        <input
          ref={inputRef}
          type="text"
          value={name}
          onChange={(e) => setName(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") handleCreate();
            if (e.key === "Escape") onClose();
          }}
          placeholder={t("folder.folderName")}
          className="w-full px-3 py-2 rounded-control inset-shadow-field border border-border bg-bg-secondary text-text text-sm mb-3 focus:border-accent"
        />

        {!localOnly && (
          <div className="flex gap-2 mb-4">
            <button
              onClick={() => setIsLocal(false)}
              className={`flex-1 flex items-center justify-center gap-2 px-3 py-2 rounded-lg border text-xs font-medium transition-colors ${
                !isLocal
                  ? "border-accent bg-accent-soft text-accent"
                  : "border-border text-text-secondary hover:bg-hover"
              }`}
            >
              <Cloud className="w-4 h-4" />
              {t("common.server")}
            </button>
            <button
              onClick={() => setIsLocal(true)}
              className={`flex-1 flex items-center justify-center gap-2 px-3 py-2 rounded-lg border text-xs font-medium transition-colors ${
                isLocal
                  ? "border-accent bg-accent-soft text-accent"
                  : "border-border text-text-secondary hover:bg-hover"
              }`}
            >
              <HardDrive className="w-4 h-4" />
              {t("common.localOnly")}
            </button>
          </div>
        )}

        {error && (
          <p className="text-xs text-danger mb-3">{error}</p>
        )}

        <div className="flex gap-2">
          <Button variant="secondary" fullWidth onClick={onClose}>
            {t("common.cancel")}
          </Button>
          <Button
            variant="primary"
            fullWidth
            loading={creating}
            disabled={!name.trim()}
            onClick={handleCreate}
          >
            {t("common.create")}
          </Button>
        </div>
      </div>
    </div>,
    document.body
  );
}

function UnreadBadge({ count, className = "" }: { count: number; className?: string }) {
  const ref = useRef<HTMLSpanElement>(null);
  const prevCount = useRef(count);

  useEffect(() => {
    const prev = prevCount.current;
    prevCount.current = count;
    if (!ref.current || prev === count || prefersReducedMotion()) return;
    // The new number rolls in from where it is heading: up for new mail, down as mail is read.
    gsap.fromTo(ref.current,
      { yPercent: count > prev ? 80 : -80, opacity: 0 },
      { yPercent: 0, opacity: 1, duration: 0.4, ease: "power3.out" }
    );
  }, [count]);

  return (
    <span className={`inline-flex items-center justify-center overflow-hidden min-w-5 h-[18px] px-1.5 rounded-full bg-accent-soft ${className}`}>
      <span ref={ref} className="text-[11px] font-semibold leading-none text-accent-text tabular-nums">
        {count}
      </span>
    </span>
  );
}

export function AccountSection({ account, collapsed }: { account: AccountType; collapsed: boolean }) {
  const { t, i18n } = useTranslation();
  const accountExpandedStates = useAppStore((s) => s.accountExpandedStates);
  const toggleAccountExpanded = useAppStore((s) => s.toggleAccountExpanded);
  const activeCategory = useAppStore((s) => s.activeCategory);
  const expanded = accountExpandedStates[account.id] ?? true;
  const isPop3 = account.incoming_protocol === "pop3";
  const [contextMenu, setContextMenu] = useState<{ folder: FolderT; x: number; y: number } | null>(null);
  const [renamingFolder, setRenamingFolder] = useState<FolderT | null>(null);
  const [renameValue, setRenameValue] = useState("");
  const [showCreateDialog, setShowCreateDialog] = useState(false);
  const [dragOverFolderId, setDragOverFolderId] = useState<string | null>(null);
  const [accountMenu, setAccountMenu] = useState<{ x: number; y: number } | null>(null);
  const folderRefs = useRef<Map<string, HTMLButtonElement>>(new Map());
  const selectedFolderId = useAppStore((s) => s.selectedFolderId);
  const setSelectedFolderId = useAppStore((s) => s.setSelectedFolderId);
  const setSelectedAccountId = useAppStore((s) => s.setSelectedAccountId);
  const setActiveFilter = useAppStore((s) => s.setActiveFilter);
  const appSettings = useAppStore((s) => s.appSettings);
  // Spam and Trash show what is left in them instead of the unread count.
  const showsUnread = (folder: FolderT) =>
    folder.unread_count > 0 &&
    !(appSettings.show_cleanup_counts && isCleanupFolder(folder.folder_type)) &&
    (appSettings.show_all_unread_counts || folder.folder_type === "inbox");
  const syncProgress = useAppStore((s) => s.syncProgress[account.id]);
  const backfillProgress = useAppStore((s) => s.backfillProgress[account.id]);
  const line = useSyncLine();
  const lineEntry = line.state[account.id];
  const trace = lineSegments(line.state, [account.id], line.now)[0] ?? null;
  const lineRunning = trace?.state === "running";
  const chip = lineChip(lineEntry, line.now);
  const syncPercent = linePercentShown(lineEntry, line.now);
  const backfillPercent = !trace && backfillProgress && backfillProgress.total > 0
    ? Math.min(100, (backfillProgress.processed / backfillProgress.total) * 100)
    : null;
  const percentFormat = new Intl.NumberFormat(i18n.language, { style: "percent", maximumFractionDigits: 0 });
  const syncStatus = syncProgress ? syncStatusKey(syncProgress.status) : null;
  const syncDetail = syncProgress ? syncFolderLine(syncProgress) ?? (syncStatus ? t(syncStatus) : undefined) : undefined;
  const openAccountSettings = useAppStore((s) => s.openAccountSettings);
  const openMailExport = useAppStore((s) => s.openMailExport);
  const { data: folders } = useFolders(account.id);
  const { standard: standardFolders, own: ownFolders } = splitFolders(folders ?? []);
  const accountCount = useAppStore((s) => s.accounts.length);
  const sidebarFolds = useAppStore((s) => s.sidebarFolds);
  const toggleSidebarFold = useAppStore((s) => s.toggleSidebarFold);
  const ownFoldKey = ownFoldersFoldKey(account.id);
  const ownOpen = isFoldOpen(sidebarFolds, ownFoldKey, true);
  const categoriesKey = categoriesFoldKey(account.id);
  const categoriesStartOpen = accountCategoriesStartOpen(accountCount);
  const categoriesOpen = isFoldOpen(sidebarFolds, categoriesKey, categoriesStartOpen);
  const hasCategories = appSettings.sorting_enabled && visibleCategories(appSettings.hidden_categories).length > 0;
  const syncMutation = useSyncAccount();
  const removeAccount = useRemoveAccount();
  const queryClient = useQueryClient();
  const dialog = useDialog();
  const guardDelete = useMailDeleteGuard();
  const warmTimer = useRef(0);
  useEffect(() => () => window.clearTimeout(warmTimer.current), []);

  const setFolderRef =(id: string, el: HTMLButtonElement | null) => {
    if (el) {
      folderRefs.current.set(id, el);
    } else {
      folderRefs.current.delete(id);
    }
  };

  function handleDragOver(e: React.DragEvent, folder: FolderT) {
    e.preventDefault();
    e.stopPropagation();
    if (isMailDrag(e.dataTransfer) && dragOverFolderId !== folder.id) {
      e.dataTransfer.dropEffect = "move";
      setDragOverFolderId(folder.id);

      const folderEl = folderRefs.current.get(folder.id);
      if (folderEl) {
        gsap.to(folderEl, {
          scale: 1.02,
          x: 4,
          duration: 0.2,
          ease: "power2.out",
        });
      }
    }
  }

  function handleDragLeave(e: React.DragEvent, folder: FolderT) {
    e.preventDefault();
    e.stopPropagation();

    // Check if we're actually leaving the button (not just moving to a child element)
    const folderEl = folderRefs.current.get(folder.id);
    const relatedTarget = e.relatedTarget as Node | null;

    if (folderEl && relatedTarget && folderEl.contains(relatedTarget)) {
      return;
    }

    if (folderEl) {
      gsap.to(folderEl, {
        scale: 1,
        x: 0,
        duration: 0.2,
        ease: "power2.out",
      });
    }

    setDragOverFolderId(null);
  }

  async function handleDrop(e: React.DragEvent, folder: FolderT) {
    e.preventDefault();
    e.stopPropagation();

    const folderEl = folderRefs.current.get(folder.id);
    if (folderEl) {
      gsap.to(folderEl, {
        scale: 1.05,
        duration: 0.1,
        // Pulses as the flying mail arrives, not when the pointer lets go.
        delay: prefersReducedMotion() ? 0 : (DROP_FLIGHT_MS - 60) / 1000,
        ease: "power2.out",
        onComplete: () => {
          gsap.to(folderEl, {
            scale: 1,
            x: 0,
            duration: 0.3,
            ease: "back.out(1.7)",
          });
        },
      });
    }

    setDragOverFolderId(null);

    const dragged = readMailDrag(e.dataTransfer);
    if (!dragged) return;
    const { mailId, accountId: mailAccountId } = dragged;

    if (mailAccountId !== account.id) {
      if (takesCopy(account, folder)) {
        noteDropTarget(folderEl);
        void copyToOtherAccount(queryClient, { id: mailId, account_id: mailAccountId }, folder, account, guardDelete);
        return;
      }
      await dialog.alert({
        type: "danger",
        title: t("folder.cannotMove"),
        message: t("folder.cannotMoveDesc"),
      });
      return;
    }
    noteDropTarget(folderEl);

    // The list's shared exit path: the row sweeps out, the rows below glide up, the selection moves on.
    useAppStore.getState().setPendingRemoveIds([mailId]);

    holdUntilMoved(queryClient, [mailId], () => moveMail(mailId, folder.id))
      .catch(async (err) => {
        await dialog.alert({
          type: "danger",
          title: t("folder.moveFailed"),
          message: causeMessage(err),
        });
      });
  }

  function handleSync(e: React.MouseEvent) {
    e.stopPropagation();
    line.revealNext();
    if (e.shiftKey && !isPop3) {
      handleForceResync();
    } else {
      syncMutation.mutate(account.id);
    }
  }

  async function handleForceResync() {
    const confirmed = await dialog.confirm({
      title: t("sidebar.forceResyncTitle"),
      message: t("sidebar.forceResyncMessage"),
      confirmLabel: t("sidebar.forceResyncConfirm"),
    });
    if (!confirmed) return;
    forceResyncAccount(account.id);
  }

  const resyncEntries: MenuEntry[] = isPop3
    ? []
    : [{ kind: "item", id: "resync", label: t("sidebar.forceResyncTitle"), icon: <RotateCcw className="w-4 h-4" />, onSelect: () => { void handleForceResync(); } }];

  function handleFolderContextMenu(e: React.MouseEvent, folder: FolderT) {
    e.preventDefault();
    setContextMenu({ folder, x: e.clientX, y: e.clientY });
  }

  async function handleDeleteFolder() {
    if (!contextMenu) return;
    const folder = contextMenu.folder;
    setContextMenu(null);

    const confirmed = await dialog.danger({
      title: t("folder.deleteFolder"),
      message: withServerDeleteWarning(t, t("folder.deleteFolderConfirm", { name: folder.name }), "folder", account.id),
      confirmLabel: t("common.delete"),
      cancelLabel: t("common.cancel"),
    });

    if (!confirmed) return;

    try {
      await deleteFolder(folder.id);
      queryClient.invalidateQueries({ queryKey: ["folders", account.id] });
      if (selectedFolderId === folder.id) {
        setSelectedFolderId(null);
      }
    } catch (err) {
      await dialog.alert({
        type: "danger",
        title: t("folder.deleteFailed"),
        message: causeMessage(err),
      });
    }
  }

  function handleEmptyFolder() {
    if (!contextMenu) return;
    const folder = contextMenu.folder;
    setContextMenu(null);
    void emptyFolder(folder);
  }

  async function emptyFolder(folder: FolderT) {
    const isTrash = folder.folder_type === "trash";
    const folderName = isTrash ? t("folder.types.trash") : t("folder.types.spam");

    // Use actual DB count instead of folder.total_count (which can be stale for API accounts)
    let mailCount: number;
    try {
      mailCount = await countFolderMails(folder.id);
    } catch (e) {
      toastError(e, "errors.countFolderMails");
      return;
    }

    const confirmed = await dialog.danger({
      title: t("folder.emptyConfirmTitle", { name: folderName }),
      message: withServerDeleteWarning(t, t("folder.emptyConfirmMessage", { count: mailCount, name: folderName }), "folder", account.id),
      confirmLabel: t("folder.emptyConfirmButton"),
      cancelLabel: t("common.cancel"),
    });

    if (!confirmed) return;

    try {
      const count = isTrash
        ? await emptyTrash(account.id)
        : await emptySpam(account.id);

      // Let the open list sweep its rows away before the refetch snaps them out.
      if (requestMailSweep(folder.id)) {
        await new Promise((r) => setTimeout(r, SWEEP_DURATION_MS));
      }

      invalidateMailListQueries(queryClient);

      if (selectedFolderId === folder.id) {
        queryClient.refetchQueries({ queryKey: ["mails", folder.id] });
      }

      useAppStore
        .getState()
        .addToast("success", t("folder.emptiedTitle", { name: folderName }), t("folder.emptiedMessage", { count }));
    } catch (err) {
      await dialog.alert({
        type: "danger",
        title: t("common.error"),
        message: causeMessage(err),
      });
    }
  }

  function handleStartRename() {
    if (!contextMenu) return;
    setRenamingFolder(contextMenu.folder);
    setRenameValue(contextMenu.folder.name);
    setContextMenu(null);
  }

  async function handleColorChange(color: string) {
    if (!contextMenu) return;
    const folder = contextMenu.folder;
    setContextMenu(null);
    try {
      await updateFolderColor(folder.id, color);
      queryClient.invalidateQueries({ queryKey: ["folders", account.id] });
    } catch (err) {
      await dialog.alert({
        type: "danger",
        title: t("folder.colorUpdateFailed"),
        message: causeMessage(err),
      });
    }
  }

  async function handleRename() {
    if (!renamingFolder || !renameValue.trim()) return;
    try {
      await renameFolder(renamingFolder.id, renameValue.trim());
      queryClient.invalidateQueries({ queryKey: ["folders", account.id] });
    } catch (err) {
      await dialog.alert({
        type: "danger",
        title: t("folder.renameFailed"),
        message: causeMessage(err),
      });
    }
    setRenamingFolder(null);
    setRenameValue("");
  }

  // A short dwell first, so sweeping the pointer across the list stays free.
  function warmFolder(folderId: string) {
    window.clearTimeout(warmTimer.current);
    if (useAppStore.getState().selectedFolderId === folderId) return;
    warmTimer.current = window.setTimeout(() => {
      const sort = parseMailSort(useAppStore.getState().appSettings.mail_sort);
      prefetchFolderMails(queryClient, folderId, sort).catch(() => {});
    }, 120);
  }

  function coolFolder() {
    window.clearTimeout(warmTimer.current);
  }

  function handleFolderOpen(folder: FolderT) {
    coolFolder();
    useAppStore.setState({ showAllInboxes: false, activeCombinedFolder: null });
    setSelectedAccountId(account.id);
    setActiveFilter(null);
    // setSelectedFolderId must run last: it restores the folder's remembered
    // selection, and setActiveFilter(null) unconditionally clears selectedMailId,
    // so running it first would wipe the just-restored selection.
    setSelectedFolderId(folder.id);
    prefetchFolder(folder.id).catch((e) => console.error("[prefetchFolder]", folder.id, e));

    // Gmail's All Mail archive is excluded from routine sync (it duplicates the
    // whole mailbox), so sync it on demand when opened — throttled per folder.
    if (folder.folder_type === "archive" && account.auth_type !== "oauth" && account.provider === "google") {
      const now = Date.now();
      const last = lastArchiveSync.get(folder.id) ?? 0;
      if (now - last > ARCHIVE_SYNC_THROTTLE_MS) {
        lastArchiveSync.set(folder.id, now);
        syncFolder(account.id, folder.id)
          .then(() => queryClient.invalidateQueries({ queryKey: ["mails", folder.id] }))
          .catch((e) => console.warn("[syncFolder] archive sync failed", folder.id, e));
      }
    }
  }

  const isSyncing = syncMutation.isPending || lineRunning;

  if (collapsed) {
    return (
      <div className="mb-1">
        <button
          onClick={() => {
            toggleAccountExpanded(account.id);
            setSelectedAccountId(account.id);
          }}
          onContextMenu={(e) => { e.preventDefault(); setAccountMenu({ x: e.clientX, y: e.clientY }); }}
          className="flex items-center justify-center w-full py-1.5 rounded-md hover:bg-hover transition-colors"
          title={account.display_name}
        >
          <span
            className="w-3 h-3 rounded-full shrink-0"
            style={{ backgroundColor: account.color }}
          />
        </button>

        <Collapse open={!!(expanded && folders)}>
          <div className="mt-0.5 space-y-0.5 px-px pb-1">
            {(folders ?? []).map((folder) => {
              const leftover = cleanupCount(folder, appSettings.show_cleanup_counts);
              const label = t(`folder.types.${folder.folder_type}`, { defaultValue: folder.name });
              return (
              <button
                key={folder.id}
                ref={(el) => setFolderRef(folder.id, el)}
                onClick={() => handleFolderOpen(folder)}
                onMouseEnter={() => warmFolder(folder.id)}
                onMouseLeave={coolFolder}
                onContextMenu={(e) => handleFolderContextMenu(e, folder)}
                onDragOver={(e) => handleDragOver(e, folder)}
                onDragLeave={(e) => handleDragLeave(e, folder)}
                onDrop={(e) => handleDrop(e, folder)}
                className={`relative flex items-center justify-center w-full py-1 rounded-md transition-colors ${
                  selectedFolderId === folder.id
                    ? "folder-active"
                    : dragOverFolderId === folder.id
                    ? "bg-accent/20 ring-2 ring-accent ring-inset text-accent"
                    : "text-text-secondary hover:bg-hover"
                }`}
                title={leftover > 0 ? `${label} (${formatCleanupCount(leftover, i18n.language)})` : label}
              >
                <span className="shrink-0">
                  {FOLDER_ICONS[folder.folder_type as FolderType] || FOLDER_ICONS.custom}
                </span>
                {leftover > 0 ? (
                  <span className="absolute top-0.5 right-1.5 w-1.5 h-1.5 rounded-full bg-text-tertiary" />
                ) : showsUnread(folder) && (
                  <span className="absolute top-0.5 right-1.5 w-1.5 h-1.5 rounded-full bg-accent" />
                )}
              </button>
              );
            })}
          </div>
        </Collapse>

        {contextMenu && (
          <FolderContextMenu
            folder={contextMenu.folder}
            localOnly={isPop3}
            position={{ x: contextMenu.x, y: contextMenu.y }}
            onClose={() => setContextMenu(null)}
            onRename={handleStartRename}
            onDelete={handleDeleteFolder}
            onColorChange={handleColorChange}
            onEmpty={handleEmptyFolder}
          />
        )}

        {accountMenu && (
          <ContextMenu
            x={accountMenu.x}
            y={accountMenu.y}
            onClose={() => setAccountMenu(null)}
            entries={[
              { kind: "header", label: account.email },
              { kind: "separator" },
              { kind: "item", id: "sync", label: t("sidebar.accountMenu.sync"), icon: <RefreshCw className="w-4 h-4" />, onSelect: () => { line.revealNext(); syncMutation.mutate(account.id); } },
              ...resyncEntries,
              { kind: "item", id: "export", label: t("mailExport.menuItem"), icon: <Download className="w-4 h-4" />, onSelect: () => openMailExport(account.id) },
              { kind: "item", id: "newFolder", label: t("sidebar.newFolder"), icon: <FolderPlus className="w-4 h-4" />, onSelect: () => setShowCreateDialog(true) },
              { kind: "separator" },
              { kind: "item", id: "settings", label: t("sidebar.accountMenu.settings"), icon: <Settings className="w-4 h-4" />, onSelect: () => openAccountSettings(account.id) },
              { kind: "item", id: "remove", label: t("settings.accounts.removeAccount"), icon: <Trash2 className="w-4 h-4" />, danger: true, onSelect: () => { void removeAccount(account.id); } },
            ]}
          />
        )}
      </div>
    );
  }

  const renderFolder = (folder: FolderT) => {
    const leftover = cleanupCount(folder, appSettings.show_cleanup_counts);
    const emptyLabel = folder.folder_type === "trash" ? t("folder.emptyTrash") : t("folder.emptySpam");
    const foldsCategories = folder.folder_type === "inbox" && hasCategories;
    return (
    <Fragment key={folder.id}>
    {renamingFolder?.id === folder.id ? (
      <div className="flex items-center gap-1 px-1">
        <input
          type="text"
          value={renameValue}
          onChange={(e) => setRenameValue(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") handleRename();
            if (e.key === "Escape") { setRenamingFolder(null); setRenameValue(""); }
          }}
          autoFocus
          className="flex-1 px-2 py-0.5 rounded border border-accent bg-bg-secondary text-text text-sm"
        />
        <button onClick={handleRename} className="p-1 text-success hover:bg-hover rounded">
          <Check className="w-3.5 h-3.5" />
        </button>
        <button onClick={() => { setRenamingFolder(null); setRenameValue(""); }} className="p-1 text-text-tertiary hover:bg-hover rounded">
          <X className="w-3.5 h-3.5" />
        </button>
      </div>
    ) : (
      <div className="relative" data-season-anchor={folder.folder_type === "sent" ? "sent" : undefined}>
      <CardButton
        ref={(el) => setFolderRef(folder.id, el)}
        selected={selectedFolderId === folder.id && !activeCategory}
        onClick={() => handleFolderOpen(folder)}
        onMouseEnter={() => warmFolder(folder.id)}
        onMouseLeave={coolFolder}
        onContextMenu={(e) => handleFolderContextMenu(e, folder)}
        onDragOver={(e) => handleDragOver(e, folder)}
        onDragLeave={(e) => handleDragLeave(e, folder)}
        onDrop={(e) => handleDrop(e, folder)}
        className={`rounded-md text-sm py-1.5 px-2.5 ${
          dragOverFolderId === folder.id
            ? "bg-accent/20 ring-2 ring-accent ring-inset text-accent folder-drop-target"
            : ""
        }`}
        leading={
          <span
            className="flex items-center justify-center transition-colors"
            style={folder.color ? {
              color: FOLDER_COLORS.find(c => c.id === folder.color)?.bg || folder.color
            } : undefined}
          >
            {FOLDER_ICONS[folder.folder_type as FolderType] || FOLDER_ICONS.custom}
          </span>
        }
        trailing={
          <>
            {folder.is_local && (
              <span title={t("folder.localFolder")}>
                <HardDrive className="w-3 h-3 text-text-tertiary" />
              </span>
            )}
            {showsUnread(folder) && (
              <UnreadBadge count={folder.unread_count} />
            )}
            {leftover > 0 && (
              <span className="inline-flex items-center gap-1 align-middle">
                <span className="text-[11px] font-semibold tabular-nums leading-4 text-text-secondary bg-bg-tertiary rounded-full px-1.5">
                  {formatCleanupCount(leftover, i18n.language)}
                </span>
                {/* Room for the empty button, which sits over the row as its own button. */}
                <span className="inline-block w-5 h-5" aria-hidden="true" />
              </span>
            )}
            {foldsCategories && <span className="inline-block w-5 h-5" aria-hidden="true" />}
          </>
        }
      >
        {t(`folder.types.${folder.folder_type}`, { defaultValue: folder.name })}
      </CardButton>
      {foldsCategories && (
        <FoldToggle
          open={categoriesOpen}
          onToggle={() => toggleSidebarFold(categoriesKey, categoriesStartOpen)}
          label={t(categoriesOpen ? "sidebar.hideCategories" : "sidebar.showCategories")}
          className="right-2"
        />
      )}
      {leftover > 0 && (
        <button
          type="button"
          onClick={() => void emptyFolder(folder)}
          onDragOver={(e) => handleDragOver(e, folder)}
          onDragLeave={(e) => handleDragLeave(e, folder)}
          onDrop={(e) => handleDrop(e, folder)}
          title={emptyLabel}
          aria-label={emptyLabel}
          className="absolute right-2 top-1/2 -translate-y-1/2 w-5 h-5 flex items-center justify-center rounded text-text-tertiary hover:text-danger hover:bg-danger/10 focus-visible:text-danger transition-colors"
        >
          <Trash2 className="w-3.5 h-3.5" />
        </button>
      )}
      </div>
    )}
    {foldsCategories && (
      <Collapse open={categoriesOpen} className="-mx-px">
        <div className="px-px pb-1">
          <CategorySidebarEntries inboxFolderId={folder.id} accountId={account.id} />
        </div>
      </Collapse>
    )}
    </Fragment>
    );
  };

  return (
    <div className="mb-3">
      <div
        className="relative flex items-center gap-2 group px-2 py-1"
        onContextMenu={(e) => { e.preventDefault(); setAccountMenu({ x: e.clientX, y: e.clientY }); }}
      >
        <button
          onClick={() => toggleAccountExpanded(account.id)}
          className="flex items-center gap-2 min-w-0 flex-1 rounded-md -mx-1 px-1 py-0.5 hover:bg-hover transition-colors"
          aria-expanded={expanded}
          title={expanded ? t("sidebar.collapseAccount") : t("sidebar.expandAccount")}
        >
          <ChevronRight
            className={`w-3 h-3 shrink-0 text-text-tertiary transition-transform duration-200 ${expanded ? "rotate-90" : ""}`}
          />
          <span
            className="w-2 h-2 rounded-full shrink-0"
            style={{ backgroundColor: account.color }}
          />
          <span className="flex-1 truncate text-left text-xs font-medium text-text-secondary">
            {account.display_name}
          </span>
        </button>
        {syncProgress?.status === "error" ? (
          <span title={t("sidebar.sync.error")} aria-label={t("sidebar.sync.error")} className="shrink-0">
            <AlertCircle className="w-3 h-3 text-danger" />
          </span>
        ) : chip ? (
          <span key={`${lineEntry?.ended}`} className="account-chip shrink-0" style={{ color: account.color }}>
            {chip.kind === "new" ? `+${chip.count.toLocaleString(i18n.language)}` : "✓"}
          </span>
        ) : syncPercent !== null ? (
          <span className="shrink-0 text-[11px] tabular-nums text-text-tertiary" title={syncDetail}>
            {percentFormat.format(syncPercent / 100)}
          </span>
        ) : backfillPercent !== null && backfillProgress ? (
          <span
            className="shrink-0 text-[11px] tabular-nums text-text-tertiary"
            title={t("sidebar.downloadingEmails", { processed: backfillProgress.processed, total: backfillProgress.total })}
          >
            {percentFormat.format(backfillPercent / 100)}
          </span>
        ) : null}
        <Tooltip label={t("sidebar.newFolder")} className="shrink-0">
          <button
            onClick={() => setShowCreateDialog(true)}
            className="p-1 rounded-md hover:bg-hover transition-colors opacity-0 group-hover:opacity-100 shrink-0 text-text-tertiary"
          >
            <FolderPlus className="w-3 h-3" />
          </button>
        </Tooltip>
        <AnimatedSyncButton
          isSyncing={isSyncing}
          onClick={handleSync}
          size={12}
        />
        <span
          aria-hidden="true"
          className={`account-trace ${trace ? "is-on" : backfillPercent !== null ? "is-on is-quiet" : ""}`}
          style={{ "--seg": account.color } as React.CSSProperties}
        >
          <span
            className={`sync-seg ${trace?.state === "running" && trace.percent === null ? "indeterminate" : ""}`}
            data-state={trace?.state ?? "running"}
          >
            <i style={{ width: `${trace ? trace.percent ?? 0 : backfillPercent ?? 0}%` }} />
          </span>
        </span>
      </div>


      <Collapse open={!!(expanded && folders)}>
        <div className="mt-0.5 space-y-0.5 px-px pb-1">
          {standardFolders.map(renderFolder)}
          {ownFolders.length > 0 && (
            <>
              <button
                type="button"
                onClick={() => toggleSidebarFold(ownFoldKey, true)}
                onDragEnter={(e) => { if (!ownOpen && isMailDrag(e.dataTransfer)) toggleSidebarFold(ownFoldKey, true); }}
                aria-expanded={ownOpen}
                className="flex items-center gap-1.5 w-full px-2 pt-2 pb-1 rounded-md text-[11px] font-semibold uppercase tracking-wider text-text-tertiary hover:text-text-secondary transition-colors"
              >
                <ChevronRight className={`w-3 h-3 shrink-0 transition-transform duration-200 ${ownOpen ? "rotate-90" : ""}`} />
                {t("sidebar.ownFolders")}
              </button>
              <Collapse open={ownOpen} className="-mx-px">
                <div className="space-y-0.5 px-px pb-1 pl-3">{ownFolders.map(renderFolder)}</div>
              </Collapse>
            </>
          )}
        </div>
      </Collapse>

      {contextMenu && (
        <FolderContextMenu
          folder={contextMenu.folder}
          localOnly={isPop3}
          position={{ x: contextMenu.x, y: contextMenu.y }}
          onClose={() => setContextMenu(null)}
          onRename={handleStartRename}
          onDelete={handleDeleteFolder}
          onColorChange={handleColorChange}
          onEmpty={handleEmptyFolder}
        />
      )}

      {showCreateDialog && (
        <CreateFolderDialog
          accountId={account.id}
          localOnly={isPop3}
          onClose={() => setShowCreateDialog(false)}
        />
      )}

      {accountMenu && (
        <ContextMenu
          x={accountMenu.x}
          y={accountMenu.y}
          onClose={() => setAccountMenu(null)}
          entries={[
            { kind: "header", label: account.email },
            { kind: "separator" },
            { kind: "item", id: "sync", label: t("sidebar.accountMenu.sync"), icon: <RefreshCw className="w-4 h-4" />, onSelect: () => { line.revealNext(); syncMutation.mutate(account.id); } },
            ...resyncEntries,
            { kind: "item", id: "export", label: t("mailExport.menuItem"), icon: <Download className="w-4 h-4" />, onSelect: () => openMailExport(account.id) },
            { kind: "item", id: "newFolder", label: t("sidebar.newFolder"), icon: <FolderPlus className="w-4 h-4" />, onSelect: () => setShowCreateDialog(true) },
            { kind: "separator" },
            { kind: "item", id: "settings", label: t("sidebar.accountMenu.settings"), icon: <Settings className="w-4 h-4" />, onSelect: () => openAccountSettings(account.id) },
            { kind: "item", id: "remove", label: t("settings.accounts.removeAccount"), icon: <Trash2 className="w-4 h-4" />, danger: true, onSelect: () => { void removeAccount(account.id); } },
          ]}
        />
      )}
    </div>
  );
}

function CombinedFoldersSection({ collapsed }: { collapsed: boolean }) {
  const { t } = useTranslation();
  const showAllInboxes = useAppStore((s) => s.showAllInboxes);
  const setShowAllInboxes = useAppStore((s) => s.setShowAllInboxes);
  const activeCombinedFolder = useAppStore((s) => s.activeCombinedFolder);
  const setActiveCombinedFolder = useAppStore((s) => s.setActiveCombinedFolder);
  const accounts = useAppStore((s) => s.accounts);
  const [expanded, setExpanded] = useState(true);
  const [contextMenu, setContextMenu] = useState<{ type: string; x: number; y: number } | null>(null);
  const dialog = useDialog();
  const queryClient = useQueryClient();

  if (accounts.length < 2) return null;

  const combinedFolders: { type: string; label: string; icon: React.ReactNode }[] = [
    { type: "inbox", label: t("sidebar.allInboxes"), icon: <InboxIcon /> },
    { type: "sent", label: t("sidebar.allSent"), icon: <Send className="w-4 h-4" /> },
    { type: "drafts", label: t("sidebar.allDrafts"), icon: <FileText className="w-4 h-4" /> },
    { type: "trash", label: t("sidebar.allTrash"), icon: <TrashIcon size={16} /> },
    { type: "spam", label: t("sidebar.allSpam"), icon: <AlertOctagon className="w-4 h-4" /> },
    { type: "archive", label: t("sidebar.allArchive"), icon: <Archive className="w-4 h-4" /> },
  ];

  function handleClick(folderType: string) {
    if (folderType === "inbox") {
      setShowAllInboxes(!showAllInboxes || activeCombinedFolder !== null);
    } else {
      setActiveCombinedFolder(activeCombinedFolder === folderType ? null : folderType);
    }
  }

  function isActive(folderType: string) {
    if (folderType === "inbox") return showAllInboxes;
    return activeCombinedFolder === folderType;
  }

  function handleContextMenu(e: React.MouseEvent, folderType: string) {
    if (folderType !== "trash" && folderType !== "spam") return;
    e.preventDefault();
    setContextMenu({ type: folderType, x: e.clientX, y: e.clientY });
  }

  async function handleEmpty() {
    if (!contextMenu) return;
    const isTrash = contextMenu.type === "trash";
    const folderName = isTrash ? t("folder.types.trash") : t("folder.types.spam");
    setContextMenu(null);

    let mailCount: number;
    try {
      mailCount = await countCombinedFolderMails(contextMenu.type);
    } catch (e) {
      toastError(e, "errors.countFolderMails");
      return;
    }

    const confirmed = await dialog.danger({
      title: t("folder.emptyConfirmTitle", { name: folderName }),
      message: withServerDeleteWarning(t, t("folder.emptyConfirmMessage", { count: mailCount, name: folderName }), "combined"),
      confirmLabel: t("folder.emptyConfirmButton"),
      cancelLabel: t("common.cancel"),
    });

    if (!confirmed) return;

    try {
      const count = isTrash ? await emptyAllTrash() : await emptyAllSpam();

      // Let the open combined view sweep its rows away before the refetch.
      if (requestMailSweep(contextMenu.type)) {
        await new Promise((r) => setTimeout(r, SWEEP_DURATION_MS));
      }

      invalidateMailListQueries(queryClient);

      useAppStore
        .getState()
        .addToast("success", t("folder.emptiedTitle", { name: folderName }), t("folder.emptiedMessage", { count }));
    } catch (err) {
      await dialog.alert({
        type: "danger",
        title: t("common.error"),
        message: causeMessage(err),
      });
    }
  }

  if (collapsed) {
    return (
      <div className="mb-2 space-y-0.5">
        {combinedFolders.map((cf) => (
          <button
            key={cf.type}
            onClick={() => handleClick(cf.type)}
            onContextMenu={(e) => handleContextMenu(e, cf.type)}
            className={`flex items-center justify-center w-full py-1 rounded-md transition-colors ${
              isActive(cf.type)
                ? "folder-active"
                : "text-text-secondary hover:bg-hover"
            }`}
            title={cf.label}
          >
            {cf.icon}
          </button>
        ))}

        {contextMenu && (
          <ContextMenu
            x={contextMenu.x}
            y={contextMenu.y}
            onClose={() => setContextMenu(null)}
            entries={[{ kind: "item", id: "empty", danger: true, icon: <Trash2 className="w-4 h-4" />, label: contextMenu.type === "trash" ? t("folder.emptyTrash") : t("folder.emptySpam"), onSelect: handleEmpty }]}
          />
        )}
      </div>
    );
  }

  return (
    <div className="mb-3">
      <button
        onClick={() => setExpanded(!expanded)}
        className="flex items-center gap-2 w-full px-2 pt-3 pb-1.5 rounded-md hover:bg-hover transition-colors text-sm"
      >
        {expanded ? (
          <ChevronDown className="w-3 h-3 text-text-tertiary shrink-0" />
        ) : (
          <ChevronRight className="w-3 h-3 text-text-tertiary shrink-0" />
        )}
        <span className="font-semibold text-[11px] uppercase tracking-wider text-text-tertiary">{t("sidebar.combinedFolders")}</span>
      </button>

      <Collapse open={expanded}>
        <div className="ml-4 mt-0.5 space-y-0.5 px-px pb-1">
          {combinedFolders.map((cf) => (
            <button
              key={cf.type}
              onClick={() => handleClick(cf.type)}
              onContextMenu={(e) => handleContextMenu(e, cf.type)}
              className={`flex items-center gap-2 w-full px-2 py-1 rounded-md text-sm transition-colors ${
                isActive(cf.type)
                  ? "folder-active"
                  : "text-text-secondary hover:bg-hover"
              }`}
            >
              {cf.icon}
              <span className="truncate">{cf.label}</span>
            </button>
          ))}
        </div>
      </Collapse>

      {contextMenu && (
        <ContextMenu
          x={contextMenu.x}
          y={contextMenu.y}
          onClose={() => setContextMenu(null)}
          entries={[{ kind: "item", id: "empty", danger: true, icon: <Trash2 className="w-4 h-4" />, label: contextMenu.type === "trash" ? t("folder.emptyTrash") : t("folder.emptySpam"), onSelect: handleEmpty }]}
        />
      )}
    </div>
  );
}

function FoldToggle({ open, onToggle, label, className = "" }: { open: boolean; onToggle: () => void; label: string; className?: string }) {
  return (
    <button
      type="button"
      onClick={(e) => { e.stopPropagation(); onToggle(); }}
      aria-expanded={open}
      aria-label={label}
      title={label}
      className={`absolute top-1/2 -translate-y-1/2 w-5 h-5 flex items-center justify-center rounded text-text-tertiary hover:text-text hover:bg-hover transition-colors ${className}`}
    >
      <ChevronRight className={`w-3 h-3 transition-transform duration-200 ${open ? "rotate-90" : ""}`} />
    </button>
  );
}

function RailButton({ label, icon, isActive, count, onClick }: { label: string; icon: React.ReactNode; isActive: boolean; count?: number; onClick: () => void }) {
  return (
    <button
      onClick={onClick}
      className={`relative flex items-center justify-center w-full py-1 rounded-md transition-colors ${
        isActive ? "folder-active" : "text-text-secondary hover:bg-hover"
      }`}
      title={label}
    >
      {icon}
      {count !== undefined && count > 0 && (
        <span className="absolute top-0.5 right-1.5 w-1.5 h-1.5 rounded-full bg-accent" />
      )}
    </button>
  );
}

function ViewsSection({ collapsed }: { collapsed: boolean }) {
  const { t } = useTranslation();
  const activeFilter = useAppStore((s) => s.activeFilter);
  const setActiveFilter = useAppStore((s) => s.setActiveFilter);
  const showAllInboxes = useAppStore((s) => s.showAllInboxes);
  const activeCategory = useAppStore((s) => s.activeCategory);
  const setShowAllInboxes = useAppStore((s) => s.setShowAllInboxes);
  const showSnoozed = useAppStore((s) => s.showSnoozed);
  const setShowSnoozed = useAppStore((s) => s.setShowSnoozed);
  const showScheduled = useAppStore((s) => s.showScheduled);
  const setShowScheduled = useAppStore((s) => s.setShowScheduled);
  const accounts = useAppStore((s) => s.accounts);
  const showAssigned = useAppStore((s) => s.showAssigned);
  const setShowAssigned = useAppStore((s) => s.setShowAssigned);
  const sortingEnabled = useAppStore((s) => s.appSettings.sorting_enabled);
  const hiddenCategories = useAppStore((s) => s.appSettings.hidden_categories);
  const sidebarFolds = useAppStore((s) => s.sidebarFolds);
  const toggleSidebarFold = useAppStore((s) => s.toggleSidebarFold);
  const { snapshot } = useTeamSnapshot();
  const assignments = useTeamAssignments(!!snapshot);
  const assignedCount = snapshot ? openAssignedTo(assignments, snapshot.team.me).length : 0;
  const showStarredCount = useAppStore((s) => s.appSettings.show_starred_count);
  const starredCount = useStarredCount(showStarredCount).data;

  const [snoozedCount, setSnoozedCount] = useState(0);
  const [scheduledCount, setScheduledCount] = useState(0);

  useEffect(() => {
    countSnoozedMails().then(setSnoozedCount).catch((e) => console.error("[countSnoozedMails]", e));
    listScheduledMails().then((mails) => setScheduledCount(mails.length)).catch((e) => console.error("[listScheduledMails]", e));
    const interval = setInterval(() => {
      if (document.hidden) return;
      countSnoozedMails().then(setSnoozedCount).catch((e) => console.error("[countSnoozedMails]", e));
      listScheduledMails().then((mails) => setScheduledCount(mails.length)).catch((e) => console.error("[listScheduledMails]", e));
    }, 60000);
    return () => clearInterval(interval);
  }, []);

  const showAllInboxesView = accounts.length >= 2;

  const views: {
    id: string;
    label: string;
    icon: React.ReactNode;
    onClick: () => void;
    isActive: boolean;
    count?: number;
    show?: boolean;
  }[] = [
    {
      id: "all-inboxes",
      label: t("sidebar.allInboxes"),
      icon: <InboxIcon />,
      onClick: () => setShowAllInboxes(!showAllInboxes || !!activeCategory),
      isActive: showAllInboxes && !activeCategory,
      show: showAllInboxesView,
    },
    {
      id: "starred",
      label: t("sidebar.starred"),
      icon: <StarIcon size={16} color="var(--c-warning)" />,
      onClick: () => setActiveFilter(activeFilter === "starred" ? null : "starred"),
      isActive: activeFilter === "starred",
      count: showStarredCount ? starredCount : undefined,
      show: true,
    },
    {
      id: "snoozed",
      label: t("snooze.snoozed"),
      icon: <Clock className="w-4 h-4" />,
      onClick: () => setShowSnoozed(!showSnoozed),
      isActive: showSnoozed,
      count: snoozedCount,
    },
    {
      id: "scheduled",
      label: t("scheduled.scheduled"),
      icon: <CalendarClock className="w-4 h-4" />,
      onClick: () => setShowScheduled(!showScheduled),
      isActive: showScheduled,
      count: scheduledCount,
    },
    {
      id: "assigned",
      label: t("sidebar.assigned"),
      icon: <UserCheck className="w-4 h-4" />,
      onClick: () => setShowAssigned(!showAssigned),
      isActive: showAssigned,
      count: assignedCount,
      show: !!snapshot,
    },
  ].filter(v => v.show !== false);

  const flags = Object.entries(MAIL_FLAG_COLORS) as [MailFlag, (typeof MAIL_FLAG_COLORS)[MailFlag]][];
  const toggleFlag = (flag: MailFlag) => setActiveFilter(activeFilter === flag ? null : flag);

  if (collapsed) {
    return (
      <div className="mb-2 space-y-0.5">
        {views.map((view) => (
          <RailButton key={view.id} label={view.label} icon={view.icon} isActive={view.isActive} count={view.count} onClick={view.onClick} />
        ))}
        <SidebarTools rail />
        {flags.map(([flag, { bg, nameKey }]) => (
          <RailButton
            key={flag}
            label={t(nameKey)}
            icon={<Flag className="w-4 h-4" style={{ color: bg, fill: bg }} />}
            isActive={activeFilter === flag}
            onClick={() => toggleFlag(flag)}
          />
        ))}
      </div>
    );
  }

  const categoriesKey = categoriesFoldKey(null);
  const categoriesOpen = isFoldOpen(sidebarFolds, categoriesKey, true);
  const hasCategories = sortingEnabled && visibleCategories(hiddenCategories).length > 0;

  return (
    <div className="mb-3">
      <div className="px-2 pt-3 pb-1.5 flex items-center gap-2">
        <div className="h-px flex-1 bg-linear-to-r from-transparent via-border to-transparent" />
        <span className="text-[11px] font-semibold uppercase tracking-widest text-text-tertiary">
          {t("sidebar.views")}
        </span>
        <div className="h-px flex-1 bg-linear-to-r from-border via-transparent to-transparent" />
      </div>

      <div className="mt-0.5 space-y-0.5">
        {views.map((view) => {
          const foldsCategories = view.id === "all-inboxes" && hasCategories;
          return (
            <Fragment key={view.id}>
              <div className="relative">
                <button
                  onClick={view.onClick}
                  className={`flex items-center gap-3 w-full px-3 py-2 rounded-md text-sm transition-colors ${foldsCategories ? "pr-9" : ""} ${
                    view.isActive
                      ? "folder-active"
                      : "text-text-secondary hover:bg-hover hover:text-text"
                  }`}
                >
                  <span className="shrink-0">{view.icon}</span>
                  <span className="flex-1 truncate text-left">{view.label}</span>
                  {view.count !== undefined && view.count > 0 && (
                    <UnreadBadge count={view.count} />
                  )}
                </button>
                {foldsCategories && (
                  <FoldToggle
                    open={categoriesOpen}
                    onToggle={() => toggleSidebarFold(categoriesKey, true)}
                    label={t(categoriesOpen ? "sidebar.hideCategories" : "sidebar.showCategories")}
                    className="right-2"
                  />
                )}
              </div>
              {foldsCategories && (
                <Collapse open={categoriesOpen} className="-mx-px">
                  <div className="px-px pb-1">
                    <CategorySidebarEntries inboxFolderId={null} />
                  </div>
                </Collapse>
              )}
            </Fragment>
          );
        })}

        <div className="flex items-center gap-3 w-full px-3 py-1.5 text-sm text-text-secondary">
          <span className="shrink-0"><Flag className="w-4 h-4" /></span>
          <span className="flex-1 min-w-0 truncate">{t("sidebar.flagColors")}</span>
          <span className="flex shrink-0">
            {flags.map(([flag, { bg, nameKey }]) => {
              const active = activeFilter === flag;
              return (
                <button
                  key={flag}
                  type="button"
                  onClick={() => toggleFlag(flag)}
                  aria-pressed={active}
                  aria-label={t(nameKey)}
                  title={t(nameKey)}
                  className="group w-4 h-6 flex items-center justify-center"
                >
                  <span
                    className={`w-2.5 h-2.5 rounded-full transition-transform ${active ? "" : "group-hover:scale-125"}`}
                    style={{ backgroundColor: bg, outline: active ? `1.5px solid ${bg}` : undefined, outlineOffset: 1.5 }}
                  />
                </button>
              );
            })}
          </span>
        </div>
      </div>
    </div>
  );
}

export function Sidebar() {
  const { t } = useTranslation();
  const setShowAccountWizard = useAppStore((s) => s.setShowAccountWizard);
  const accounts = useAppStore((s) => s.accounts);
  const setAccounts = useAppStore((s) => s.setAccounts);
  const setSelectedAccountId = useAppStore((s) => s.setSelectedAccountId);
  const setSelectedFolderId = useAppStore((s) => s.setSelectedFolderId);
  const setFolders = useAppStore((s) => s.setFolders);
  const sidebarCollapsed = useAppStore((s) => s.sidebarCollapsed);
  const toggleSidebar = useAppStore((s) => s.toggleSidebar);
  const syncLine = useSyncLineSource();
  const { data: fetchedAccounts } = useAccounts();
  const syncAll = useSyncAll();
  // Spins while the line shows a running account — not during a push sync too
  // short to show, and not during the moments a finished sync stays listed.
  const isAnySyncing = syncAll.isPending || Object.values(syncLine.state).some((e) => e.shown && e.outcome === "running");
  const startSyncAll = () => {
    syncLine.revealNext();
    syncAll.mutate();
  };

  useEffect(() => {
    if (fetchedAccounts) {
      setAccounts(fetchedAccounts);
      if (fetchedAccounts.length > 0 && !useAppStore.getState().selectedAccountId) {
        setSelectedAccountId(fetchedAccounts[0].id);
      }
    }
  }, [fetchedAccounts, setAccounts, setSelectedAccountId]);

  const selectedAccountId = useAppStore((s) => s.selectedAccountId);
  const { data: folders } = useFolders(selectedAccountId);
  useEffect(() => {
    if (folders) {
      setFolders(folders);
      // Auto-select only when NO view is active at all — a null folder id is
      // normal in filter/all-inbox/combined views, and selecting here would
      // hijack the open mail via the per-folder selection restore.
      const s = useAppStore.getState();
      const viewActive = s.activeFilter || s.showAllInboxes || s.activeCombinedFolder
        || s.activeCategory || s.showSnoozed || s.showScheduled || s.showAttachmentBrowser || s.showMailboxCheck || s.showTasks || s.showCalendar;
      if (folders.length > 0 && !s.selectedFolderId && !viewActive) {
        setSelectedFolderId(folders[0].id);
      }
    }
  }, [folders, setFolders, setSelectedFolderId]);

  // Swap to the icon tree only after the container's width animation.
  const [renderCollapsed, setRenderCollapsed] = useState(sidebarCollapsed);
  useEffect(() => {
    if (!sidebarCollapsed) {
      setRenderCollapsed(false);
      return;
    }
    const timer = setTimeout(() => setRenderCollapsed(true), 200);
    return () => clearTimeout(timer);
  }, [sidebarCollapsed]);
  const collapseTransition = sidebarCollapsed !== renderCollapsed;

  if (renderCollapsed) {
    return (
      <SyncLineContext.Provider value={syncLine}>
      <div className="flex flex-col h-full w-[52px] glass-sidebar relative isolate border-r border-border">
        <SidebarAmbient />
        <div className="p-2 flex flex-col items-center gap-2">
          <div className="relative w-full flex justify-center">
            <AnimatedSyncButton
              isSyncing={isAnySyncing}
              onClick={startSyncAll}
              size={16}
              alwaysVisible
              disabled={accounts.length === 0}
            />
            <SyncEdge accounts={accounts} className="absolute left-1 right-1 -bottom-1" />
          </div>
          <ComposeButton collapsed />
        </div>

        <Scroller className="flex-1 px-1.5 py-1">
          <ViewsSection collapsed />
          <TeamSection collapsed />

          {accounts.length > 0 && (
            <div className="h-px bg-border my-2" />
          )}

          {accounts.map((account) => (
            <AccountSection key={account.id} account={account} collapsed />
          ))}
        </Scroller>

        <div className="p-2 border-t border-border flex flex-col items-center gap-1">
          <MailExportProgress compact className="mb-1" />
          <Tooltip label={t("sidebar.addAccount")}>
            <button
              onClick={() => setShowAccountWizard(true)}
              aria-label={t("sidebar.addAccount")}
              className="p-1.5 rounded-md hover:bg-hover transition-colors text-text-secondary"
            >
              <Plus className="w-4 h-4" />
            </button>
          </Tooltip>
          <Tooltip label={t("sidebar.expandSidebar", { defaultValue: "Expand sidebar" })} shortcut="Mod+B">
            <button
              onClick={toggleSidebar}
              className="p-1.5 rounded-md hover:bg-hover transition-colors text-text-tertiary"
            >
              <PanelLeftOpen className="w-4 h-4" />
            </button>
          </Tooltip>
        </div>
      </div>
      </SyncLineContext.Provider>
    );
  }

  return (
    <SyncLineContext.Provider value={syncLine}>
    <div className={`flex flex-col h-full glass-sidebar relative isolate border-r border-border transition-opacity duration-150 ${collapseTransition ? "opacity-0" : "opacity-100"}`}>
      <SidebarAmbient />
      <div className="p-3">
        <div className="relative flex items-center justify-between mb-3">
          <SidebarTitle />
          <div className="flex items-center gap-1">
            <AnimatedSyncButton
              isSyncing={isAnySyncing}
              onClick={startSyncAll}
              size={16}
              alwaysVisible
              disabled={accounts.length === 0}
            />
            <ThemeToggle />
          </div>
          <SyncEdge accounts={accounts} className="absolute left-0 right-0 -bottom-[7px]" />
        </div>
        <ComposeButton />
      </div>

      <Scroller className="flex-1 px-2 py-1">
        <ViewsSection collapsed={false} />
        <TeamSection collapsed={false} />

        {accounts.length > 0 && (
          <>
            <div className="px-2 pt-3 pb-1.5 flex items-center gap-2">
              <div className="h-px flex-1 bg-linear-to-r from-transparent via-border to-transparent" />
              <span className="text-[11px] font-semibold uppercase tracking-widest text-text-tertiary">
                {t("sidebar.accounts")}
              </span>
              <div className="h-px flex-1 bg-linear-to-r from-border via-transparent to-transparent" />
              <Tooltip label={t("sidebar.addAccount")}>
                <button
                  onClick={() => setShowAccountWizard(true)}
                  aria-label={t("sidebar.addAccount")}
                  className="p-1 -my-1 rounded-md hover:bg-hover transition-colors text-text-tertiary hover:text-text-secondary"
                >
                  <Plus className="w-4 h-4" />
                </button>
              </Tooltip>
            </div>

            {accounts.map((account) => (
              <AccountSection key={account.id} account={account} collapsed={false} />
            ))}
          </>
        )}

        {accounts.length === 0 && (
          <div className="text-center py-8 px-4">
            <p className="text-sm text-text-tertiary mb-3">
              {t("sidebar.noAccounts")}
            </p>
            <Button
              variant="secondary"
              icon={<Plus />}
              onClick={() => setShowAccountWizard(true)}
            >
              {t("sidebar.addAccount")}
            </Button>
          </div>
        )}
      </Scroller>

      <SeasonSlot />

      <SidebarTools />

      <div className="p-3 border-t border-border">
        <MailExportProgress className="mb-3" />
        <div className="flex items-center justify-end">
          <Tooltip label={t("sidebar.collapseSidebar", { defaultValue: "Collapse sidebar" })} shortcut="Mod+B" className="shrink-0">
            <button
              onClick={toggleSidebar}
              className="p-1.5 rounded-md hover:bg-hover transition-colors text-text-tertiary shrink-0"
            >
              <PanelLeftClose className="w-4 h-4" />
            </button>
          </Tooltip>
        </div>
      </div>
    </div>
    </SyncLineContext.Provider>
  );
}
