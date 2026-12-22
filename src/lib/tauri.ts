import { invoke } from "@tauri-apps/api/core";
import type { BundleImportResult, Calendar, CalendarPatch, CalendarSettings, EditScope, EventDetail, EventInput, EventPatch, EventTimes, ImportResult, InvitationView, Occurrence, RespondInvitationArgs, SubscribeResult } from "../types/calendar";
import type { Account, AiResponse, Assignment, Attachment, AttachmentWithContext, AppConfig, AppSettings, BackupOptions, BulkSaveResult, CategoryCount, ChecklistItem, Contact, ContactDomain, CreateAccountRequest, CreateRuleRequest, CreateTaskInput, EmailTemplate, ExportLabels, ExportOptions, Folder, IncomingSecurity, IncomingSettings, LicenseInfo, ListStatus, Mail, NewsletterOverview, MailCategoryInfo, MailRule, OAuthResult, OllamaStatus, RestorePreview, ScamInfo, ScamReason, ScheduledMail, SearchResult, SenderRule, SendMailRequest, SieveSupport, Signature, Task, TaskAttachment, TaskDetail, StoredBody, TaskStatus, TeamSnapshot, TrackerRecord, TrackerReport, UnsubscribeOutcome, UpdateTaskPatch, VacationSettings, VacationState } from "../types";
import { prefers24HourClock } from "./localeDefaults";

export async function listAccounts(): Promise<Account[]> {
  return invoke("list_accounts");
}

export async function createAccount(request: CreateAccountRequest): Promise<Account> {
  return invoke("create_account", { request });
}

export async function storeAccountPassword(accountId: string, password: string): Promise<void> {
  return invoke("store_account_password", { accountId, password });
}

export async function deleteAccount(accountId: string): Promise<void> {
  return invoke("delete_account", { accountId });
}

export async function updateAccountSignature(
  accountId: string,
  signatureId: string | null,
  signatureOnCompose: boolean,
  signatureOnReply: boolean,
): Promise<void> {
  return invoke("update_account_signature", { accountId, signatureId, signatureOnCompose, signatureOnReply });
}

export async function listSignatures(): Promise<Signature[]> {
  return invoke("list_signatures");
}

export async function saveSignature(input: {
  id: string | null;
  name: string;
  html: string;
  text: string;
  accountIds: string[];
}): Promise<Signature> {
  return invoke("save_signature", input);
}

export async function duplicateSignature(id: string, copyName: string): Promise<Signature> {
  return invoke("duplicate_signature", { id, copyName });
}

export async function deleteSignature(id: string): Promise<void> {
  return invoke("delete_signature", { id });
}

export async function updateAccountSyncInterval(
  accountId: string,
  syncIntervalMinutes: number,
): Promise<void> {
  return invoke("update_account_sync_interval", { accountId, syncIntervalMinutes });
}

export async function updateAccountSettings(
  accountId: string,
  displayName: string,
  color: string,
  imapHost: string,
  imapPort: number,
  smtpHost: string,
  smtpPort: number,
  smtpSecurity: string,
  loadExternalImages: string,
  incoming?: Partial<IncomingSettings>,
): Promise<void> {
  return invoke("update_account_settings", {
    accountId,
    displayName,
    color,
    imapHost,
    imapPort,
    smtpHost,
    smtpPort,
    smtpSecurity,
    loadExternalImages,
    incoming,
  });
}

export async function searchMailsRemote(query: string, accountId?: string): Promise<SearchResult[]> {
  return invoke("search_mails_remote", { query, accountId });
}

export async function listFolders(accountId: string): Promise<Folder[]> {
  return invoke("list_folders", { accountId });
}

export async function createFolder(
  accountId: string,
  name: string,
  isLocal: boolean,
): Promise<Folder> {
  return invoke("create_folder", { accountId, name, isLocal });
}

export async function deleteFolder(folderId: string): Promise<void> {
  return invoke("delete_folder", { folderId });
}

export async function renameFolder(folderId: string, newName: string): Promise<void> {
  return invoke("rename_folder", { folderId, newName });
}

export async function updateFolderColor(folderId: string, color: string): Promise<void> {
  return invoke("update_folder_color", { folderId, color });
}

export async function listMails(folderId: string, limit?: number, offset?: number, folderFilter?: string, sort?: string): Promise<Mail[]> {
  return invoke("list_mails", { folderId, limit: limit ?? null, offset: offset ?? null, folderFilter: folderFilter ?? null, sort: sort ?? null });
}

export async function listFilteredMails(filterType: string, accountId?: string, limit?: number, offset?: number, folderFilter?: string, sort?: string): Promise<Mail[]> {
  return invoke("list_filtered_mails", { filterType, accountId: accountId ?? null, limit: limit ?? null, offset: offset ?? null, folderFilter: folderFilter ?? null, sort: sort ?? null });
}

export async function listAllInboxMails(limit?: number, offset?: number, folderFilter?: string, sort?: string): Promise<Mail[]> {
  return invoke("list_all_inbox_mails", { limit: limit ?? null, offset: offset ?? null, folderFilter: folderFilter ?? null, sort: sort ?? null });
}

export async function getMail(mailId: string): Promise<Mail | null> {
  return invoke("get_mail", { mailId });
}

export async function fetchMailBody(mailId: string): Promise<Mail> {
  return invoke("fetch_mail_body", { mailId });
}

/** Raw RFC822 source, fetched from the server on demand — never cached locally. */
export async function fetchMailSource(mailId: string): Promise<string> {
  return invoke("fetch_mail_source", { mailId });
}

export async function prefetchFolder(folderId: string): Promise<void> {
  return invoke("prefetch_folder", { folderId });
}

export async function testImapConnection(
  host: string,
  port: number,
  email: string,
  password: string,
  authType?: string,
): Promise<string> {
  return invoke("test_imap_connection", { host, port, email, password, authType: authType ?? null });
}

export interface Pop3TestResult {
  message_count: number;
  supports_uidl: boolean;
}

export async function testPop3Connection(
  host: string,
  port: number,
  security: IncomingSecurity,
  email: string,
  password: string,
): Promise<Pop3TestResult> {
  return invoke("test_pop3_connection", { host, port, security, email, password });
}

export async function syncAccount(accountId: string, password?: string): Promise<void> {
  return invoke("sync_account", { accountId, password: password ?? null });
}

export async function syncAllAccounts(): Promise<void> {
  return invoke("sync_all_accounts");
}

export async function syncAutomaticAccounts(): Promise<void> {
  return invoke("sync_automatic_accounts");
}

export async function forceResyncAccount(accountId: string): Promise<void> {
  return invoke("force_resync_account", { accountId });
}

export async function syncFolder(accountId: string, folderId: string): Promise<void> {
  return invoke("sync_folder", { accountId, folderId });
}

export async function listAttachments(mailId: string): Promise<Attachment[]> {
  return invoke("list_attachments", { mailId });
}

export async function getAttachmentPreview(attachmentId: string): Promise<string | null> {
  return invoke("get_attachment_preview", { attachmentId });
}

export interface AttachmentPayload {
  name: string;
  mime_type: string;
  data: string; // base64
  size: number;
}

/// Full bytes of an attachment for re-sending. Rejects with a reason instead of
/// resolving empty, so a file that cannot be loaded can never be silently omitted
/// from an outgoing mail.
export async function getAttachmentData(attachmentId: string): Promise<AttachmentPayload> {
  return invoke("get_attachment_data", { attachmentId });
}

export async function openAttachment(attachmentId: string): Promise<string> {
  return invoke("open_attachment", { attachmentId });
}

export async function startAttachmentDrag(attachmentId: string): Promise<void> {
  return invoke("start_attachment_drag", { attachmentId });
}

export async function quickLookAttachment(attachmentId: string): Promise<void> {
  return invoke("quick_look_attachment", { attachmentId });
}

/** Opens a compose attachment from a temp copy; `false` when it would run as a program. */
export async function openComposeAttachment(name: string, data: string): Promise<boolean> {
  return invoke("open_compose_attachment", { name, data });
}

export async function revealAttachment(attachmentId: string): Promise<void> {
  return invoke("reveal_attachment", { attachmentId });
}

export async function saveAttachment(attachmentId: string): Promise<string | null> {
  return invoke("save_attachment", { attachmentId });
}

export async function searchMails(
  query: string,
  accountId?: string,
): Promise<SearchResult[]> {
  return invoke("search_mails", { query, accountId: accountId ?? null });
}

export async function toggleStar(mailId: string): Promise<boolean> {
  return invoke("toggle_star", { mailId });
}

export async function toggleRead(mailId: string): Promise<boolean> {
  return invoke("toggle_read", { mailId });
}

export async function markAsRead(mailId: string): Promise<void> {
  return invoke("mark_as_read", { mailId });
}

export async function trashMail(mailId: string): Promise<void> {
  return invoke("trash_mail", { mailId });
}

/** How many of these mails a delete would also remove from a POP3 server. */
export async function countPop3ServerDeletes(mailIds: string[]): Promise<number> {
  return invoke("count_pop3_server_deletes", { mailIds });
}

/** Deletes on the server without a stop in Trash — for a draft that was sent or saved anew. */
export async function deleteMailPermanently(mailId: string): Promise<void> {
  return invoke("trash_mail", { mailId, permanent: true });
}

export async function moveMail(mailId: string, destFolderId: string): Promise<void> {
  return invoke("move_mail", { mailId, destFolderId });
}

/** Into a folder of another account; the original stays where it is. */
export async function copyMailToFolder(mailId: string, destFolderId: string): Promise<void> {
  return invoke("copy_mail_to_folder", { mailId, destFolderId });
}

export async function archiveMail(mailId: string): Promise<void> {
  return invoke("archive_mail", { mailId });
}

export async function getThreadMails(mailId: string): Promise<Mail[]> {
  return invoke("get_thread_mails", { mailId });
}

export async function setMailFlags(mailId: string, flags: string[]): Promise<string[]> {
  return invoke("set_mail_flags", { mailId, flags });
}

export async function toggleMailFlag(mailId: string, flag: string): Promise<string[]> {
  return invoke("toggle_mail_flag", { mailId, flag });
}

type RawAppSettings = Omit<AppSettings, "use_24h_clock"> & { use_24h_clock: boolean | null };

export async function getAppSettings(): Promise<AppSettings> {
  const s = await invoke<RawAppSettings>("get_app_settings");
  return { ...s, use_24h_clock: s.use_24h_clock ?? prefers24HourClock() };
}

export async function updateAppSettings(settings: AppSettings): Promise<void> {
  return invoke("update_app_settings", { settings });
}

export async function getAppConfig(): Promise<AppConfig> {
  return invoke("get_app_config");
}

export async function sendMail(request: SendMailRequest): Promise<void> {
  return invoke("send_mail", { request });
}

/// Resolves to the local mail id of the saved draft, or null when the account's
/// provider only stores it server-side (Gmail/Outlook) and the next sync must fetch it.
export async function saveDraft(request: SendMailRequest): Promise<string | null> {
  return invoke("save_draft", { request });
}

export async function backfillBodies(accountId: string): Promise<void> {
  return invoke("backfill_bodies", { accountId });
}

export async function testSmtpConnection(
  host: string,
  port: number,
  email: string,
  password: string,
  security?: string,
  authType?: string,
): Promise<string> {
  return invoke("test_smtp_connection", { host, port, email, password, security: security ?? null, authType: authType ?? null });
}

export async function startOAuth(provider: string): Promise<OAuthResult> {
  return invoke("start_oauth", { provider });
}

export async function hideToTray(): Promise<void> {
  return invoke("hide_to_tray");
}

export async function quitApp(): Promise<void> {
  return invoke("quit_app");
}

export async function startMailExport(options: ExportOptions, labels: ExportLabels): Promise<boolean> {
  return invoke("start_mail_export", { options, labels });
}

export async function cancelMailExport(): Promise<void> {
  return invoke("cancel_mail_export");
}

export async function openLastExportFolder(): Promise<void> {
  return invoke("open_last_export_folder");
}

export async function mailExportRunning(): Promise<boolean> {
  return invoke("mail_export_running");
}

export async function listCombinedFolderMails(folderType: string, limit?: number, offset?: number, folderFilter?: string, sort?: string): Promise<Mail[]> {
  return invoke("list_combined_folder_mails", { folderType, limit: limit ?? null, offset: offset ?? null, folderFilter: folderFilter ?? null, sort: sort ?? null });
}

export async function countFolderMails(folderId: string): Promise<number> {
  return invoke("count_folder_mails", { folderId });
}

export async function emptyTrash(accountId: string): Promise<number> {
  return invoke("empty_trash", { accountId });
}

export async function emptySpam(accountId: string): Promise<number> {
  return invoke("empty_spam", { accountId });
}

export async function countCombinedFolderMails(folderType: string): Promise<number> {
  return invoke("count_combined_folder_mails", { folderType });
}

export async function countSearchableMails(accountId?: string): Promise<number> {
  return invoke("count_searchable_mails", { accountId: accountId ?? null });
}

export async function emptyAllTrash(): Promise<number> {
  return invoke("empty_all_trash");
}

export async function emptyAllSpam(): Promise<number> {
  return invoke("empty_all_spam");
}

export async function createBackup(options: BackupOptions): Promise<void> {
  return invoke("create_backup", { options });
}

export async function previewRestore(): Promise<RestorePreview | null> {
  return invoke("preview_restore");
}

export async function restoreBackup(filePath: string, strategy: string, passphrase?: string): Promise<void> {
  return invoke("restore_backup", { filePath, strategy, passphrase: passphrase ?? null });
}

export async function searchContacts(query: string, accountId?: string): Promise<Contact[]> {
  return invoke("search_contacts", { query, accountId: accountId ?? null });
}

export async function getContactDomains(): Promise<ContactDomain[]> {
  return invoke("contact_domains");
}

export async function listRules(accountId: string): Promise<MailRule[]> {
  return invoke("list_rules", { accountId });
}

export async function createRule(request: CreateRuleRequest): Promise<MailRule> {
  return invoke("create_rule", { request });
}

export async function updateRule(rule: MailRule): Promise<void> {
  return invoke("update_rule", { rule });
}

export async function deleteRule(ruleId: string): Promise<void> {
  return invoke("delete_rule", { ruleId });
}

export async function applyRulesNow(accountId: string): Promise<number> {
  return invoke("apply_rules_now", { accountId });
}

export async function unsubscribeMail(mailId: string, trashExisting: boolean): Promise<UnsubscribeOutcome> {
  return invoke("unsubscribe_mail", { mailId, trashExisting });
}

export async function recordMailTrackers(records: TrackerRecord[]): Promise<number> {
  return invoke("record_mail_trackers", { records });
}

export async function listUnscannedBodies(limit: number): Promise<StoredBody[]> {
  return invoke("list_unscanned_bodies", { limit });
}

export async function getTrackerReport(accountId?: string, days?: number): Promise<TrackerReport> {
  return invoke("get_tracker_report", { accountId: accountId ?? null, days: days ?? null });
}

export async function getNewsletterOverview(accountId?: string): Promise<NewsletterOverview> {
  return invoke("get_newsletter_overview", { accountId: accountId ?? null });
}

export async function fetchBulkBodies(): Promise<number> {
  return invoke("fetch_bulk_bodies");
}

export async function blockSender(mailId: string, trashExisting: boolean): Promise<UnsubscribeOutcome> {
  return invoke("block_sender", { mailId, trashExisting });
}

export async function getListStatus(mailId: string): Promise<ListStatus> {
  return invoke("get_list_status", { mailId });
}

export async function allowListAgain(id: string): Promise<void> {
  return invoke("allow_list_again", { id });
}

export async function retryUnsubscribe(id: string): Promise<UnsubscribeOutcome> {
  return invoke("retry_unsubscribe", { id });
}

export async function registerMailtoHandler(): Promise<void> {
  return invoke("register_mailto_handler");
}

export async function unregisterMailtoHandler(): Promise<void> {
  return invoke("unregister_mailto_handler");
}

export type CredentialStorageStatus = "sealed" | "dpapi" | "unprotected";

export async function credentialStorageStatus(): Promise<CredentialStorageStatus> {
  return invoke("credential_storage_status");
}

export async function isMailtoHandler(): Promise<boolean> {
  return invoke("is_mailto_handler");
}

export async function getStartupMailto(): Promise<string | null> {
  return invoke("get_startup_mailto");
}

export async function getStartupCompose(): Promise<boolean> {
  return invoke("get_startup_compose");
}

export async function checkOllamaStatus(): Promise<OllamaStatus> {
  return invoke("check_ollama_status");
}

export async function summarizeMail(mailId: string): Promise<AiResponse> {
  return invoke("summarize_mail", { mailId });
}

export async function summarizeThread(mailId: string): Promise<AiResponse> {
  return invoke("summarize_thread", { mailId });
}

export async function suggestReplies(mailId: string): Promise<AiResponse> {
  return invoke("suggest_replies", { mailId });
}

export async function suggestThreadReplies(mailId: string): Promise<AiResponse> {
  return invoke("suggest_thread_replies", { mailId });
}

export async function aiSearchAttachments(query: string, accountId?: string): Promise<AiResponse> {
  return invoke("ai_search_attachments", { query, accountId: accountId ?? null });
}

export async function scheduleSend(request: SendMailRequest, scheduledAt: string): Promise<string> {
  return invoke("schedule_send", { request, scheduledAt });
}

export async function cancelScheduledSend(draftId: string): Promise<void> {
  return invoke("cancel_scheduled_send", { draftId });
}

export async function listScheduledMails(): Promise<ScheduledMail[]> {
  return invoke("list_scheduled_mails");
}

export async function checkScheduledMails(): Promise<number> {
  return invoke("check_scheduled_mails");
}

export interface ComposeAutosave {
  id: string;
  payload: string;
  updated_at: string;
}

export async function saveComposeAutosave(id: string, payload: string): Promise<void> {
  return invoke("save_compose_autosave", { id, payload });
}

export async function deleteComposeAutosave(id: string): Promise<void> {
  return invoke("delete_compose_autosave", { id });
}

export async function listComposeAutosaves(): Promise<ComposeAutosave[]> {
  return invoke("list_compose_autosaves");
}

export async function categorizePendingMails(): Promise<number> {
  return invoke("categorize_pending_mails");
}

export async function listCategoryMails(category: string, folderId: string | null, limit?: number, offset?: number, folderFilter?: string, sort?: string): Promise<Mail[]> {
  return invoke("list_category_mails", { category, folderId, limit: limit ?? null, offset: offset ?? null, folderFilter: folderFilter ?? null, sort: sort ?? null });
}

export async function listCategoryCounts(): Promise<CategoryCount[]> {
  return invoke("list_category_counts");
}

export async function getMailCategoryInfo(mailId: string): Promise<MailCategoryInfo | null> {
  return invoke("get_mail_category_info", { mailId });
}

export async function setMailCategory(mailId: string, category: string | null, rememberSender: boolean): Promise<number> {
  return invoke("set_mail_category", { mailId, category, rememberSender });
}

export async function listSenderCategories(): Promise<SenderRule[]> {
  return invoke("list_sender_categories");
}

export async function deleteSenderCategory(email: string): Promise<void> {
  return invoke("delete_sender_category", { email });
}

export async function resetCategories(): Promise<void> {
  return invoke("reset_categories");
}

export async function clearAiCache(mailId?: string): Promise<void> {
  return invoke("clear_ai_cache", { mailId: mailId ?? null });
}

export async function togglePin(mailId: string): Promise<boolean> {
  return invoke("toggle_pin", { mailId });
}

export async function snoozeMail(mailId: string, until: string): Promise<void> {
  return invoke("snooze_mail", { mailId, until });
}

export async function unsnoozeMail(mailId: string): Promise<void> {
  return invoke("unsnooze_mail", { mailId });
}

export async function listSnoozedMails(accountId?: string): Promise<Mail[]> {
  return invoke("list_snoozed_mails", { accountId: accountId ?? null });
}

export async function checkSnoozedMails(): Promise<number> {
  return invoke("check_snoozed_mails");
}

export async function countSnoozedMails(): Promise<number> {
  return invoke("count_snoozed_mails");
}

export async function countStarredMails(): Promise<number> {
  return invoke("count_starred_mails");
}

export async function listTemplates(): Promise<EmailTemplate[]> {
  return invoke("list_templates");
}

export async function createTemplate(name: string, subject: string, bodyHtml: string, bodyText: string): Promise<EmailTemplate> {
  return invoke("create_template", { name, subject, bodyHtml, bodyText });
}

export async function updateTemplate(id: string, name: string, subject: string, bodyHtml: string, bodyText: string): Promise<void> {
  return invoke("update_template", { id, name, subject, bodyHtml, bodyText });
}

export async function deleteTemplate(id: string): Promise<void> {
  return invoke("delete_template", { id });
}

export async function batchUpdateMails(mailIds: string[], action: string): Promise<void> {
  return invoke("batch_update_mails", { mailIds, action });
}

export async function licenseLogin(email: string, password: string): Promise<LicenseInfo> {
  return invoke("license_login", { email, password });
}

export async function licenseLogout(): Promise<void> {
  return invoke("license_logout");
}

export async function getLicenseInfo(): Promise<LicenseInfo> {
  return invoke("get_license_info");
}

export async function verifyLicense(): Promise<LicenseInfo> {
  return invoke("verify_license");
}

export async function activateLicenseKey(key: string, email: string): Promise<LicenseInfo> {
  return invoke("activate_license_key", { key, email });
}

export async function checkFeature(feature: string): Promise<boolean> {
  return invoke("check_feature", { feature });
}

export async function getDeviceId(): Promise<string> {
  return invoke("get_device_id");
}

export async function checkLicenseStartup(): Promise<LicenseInfo> {
  return invoke("check_license_startup");
}

export async function teamHeartbeat(): Promise<TeamSnapshot | null> {
  return invoke("team_heartbeat");
}

export async function teamListAssignments(): Promise<Assignment[]> {
  return invoke("team_list_assignments");
}

export async function teamAssignMail(messageId: string, accountEmail: string, assignedTo: string, subject: string): Promise<Assignment> {
  return invoke("team_assign_mail", { messageId, accountEmail, assignedTo, subject });
}

export async function teamSetAssignmentStatus(id: string, status: "open" | "done"): Promise<Assignment> {
  return invoke("team_set_assignment_status", { id, status });
}

export async function teamUnassign(id: string): Promise<void> {
  return invoke("team_unassign", { id });
}

export async function listMailsByMessageIds(messageIds: string[]): Promise<Mail[]> {
  return invoke("list_mails_by_message_ids", { messageIds });
}

export async function searchAttachments(params: {
  query: string;
  accountIds?: string[];
  folderId?: string;
  fileExtensions?: string[];
  excludeExtensions?: string[];
  sortBy?: string;
  sortOrder?: string;
  limit?: number;
  offset?: number;
}): Promise<AttachmentWithContext[]> {
  return invoke("search_attachments", {
    query: params.query,
    accountIds: params.accountIds ?? null,
    folderId: params.folderId ?? null,
    fileExtensions: params.fileExtensions ?? null,
    excludeExtensions: params.excludeExtensions ?? null,
    sortBy: params.sortBy ?? null,
    sortOrder: params.sortOrder ?? null,
    limit: params.limit ?? null,
    offset: params.offset ?? null,
  });
}

export async function countAttachments(params: {
  query: string;
  accountIds?: string[];
  folderId?: string;
  fileExtensions?: string[];
  excludeExtensions?: string[];
}): Promise<number> {
  return invoke("count_attachments", {
    query: params.query,
    accountIds: params.accountIds ?? null,
    folderId: params.folderId ?? null,
    fileExtensions: params.fileExtensions ?? null,
    excludeExtensions: params.excludeExtensions ?? null,
  });
}

export async function bulkSaveAttachments(attachmentIds: string[]): Promise<BulkSaveResult> {
  return invoke("bulk_save_attachments", { attachmentIds });
}

export async function checkConnectivity(): Promise<boolean> {
  return invoke("check_connectivity");
}

export async function invalidateConnections(): Promise<void> {
  return invoke("invalidate_connections");
}

export async function setDockBadge(count: number | null, accentHex: string): Promise<void> {
  return invoke("set_dock_badge", { count, accent: accentHex });
}

export async function getSystemAccentColor(): Promise<string | null> {
  return invoke("get_system_accent_color");
}

// titleBarVar names the CSS variable behind the caller's title bar (Win 11 caption strip).
export async function setWindowTheme(dark: boolean, followsSystem: boolean, titleBarVar: string): Promise<void> {
  const titleBarColor = getComputedStyle(document.documentElement).getPropertyValue(titleBarVar).trim() || null;
  return invoke("set_window_theme", { dark, followsSystem, titleBarColor });
}

export interface BootstrapState {
  accounts: Account[];
  folders: Folder[]; // all accounts, flat
  folder_id: string | null; // the folder `mails` below belongs to
  mails: Mail[]; // first page of that folder
  mail_sort: string;
}

/// Single startup round trip replacing list_accounts + list_folders x N +
/// list_mails, used to warm the query caches before the normal hook chain runs.
export async function bootstrapState(lastFolderId: string | null): Promise<BootstrapState> {
  return invoke("bootstrap_state", { lastFolderId });
}

// ---- Tasks ----

export async function listTasks(status?: TaskStatus): Promise<Task[]> {
  return invoke("list_tasks", { status: status ?? null });
}

export async function getTask(id: string): Promise<TaskDetail> {
  return invoke("get_task", { id });
}

export async function createTask(input: CreateTaskInput): Promise<Task> {
  return invoke("create_task", { input });
}

export async function updateTask(id: string, patch: UpdateTaskPatch): Promise<Task> {
  return invoke("update_task", { id, patch });
}

export async function deleteTask(id: string): Promise<void> {
  return invoke("delete_task", { id });
}

export async function moveTask(id: string, status: TaskStatus, index: number): Promise<Task[]> {
  return invoke("move_task", { id, status, index });
}

export async function countOpenTasks(): Promise<number> {
  return invoke("count_open_tasks");
}

export async function addChecklistItem(taskId: string, text: string): Promise<ChecklistItem> {
  return invoke("add_checklist_item", { taskId, text });
}

export async function updateChecklistItem(id: string, text?: string, done?: boolean): Promise<ChecklistItem> {
  return invoke("update_checklist_item", { id, text: text ?? null, done: done ?? null });
}

export async function deleteChecklistItem(id: string): Promise<void> {
  return invoke("delete_checklist_item", { id });
}

export async function reorderChecklist(taskId: string, ids: string[]): Promise<void> {
  return invoke("reorder_checklist", { taskId, ids });
}

export async function createTaskFromMail(mailId: string): Promise<Task> {
  return invoke("create_task_from_mail", { mailId });
}

/// Copies a mail's own attachments into the task's file store. Attachments the
/// sync hasn't downloaded yet are skipped, so the result can be shorter than the
/// ids passed in.
export async function copyMailAttachmentsToTask(taskId: string, attachmentIds: string[]): Promise<TaskAttachment[]> {
  return invoke("copy_mail_attachments_to_task", { taskId, attachmentIds });
}

export async function linkTaskMail(taskId: string, mailId: string): Promise<void> {
  return invoke("link_task_mail", { taskId, mailId });
}

export async function unlinkTaskMail(taskId: string, mailId: string): Promise<void> {
  return invoke("unlink_task_mail", { taskId, mailId });
}

export async function tasksForMail(mailId: string): Promise<Task[]> {
  return invoke("tasks_for_mail", { mailId });
}

export async function tasksForMails(mailIds: string[]): Promise<Record<string, number>> {
  return invoke("tasks_for_mails", { mailIds });
}

/// Opens the native file picker; resolves to an empty array (not an error) when the user cancels.
export async function addTaskAttachments(taskId: string): Promise<TaskAttachment[]> {
  return invoke("add_task_attachments", { taskId });
}

/// For an OS file dropped straight onto the drawer (no picker involved), so the
/// backend gets the bytes directly rather than a path it would need to re-read.
export async function addTaskAttachmentData(taskId: string, filename: string, dataBase64: string): Promise<TaskAttachment> {
  return invoke("add_task_attachment_data", { taskId, filename, dataBase64 });
}

export async function removeTaskAttachment(id: string): Promise<void> {
  return invoke("remove_task_attachment", { id });
}

export async function openTaskAttachment(id: string): Promise<string> {
  return invoke("open_task_attachment", { id });
}

export async function revealTaskAttachment(id: string): Promise<void> {
  return invoke("reveal_task_attachment", { id });
}

export async function startTaskAttachmentDrag(id: string): Promise<void> {
  return invoke("start_task_attachment_drag", { id });
}

export async function checkSieveSupport(accountId: string): Promise<SieveSupport> {
  return invoke("check_sieve_support", { accountId });
}

export async function getVacation(accountId: string): Promise<VacationState> {
  return invoke("get_vacation", { accountId });
}

export async function setVacation(accountId: string, settings: VacationSettings): Promise<void> {
  return invoke("set_vacation", { accountId, settings });
}

// ---- Calendar ----

export async function listCalendars(defaultName: string): Promise<Calendar[]> {
  return invoke("list_calendars", { defaultName });
}

export async function createCalendar(name: string, color: string): Promise<Calendar> {
  return invoke("create_calendar", { name, color });
}

export async function updateCalendar(id: string, patch: CalendarPatch): Promise<Calendar> {
  return invoke("update_calendar", { id, patch });
}

export async function deleteCalendar(id: string): Promise<void> {
  return invoke("delete_calendar", { id });
}

export async function listOccurrences(from: string, to: string, calendarIds?: string[]): Promise<Occurrence[]> {
  return invoke("list_occurrences", { from, to, calendarIds: calendarIds ?? null });
}

export async function getEvent(id: string): Promise<EventDetail> {
  return invoke("get_event", { id });
}

export async function createEvent(input: EventInput): Promise<EventDetail> {
  return invoke("create_event", { input });
}

export async function updateEvent(id: string, occurrenceKey: string | null, scope: EditScope, patch: EventPatch): Promise<EventDetail> {
  return invoke("update_event", { id, occurrenceKey, scope, patch });
}

export async function deleteEvent(id: string, occurrenceKey: string | null, scope: EditScope): Promise<void> {
  return invoke("delete_event", { id, occurrenceKey, scope });
}

export async function moveOccurrence(id: string, occurrenceKey: string | null, times: EventTimes, scope: EditScope): Promise<EventDetail> {
  return invoke("move_occurrence", { id, occurrenceKey, times, scope });
}

export async function searchEvents(query: string, from: string): Promise<Occurrence[]> {
  return invoke("search_events", { query, from });
}

export async function countTodayOccurrences(): Promise<number> {
  return invoke("count_today_occurrences");
}

export async function getCalendarSettings(): Promise<CalendarSettings> {
  return invoke("get_calendar_settings");
}

export async function updateCalendarSettings(settings: CalendarSettings): Promise<void> {
  return invoke("update_calendar_settings", { settings });
}

export async function getMailInvitation(mailId: string): Promise<InvitationView | null> {
  return invoke("get_mail_invitation", { mailId });
}

export async function respondInvitation(args: RespondInvitationArgs): Promise<void> {
  return invoke("respond_invitation", { ...args });
}

export async function addPublishedEvent(mailId: string, calendarId: string): Promise<ImportResult> {
  return invoke("add_published_event", { mailId, calendarId });
}

export async function removeCancelledEvent(mailId: string): Promise<void> {
  return invoke("remove_cancelled_event", { mailId });
}

/** Opens the native file picker; null when the user cancels. */
export async function importIcs(calendarId: string): Promise<ImportResult | null> {
  return invoke("import_ics", { calendarId });
}

/** Opens the native save dialog; false when the user cancels. */
export async function exportIcs(calendarId: string): Promise<boolean> {
  return invoke("export_ics", { calendarId });
}

export async function importCalendarFiles(untitledName: string): Promise<BundleImportResult | null> {
  return invoke("import_calendar_files", { untitledName });
}

export async function subscribeCalendar(url: string, color: string, refreshMinutes: number): Promise<SubscribeResult> {
  return invoke("subscribe_calendar", { url, color, refreshMinutes });
}

export async function refreshSubscription(id: string): Promise<Calendar> {
  return invoke("refresh_subscription", { id });
}

export async function getSubscriptionUrl(id: string): Promise<string> {
  return invoke("get_subscription_url", { id });
}

export async function updateSubscriptionUrl(id: string, url: string): Promise<Calendar> {
  return invoke("update_subscription_url", { id, url });
}

export async function tasksInRange(from: string, to: string): Promise<Task[]> {
  return invoke("tasks_in_range", { from, to });
}

export async function assessPendingScamMails(): Promise<number> {
  return invoke("assess_pending_scam_mails");
}

export async function getScamInfo(mailId: string): Promise<ScamInfo | null> {
  return invoke("get_scam_info", { mailId });
}

export async function allowScamSender(mailId: string): Promise<void> {
  return invoke("allow_scam_sender", { mailId });
}

export async function addScamReasons(mailId: string, reasons: ScamReason[]): Promise<void> {
  return invoke("add_scam_reasons", { mailId, reasons });
}
