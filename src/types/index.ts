import type { Intensity, SeasonMode } from "@/lib/seasons/types";

export type AccountProvider = "google" | "microsoft" | "apple" | "fastmail" | "protonmail" | "webde" | "gmx" | "custom";
export type SmtpSecurity = "starttls" | "ssl";

export type IncomingProtocol = "imap" | "pop3";
export type IncomingSecurity = "ssl" | "starttls";
export type Pop3DeleteMode = "keep" | "after_fetch" | "after_days";

export interface Account {
  id: string;
  email: string;
  display_name: string;
  provider: AccountProvider;
  color: string;
  imap_host: string;
  imap_port: number;
  smtp_host: string;
  smtp_port: number;
  smtp_security: SmtpSecurity;
  auth_type: string;
  incoming_protocol: IncomingProtocol;
  incoming_security: IncomingSecurity;
  pop3_delete_mode: Pop3DeleteMode;
  pop3_delete_after_days: number;
  pop3_delete_with_local: boolean;
  signature_id: string | null;
  /** Content of the assigned signature; empty when the account has none. */
  signature_html: string;
  signature_text: string;
  signature_on_compose: boolean;
  signature_on_reply: boolean;
  sync_interval_minutes: number;
  load_external_images: string;
  created_at: string;
  updated_at: string;
}

export interface Signature {
  id: string;
  name: string;
  html: string;
  text: string;
  created_at: string;
  updated_at: string;
}

export type IncomingSettings = Pick<
  Account,
  "incoming_protocol" | "incoming_security" | "pop3_delete_mode" | "pop3_delete_after_days" | "pop3_delete_with_local"
>;

export interface CreateAccountRequest extends Partial<IncomingSettings> {
  email: string;
  display_name: string;
  provider: string;
  color: string;
  imap_host: string;
  imap_port: number;
  smtp_host: string;
  smtp_port: number;
  smtp_security: SmtpSecurity;
  password: string;
  auth_type: string;
}

export type FolderType = "inbox" | "sent" | "drafts" | "trash" | "spam" | "archive" | "custom";

export interface Folder {
  id: string;
  account_id: string;
  name: string;
  folder_type: FolderType;
  path: string;
  unread_count: number;
  total_count: number;
  is_local: boolean;
  color: string;
}

export interface MailAddress {
  name: string;
  email: string;
}

export interface Mail {
  id: string;
  account_id: string;
  folder_id: string;
  message_id: string;
  uid: number | null;
  subject: string;
  from: MailAddress;
  to: MailAddress[];
  cc: MailAddress[];
  bcc: MailAddress[];
  date: string;
  snippet: string;
  body_text: string;
  body_html: string;
  is_read: boolean;
  is_starred: boolean;
  is_flagged: boolean;
  is_replied: boolean;
  is_forwarded: boolean;
  has_attachments: boolean;
  thread_id: string | null;
  in_reply_to: string | null;
  references: string;
  size_bytes: number | null;
  flags: string[];
  list_unsubscribe: string | null;
  reply_to: MailAddress[];
  is_pinned: boolean;
  snoozed_until: string | null;
  category: string | null;
  scam_level: string | null;
  high_priority: boolean;
}

export type MailFlag = "red" | "orange" | "yellow" | "green" | "blue" | "purple" | "gray";

export const MAIL_FLAG_COLORS: Record<MailFlag, { bg: string; text: string; nameKey: string }> = {
  red: { bg: "#ef4444", text: "white", nameKey: "flags.red" },
  orange: { bg: "#f97316", text: "white", nameKey: "flags.orange" },
  yellow: { bg: "#eab308", text: "black", nameKey: "flags.yellow" },
  green: { bg: "#22c55e", text: "white", nameKey: "flags.green" },
  blue: { bg: "#3b82f6", text: "white", nameKey: "flags.blue" },
  purple: { bg: "#8b5cf6", text: "white", nameKey: "flags.purple" },
  gray: { bg: "#6b7280", text: "white", nameKey: "flags.gray" },
};

export type DensityMode = "compact" | "comfortable" | "spacious";
export type ThreadViewMode = "classic" | "chat";
export type AccentColor = "terracotta" | "blue" | "purple" | "green" | "orange" | "pink" | "red" | "teal" | "amber" | "system";

export interface AppSettings {
  launch_on_startup: boolean;
  show_in_tray: boolean;
  use_24h_clock: boolean;
  show_all_unread_counts: boolean;
  show_cleanup_counts: boolean;
  show_starred_count: boolean;
  notifications_enabled: boolean;
  notification_sound: boolean;
  language: string;
  density: DensityMode;
  accent_color: AccentColor;
  ai_enabled: boolean;
  ollama_url: string;
  ai_model: string;
  undo_send_delay: number;
  theme_mode: string;
  transparent_sidebar: boolean;
  strip_tracking_params: boolean;
  use_system_font: boolean;
  compose_font: string;
  compose_font_size: number; // pt
  mail_sort: string;
  thread_view: ThreadViewMode;
  sorting_enabled: boolean;
  hidden_categories: string[];
  /** Starred mails are listed under Starred only; on the server they stay in the inbox. */
  hide_starred_in_inbox: boolean;
  /** Compose opens docked in the main window instead of in a window of its own. */
  compose_docked: boolean;
  /** Reading size of mail content in percent: 100, 115, 130 or 150. */
  mail_text_size: number;
  seasons_enabled: boolean;
  seasons_mode: SeasonMode;
  seasons_intensity: Intensity;
  seasons_pointer: boolean;
  seasons_sidebar_object: boolean;
  seasons_send_plane: boolean;
  seasons_empty_scene: boolean;
  seasons_occasions: boolean;
  seasons_folder_hats: boolean;
}

export interface CategoryReason {
  code: string;
  params: Record<string, string>;
}

export interface ScamReason {
  code: string;
  params: Record<string, string>;
}

export interface ScamInfo {
  level: string;
  reasons: ScamReason[];
  sender: string;
  allowed: boolean;
}

export interface MailCategoryInfo {
  category: string | null;
  source: string | null;
  reasons: CategoryReason[];
  sender: string;
  sender_rule: string | null;
}

export interface CategoryCount {
  folder_id: string;
  category: string;
  unread: number;
  total: number;
}

export interface SenderRule {
  email: string;
  category: string;
  created_at: string;
}

export interface OllamaStatus {
  connected: boolean;
  models: string[];
  error: string | null;
}

export interface AiStreamEvent {
  request_id: string;
  chunk: string;
  done: boolean;
  error: string | null;
}

export interface AiResponse {
  request_id: string;
  cached_text: string | null;
}

export interface ReplySuggestion {
  tone: string;
  text: string;
}

export interface AiRepliesEvent {
  request_id: string;
  replies: ReplySuggestion[];
  error: string | null;
}

export interface TrackerHit {
  kind: "pixel" | "hidden" | "tracking_domain";
  domain: string;
  company: string | null;
  count: number;
}

export interface TrackerRecord {
  mail_id: string;
  hits: TrackerHit[];
}

export interface StoredBody {
  mail_id: string;
  html: string;
}

export interface TrackerReport {
  days: number;
  scanned_mails: number;
  mails_with_trackers: number;
  total: number;
  other_count: number;
  by_kind: { pixel: number; hidden: number; tracking_domain: number };
  companies: Array<{ name: string; known: boolean; count: number }>;
  other_domains: Array<{ name: string; known: boolean; count: number }>;
  senders: Array<{ name: string; address: string; count: number; mails: number }>;
}

export type ListOffer = "unsubscribe" | "block" | "none";

export interface NewsletterRow {
  account_id: string;
  key: string;
  name: string;
  address: string;
  count: number;
  read: number;
  last_received: string;
  trackers: number;
  sample_mail_id: string;
  offer: ListOffer;
  subscription: Unsubscription | null;
}

export interface NewsletterOverview {
  rows: NewsletterRow[];
  mails: number;
  unsubscribed: number;
  blocked: number;
}

export interface Unsubscription {
  id: string;
  display_name: string;
  status: "waiting" | "quiet" | "still_sending" | "blocked";
  requested_at: string;
  web_pending: boolean;
  quiet_days: number;
  sorted_count: number;
  can_retry: boolean;
}

export interface ListStatus {
  offer: ListOffer;
  name: string;
  subscription: Unsubscription | null;
}

export interface UnsubscribeOutcome {
  subscription: Unsubscription;
  web_url: string | null;
  trashed: number;
}

export interface SyncStats {
  new_mails: number;
  folder_name: string;
}

export interface Attachment {
  id: string;
  mail_id: string;
  filename: string;
  mime_type: string | null;
  size_bytes: number | null;
  content_id: string | null;
  is_inline: boolean;
  /** The sender's own Content-Disposition, as opposed to inline-ness we inferred. */
  declared_inline: boolean;
  local_path: string | null;
}

export interface SyncProgress {
  account_id: string;
  status: "connecting" | "syncing_folders" | "syncing_mails" | "folder_error" | "prefetching" | "done" | "error" | "skipped";
  folder_name: string | null;
  folder_index: number;
  folder_count: number;
  folder_done: number;
  folder_total: number;
  new_mails: number;
  message: string;
}

export interface Contact {
  email: string;
  name: string;
  frequency: number;
}

export interface ContactDomain {
  domain: string;
  frequency: number;
}

export interface SearchResult {
  mail_id: string;
  subject: string;
  snippet: string;
  from_name: string;
  from_email: string;
  date: string;
  folder_id: string;
  folder_name: string;
  is_read: boolean;
  has_attachments: boolean;
  rank: number;
}

export interface SendAttachment {
  name: string;
  mime_type: string;
  data: string; // base64
  /// Expected byte length after decoding. The backend refuses to send an attachment
  /// whose payload does not match, so truncation cannot pass unnoticed.
  size?: number;
  /// Set for images referenced as cid: from the HTML body (quoted signature
  /// logos); the backend sends them as inline parts instead of listed files.
  content_id?: string;
}

export interface SendMailRequest {
  account_id: string;
  to: string[];
  cc: string[];
  bcc: string[];
  subject: string;
  body_text: string;
  body_html?: string;
  in_reply_to?: string;
  references?: string;
  attachments?: SendAttachment[];
  high_priority?: boolean;
}

export interface BackupOptions {
  include_settings: boolean;
  include_accounts: boolean;
  include_folders: boolean;
  include_mails: boolean;
  include_attachments: boolean;
  // Optional so callers built before this option existed still type-check.
  include_tasks?: boolean;
  include_calendar?: boolean;
  include_credentials?: boolean;
  passphrase?: string;
}

export interface BackupProgress {
  status: string;
  message: string;
  current_step: number;
  total_steps: number;
}

export interface BackupManifest {
  version: number;
  schema_version: number;
  created_at: string;
  includes: { app_settings: boolean; accounts: boolean; folders: boolean; mails: boolean; attachments: boolean; tasks: boolean; calendar?: boolean; credentials: boolean };
  stats: { account_count: number; folder_count: number; mail_count: number; attachment_count: number; task_count: number };
}

export interface BackfillProgress {
  account_id: string;
  processed: number;
  total: number;
}

export interface RestorePreview {
  file_path: string;
  manifest: BackupManifest;
  existing_account_emails: string[];
  has_credentials: boolean;
}

export interface OAuthResult {
  email: string;
  access_token: string;
  refresh_token: string;
}

export interface MailRule {
  id: string;
  account_id: string;
  name: string;
  enabled: boolean;
  priority: number;
  from_contains: string | null;
  to_contains: string | null;
  subject_contains: string | null;
  has_attachments: boolean | null;
  action_move_to_folder: string | null;
  action_mark_read: boolean | null;
  action_star: boolean | null;
  action_trash: boolean | null;
  action_archive: boolean | null;
  created_at: string;
}

export interface LicenseInfo {
  user_email: string;
  plan: "free" | "team";
  license_key: string;
  valid_until: string;
  features: string[];
  last_verified: string;
  device_id: string;
  logged_in: boolean;
  /** True when the user is still known locally but the auth token was rejected by
   * the server (e.g. after a PocketBase update). The UI prompts a re-login. */
  session_expired?: boolean;
  /** The system clock is behind the last time the app saw. */
  clock_warning?: boolean;
}

export interface TeamMember {
  /** "owner" for the owner row, otherwise the team_members record id. */
  id: string;
  /** Empty while an invitation is still pending. */
  user_id: string;
  email: string;
  name: string;
  role: "owner" | "admin" | "member";
  status: "active" | "invited";
  online: boolean;
  last_seen: string;
}

export interface TeamInfo {
  id: string;
  name: string;
  is_owner: boolean;
  /** The signed-in user's PocketBase id. */
  me: string;
  seats_used: number;
  seats_total: number;
}

export interface TeamSnapshot {
  team: TeamInfo;
  members: TeamMember[];
}

export interface Assignment {
  id: string;
  message_id: string;
  account_email: string;
  subject: string;
  assigned_by: string;
  assigned_to: string;
  status: "open" | "done";
  note: string;
  created: string;
  updated: string;
}

export interface ScheduledMail {
  id: string;
  account_id: string;
  subject: string;
  to_addresses: string;
  scheduled_at: string;
  created_at: string;
}

export interface EmailTemplate {
  id: string;
  name: string;
  subject: string;
  body_html: string;
  body_text: string;
  created_at: string;
  updated_at: string;
}

export interface AiSearchResultEvent {
  request_id: string;
  attachments: AttachmentWithContext[];
  parsed_query: string;
  error: string | null;
}

export interface AttachmentWithContext {
  id: string;
  mail_id: string;
  filename: string;
  mime_type: string | null;
  size_bytes: number | null;
  local_path: string | null;
  mail_subject: string;
  mail_from_name: string;
  mail_from_email: string;
  mail_date: string;
  mail_folder_id: string;
  folder_name: string;
  account_id: string;
}

export interface BulkSaveResult {
  saved: number;
  failed: number;
  dest_path: string;
}

export interface CreateRuleRequest {
  account_id: string;
  name: string;
  enabled: boolean;
  priority: number;
  from_contains: string | null;
  to_contains: string | null;
  subject_contains: string | null;
  has_attachments: boolean | null;
  action_move_to_folder: string | null;
  action_mark_read: boolean | null;
  action_star: boolean | null;
  action_trash: boolean | null;
  action_archive: boolean | null;
}

export interface AppConfig {
  oauthSignupGoogle: boolean;
  oauthSignupMicrosoft: boolean;
}

export type TaskStatus = "open" | "in_progress" | "done";
export type TaskPriority = "low" | "normal" | "high";
export const TASK_STATUSES: readonly TaskStatus[] = ["open", "in_progress", "done"];

export interface Task {
  id: string;
  title: string;
  description_html: string;
  status: TaskStatus;
  priority: TaskPriority;
  due_at: string | null;
  sort_order: number;
  reminder_sent: boolean;
  created_at: string;
  updated_at: string;
  completed_at: string | null;
  checklist_done: number;
  checklist_total: number;
  link_count: number;
  attachment_count: number;
}

export interface ChecklistItem {
  id: string;
  task_id: string;
  text: string;
  done: boolean;
  sort_order: number;
}

export interface TaskMailLink {
  task_id: string;
  mail_id: string;
  account_id: string;
  subject: string;
  from_name: string;
  from_email: string;
  mail_date: string | null;
  created_at: string;
}

export interface TaskAttachment {
  id: string;
  task_id: string;
  filename: string;
  mime_type: string;
  size_bytes: number;
  local_path: string;
  created_at: string;
}

export interface TaskDetail {
  task: Task;
  checklist: ChecklistItem[];
  links: TaskMailLink[];
  attachments: TaskAttachment[];
}

// Mirrors the Rust struct field-by-field (snake_case): these travel as the `input`/`patch`
// object payload, not top-level invoke args, so Tauri's camelCase arg-renaming never touches them.
export interface CreateTaskInput {
  title: string;
  description_html?: string;
  status?: TaskStatus;
  priority?: TaskPriority;
  due_at?: string;
}

export interface UpdateTaskPatch {
  title?: string;
  description_html?: string;
  status?: TaskStatus;
  priority?: TaskPriority;
  due_at?: string;
  clear_due_at?: boolean;
}

export type SieveSupport =
  | { status: "supported" }
  | { status: "unsupported"; reason: string }
  | { status: "unreachable" };

export type VacationSource = "prudii" | "foreign" | "none" | "locked";

export interface VacationSettings {
  enabled: boolean;
  from: string | null;
  until: string | null;
  subject: string | null;
  text: string;
}

export interface VacationState extends VacationSettings {
  source: VacationSource;
  had_addresses: boolean;
}

export interface ExportOptions {
  folderIds: string[];
  html: boolean;
  eml: boolean;
  includeAttachments: boolean;
}

export interface ExportLabels {
  lang: string;
  title: string;
  searchPlaceholder: string;
  back: string;
  to: string;
  cc: string;
  noSubject: string;
  attachments: string;
  externalImagesNote: string;
  localCopyNote: string;
  localCopyTitle: string;
  failedTitle: string;
  incompleteNote: string;
  accountsOne: string;
  accountsFew: string;
  accountsMany: string;
  accountsOther: string;
  mailsOne: string;
  mailsFew: string;
  mailsMany: string;
  mailsOther: string;
  emptyFolder: string;
  noResults: string;
  showMore: string;
  folderNames: Record<string, string>;
}

export interface ExportProgress {
  processed: number;
  total: number;
  localCopy: number;
  failed: number;
}

export interface ExportSummary {
  path: string;
  exported: number;
  localCopy: number;
  failed: number;
  cancelled: boolean;
}
