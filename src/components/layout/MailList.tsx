import { useEffect, useLayoutEffect, useCallback, useState, useRef, useMemo, DragEvent } from "react";
import { useVirtualizer } from "@tanstack/react-virtual";
import { X, Mail as MailIcon, MailOpen, Check, Pin, Clock, CalendarClock, FileText, ShieldAlert, Folder, FolderInput, Archive, Paperclip, Inbox, MagnifierIcon, Send, Star, StarIcon, Trash2, Exclamation } from "../icons";
import { LightThread } from "../motion/LightThread";
import { MailStripe } from "./MailStripe";
import { StarToggleIcon } from "../motion/StarToggleIcon";
import { createPortal } from "react-dom";
import { useQueryClient } from "@tanstack/react-query";
import { FlagDots } from "../ui/FlagPicker";
import { GradientAvatar } from "../motion/GradientAvatar";
import { NumberTween } from "../motion/NumberTween";
import { MailContextMenu, type BulkMailAction } from "../ui/MailContextMenu";
import gsap from "gsap";
import { useShallow } from "zustand/react/shallow";
import { useAppStore } from "../../stores/appStore";
import type { FolderFilter } from "../../stores/appStore";
import { useTasksForMails, useLinkMailToTask } from "../../hooks/useTasks";
import { MailTaskChip } from "../tasks/MailTaskChip";
import { TaskPickerDialog } from "../tasks/TaskPickerDialog";
import { CreateTaskFromMail } from "../tasks/CreateTaskFromMail";
import { CategoryChip } from "../categories/CategoryChip";
import { ScamBadge } from "../scam/ScamBadge";
import { useCategoryMails, useSetMailCategory } from "../../hooks/useCategories";
import { useMails, useFilteredMails, useAllInboxMails, useCombinedFolderMails, useSnoozedMails, useToggleStar, useTogglePin, useToggleMailFlag, useFolders, starLeavesCurrentView } from "../../hooks/useAccounts";
import { useTeamSnapshot, useTeamAssignments, useAssignedMails, useAssignMail, useSetAssignmentStatus, useUnassignMail } from "../../hooks/useTeam";
import { indexAssignments, openAssignedTo } from "../../lib/team";
import { AssigneeChip } from "../ui/AssigneeChip";
import { useSearchMails } from "../../hooks/useSync";
import { useScroller } from "../../hooks/useScroller";
import { trashMail, archiveMail, toggleRead, countCombinedFolderMails, emptyAllTrash, emptyAllSpam, batchUpdateMails, snoozeMail, moveMail, listScheduledMails, cancelScheduledSend, setMailFlags } from "../../lib/tauri";
import type { Assignment, ScheduledMail, SearchResult, TeamMember } from "../../types";
import { useDialog } from "../ui/DialogProvider";
import { EmptyState, InboxZeroState, NoSearchResultsState } from "../ui/EmptyState";
import { DaylightSky } from "../motion/DaylightSky";
import { incrementArchivedToday, recordInboxZeroDay } from "../../lib/achievements";
import { SearchBar } from "./SearchBar";
import { MailListSkeleton } from "../ui/MailListSkeleton";
import { Skeleton } from "../ui/Skeleton";
import { LoadingCrossfade } from "../motion/LoadingCrossfade";
import { InboxZeroFlight } from "../motion/InboxZeroFlight";
import { ENTRANCE, prefersReducedMotion } from "../motion/tokens";
import { SWEEP_MAILS_EVENT, SWEEP_TWEEN, type SweepDetail } from "../motion/sweepMails";
import { playRowShifts, snapshotRows } from "../motion/rowShift";
import { launchSubjectFly } from "../motion/subjectFly";
import { flyIntoDropTarget } from "../motion/dropFlight";
import { keepRowsLeaving, withoutUnconfirmedMoves } from "../../lib/mailListSync";
import { moveTargets, type CopyGroup } from "../../lib/moveTargets";
import { useCopyGroups } from "../../hooks/useCopyGroups";
import { copyToOtherAccount } from "../../lib/copyMail";
import { useMailDeleteGuard } from "../../hooks/useMailDeleteGuard";
import { isAskingServerDelete, withServerDeleteWarning, type GuardedMail } from "../../lib/pop3Delete";
import { ContextMenu } from "../ui/ContextMenu";
import { FolderPicker, FOLDER_PICKER_WIDTH } from "../ui/FolderPicker";
import { Tooltip } from "../ui/Tooltip";
import { SNOOZE_PRESETS, toSnoozeStamp } from "../../lib/snooze";

/** Keeps the snooze menu right-aligned with the button that opens it. */
const SNOOZE_MENU_WIDTH = 176;
import { formatMailDate } from "../../lib/dateUtils";
import { absenceMeansMoved, isDateSort, parseMailSort } from "../../lib/mailSort";
import { buildListItems, rowEstimateFor, SEPARATOR_ESTIMATE, type ListItem } from "../../lib/mailListItems";
import { anchorAt, type ScrollAnchor } from "../../lib/scrollAnchor";
import { makeIsOutgoing } from "../../lib/outgoing";
import { MailSortMenu } from "./MailSortMenu";
import { runMailAction, toastError, causeMessage } from "../../lib/errorToast";
import { holdUntilMoved, invalidateMailListQueries, patchCachedMails } from "../../lib/mailQueries";
import { accumulate, decide, isHorizontalIntent } from "../../lib/swipe";
import { isListNavKey, nextCursor, pageSize, spanIds } from "../../lib/listKeys";
import { dedupListMails } from "../../lib/dedupListMails";
import { MAIL_FLAG_COLORS } from "../../types";
import type { Mail, MailFlag } from "../../types";
import { useTranslation } from "react-i18next";

function DragPreview({
  mail,
  initialPosition,
  grabOffset,
  width,
  nodeRef,
}: {
  mail: Mail | null;
  initialPosition: { x: number; y: number };
  grabOffset: { x: number; y: number };
  width: number;
  // The drag handler moves this node imperatively (style.left/top) — going
  // through React state re-rendered the whole list per drag event.
  nodeRef: React.MutableRefObject<HTMLDivElement | null>;
}) {
  const previewRef = useRef<HTMLDivElement | null>(null);
  const appSettings = useAppStore((s) => s.appSettings);
  const { t } = useTranslation();

  useEffect(() => {
    if (!previewRef.current || !mail) return;

    gsap.fromTo(previewRef.current,
      { scale: 1, boxShadow: "0 4px 20px rgba(0,0,0,0.1)" },
      { scale: 1.02, boxShadow: "0 15px 35px rgba(0,0,0,0.25)", duration: 0.15, ease: "power2.out" }
    );
  }, [mail]);

  if (!mail) return null;

  return createPortal(
    <div
      ref={(el) => {
        previewRef.current = el;
        nodeRef.current = el;
      }}
      className="fixed pointer-events-none z-9999"
      style={{
        // Position so the cursor stays where you grabbed it
        left: initialPosition.x - grabOffset.x,
        top: initialPosition.y - grabOffset.y,
        transform: "rotate(1deg)",
      }}
    >
      <div
        className="bg-surface border border-accent rounded-lg shadow-2xl px-4 py-3 relative overflow-hidden"
        style={{ width: width }}
      >
        <div className="absolute top-0 left-0 right-0 h-0.5 bg-linear-to-r from-accent via-purple-500 to-accent" />

        <div className="flex items-start gap-3">
          <div className="flex-1 min-w-0">
            <div className="flex items-center justify-between mb-0.5">
              <span className={`text-sm truncate ${!mail.is_read ? "font-semibold text-text" : "text-text-secondary"}`}>
                {mail.from.name || mail.from.email}
              </span>
              <span className={`text-xs shrink-0 ml-2 ${!mail.is_read ? "text-accent-text font-semibold" : "text-text-tertiary"}`}>
                {formatMailDate(mail.date, appSettings.use_24h_clock)}
              </span>
            </div>
            <div className={`text-sm truncate mb-0.5 ${!mail.is_read ? "font-semibold text-text" : "text-text-secondary"}`}>
              {mail.subject || t("compose.noSubject")}
            </div>
            <div className="text-xs text-text-tertiary truncate">
              {mail.snippet}
            </div>
            <div className="flex items-center gap-1.5 mt-1">
              {mail.high_priority && <Exclamation className="w-3 h-3 text-danger" strokeWidth={2.5} aria-label={t("mailList.highPriority")} />}
              {mail.is_starred && <StarIcon size={12} color="var(--c-warning)" />}
              {mail.has_attachments && <Paperclip className="w-3 h-3 text-text-tertiary" />}
            </div>
          </div>
        </div>
      </div>

      <div className="absolute inset-0 -z-10 bg-accent/30 blur-2xl rounded-lg scale-95 translate-y-2" />
    </div>,
    document.body
  );
}

function MailLoader() {
  const { t } = useTranslation();
  const containerRef = useRef<HTMLDivElement>(null);
  const envelopeRef = useRef<SVGGElement>(null);
  const linesRef = useRef<SVGRectElement[]>([]);

  useEffect(() => {
    if (!containerRef.current || !envelopeRef.current) return;

    gsap.fromTo(envelopeRef.current,
      { y: 12, opacity: 0 },
      { y: 0, opacity: 1, duration: 0.5, ease: "back.out(1.5)" }
    );

    linesRef.current.forEach((line, i) => {
      gsap.fromTo(line,
        { opacity: 0, scaleX: 0.5 },
        { opacity: 0.4, scaleX: 1, duration: 0.4, ease: "power2.out", delay: 0.3 + i * 0.1 }
      );
    });

    return () => {
      gsap.killTweensOf(envelopeRef.current);
      linesRef.current.forEach((line) => gsap.killTweensOf(line));
    };
  }, []);

  return (
    <div ref={containerRef} className="flex flex-col items-center justify-center py-16">
      <svg width="64" height="64" viewBox="0 0 64 64" className="text-accent mb-4">
        <g ref={envelopeRef}>
          {/* Envelope body */}
          <rect x="8" y="20" width="48" height="32" rx="4" fill="none" stroke="currentColor" strokeWidth="2" />
          {/* Envelope flap */}
          <path d="M8 24 L32 40 L56 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" />
        </g>
      </svg>

      {/* Shimmer lines */}
      <div className="space-y-2 w-48">
        {[0, 1, 2].map((i) => (
          <div key={i} className="flex items-center gap-2">
            <svg width="100%" height="8" className="text-text-tertiary">
              <rect
                ref={(el) => { if (el) linesRef.current[i] = el; }}
                x="0"
                y="0"
                width={`${80 - i * 15}%`}
                height="8"
                rx="4"
                fill="currentColor"
                opacity="0.2"
              />
            </svg>
          </div>
        ))}
      </div>

      <p className="text-sm text-text-tertiary mt-4">{t("mailList.loadingEmails")}</p>
    </div>
  );
}

function getEmptyIcon(folderType?: string, combinedFolder?: string | null, activeFilter?: string | null, showAllInboxes?: boolean): React.ReactNode {
  if (showAllInboxes) return <Inbox className="w-10 h-10" />;
  if (activeFilter === "starred") return <Star className="w-10 h-10" />;
  const type = folderType || combinedFolder || "default";
  switch (type) {
    case "inbox": return <Inbox className="w-10 h-10" />;
    case "sent": return <Send className="w-10 h-10" />;
    case "drafts": return <FileText className="w-10 h-10" />;
    case "trash": return <Trash2 className="w-10 h-10" />;
    case "spam": return <ShieldAlert className="w-10 h-10" />;
    case "archive": return <Archive className="w-10 h-10" />;
    case "custom": return <Folder className="w-10 h-10" />;
    default: return <Folder className="w-10 h-10" />;
  }
}

function ScheduledMailsView() {
  const { t } = useTranslation();
  const appSettings = useAppStore((s) => s.appSettings);
  const [scheduledMails, setScheduledMails] = useState<ScheduledMail[]>([]);
  const [loading, setLoading] = useState(true);
  const [scheduledLoaded, setScheduledLoaded] = useState(false);

  const fetchScheduled = useCallback(() => {
    listScheduledMails()
      .then((list) => {
        setScheduledMails(list);
        setScheduledLoaded(true);
      })
      .catch((e) => console.error("[listScheduledMails]", e))
      .finally(() => setLoading(false));
  }, []);

  useEffect(() => {
    fetchScheduled();
    const interval = setInterval(() => {
      if (document.hidden) return;
      fetchScheduled();
    }, 30000);
    return () => clearInterval(interval);
  }, [fetchScheduled]);

  function handleCancel(draftId: string) {
    cancelScheduledSend(draftId)
      .then(() => {
        setScheduledMails((prev) => prev.filter((m) => m.id !== draftId));
      })
      .catch((e) => toastError(e, "errors.cancelScheduled"));
  }

  function formatScheduledDate(dateStr: string) {
    try {
      if (!dateStr) return "";
      const d = new Date(dateStr.replace(" ", "T") + "Z");
      if (isNaN(d.getTime())) return dateStr;
      return d.toLocaleString(appSettings.language || "en", {
        month: "short", day: "numeric", hour: "2-digit", minute: "2-digit",
        hour12: !appSettings.use_24h_clock,
      });
    } catch {
      return dateStr;
    }
  }

  if (loading) {
    return (
      <div className="flex-1 overflow-hidden">
        {Array.from({ length: 6 }).map((_, i) => (
          <div key={i} className="px-4 py-3 border-b border-border">
            <Skeleton width={`${55 + (i % 3) * 12}%`} height="0.875rem" rounded="sm" />
            <Skeleton width={`${60 + (i % 2) * 15}%`} height="0.75rem" rounded="sm" className="mt-1.5" />
            <Skeleton width="90px" height="0.75rem" rounded="sm" className="mt-1.5" />
          </div>
        ))}
      </div>
    );
  }

  if (!scheduledLoaded) {
    return (
      <div className="flex-1 flex items-center justify-center">
        <div className="text-text-tertiary">—</div>
      </div>
    );
  }

  if (scheduledMails.length === 0) {
    return (
      <EmptyState
        icon={<CalendarClock className="w-10 h-10 text-text-tertiary" />}
        title={t("scheduled.noScheduled")}
        description={t("scheduled.noScheduledDesc")}
      />
    );
  }

  return (
    <div className="flex-1 overflow-y-auto scrollbar-thin">
      {scheduledMails.map((mail) => {
        const recipients = (() => { try { return (JSON.parse(mail.to_addresses) as string[]).join(", "); } catch { return mail.to_addresses; } })();
        return (
          <div key={mail.id} className="px-4 py-3 border-b border-border hover:bg-hover transition-colors">
            <div className="flex items-start justify-between gap-2">
              <div className="flex-1 min-w-0">
                <p className="text-sm font-medium text-text truncate">{mail.subject || t("compose.noSubject")}</p>
                <p className="text-xs text-text-tertiary truncate mt-0.5">{t("common.to")}: {recipients}</p>
                <div className="flex items-center gap-1.5 mt-1.5">
                  <CalendarClock className="w-3.5 h-3.5 text-accent" />
                  <span className="text-xs text-accent font-medium">{formatScheduledDate(mail.scheduled_at)}</span>
                </div>
              </div>
              <button
                onClick={() => handleCancel(mail.id)}
                className="shrink-0 p-1.5 rounded-md hover:bg-danger/10 text-text-tertiary hover:text-danger transition-colors"
                title={t("scheduled.cancel")}
                aria-label={t("scheduled.cancel")}
              >
                <X className="w-4 h-4" />
              </button>
            </div>
          </div>
        );
      })}
    </div>
  );
}

/** Render text with [[hl]]...[[/hl]] markers as highlighted spans */
function HighlightedText({ text }: { text: string }) {
  if (!text) return null;
  const parts = text.split(/\[\[hl\]\]|\[\[\/hl\]\]/);
  return (
    <>
      {parts.map((part, i) =>
        i % 2 === 1 ? (
          <mark key={i} className="bg-accent/30 text-text rounded-sm px-0.5">
            {part}
          </mark>
        ) : (
          <span key={i}>{part}</span>
        )
      )}
    </>
  );
}

function SearchResultsList({ results, isLoading, selectedMailId, setSelectedMailId, appSettings }: {
  results: SearchResult[] | undefined;
  isLoading: boolean;
  selectedMailId: string | null;
  setSelectedMailId: (id: string | null) => void;
  appSettings: { use_24h_clock: boolean };
}) {
  const { t } = useTranslation();

  if (isLoading) {
    return (
      <div className="flex-1 overflow-hidden px-4 py-3 space-y-3">
        {Array.from({ length: 6 }).map((_, i) => (
          <div key={i} className="flex items-start gap-3">
            <Skeleton width="36px" height="36px" rounded="full" className="shrink-0" />
            <div className="flex-1 space-y-1.5">
              <Skeleton width={`${55 + (i % 3) * 12}%`} height="0.75rem" rounded="sm" />
              <Skeleton width={`${70 + (i % 2) * 15}%`} height="0.75rem" rounded="sm" />
            </div>
          </div>
        ))}
      </div>
    );
  }

  if (results && results.length === 0) {
    return <NoSearchResultsState query={useAppStore.getState().searchQuery} />;
  }

  if (!results) return null;

  return (
    <div className="flex-1 overflow-y-auto scrollbar-thin">
      <div className="px-4 py-1.5 bg-bg sticky top-0 z-10 flex items-center gap-2">
        <span className="text-[11px] font-semibold uppercase tracking-widest text-text-tertiary">
          {t("mailDetail.searchResults", { count: results.length, query: useAppStore.getState().searchQuery })}
        </span>
        <div className="flex-1 h-px bg-border" />
      </div>
      {/* Same construction as the regular mail rows (stripe, avatar, spacing),
          so toggling search doesn't switch to a different-looking list. */}
      {results.map((result) => (
        <button
          key={result.mail_id}
          onClick={() => setSelectedMailId(result.mail_id)}
          className={`relative w-[calc(100%-1rem)] mx-2 my-px text-left select-none px-4 py-2.5 rounded-control transition-colors ${
            selectedMailId === result.mail_id ? "tile-raised" : "hover:bg-hover"
          }`}
        >
          <MailStripe unread={!result.is_read} starred={false} />
          <div className="flex items-start gap-3">
            <div className="shrink-0">
              <GradientAvatar
                name={result.from_name || result.from_email}
                email={result.from_email}
                size={36}
              />
            </div>
            <div className="flex-1 min-w-0">
              <div className="flex items-center justify-between mb-0.5">
                <span className={`mail-read-text text-sm truncate ${!result.is_read ? "font-semibold text-text" : "text-text-secondary"}`}>
                  {result.from_name || result.from_email}
                </span>
                <div className="flex items-center gap-2 shrink-0 ml-2">
                  {result.has_attachments && (
                    <Paperclip className="w-3 h-3 text-text-tertiary" />
                  )}
                  {result.folder_name && (
                    <span className="text-[11px] px-1.5 py-0.5 rounded bg-surface-alt text-text-tertiary">
                      {result.folder_name}
                    </span>
                  )}
                  <span className={`text-xs ${!result.is_read ? "text-accent-text font-semibold" : "text-text-tertiary"}`}>
                    {formatMailDate(result.date, appSettings.use_24h_clock)}
                  </span>
                </div>
              </div>
              <div className={`mail-read-text text-sm mb-0.5 truncate ${!result.is_read ? "font-semibold text-text" : "text-text-secondary"}`}>
                {result.subject}
              </div>
              {result.snippet && (
                <div className="text-xs text-text-tertiary truncate">
                  <HighlightedText text={result.snippet} />
                </div>
              )}
            </div>
          </div>
        </button>
      ))}
    </div>
  );
}

interface VirtualMailListProps {
  listRef: React.RefObject<HTMLDivElement | null>;
  viewKey: string;
  filteredMails: Mail[];
  taskCounts: Record<string, number>;
  assignments: Map<string, Assignment>;
  members: Map<string, TeamMember>;
  selectedMailIndex: number;
  selectedMailId: string | null;
  selectedMailIds: Set<string>;
  multiSelectMode: boolean;
  appSettings: { use_24h_clock: boolean };
  dateGroupLabels: Record<string, string>;
  showDateGroups: boolean;
  isOutgoing: (mail: Mail) => boolean;
  snoozeMenuMailId: string | null;
  openSnoozeMenu: (e: React.MouseEvent, mail: Mail) => void;
  moveMenuMailId: string | null;
  openMoveMenu: (e: React.MouseEvent, mail: Mail) => void;
  hasNextPage: boolean | undefined;
  isFetchingNextPage: boolean;
  handleListScroll: (e: React.UIEvent<HTMLDivElement>) => void;
  handleMailClick: (e: React.MouseEvent | React.KeyboardEvent, mail: Mail, index: number) => void;
  handleContextMenu: (e: React.MouseEvent, mail: Mail) => void;
  handleDragStart: (e: DragEvent<HTMLDivElement>, mail: Mail) => void;
  handleDrag: (e: DragEvent<HTMLDivElement>) => void;
  handleDragEnd: () => void;
  setMailItemRef: (id: string, el: HTMLDivElement | null) => void;
  setMails: (updater: Mail[] | ((prev: Mail[]) => Mail[])) => void;
  toggleMailSelection: (id: string) => void;
  toggleStarMutation: { mutate: (id: string, opts?: { onError?: () => void }) => void };
  setPendingRemoveIds: (ids: string[]) => void;
  invalidateMailQueries: () => void;
  archiveMail: (id: string) => Promise<unknown>;
  onTrashMail: (mail: GuardedMail, onStart?: () => void) => void;
  snoozeMail: (id: string, until: string) => Promise<unknown>;
  onArchiveSuccess: (archivedIds: string[], preActionVisible: number) => void;
  t: (key: string, options?: Record<string, unknown>) => string;
}

const SKY_FADE = "linear-gradient(to bottom, transparent, black 72px)";

// Per view, anchored on the top row so mail arriving above it doesn't shift the spot.
const scrollAnchors = new Map<string, ScrollAnchor>();

const listItemKey = (item: ListItem) => (item.kind === "separator" ? item.key : item.mail.id);

function VirtualMailList({
  listRef,
  viewKey,
  filteredMails,
  taskCounts,
  assignments,
  members,
  selectedMailIndex,
  selectedMailId,
  selectedMailIds,
  multiSelectMode,
  appSettings,
  dateGroupLabels,
  showDateGroups,
  isOutgoing,
  snoozeMenuMailId,
  openSnoozeMenu,
  moveMenuMailId,
  openMoveMenu,
  hasNextPage,
  isFetchingNextPage,
  handleListScroll,
  handleMailClick,
  handleContextMenu,
  handleDragStart,
  handleDrag,
  handleDragEnd,
  setMailItemRef,
  setMails,
  toggleMailSelection,
  toggleStarMutation,
  setPendingRemoveIds,
  invalidateMailQueries,
  archiveMail,
  onTrashMail,
  snoozeMail,
  onArchiveSuccess,
  t,
}: VirtualMailListProps) {
  // Themed overlay scrollbar on the virtualized list (keeps listRef as the
  // scroll viewport, so the virtualizer and onScroll keep working).
  const { host: listHostRef } = useScroller(listRef, { virtualized: true });
  const queryClient = useQueryClient();

  const virtualItems = useMemo<ListItem[]>(
    () => buildListItems(filteredMails, dateGroupLabels, showDateGroups),
    [filteredMails, dateGroupLabels, showDateGroups],
  );

  // Read once per render — estimateSize runs for every index, and a DOM
  // attribute read per item adds up on long folders.
  const density = document.documentElement.getAttribute("data-density");
  const rowEstimate = rowEstimateFor(density);

  const rowVirtualizer = useVirtualizer({
    count: virtualItems.length + (hasNextPage || isFetchingNextPage ? 1 : 0),
    getScrollElement: () => listRef.current,
    estimateSize: (i) => {
      if (i >= virtualItems.length) return 40;
      if (virtualItems[i].kind === "separator") return SEPARATOR_ESTIMATE;
      return rowEstimate;
    },
    overscan: 8,
    measureElement: (el: Element) => el.getBoundingClientRect().height,
    // Stable per-item key so cached measurements stay tied to the right
    // item when the list mutates (mails archived/trashed/added). Without
    // this, the virtualizer keys by index → after a mutation, old heights
    // get applied to different items, causing overlaps and gaps.
    getItemKey: (i: number) => {
      if (i >= virtualItems.length) return "__spinner";
      const item = virtualItems[i];
      return item.kind === "separator" ? item.key : item.mail.id;
    },
  });

  // Returning to a view lands where it was left; a view never scrolled starts at the top.
  const pendingAnchor = useRef<{ anchor: ScrollAnchor; stale: ListItem[] | null; at: number } | null>(null);
  const committedItems = useRef<ListItem[] | null>(null);
  useLayoutEffect(() => {
    const anchor = scrollAnchors.get(viewKey);
    // Until the new view's rows arrive, the list still holds the previous view's.
    pendingAnchor.current = anchor ? { anchor, stale: committedItems.current, at: Date.now() } : null;
    if (!anchor) listRef.current?.scrollTo({ top: 0 });
  }, [viewKey]); // eslint-disable-line react-hooks/exhaustive-deps

  useLayoutEffect(() => {
    const pending = pendingAnchor.current;
    const stale = pending !== null && virtualItems === pending.stale;
    committedItems.current = virtualItems;
    if (!pending) {
      // Rows changing under a scrolled list (new mail above, say) must not move what is on screen.
      const anchor = scrollAnchors.get(viewKey);
      const el = listRef.current;
      const index = anchor ? virtualItems.findIndex((item) => listItemKey(item) === anchor.key) : -1;
      if (!anchor || !el || index < 0) return;
      const start = rowVirtualizer.getOffsetForIndex(index, "start")?.[0];
      if (start !== undefined && Math.abs(el.scrollTop - (start + anchor.offset)) > 1) rowVirtualizer.scrollToOffset(start + anchor.offset);
      // New rows sit at estimated heights until measured a frame later; settle on the real position.
      let frames = 4;
      const settle = () => {
        const row = el.querySelector<HTMLElement>(`[data-row-key="${anchor.key}"]`);
        if (row) {
          const drift = row.getBoundingClientRect().top - el.getBoundingClientRect().top + anchor.offset;
          if (Math.abs(drift) > 0.5) el.scrollTop += drift;
        }
        if (--frames > 0) requestAnimationFrame(settle);
      };
      requestAnimationFrame(settle);
      return;
    }
    if (stale) return;
    if (virtualItems.length === 0 && Date.now() - pending.at < 1500) return;
    pendingAnchor.current = null;
    const index = virtualItems.findIndex((item) => listItemKey(item) === pending.anchor.key);
    if (index < 0) {
      listRef.current?.scrollTo({ top: 0 });
      return;
    }
    const start = rowVirtualizer.getOffsetForIndex(index, "start")?.[0] ?? 0;
    rowVirtualizer.scrollToOffset(start + pending.anchor.offset);
  }, [virtualItems]); // eslint-disable-line react-hooks/exhaustive-deps

  const rememberScroll = useCallback(() => {
    const el = listRef.current;
    if (!el || pendingAnchor.current) return;
    const anchor = anchorAt(
      rowVirtualizer.getVirtualItems(),
      (i) => (i < virtualItems.length ? listItemKey(virtualItems[i]) : null),
      el.scrollTop,
    );
    if (anchor) scrollAnchors.set(viewKey, anchor);
    else scrollAnchors.delete(viewKey);
  }, [listRef, rowVirtualizer, virtualItems, viewKey]);

  // Scroll selected mail into view when keyboard-navigating (j/k). Keyed on the mail, not
  // its index: new mail above shifts the index, and that must not scroll the list.
  useEffect(() => {
    if (selectedMailIndex < 0) return;
    const vIdx = virtualItems.findIndex(
      (it) => it.kind === "mail" && it.mailIndex === selectedMailIndex
    );
    if (vIdx >= 0) {
      rowVirtualizer.scrollToIndex(vIdx, { align: "auto" });
    }
  }, [selectedMailId]); // eslint-disable-line react-hooks/exhaustive-deps

  // Fade newly paginated rows in once. virtualItems grows when a next page
  // loads; rows whose virtual index is >= the previous count are "new". Guard
  // with a Set so re-virtualization during scroll never re-animates a row, and
  // clear it when the list shrinks (folder reload — handled by the entrance
  // staggers, not here).
  const prevItemCountRef = useRef(virtualItems.length);
  const prevFirstKeyRef = useRef<string | null>(virtualItems[0] ? listItemKey(virtualItems[0]) : null);
  const animatedIndicesRef = useRef<Set<number>>(new Set());
  useEffect(() => {
    const prev = prevItemCountRef.current;
    const len = virtualItems.length;
    const firstKey = virtualItems[0] ? listItemKey(virtualItems[0]) : null;
    // Mail arriving on top also grows the list, but shifts every index; its
    // entrance is the row glide's job, and fading "the last indices" here
    // would blink rows at the bottom instead.
    const prepended = firstKey !== prevFirstKeyRef.current;
    prevFirstKeyRef.current = firstKey;
    if (len < prev || prepended) {
      animatedIndicesRef.current.clear();
    }
    prevItemCountRef.current = len;
    if (prefersReducedMotion() || prev === 0 || len <= prev || prepended || !listRef.current) return;
    const nodes = listRef.current.querySelectorAll<HTMLElement>("[data-index]");
    nodes.forEach((node) => {
      const idx = Number(node.dataset.index);
      if (idx >= prev && idx < len && !animatedIndicesRef.current.has(idx)) {
        animatedIndicesRef.current.add(idx);
        // Opacity only: these are the virtualizer's absolutely-positioned
        // wrapper nodes whose `transform: translateY(start)` carries the row
        // position. Animating `y` here would clobber that transform and make
        // rows collapse/overlap. (The slide lives on the inner button entrance
        // staggers, which target elements without a position transform.)
        gsap.fromTo(
          node,
          { opacity: 0 },
          { opacity: 1, duration: ENTRANCE.duration, ease: ENTRANCE.ease }
        );
      }
    });
  }, [virtualItems.length, listRef]);

  // Swipe state lives entirely in refs; the row content is moved imperatively.
  const swipe = useRef({ mailId: null as string | null, offset: 0, timer: 0 as number, fired: false, firedAt: 0 });
  const swipeTargets = useRef(new Map<string, HTMLDivElement>());

  // The debounce timer above is per-gesture, not per-row-lifetime — if
  // VirtualMailList (or the row) unmounts mid-debounce, a pending settle
  // must not fire against a row no longer on screen.
  useEffect(() => {
    return () => window.clearTimeout(swipe.current.timer);
  }, []);

  const settleSwipe = useCallback((trigger: (action: "archive" | "trash", mailId: string, onStart: () => void) => void) => {
    const s = swipe.current;
    if (!s.mailId) return;
    const el = swipeTargets.current.get(s.mailId);
    // style.overflow is set on the row root at episode start (see the wheel
    // handler) so the row clips its own translation only while a swipe is
    // actually in flight — static overflow-hidden on the row clipped the
    // snooze dropdown, which is taller than the row.
    const clearRootOverflow = () => {
      const root = el && el.parentElement;
      if (!root) return;
      root.style.overflow = "";
      const reveal = root.firstElementChild as HTMLElement | null;
      if (reveal) reveal.style.opacity = "";
    };
    if (s.fired) {
      // Already resolved by an earlier call (e.g. a new episode starting on
      // a different row reclaims this one) — the fire-time tween below owns
      // its own completion; just release the latch, nothing to animate.
      s.mailId = null;
      s.offset = 0;
      return;
    }
    const snapBack = (target: HTMLDivElement) =>
      gsap.to(target, { x: 0, duration: 0.25, ease: "elastic.out(0.9, 0.6)", onComplete: clearRootOverflow });
    const action = decide(s.offset);
    if (action && el) {
      s.fired = true;
      s.firedAt = performance.now();
      const exit = s.offset > 0 ? 400 : -400;
      let started = false;
      trigger(action, s.mailId, () => {
        started = true;
        // Slide fully out in the swipe direction; the optimistic removal unmounts it.
        gsap.to(el, { x: exit, opacity: 0, duration: 0.18, ease: "power2.in", overwrite: true, onComplete: clearRootOverflow });
      });
      // A delete waiting for confirmation leaves the row where it was.
      if (!started) snapBack(el);
      s.offset = 0;
      return;
    }
    if (action && !el) {
      // Row unmounted mid-debounce — stale gesture, don't act on a mail
      // that's no longer on screen.
      s.mailId = null;
      s.offset = 0;
      return;
    }
    // Under threshold: snap back.
    if (el) snapBack(el);
    s.mailId = null;
    s.offset = 0;
  }, []);

  // Reuses the exact archive/trash action bodies from the hover button and
  // context-menu handlers below — swipe just needs them addressable by id.
  const triggerSwipeAction = useCallback((action: "archive" | "trash", mailId: string, onStart: () => void) => {
    if (action === "archive") {
      onStart();
      const preActionVisible = filteredMails.length;
      setPendingRemoveIds([mailId]);
      runMailAction(() => archiveMail(mailId), {
        errorKey: "errors.archive",
        invalidate: invalidateMailQueries,
        onPendingClear: () => setPendingRemoveIds([]),
        onSuccess: () => onArchiveSuccess([mailId], preActionVisible),
      });
    } else {
      onTrashMail(filteredMails.find((m) => m.id === mailId) ?? { id: mailId }, onStart);
    }
  }, [filteredMails, setPendingRemoveIds, invalidateMailQueries, archiveMail, onTrashMail, onArchiveSuccess]);

  return (
    <div ref={listHostRef} className="flex flex-1 min-h-0">
      <div
        ref={listRef}
        className="flex-1 overflow-y-auto overscroll-contain flex flex-col"
        style={{ contain: "strict" }}
        onScroll={(e) => {
          handleListScroll(e);
          rememberScroll();
        }}
      >
        <div
          className="shrink-0"
          style={{
            height: rowVirtualizer.getTotalSize(),
            width: "100%",
            position: "relative",
          }}
        >
          {rowVirtualizer.getVirtualItems().map((vRow) => {
            if (vRow.index >= virtualItems.length) {
              return (
                <div
                  key="__spinner"
                  data-index={vRow.index}
                  data-row-key="__spinner"
                  ref={rowVirtualizer.measureElement}
                  style={{
                    position: "absolute",
                    top: 0,
                    left: 0,
                    width: "100%",
                    transform: `translateY(${vRow.start}px)`,
                  }}
                  className="flex justify-center py-3"
                >
                  {isFetchingNextPage && (
                    <LightThread form="area" width={140} label={t("common.loading")} />
                  )}
                </div>
              );
            }

            const item = virtualItems[vRow.index];

            if (item.kind === "separator") {
              return (
                <div
                  key={item.key}
                  data-index={vRow.index}
                  data-row-key={item.key}
                  ref={rowVirtualizer.measureElement}
                  style={{
                    position: "absolute",
                    top: 0,
                    left: 0,
                    width: "100%",
                    transform: `translateY(${vRow.start}px)`,
                    zIndex: 10,
                  }}
                  className="px-4 py-1.5 bg-bg flex items-center gap-2"
                >
                  <span className="text-[11px] font-semibold uppercase tracking-widest text-text-tertiary">
                    {item.label}
                  </span>
                  <div className="flex-1 h-px bg-border" />
                </div>
              );
            }

            const { mail, mailIndex } = item;
            const isSelected = selectedMailIds.has(mail.id);
            const recipient = isOutgoing(mail) ? mail.to[0] : undefined;

            return (
              <div
                key={mail.id}
                data-index={vRow.index}
                data-row-key={mail.id}
                ref={rowVirtualizer.measureElement}
                style={{
                  position: "absolute",
                  top: 0,
                  left: 0,
                  width: "100%",
                  transform: `translateY(${vRow.start}px)`,
                  zIndex: selectedMailId === mail.id ? 1 : undefined,
                }}
              >
                <div
                  ref={(el) => {
                    setMailItemRef(mail.id, el);
                    if (!el) return;
                    // Non-passive: React's onWheel is registered passive at the
                    // root, so e.preventDefault() there would silently no-op
                    // (and warn). A native listener is the only way to actually
                    // suppress the browser's horizontal scroll/navigation here.
                    const handleWheel = (e: WheelEvent) => {
                      if (prefersReducedMotion() || multiSelectMode) return;
                      if (!isHorizontalIntent(e.deltaX, e.deltaY)) return;
                      e.preventDefault();
                      const s = swipe.current;
                      // Already actioned this row (latch held past settle) —
                      // ignore trailing wheel ticks (trackpad momentum) so a
                      // quick second swipe can't double-trigger the action.
                      // Momentum dies within ~half a second; past that the same
                      // mail id means the row legitimately re-appeared (e.g.
                      // archived, then the archive folder opened), so release
                      // the latch instead of deadening the gesture forever.
                      if (s.mailId === mail.id && s.fired) {
                        if (performance.now() - s.firedAt < 600) return;
                        s.mailId = null;
                        s.fired = false;
                      }
                      if (s.mailId !== mail.id) {
                        settleSwipe(triggerSwipeAction);
                        s.mailId = mail.id;
                        s.offset = 0;
                        s.fired = false;
                        // Clip this row's own translation and show its reveal
                        // labels for the episode's duration only — both cleared
                        // again in settleSwipe's tween onComplete once the
                        // gesture resolves.
                        el.style.overflow = "hidden";
                        const reveal = el.firstElementChild as HTMLElement | null;
                        if (reveal) reveal.style.opacity = "1";
                      }
                      s.offset = accumulate(s.offset, e.deltaX);
                      const target = swipeTargets.current.get(mail.id);
                      if (target) gsap.set(target, { x: s.offset });
                      window.clearTimeout(s.timer);
                      s.timer = window.setTimeout(() => settleSwipe(triggerSwipeAction), 140);
                    };
                    el.addEventListener("wheel", handleWheel, { passive: false });
                    return () => {
                      el.removeEventListener("wheel", handleWheel);
                      setMailItemRef(mail.id, null);
                    };
                  }}
                  role="button"
                  tabIndex={0}
                  data-mail-row=""
                  onClick={(e) => handleMailClick(e, mail, mailIndex)}
                  onKeyDown={(e) => {
                    if (e.key !== "Enter" && e.key !== " ") return;
                    e.preventDefault();
                    handleMailClick(e, mail, mailIndex);
                  }}
                  onContextMenu={(e) => handleContextMenu(e, mail)}
                  draggable={!multiSelectMode}
                  onDragStart={(e) => handleDragStart(e, mail)}
                  onDrag={handleDrag}
                  onDragEnd={handleDragEnd}
                  className="relative group/mail mail-item-draggable select-none w-full text-left px-2 py-px transition-colors cursor-pointer"
                >
                  {/* Reveal layers for trackpad swipe. Shown only while a swipe
                      episode is active (inline opacity, same lifecycle as the
                      overflow clip): selection tints are alpha
                      colors, so at rest the labels would shine through them. */}
                  <div aria-hidden className="absolute inset-0 flex items-center justify-between px-5 pointer-events-none opacity-0">
                    <span className="flex items-center gap-1.5 text-success text-xs font-medium"><Archive className="w-4 h-4" />{t("mailList.batchArchive")}</span>
                    <span className="flex items-center gap-1.5 text-danger text-xs font-medium">{t("mailList.batchTrash")}<Trash2 className="w-4 h-4" /></span>
                  </div>
                  {/* The row root's px-2 py-px is the tile gutter, inside the measured height. */}
                  <div
                    ref={(el) => { if (el) swipeTargets.current.set(mail.id, el); else swipeTargets.current.delete(mail.id); }}
                    className={`mail-row-body relative px-4 py-2.5 rounded-control transition-colors ${
                      isSelected
                        ? "bg-accent/15"
                        : selectedMailId === mail.id
                        ? "tile-raised"
                        : mailIndex === selectedMailIndex
                        ? "bg-hover"
                        // group-hover statt hover: Die Aktionsleiste ist ein
                        // Geschwister dieses Elements. Über ihr verlöre die Zeile
                        // sonst ihr :hover, und der Hintergrund flackert weg.
                        : "bg-bg group-hover/mail:bg-hover"
                    }`}
                  >
                  {/* Gold = starred, accent = unread (blue under amber/orange so it stays apart from gold). */}
                  <MailStripe unread={!mail.is_read} starred={mail.is_starred} />
                  <div className="flex items-start gap-3">
                    {multiSelectMode ? (
                      <div
                        className="shrink-0"
                        onClick={(e) => {
                          e.stopPropagation();
                          toggleMailSelection(mail.id);
                        }}
                      >
                        <div
                          className={`w-7 h-7 rounded-full flex items-center justify-center transition-colors ${
                            isSelected
                              ? "bg-accent text-white"
                              : "border-2 border-border-light hover:border-accent"
                          }`}
                        >
                          {isSelected && <Check className="w-4 h-4" strokeWidth={3} />}
                        </div>
                      </div>
                    ) : (
                      <div className="relative shrink-0 group/check">
                        <GradientAvatar
                          name={recipient ? recipient.name : mail.from.name}
                          email={recipient ? recipient.email : mail.from.email}
                          size={36}
                          className="group-hover/check:invisible"
                        />
                        <div
                          className="absolute inset-0 invisible group-hover/check:visible flex items-center justify-center"
                          onClick={(e) => {
                            e.stopPropagation();
                            toggleMailSelection(mail.id);
                          }}
                        >
                          {/* Opaque fill: row backgrounds can be alpha tints, and
                              the old border-light ring was invisible on them. */}
                          <div className="w-7 h-7 rounded-full bg-surface border-2 border-accent hover:bg-accent/10 flex items-center justify-center transition-colors" />
                        </div>
                      </div>
                    )}

                    <div className="flex-1 min-w-0">
                      <div className="flex items-baseline gap-2">
                        <span
                          className={`mail-read-text flex-1 min-w-0 truncate text-sm ${
                            !mail.is_read ? "font-semibold text-text" : "text-text-secondary"
                          }`}
                        >
                          {recipient
                            ? t("mailList.toRecipient", { name: recipient.name || recipient.email })
                            : mail.from.name || mail.from.email}
                        </span>
                        {/* Not on the subject line: the hover actions cover its right end. */}
                        <ScamBadge mail={mail} />
                        <CategoryChip mail={mail} />
                        <span className={`shrink-0 text-xs tabular-nums ${!mail.is_read ? "text-accent-text font-semibold" : "text-text-tertiary"}`}>
                          {formatMailDate(mail.date, appSettings.use_24h_clock)}
                        </span>
                      </div>

                      <div className="mt-0.5 flex items-center gap-2">
                        <span
                          data-subject
                          className={`mail-read-text flex-1 min-w-0 truncate text-sm ${
                            !mail.is_read ? "font-semibold text-text" : "text-text-secondary"
                          }`}
                        >
                          {mail.subject || t("compose.noSubject")}
                        </span>
                        {(mail.high_priority || mail.is_pinned || mail.is_starred || (mail.flags && mail.flags.length > 0) || mail.has_attachments || taskCounts[mail.id] > 0 || assignments.has(mail.message_id)) && (
                          <span className="flex shrink-0 items-center gap-1.5 text-text-tertiary">
                            {mail.high_priority && <Exclamation className="w-3 h-3 text-danger" strokeWidth={2.5} aria-label={t("mailList.highPriority")} />}
                            {mail.is_pinned && <Pin className="w-3 h-3 text-accent" />}
                            {mail.is_starred && <StarIcon size={12} color="var(--c-warning)" />}
                            {mail.flags && mail.flags.length > 0 && <FlagDots flags={mail.flags} size={9} />}
                            {mail.has_attachments && <Paperclip className="w-3 h-3" />}
                            {assignments.has(mail.message_id) && (
                              <AssigneeChip
                                member={members.get(assignments.get(mail.message_id)!.assigned_to)}
                                done={assignments.get(mail.message_id)!.status === "done"}
                              />
                            )}
                            {taskCounts[mail.id] > 0 && <MailTaskChip count={taskCounts[mail.id]} t={t} />}
                          </span>
                        )}
                      </div>

                      <div className="mt-0.5 truncate text-[13px] leading-4 text-text-secondary">{mail.snippet}</div>
                    </div>
                  </div>
                  </div>
                  {/* Bewusst ohne Fade: Eine opacity-Transition legt die Leiste in
                      WebKit auf eine GPU-Ebene, und mit ihr die ganze Zeile (der
                      Virtualizer positioniert sie per translateY). Der Text wird
                      dann für die Dauer der Transition unscharf. */}
                  {!multiSelectMode && (
                    <div
                      className="absolute right-2 top-1/2 -translate-y-1/2 flex gap-1 opacity-0 group-hover/mail:opacity-100 pointer-events-none group-hover/mail:pointer-events-auto group-focus-within/mail:opacity-100 group-focus-within/mail:pointer-events-auto"
                      onClick={(e) => e.stopPropagation()}
                    >
                      <Tooltip label={t("mailDetail.archive")}>
                        <button
                          onClick={(e) => {
                            e.stopPropagation();
                            const preActionVisible = filteredMails.length;
                            setPendingRemoveIds([mail.id]);
                            runMailAction(() => archiveMail(mail.id), {
                              errorKey: "errors.archive",
                              invalidate: invalidateMailQueries,
                              onPendingClear: () => setPendingRemoveIds([]),
                              onSuccess: () => onArchiveSuccess([mail.id], preActionVisible),
                            });
                          }}
                          className="w-7 h-7 rounded-md bg-surface hover:bg-hover border border-border flex items-center justify-center text-text-secondary"
                          aria-label={t("mailDetail.archive")}
                        >
                          <Archive className="w-3.5 h-3.5" />
                        </button>
                      </Tooltip>
                      <Tooltip label={t("mailDetail.star")}>
                        <button
                          onClick={(e) => {
                            e.stopPropagation();
                            const prev = mail.is_starred;
                            setMails((prev_) =>
                              prev_.map((m) =>
                                m.id === mail.id ? { ...m, is_starred: !prev } : m
                              )
                            );
                            patchCachedMails(queryClient, [mail.id], { is_starred: !prev });
                            toggleStarMutation.mutate(mail.id, {
                              onError: () => {
                                setMails((prev_) =>
                                  prev_.map((m) =>
                                    m.id === mail.id ? { ...m, is_starred: prev } : m
                                  )
                                );
                                patchCachedMails(queryClient, [mail.id], { is_starred: prev });
                              },
                            });
                          }}
                          className="w-7 h-7 rounded-md bg-surface hover:bg-hover border border-border flex items-center justify-center"
                          aria-label={t("mailDetail.star")}
                        >
                          <StarToggleIcon starred={mail.is_starred} size={14} duotone className={`transition-colors ${mail.is_starred ? "text-warning" : "text-text-secondary"}`} />
                        </button>
                      </Tooltip>
                      <Tooltip label={t("mailDetail.trash")}>
                        <button
                          onClick={(e) => {
                            e.stopPropagation();
                            onTrashMail(mail);
                          }}
                          className="w-7 h-7 rounded-md bg-surface hover:bg-hover border border-border flex items-center justify-center text-danger"
                          aria-label={t("mailDetail.trash")}
                        >
                          <Trash2 className="w-3.5 h-3.5" />
                        </button>
                      </Tooltip>
                      <Tooltip label={t("rules.moveToFolder")}>
                        <button
                          onMouseDown={(e) => e.stopPropagation()}
                          onClick={(e) => {
                            e.stopPropagation();
                            openMoveMenu(e, mail);
                          }}
                          className={`w-7 h-7 rounded-md hover:bg-hover border border-border flex items-center justify-center text-text-secondary ${
                            moveMenuMailId === mail.id ? "bg-hover" : "bg-surface"
                          }`}
                          aria-label={t("rules.moveToFolder")}
                        >
                          <FolderInput className="w-3.5 h-3.5" />
                        </button>
                      </Tooltip>
                      <Tooltip label={t("snooze.snooze")}>
                        <button
                          // Kept from the document-level mousedown that ContextMenu closes
                          // on, so a second click on this button toggles instead of
                          // dismissing and immediately reopening the menu.
                          onMouseDown={(e) => e.stopPropagation()}
                          onClick={(e) => {
                            e.stopPropagation();
                            openSnoozeMenu(e, mail);
                          }}
                          className={`w-7 h-7 rounded-md hover:bg-hover border border-border flex items-center justify-center text-text-secondary ${
                            snoozeMenuMailId === mail.id ? "bg-hover" : "bg-surface"
                          }`}
                          aria-label={t("snooze.snooze")}
                        >
                          <Clock className="w-3.5 h-3.5" />
                        </button>
                      </Tooltip>
                    </div>
                  )}
                </div>
              </div>
            );
          })}
        </div>
        {/* A short list ends in the empty state's sky instead of a blank column. */}
        <div
          aria-hidden
          className="relative flex-1 min-h-0 overflow-hidden"
          style={{ maskImage: SKY_FADE, WebkitMaskImage: SKY_FADE }}
        >
          <DaylightSky />
        </div>
      </div>
    </div>
  );
}

export function MailList() {
  const {
    selectedFolderId,
    selectedMailId,
    pinnedMailId,
    setSelectedMailId,
    selectedMailIndex,
    setSelectedMailIndex,
    mails,
    setMails,
    appSettings,
    activeFilter,
    setActiveFilter,
    showAllInboxes,
    setShowAllInboxes,
    activeCombinedFolder,
    setActiveCombinedFolder,
    activeCategory,
    showSnoozed,
    showScheduled,
    showAssigned,
    folders,
    pendingRemoveIds,
    setPendingRemoveIds,
    openCompose,
    folderFilter,
    setFolderFilter,
    selectedMailIds,
    multiSelectMode,
    toggleMailSelection,
    selectMailRange,
    setSelectionSpan,
    selectAllMails,
    clearSelection,
  } = useAppStore(useShallow((s) => ({
    selectedFolderId: s.selectedFolderId,
    selectedMailId: s.selectedMailId,
    pinnedMailId: s.pinnedMailId,
    setSelectedMailId: s.setSelectedMailId,
    selectedMailIndex: s.selectedMailIndex,
    setSelectedMailIndex: s.setSelectedMailIndex,
    mails: s.mails,
    setMails: s.setMails,
    appSettings: s.appSettings,
    activeFilter: s.activeFilter,
    setActiveFilter: s.setActiveFilter,
    showAllInboxes: s.showAllInboxes,
    setShowAllInboxes: s.setShowAllInboxes,
    activeCombinedFolder: s.activeCombinedFolder,
    setActiveCombinedFolder: s.setActiveCombinedFolder,
    activeCategory: s.activeCategory,
    showSnoozed: s.showSnoozed,
    showScheduled: s.showScheduled,
    showAssigned: s.showAssigned,
    folders: s.folders,
    pendingRemoveIds: s.pendingRemoveIds,
    setPendingRemoveIds: s.setPendingRemoveIds,
    openCompose: s.openCompose,
    folderFilter: s.folderFilter,
    setFolderFilter: s.setFolderFilter,
    selectedMailIds: s.selectedMailIds,
    multiSelectMode: s.multiSelectMode,
    toggleMailSelection: s.toggleMailSelection,
    selectMailRange: s.selectMailRange,
    setSelectionSpan: s.setSelectionSpan,
    selectAllMails: s.selectAllMails,
    clearSelection: s.clearSelection,
  })));

  const { t } = useTranslation();
  const searchOpen = useAppStore((s) => s.searchOpen);
  const setSearchOpen = useAppStore((s) => s.setSearchOpen);
  const searchQuery = useAppStore((s) => s.searchQuery);
  const unconfirmedMoveIds = useAppStore((s) => s.unconfirmedMoveIds);
  // Full-text search spans all accounts and folders — don't scope to selected account
  const searchResults = useSearchMails(searchOpen ? searchQuery : "");
  const queryClient = useQueryClient();
  /** Invalidate folder counts + all combined/inbox queries so every view stays fresh. */
  const invalidateMailQueries = useCallback(() => invalidateMailListQueries(queryClient), [queryClient]);
  const dialog = useDialog();
  const sortingEnabled = useAppStore((s) => s.appSettings.sorting_enabled);
  const setMailCategory = useSetMailCategory();
  const [contextMenu, setContextMenu] = useState<{ mail: Mail; x: number; y: number; bulk: boolean } | null>(null);
  const [snoozeMenu, setSnoozeMenu] = useState<{ mail: Mail; x: number; y: number } | null>(null);
  const [moveMenu, setMoveMenu] = useState<{ mail: Mail; x: number; y: number } | null>(null);
  const [inboxZeroFlight, setInboxZeroFlight] = useState(false);
  const [draggingMail, setDraggingMail] = useState<Mail | null>(null);
  // Drag position lives in refs, written straight onto the preview node —
  // routing it through state re-rendered the entire virtualized list on
  // every drag event, the single worst interactive stutter in the app.
  const dragStartPosition = useRef({ x: 0, y: 0 });
  const grabOffset = useRef({ x: 0, y: 0 });
  const dragPreviewRef = useRef<HTMLDivElement | null>(null);
  const [dragItemWidth, setDragItemWidth] = useState(320);
  const mailItemRefs = useRef<Map<string, HTMLDivElement>>(new Map());
  const listRef = useRef<HTMLDivElement>(null);
  // Read per render so a density change re-arms the keyboard handler's page size.
  const density = document.documentElement.getAttribute("data-density");
  const rowEstimate = rowEstimateFor(density);

  // Handle drag event to track position (mousemove doesn't work during HTML5 drag)
  const handleDrag = useCallback((e: DragEvent<HTMLDivElement>) => {
    // During drag, clientX/clientY can be 0 at the end - ignore those
    if (e.clientX !== 0 && e.clientY !== 0) {
      const el = dragPreviewRef.current;
      if (el) {
        el.style.left = `${e.clientX - grabOffset.current.x}px`;
        el.style.top = `${e.clientY - grabOffset.current.y}px`;
      }
    }
  }, []);

  const handleDragStart = useCallback((e: DragEvent<HTMLDivElement>, mail: Mail) => {
    e.dataTransfer.setData("application/x-mail-id", mail.id);
    e.dataTransfer.setData("application/x-mail-account-id", mail.account_id);
    e.dataTransfer.effectAllowed = "move";

    // Use transparent image as native drag preview (we show our own)
    const img = new Image();
    img.src = "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7";
    e.dataTransfer.setDragImage(img, 0, 0);

    const itemEl = mailItemRefs.current.get(mail.id);
    if (itemEl) {
      const rect = itemEl.getBoundingClientRect();
      grabOffset.current = {
        x: e.clientX - rect.left,
        y: e.clientY - rect.top,
      };
      setDragItemWidth(rect.width);

      gsap.to(itemEl, {
        opacity: 0.15,
        scale: 0.98,
        duration: 0.15,
        ease: "power2.out",
      });
    }

    dragStartPosition.current = { x: e.clientX, y: e.clientY };
    setDraggingMail(mail);
  }, []);

  const handleDragEnd = useCallback(() => {
    flyIntoDropTarget(dragPreviewRef.current);
    if (draggingMail) {
      const itemEl = mailItemRefs.current.get(draggingMail.id);
      if (itemEl) {
        gsap.to(itemEl, {
          scale: 1,
          opacity: 1,
          duration: 0.3,
          ease: "back.out(1.7)",
        });
      }
    }
    setDraggingMail(null);
  }, [draggingMail]);

  // Clear drag state if the dragging mail was removed from the list (e.g., optimistic drop)
  useEffect(() => {
    if (draggingMail && !mails.some((m) => m.id === draggingMail.id)) {
      setDraggingMail(null);
    }
  }, [mails, draggingMail]);

  const setMailItemRef = useCallback((id: string, el: HTMLDivElement | null) => {
    if (el) {
      mailItemRefs.current.set(id, el);
    } else {
      mailItemRefs.current.delete(id);
    }
  }, []);

  // Folder-empty sweep: cascade the visible rows out toward the sidebar
  // before the refetch clears them — the feedback lives in the list itself.
  useEffect(() => {
    const onSweep = (e: Event) => {
      const detail = (e as CustomEvent<SweepDetail>).detail;
      if (!detail) return;
      if (detail.folderId !== selectedFolderId && detail.folderId !== activeCombinedFolder) return;
      if (prefersReducedMotion()) return;
      const rows = mails
        .map((m) => mailItemRefs.current.get(m.id))
        .filter((el): el is HTMLDivElement => Boolean(el));
      if (rows.length === 0) return;
      detail.handled = true;
      // stagger.amount caps the cascade window regardless of row count so the
      // total stays inside SWEEP_DURATION_MS.
      gsap.to(rows, { ...SWEEP_TWEEN, stagger: { amount: 0.15 } });
    };
    window.addEventListener(SWEEP_MAILS_EVENT, onSweep);
    return () => window.removeEventListener(SWEEP_MAILS_EVENT, onSweep);
  }, [mails, selectedFolderId, activeCombinedFolder]);

  // Folder filter key: pass to backend for server-side filtering (skip "all")
  const activeFilterKey = folderFilter !== "all" ? folderFilter : undefined;
  const mailSort = parseMailSort(useAppStore((s) => s.appSettings.mail_sort));
  const chooseMailSort = useAppStore((s) => s.chooseMailSort);

  const folderQuery = useMails(
    !activeFilter && !showAllInboxes && !activeCombinedFolder && !activeCategory ? selectedFolderId : null,
    activeFilterKey,
    mailSort
  );
  // Filters search across ALL accounts (no accountId filter)
  const filterQuery = useFilteredMails(
    activeFilter,
    undefined,
    activeFilterKey,
    mailSort
  );
  const allInboxQuery = useAllInboxMails(showAllInboxes && !activeCategory, activeFilterKey, mailSort);
  const combinedQuery = useCombinedFolderMails(activeCombinedFolder, activeFilterKey, mailSort);
  const snoozedQuery = useSnoozedMails(showSnoozed);
  const accounts = useAppStore((s) => s.accounts);
  const isOutgoing = useMemo(
    () => makeIsOutgoing(folders, accounts.map((a) => a.email), activeCombinedFolder),
    [folders, accounts, activeCombinedFolder],
  );
  const { snapshot: teamSnapshot } = useTeamSnapshot();
  const assignments = useTeamAssignments(!!teamSnapshot);
  const assignmentsByMessageId = useMemo(() => indexAssignments(assignments), [assignments]);
  const teamMembersById = useMemo(
    () => new Map<string, TeamMember>((teamSnapshot?.members ?? []).map((m) => [m.user_id, m])),
    [teamSnapshot],
  );
  const myOpenMessageIds = useMemo(
    () => (teamSnapshot ? openAssignedTo(assignments, teamSnapshot.team.me).map((a) => a.message_id) : []),
    [assignments, teamSnapshot],
  );
  const assignedQuery = useAssignedMails(myOpenMessageIds, showAssigned);
  const assignMail = useAssignMail();
  const setAssignmentStatus = useSetAssignmentStatus();
  const unassignMail = useUnassignMail();
  const accountEmailOf = (accountId: string) => accounts.find((a) => a.id === accountId)?.email ?? "";
  const categoryQuery = useCategoryMails(activeCategory, showAllInboxes ? null : selectedFolderId, activeFilterKey, mailSort);

  const activeQuery = showAssigned ? assignedQuery : showSnoozed ? snoozedQuery : activeCombinedFolder ? combinedQuery : activeCategory ? categoryQuery : showAllInboxes ? allInboxQuery : activeFilter ? filterQuery : folderQuery;
  const isLoading = activeQuery.isLoading;
  const { fetchNextPage, hasNextPage, isFetchingNextPage } = activeQuery;

  // activeQuery.data is referentially stable between re-renders (TanStack Query guarantee)
  // so useMemo only recomputes when actual query data changes, not on every store re-render
  const queryData = activeQuery.data;
  // A string, so that unrelated account updates do not re-apply the query data.
  const pop3Accounts = accounts.filter((a) => a.incoming_protocol === "pop3").map((a) => a.id).join(",");
  const fetchedMails = useMemo(
    () => dedupListMails(queryData?.pages.flat() ?? [], new Set(pop3Accounts.split(","))),
    [queryData, pop3Accounts],
  );


  const viewKey = JSON.stringify([selectedFolderId, activeFilter, showAllInboxes, activeCombinedFolder, showSnoozed, showAssigned, activeCategory]);
  const dataViewRef = useRef<string | null>(null);
  const shiftFromRef = useRef<{ tops: Map<string, number>; at: number; fadeNew: boolean } | null>(null);

  // Keyed on fetchedMails and the two id lists ONLY: further deps would re-run
  // setMails on every selection change and revert optimistic removals to the
  // stale query data. pendingRemoveIds belongs here because a delete's refetch
  // lands mid-sweep — keepRowsLeaving holds those rows until the tween ends,
  // and clearing the ids re-runs this to apply the settled list. A move's
  // refetch lands after the sweep instead, hence unconfirmedMoveIds.
  useEffect(() => {
    // Same view: new mail at the top glides the rows down instead of pushing them in one frame.
    const sameView = dataViewRef.current === viewKey;
    dataViewRef.current = viewKey;
    if (sameView && listRef.current && !prefersReducedMotion()) {
      shiftFromRef.current = { tops: snapshotRows(listRef.current), at: performance.now(), fadeNew: true };
    }
    setMails(keepRowsLeaving(useAppStore.getState().mails, withoutUnconfirmedMoves(fetchedMails, unconfirmedMoveIds), pendingRemoveIds));
  }, [fetchedMails, setMails, pendingRemoveIds, unconfirmedMoveIds]);

  // A restored selection may point at a mail that has since moved out of this
  // folder — validate once data is loaded. Skipped during search (selects
  // across folders) and under pill filters (they legitimately drop the open
  // mail from the query, e.g. reading it under "unread").
  useEffect(() => {
    if (!searchOpen && folderFilter === "all" && absenceMeansMoved(mailSort) && selectedFolderId && selectedMailId && queryData !== undefined) {
      const index = fetchedMails.findIndex((m) => m.id === selectedMailId);
      if (index === -1) {
        // A pinned mail (opened from a task link or a notification) is routinely
        // older than the first page, so absence there says nothing about it.
        if (selectedMailId !== pinnedMailId) setSelectedMailId(null);
      } else {
        setSelectedMailIndex(index);
      }
    }
  }, [fetchedMails, searchOpen, folderFilter, mailSort, selectedFolderId, selectedMailId, pinnedMailId, queryData, setSelectedMailId, setSelectedMailIndex]);

  // Infinite scroll handler — called directly via onScroll prop (no stale closures)
  const handleListScroll = useCallback((e: React.UIEvent<HTMLDivElement>) => {
    if (!hasNextPage || isFetchingNextPage) return;
    const { scrollTop, scrollHeight, clientHeight } = e.currentTarget;
    if (scrollHeight - scrollTop - clientHeight < 300) {
      fetchNextPage();
    }
  }, [hasNextPage, isFetchingNextPage, fetchNextPage]);

  const combinedFolderLabels: Record<string, string> = useMemo(() => ({
    inbox: t("sidebar.allInboxes"),
    sent: t("sidebar.allSent"),
    drafts: t("sidebar.allDrafts"),
    trash: t("sidebar.allTrash"),
    spam: t("sidebar.allSpam"),
    archive: t("sidebar.allArchive"),
  }), [t]);

  const viewTitle = useMemo(() => {
    if (showAssigned) return t("sidebar.assigned");
    if (showScheduled) return t("scheduled.scheduled");
    if (showSnoozed) return t("snooze.snoozed");
    if (activeCombinedFolder) return combinedFolderLabels[activeCombinedFolder] || activeCombinedFolder;
    if (activeCategory) return t(`categories.names.${activeCategory}`);
    if (showAllInboxes) return t("sidebar.allInboxes");
    if (activeFilter) {
      if (activeFilter === "starred") return t("sidebar.starred");
      return t(MAIL_FLAG_COLORS[activeFilter]?.nameKey || activeFilter);
    }
    if (selectedFolderId) {
      const selectedFolder = folders.find((f) => f.id === selectedFolderId);
      if (selectedFolder) return t(`folder.types.${selectedFolder.folder_type}`, { defaultValue: selectedFolder.name });
    }
    return t("mailList.inbox");
  }, [activeFilter, activeCategory, showAllInboxes, showSnoozed, showScheduled, showAssigned, activeCombinedFolder, selectedFolderId, folders, t, combinedFolderLabels]);

  // Total count: use folder.total_count for folder view, loaded count otherwise.
  // Fallback to mails.length if total_count is 0 but mails are visible (stale count during sync).
  const totalCount = useMemo(() => {
    if (!activeFilter && !activeCategory && !showAllInboxes && !activeCombinedFolder && selectedFolderId) {
      const folder = folders.find((f) => f.id === selectedFolderId);
      if (folder && folder.total_count > 0) return folder.total_count;
      if (folder && mails.length > 0) return mails.length;
      if (folder) return folder.total_count;
    }
    return mails.length;
  }, [activeFilter, activeCategory, showAllInboxes, selectedFolderId, folders, mails.length]);

  // Server-side filtering via query params — filteredMails is just mails
  const filteredMails = mails;

  const toggleStarMutation = useToggleStar();
  const toggleFlagMutation = useToggleMailFlag();
  const togglePinMutation = useTogglePin();

  // One batched count query for the whole loaded page instead of one per row.
  const mailIdsForTaskCounts = useMemo(() => filteredMails.map((m) => m.id), [filteredMails]);
  const taskCounts = useTasksForMails(mailIdsForTaskCounts);
  const linkMailToTaskMutation = useLinkMailToTask();
  const [taskPickerMailId, setTaskPickerMailId] = useState<string | null>(null);
  const [taskFromMailId, setTaskFromMailId] = useState<string | null>(null);

  const dateGroupLabels: Record<string, string> = useMemo(() => ({
    today: t("dateGroups.today"),
    yesterday: t("dateGroups.yesterday"),
    thisWeek: t("dateGroups.thisWeek"),
    thisMonth: t("dateGroups.thisMonth"),
    older: t("dateGroups.older"),
  }), [t]);

  const currentFolder = folders.find((f) => f.id === selectedFolderId);
  const isDraftsFolder = currentFolder?.folder_type === "drafts" || activeCombinedFolder === "drafts";
  const canEmptyAll = activeCombinedFolder === "trash" || activeCombinedFolder === "spam";

  const handleEmptyAll = useCallback(async () => {
    if (!activeCombinedFolder) return;
    const isTrash = activeCombinedFolder === "trash";
    const folderName = isTrash ? t("folder.types.trash") : t("folder.types.spam");

    let mailCount: number;
    try {
      mailCount = await countCombinedFolderMails(activeCombinedFolder);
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
      queryClient.invalidateQueries({ queryKey: ["mails"] });
      queryClient.invalidateQueries({ queryKey: ["filtered-mails"] });
      queryClient.invalidateQueries({ queryKey: ["all-inbox-mails"] });
      queryClient.invalidateQueries({ queryKey: ["combined-folder-mails"] });
      invalidateMailQueries();

      await dialog.alert({
        type: "success",
        title: t("folder.emptiedTitle", { name: folderName }),
        message: t("folder.emptiedMessage", { count }),
      });
    } catch (err) {
      await dialog.alert({
        type: "danger",
        title: t("common.error"),
        message: causeMessage(err),
      });
    }
  }, [activeCombinedFolder, mails.length, t, dialog, queryClient]);

  const handleContextMenu = useCallback((e: React.MouseEvent, mail: Mail) => {
    e.preventDefault();
    const s = useAppStore.getState();
    if (s.multiSelectMode && s.selectedMailIds.has(mail.id) && s.selectedMailIds.size >= 2) {
      setContextMenu({ mail, x: e.clientX, y: e.clientY, bulk: true });
      return;
    }
    // Right-click on an unselected mail discards the selection (Gmail/Finder behavior).
    if (s.multiSelectMode) s.clearSelection();
    setContextMenu({ mail, x: e.clientX, y: e.clientY, bulk: false });
  }, []);

  // Anchored to the button rather than the pointer, and rendered at the list
  // root: every virtualised row sits in its own stacking context (the
  // virtualizer transforms them), so a menu nested inside one can never paint
  // over the rows below it however high its z-index.
  const openSnoozeMenu = useCallback((e: React.MouseEvent, mail: Mail) => {
    const anchor = (e.currentTarget as HTMLElement).getBoundingClientRect();
    // Right-aligned under the button, as the old inline dropdown was: the button
    // sits at the list's right edge, so a left-aligned menu would hang over the
    // reading pane. clampToViewport only guards the window, not the pane.
    setSnoozeMenu((prev) =>
      prev?.mail.id === mail.id
        ? null
        : { mail, x: anchor.right - SNOOZE_MENU_WIDTH, y: anchor.bottom + 4 },
    );
  }, []);

  const openMoveMenu = useCallback((e: React.MouseEvent, mail: Mail) => {
    const anchor = (e.currentTarget as HTMLElement).getBoundingClientRect();
    setMoveMenu((prev) =>
      prev?.mail.id === mail.id
        ? null
        : { mail, x: anchor.right - FOLDER_PICKER_WIDTH, y: anchor.bottom + 4 },
    );
  }, []);
  const pickerFoldersQuery = useFolders(moveMenu?.mail.account_id ?? null);
  const pickerFolders = useMemo(
    () => moveTargets(pickerFoldersQuery.data ?? [], moveMenu?.mail.folder_id ?? null),
    [pickerFoldersQuery.data, moveMenu?.mail.folder_id]
  );
  const pickerAccountLabel = useAppStore(
    (st) => st.accounts.find((a) => a.id === moveMenu?.mail.account_id)?.email,
  );
  const pickerCopyGroups = useCopyGroups(moveMenu?.mail.account_id ?? null);

  const guardDelete = useMailDeleteGuard();

  const handleCopy = useCallback((mail: Mail, destFolderId: string, groups: CopyGroup[]) => {
    for (const group of groups) {
      const dest = group.folders.find((f) => f.id === destFolderId);
      if (dest) {
        void copyToOtherAccount(queryClient, mail, dest, group.account, guardDelete);
        return;
      }
    }
  }, [queryClient, guardDelete]);

  // Move targets for bulk move: only when all selected mails share one account.
  const selectedMailObjects = useMemo(
    () => mails.filter((m) => selectedMailIds.has(m.id)),
    [mails, selectedMailIds]
  );
  const bulkAccountId = useMemo(() => {
    if (selectedMailObjects.length < 2) return null;
    const first = selectedMailObjects[0].account_id;
    return selectedMailObjects.every((m) => m.account_id === first) ? first : null;
  }, [selectedMailObjects]);
  // Hiding the source folder needs the mails' own folder, not the open one: under a
  // filter or a combined view selectedFolderId is null and the selection can span
  // folders, which used to leave the folder they came from on the list of targets.
  const bulkFolderId = useMemo(() => {
    if (selectedMailObjects.length < 2) return null;
    const first = selectedMailObjects[0].folder_id;
    return selectedMailObjects.every((m) => m.folder_id === first) ? first : null;
  }, [selectedMailObjects]);
  const bulkFoldersQuery = useFolders(bulkAccountId);
  const bulkMoveFolders = useMemo(
    () => moveTargets(bulkFoldersQuery.data ?? [], bulkFolderId),
    [bulkFoldersQuery.data, bulkFolderId]
  );

  // Targets for a single mail come from the account that mail belongs to — in an
  // all-inboxes or combined view every row can be a different account.
  const menuMail = contextMenu && !contextMenu.bulk ? contextMenu.mail : null;
  const menuFoldersQuery = useFolders(menuMail?.account_id ?? null);
  const menuMoveFolders = useMemo(
    () => moveTargets(menuFoldersQuery.data ?? [], menuMail?.folder_id ?? null),
    [menuFoldersQuery.data, menuMail?.folder_id]
  );
  const menuAccountLabel = useAppStore(
    (st) => st.accounts.find((a) => a.id === menuMail?.account_id)?.email,
  );
  const menuCopyGroups = useCopyGroups(menuMail?.account_id ?? null);

  const handleMove = useCallback((mail: Mail, destFolderId: string) => {
    // Same exit as archive and delete: the row sweeps out before the refetch.
    setPendingRemoveIds([mail.id]);
    runMailAction(() => holdUntilMoved(queryClient, [mail.id], () => moveMail(mail.id, destFolderId)), {
      errorKey: "errors.move",
    });
  }, [setPendingRemoveIds, queryClient]);

  const trashOne = useCallback((mail: GuardedMail, onStart?: () => void) => {
    guardDelete([mail], () => {
      onStart?.();
      setPendingRemoveIds([mail.id]);
      return runMailAction(() => trashMail(mail.id), {
        errorKey: "errors.trash",
        invalidate: invalidateMailQueries,
        onPendingClear: () => setPendingRemoveIds([]),
      });
    });
  }, [guardDelete, setPendingRemoveIds, invalidateMailQueries]);

  const runBulkAction = useCallback((action: BulkMailAction) => {
    const s = useAppStore.getState();
    const ids = Array.from(s.selectedMailIds);
    if (ids.length === 0) return;
    const idSet = s.selectedMailIds;
    const apply = () => {
      if (action === "archive" || action === "trash" || (action === "star" && starLeavesCurrentView())) {
        // The sweep effect owns the removal so the rows cascade out first.
        s.setPendingRemoveIds(ids);
      } else {
        const patch: Partial<Mail> =
          action === "mark_read" ? { is_read: true }
          : action === "mark_unread" ? { is_read: false }
          : action === "star" ? { is_starred: true }
          : { is_starred: false };
        setMails((prev) => prev.map((m) => (idSet.has(m.id) ? { ...m, ...patch } : m)));
        patchCachedMails(queryClient, ids, patch);
      }
      s.clearSelection();
      return runMailAction(() => batchUpdateMails(ids, action), {
        errorKey: "errors.batchUpdate",
        invalidate: invalidateMailQueries,
      });
    };
    if (action === "trash") {
      const accountOf = new Map(mails.map((m) => [m.id, m.account_id]));
      guardDelete(ids.map((id) => ({ id, account_id: accountOf.get(id) })), apply);
    } else {
      apply();
    }
  }, [mails, setMails, invalidateMailQueries, queryClient, guardDelete]);

  const runBulkPerMail = useCallback((fn: (id: string) => Promise<unknown>, errorKey: string, awaitsServer = false) => {
    const s = useAppStore.getState();
    const ids = Array.from(s.selectedMailIds);
    if (ids.length === 0) return;
    s.setPendingRemoveIds(ids);
    s.clearSelection();
    const batch = async () => {
      const results = await Promise.allSettled(ids.map(fn));
      const firstFailure = results.find((r): r is PromiseRejectedResult => r.status === "rejected");
      if (firstFailure) throw firstFailure.reason;
    };
    if (awaitsServer) {
      runMailAction(() => holdUntilMoved(queryClient, ids, batch), { errorKey });
    } else {
      runMailAction(batch, { errorKey, invalidate: invalidateMailQueries });
    }
  }, [invalidateMailQueries, queryClient]);

  const handleBulkSnooze = useCallback((until: string) => {
    runBulkPerMail((id) => snoozeMail(id, until), "errors.snooze");
  }, [runBulkPerMail]);

  const handleBulkMove = useCallback((destFolderId: string) => {
    runBulkPerMail((id) => moveMail(id, destFolderId), "errors.move", true);
  }, [runBulkPerMail]);

  /**
   * Rewrites the flags of every selected mail. Unlike runBulkPerMail the rows
   * stay put and the selection survives, so several colours can be applied in a
   * row. `set_mail_flags` (not the per-mail toggle) keeps a mixed selection from
   * ending up half-flagged.
   */
  const applyBulkFlags = useCallback((nextFlags: (flags: string[]) => string[]) => {
    const selected = useAppStore.getState().selectedMailIds;
    const targets = mails.filter((m) => selected.has(m.id));
    if (targets.length === 0) return;
    const previous = new Map(targets.map((m) => [m.id, m.flags ?? []] as const));
    const updates = new Map(targets.map((m) => [m.id, nextFlags(m.flags ?? [])] as const));

    setMails((prev) => prev.map((m) => (updates.has(m.id) ? { ...m, flags: updates.get(m.id)! } : m)));
    runMailAction(async () => {
      const results = await Promise.allSettled(targets.map((m) => setMailFlags(m.id, updates.get(m.id)!)));
      const firstFailure = results.find((r): r is PromiseRejectedResult => r.status === "rejected");
      if (firstFailure) throw firstFailure.reason;
    }, {
      errorKey: "errors.batchUpdate",
      invalidate: invalidateMailQueries,
      onPendingClear: () => setMails((prev) => prev.map((m) => (previous.has(m.id) ? { ...m, flags: previous.get(m.id)! } : m))),
    });
  }, [mails, setMails, invalidateMailQueries]);

  const handleToggleFlag = useCallback((mail: Mail, flag: MailFlag) => {
    const previous = mail.flags ?? [];
    const next = previous.includes(flag) ? previous.filter((f) => f !== flag) : [...previous, flag];
    setMails((prev) => prev.map((m) => (m.id === mail.id ? { ...m, flags: next } : m)));
    toggleFlagMutation.mutate({ mailId: mail.id, flag }, {
      onError: () => setMails((prev) => prev.map((m) => (m.id === mail.id ? { ...m, flags: previous } : m))),
    });
  }, [setMails, toggleFlagMutation]);

  const handleClearFlags = useCallback((mail: Mail) => {
    const previous = mail.flags ?? [];
    if (previous.length === 0) return;
    setMails((prev) => prev.map((m) => (m.id === mail.id ? { ...m, flags: [] } : m)));
    runMailAction(() => setMailFlags(mail.id, []), {
      errorKey: "errors.batchUpdate",
      invalidate: invalidateMailQueries,
      onPendingClear: () => setMails((prev) => prev.map((m) => (m.id === mail.id ? { ...m, flags: previous } : m))),
    });
  }, [setMails, invalidateMailQueries]);

  /**
   * Call after each successful archive action.
   * Increments the "archived today" counter and, when the inbox just hit zero,
   * records a streak day and fires the inbox-zero toast.
   *
   * @param archivedIds IDs of the mails that were just archived
   * @param preActionVisible number of mails visible BEFORE the action — used to
   *   detect the > 0 → 0 transition and avoid false positives when the inbox
   *   was already empty.
   */
  const handleArchiveSuccess = useCallback(
    (archivedIds: string[], preActionVisible: number) => {
      for (let i = 0; i < archivedIds.length; i++) {
        incrementArchivedToday();
      }

      // Only fire inbox-zero toast when we're in an inbox view and the action
      // caused the transition from > 0 mails to 0 mails.
      const s = useAppStore.getState();
      const isInboxView =
        (currentFolder?.folder_type === "inbox" || s.showAllInboxes) &&
        !s.activeCategory &&
        !s.activeFilter &&
        s.folderFilter === "all";

      if (!isInboxView) return;
      if (preActionVisible <= 0) return; // already empty before — no celebration

      // Compute post-action remaining: exclude the archived IDs from the current
      // store snapshot (handles both optimistic and non-optimistic callsites).
      const archivedSet = new Set(archivedIds);
      const remaining = s.mails.filter((m) => !archivedSet.has(m.id)).length;

      if (remaining === 0) {
        const streak = recordInboxZeroDay();
        // The last mail just left — send the paper planes off after it.
        setInboxZeroFlight(true);
        s.addToast(
          "success",
          t("achievements.inboxZeroToast"),
          streak > 1 ? t("achievements.streakDays", { days: streak }) : undefined,
        );
      }
    },
    [currentFolder, t],
  );

  const selectMail = useCallback(
    (index: number) => {
      if (index >= 0 && index < filteredMails.length) {
        const mail = filteredMails[index];
        setSelectedMailIndex(index);
        useAppStore.getState().setLastSelectedMailId(mail.id);
        if (isDraftsFolder) {
          openCompose("draft", mail);
        } else {
          setSelectedMailId(mail.id);
        }
      }
    },
    [filteredMails, setSelectedMailId, setSelectedMailIndex, isDraftsFolder, openCompose]
  );

  const handleMailClick = useCallback(
    (e: React.MouseEvent | React.KeyboardEvent, mail: Mail, index: number) => {
      if (e.ctrlKey || e.metaKey) {
        e.preventDefault();
        toggleMailSelection(mail.id);
      } else if (e.shiftKey) {
        e.preventDefault();
        selectMailRange(mail.id, filteredMails);
      } else if (multiSelectMode) {
        toggleMailSelection(mail.id);
      } else {
        if (e.type === "click" && mail.id !== selectedMailId) {
          launchSubjectFly(mail.id, (e.currentTarget as HTMLElement).querySelector("[data-subject]"));
        }
        selectMail(index);
      }
    },
    [multiSelectMode, toggleMailSelection, selectMailRange, filteredMails, selectMail, selectedMailId]
  );

  const isSearchActive = searchOpen && searchQuery.length >= 2;
  const showSortMenu = !isSearchActive && !showSnoozed && !showScheduled && !showAssigned;
  const searchResultsData = searchResults.data;

  useEffect(() => {
    function handleKeyDown(e: KeyboardEvent) {
      if (isAskingServerDelete()) return;
      const target = e.target as HTMLElement;
      // Allow ArrowUp/ArrowDown in the search input for navigating results
      if (target.tagName === "INPUT" && isSearchActive && (e.key === "ArrowDown" || e.key === "ArrowUp" || e.key === "Enter")) {
        // fall through to handle navigation
      } else if (target.tagName === "INPUT" || target.tagName === "TEXTAREA" || target.isContentEditable) {
        return;
      }

      if (isSearchActive && searchResultsData && searchResultsData.length > 0) {
        if (e.key === "j" || e.key === "ArrowDown") {
          e.preventDefault();
          const currentIdx = searchResultsData.findIndex((r) => r.mail_id === selectedMailId);
          const nextIdx = Math.min(currentIdx + 1, searchResultsData.length - 1);
          setSelectedMailId(searchResultsData[nextIdx].mail_id);
        } else if (e.key === "k" || e.key === "ArrowUp") {
          e.preventDefault();
          const currentIdx = searchResultsData.findIndex((r) => r.mail_id === selectedMailId);
          const prevIdx = Math.max(currentIdx - 1, 0);
          setSelectedMailId(searchResultsData[prevIdx].mail_id);
        } else if (e.key === "Enter") {
          e.preventDefault();
          // Already selected via j/k, Enter is a no-op (mail already shown on the right)
        }
        return;
      }

      if (e.key === "Escape" && multiSelectMode) {
        if (contextMenu) return; // menu's own Escape handler closes it; keep the selection
        e.preventDefault();
        clearSelection();
        return;
      }

      if ((e.ctrlKey || e.metaKey) && e.key === "a") {
        e.preventDefault();
        selectAllMails(filteredMails.map((m) => m.id));
        return;
      }

      if (e.key === "Delete" && multiSelectMode && selectedMailIds.size > 0) {
        if (contextMenu) return;
        e.preventDefault();
        runBulkAction("trash");
        return;
      }

      // 'a'/'e' archive the selection — the triage keystroke every mail
      // client binds (bare 'a' opened the account wizard before; that moved
      // to Ctrl+Shift+A in App.tsx).
      if ((e.key === "a" || e.key === "e") && !e.ctrlKey && !e.metaKey && !e.altKey) {
        if (contextMenu) return;
        if (multiSelectMode && selectedMailIds.size > 0) {
          e.preventDefault();
          const ids = Array.from(selectedMailIds);
          setPendingRemoveIds(ids);
          clearSelection();
          runMailAction(() => batchUpdateMails(ids, "archive"), {
            errorKey: "errors.archive",
            invalidate: invalidateMailQueries,
          });
        } else if (selectedMailIndex >= 0 && filteredMails[selectedMailIndex]) {
          e.preventDefault();
          const mail = filteredMails[selectedMailIndex];
          const preActionVisible = filteredMails.length;
          setPendingRemoveIds([mail.id]);
          runMailAction(() => archiveMail(mail.id), {
            errorKey: "errors.archive",
            invalidate: invalidateMailQueries,
            onPendingClear: () => setPendingRemoveIds([]),
            onSuccess: () => handleArchiveSuccess([mail.id], preActionVisible),
          });
        }
        return;
      }

      // Space toggles the cursor row, but only when no control has focus —
      // focused rows/buttons handle Space themselves.
      if (e.key === " " && !e.ctrlKey && !e.metaKey && !e.altKey && !e.shiftKey) {
        if (contextMenu) return;
        const active = document.activeElement;
        if (active && active !== document.body) return;
        if (selectedMailIndex >= 0 && filteredMails[selectedMailIndex]) {
          e.preventDefault();
          toggleMailSelection(filteredMails[selectedMailIndex].id);
        }
        return;
      }

      const navKey = e.key === "j" ? "ArrowDown" : e.key === "k" ? "ArrowUp" : e.key;
      if (!isListNavKey(navKey) || e.ctrlKey || e.metaKey || e.altKey) {
        if (e.key === "Enter" && selectedMailIndex >= 0) {
          e.preventDefault();
          setSelectedMailId(filteredMails[selectedMailIndex].id);
        }
        return;
      }
      if (contextMenu) return;
      e.preventDefault();
      const rows = pageSize(listRef.current?.clientHeight ?? 0, rowEstimate);
      const cursorTarget = nextCursor(selectedMailIndex, filteredMails.length, navKey, rows);
      if (cursorTarget < 0) return;

      // Keyboard navigation owns the cursor; a row focused by an earlier click
      // must not capture Space/Enter for the wrong mail.
      const active = document.activeElement as HTMLElement | null;
      if (active && active !== document.body && active.closest("[data-mail-row]")) active.blur();

      if (e.shiftKey) {
        // Shift extends from the anchor; the cursor moves, the anchor stays.
        const anchorId = useAppStore.getState().lastSelectedMailId;
        let anchorIdx = anchorId ? filteredMails.findIndex((m) => m.id === anchorId) : -1;
        if (anchorIdx < 0) anchorIdx = selectedMailIndex >= 0 ? selectedMailIndex : cursorTarget;
        // The list can shrink between renders (archive, filter change); a stale
        // anchor index would read past the end of filteredMails below.
        if (anchorIdx < 0 || anchorIdx >= filteredMails.length) anchorIdx = cursorTarget;
        setSelectionSpan(spanIds(filteredMails, anchorIdx, cursorTarget), filteredMails[anchorIdx].id);
        setSelectedMailIndex(cursorTarget);
        return;
      }
      selectMail(cursorTarget);
    }

    window.addEventListener("keydown", handleKeyDown);
    return () => window.removeEventListener("keydown", handleKeyDown);
  }, [filteredMails, selectedMailIndex, selectMail, setSelectedMailId, multiSelectMode, selectedMailIds, clearSelection, selectAllMails, setMails, mails, isSearchActive, searchResultsData, selectedMailId, contextMenu, invalidateMailQueries, handleArchiveSuccess, setPendingRemoveIds, toggleMailSelection, setSelectionSpan, setSelectedMailIndex, rowEstimate, runBulkAction]);


  // No entrance animation on folder switches (post-paint effects flash).
  const selectAfterRemoval = useCallback((remaining: Mail[], index: number) => {
    // Only move the selection if the removed mail was the open one.
    const { selectedMailId: current } = useAppStore.getState();
    if (current && remaining.some((m) => m.id === current)) return;
    if (remaining.length === 0 || index < 0) {
      setSelectedMailId(null);
      return;
    }
    setSelectedMailId(remaining[Math.min(index, remaining.length - 1)].id);
  }, [setSelectedMailId]);


  // The one exit path for rows leaving the list, single or bulk: the same tween
  // the folder-empty sweep uses, staggered so a selection cascades away instead
  // of blinking out all at once.
  useEffect(() => {
    if (pendingRemoveIds.length === 0) return;
    const removeIds = pendingRemoveIds;
    const removed = new Set(removeIds);

    const settle = (glide: boolean) => {
      const { mails: currentMails, selectedMailIndex: idx, pendingRemoveIds: stillPending } = useAppStore.getState();
      const remaining = currentMails.filter((m) => !removed.has(m.id));
      if (glide && listRef.current) shiftFromRef.current = { tops: snapshotRows(listRef.current), at: performance.now(), fadeNew: false };
      selectAfterRemoval(remaining, idx);
      setMails(remaining);
      // A second delete started mid-sweep owns the flag now; clearing it blindly
      // would let that batch's refetch cut its own rows off.
      if (stillPending === removeIds) setPendingRemoveIds([]);
    };

    // Walked in list order, not selection order, so the cascade always reads
    // top-to-bottom however the mails were picked. Only rows the virtualizer
    // has mounted can be tweened — a select-all reaches far past the viewport,
    // and those simply drop out.
    const rows = useAppStore.getState().mails
      .filter((m) => removed.has(m.id))
      .map((m) => mailItemRefs.current.get(m.id))
      .filter((el): el is HTMLDivElement => Boolean(el));

    if (rows.length === 0 || prefersReducedMotion()) {
      settle(false);
      return;
    }
    // Fade/slide only — height animation fights the virtualizer's absolute
    // layout. stagger.amount caps the cascade so the total stays inside
    // SWEEP_DURATION_MS however many rows are leaving.
    gsap.to(rows, { ...SWEEP_TWEEN, stagger: { amount: 0.15 }, onComplete: () => settle(true) });
  }, [pendingRemoveIds]);

  useLayoutEffect(() => {
    const before = shiftFromRef.current;
    shiftFromRef.current = null;
    // A snapshot whose update never changed the list must not animate a later one.
    if (!before || !listRef.current || performance.now() - before.at > 500) return;
    playRowShifts(listRef.current, before.tops, before.fadeNew);
  }, [mails]);

  if (!selectedFolderId && !activeFilter && !showAllInboxes && !activeCombinedFolder && !showSnoozed && !showScheduled && !showAssigned) {
    // A column of its own: the sky only grows (flex-1) inside one, otherwise it stops at its 320px minimum.
    return (
      <div className="flex flex-col h-full">
        <EmptyState title={t("mailList.selectFolder")} description={t("mailList.selectFolderDesc")} atmosphere />
      </div>
    );
  }

  return (
    <div className="relative flex flex-col h-full bg-bg">
      {inboxZeroFlight && <InboxZeroFlight onDone={() => setInboxZeroFlight(false)} />}
      {multiSelectMode && selectedMailIds.size > 0 ? (
        <div className="px-4 py-2 border-b border-border no-select flex items-center justify-between bg-accent/5">
          <div className="flex items-center gap-2">
            <button
              onClick={() => {
                if (selectedMailIds.size === filteredMails.length) {
                  clearSelection();
                } else {
                  selectAllMails(filteredMails.map((m) => m.id));
                }
              }}
              className="w-5 h-5 rounded border-2 flex items-center justify-center transition-colors border-accent bg-accent text-white"
            >
              {selectedMailIds.size === filteredMails.length ? (
                <Check className="w-3.5 h-3.5" strokeWidth={3} />
              ) : (
                <span className="w-2 h-0.5 bg-white rounded" />
              )}
            </button>
            <span className="text-sm font-medium text-text flex items-baseline gap-1">
              <span className="tabular-nums font-bold">
                <NumberTween from={0} to={selectedMailIds.size} duration={250} />
              </span>
              <span className="text-text-secondary">{t("mailList.selectedSuffix")}</span>
            </span>
            <button
              onClick={clearSelection}
              className="p-0.5 rounded hover:bg-hover transition-colors text-text-tertiary"
            >
              <X className="w-3.5 h-3.5" />
            </button>
          </div>
          <div className="flex items-center gap-0.5">
            <Tooltip label={t("mailList.markAllRead")}>
              <button
                onClick={() => {
                  const ids = Array.from(selectedMailIds);
                  setMails((prev) => prev.map((m) => selectedMailIds.has(m.id) ? { ...m, is_read: true } : m));
                  patchCachedMails(queryClient, ids, { is_read: true });
                  clearSelection();
                  runMailAction(() => batchUpdateMails(ids, "mark_read"), {
                    errorKey: "errors.markAllRead",
                    invalidate: invalidateMailQueries,
                  });
                }}
                className="p-1.5 rounded-control hover:bg-hover transition-colors text-text-secondary hover:text-accent"
                aria-label={t("mailList.markAllRead")}
              >
                <MailOpen className="w-4 h-4" />
              </button>
            </Tooltip>
            <Tooltip label={t("mailList.markAllUnread")}>
              <button
                onClick={() => {
                  const ids = Array.from(selectedMailIds);
                  setMails((prev) => prev.map((m) => selectedMailIds.has(m.id) ? { ...m, is_read: false } : m));
                  patchCachedMails(queryClient, ids, { is_read: false });
                  clearSelection();
                  runMailAction(() => batchUpdateMails(ids, "mark_unread"), {
                    errorKey: "errors.markAllRead",
                    invalidate: invalidateMailQueries,
                  });
                }}
                className="p-1.5 rounded-control hover:bg-hover transition-colors text-text-secondary hover:text-accent"
                aria-label={t("mailList.markAllUnread")}
              >
                <MailIcon className="w-4 h-4" />
              </button>
            </Tooltip>
            <Tooltip label={t("mailDetail.star")}>
              <button
                onClick={() => {
                  const ids = Array.from(selectedMailIds);
                  setMails((prev) => prev.map((m) => selectedMailIds.has(m.id) ? { ...m, is_starred: true } : m));
                  clearSelection();
                  runMailAction(() => batchUpdateMails(ids, "star"), {
                    errorKey: "errors.batchUpdate",
                    invalidate: invalidateMailQueries,
                  });
                }}
                className="p-1.5 rounded-control hover:bg-hover transition-colors text-text-secondary hover:text-warning"
                aria-label={t("mailDetail.star")}
              >
                <Star className="w-4 h-4" />
              </button>
            </Tooltip>
            <Tooltip label={t("mailDetail.archive")} shortcut="E">
              <button
                onClick={() => {
                  const ids = Array.from(selectedMailIds);
                  setPendingRemoveIds(ids);
                  clearSelection();
                  runMailAction(() => batchUpdateMails(ids, "archive"), {
                    errorKey: "errors.batchUpdate",
                    invalidate: invalidateMailQueries,
                  });
                }}
                className="p-1.5 rounded-control hover:bg-hover transition-colors text-text-secondary hover:text-accent"
                aria-label={t("mailDetail.archive")}
              >
                <Archive className="w-4 h-4" />
              </button>
            </Tooltip>
            <Tooltip label={t("mailDetail.trash")} shortcut="Del">
              <button
                onClick={() => runBulkAction("trash")}
                className="p-1.5 rounded-control hover:bg-hover transition-colors text-text-secondary hover:text-danger"
                aria-label={t("mailDetail.trash")}
              >
                <Trash2 className="w-4 h-4" />
              </button>
            </Tooltip>
          </div>
        </div>
      ) : (
        <div className="px-4 py-2 border-b border-border no-select flex items-center justify-between">
          <div className="flex items-center gap-3">
            <div>
              <div className="flex items-center gap-2">
                {isSearchActive ? (
                  <>
                    <MagnifierIcon size={14} className="text-accent" />
                    <h2 className="text-sm font-semibold text-text">
                      {t("mailList.search")}
                    </h2>
                    {searchResultsData && (
                      <span className="text-xs text-text-tertiary">· {searchResultsData.length}</span>
                    )}
                    {searchResults.isSearchingServer && (
                      <span className="inline-flex items-center gap-1 text-xs text-text-tertiary" role="status">
                        <LightThread form="mini" />
                        {t("search.searchingServer")}
                      </span>
                    )}
                  </>
                ) : (
                  <>
                    <h2 className="text-sm font-semibold text-text">
                      {viewTitle}
                    </h2>
                    {(activeFilter || showAllInboxes || activeCombinedFolder || showSnoozed || showScheduled || showAssigned) && (
                      <Tooltip label={t("mailList.clear")}>
                        <button
                          onClick={() => {
                            setActiveFilter(null);
                            setShowAllInboxes(false);
                            setActiveCombinedFolder(null);
                            if (showSnoozed) useAppStore.getState().setShowSnoozed(false);
                            if (showScheduled) useAppStore.getState().setShowScheduled(false);
                            if (showAssigned) useAppStore.getState().setShowAssigned(false);
                          }}
                          className="p-0.5 rounded hover:bg-hover transition-colors text-text-tertiary"
                          aria-label={t("mailList.clear")}
                        >
                          <X className="w-3 h-3" />
                        </button>
                      </Tooltip>
                    )}
                    <span className="text-xs text-text-tertiary">· {totalCount}</span>
                  </>
                )}
              </div>
            </div>
          </div>
          <div className="flex items-center gap-1">
            {canEmptyAll && mails.length > 0 && (
              <button
                onClick={handleEmptyAll}
                className="px-2 py-1 rounded-lg text-xs font-medium text-danger hover:bg-danger/10 transition-colors"
              >
                {t("mailList.emptyAll")}
              </button>
            )}
            {showSortMenu && <MailSortMenu sort={mailSort} onChange={chooseMailSort} />}
            <button
              onClick={() => setSearchOpen(true)}
              className="p-1.5 rounded-control hover:bg-hover transition-colors text-text-tertiary"
              title={t("mailList.search")}
              aria-label={t("mailList.search")}
            >
              <MagnifierIcon size={16} />
            </button>
          </div>
        </div>
      )}

      {!(searchOpen && searchQuery.length >= 2) && (
        <div className="px-4 py-1 flex items-center gap-1 no-select bg-bg-secondary/50">
          {(["all", "unread", "starred", "attachments"] as FolderFilter[]).map((f) => (
            <button
              key={f}
              onClick={() => setFolderFilter(f)}
              className={`px-2.5 py-0.5 rounded-sm text-xs font-medium transition-colors ${
                folderFilter === f
                  ? "bg-accent/15 text-accent"
                  : "text-text-tertiary hover:bg-hover hover:text-text-secondary"
              }`}
            >
              {t(`mailList.filter${f.charAt(0).toUpperCase() + f.slice(1)}`)}
            </button>
          ))}
        </div>
      )}

      <SearchBar />

      {searchOpen && searchQuery.length >= 2 ? (
        <SearchResultsList
          results={searchResults.data}
          isLoading={searchResults.isLoading}
          selectedMailId={selectedMailId}
          setSelectedMailId={setSelectedMailId}
          appSettings={appSettings}
        />
      ) : showScheduled ? (
        <ScheduledMailsView />
      ) : (
        <LoadingCrossfade
          loading={isLoading}
          skeleton={<MailListSkeleton count={12} />}
          className="flex flex-col flex-1 min-h-0"
        >
          {/* Empty states only after the view's data has arrived; a pill
              filter may legitimately empty the list with data present. */}
          {filteredMails.length === 0 && !searchOpen && !isLoading && (fetchedMails.length === 0 || folderFilter !== "all") ? (
            (() => {
              if (showAssigned) {
                return <EmptyState title={t("team.emptyTitle")} description={t("team.emptyDesc")} atmosphere />;
              }
              const isInboxView = (currentFolder?.folder_type === "inbox" || showAllInboxes)
                && !activeCategory
                && !activeFilter
                && folderFilter === "all";
              if (isInboxView) {
                return <InboxZeroState />;
              }
              // Folder-type-specific empty text, falling back to the generic
              // `default` key for any type without its own string (e.g. custom
              // folders, or any folder_type not covered by the locale files) —
              // otherwise the raw key like "empty.custom" leaks into the UI.
              const emptyKey = activeCategory
                ? "default"
                : activeFilter === "starred"
                ? "starred"
                : showAllInboxes
                ? "inbox"
                : currentFolder?.folder_type || activeCombinedFolder || "default";
              return (
                <EmptyState
                  icon={getEmptyIcon(currentFolder?.folder_type, activeCombinedFolder, activeFilter, showAllInboxes)}
                  title={t([`empty.${emptyKey}`, "empty.default"])}
                  description={t([`emptyDesc.${emptyKey}`, "emptyDesc.default"])}
                  atmosphere
                />
              );
            })()
          ) : (
            <VirtualMailList
              listRef={listRef}
              viewKey={viewKey}
              filteredMails={filteredMails}
              taskCounts={taskCounts}
              assignments={assignmentsByMessageId}
              members={teamMembersById}
              selectedMailIndex={selectedMailIndex}
              selectedMailId={selectedMailId}
              selectedMailIds={selectedMailIds}
              multiSelectMode={multiSelectMode}
              appSettings={appSettings}
              dateGroupLabels={dateGroupLabels}
              showDateGroups={showSnoozed || showAssigned || isDateSort(mailSort)}
              isOutgoing={isOutgoing}
              snoozeMenuMailId={snoozeMenu?.mail.id ?? null}
              openSnoozeMenu={openSnoozeMenu}
              moveMenuMailId={moveMenu?.mail.id ?? null}
              openMoveMenu={openMoveMenu}
              hasNextPage={hasNextPage}
              isFetchingNextPage={isFetchingNextPage}
              handleListScroll={handleListScroll}
              handleMailClick={handleMailClick}
              handleContextMenu={handleContextMenu}
              handleDragStart={handleDragStart}
              handleDrag={handleDrag}
              handleDragEnd={handleDragEnd}
              setMailItemRef={setMailItemRef}
              setMails={setMails}
              toggleMailSelection={toggleMailSelection}
              toggleStarMutation={toggleStarMutation}
              setPendingRemoveIds={setPendingRemoveIds}
              invalidateMailQueries={invalidateMailQueries}
              archiveMail={archiveMail}
              onTrashMail={trashOne}
              snoozeMail={snoozeMail}
              onArchiveSuccess={handleArchiveSuccess}
              t={t}
            />
          )}
        </LoadingCrossfade>
      )}

      <DragPreview mail={draggingMail} initialPosition={dragStartPosition.current} grabOffset={grabOffset.current} width={dragItemWidth} nodeRef={dragPreviewRef} />

      {snoozeMenu && (
        <ContextMenu
          x={snoozeMenu.x}
          y={snoozeMenu.y}
          onClose={() => setSnoozeMenu(null)}
          minWidth={SNOOZE_MENU_WIDTH}
          ariaLabel={t("snooze.snooze")}
          entries={SNOOZE_PRESETS.map((preset) => ({
            kind: "item" as const,
            id: preset.id,
            label: t(preset.labelKey),
            icon: <Clock className="w-4 h-4" />,
            onSelect: () => {
              const mailId = snoozeMenu.mail.id;
              setPendingRemoveIds([mailId]);
              runMailAction(() => snoozeMail(mailId, toSnoozeStamp(preset.at(new Date()))), {
                errorKey: "errors.snooze",
                invalidate: invalidateMailQueries,
                onPendingClear: () => setPendingRemoveIds([]),
              });
            },
          }))}
        />
      )}

      {moveMenu && (
        <FolderPicker
          folders={pickerFolders}
          accountLabel={pickerAccountLabel}
          groups={pickerCopyGroups.map((g) => ({ label: t("folder.copyTo", { account: g.account.email }), folders: g.folders }))}
          x={moveMenu.x}
          y={moveMenu.y}
          onPick={(folderId) =>
            pickerFolders.some((f) => f.id === folderId)
              ? handleMove(moveMenu.mail, folderId)
              : handleCopy(moveMenu.mail, folderId, pickerCopyGroups)
          }
          onClose={() => setMoveMenu(null)}
        />
      )}

      {contextMenu && (
        <MailContextMenu
          mail={contextMenu.mail}
          x={contextMenu.x}
          y={contextMenu.y}
          onClose={() => setContextMenu(null)}
          onReply={(m) => openCompose("reply", m)}
          onReplyAll={(m) => openCompose("replyAll", m)}
          onForward={(m) => openCompose("forward", m)}
          onCreateTask={(m) => setTaskFromMailId(m.id)}
          onAddToTask={(m) => setTaskPickerMailId(m.id)}
          onToggleFlag={handleToggleFlag}
          onClearFlags={handleClearFlags}
          onSetCategory={
            sortingEnabled && (showAllInboxes || !!activeCategory || folders.find((f) => f.id === contextMenu.mail.folder_id)?.folder_type === "inbox")
              ? (m, category) => setMailCategory.mutate({ mailId: m.id, category, rememberSender: false })
              : undefined
          }
          selectedFlags={selectedMailObjects.map((m) => m.flags ?? [])}
          onBulkFlag={(flag, action) =>
            applyBulkFlags((flags) =>
              action === "set"
                ? (flags.includes(flag) ? flags : [...flags, flag])
                : flags.filter((f) => f !== flag)
            )
          }
          onBulkClearFlags={() => applyBulkFlags(() => [])}
          onToggleStar={(m) => {
            const prev = m.is_starred;
            setMails((prev_) => prev_.map((ml) => ml.id === m.id ? { ...ml, is_starred: !prev } : ml));
            patchCachedMails(queryClient, [m.id], { is_starred: !prev });
            toggleStarMutation.mutate(m.id, {
              onError: () => {
                setMails((prev_) => prev_.map((ml) => ml.id === m.id ? { ...ml, is_starred: prev } : ml));
                patchCachedMails(queryClient, [m.id], { is_starred: prev });
              },
            });
          }}
          onToggleRead={(m) => {
            const prev = m.is_read;
            setMails((prev_) => prev_.map((ml) => ml.id === m.id ? { ...ml, is_read: !prev } : ml));
            patchCachedMails(queryClient, [m.id], { is_read: !prev });
            toggleRead(m.id).then(() => invalidateMailQueries()).catch(() => {
              setMails((prev_) => prev_.map((ml) => ml.id === m.id ? { ...ml, is_read: prev } : ml));
              patchCachedMails(queryClient, [m.id], { is_read: prev });
            });
          }}
          onArchive={(m) => {
            setPendingRemoveIds([m.id]);
            runMailAction(() => archiveMail(m.id), {
              errorKey: "errors.archive",
              invalidate: invalidateMailQueries,
              onPendingClear: () => setPendingRemoveIds([]),
            });
          }}
          onTrash={(m) => trashOne(m)}
          onTogglePin={(m) => {
            const prev = m.is_pinned;
            setMails((prev_) => prev_.map((ml) => ml.id === m.id ? { ...ml, is_pinned: !prev } : ml));
            togglePinMutation.mutate(m.id, {
              onError: () => setMails((prev_) => prev_.map((ml) => ml.id === m.id ? { ...ml, is_pinned: prev } : ml)),
            });
          }}
          onSnooze={(m, until) => {
            setPendingRemoveIds([m.id]);
            runMailAction(() => snoozeMail(m.id, until), {
              errorKey: "errors.snooze",
              invalidate: invalidateMailQueries,
              onPendingClear: () => setPendingRemoveIds([]),
            });
          }}
          selectedCount={contextMenu.bulk ? selectedMailIds.size : undefined}
          onBulkAction={contextMenu.bulk ? runBulkAction : undefined}
          onBulkSnooze={contextMenu.bulk ? handleBulkSnooze : undefined}
          onBulkMove={contextMenu.bulk ? handleBulkMove : undefined}
          onMove={contextMenu.bulk ? undefined : handleMove}
          moveFolders={contextMenu.bulk ? bulkMoveFolders : menuMoveFolders}
          moveAccountLabel={contextMenu.bulk ? undefined : menuAccountLabel}
          onCopy={contextMenu.bulk ? undefined : (m, destFolderId) => handleCopy(m, destFolderId, menuCopyGroups)}
          copyGroups={contextMenu.bulk ? undefined : menuCopyGroups.map((g) => ({ label: g.account.email, folders: g.folders }))}
          teamMembers={contextMenu.bulk || !contextMenu.mail.message_id ? undefined : teamSnapshot?.members}
          meId={teamSnapshot?.team.me}
          assignment={assignmentsByMessageId.get(contextMenu.mail.message_id) ?? null}
          onAssign={(m, userId) =>
            assignMail.mutate({ messageId: m.message_id, accountEmail: accountEmailOf(m.account_id), assignedTo: userId, subject: m.subject })
          }
          onUnassign={(m) => {
            const a = assignmentsByMessageId.get(m.message_id);
            if (a) unassignMail.mutate(a.id);
          }}
          onToggleAssignmentDone={(m) => {
            const a = assignmentsByMessageId.get(m.message_id);
            if (a) setAssignmentStatus.mutate({ id: a.id, status: a.status === "done" ? "open" : "done" });
          }}
        />
      )}

      {taskPickerMailId && (
        <TaskPickerDialog
          open
          onClose={() => setTaskPickerMailId(null)}
          onPick={(taskId) => linkMailToTaskMutation.mutate({ taskId, mailId: taskPickerMailId })}
        />
      )}

      {taskFromMailId && (
        <CreateTaskFromMail mailId={taskFromMailId} onDone={() => setTaskFromMailId(null)} />
      )}
    </div>
  );
}
