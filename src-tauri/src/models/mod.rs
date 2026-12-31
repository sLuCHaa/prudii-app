use serde::{Deserialize, Serialize};

pub const DEFAULT_INCOMING_PROTOCOL: &str = "imap";
pub const DEFAULT_INCOMING_SECURITY: &str = "ssl";
pub const DEFAULT_POP3_DELETE_MODE: &str = "after_days";
pub const DEFAULT_POP3_DELETE_WITH_LOCAL: bool = false;
pub const DEFAULT_POP3_DELETE_AFTER_DAYS: i64 = 14;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Account {
    pub id: String,
    pub email: String,
    pub display_name: String,
    pub provider: String,
    pub color: String,
    pub imap_host: String,
    pub imap_port: i32,
    pub smtp_host: String,
    pub smtp_port: i32,
    pub smtp_security: String, // "ssl" or "starttls"
    pub auth_type: String,
    pub signature_id: Option<String>,
    /// Content of the assigned signature, empty when the account has none.
    pub signature_html: String,
    pub signature_text: String,
    pub signature_on_compose: bool,
    pub signature_on_reply: bool,
    pub sync_interval_minutes: i32,
    pub load_external_images: String,
    pub created_at: String,
    pub updated_at: String,
    pub incoming_protocol: String, // "imap" or "pop3"
    pub incoming_security: String, // "ssl" or "starttls", read for POP3 only
    pub pop3_delete_mode: String,  // "keep", "after_fetch" or "after_days"
    pub pop3_delete_after_days: i64,
    pub pop3_delete_with_local: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Signature {
    pub id: String,
    pub name: String,
    pub html: String,
    pub text: String,
    pub created_at: String,
    pub updated_at: String,
}

#[derive(Clone, Serialize, Deserialize)]
pub struct CreateAccountRequest {
    pub email: String,
    pub display_name: String,
    pub provider: String,
    pub color: String,
    pub imap_host: String,
    pub imap_port: i32,
    pub smtp_host: String,
    pub smtp_port: i32,
    pub smtp_security: String, // "ssl" or "starttls"
    pub password: String,
    pub auth_type: String,
    #[serde(default)]
    pub incoming_protocol: Option<String>,
    #[serde(default)]
    pub incoming_security: Option<String>,
    #[serde(default)]
    pub pop3_delete_mode: Option<String>,
    #[serde(default)]
    pub pop3_delete_after_days: Option<i64>,
    #[serde(default)]
    pub pop3_delete_with_local: Option<bool>,
}

// Custom Debug impl to avoid logging passwords
impl std::fmt::Debug for CreateAccountRequest {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("CreateAccountRequest")
            .field("email", &self.email)
            .field("provider", &self.provider)
            .field("password", &"[REDACTED]")
            .finish()
    }
}

/// Incoming-server settings of an existing account; omitted fields stay as they are.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct UpdateAccountSettings {
    #[serde(default)]
    pub incoming_protocol: Option<String>,
    #[serde(default)]
    pub incoming_security: Option<String>,
    #[serde(default)]
    pub pop3_delete_mode: Option<String>,
    #[serde(default)]
    pub pop3_delete_after_days: Option<i64>,
    #[serde(default)]
    pub pop3_delete_with_local: Option<bool>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Folder {
    pub id: String,
    pub account_id: String,
    pub name: String,
    pub folder_type: String,
    pub path: String,
    pub unread_count: i32,
    pub total_count: i32,
    pub is_local: bool,
    pub color: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateFolderRequest {
    pub account_id: String,
    pub name: String,
    pub is_local: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct MailAddress {
    pub name: String,
    pub email: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct Mail {
    pub id: String,
    pub account_id: String,
    pub folder_id: String,
    pub message_id: String,
    pub uid: Option<u32>,
    pub subject: String,
    pub from: MailAddress,
    pub to: Vec<MailAddress>,
    pub cc: Vec<MailAddress>,
    pub bcc: Vec<MailAddress>,
    pub date: String,
    pub snippet: String,
    pub body_text: String,
    pub body_html: String,
    pub is_read: bool,
    pub is_starred: bool,
    pub is_flagged: bool,
    pub is_replied: bool,
    pub is_forwarded: bool,
    pub has_attachments: bool,
    pub thread_id: Option<String>,
    pub in_reply_to: Option<String>,
    pub references: String,
    pub size_bytes: Option<i64>,
    pub flags: Vec<String>,
    pub list_unsubscribe: Option<String>,
    pub reply_to: Vec<MailAddress>,
    pub is_pinned: bool,
    pub snoozed_until: Option<String>,
    #[serde(default)]
    pub category: Option<String>,
    #[serde(default)]
    pub high_priority: bool,
    #[serde(default)]
    pub scam_level: Option<String>,
}

fn default_true() -> bool {
    true
}

fn default_seasons_mode() -> String {
    "auto".to_string()
}

fn default_seasons_intensity() -> String {
    "normal".to_string()
}

pub const MAIL_TEXT_SIZES: [u32; 4] = [100, 115, 130, 150];

pub fn default_mail_text_size() -> u32 {
    100
}

pub fn normalize_mail_text_size(value: u32) -> u32 {
    if MAIL_TEXT_SIZES.contains(&value) {
        value
    } else {
        default_mail_text_size()
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AppSettings {
    pub launch_on_startup: bool,
    pub show_in_tray: bool,
    pub use_24h_clock: Option<bool>,
    pub show_all_unread_counts: bool,
    #[serde(default = "default_true")]
    pub show_cleanup_counts: bool,
    #[serde(default)]
    pub show_starred_count: bool,
    pub notifications_enabled: bool,
    pub notification_sound: bool,
    pub language: String,
    pub density: String,
    pub accent_color: String,
    pub ai_enabled: bool,
    pub ollama_url: String,
    pub ai_model: String,
    pub undo_send_delay: u32,
    pub theme_mode: String,
    pub transparent_sidebar: bool,
    pub strip_tracking_params: bool,
    pub use_system_font: bool,
    pub compose_font: String,
    pub compose_font_size: u32,
    pub mail_sort: String,
    pub thread_view: String,
    #[serde(default = "default_true")]
    pub sorting_enabled: bool,
    #[serde(default)]
    pub hidden_categories: Vec<String>,
    #[serde(default)]
    pub hide_starred_in_inbox: bool,
    #[serde(default)]
    pub compose_docked: bool,
    #[serde(default = "default_mail_text_size")]
    pub mail_text_size: u32,
    #[serde(default)]
    pub seasons_enabled: bool,
    #[serde(default = "default_seasons_mode")]
    pub seasons_mode: String,
    #[serde(default = "default_seasons_intensity")]
    pub seasons_intensity: String,
    #[serde(default = "default_true")]
    pub seasons_pointer: bool,
    #[serde(default = "default_true")]
    pub seasons_sidebar_object: bool,
    #[serde(default = "default_true")]
    pub seasons_send_plane: bool,
    #[serde(default = "default_true")]
    pub seasons_empty_scene: bool,
    #[serde(default = "default_true")]
    pub seasons_occasions: bool,
    #[serde(default = "default_true")]
    pub seasons_folder_hats: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SyncStats {
    pub new_mails: u32,
    pub folder_name: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Attachment {
    pub id: String,
    pub mail_id: String,
    pub filename: String,
    pub mime_type: Option<String>,
    pub size_bytes: Option<i64>,
    pub content_id: Option<String>,
    pub is_inline: bool,
    /// The sender's own Content-Disposition, kept apart from `is_inline` so the
    /// reading pane can tell a declaration from an inference.
    pub declared_inline: bool,
    pub local_path: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SyncProgress {
    pub account_id: String,
    pub status: String, // "connecting", "syncing_folders", "syncing_mails", "folder_error", "prefetching", "done", "error"
    pub folder_name: Option<String>,
    pub folder_index: u32,
    pub folder_count: u32,
    /// Progress inside the current folder; 0/0 while its size is unknown.
    pub folder_done: u32,
    pub folder_total: u32,
    pub new_mails: u32,
    pub message: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SendAttachment {
    pub name: String,
    pub mime_type: String,
    pub data: String, // base64
    /// Byte length the sender expects after decoding. Checked before the mail goes
    /// out so a truncated or corrupted payload fails loudly instead of being sent.
    /// Optional for drafts persisted by older builds, which did not record it.
    #[serde(default)]
    pub size: Option<u64>,
    /// Set for images referenced as `cid:` from the HTML body (quoted signature
    /// logos etc.); they go out as inline parts, not listed attachments.
    #[serde(default)]
    pub content_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SendMailRequest {
    pub account_id: String,
    pub to: Vec<String>,
    pub cc: Vec<String>,
    pub bcc: Vec<String>,
    pub subject: String,
    pub body_text: String,
    pub body_html: Option<String>,
    pub in_reply_to: Option<String>,
    pub references: Option<String>,
    pub attachments: Option<Vec<SendAttachment>>,
    #[serde(default)]
    pub high_priority: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Contact {
    pub email: String,
    pub name: String,
    pub frequency: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ContactDomain {
    pub domain: String,
    pub frequency: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SearchResult {
    pub mail_id: String,
    pub subject: String,
    pub snippet: String,
    pub from_name: String,
    pub from_email: String,
    pub date: String,
    pub folder_id: String,
    pub folder_name: String,
    pub is_read: bool,
    pub has_attachments: bool,
    pub rank: f64,
}

#[derive(Clone, Serialize, Deserialize)]
pub struct BackupOptions {
    pub include_settings: bool,
    pub include_accounts: bool,
    pub include_folders: bool,
    pub include_mails: bool,
    pub include_attachments: bool,
    // Missing from older frontend calls deserializes to false, preserving prior backup behavior.
    #[serde(default)]
    pub include_tasks: bool,
    #[serde(default)]
    pub include_calendar: bool,
    #[serde(default)]
    pub include_credentials: bool,
    #[serde(default)]
    pub passphrase: Option<String>,
}

// Hand-written so a future `{:?}` on the options can never print the passphrase.
impl std::fmt::Debug for BackupOptions {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("BackupOptions")
            .field("include_settings", &self.include_settings)
            .field("include_accounts", &self.include_accounts)
            .field("include_folders", &self.include_folders)
            .field("include_mails", &self.include_mails)
            .field("include_attachments", &self.include_attachments)
            .field("include_tasks", &self.include_tasks)
            .field("include_calendar", &self.include_calendar)
            .field("include_credentials", &self.include_credentials)
            .field("passphrase", &self.passphrase.as_ref().map(|_| "<redacted>"))
            .finish()
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupProgress {
    pub status: String, // "preparing"|"exporting_*"|"restoring_*"|"done"|"error"
    pub message: String,
    pub current_step: u32,
    pub total_steps: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupManifest {
    pub version: u32,
    pub schema_version: u32,
    pub created_at: String,
    pub includes: BackupIncludes,
    pub stats: BackupStats,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupIncludes {
    pub app_settings: bool,
    pub accounts: bool,
    pub folders: bool,
    pub mails: bool,
    pub attachments: bool,
    #[serde(default)]
    pub tasks: bool,
    #[serde(default)]
    pub calendar: bool,
    #[serde(default)]
    pub credentials: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BackupStats {
    pub account_count: u64,
    pub folder_count: u64,
    pub mail_count: u64,
    pub attachment_count: u64,
    #[serde(default)]
    pub task_count: u64,
    #[serde(default)]
    pub event_count: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RestorePreview {
    pub file_path: String,
    pub manifest: BackupManifest,
    pub existing_account_emails: Vec<String>,
    pub has_credentials: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MailRule {
    pub id: String,
    pub account_id: String,
    pub name: String,
    pub enabled: bool,
    pub priority: i32,
    pub from_contains: Option<String>,
    pub to_contains: Option<String>,
    pub subject_contains: Option<String>,
    pub has_attachments: Option<bool>,
    pub action_move_to_folder: Option<String>,
    pub action_mark_read: Option<bool>,
    pub action_star: Option<bool>,
    pub action_trash: Option<bool>,
    pub action_archive: Option<bool>,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EmailTemplate {
    pub id: String,
    pub name: String,
    pub subject: String,
    pub body_html: String,
    pub body_text: String,
    pub created_at: String,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateRuleRequest {
    pub account_id: String,
    pub name: String,
    pub enabled: bool,
    pub priority: i32,
    pub from_contains: Option<String>,
    pub to_contains: Option<String>,
    pub subject_contains: Option<String>,
    pub has_attachments: Option<bool>,
    pub action_move_to_folder: Option<String>,
    pub action_mark_read: Option<bool>,
    pub action_star: Option<bool>,
    pub action_trash: Option<bool>,
    pub action_archive: Option<bool>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AttachmentWithContext {
    pub id: String,
    pub mail_id: String,
    pub filename: String,
    pub mime_type: Option<String>,
    pub size_bytes: Option<i64>,
    pub local_path: Option<String>,
    pub mail_subject: String,
    pub mail_from_name: String,
    pub mail_from_email: String,
    pub mail_date: String,
    pub mail_folder_id: String,
    pub folder_name: String,
    pub account_id: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BulkSaveResult {
    pub saved: u32,
    pub failed: u32,
    pub dest_path: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Task {
    pub id: String,
    pub title: String,
    pub description_html: String,
    pub status: String,
    pub priority: String,
    pub due_at: Option<String>,
    pub sort_order: f64,
    pub reminder_sent: bool,
    pub created_at: String,
    pub updated_at: String,
    pub completed_at: Option<String>,
    pub checklist_done: i64,
    pub checklist_total: i64,
    pub link_count: i64,
    pub attachment_count: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChecklistItem {
    pub id: String,
    pub task_id: String,
    pub text: String,
    pub done: bool,
    pub sort_order: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TaskMailLink {
    pub task_id: String,
    pub mail_id: String,
    pub account_id: String,
    pub subject: String,
    pub from_name: String,
    pub from_email: String,
    pub mail_date: Option<String>,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TaskAttachment {
    pub id: String,
    pub task_id: String,
    pub filename: String,
    pub mime_type: String,
    pub size_bytes: i64,
    pub local_path: String,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TaskDetail {
    pub task: Task,
    pub checklist: Vec<ChecklistItem>,
    pub links: Vec<TaskMailLink>,
    pub attachments: Vec<TaskAttachment>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateTaskInput {
    pub title: String,
    pub description_html: Option<String>,
    pub status: Option<String>,
    pub priority: Option<String>,
    pub due_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct UpdateTaskPatch {
    pub title: Option<String>,
    pub description_html: Option<String>,
    pub status: Option<String>,
    pub priority: Option<String>,
    pub due_at: Option<String>,
    pub clear_due_at: Option<bool>,
}

#[cfg(test)]
mod mail_text_size_tests {
    use super::*;

    #[test]
    fn valid_sizes_are_kept() {
        for size in MAIL_TEXT_SIZES {
            assert_eq!(normalize_mail_text_size(size), size);
        }
    }

    #[test]
    fn invalid_sizes_fall_back_to_default() {
        for size in [0, 99, 120, 200, u32::MAX] {
            assert_eq!(normalize_mail_text_size(size), 100);
        }
    }

    #[test]
    fn settings_without_the_value_still_load() {
        let json = r#"{"launch_on_startup":false,"show_in_tray":true,"use_24h_clock":null,"show_all_unread_counts":false,
            "notifications_enabled":true,"notification_sound":true,"language":"en","density":"comfortable",
            "accent_color":"terracotta","ai_enabled":false,"ollama_url":"http://localhost:11434","ai_model":"",
            "undo_send_delay":5,"theme_mode":"system","transparent_sidebar":true,"strip_tracking_params":true,
            "use_system_font":false,"compose_font":"prudii","compose_font_size":11,"mail_sort":"date_desc","thread_view":"classic"}"#;
        let settings: AppSettings = serde_json::from_str(json).unwrap();
        assert_eq!(settings.mail_text_size, 100);
        assert!(!settings.seasons_enabled);
        assert_eq!(settings.seasons_mode, "auto");
        assert_eq!(settings.seasons_intensity, "normal");
        assert!(settings.seasons_pointer);
        assert!(settings.seasons_sidebar_object);
        assert!(settings.seasons_send_plane);
        assert!(settings.seasons_empty_scene);
        assert!(settings.seasons_occasions);
        assert!(settings.seasons_folder_hats);
    }
}
