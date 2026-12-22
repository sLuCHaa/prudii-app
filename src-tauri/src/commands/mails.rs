use crate::credentials;
use crate::db::Database;
use crate::gmail;
use crate::imap;
use crate::outlook;
use crate::models::{Attachment, AttachmentWithContext, BulkSaveResult, Contact, Mail, MailAddress};
use super::sync::sanitize_fts_query;
use crate::pool::ImapPool;
use base64::Engine;
use std::collections::{HashMap, HashSet};
use std::sync::Mutex;
use tauri::{Manager, State};

/// Collapses copies of the same message that carry different Message-IDs
/// (e.g. a client-generated id next to the server-assigned one, or a
/// headers-only row: mails are inserted header-first with an empty body
/// and the body is written in afterwards, so a stray duplicate row can be
/// stuck with no body forever).
///
/// Mails are grouped by sender + date + subject (case-insensitive). Within a
/// group, a copy with an empty body (both body_html and body_text empty)
/// always collapses into a copy that has a body, and two copies with the
/// same non-empty body collapse into one; two copies with different
/// non-empty bodies are kept as distinct messages â€” a group can end up with
/// several surviving slots once bodies genuinely differ. Input is ordered by
/// date ASC; an incoming copy is checked against every existing slot in its
/// group (not just the most recent one), and collapses into the first slot
/// it matches, except that an empty-bodied slot is replaced in place by a
/// later, fuller copy.
///
/// Mails with empty/placeholder subject or empty from-email are skipped by
/// the grouping entirely â€” these are likely incomplete (e.g. Outlook delta
/// sync returned only IDs) and would falsely collapse multiple distinct
/// mails that happen to share the same blank key.
fn dedupe_thread_copies(mails: Vec<Mail>) -> Vec<Mail> {
    fn is_empty_body(m: &Mail) -> bool {
        m.body_html.trim().is_empty() && m.body_text.trim().is_empty()
    }
    fn has_incomplete_metadata(m: &Mail) -> bool {
        m.subject.is_empty() || m.subject == "(No Subject)" || m.from.email.is_empty()
    }

    let mut result: Vec<Mail> = Vec::new();
    let mut slots_by_key: HashMap<(String, String, String), Vec<usize>> = HashMap::new();

    for m in mails {
        if has_incomplete_metadata(&m) {
            result.push(m);
            continue;
        }

        let key = (m.from.email.to_lowercase(), m.date.clone(), m.subject.to_lowercase());
        let m_empty = is_empty_body(&m);

        let matched_slot = slots_by_key.get(&key).and_then(|slots| {
            slots.iter().copied().find(|&i| {
                let existing_empty = is_empty_body(&result[i]);
                let bodies_equal = result[i].body_html == m.body_html && result[i].body_text == m.body_text;
                existing_empty || m_empty || bodies_equal
            })
        });

        match matched_slot {
            Some(i) => {
                if is_empty_body(&result[i]) && !m_empty {
                    result[i] = m;
                }
            }
            None => {
                let idx = result.len();
                slots_by_key.entry(key).or_default().push(idx);
                result.push(m);
            }
        }
    }

    result
}

/// Deduplicate mails in two passes:
/// 1. By message_id (same account/folder duplicates), never for POP3 rows
/// 2. By subject+date+from (cross-account duplicates, e.g. same email in Gmail + IMAP)
pub(crate) fn dedup_mails(mails: Vec<Mail>, pop3_accounts: &HashSet<String>) -> Vec<Mail> {
    let original_count = mails.len();

    // Pass 1: dedup by message_id (within same sync source). Bracket-normalized:
    // the same message can be stored as "<x>" by one sync path and "x" by another.
    let mut seen_ids = HashSet::new();
    let pass1: Vec<Mail> = mails.into_iter().filter(|m| {
        // POP3 twins are separate local mails; folding them would hide stored rows.
        let key = if m.message_id.is_empty() || pop3_accounts.contains(&m.account_id) {
            m.id.clone()
        } else {
            m.message_id.trim_matches(|c| c == '<' || c == '>').to_string()
        };
        seen_ids.insert(key)
    }).collect();

    // Pass 2: dedup by subject+date+from_email (cross-account)
    // Skip dedup for mails with empty/placeholder subject OR empty from â€” these are
    // likely incomplete (e.g. Outlook delta sync returned only IDs) and would falsely
    // collapse multiple distinct mails into one.
    // Copies inside one account are kept on purpose. A server can genuinely hold
    // the same mail twice (Gmail Sent folders from the SMTP-plus-IMAP-append era
    // do); collapsing those hid the twin, so deleting the visible one revealed
    // the other and the delete looked like it had not worked. Only the same
    // mail seen through two accounts is folded.
    let mut first_account_for: HashMap<String, String> = HashMap::new();
    let result: Vec<Mail> = pass1.into_iter().filter(|m| {
        if m.subject.is_empty() || m.subject == "(No Subject)" || m.from.email.is_empty() {
            return true; // never dedup mails with missing/incomplete metadata
        }
        let content_key = format!("{}|{}|{}", m.subject.to_lowercase().trim(), m.date, m.from.email.to_lowercase());
        match first_account_for.get(&content_key) {
            Some(owner) => owner == &m.account_id,
            None => {
                first_account_for.insert(content_key, m.account_id.clone());
                true
            }
        }
    }).collect();

    if result.len() < original_count {
        log::info!("dedup_mails: {} â†’ {} ({} removed)", original_count, result.len(), original_count - result.len());
    }
    result
}

pub(crate) fn pop3_account_ids(conn: &rusqlite::Connection) -> Result<HashSet<String>, String> {
    conn.prepare("SELECT id FROM accounts WHERE incoming_protocol = 'pop3'")
        .and_then(|mut stmt| stmt.query_map([], |row| row.get(0))?.collect())
        .map_err(|e| e.to_string())
}

/// API type for an account â€” determines which backend to use.
pub(crate) enum ApiType {
    Gmail,
    Outlook,
    Imap,
    Pop3,
}

pub(crate) const POP3_NOT_SUPPORTED: &str = "POP3: not supported yet";

/// WHERE clause of the starred view. Spam and trash stay out, as in Gmail's
/// Starred and Outlook's Flagged views: a flag set before the junk filter moved
/// the mail is no reason to surface it there.
fn starred_where(account_scoped: bool, extra: &str) -> String {
    let scope = if account_scoped { " AND account_id = ?1" } else { "" };
    format!(
        " WHERE is_starred = 1{} AND folder_id NOT IN (SELECT id FROM folders WHERE folder_type IN ('spam', 'trash')){}",
        scope, extra
    )
}

/// Counted through the view's own dedup: a plain COUNT(*) would count a mail
/// once per folder copy and disagree with the list.
fn count_starred(conn: &rusqlite::Connection) -> Result<u32, String> {
    let sql = format!("SELECT {} FROM mails{}", mail_columns("", false), starred_where(false, ""));
    let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
    let mails = stmt
        .query_map([], map_mail_row)
        .map_err(|e| e.to_string())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| e.to_string())?;
    Ok(dedup_mails(mails, &pop3_account_ids(conn)?).len() as u32)
}

#[tauri::command(async)]
pub fn count_starred_mails(db: State<'_, Database>) -> Result<u32, String> {
    super::catch_panic(|| count_starred(&db.read_db()))
}

/// Delete a pending operation from a background task using an ad-hoc DB connection.
/// Used by spawned tasks that don't have access to the main Database state.
fn delete_pending_op_bg(db_path: &std::path::Path, mail_id: &str, op_type: &str) {
    if let Ok(conn) = rusqlite::Connection::open(db_path) {
        let _ = conn.execute_batch("PRAGMA secure_delete=FAST; PRAGMA busy_timeout=5000;");
        let _ = conn.execute(
            "DELETE FROM pending_ops WHERE mail_id = ?1 AND op_type = ?2",
            rusqlite::params![mail_id, op_type],
        );
    }
}

/// Persist a message's new Graph ID after a server-side move.
/// Outlook Graph message IDs are mutable â€” every folder move assigns a new one,
/// so the stored ID must be refreshed or later body fetches / mail ops 404.
fn update_mail_message_id_bg(db_path: &std::path::Path, mail_id: &str, new_graph_id: &str) {
    if let Ok(conn) = rusqlite::Connection::open(db_path) {
        let _ = conn.execute_batch("PRAGMA secure_delete=FAST; PRAGMA busy_timeout=5000;");
        let _ = conn.execute(
            "UPDATE mails SET message_id = ?1 WHERE id = ?2",
            rusqlite::params![new_graph_id, mail_id],
        );
    }
}

/// internetMessageId of a mail (stored in the "references" column for API accounts),
/// JSON-escaped for embedding in a pending-op payload. Lets the pending-op processor
/// re-resolve a stale Outlook Graph ID even after the local mail row was replaced by
/// a sync. Empty string when unknown.
fn get_internet_id_escaped(db: &Database, mail_id: &str) -> String {
    let conn = db.lock_db();
    conn.query_row(
        "SELECT COALESCE(\"references\", '') FROM mails WHERE id = ?1",
        rusqlite::params![mail_id],
        |row| row.get::<_, String>(0),
    ).unwrap_or_default().replace('\\', "\\\\").replace('"', "\\\"")
}

/// Returns (ApiType, provider, auth_type).
pub(crate) fn get_api_type(db: &Database, account_id: &str) -> (ApiType, String, String) {
    let conn = db.lock_db();
    let result: Result<(String, String, String), _> = conn.query_row(
        "SELECT provider, auth_type, incoming_protocol FROM accounts WHERE id = ?1",
        rusqlite::params![account_id],
        |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
    );
    match result {
        Ok((provider, auth_type, incoming_protocol)) => (api_type_of(&provider, &auth_type, &incoming_protocol), provider, auth_type),
        Err(_) => (ApiType::Imap, String::new(), String::new()),
    }
}

pub(crate) fn api_type_of(provider: &str, auth_type: &str, incoming_protocol: &str) -> ApiType {
    if incoming_protocol == "pop3" {
        return ApiType::Pop3;
    }
    match (provider, auth_type) {
        ("google", "oauth") => ApiType::Gmail,
        ("microsoft", "oauth") => ApiType::Outlook,
        _ => ApiType::Imap,
    }
}

pub(crate) fn is_pop3_account(conn: &rusqlite::Connection, account_id: &str) -> bool {
    conn.query_row(
        "SELECT incoming_protocol = 'pop3' FROM accounts WHERE id = ?1",
        rusqlite::params![account_id],
        |row| row.get(0),
    )
    .unwrap_or(false)
}

// By account, because a mail without a Message-ID never reaches the `ApiType` match.
pub(crate) fn mail_is_pop3(db: &Database, mail_id: &str) -> bool {
    let conn = db.lock_db();
    let account_id: Result<String, _> = conn.query_row(
        "SELECT account_id FROM mails WHERE id = ?1",
        rusqlite::params![mail_id],
        |row| row.get(0),
    );
    account_id.is_ok_and(|id| is_pop3_account(&conn, &id))
}

/// Get the API message ID (stored in mails.message_id) for a local mail.
/// Used for both Gmail and Outlook API accounts.
pub(crate) fn get_api_message_id(db: &Database, mail_id: &str) -> Option<(String, String)> {
    let conn = db.lock_db();
    conn.query_row(
        "SELECT message_id, account_id FROM mails WHERE id = ?1",
        rusqlite::params![mail_id],
        |row| Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?)),
    )
    .ok()
}

/// Prevents duplicate IMAP fetches for the same mail when frontend calls
/// fetch_mail_body from multiple components simultaneously.
static FETCHING_BODIES: std::sync::LazyLock<Mutex<HashSet<String>>> =
    std::sync::LazyLock::new(|| Mutex::new(HashSet::new()));

fn parse_addresses(json_str: &str) -> Vec<MailAddress> {
    serde_json::from_str(json_str).unwrap_or_default()
}

fn parse_flags(flags_str: &str) -> Vec<String> {
    if flags_str.is_empty() {
        Vec::new()
    } else {
        flags_str.split(',').map(|s| s.trim().to_string()).filter(|s| !s.is_empty()).collect()
    }
}

/// Build optional SQL filter clause for folder-level filtering (unread/starred/attachments).
/// `prefix` is e.g. "m." for joined queries or "" for standalone queries.
pub(crate) fn filter_clause(filter: &Option<String>, prefix: &str) -> String {
    match filter.as_deref() {
        Some("unread") => format!(" AND {}is_read = 0", prefix),
        Some("starred") => format!(" AND {}is_starred = 1", prefix),
        Some("attachments") => format!(" AND {}has_attachments = 1", prefix),
        Some("pinned") => format!(" AND {}is_pinned = 1", prefix),
        _ => String::new(),
    }
}

#[tauri::command(async)]
pub fn list_mails(db: State<'_, Database>, folder_id: String, limit: Option<u32>, offset: Option<u32>, folder_filter: Option<String>, sort: Option<String>) -> Result<Vec<Mail>, String> {
    super::catch_panic(|| {
        let conn = db.read_db();
        list_mails_inner(&conn, &folder_id, limit, offset, &folder_filter, sort.as_deref())
    })
}

pub(crate) fn mail_columns(prefix: &str, with_body: bool) -> String {
    let p = prefix;
    let body = if with_body {
        format!("{p}body_text, {p}body_html")
    } else {
        "'' as body_text, '' as body_html".to_string()
    };
    format!(
        "{p}id, {p}account_id, {p}folder_id, {p}message_id, {p}uid, {p}subject, {p}from_name, {p}from_email, {p}to_json, {p}cc_json, {p}bcc_json, {p}date, {p}snippet, {body}, {p}is_read, {p}is_starred, {p}is_flagged, {p}is_replied, {p}is_forwarded, {p}has_attachments, {p}thread_id, {p}in_reply_to, {p}size_bytes, COALESCE({p}flags, ''), COALESCE({p}list_unsubscribe, ''), COALESCE({p}is_pinned, 0), COALESCE({p}snoozed_until, ''), COALESCE({p}reply_to_json, '[]'), COALESCE({p}category, ''), COALESCE({p}\"references\", ''), COALESCE({p}high_priority, 0), COALESCE({p}scam_level, '')"
    )
}

pub(crate) fn map_mail_row(row: &rusqlite::Row) -> rusqlite::Result<Mail> {
    let to_json: String = row.get(8)?;
    let cc_json: String = row.get(9)?;
    let bcc_json: String = row.get(10)?;
    let flags_str: String = row.get(24)?;
    let unsub_str: String = row.get(25)?;
    let snoozed_str: String = row.get(27)?;
    let reply_to_json: String = row.get(28)?;
    let category: String = row.get(29)?;
    let scam_level: String = row.get(32)?;

    Ok(Mail {
        id: row.get(0)?,
        account_id: row.get(1)?,
        folder_id: row.get(2)?,
        message_id: row.get::<_, Option<String>>(3)?.unwrap_or_default(),
        uid: row.get(4)?,
        subject: row.get(5)?,
        from: MailAddress {
            name: row.get(6)?,
            email: row.get(7)?,
        },
        to: parse_addresses(&to_json),
        cc: parse_addresses(&cc_json),
        bcc: parse_addresses(&bcc_json),
        date: row.get(11)?,
        snippet: row.get(12)?,
        body_text: row.get(13)?,
        body_html: row.get(14)?,
        is_read: row.get::<_, i32>(15)? != 0,
        is_starred: row.get::<_, i32>(16)? != 0,
        is_flagged: row.get::<_, i32>(17)? != 0,
        is_replied: row.get::<_, i32>(18)? != 0,
        is_forwarded: row.get::<_, i32>(19)? != 0,
        has_attachments: row.get::<_, i32>(20)? != 0,
        thread_id: row.get(21)?,
        in_reply_to: row.get(22)?,
        references: row.get::<_, String>(30).unwrap_or_default(),
        size_bytes: row.get(23)?,
        flags: parse_flags(&flags_str),
        list_unsubscribe: if unsub_str.is_empty() { None } else { Some(unsub_str) },
        reply_to: parse_addresses(&reply_to_json),
        is_pinned: row.get::<_, i32>(26)? != 0,
        snoozed_until: if snoozed_str.is_empty() { None } else { Some(snoozed_str) },
        category: if category.is_empty() { None } else { Some(category) },
        high_priority: row.get::<_, i32>(31)? != 0,
        scam_level: Some(scam_level).filter(|l| !l.is_empty() && l != "none"),
    })
}

/// Command body, separated so integration tests can run it against a fixture DB.
pub fn list_mails_inner(conn: &rusqlite::Connection, folder_id: &str, limit: Option<u32>, offset: Option<u32>, folder_filter: &Option<String>, sort: Option<&str>) -> Result<Vec<Mail>, String> {
    let limit = limit.unwrap_or(500).min(2000);
    let offset = offset.unwrap_or(0);
    let is_inbox = conn
        .query_row("SELECT folder_type = 'inbox' FROM folders WHERE id = ?1", rusqlite::params![folder_id], |row| row.get::<_, bool>(0))
        .unwrap_or(false);
    let stars = if is_inbox { crate::inbox_view::star_clause(conn, folder_filter.as_deref(), "") } else { String::new() };
    let extra = format!("{}{}", filter_clause(folder_filter, ""), stars);
    let cols = mail_columns("", false);
    let sql = format!("SELECT {cols} FROM mails WHERE folder_id = ?1 AND (snoozed_until IS NULL OR snoozed_until = '' OR snoozed_until <= datetime('now')){} ORDER BY {} LIMIT ?2 OFFSET ?3", extra, crate::db::mail_sort::order_clause(sort, "mails.", true));
    let mut stmt = conn
        .prepare(&sql)
        .map_err(|e| e.to_string())?;

    let mails = stmt
        .query_map(rusqlite::params![folder_id, limit, offset], map_mail_row)
        .map_err(|e| e.to_string())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| e.to_string())?;

    Ok(dedup_mails(mails, &pop3_account_ids(conn)?))
}

#[tauri::command(async)]
pub fn list_all_inbox_mails(db: State<'_, Database>, limit: Option<u32>, offset: Option<u32>, folder_filter: Option<String>, sort: Option<String>) -> Result<Vec<Mail>, String> {
    super::catch_panic(|| {
    let limit = limit.unwrap_or(500).min(2000);
    let offset = offset.unwrap_or(0);
    let conn = db.read_db();
    let extra = format!("{}{}", filter_clause(&folder_filter, "m."), crate::inbox_view::star_clause(&conn, folder_filter.as_deref(), "m."));
    let cols = mail_columns("m.", false);
    let sql = format!("SELECT {cols}
             FROM mails m
             JOIN folders f ON m.folder_id = f.id
             WHERE f.folder_type = 'inbox' AND (m.snoozed_until IS NULL OR m.snoozed_until = '' OR m.snoozed_until <= datetime('now')){}
             ORDER BY {}
             LIMIT ?1 OFFSET ?2", extra, crate::db::mail_sort::order_clause(sort.as_deref(), "m.", true));
    let mut stmt = conn
        .prepare(&sql)
        .map_err(|e| e.to_string())?;

    let mails = stmt
        .query_map(rusqlite::params![limit, offset], map_mail_row)
        .map_err(|e| e.to_string())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| e.to_string())?;

    Ok(dedup_mails(mails, &pop3_account_ids(&conn)?))
    })
}

#[tauri::command(async)]
pub fn list_filtered_mails(
    db: State<'_, Database>,
    filter_type: String,
    account_id: Option<String>,
    limit: Option<u32>,
    offset: Option<u32>,
    folder_filter: Option<String>,
    sort: Option<String>,
) -> Result<Vec<Mail>, String> {
    super::catch_panic(|| {
    let limit = limit.unwrap_or(500).min(2000);
    let offset = offset.unwrap_or(0);
    let extra = filter_clause(&folder_filter, "");
    let order = crate::db::mail_sort::order_clause(sort.as_deref(), "mails.", false);
    let conn = db.read_db();

    let base_select = format!("SELECT {} FROM mails", mail_columns("", false));

    let row_mapper = map_mail_row;

    // All queries use parameterized placeholders â€” no string interpolation
    let mails = match (filter_type.as_str(), &account_id) {
        ("starred", Some(acc_id)) => {
            let sql = format!("{}{} ORDER BY {order} LIMIT ?2 OFFSET ?3", base_select, starred_where(true, &extra));
            let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
            let rows = stmt.query_map(rusqlite::params![acc_id, limit, offset], row_mapper)
                .map_err(|e| e.to_string())?
                .collect::<Result<Vec<_>, _>>()
                .map_err(|e| e.to_string())?;
            rows
        }
        ("starred", None) => {
            let sql = format!("{}{} ORDER BY {order} LIMIT ?1 OFFSET ?2", base_select, starred_where(false, &extra));
            let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
            let rows = stmt.query_map(rusqlite::params![limit, offset], row_mapper)
                .map_err(|e| e.to_string())?
                .collect::<Result<Vec<_>, _>>()
                .map_err(|e| e.to_string())?;
            rows
        }
        (flag, Some(acc_id)) => {
            let sql = format!("{} WHERE flags LIKE ?1 ESCAPE '\\' AND account_id = ?2{} ORDER BY {order} LIMIT ?3 OFFSET ?4", base_select, extra);
            let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
            // Escape LIKE wildcards in flag value
            let safe_flag = flag.replace('\\', "\\\\").replace('%', "\\%").replace('_', "\\_");
            let like_param = format!("%{}%", safe_flag);
            let rows = stmt.query_map(rusqlite::params![like_param, acc_id, limit, offset], row_mapper)
                .map_err(|e| e.to_string())?
                .collect::<Result<Vec<_>, _>>()
                .map_err(|e| e.to_string())?;
            rows
        }
        (flag, None) => {
            let sql = format!("{} WHERE flags LIKE ?1 ESCAPE '\\'{} ORDER BY {order} LIMIT ?2 OFFSET ?3", base_select, extra);
            let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
            let safe_flag = flag.replace('\\', "\\\\").replace('%', "\\%").replace('_', "\\_");
            let like_param = format!("%{}%", safe_flag);
            let rows = stmt.query_map(rusqlite::params![like_param, limit, offset], row_mapper)
                .map_err(|e| e.to_string())?
                .collect::<Result<Vec<_>, _>>()
                .map_err(|e| e.to_string())?;
            rows
        }
    };

    Ok(dedup_mails(mails, &pop3_account_ids(&conn)?))
    })
}

fn get_mail_inner(db: &Database, mail_id: &str) -> Result<Option<Mail>, String> {
    let conn = db.read_db();
    let result = conn
        .query_row(
            &format!("SELECT {} FROM mails WHERE id = ?1", mail_columns("", true)),
            rusqlite::params![mail_id],
            map_mail_row,
        );

    match result {
        Ok(mail) => Ok(Some(mail)),
        Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
        Err(e) => Err(e.to_string()),
    }
}

#[tauri::command(async)]
pub fn get_mail(db: State<'_, Database>, mail_id: String) -> Result<Option<Mail>, String> {
    super::catch_panic(|| {
        get_mail_inner(&db, &mail_id)
    })
}

#[tauri::command(async)]
pub fn list_attachments(
    db: State<'_, Database>,
    mail_id: String,
) -> Result<Vec<Attachment>, String> {
    super::catch_panic(|| {
    let conn = db.read_db();
    let mut stmt = conn
        .prepare(
            "SELECT id, mail_id, filename, mime_type, size_bytes, content_id, is_inline, local_path, declared_inline FROM attachments WHERE mail_id = ?1 ORDER BY filename ASC",
        )
        .map_err(|e| e.to_string())?;

    let attachments = stmt
        .query_map(rusqlite::params![mail_id], |row| {
            Ok(Attachment {
                id: row.get(0)?,
                mail_id: row.get(1)?,
                filename: row.get(2)?,
                mime_type: row.get(3)?,
                size_bytes: row.get(4)?,
                content_id: row.get(5)?,
                is_inline: row.get::<_, i32>(6)? != 0,
                local_path: row.get(7)?,
                declared_inline: row.get::<_, i32>(8)? != 0,
            })
        })
        .map_err(|e| e.to_string())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| e.to_string())?;

    Ok(attachments)
    })
}

/// Read an attachment file and return its content as a base64 data URL
/// for reliable in-webview preview (bypasses asset protocol scope issues).
#[tauri::command(async)]
pub fn get_attachment_preview(
    db: State<'_, Database>,
    attachment_id: String,
) -> Result<Option<String>, String> {
    let conn = db.lock_db();
    let (local_path, mime_type): (Option<String>, Option<String>) = conn
        .query_row(
            "SELECT local_path, mime_type FROM attachments WHERE id = ?1",
            rusqlite::params![attachment_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .map_err(|e| format!("Attachment not found: {}", e))?;

    let path = match local_path {
        Some(p) if !p.is_empty() => p,
        _ => return Ok(None),
    };

    let file_path = std::path::Path::new(&path);
    if !file_path.exists() {
        return Ok(None);
    }

    // Cap preview at 50 MB to avoid memory issues
    let metadata = std::fs::metadata(file_path).map_err(|e| e.to_string())?;
    if metadata.len() > 50 * 1024 * 1024 {
        return Ok(None);
    }

    let data = std::fs::read(file_path).map_err(|e| e.to_string())?;
    let mime = mime_type.unwrap_or_else(|| "application/octet-stream".to_string());
    let b64 = base64::engine::general_purpose::STANDARD.encode(&data);
    Ok(Some(format!("data:{};base64,{}", mime, b64)))
}

/// The payload of an attachment being carried into a new mail (reply, forward, or a
/// reopened draft).
///
/// Unlike `get_attachment_preview`, this never answers "nothing" â€” every failure is
/// an error naming the cause. A preview that quietly comes back empty just looks
/// blank; an attachment that quietly comes back empty gets sent as a mail with a
/// missing file, which is exactly what we are here to prevent.
#[derive(Debug, serde::Serialize)]
pub struct AttachmentPayload {
    pub name: String,
    pub mime_type: String,
    pub data: String, // base64, no data-URL prefix
    pub size: u64,
}

#[tauri::command(async)]
pub fn get_attachment_data(
    db: State<'_, Database>,
    attachment_id: String,
) -> Result<AttachmentPayload, String> {
    let (filename, local_path, mime_type): (String, Option<String>, Option<String>) = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT filename, local_path, mime_type FROM attachments WHERE id = ?1",
            rusqlite::params![attachment_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .map_err(|e| format!("Attachment not found: {}", e))?
    };

    let path = match local_path {
        Some(p) if !p.is_empty() => p,
        _ => return Err(format!("\"{}\" has not been downloaded yet.", filename)),
    };

    let file_path = std::path::Path::new(&path);
    if !file_path.exists() {
        return Err(format!("The file for \"{}\" is missing on disk.", filename));
    }

    let metadata = std::fs::metadata(file_path)
        .map_err(|e| format!("\"{}\" could not be read: {}", filename, e))?;
    if metadata.len() > 50 * 1024 * 1024 {
        return Err(format!("\"{}\" is larger than 50 MB.", filename));
    }

    let data = std::fs::read(file_path)
        .map_err(|e| format!("\"{}\" could not be read: {}", filename, e))?;

    Ok(AttachmentPayload {
        name: crate::smtp::attachment::repair_encoded_name(&filename),
        mime_type: mime_type.unwrap_or_else(|| "application/octet-stream".to_string()),
        size: data.len() as u64,
        data: base64::engine::general_purpose::STANDARD.encode(&data),
    })
}

/// Path traversal protection, shared by every command that hands a stored
/// attachment to the OS - do not re-implement this check.
fn resolve_attachment_path(db: &Database, attachment_id: &str) -> Result<std::path::PathBuf, String> {
    let path: String = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT local_path FROM attachments WHERE id = ?1",
            rusqlite::params![attachment_id],
            |row| row.get(0),
        )
        .map_err(|e| format!("Attachment not found: {}", e))?
    };

    let canonical_path = std::path::Path::new(&path)
        .canonicalize()
        .map_err(|e| format!("Invalid attachment path: {}", e))?;
    let data_dir = db.data_dir.canonicalize()
        .map_err(|e| format!("Cannot resolve data dir: {}", e))?;
    if !canonical_path.starts_with(&data_dir) {
        return Err("Attachment path is outside app data directory".into());
    }
    Ok(canonical_path)
}

/// Hands a resolved path to the OS's default handler. Shared by mail and
/// task attachments so both stay behind the same path-traversal check.
pub(crate) fn open_path_with_os(path: &std::path::Path) -> Result<(), String> {
    // Via the opener plugin (like reveal): a shell line would let `&`/`^` in a
    // filename be read as command syntax on Windows.
    tauri_plugin_opener::open_path(path, None::<&str>).map_err(|e| format!("Failed to open file: {}", e))
}

#[tauri::command(async)]
pub fn open_attachment(
    db: State<'_, Database>,
    attachment_id: String,
) -> Result<String, String> {
    let canonical_path = resolve_attachment_path(&db, &attachment_id)?;
    open_path_with_os(&canonical_path)?;
    Ok(canonical_path.to_string_lossy().into_owned())
}

/// A name the temp copy can carry on every OS: no path, nothing Windows rejects.
fn preview_file_name(name: &str) -> String {
    let last = name.rsplit(['/', '\\']).next().unwrap_or("");
    let cleaned: String = last
        .chars()
        .map(|c| if c.is_control() || matches!(c, '<' | '>' | ':' | '"' | '|' | '?' | '*') { '_' } else { c })
        .collect();
    let trimmed = cleaned.trim_end_matches(['.', ' ']).trim_start();
    if trimmed.is_empty() { "attachment".to_string() } else { trimmed.to_string() }
}

/// The default handler runs these instead of showing them.
const PROGRAM_EXTENSIONS: &[&str] = &[
    "exe", "com", "bat", "cmd", "msi", "msp", "scr", "pif", "cpl", "lnk", "url", "reg", "hta", "jar",
    "js", "jse", "vbs", "vbe", "wsf", "wsh", "ps1", "psm1", "msc", "appref-ms", "application", "gadget",
    "sh", "bash", "desktop", "appimage", "run", "command", "app", "pkg",
];

fn launches_program(name: &str) -> bool {
    name.rsplit_once('.')
        .is_some_and(|(_, ext)| PROGRAM_EXTENSIONS.iter().any(|p| ext.eq_ignore_ascii_case(p)))
}

/// Shows a compose attachment, whose bytes live only in the compose window, from a
/// temp copy: Quick Look on macOS, the default app elsewhere. Edits there never
/// reach the attachment. `false` when the file would run as a program.
#[tauri::command(async)]
pub fn open_compose_attachment(db: State<'_, Database>, name: String, data: String) -> Result<bool, String> {
    let file_name = preview_file_name(&name);
    if !cfg!(target_os = "macos") && launches_program(&file_name) {
        return Ok(false);
    }
    let bytes = base64::engine::general_purpose::STANDARD
        .decode(data.as_bytes())
        .map_err(|e| format!("Invalid attachment data: {}", e))?;
    // One folder per copy keeps the real file name, which the opening app shows.
    let dir = db.data_dir.join("temp_previews").join(uuid::Uuid::new_v4().to_string());
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let path = dir.join(&file_name);
    std::fs::write(&path, &bytes).map_err(|e| e.to_string())?;
    #[cfg(target_os = "macos")]
    {
        let mut child = std::process::Command::new("qlmanage")
            .arg("-p")
            .arg(&path)
            .spawn()
            .map_err(|e| e.to_string())?;
        std::thread::spawn(move || {
            let _ = child.wait();
        });
    }
    #[cfg(not(target_os = "macos"))]
    open_path_with_os(&path)?;
    Ok(true)
}

// Uses the `drag` crate directly (its Tauri plugin wrapper needs a
// webview-side IPC Channel) so the resolved path never reaches JS.
pub(crate) fn start_native_drag(window: &tauri::Window, path: std::path::PathBuf) -> Result<(), String> {
    let icon = drag::Image::Raw(include_bytes!("../../icons/128x128.png").to_vec());

    // DoDragDrop (Windows) / the Cocoa drag session need the UI thread;
    // async commands run off it, so hop over like the plugin's own command does.
    let (tx, rx) = std::sync::mpsc::channel();
    let drag_window = window.clone();
    window
        .run_on_main_thread(move || {
            let item = drag::DragItem::Files(vec![path]);
            // The GTK backend wants the gtk::ApplicationWindow, not the Tauri window.
            #[cfg(target_os = "linux")]
            let result = drag_window
                .gtk_window()
                .map_err(|e| e.to_string())
                .and_then(|gtk_window| {
                    drag::start_drag(&gtk_window, item, icon, |_result, _cursor_pos| {}, drag::Options::default())
                        .map_err(|e| e.to_string())
                });
            #[cfg(not(target_os = "linux"))]
            let result = drag::start_drag(&drag_window, item, icon, |_result, _cursor_pos| {}, drag::Options::default())
                .map_err(|e| e.to_string());
            let _ = tx.send(result);
        })
        .map_err(|e| e.to_string())?;
    rx.recv().map_err(|e| e.to_string())?
}

#[tauri::command]
pub async fn start_attachment_drag(
    window: tauri::Window,
    db: State<'_, Database>,
    attachment_id: String,
) -> Result<(), String> {
    let canonical_path = resolve_attachment_path(&db, &attachment_id)?;
    start_native_drag(&window, canonical_path)
}

#[tauri::command(async)]
pub fn quick_look_attachment(db: State<'_, Database>, attachment_id: String) -> Result<(), String> {
    #[cfg(target_os = "macos")]
    {
        let canonical_path = resolve_attachment_path(&db, &attachment_id)?;
        let mut child = std::process::Command::new("qlmanage")
            .arg("-p")
            .arg(&canonical_path)
            .spawn()
            .map_err(|e| e.to_string())?;
        // qlmanage outlives the command; reap it off-thread so no zombie remains.
        std::thread::spawn(move || {
            let _ = child.wait();
        });
        Ok(())
    }
    #[cfg(not(target_os = "macos"))]
    {
        let _ = (db, attachment_id);
        Err("Quick Look is only available on macOS".into())
    }
}

#[tauri::command(async)]
pub fn reveal_attachment(app: tauri::AppHandle, db: State<'_, Database>, attachment_id: String) -> Result<(), String> {
    use tauri_plugin_opener::OpenerExt;
    let path = resolve_attachment_path(&db, &attachment_id)?;
    app.opener().reveal_item_in_dir(&path).map_err(|e| e.to_string())
}

#[tauri::command]
pub async fn save_attachment(
    db: State<'_, Database>,
    attachment_id: String,
    app: tauri::AppHandle,
) -> Result<Option<String>, String> {
    use tauri_plugin_dialog::DialogExt;
    use std::sync::mpsc;

    let (filename, local_path): (String, String) = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT filename, local_path FROM attachments WHERE id = ?1",
            rusqlite::params![attachment_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .map_err(|e| format!("Attachment not found: {}", e))?
    };

    let (tx, rx) = mpsc::channel();
    let local_path_clone = local_path.clone();

    app.dialog()
        .file()
        .set_file_name(&filename)
        .save_file(move |file_path| {
            let result = match file_path {
                Some(path) => {
                    if let Some(dest_path) = path.as_path() {
                        match std::fs::copy(&local_path_clone, dest_path) {
                            Ok(_) => Ok(Some(dest_path.to_string_lossy().to_string())),
                            Err(e) => Err(format!("Failed to save file: {}", e)),
                        }
                    } else {
                        Err("Invalid file path".to_string())
                    }
                }
                None => Ok(None), // User cancelled
            };
            let _ = tx.send(result);
        });

    rx.recv()
        .map_err(|e| format!("Dialog error: {}", e))?
}

/// Mails flagged with attachments only count as loaded once their attachment records exist.
pub(crate) fn body_cache_usable(conn: &rusqlite::Connection, mail_id: &str) -> bool {
    let row: Option<(bool, bool)> = conn
        .query_row(
            "SELECT (body_html != '' OR body_text != ''), has_attachments != 0 FROM mails WHERE id = ?1",
            rusqlite::params![mail_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .ok();
    let Some((has_body, has_att_flag)) = row else { return false };
    if !has_body {
        return false;
    }
    if !has_att_flag {
        return true;
    }
    conn.query_row("SELECT COUNT(*) FROM attachments WHERE mail_id = ?1", rusqlite::params![mail_id], |row| row.get::<_, i64>(0))
        .map(|n| n > 0)
        .unwrap_or(false)
}

/// Loads a Gmail/Outlook mail's HTML for the tracker count into `mail_scan_bodies`; the mail itself
/// stays unloaded. Returns whether there is now something to scan.
pub(crate) async fn fetch_body_for_scan(db: &Database, mail_id: &str) -> Result<bool, String> {
    let ready = |db: &Database| {
        db.read_db()
            .query_row(
                "SELECT (m.body_html != '' OR m.body_text != '') OR EXISTS (SELECT 1 FROM mail_scan_bodies sb WHERE sb.mail_id = m.id)
                 FROM mails m WHERE m.id = ?1",
                rusqlite::params![mail_id],
                |row| row.get::<_, bool>(0),
            )
            .unwrap_or(false)
    };
    // A mail the user is opening right now arrives in full anyway.
    if ready(db) || FETCHING_BODIES.lock().unwrap_or_else(|e| e.into_inner()).contains(mail_id) {
        return Ok(true);
    }
    let (api_msg_id, account_id) = get_api_message_id(db, mail_id).ok_or("Mail not found")?;
    let (api_type, provider, auth_type) = get_api_type(db, &account_id);
    let credential = credentials::resolve_credential(&account_id, &auth_type, &provider)
        .await
        .map_err(|e| format!("Credentials: {}", e))?;
    match api_type {
        ApiType::Gmail => gmail::messages::fetch_message_body(&gmail::api::GmailClient::new(&credential), &api_msg_id, mail_id, db, false)
            .await
            .map_err(|e| format!("Gmail body fetch: {}", e))?,
        ApiType::Outlook => outlook::messages::fetch_message_body(&outlook::api::OutlookClient::new(&credential), &api_msg_id, mail_id, db, false)
            .await
            .map_err(|e| format!("Outlook body fetch: {}", e))?,
        ApiType::Imap => return Err("IMAP bodies come from the search backfill".to_string()),
        ApiType::Pop3 => return Err(POP3_NOT_SUPPORTED.into()),
    }
    Ok(ready(db))
}

/// Fetch a single mail's body from IMAP on demand.
/// Called when the user opens a mail whose body hasn't been downloaded yet.
#[tauri::command]
pub async fn fetch_mail_body(
    db: State<'_, Database>,
    pool: State<'_, ImapPool>,
    mail_id: String,
) -> Result<Mail, String> {
    let t_start = std::time::Instant::now();

    // Check if body is already cached in DB â€” skip fetch if so.
    // Also verify that mails flagged with attachments actually have attachment records;
    // if not, re-fetch to populate them (handles mails cached before attachment fixes).
    let can_use_cache = body_cache_usable(&db.read_db(), &mail_id);
    if can_use_cache {
        log::info!("fetch_mail_body: cache HIT for {} ({:?})", mail_id, t_start.elapsed());
        return get_mail_inner(&db, &mail_id)?
            .ok_or_else(|| "Mail not found".to_string());
    }

    // Dedup: if another task is already fetching this body, wait for it to finish
    // instead of making a duplicate IMAP connection + SELECT + FETCH.
    {
        let already_fetching = {
            let fetching = FETCHING_BODIES.lock().unwrap_or_else(|e| e.into_inner());
            fetching.contains(&mail_id)
        };
        if already_fetching {
            log::info!("fetch_mail_body: waiting for parallel fetch of {}", mail_id);
            // Poll the DB cache until the other task finishes (max ~30s)
            for _ in 0..60 {
                tokio::time::sleep(std::time::Duration::from_millis(500)).await;
                let done = {
                    let conn = db.lock_db();
                    conn.query_row(
                        "SELECT (body_html != '' OR body_text != '') FROM mails WHERE id = ?1",
                        rusqlite::params![mail_id],
                        |row| row.get::<_, bool>(0),
                    )
                    .unwrap_or(false)
                };
                if done {
                    log::info!("fetch_mail_body: parallel fetch completed for {} ({:?})", mail_id, t_start.elapsed());
                    return get_mail_inner(&db, &mail_id)?
                        .ok_or_else(|| "Mail not found".to_string());
                }
                // Check if the other task gave up
                let still_fetching = {
                    let fetching = FETCHING_BODIES.lock().unwrap_or_else(|e| e.into_inner());
                    fetching.contains(&mail_id)
                };
                if !still_fetching {
                    break; // Other task finished/failed, we'll proceed
                }
            }
            // Fallback: check cache one more time
            let has_body = {
                let conn = db.lock_db();
                conn.query_row(
                    "SELECT (body_html != '' OR body_text != '') FROM mails WHERE id = ?1",
                    rusqlite::params![mail_id],
                    |row| row.get::<_, bool>(0),
                )
                .unwrap_or(false)
            };
            if has_body {
                return get_mail_inner(&db, &mail_id)?
                    .ok_or_else(|| "Mail not found".to_string());
            }
            // Still no body â€” proceed with our own fetch
        }
    }

    {
        let mut fetching = FETCHING_BODIES.lock().unwrap_or_else(|e| e.into_inner());
        fetching.insert(mail_id.clone());
    }

    let api_info = get_api_message_id(&db, &mail_id);
    if let Some((ref api_msg_id, ref account_id)) = api_info {
        let (api_type, provider, auth_type) = get_api_type(&db, account_id);
        match api_type {
            ApiType::Gmail => {
                let result = async {
                    let credential = credentials::resolve_credential(account_id, &auth_type, &provider)
                        .await
                        .map_err(|e| format!("Credentials: {}", e))?;
                    let client = gmail::api::GmailClient::new(&credential);
                    gmail::messages::fetch_message_body(&client, api_msg_id, &mail_id, &db, true)
                        .await
                        .map_err(|e| format!("Gmail body fetch: {}", e))?;
                    log::info!("fetch_mail_body: Gmail API fetch took {:?} for {}", t_start.elapsed(), mail_id);
                    get_mail_inner(&db, &mail_id)?
                        .ok_or_else(|| "Mail not found after body fetch".to_string())
                }.await;

                let mut fetching = FETCHING_BODIES.lock().unwrap_or_else(|e| e.into_inner());
                fetching.remove(&mail_id);
                return result;
            }
            ApiType::Outlook => {
                let result = async {
                    let credential = credentials::resolve_credential(account_id, &auth_type, &provider)
                        .await
                        .map_err(|e| format!("Credentials: {}", e))?;
                    let client = outlook::api::OutlookClient::new(&credential);
                    outlook::messages::fetch_message_body(&client, api_msg_id, &mail_id, &db, true)
                        .await
                        .map_err(|e| format!("Outlook body fetch: {}", e))?;
                    log::info!("fetch_mail_body: Outlook API fetch took {:?} for {}", t_start.elapsed(), mail_id);
                    get_mail_inner(&db, &mail_id)?
                        .ok_or_else(|| "Mail not found after body fetch".to_string())
                }.await;

                let mut fetching = FETCHING_BODIES.lock().unwrap_or_else(|e| e.into_inner());
                fetching.remove(&mail_id);
                return result;
            }
            ApiType::Imap => {} // fall through to IMAP path below
            ApiType::Pop3 => {
                let result = pop3_load_body(&db, &mail_id).await;
                let mut fetching = FETCHING_BODIES.lock().unwrap_or_else(|e| e.into_inner());
                fetching.remove(&mail_id);
                return result;
            }
        }
    }

    let result = fetch_mail_body_inner(&db, &pool, &mail_id, t_start).await;

    {
        let mut fetching = FETCHING_BODIES.lock().unwrap_or_else(|e| e.into_inner());
        fetching.remove(&mail_id);
    }

    result
}

async fn pop3_load_body(db: &Database, mail_id: &str) -> Result<Mail, String> {
    let raw = match crate::pop3::store::read_source(&db.data_dir, mail_id) {
        Ok(raw) if !raw.is_empty() => raw,
        _ => return Err("The stored source of this mail is missing or empty.".into()),
    };
    imap::store_body_and_attachments(db, mail_id, &raw)
        .await
        .map_err(|e| format!("Failed to read mail body: {}", e))?;
    get_mail_inner(db, mail_id)?.ok_or_else(|| "Mail not found after body fetch".to_string())
}

async fn fetch_mail_body_inner(
    db: &State<'_, Database>,
    pool: &State<'_, ImapPool>,
    mail_id: &str,
    t_start: std::time::Instant,
) -> Result<Mail, String> {
    if mail_is_pop3(db, mail_id) {
        return pop3_load_body(db, mail_id).await;
    }
    let (account_id, folder_path, uid, size_bytes, message_id): (String, String, u32, Option<i64>, Option<String>) = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT m.account_id, f.path, m.uid, m.size_bytes, m.message_id FROM mails m JOIN folders f ON m.folder_id = f.id WHERE m.id = ?1",
            rusqlite::params![mail_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get::<_, u32>(2)?, row.get(3)?, row.get(4)?)),
        )
        .map_err(|e| format!("Mail not found: {}", e))?
    };

    // Reject oversized mails (100MB) to prevent OOM
    const MAX_BODY_SIZE: i64 = 100 * 1024 * 1024;
    if let Some(size) = size_bytes {
        if size > MAX_BODY_SIZE {
            return Err(format!("Mail is too large to download ({:.1} MB)", size as f64 / 1024.0 / 1024.0));
        }
    }

    let (imap_host, imap_port, email, auth_type, provider): (String, i32, String, String, String) = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT imap_host, imap_port, email, auth_type, provider FROM accounts WHERE id = ?1",
            rusqlite::params![account_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?)),
        )
        .map_err(|e| format!("Account not found: {}", e))?
    };

    let credential = credentials::resolve_credential(&account_id, &auth_type, &provider)
        .await
        .map_err(|e| format!("Failed to retrieve credentials: {}", e))?;

    let t_db = t_start.elapsed();

    // Get session from pool. Skip EXAMINE only if the session is *actually* already
    // selected on the target folder. We derive this from the session's own tracked
    // selected folder (ground truth) rather than a pool-side label, which could be a
    // stale guess (e.g. sync always labels the returned session "INBOX" even when the
    // connection is left selected on the last-synced folder). Trusting that guess made
    // UID FETCH hit the wrong folder and return a different mail's body.
    let (mut session, _pool_folder) = pool.get_session_with_folder(&account_id, &imap_host, imap_port as u16, &email, &credential, &auth_type)
        .await
        .map_err(|e| format!("IMAP connection failed: {}", e))?;

    let skip_examine = session.selected_folder() == Some(folder_path.as_str());

    let t_pool = t_start.elapsed();
    log::info!("fetch_mail_body: DB={:?}, pool={:?}, folder='{}' size={:?} skip_examine={}",
        t_db, t_pool - t_db, folder_path, size_bytes, skip_examine);

    let result = imap::fetch_mail_body(&mut session, &folder_path, uid, mail_id, message_id.as_deref(), db, skip_examine).await;

    let t_imap = t_start.elapsed();

    match &result {
        Ok(_) => pool.return_session_in_folder(&account_id, session, folder_path.clone()).await,
        Err(_) => { let _ = session.logout().await; pool.release(&account_id); }
    }

    log::info!("fetch_mail_body: IMAP={:?}, TOTAL={:?} for mail {}",
        t_imap - t_pool, t_start.elapsed(), mail_id);

    result.map_err(|e| format!("Failed to fetch mail body: {}", e))?;

    get_mail_inner(db, mail_id)?
        .ok_or_else(|| "Mail not found after body fetch".to_string())
}

/// Raw RFC822 source of one mail, fetched on demand and deliberately not stored.
///
/// A message's source runs several times the size of its parsed body once
/// attachments are counted, so keeping copies would roughly double the database
/// for something only ever wanted for the message currently on screen.
#[tauri::command]
pub async fn fetch_mail_source(
    db: State<'_, Database>,
    pool: State<'_, ImapPool>,
    mail_id: String,
) -> Result<String, String> {
    // The webview has to hold the whole thing as a string; past this size it is
    // no longer something a person can read anyway.
    const MAX_SOURCE_SIZE: i64 = 25 * 1024 * 1024;

    let size_bytes: Option<i64> = {
        let conn = db.lock_db();
        conn.query_row("SELECT size_bytes FROM mails WHERE id = ?1", rusqlite::params![mail_id], |row| row.get(0)).ok().flatten()
    };
    // API sources are not bounded by the stored size.
    let size_limited = match get_api_message_id(&db, &mail_id) {
        Some((_, account_id)) => match get_api_type(&db, &account_id).0 {
            ApiType::Gmail | ApiType::Outlook => false,
            ApiType::Imap | ApiType::Pop3 => true,
        },
        None => true,
    };
    if size_limited {
        if let Some(size) = size_bytes {
            if size > MAX_SOURCE_SIZE {
                return Err(format!("Mail is too large to show as source ({:.1} MB)", size as f64 / 1024.0 / 1024.0));
            }
        }
    }

    let raw = crate::export::source::fetch_raw_message(&db, &pool, &mail_id).await.map_err(|e| e.to_string())?;
    Ok(crate::export::source::display_source(raw))
}

/// `(api message id, account id)` of the server copy to update; POP3 has none.
type ServerTarget = Option<(String, String)>;

fn server_target(db: &Database, mail_id: &str) -> ServerTarget {
    get_api_message_id(db, mail_id).filter(|(_, account_id)| !is_pop3_account(&db.lock_db(), account_id))
}

fn toggle_star_locally(db: &Database, mail_id: &str) -> Result<(bool, ServerTarget), String> {
    let new_val: bool = {
        let conn = db.lock_db();
        conn.execute(
            "UPDATE mails SET is_starred = 1 - is_starred WHERE id = ?1",
            rusqlite::params![mail_id],
        )
        .map_err(|e| e.to_string())?;
        conn.query_row(
            "SELECT is_starred FROM mails WHERE id = ?1",
            rusqlite::params![mail_id],
            |row| Ok(row.get::<_, i32>(0)? != 0),
        )
        .map_err(|e| format!("Mail not found: {}", e))?
    };
    Ok((new_val, server_target(db, mail_id)))
}

fn toggle_read_locally(db: &Database, mail_id: &str) -> Result<(bool, ServerTarget), String> {
    let new_val: bool = {
        let conn = db.lock_db();
        conn.execute(
            "UPDATE mails SET is_read = 1 - is_read WHERE id = ?1",
            rusqlite::params![mail_id],
        )
        .map_err(|e| e.to_string())?;
        let new_val = conn.query_row(
            "SELECT is_read FROM mails WHERE id = ?1",
            rusqlite::params![mail_id],
            |row| Ok(row.get::<_, i32>(0)? != 0),
        )
        .map_err(|e| format!("Mail not found: {}", e))?;

        let folder_id: Option<String> = conn.query_row(
            "SELECT folder_id FROM mails WHERE id = ?1", rusqlite::params![mail_id], |row| row.get(0)
        ).ok();
        if let Some(fid) = folder_id {
            if new_val {
                let _ = conn.execute(
                    "UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1",
                    rusqlite::params![fid],
                );
            } else {
                let _ = conn.execute(
                    "UPDATE folders SET unread_count = unread_count + 1 WHERE id = ?1",
                    rusqlite::params![fid],
                );
            }
        }
        new_val
    };
    Ok((new_val, server_target(db, mail_id)))
}

fn pop3_archive_mail(db: &Database, mail_id: &str) -> Result<(), String> {
    let (current, archive): (String, Option<String>) = db
        .lock_db()
        .query_row(
            "SELECT m.folder_id, (SELECT id FROM folders WHERE account_id = m.account_id AND folder_type = 'archive' LIMIT 1)
             FROM mails m WHERE m.id = ?1",
            rusqlite::params![mail_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .map_err(|e| format!("Mail not found: {}", e))?;
    let archive = archive.ok_or("No archive folder found")?;
    if current == archive {
        return Ok(());
    }
    move_mail_locally(db, mail_id, &archive)
}

fn pop3_trash_and_sync(app: &tauri::AppHandle, db: &Database, mail_id: &str, permanent: bool) -> Result<(), String> {
    let account_id: Result<String, _> = db
        .lock_db()
        .query_row("SELECT account_id FROM mails WHERE id = ?1", [mail_id], |row| row.get(0));
    pop3_trash_mail(db, mail_id, permanent)?;
    if let Ok(account_id) = account_id {
        crate::commands::sync::sync_after_pop3_delete(app, db, &account_id);
    }
    Ok(())
}

/// To the trash first, from the trash for good. `permanent` only removes drafts that never came from a server.
fn pop3_trash_mail(db: &Database, mail_id: &str, permanent: bool) -> Result<(), String> {
    match pop3_purge_or_target(db, mail_id, permanent)? {
        Some(trash) => move_mail_locally(db, mail_id, &trash),
        None => Ok(()),
    }
}

/// Checks and deletes in one transaction; returns the trash folder when the mail has to move there instead.
fn pop3_purge_or_target(db: &Database, mail_id: &str, permanent: bool) -> Result<Option<String>, String> {
    let conn = db.lock_db();
    let tx = conn.unchecked_transaction().map_err(|e| e.to_string())?;
    let found = tx.query_row(
        "SELECT m.account_id, m.folder_id, (SELECT id FROM folders WHERE account_id = m.account_id AND folder_type = 'trash' LIMIT 1),
             EXISTS(SELECT 1 FROM pop3_uidls WHERE mail_id = m.id)
         FROM mails m WHERE m.id = ?1",
        rusqlite::params![mail_id],
        |row| Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?, row.get::<_, Option<String>>(2)?, row.get::<_, bool>(3)?)),
    );
    let (account_id, current, trash, has_uidl) = match found {
        Ok(found) => found,
        Err(rusqlite::Error::QueryReturnedNoRows) => return Ok(None),
        Err(e) => return Err(format!("Mail not found: {}", e)),
    };
    let in_trash = trash.as_deref() == Some(current.as_str());
    // A raw source outlives the UIDL row of a mail that has left the server.
    let local_draft = permanent && !has_uidl && !crate::pop3::store::has_source(&db.data_dir, mail_id);
    if !local_draft {
        if !in_trash {
            return trash.map(Some).ok_or_else(|| "No trash folder found".to_string());
        }
        if permanent {
            return Ok(None);
        }
    }
    let ids = [mail_id.to_string()];
    pop3_delete_rows(&tx, &account_id, &ids).map_err(|e| e.to_string())?;
    tx.commit().map_err(|e| e.to_string())?;
    drop(conn);
    pop3_remove_files(db, &ids);
    Ok(None)
}

fn pop3_empty_folder(db: &Database, account_id: &str, folder_type: &str) -> Result<u32, String> {
    let ids: Vec<String> = {
        let conn = db.lock_db();
        let tx = conn.unchecked_transaction().map_err(|e| e.to_string())?;
        let folder_id: String = tx
            .query_row(
                "SELECT id FROM folders WHERE account_id = ?1 AND folder_type = ?2",
                rusqlite::params![account_id, folder_type],
                |row| row.get(0),
            )
            .map_err(|_| format!("No {} folder found", folder_type))?;
        let ids = tx
            .prepare("SELECT id FROM mails WHERE folder_id = ?1")
            .and_then(|mut stmt| {
                stmt.query_map(rusqlite::params![folder_id], |row| row.get(0))?
                    .collect::<rusqlite::Result<Vec<String>>>()
            })
            .map_err(|e| e.to_string())?;
        pop3_delete_rows(&tx, account_id, &ids)
            .and_then(|()| {
                tx.execute("UPDATE folders SET unread_count = 0, total_count = 0 WHERE id = ?1", rusqlite::params![folder_id])
            })
            .map_err(|e| e.to_string())?;
        tx.commit().map_err(|e| e.to_string())?;
        ids
    };
    pop3_remove_files(db, &ids);
    Ok(ids.len() as u32)
}

/// How many of these mails would lose their POP3 server copy if the user deleted them now.
fn count_server_deletes(conn: &rusqlite::Connection, mail_ids: &[String]) -> rusqlite::Result<u32> {
    let mut stmt = conn.prepare(
        "SELECT EXISTS(SELECT 1 FROM mails m
             JOIN accounts a ON a.id = m.account_id
             JOIN folders f ON f.id = m.folder_id
             JOIN pop3_uidls u ON u.account_id = m.account_id AND u.mail_id = m.id
             WHERE m.id = ?1 AND a.incoming_protocol = 'pop3' AND a.pop3_delete_with_local = 1
               AND f.folder_type = 'trash' AND u.state IN ('stored','restored'))",
    )?;
    mail_ids.iter().try_fold(0, |count, mail_id| {
        Ok(count + stmt.query_row([mail_id], |row| row.get::<_, u32>(0))?)
    })
}

#[tauri::command(async)]
pub fn count_pop3_server_deletes(db: State<'_, Database>, mail_ids: Vec<String>) -> Result<u32, String> {
    super::catch_panic(|| count_server_deletes(&db.read_db(), &mail_ids).map_err(|e| e.to_string()))
}

/// Needs a transaction: the UIDL mark and the row delete must not come apart.
pub(crate) fn pop3_delete_rows(tx: &rusqlite::Connection, account_id: &str, mail_ids: &[String]) -> rusqlite::Result<()> {
    crate::pop3::mark_locally_deleted(tx, account_id, mail_ids)?;
    for mail_id in mail_ids {
        tx.execute(
            "UPDATE folders SET total_count = MAX(0, total_count - 1),
                 unread_count = MAX(0, unread_count - (SELECT is_read = 0 FROM mails WHERE id = ?1))
             WHERE id = (SELECT folder_id FROM mails WHERE id = ?1)",
            rusqlite::params![mail_id],
        )?;
        tx.execute("DELETE FROM attachments WHERE mail_id = ?1", rusqlite::params![mail_id])?;
        tx.execute("DELETE FROM mails WHERE id = ?1", rusqlite::params![mail_id])?;
    }
    Ok(())
}

pub(crate) fn pop3_remove_files(db: &Database, mail_ids: &[String]) {
    for mail_id in mail_ids {
        if let Some(dir) = crate::safe_path::mail_attachment_dir(&db.data_dir, mail_id) {
            let _ = std::fs::remove_dir_all(dir);
        }
    }
    crate::pop3::discard_orphan_sources(&db.lock_db(), &db.data_dir, mail_ids);
}

#[tauri::command]
pub async fn toggle_star(db: State<'_, Database>, pool: State<'_, ImapPool>, mail_id: String) -> Result<bool, String> {
    let (new_val, server) = toggle_star_locally(&db, &mail_id)?;

    if let Some((api_msg_id, account_id)) = server {
        let (api_type, provider, auth_type) = get_api_type(&db, &account_id);
        match api_type {
            ApiType::Gmail => {
                let account_id_for_registry = account_id.clone();
                crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                    if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                        let client = gmail::api::GmailClient::new(&credential);
                        if let Err(e) = gmail::messages::toggle_star(&client, &api_msg_id, !new_val).await {
                            log::warn!("Gmail toggle_star failed: {}", e);
                        }
                    }
                });
            }
            ApiType::Outlook => {
                let account_id_for_registry = account_id.clone();
                crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                    if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                        let client = outlook::api::OutlookClient::new(&credential);
                        if let Err(e) = outlook::messages::toggle_star(&client, &api_msg_id, !new_val).await {
                            log::warn!("Outlook toggle_star failed: {}", e);
                        }
                    }
                });
            }
            ApiType::Imap => {
                let imap_info: Option<(String, u32, String, String, i32, String)> = {
                    let conn = db.lock_db();
                    conn.query_row(
                        "SELECT m.account_id, m.uid, f.path, a.imap_host, a.imap_port, a.email \
                         FROM mails m JOIN folders f ON m.folder_id = f.id JOIN accounts a ON m.account_id = a.id \
                         WHERE m.id = ?1 AND m.uid IS NOT NULL",
                        rusqlite::params![mail_id],
                        |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?, row.get(5)?)),
                    ).ok()
                };
                if let Some((acct_id, uid, folder_path, imap_host, imap_port, email)) = imap_info {
                    if let Ok(credential) = credentials::resolve_credential(&acct_id, &auth_type, &provider).await {
                        if let Ok(mut session) = pool.get_session(&acct_id, &imap_host, imap_port as u16, &email, &credential, &auth_type).await {
                            match imap::set_flagged_on_server(&mut session, &folder_path, uid, new_val).await {
                                Ok(_) => pool.return_session(&acct_id, session).await,
                                Err(e) => {
                                    log::warn!("IMAP toggle_star failed: {}", e);
                                    let _ = session.logout().await;
                                    pool.release(&acct_id);
                                }
                            }
                        }
                    }
                }
            }
            ApiType::Pop3 => {}
        }
    }

    Ok(new_val)
}

#[tauri::command(async)]
pub fn toggle_pin(db: State<'_, Database>, mail_id: String) -> Result<bool, String> {
    super::catch_panic(|| {
        let current: bool = {
            let conn = db.lock_db();
            conn.query_row(
                "SELECT COALESCE(is_pinned, 0) FROM mails WHERE id = ?1",
                rusqlite::params![mail_id],
                |row| Ok(row.get::<_, i32>(0)? != 0),
            )
            .map_err(|e| format!("Mail not found: {}", e))?
        };

        let new_val = !current;
        {
            let conn = db.lock_db();
            conn.execute(
                "UPDATE mails SET is_pinned = ?1 WHERE id = ?2",
                rusqlite::params![new_val as i32, mail_id],
            )
            .map_err(|e| e.to_string())?;
        }

        Ok(new_val)
    })
}

#[tauri::command(async)]
pub fn snooze_mail(db: State<'_, Database>, mail_id: String, until: String) -> Result<(), String> {
    super::catch_panic(|| {
        let conn = db.lock_db();
        // Snoozing marks the mail read (to hide it). If it was unread, keep the
        // folder's unread_count in step so the badge is right before the next sync.
        let info: Option<(String, bool)> = conn.query_row(
            "SELECT folder_id, is_read FROM mails WHERE id = ?1",
            rusqlite::params![mail_id],
            |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
        ).ok();
        conn.execute(
            "UPDATE mails SET snoozed_until = ?1, is_read = 1 WHERE id = ?2",
            rusqlite::params![until, mail_id],
        )
        .map_err(|e| e.to_string())?;
        if let Some((folder_id, was_read)) = info {
            if !was_read && !folder_id.is_empty() {
                let _ = conn.execute(
                    "UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1",
                    rusqlite::params![folder_id],
                );
            }
        }
        Ok(())
    })
}

#[tauri::command(async)]
pub fn unsnooze_mail(db: State<'_, Database>, mail_id: String) -> Result<(), String> {
    super::catch_panic(|| {
        let conn = db.lock_db();
        // Un-snoozing marks the mail unread again. If it was read, bump the
        // folder's unread_count so the badge matches before the next sync.
        let info: Option<(String, bool)> = conn.query_row(
            "SELECT folder_id, is_read FROM mails WHERE id = ?1",
            rusqlite::params![mail_id],
            |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
        ).ok();
        conn.execute(
            "UPDATE mails SET snoozed_until = '', is_read = 0 WHERE id = ?1",
            rusqlite::params![mail_id],
        )
        .map_err(|e| e.to_string())?;
        if let Some((folder_id, was_read)) = info {
            if was_read && !folder_id.is_empty() {
                let _ = conn.execute(
                    "UPDATE folders SET unread_count = unread_count + 1 WHERE id = ?1",
                    rusqlite::params![folder_id],
                );
            }
        }
        Ok(())
    })
}

#[tauri::command(async)]
pub fn list_snoozed_mails(db: State<'_, Database>, account_id: Option<String>) -> Result<Vec<Mail>, String> {
    super::catch_panic(|| {
        let conn = db.read_db();
        let (sql, params): (String, Vec<Box<dyn rusqlite::types::ToSql>>) = if let Some(ref acc_id) = account_id {
            (
                format!("SELECT {} FROM mails WHERE snoozed_until != '' AND snoozed_until > datetime('now') AND account_id = ?1 ORDER BY snoozed_until ASC", mail_columns("", false)),
                vec![Box::new(acc_id.clone()) as Box<dyn rusqlite::types::ToSql>],
            )
        } else {
            (
                format!("SELECT {} FROM mails WHERE snoozed_until != '' AND snoozed_until > datetime('now') ORDER BY snoozed_until ASC", mail_columns("", false)),
                vec![],
            )
        };
        let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
        let param_refs: Vec<&dyn rusqlite::types::ToSql> = params.iter().map(|p| p.as_ref()).collect();
        let mails = stmt
            .query_map(param_refs.as_slice(), map_mail_row)
            .map_err(|e| e.to_string())?
            .collect::<Result<Vec<_>, _>>()
            .map_err(|e| e.to_string())?;

        Ok(mails)
    })
}

#[tauri::command(async)]
pub fn check_snoozed_mails(db: State<'_, Database>) -> Result<u32, String> {
    super::catch_panic(|| {
        let conn = db.lock_db();
        conn.execute(
            "UPDATE mails SET snoozed_until = '', is_read = 0 WHERE snoozed_until != '' AND snoozed_until <= datetime('now')",
            [],
        )
        .map_err(|e| e.to_string())?;
        let count = conn.changes() as u32;
        Ok(count)
    })
}

#[tauri::command(async)]
pub fn count_snoozed_mails(db: State<'_, Database>) -> Result<u32, String> {
    super::catch_panic(|| {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT COUNT(*) FROM mails WHERE snoozed_until != '' AND snoozed_until > datetime('now')",
            [],
            |row| row.get(0),
        )
        .map_err(|e| e.to_string())
    })
}

#[tauri::command]
pub async fn toggle_read(db: State<'_, Database>, pool: State<'_, ImapPool>, mail_id: String) -> Result<bool, String> {
    let (new_val, server) = toggle_read_locally(&db, &mail_id)?;

    // Sync to API in background (with pending_ops for reliability)
    if let Some((api_msg_id, account_id)) = server {
        let (api_type, provider, auth_type) = get_api_type(&db, &account_id);

        // Queue pending op before attempting server sync
        let payload = format!(
            r#"{{"value":{},"api_id":"{}","internet_id":"{}"}}"#,
            new_val, api_msg_id, get_internet_id_escaped(&db, &mail_id)
        );
        {
            let conn = db.lock_db();
            let _ = conn.execute(
                "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'set_read', ?3, 0)",
                rusqlite::params![account_id, mail_id, payload],
            );
        }
        let db_path = db.data_dir.join("prudii.db");
        let op_mail_id = mail_id.clone();

        match api_type {
            ApiType::Gmail => {
                let db_path = db_path.clone();
                let op_mail_id = op_mail_id.clone();
                let account_id_for_registry = account_id.clone();
                crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                    if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                        let client = gmail::api::GmailClient::new(&credential);
                        match gmail::messages::toggle_read(&client, &api_msg_id, !new_val).await {
                            Ok(_) => delete_pending_op_bg(&db_path, &op_mail_id, "set_read"),
                            Err(e) => log::warn!("Gmail toggle_read failed (queued for retry): {}", e),
                        }
                    }
                });
            }
            ApiType::Outlook => {
                let db_path = db_path.clone();
                let op_mail_id = op_mail_id.clone();
                let account_id_for_registry = account_id.clone();
                crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                    if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                        let client = outlook::api::OutlookClient::new(&credential);
                        match outlook::messages::toggle_read(&client, &api_msg_id, !new_val).await {
                            Ok(_) => delete_pending_op_bg(&db_path, &op_mail_id, "set_read"),
                            Err(e) => log::warn!("Outlook toggle_read failed (queued for retry): {}", e),
                        }
                    }
                });
            }
            ApiType::Imap => {
                let imap_info: Option<(String, u32, String, String, i32, String)> = {
                    let conn = db.lock_db();
                    conn.query_row(
                        "SELECT m.account_id, m.uid, f.path, a.imap_host, a.imap_port, a.email \
                         FROM mails m JOIN folders f ON m.folder_id = f.id JOIN accounts a ON m.account_id = a.id \
                         WHERE m.id = ?1 AND m.uid IS NOT NULL",
                        rusqlite::params![mail_id],
                        |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?, row.get(5)?)),
                    ).ok()
                };
                if let Some((acct_id, uid, folder_path, imap_host, imap_port, email)) = imap_info {
                    if let Ok(credential) = credentials::resolve_credential(&acct_id, &auth_type, &provider).await {
                        if let Ok(mut session) = pool.get_session(&acct_id, &imap_host, imap_port as u16, &email, &credential, &auth_type).await {
                            match imap::set_seen_flag_on_server(&mut session, &folder_path, uid, new_val).await {
                                Ok(_) => {
                                    pool.return_session(&acct_id, session).await;
                                    delete_pending_op_bg(&db_path, &op_mail_id, "set_read");
                                }
                                Err(e) => {
                                    log::warn!("IMAP toggle_read failed (queued for retry): {}", e);
                                    let _ = session.logout().await;
                                    pool.release(&acct_id);
                                }
                            }
                        }
                    }
                }
            }
            ApiType::Pop3 => {}
        }
    }

    Ok(new_val)
}

#[tauri::command]
pub async fn mark_as_read(db: State<'_, Database>, pool: State<'_, ImapPool>, mail_id: String) -> Result<(), String> {
    if let Some((api_msg_id, account_id)) = get_api_message_id(&db, &mail_id) {
        let (api_type, provider, auth_type) = get_api_type(&db, &account_id);
        match api_type {
            ApiType::Gmail | ApiType::Outlook => {
                {
                    let conn = db.lock_db();
                    let was_unread: bool = conn.query_row(
                        "SELECT (is_read = 0) FROM mails WHERE id = ?1",
                        rusqlite::params![mail_id],
                        |row| row.get(0),
                    ).unwrap_or(false);

                    if !was_unread {
                        return Ok(());
                    }

                    let _ = conn.execute("UPDATE mails SET is_read = 1 WHERE id = ?1", rusqlite::params![mail_id]);
                    let folder_id: Option<String> = conn.query_row(
                        "SELECT folder_id FROM mails WHERE id = ?1", rusqlite::params![mail_id], |row| row.get(0)
                    ).ok();
                    if let Some(fid) = folder_id {
                        let _ = conn.execute(
                            "UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1",
                            rusqlite::params![fid],
                        );
                    }
                }

                // Queue pending op + sync to API in background
                let payload = format!(
                    r#"{{"value":true,"api_id":"{}","internet_id":"{}"}}"#,
                    api_msg_id, get_internet_id_escaped(&db, &mail_id)
                );
                {
                    let conn = db.lock_db();
                    let _ = conn.execute(
                        "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'set_read', ?3, 0)",
                        rusqlite::params![account_id, mail_id, payload],
                    );
                }
                let db_path = db.data_dir.join("prudii.db");
                let op_mail_id = mail_id.clone();
                let is_gmail = matches!(api_type, ApiType::Gmail);
                let account_id_for_registry = account_id.clone();
                crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                    if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                        let ok = if is_gmail {
                            let client = gmail::api::GmailClient::new(&credential);
                            gmail::messages::mark_as_read(&client, &api_msg_id).await.is_ok()
                        } else {
                            let client = outlook::api::OutlookClient::new(&credential);
                            outlook::messages::mark_as_read(&client, &api_msg_id).await.is_ok()
                        };
                        if ok {
                            delete_pending_op_bg(&db_path, &op_mail_id, "set_read");
                        }
                    }
                });
                return Ok(());
            }
            // The shared local update below queues nothing for POP3.
            ApiType::Imap | ApiType::Pop3 => {}
        }
    }

    let update_info: Option<(String, String, u32, String, i32, String, String)> = {
        let conn = db.lock_db();

        let mail_info: Result<(bool, String, Option<u32>, String, String), _> = conn.query_row(
            "SELECT m.is_read, m.folder_id, m.uid, f.path, m.account_id FROM mails m JOIN folders f ON m.folder_id = f.id WHERE m.id = ?1",
            rusqlite::params![mail_id],
            |row| Ok((row.get::<_, i32>(0)? != 0, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?)),
        );

        let (is_read, folder_id, uid_opt, folder_path, account_id) = mail_info
            .map_err(|e| format!("Mail not found: {}", e))?;

        if is_read {
            return Ok(());
        }

        conn.execute(
            "UPDATE mails SET is_read = 1 WHERE id = ?1",
            rusqlite::params![mail_id],
        )
        .map_err(|e| e.to_string())?;

        conn.execute(
            "UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1",
            rusqlite::params![folder_id],
        )
        .map_err(|e| e.to_string())?;

        if let Some(uid) = uid_opt.filter(|_| !is_pop3_account(&conn, &account_id)) {
            let account: Result<(String, i32, String), _> = conn.query_row(
                "SELECT imap_host, imap_port, email FROM accounts WHERE id = ?1",
                rusqlite::params![account_id],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            );
            if let Ok((imap_host, imap_port, email)) = account {
                Some((account_id, imap_host, uid, email, imap_port, folder_path, mail_id.clone()))
            } else {
                None
            }
        } else {
            None
        }
    };

    // Queue pending op + update on IMAP server
    if let Some((account_id, imap_host, uid, email, imap_port, folder_path, _)) = update_info {
        let payload = format!(r#"{{"value":true,"uid":{},"folder_path":"{}"}}"#, uid, folder_path.replace('\\', "\\\\").replace('"', "\\\""));
        {
            let conn = db.lock_db();
            let _ = conn.execute(
                "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'set_read', ?3, 0)",
                rusqlite::params![account_id, mail_id, payload],
            );
        }
        let db_path = db.data_dir.join("prudii.db");
        let op_mail_id = mail_id.clone();

        let account_auth: Option<(String, String)> = {
            let conn = db.lock_db();
            conn.query_row(
                "SELECT auth_type, provider FROM accounts WHERE id = ?1",
                rusqlite::params![account_id],
                |row| Ok((row.get(0)?, row.get(1)?)),
            ).ok()
        };
        if let Some((auth_type, provider)) = account_auth {
            if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                if let Ok(mut session) = pool.get_session(&account_id, &imap_host, imap_port as u16, &email, &credential, &auth_type).await {
                    match imap::mark_as_read_on_server(&mut session, &folder_path, uid).await {
                        Ok(_) => {
                            pool.return_session(&account_id, session).await;
                            delete_pending_op_bg(&db_path, &op_mail_id, "set_read");
                        }
                        Err(_) => { let _ = session.logout().await; pool.release(&account_id); }
                    }
                }
            }
        }
    }

    Ok(())
}

enum TrashAction {
    MoveToTrash {
        account_id: String,
        imap_host: String,
        imap_port: i32,
        email: String,
        auth_type: String,
        provider: String,
        source_folder_path: String,
        trash_folder_id: String,
        trash_folder_path: String,
        uid: Option<u32>,
        is_gmail: bool,
        message_id: String,
    },
    PermanentDelete {
        account_id: String,
        imap_host: String,
        imap_port: i32,
        email: String,
        auth_type: String,
        provider: String,
        folder_path: String,
        trash_folder_path: Option<String>,
        uid: Option<u32>,
        message_id: String,
        mail_id: String,
    },
}

/// `permanent` skips the Trash: a draft that was sent or saved as a newer version.
#[tauri::command]
pub async fn trash_mail(app: tauri::AppHandle, db: State<'_, Database>, mail_id: String, permanent: Option<bool>) -> Result<(), String> {
    let permanent = permanent.unwrap_or(false);
    if mail_is_pop3(&db, &mail_id) {
        return pop3_trash_and_sync(&app, &db, &mail_id, permanent);
    }
    if let Some((api_msg_id, account_id)) = get_api_message_id(&db, &mail_id) {
        let (api_type, provider, auth_type) = get_api_type(&db, &account_id);
        match api_type {
            ApiType::Gmail => {
                // Check if already in trash â†’ permanent delete
                let in_trash: bool = {
                    let conn = db.lock_db();
                    conn.query_row(
                        "SELECT (f.folder_type = 'trash') FROM mails m JOIN folders f ON m.folder_id = f.id WHERE m.id = ?1",
                        rusqlite::params![mail_id],
                        |row| row.get(0),
                    ).unwrap_or(false)
                };

                if in_trash || permanent {
                    let data_dir = db.data_dir.clone();
                    {
                        let conn = db.lock_db();
                        let (folder_id, is_read): (String, bool) = conn.query_row(
                            "SELECT folder_id, is_read FROM mails WHERE id = ?1",
                            rusqlite::params![mail_id],
                            |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
                        ).unwrap_or_default();
                        let _ = conn.execute("DELETE FROM attachments WHERE mail_id = ?1", rusqlite::params![mail_id]);
                        let _ = conn.execute("DELETE FROM mails WHERE id = ?1", rusqlite::params![mail_id]);
                        if !folder_id.is_empty() {
                            let _ = conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![folder_id]);
                            if !is_read {
                                let _ = conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![folder_id]);
                            }
                        }
                    }
                    let mid = mail_id.clone();
                    tokio::spawn(async move { if let Some(dir) = crate::safe_path::mail_attachment_dir(&data_dir, &mid) { let _ = tokio::fs::remove_dir_all(dir).await; } });

                    // Retry-safe permanent delete: queue a pending op (the local row
                    // is already gone) and clear it once the server delete succeeds.
                    {
                        let conn = db.lock_db();
                        let payload = format!(r#"{{"api_id":"{}"}}"#, api_msg_id);
                        let _ = conn.execute(
                            "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'delete', ?3, 0)",
                            rusqlite::params![account_id, mail_id, payload],
                        );
                    }
                    let db_path = db.data_dir.join("prudii.db");
                    let op_mail_id = mail_id.clone();
                    let account_id_for_registry = account_id.clone();
                    crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                        if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                            let client = gmail::api::GmailClient::new(&credential);
                            match gmail::messages::delete_message(&client, &api_msg_id).await {
                                Ok(_) => delete_pending_op_bg(&db_path, &op_mail_id, "delete"),
                                Err(e) => log::warn!("Gmail delete_message failed (queued for retry): {}", e),
                            }
                        }
                    });
                } else {
                    let trash_folder_id: Option<String> = {
                        let conn = db.lock_db();
                        conn.query_row(
                            "SELECT id FROM folders WHERE account_id = ?1 AND folder_type = 'trash'",
                            rusqlite::params![account_id],
                            |row| row.get(0),
                        ).ok()
                    };
                    if let Some(trash_id) = trash_folder_id {
                        let conn = db.lock_db();
                        let (source_folder_id, is_read): (String, bool) = conn.query_row(
                            "SELECT folder_id, is_read FROM mails WHERE id = ?1",
                            rusqlite::params![mail_id],
                            |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
                        ).unwrap_or_default();
                        let _ = conn.execute(
                            "UPDATE mails SET folder_id = ?1, uid = NULL WHERE id = ?2",
                            rusqlite::params![trash_id, mail_id],
                        );
                        if !source_folder_id.is_empty() {
                            let _ = conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![source_folder_id]);
                            if !is_read {
                                let _ = conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![source_folder_id]);
                            }
                        }
                        let _ = conn.execute("UPDATE folders SET total_count = total_count + 1 WHERE id = ?1", rusqlite::params![trash_id]);
                        if !is_read {
                            let _ = conn.execute("UPDATE folders SET unread_count = unread_count + 1 WHERE id = ?1", rusqlite::params![trash_id]);
                        }
                    }

                    {
                        let conn = db.lock_db();
                        let payload = format!(r#"{{"api_id":"{}"}}"#, api_msg_id);
                        let _ = conn.execute(
                            "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'trash', ?3, 0)",
                            rusqlite::params![account_id, mail_id, payload],
                        );
                    }
                    let db_path = db.data_dir.join("prudii.db");
                    let op_mail_id = mail_id.clone();
                    let account_id_for_registry = account_id.clone();
                    crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                        if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                            let client = gmail::api::GmailClient::new(&credential);
                            match gmail::messages::trash_message(&client, &api_msg_id).await {
                                Ok(_) => delete_pending_op_bg(&db_path, &op_mail_id, "trash"),
                                Err(e) => log::warn!("Gmail trash_message failed (queued for retry): {}", e),
                            }
                        }
                    });
                }
                return Ok(());
            }
            ApiType::Outlook => {
                let in_trash: bool = {
                    let conn = db.lock_db();
                    conn.query_row(
                        "SELECT (f.folder_type = 'trash') FROM mails m JOIN folders f ON m.folder_id = f.id WHERE m.id = ?1",
                        rusqlite::params![mail_id],
                        |row| row.get(0),
                    ).unwrap_or(false)
                };

                if in_trash || permanent {
                    let data_dir = db.data_dir.clone();
                    {
                        let conn = db.lock_db();
                        let (folder_id, is_read): (String, bool) = conn.query_row(
                            "SELECT folder_id, is_read FROM mails WHERE id = ?1",
                            rusqlite::params![mail_id],
                            |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
                        ).unwrap_or_default();
                        let _ = conn.execute("DELETE FROM attachments WHERE mail_id = ?1", rusqlite::params![mail_id]);
                        let _ = conn.execute("DELETE FROM mails WHERE id = ?1", rusqlite::params![mail_id]);
                        if !folder_id.is_empty() {
                            let _ = conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![folder_id]);
                            if !is_read {
                                let _ = conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![folder_id]);
                            }
                        }
                    }
                    let mid = mail_id.clone();
                    tokio::spawn(async move { if let Some(dir) = crate::safe_path::mail_attachment_dir(&data_dir, &mid) { let _ = tokio::fs::remove_dir_all(dir).await; } });

                    // Retry-safe permanent delete: queue a pending op (the local row
                    // is already gone) and clear it once the server delete succeeds.
                    {
                        let conn = db.lock_db();
                        let payload = format!(r#"{{"api_id":"{}"}}"#, api_msg_id);
                        let _ = conn.execute(
                            "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'delete', ?3, 0)",
                            rusqlite::params![account_id, mail_id, payload],
                        );
                    }
                    let db_path = db.data_dir.join("prudii.db");
                    let op_mail_id = mail_id.clone();
                    let account_id_for_registry = account_id.clone();
                    crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                        if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                            let client = outlook::api::OutlookClient::new(&credential);
                            match outlook::messages::delete_message(&client, &api_msg_id).await {
                                Ok(_) => delete_pending_op_bg(&db_path, &op_mail_id, "delete"),
                                Err(e) => log::warn!("Outlook delete_message failed (queued for retry): {}", e),
                            }
                        }
                    });
                } else {
                    let trash_folder_info: Option<(String, String)> = {
                        let conn = db.lock_db();
                        conn.query_row(
                            "SELECT id, path FROM folders WHERE account_id = ?1 AND folder_type = 'trash'",
                            rusqlite::params![account_id],
                            |row| Ok((row.get(0)?, row.get(1)?)),
                        ).ok()
                    };

                    if let Some((trash_id, trash_path)) = trash_folder_info {
                        {
                            let conn = db.lock_db();
                            let (source_folder_id, is_read): (String, bool) = conn.query_row(
                                "SELECT folder_id, is_read FROM mails WHERE id = ?1",
                                rusqlite::params![mail_id],
                                |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
                            ).unwrap_or_default();
                            let _ = conn.execute(
                                "UPDATE mails SET folder_id = ?1, uid = NULL WHERE id = ?2",
                                rusqlite::params![trash_id, mail_id],
                            );
                            if !source_folder_id.is_empty() {
                                let _ = conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![source_folder_id]);
                                if !is_read {
                                    let _ = conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![source_folder_id]);
                                }
                            }
                            let _ = conn.execute("UPDATE folders SET total_count = total_count + 1 WHERE id = ?1", rusqlite::params![trash_id]);
                            if !is_read {
                                let _ = conn.execute("UPDATE folders SET unread_count = unread_count + 1 WHERE id = ?1", rusqlite::params![trash_id]);
                            }
                        }

                        {
                            let internet_id = get_internet_id_escaped(&db, &mail_id);
                            let conn = db.lock_db();
                            let payload = format!(
                                r#"{{"api_id":"{}","dest_folder":"{}","internet_id":"{}"}}"#,
                                api_msg_id, trash_path.replace('\\', "\\\\").replace('"', "\\\""), internet_id
                            );
                            let _ = conn.execute(
                                "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'trash', ?3, 0)",
                                rusqlite::params![account_id, mail_id, payload],
                            );
                        }
                        let db_path = db.data_dir.join("prudii.db");
                        let op_mail_id = mail_id.clone();
                        let account_id_for_registry = account_id.clone();
                        crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                            if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                                let client = outlook::api::OutlookClient::new(&credential);
                                match outlook::messages::trash_message(&client, &api_msg_id, &trash_path).await {
                                    Ok(new_id) => {
                                        // Graph IDs change on move â€” persist the new one
                                        update_mail_message_id_bg(&db_path, &op_mail_id, &new_id);
                                        delete_pending_op_bg(&db_path, &op_mail_id, "trash");
                                    }
                                    Err(e) => log::warn!("Outlook trash_message failed (queued for retry): {}", e),
                                }
                            }
                        });
                    }
                }
                return Ok(());
            }
            ApiType::Imap => {}
            ApiType::Pop3 => return pop3_trash_and_sync(&app, &db, &mail_id, permanent),
        }
    }

    // IMAP only: refuse before the local move below. Trashing used to read the
    // current folder's `path` and hand it to the server as the source mailbox â€”
    // for a local folder that is the plain display name, so the server op always
    // failed (silently, it is only logged) while the mail had already been moved
    // into the local Trash. Gmail and Outlook are unaffected: they addressed the
    // message by its API id above and already returned.
    if mail_is_in_local_folder(&db, &mail_id) {
        return Err(LOCAL_FOLDER_NO_SERVER_OP.to_string());
    }

    // Gather all info needed in a scoped block (before any await)
    let action: Option<TrashAction> = {
        let conn = db.lock_db();

        // Find the mail info including UID (may be NULL after a previous move) and folder path
        let mail_info: Result<(String, String, Option<u32>, String, String), _> = conn.query_row(
            "SELECT m.account_id, m.folder_id, m.uid, f.path, COALESCE(m.message_id, '') FROM mails m JOIN folders f ON m.folder_id = f.id WHERE m.id = ?1",
            rusqlite::params![mail_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get::<_, Option<u32>>(2)?, row.get(3)?, row.get(4)?)),
        );

        let (account_id, current_folder_id, uid, source_folder_path, message_id) = match mail_info {
            Ok(v) => v,
            Err(rusqlite::Error::QueryReturnedNoRows) => {
                // Idempotent: already deleted is success, not an error.
                log::warn!("trash_mail: mail {} already deleted, nothing to do", mail_id);
                return Ok(());
            }
            Err(e) => return Err(format!("Mail not found: {}", e)),
        };

        let trash_info: Option<(String, String)> = conn
            .query_row(
                "SELECT id, path FROM folders WHERE account_id = ?1 AND folder_type = 'trash'",
                rusqlite::params![account_id],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .ok();

        let already_in_trash = trash_info.as_ref().map(|(id, _)| id) == Some(&current_folder_id);

        let account: Result<(String, i32, String, String, String), _> = conn.query_row(
            "SELECT imap_host, imap_port, email, auth_type, provider FROM accounts WHERE id = ?1",
            rusqlite::params![account_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?)),
        );

        let (imap_host, imap_port, email, auth_type, provider) = account.map_err(|e| format!("Account not found: {}", e))?;

        log::info!(
            "trash_mail: mail_id={}, folder_id={}, uid={:?}, trash_info={:?}, already_in_trash={}",
            mail_id, current_folder_id, uid, trash_info, already_in_trash
        );

        if permanent || already_in_trash || trash_info.is_none() {
            let trash_path = trash_info.as_ref().map(|(_, p)| p.clone());
            Some(TrashAction::PermanentDelete {
                account_id,
                imap_host,
                imap_port,
                email,
                auth_type,
                provider,
                folder_path: source_folder_path,
                trash_folder_path: trash_path,
                uid,
                message_id,
                mail_id: mail_id.clone(),
            })
        } else if let Some((trash_folder_id, trash_folder_path)) = trash_info {
            let is_gmail = imap_host.contains("gmail.com") || imap_host.contains("googlemail.com");

            Some(TrashAction::MoveToTrash {
                account_id,
                imap_host,
                imap_port,
                email,
                auth_type,
                provider,
                source_folder_path,
                trash_folder_id,
                trash_folder_path,
                uid,
                is_gmail,
                message_id,
            })
        } else {
            None
        }
    };

    // Delete from local DB FIRST (instant), then sync to IMAP in background.
    // This ensures navigating away and back never shows stale data.
    match action {
        Some(TrashAction::MoveToTrash {
            account_id,
            imap_host,
            imap_port,
            email,
            auth_type,
            provider,
            source_folder_path,
            trash_folder_id,
            trash_folder_path,
            uid,
            is_gmail,
            message_id,
        }) => {
            // Move locally: update folder_id to trash and clear uid (new folder = new uid).
            // Mail disappears from inbox and appears in trash instantly.
            // When trash folder syncs later, the uid=NULL row is claimed via message_id dedup.
            {
                let conn = db.lock_db();
                let (source_folder_id, is_read): (String, bool) = conn.query_row(
                    "SELECT folder_id, is_read FROM mails WHERE id = ?1",
                    rusqlite::params![mail_id],
                    |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
                ).unwrap_or_default();
                match conn.execute(
                    "UPDATE mails SET folder_id = ?1, uid = NULL WHERE id = ?2",
                    rusqlite::params![trash_folder_id, mail_id],
                ) {
                    Ok(_) => {
                        if !source_folder_id.is_empty() {
                            let _ = conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![source_folder_id]);
                            if !is_read {
                                let _ = conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![source_folder_id]);
                            }
                        }
                        let _ = conn.execute("UPDATE folders SET total_count = total_count + 1 WHERE id = ?1", rusqlite::params![trash_folder_id]);
                        if !is_read {
                            let _ = conn.execute("UPDATE folders SET unread_count = unread_count + 1 WHERE id = ?1", rusqlite::params![trash_folder_id]);
                        }
                    }
                    Err(e) => {
                        log::error!(
                            "MoveToTrash: local move of {} failed ({}) â€” running the server operation anyway",
                            mail_id, e
                        );
                    }
                }
            }

            let payload = format!(
                r#"{{"uid":{},"source_folder":"{}","dest_folder":"{}","message_id":"{}","is_gmail":{}}}"#,
                uid.map(|u| u.to_string()).unwrap_or_else(|| "null".to_string()),
                source_folder_path.replace('\\', "\\\\").replace('"', "\\\""),
                trash_folder_path.replace('\\', "\\\\").replace('"', "\\\""),
                message_id.replace('\\', "\\\\").replace('"', "\\\""),
                is_gmail,
            );
            {
                let conn = db.lock_db();
                let _ = conn.execute(
                    "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'trash', ?3, 0)",
                    rusqlite::params![account_id, mail_id, payload],
                );
            }
            let db_path = db.data_dir.join("prudii.db");
            let op_mail_id = mail_id.clone();

            // IMAP operation in background â€” don't block the UI
            let app = app.clone();
            let account_id_for_registry = account_id.clone();
            let running = super::sync::claim_pending_op(&mail_id, "trash");
            crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                let Some(_running) = running else { return };
                let pool = app.state::<ImapPool>();
                let credential = match credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                    Ok(p) => p,
                    Err(e) => { log::error!("MoveToTrash: no credentials: {}", e); return; }
                };

                let mut session = match pool.get_session(&account_id, &imap_host, imap_port as u16, &email, &credential, &auth_type).await {
                    Ok(s) => s,
                    Err(e) => { log::error!("MoveToTrash: IMAP connection failed: {}", e); return; }
                };

                // Resolve UID: use stored UID, or search by Message-ID if NULL/stale
                let resolved_uid = if let Some(u) = uid {
                    Some(u)
                } else if !message_id.is_empty() {
                    log::info!("MoveToTrash: uid=None, resolving via Message-ID in '{}'", source_folder_path);
                    imap::search_uid_by_message_id(&mut session, &source_folder_path, &message_id)
                        .await
                        .unwrap_or(None)
                } else {
                    None
                };

                log::info!(
                    "MoveToTrash: resolved_uid={:?}, source='{}', trash='{}'",
                    resolved_uid, source_folder_path, trash_folder_path
                );

                if let Some(real_uid) = resolved_uid {
                    let op_result = if is_gmail {
                        imap::gmail_trash_mail(&mut session, &source_folder_path, &trash_folder_path, real_uid, &message_id).await
                    } else {
                        imap::move_mail_on_server(&mut session, &source_folder_path, &trash_folder_path, real_uid, false, false).await
                    };

                    match op_result {
                        Ok(_) => {
                            pool.return_session(&account_id, session).await;
                            delete_pending_op_bg(&db_path, &op_mail_id, "trash");
                        }
                        Err(e) => {
                            log::error!("MoveToTrash: IMAP failed (queued for retry): {}", e);
                            let _ = session.logout().await;
                            pool.release(&account_id);
                        }
                    }
                } else {
                    log::warn!("MoveToTrash: Could not resolve UID for mail â€” server operation skipped");
                    pool.return_session(&account_id, session).await;
                }
            });
        }
        Some(TrashAction::PermanentDelete {
            account_id,
            imap_host,
            imap_port,
            email,
            auth_type,
            provider,
            folder_path,
            trash_folder_path,
            uid,
            message_id,
            mail_id,
        }) => {
            // Delete locally FIRST so DB queries never return stale data
            let data_dir = db.data_dir.clone();
            {
                let conn = db.lock_db();
                let (del_folder_id, del_is_read): (String, bool) = conn.query_row(
                    "SELECT folder_id, is_read FROM mails WHERE id = ?1",
                    rusqlite::params![mail_id],
                    |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
                ).unwrap_or_default();
                conn.execute_batch("BEGIN").map_err(|e| e.to_string())?;
                let tx_result = (|| -> Result<(), rusqlite::Error> {
                    conn.execute("DELETE FROM attachments WHERE mail_id = ?1", rusqlite::params![mail_id])?;
                    conn.execute("DELETE FROM mails WHERE id = ?1", rusqlite::params![mail_id])?;
                    if !del_folder_id.is_empty() {
                        conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![del_folder_id])?;
                        if !del_is_read {
                            conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![del_folder_id])?;
                        }
                    }
                    Ok(())
                })();
                match tx_result {
                    Ok(_) => {
                        let _ = conn.execute_batch("COMMIT");
                        if let Some(dir) = crate::safe_path::mail_attachment_dir(&data_dir, &mail_id) {
                            let _ = std::fs::remove_dir_all(dir);
                        }
                    }
                    Err(e) => {
                        log::error!("Failed to delete mail locally: {}", e);
                        let _ = conn.execute_batch("ROLLBACK");
                        return Err(format!("Failed to delete mail from local database: {}", e));
                    }
                }
            }

            // Queue a pending op so the server-side permanent delete is retried
            // if it fails. The local row is already gone, so everything the retry
            // needs is stashed in the payload.
            let is_gmail = imap_host.contains("gmail.com") || imap_host.contains("googlemail.com");
            {
                let conn = db.lock_db();
                let payload = serde_json::json!({
                    "uid": uid,
                    "folder_path": folder_path.clone(),
                    "message_id": message_id.clone(),
                    "trash_folder_path": trash_folder_path.clone(),
                    "is_gmail": is_gmail,
                }).to_string();
                let _ = conn.execute(
                    "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'delete', ?3, 0)",
                    rusqlite::params![account_id, mail_id, payload],
                );
            }

            let app = app.clone();
            let db_path = db.data_dir.join("prudii.db");
            let op_mail_id = mail_id.clone();
            let account_id_for_registry = account_id.clone();
            let running = super::sync::claim_pending_op(&mail_id, "delete");
            crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                let Some(_running) = running else { return };
                let pool = app.state::<ImapPool>();
                let credential = match credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                    Ok(p) => p,
                    Err(e) => { log::error!("PermanentDelete: no credentials: {}", e); return; }
                };

                let mut session = match pool.get_session(&account_id, &imap_host, imap_port as u16, &email, &credential, &auth_type).await {
                    Ok(s) => s,
                    Err(e) => { log::error!("PermanentDelete: IMAP connection failed: {}", e); return; }
                };

                match imap::permanent_delete_on_server(
                    &mut session, &folder_path, uid, &message_id,
                    trash_folder_path.as_deref(), is_gmail,
                ).await {
                    Ok(_) => {
                        pool.return_session(&account_id, session).await;
                        delete_pending_op_bg(&db_path, &op_mail_id, "delete");
                    }
                    Err(e) => {
                        log::warn!("PermanentDelete server op failed (queued for retry): {}", e);
                        let _ = session.logout().await;
                        pool.release(&account_id);
                    }
                }
            });
        }
        None => {}
    }

    Ok(())
}

/// Refusal shown when a server-side operation is asked for on a mail that sits in
/// a local folder. Filing into a local folder never touched the server, and we
/// keep no record of the mailbox the mail came from â€” its `uid` still belongs to
/// that mailbox, and the local folder's `path` is only a display name. So there is
/// no mailbox to MOVE/COPY from, and guessing one would send the display name to
/// the server. Every IMAP path refuses with this instead.
const LOCAL_FOLDER_NO_SERVER_OP: &str =
    "This mail is filed in a local folder, which exists only in Prudii. The message itself is \
     untouched in the server mailbox it was filed from, so there is nothing to move or delete \
     on the server. Move it to another local folder here, or handle it in the original mailbox \
     via your mail provider.";

/// True when the mail's current folder is a local (client-only) folder.
fn mail_is_in_local_folder(db: &Database, mail_id: &str) -> bool {
    let conn = db.lock_db();
    conn.query_row(
        "SELECT COALESCE(f.is_local, 0) FROM mails m JOIN folders f ON m.folder_id = f.id WHERE m.id = ?1",
        rusqlite::params![mail_id],
        |row| row.get::<_, i32>(0),
    )
    .map(|v| v != 0)
    .unwrap_or(false)
}

pub(crate) fn next_synthetic_uid(conn: &rusqlite::Connection, account_id: &str) -> rusqlite::Result<i64> {
    conn.query_row(
        "SELECT IFNULL(MAX(uid), 0) + 1 FROM mails WHERE account_id = ?1",
        rusqlite::params![account_id],
        |row| row.get(0),
    )
}

/// Changes a mail's folder row only. `clear_uid` is for non-POP3 mails; a POP3 uid never names a server copy.
pub(crate) fn relocate_mail(
    conn: &rusqlite::Connection,
    mail_id: &str,
    dest_folder_id: &str,
    clear_uid: bool,
) -> Result<(), String> {
    const KEEP_UID: &str = "UPDATE mails SET folder_id = ?1 WHERE id = ?2";
    const CLEAR_UID: &str = "UPDATE mails SET folder_id = ?1, uid = NULL WHERE id = ?2";
    let account: Option<(String, bool)> = conn
        .query_row(
            "SELECT account_id, EXISTS(SELECT 1 FROM folders f WHERE f.id = ?2 AND f.account_id = m.account_id)
             FROM mails m WHERE m.id = ?1",
            rusqlite::params![mail_id, dest_folder_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .ok()
        .filter(|(account_id, _): &(String, bool)| is_pop3_account(conn, account_id));
    let Some((account_id, own_folder)) = account else {
        let sql = if clear_uid { CLEAR_UID } else { KEEP_UID };
        conn.execute(sql, rusqlite::params![dest_folder_id, mail_id]).map_err(|e| e.to_string())?;
        return Ok(());
    };
    if !own_folder {
        return Err("A POP3 mail can only be moved within its own account.".into());
    }
    match conn.execute(CLEAR_UID, rusqlite::params![dest_folder_id, mail_id]) {
        // A twin already holds the uid-less slot for this Message-ID in the target folder.
        Err(e) if e.sqlite_error_code() == Some(rusqlite::ErrorCode::ConstraintViolation) => {
            let free = next_synthetic_uid(conn, &account_id).map_err(|e| e.to_string())?;
            conn.execute(
                "UPDATE mails SET folder_id = ?1, uid = MAX(rowid, ?3) WHERE id = ?2",
                rusqlite::params![dest_folder_id, mail_id, free],
            )
        }
        moved => moved,
    }
    .map(|_| ())
    .map_err(|e| e.to_string())
}

/// Re-home a mail in the local DB without touching the server, keeping the
/// folder counters straight. Used for local-only folders.
fn move_mail_locally(db: &Database, mail_id: &str, dest_folder_id: &str) -> Result<(), String> {
    let conn = db.lock_db();
    let (source_fid, is_read): (String, bool) = conn.query_row(
        "SELECT folder_id, is_read FROM mails WHERE id = ?1",
        rusqlite::params![mail_id],
        |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
    ).map_err(|e| format!("Mail not found: {}", e))?;

    // `uid` is deliberately kept: the message is untouched on the server, so the
    // identifier stays valid if it is ever moved back out of the local folder.
    relocate_mail(&conn, mail_id, dest_folder_id, false)?;

    if !source_fid.is_empty() {
        let _ = conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
        if !is_read {
            let _ = conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
        }
    }
    let _ = conn.execute("UPDATE folders SET total_count = total_count + 1 WHERE id = ?1", rusqlite::params![dest_folder_id]);
    if !is_read {
        let _ = conn.execute("UPDATE folders SET unread_count = unread_count + 1 WHERE id = ?1", rusqlite::params![dest_folder_id]);
    }
    Ok(())
}

pub(crate) const COPY_NEEDS_SERVER_FOLDER: &str = "A mail can only be copied into a server folder of another account.";
pub(crate) const COPY_TARGET_UNSUPPORTED: &str = "Copying into this kind of account is not supported yet.";

#[derive(Debug, PartialEq)]
pub(crate) struct CopyPlan {
    pub dest_account_id: String,
    pub dest_path: String,
    pub flags: Vec<&'static str>,
    pub internal_date: Option<String>,
    /// Set for a POP3 destination, which is filed locally; holds the source mail's date.
    pub pop3_date: Option<String>,
}

/// Checked before anything is fetched or sent, so a refused copy costs no round trip.
pub(crate) fn copy_plan(db: &Database, mail_id: &str, dest_folder_id: &str) -> Result<CopyPlan, String> {
    let conn = db.lock_db();
    let (dest_account_id, dest_path, dest_type, dest_is_local): (String, String, String, bool) = conn.query_row(
        "SELECT account_id, path, COALESCE(folder_type, 'custom'), COALESCE(is_local, 0) FROM folders WHERE id = ?1",
        rusqlite::params![dest_folder_id],
        |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get::<_, i32>(3)? != 0)),
    ).map_err(|e| format!("Destination folder not found: {}", e))?;
    let (source_account_id, is_read, is_starred, date): (String, bool, bool, String) = conn.query_row(
        "SELECT account_id, COALESCE(is_read, 0), COALESCE(is_starred, 0), COALESCE(date, '') FROM mails WHERE id = ?1",
        rusqlite::params![mail_id],
        |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0, row.get::<_, i32>(2)? != 0, row.get(3)?)),
    ).map_err(|e| format!("Mail not found: {}", e))?;

    if dest_type == "drafts" || dest_account_id == source_account_id {
        return Err(COPY_NEEDS_SERVER_FOLDER.to_string());
    }
    let (provider, auth_type, incoming_protocol): (String, String, String) = conn.query_row(
        "SELECT COALESCE(provider, ''), COALESCE(auth_type, ''), incoming_protocol FROM accounts WHERE id = ?1",
        rusqlite::params![dest_account_id],
        |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
    ).map_err(|e| format!("Account not found: {}", e))?;
    let api_type = api_type_of(&provider, &auth_type, &incoming_protocol);
    let pop3 = matches!(api_type, ApiType::Pop3);
    if dest_is_local && !pop3 {
        return Err(COPY_NEEDS_SERVER_FOLDER.to_string());
    }
    if matches!(api_type, ApiType::Gmail | ApiType::Outlook) {
        return Err(COPY_TARGET_UNSUPPORTED.to_string());
    }

    let mut flags = Vec::new();
    if is_read {
        flags.push("\\Seen");
    }
    if is_starred {
        flags.push("\\Flagged");
    }
    let internal_date = imap::internal_date(&date);
    Ok(CopyPlan { dest_account_id, dest_path, flags, internal_date, pop3_date: pop3.then_some(date) })
}

/// Succeeds only if the destination holds a mail with exactly these bytes on disk.
async fn copy_into_pop3(db: &Database, plan: &CopyPlan, dest_folder_id: &str, raw: &[u8]) -> Result<(), String> {
    if raw.is_empty() {
        return Err("Failed to copy mail to the other account: its source is empty.".into());
    }
    let new_id = uuid::Uuid::new_v4().to_string();
    let stored = store_pop3_copy(db, plan, dest_folder_id, &new_id, raw).await;
    if !matches!(stored, Ok(true)) && matches!(pop3_discard_copy(db, dest_folder_id, &new_id), Ok(true)) {
        pop3_remove_files(db, std::slice::from_ref(&new_id));
    }
    stored.map(|_| ()).map_err(|e| format!("Failed to copy mail to the other account: {}", e))
}

/// False when a sync has claimed the row meanwhile: it may then be the only copy left.
fn pop3_discard_copy(db: &Database, dest_folder_id: &str, new_id: &str) -> rusqlite::Result<bool> {
    let conn = db.lock_db();
    let tx = conn.unchecked_transaction()?;
    let claimed: bool = tx.query_row(
        "SELECT EXISTS(SELECT 1 FROM pop3_uidls WHERE mail_id = ?1)",
        rusqlite::params![new_id],
        |row| row.get(0),
    )?;
    if claimed {
        // A failed copy has not counted its row yet.
        tx.execute(
            "UPDATE folders SET total_count = total_count + 1,
                 unread_count = unread_count + (SELECT is_read = 0 FROM mails WHERE id = ?2)
             WHERE id = ?1 AND EXISTS(SELECT 1 FROM mails WHERE id = ?2)",
            rusqlite::params![dest_folder_id, new_id],
        )?;
    } else {
        tx.execute("DELETE FROM mails WHERE id = ?1", rusqlite::params![new_id])?;
    }
    tx.commit()?;
    Ok(!claimed)
}

/// False when an identical mail was already there and nothing new is to be kept.
async fn store_pop3_copy(db: &Database, plan: &CopyPlan, dest_folder_id: &str, new_id: &str, raw: &[u8]) -> Result<bool, String> {
    let account_id = plan.dest_account_id.as_str();
    let is_read = plan.flags.contains(&"\\Seen");
    crate::pop3::store::write_source(&db.data_dir, new_id, raw).map_err(|e| e.to_string())?;
    match imap::insert_local_mail(db, account_id, dest_folder_id, new_id, raw, is_read).map_err(|e| e.to_string())? {
        imap::InsertOutcome::Inserted(_) => {}
        imap::InsertOutcome::Existing(existing) => {
            if crate::pop3::store::read_source(&db.data_dir, &existing).is_ok_and(|stored| stored == raw) {
                return Ok(false);
            }
            // The twin keeps the uid-less slot, and the user may delete the original after this copy.
            let conn = db.lock_db();
            let uid = next_synthetic_uid(&conn, account_id).map_err(|e| e.to_string())?;
            imap::insert_local_twin(&conn, account_id, dest_folder_id, new_id, raw, is_read, uid)
                .map_err(|e| e.to_string())?;
        }
        imap::InsertOutcome::NotStored => return Err("The mail could not be stored.".into()),
    }

    let dated = mail_parser::MessageParser::default().parse(raw).is_some_and(|m| m.date().is_some());
    let fallback = plan.pop3_date.as_deref().filter(|date| !dated && !date.is_empty());
    db.lock_db()
        .execute(
            "UPDATE mails SET is_starred = ?1, date = COALESCE(?2, date) WHERE id = ?3",
            rusqlite::params![plan.flags.contains(&"\\Flagged"), fallback, new_id],
        )
        .map_err(|e| e.to_string())?;
    imap::store_body_and_attachments(db, new_id, raw).await.map_err(|e| e.to_string())?;
    db.lock_db()
        .execute(
            "UPDATE folders SET total_count = total_count + 1, unread_count = unread_count + ?1 WHERE id = ?2",
            rusqlite::params![!is_read, dest_folder_id],
        )
        .map_err(|e| e.to_string())?;
    Ok(true)
}

/// Copy a mail into a folder of another account: its source is fetched from
/// the account it lies in and uploaded to the other one. The original stays.
#[tauri::command]
pub async fn copy_mail_to_folder(
    db: State<'_, Database>,
    pool: State<'_, ImapPool>,
    mail_id: String,
    dest_folder_id: String,
) -> Result<(), String> {
    let plan = copy_plan(&db, &mail_id, &dest_folder_id)?;
    let source = crate::export::source::fetch_raw_message(&db, &pool, &mail_id)
        .await
        .map_err(|e| e.to_string())?;
    if plan.pop3_date.is_some() {
        return copy_into_pop3(&db, &plan, &dest_folder_id, &source).await;
    }

    let (imap_host, imap_port, email, auth_type, provider): (String, i32, String, String, String) = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT imap_host, imap_port, email, auth_type, provider FROM accounts WHERE id = ?1",
            rusqlite::params![plan.dest_account_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?)),
        )
        .map_err(|e| format!("Account not found: {}", e))?
    };

    let credential = credentials::resolve_credential(&plan.dest_account_id, &auth_type, &provider)
        .await
        .map_err(|e| format!("No credentials: {}", e))?;

    let mut session = pool.get_session(&plan.dest_account_id, &imap_host, imap_port as u16, &email, &credential, &auth_type)
        .await
        .map_err(|e| format!("IMAP connection failed: {}", e))?;

    let result = imap::append_to_folder(&mut session, &plan.dest_path, &source, &plan.flags, plan.internal_date.as_deref()).await;

    match &result {
        Ok(_) => pool.return_session(&plan.dest_account_id, session).await,
        Err(_) => { let _ = session.logout().await; pool.release(&plan.dest_account_id); }
    }

    result.map_err(|e| format!("Failed to copy mail to the other account: {}", e))
}

/// Move a mail to a different folder (both locally and on server).
/// The server operation runs first; local DB is only updated on success.
/// Local-only folders are handled entirely in the DB.
#[tauri::command]
pub async fn move_mail(
    db: State<'_, Database>,
    pool: State<'_, ImapPool>,
    mail_id: String,
    dest_folder_id: String,
) -> Result<(), String> {
    // A local folder has no counterpart on the server â€” its `path` is just the
    // display name, so it must never be sent as a label or mailbox name.
    let (dest_path, dest_is_local): (String, bool) = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT path, COALESCE(is_local, 0) FROM folders WHERE id = ?1",
            rusqlite::params![dest_folder_id],
            |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
        ).map_err(|e| format!("Destination folder not found: {}", e))?
    };
    let (source_path, source_is_local): (String, bool) = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT f.path, COALESCE(f.is_local, 0) FROM mails m JOIN folders f ON m.folder_id = f.id WHERE m.id = ?1",
            rusqlite::params![mail_id],
            |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
        ).map_err(|e| format!("Mail not found: {}", e))?
    };

    if dest_is_local || mail_is_pop3(&db, &mail_id) {
        return move_mail_locally(&db, &mail_id, &dest_folder_id);
    }

    if let Some((api_msg_id, account_id)) = get_api_message_id(&db, &mail_id) {
        let (api_type, provider, auth_type) = get_api_type(&db, &account_id);
        match api_type {
            ApiType::Gmail => {
                // Coming out of a local folder there is no label to strip â€” the
                // message still carries whatever labels it had on the server.
                let source_label = if source_is_local { String::new() } else { source_path.clone() };
                let dest_label = dest_path.clone();

                let credential = credentials::resolve_credential(&account_id, &auth_type, &provider)
                    .await
                    .map_err(|e| format!("Credentials: {}", e))?;
                let client = gmail::api::GmailClient::new(&credential);
                gmail::messages::move_message(&client, &api_msg_id, &dest_label, &source_label)
                    .await
                    .map_err(|e| format!("Gmail move failed: {}", e))?;

                // Server first â€” a failed move must leave the mail where it is
                // instead of stranding it in a folder it never reached.
                {
                    let conn = db.lock_db();
                    let (source_fid, is_read): (String, bool) = conn.query_row(
                        "SELECT folder_id, is_read FROM mails WHERE id = ?1",
                        rusqlite::params![mail_id],
                        |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
                    ).unwrap_or_default();
                    let _ = conn.execute(
                        "UPDATE mails SET folder_id = ?1, uid = NULL WHERE id = ?2",
                        rusqlite::params![dest_folder_id, mail_id],
                    );
                    if !source_fid.is_empty() {
                        let _ = conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
                        if !is_read {
                            let _ = conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
                        }
                    }
                    let _ = conn.execute("UPDATE folders SET total_count = total_count + 1 WHERE id = ?1", rusqlite::params![dest_folder_id]);
                    if !is_read {
                        let _ = conn.execute("UPDATE folders SET unread_count = unread_count + 1 WHERE id = ?1", rusqlite::params![dest_folder_id]);
                    }
                }

                return Ok(());
            }
            ApiType::Outlook => {
                // Graph addresses messages by their own id, so a move works the
                // same whether the mail currently sits in a local folder or not.
                let credential = credentials::resolve_credential(&account_id, &auth_type, &provider)
                    .await
                    .map_err(|e| format!("Credentials: {}", e))?;
                let client = outlook::api::OutlookClient::new(&credential);
                let new_graph_id = outlook::messages::move_message(&client, &api_msg_id, &dest_path)
                    .await
                    .map_err(|e| format!("Outlook move failed: {}", e))?;

                // Server first â€” a failed move must leave the mail where it is
                // instead of stranding it in a folder it never reached.
                {
                    let conn = db.lock_db();
                    let (source_fid, is_read): (String, bool) = conn.query_row(
                        "SELECT folder_id, is_read FROM mails WHERE id = ?1",
                        rusqlite::params![mail_id],
                        |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
                    ).unwrap_or_default();
                    // Graph IDs change on move â€” persist the new one
                    let _ = conn.execute(
                        "UPDATE mails SET folder_id = ?1, uid = NULL, message_id = ?2 WHERE id = ?3",
                        rusqlite::params![dest_folder_id, new_graph_id, mail_id],
                    );
                    if !source_fid.is_empty() {
                        let _ = conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
                        if !is_read {
                            let _ = conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
                        }
                    }
                    let _ = conn.execute("UPDATE folders SET total_count = total_count + 1 WHERE id = ?1", rusqlite::params![dest_folder_id]);
                    if !is_read {
                        let _ = conn.execute("UPDATE folders SET unread_count = unread_count + 1 WHERE id = ?1", rusqlite::params![dest_folder_id]);
                    }
                }

                return Ok(());
            }
            ApiType::Imap => {}
            ApiType::Pop3 => return move_mail_locally(&db, &mail_id, &dest_folder_id),
        }
    }

    // A local folder keeps no record of the mailbox the mail came from, and its
    // UID belongs to that original mailbox â€” so there is nothing to MOVE from.
    if source_is_local {
        return Err(LOCAL_FOLDER_NO_SERVER_OP.to_string());
    }

    // Gather info needed for the move (read-only DB access).
    // `uid` is Option<u32> because a prior move/archive may have cleared it locally
    // before the next sync re-learned the new UID. We fall back to a Message-ID
    // search on the server when missing.
    let source_folder_path = source_path;
    let dest_folder_path = dest_path;
    let (account_id, uid_opt, message_id, imap_host, imap_port, email, auth_type, provider) = {
        let conn = db.lock_db();

        let (account_id, uid_opt, message_id): (String, Option<u32>, String) = conn.query_row(
            "SELECT m.account_id, m.uid, COALESCE(m.message_id, '') FROM mails m WHERE m.id = ?1",
            rusqlite::params![mail_id],
            |row| Ok((row.get(0)?, row.get::<_, Option<u32>>(1)?, row.get(2)?)),
        )
        .map_err(|e| format!("Mail not found: {}", e))?;

        let (imap_host, imap_port, email, auth_type, provider): (String, i32, String, String, String) = conn.query_row(
            "SELECT imap_host, imap_port, email, auth_type, provider FROM accounts WHERE id = ?1",
            rusqlite::params![account_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?)),
        )
        .map_err(|e| format!("Account not found: {}", e))?;

        (account_id, uid_opt, message_id, imap_host, imap_port, email, auth_type, provider)
    };

    let credential = credentials::resolve_credential(&account_id, &auth_type, &provider)
        .await
        .map_err(|e| format!("No credentials: {}", e))?;

    let mut session = pool.get_session(&account_id, &imap_host, imap_port as u16, &email, &credential, &auth_type)
        .await
        .map_err(|e| format!("IMAP connection failed: {}", e))?;

    // Resolve UID: prefer the cached value, otherwise search the source folder by Message-ID.
    let resolved_uid = match uid_opt {
        Some(u) => Some(u),
        None if !message_id.is_empty() => {
            match imap::search_uid_by_message_id(&mut session, &source_folder_path, &message_id).await {
                Ok(found) => found,
                Err(e) => {
                    log::warn!("move_mail: UID search by Message-ID failed: {}", e);
                    None
                }
            }
        }
        None => None,
    };

    let uid = match resolved_uid {
        Some(u) => u,
        None => {
            let _ = session.logout().await;
            pool.release(&account_id);
            return Err("Mail UID is not yet synced â€” please wait for the next sync to complete and try again.".to_string());
        }
    };

    let result = imap::move_mail_on_server(&mut session, &source_folder_path, &dest_folder_path, uid, false, false).await;

    match &result {
        Ok(_) => pool.return_session(&account_id, session).await,
        Err(_) => { let _ = session.logout().await; pool.release(&account_id); }
    }

    result.map_err(|e| format!("Failed to move mail on server: {}", e))?;

    // IMAP succeeded â€” delete local copy. Next sync re-inserts with correct UID.
    let conn = db.lock_db();
    let (source_fid, is_read): (String, bool) = conn.query_row(
        "SELECT folder_id, is_read FROM mails WHERE id = ?1",
        rusqlite::params![mail_id],
        |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
    ).unwrap_or_default();
    let _ = conn.execute("DELETE FROM attachments WHERE mail_id = ?1", rusqlite::params![mail_id]);
    conn.execute("DELETE FROM mails WHERE id = ?1", rusqlite::params![mail_id])
        .map_err(|e| e.to_string())?;
    // Update source folder counts (dest will be updated by next sync)
    if !source_fid.is_empty() {
        let _ = conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
        if !is_read {
            let _ = conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
        }
    }

    Ok(())
}

/// Account test in every branch: wrapped around the whole OR, SQLite scans the account instead of using the norm indexes.
pub fn thread_link_filter(n: usize, owner_slot: usize, prefix: &str) -> String {
    let ph = (1..=n).map(|i| format!("?{}", i)).collect::<Vec<_>>().join(", ");
    format!(
        "({p}account_id = ?{a} AND {p}message_id_norm IN ({ph})) \
         OR ({p}account_id = ?{a} AND {p}in_reply_to_norm IN ({ph})) \
         OR ({p}account_id = ?{a} AND {p}thread_id_norm IN ({ph}))",
        p = prefix,
        a = owner_slot,
        ph = ph
    )
}

/// Get all mails in the same thread as the given mail.
/// Thread detection uses message_id, in_reply_to, and references headers.
#[tauri::command(async)]
pub fn get_thread_mails(db: State<'_, Database>, mail_id: String) -> Result<Vec<Mail>, String> {
    let conn = db.read_db();
    get_thread_mails_inner(&conn, &mail_id)
}

/// Command body, separated so integration tests can run it against a fixture DB.
pub fn get_thread_mails_inner(conn: &rusqlite::Connection, mail_id: &str) -> Result<Vec<Mail>, String> {
    fn query_single_mail(conn: &rusqlite::Connection, mail_id: &str) -> Result<Mail, String> {
        conn.query_row(
            &format!("SELECT {} FROM mails WHERE id = ?1", mail_columns("", true)),
            rusqlite::params![mail_id],
            map_mail_row,
        )
        .map_err(|e| format!("Mail not found: {}", e))
    }

    let (message_id, in_reply_to, references, account_id): (Option<String>, Option<String>, Option<String>, String) = conn
        .query_row(
            "SELECT message_id, in_reply_to, thread_id, account_id FROM mails WHERE id = ?1",
            rusqlite::params![mail_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
        )
        .map_err(|e| format!("Mail not found: {}", e))?;

    // Build a list of all related message IDs (always strip angle brackets for consistency)
    let mut related_set: std::collections::HashSet<String> = std::collections::HashSet::new();
    let mut related_ids: Vec<String> = Vec::new();

    fn strip_brackets(s: &str) -> String {
        s.trim().trim_matches(|c| c == '<' || c == '>').to_string()
    }

    if let Some(ref mid) = message_id {
        let clean = strip_brackets(mid);
        if !clean.is_empty() && related_set.insert(clean.clone()) {
            related_ids.push(clean);
        }
    }
    if let Some(ref reply_to) = in_reply_to {
        let clean = strip_brackets(reply_to);
        if !clean.is_empty() && related_set.insert(clean.clone()) {
            related_ids.push(clean);
        }
    }
    // References/thread_id: may contain space-separated message IDs
    if let Some(ref refs) = references {
        for r in refs.split_whitespace() {
            let clean = strip_brackets(r);
            if !clean.is_empty() && related_set.insert(clean.clone()) {
                related_ids.push(clean);
            }
        }
    }

    if related_ids.is_empty() {
        return query_single_mail(conn, mail_id).map(|m| vec![m]);
    }

    // Walk the reference graph outward instead of stopping at the ids the opened
    // mail happens to carry. One hop is enough for a two-message exchange, but a
    // third message only names its immediate parent unless the sender wrote a
    // full References chain — so opening the newest mail of a longer thread lost
    // the one that started it. Bounded on both rounds and width so a malformed
    // chain cannot spin or build an unbounded IN clause.
    const MAX_ROUNDS: usize = 6;
    const MAX_RELATED: usize = 500;

    // One query per account keeps every lookup on the (account_id, …) indexes.
    // The opened mail's account goes first: of a mail lying in two accounts,
    // the dedup below keeps the first copy it sees.
    let mut accounts: Vec<String> = vec![account_id.clone()];
    {
        let mut others = conn.prepare("SELECT id FROM accounts WHERE id != ?1").map_err(|e| e.to_string())?;
        let ids = others
            .query_map(rusqlite::params![account_id], |row| row.get::<_, String>(0))
            .map_err(|e| e.to_string())?
            .collect::<Result<Vec<_>, _>>()
            .map_err(|e| e.to_string())?;
        accounts.extend(ids);
    }

    let mut frontier = related_ids.clone();
    for _ in 0..MAX_ROUNDS {
        if frontier.is_empty() || related_ids.len() >= MAX_RELATED {
            break;
        }
        let step_sql = format!(
            "SELECT COALESCE(message_id, ''), COALESCE(in_reply_to, ''), COALESCE(thread_id, ''), COALESCE(\"references\", '')
               FROM mails
              WHERE {}",
            thread_link_filter(frontier.len(), frontier.len() + 1, "")
        );
        let mut step = conn.prepare(&step_sql).map_err(|e| e.to_string())?;
        let mut rows: Vec<(String, String, String, String)> = Vec::new();
        for account in &accounts {
            let mut step_params: Vec<&dyn rusqlite::ToSql> =
                frontier.iter().map(|s| s as &dyn rusqlite::ToSql).collect();
            step_params.push(account);

            let found = step
                .query_map(step_params.as_slice(), |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, String>(2)?,
                        row.get::<_, String>(3)?,
                    ))
                })
                .map_err(|e| e.to_string())?
                .collect::<Result<Vec<_>, _>>()
                .map_err(|e| e.to_string())?;
            rows.extend(found);
        }

        let mut next: Vec<String> = Vec::new();
        for (mid, irt, tid, refs) in rows {
            // thread_id and references may both hold space-separated chains.
            for token in [mid.as_str(), irt.as_str()]
                .into_iter()
                .chain(tid.split_whitespace())
                .chain(refs.split_whitespace())
            {
                let clean = strip_brackets(token);
                if clean.is_empty() || related_ids.len() >= MAX_RELATED {
                    continue;
                }
                if related_set.insert(clean.clone()) {
                    related_ids.push(clean.clone());
                    next.push(clean);
                }
            }
        }
        frontier = next;
    }

    // Match message_id, in_reply_to, and thread_id, one account at a time, via
    // the bracket-normalized generated columns (indexed — see db/mod.rs). The
    // old REPLACE()-in-WHERE variant full-scanned the table three times per
    // click, plus a full-account GROUP BY to collapse cross-folder duplicates;
    // dedup_mails/dedupe_thread_copies below do that in Rust over the already
    // small thread set instead.
    let cols = mail_columns("m.", true);
    let simple_query = format!(
        "SELECT {cols}
         FROM mails m
         WHERE {}
         ORDER BY m.date ASC",
        thread_link_filter(related_ids.len(), related_ids.len() + 1, "m.")
    );

    let mut stmt = conn.prepare(&simple_query).map_err(|e| e.to_string())?;

    let mut mails: Vec<Mail> = Vec::new();
    for account in &accounts {
        let mut params: Vec<&dyn rusqlite::ToSql> = related_ids.iter().map(|s| s as &dyn rusqlite::ToSql).collect();
        params.push(account);

        let found = stmt
            .query_map(params.as_slice(), map_mail_row)
            .map_err(|e| e.to_string())?
            .collect::<Result<Vec<_>, _>>()
            .map_err(|e| e.to_string())?;
        mails.extend(found);
    }

    // If we found no mails (shouldn't happen), return the single mail
    if mails.is_empty() {
        return query_single_mail(conn, mail_id).map(|m| vec![m]);
    }

    let mut result = dedup_mails(mails, &pop3_account_ids(conn)?);
    // Stable, so of two copies with the same date the opened account's stays ahead.
    result.sort_by(|a, b| a.date.cmp(&b.date));
    let mut result = dedupe_thread_copies(result);

    // Safety net: ensure the clicked mail is always included in the thread.
    // Must run AFTER dedupe_thread_copies so the safety net can't itself be
    // collapsed away by it.
    if !result.iter().any(|m| m.id == mail_id) {
        if let Ok(clicked_mail) = query_single_mail(conn, mail_id) {
            result.push(clicked_mail);
        }
    }

    Ok(result)
}

#[tauri::command]
pub async fn archive_mail(app: tauri::AppHandle, db: State<'_, Database>, mail_id: String) -> Result<(), String> {
    if mail_is_pop3(&db, &mail_id) {
        return pop3_archive_mail(&db, &mail_id);
    }
    if let Some((api_msg_id, account_id)) = get_api_message_id(&db, &mail_id) {
        let (api_type, provider, auth_type) = get_api_type(&db, &account_id);
        match api_type {
            ApiType::Gmail => {
                let archive_folder_id: Option<String> = {
                    let conn = db.lock_db();
                    conn.query_row(
                        "SELECT id FROM folders WHERE account_id = ?1 AND folder_type = 'archive'",
                        rusqlite::params![account_id],
                        |row| row.get(0),
                    ).ok()
                };
                if let Some(ref archive_id) = archive_folder_id {
                    let conn = db.lock_db();
                    let (source_fid, is_read): (String, bool) = conn.query_row(
                        "SELECT folder_id, is_read FROM mails WHERE id = ?1",
                        rusqlite::params![mail_id],
                        |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
                    ).unwrap_or_default();
                    let _ = conn.execute(
                        "UPDATE mails SET folder_id = ?1, uid = NULL WHERE id = ?2",
                        rusqlite::params![archive_id, mail_id],
                    );
                    if !source_fid.is_empty() {
                        let _ = conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
                        if !is_read {
                            let _ = conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
                        }
                    }
                    let _ = conn.execute("UPDATE folders SET total_count = total_count + 1 WHERE id = ?1", rusqlite::params![archive_id]);
                    if !is_read {
                        let _ = conn.execute("UPDATE folders SET unread_count = unread_count + 1 WHERE id = ?1", rusqlite::params![archive_id]);
                    }
                }

                {
                    let conn = db.lock_db();
                    let payload = format!(r#"{{"api_id":"{}"}}"#, api_msg_id);
                    let _ = conn.execute(
                        "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'archive', ?3, 0)",
                        rusqlite::params![account_id, mail_id, payload],
                    );
                }
                let db_path = db.data_dir.join("prudii.db");
                let op_mail_id = mail_id.clone();
                let account_id_for_registry = account_id.clone();
                crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                    if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                        let client = gmail::api::GmailClient::new(&credential);
                        match gmail::messages::archive_message(&client, &api_msg_id).await {
                            Ok(_) => delete_pending_op_bg(&db_path, &op_mail_id, "archive"),
                            Err(e) => log::warn!("Gmail archive failed (queued for retry): {}", e),
                        }
                    }
                });
                return Ok(());
            }
            ApiType::Outlook => {
                let archive_info: Option<(String, String)> = {
                    let conn = db.lock_db();
                    conn.query_row(
                        "SELECT id, path FROM folders WHERE account_id = ?1 AND folder_type = 'archive'",
                        rusqlite::params![account_id],
                        |row| Ok((row.get(0)?, row.get(1)?)),
                    ).ok()
                };

                if let Some((archive_id, archive_path)) = archive_info {
                    {
                        let conn = db.lock_db();
                        let (source_fid, is_read): (String, bool) = conn.query_row(
                            "SELECT folder_id, is_read FROM mails WHERE id = ?1",
                            rusqlite::params![mail_id],
                            |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
                        ).unwrap_or_default();
                        let _ = conn.execute(
                            "UPDATE mails SET folder_id = ?1, uid = NULL WHERE id = ?2",
                            rusqlite::params![archive_id, mail_id],
                        );
                        if !source_fid.is_empty() {
                            let _ = conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
                            if !is_read {
                                let _ = conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
                            }
                        }
                        let _ = conn.execute("UPDATE folders SET total_count = total_count + 1 WHERE id = ?1", rusqlite::params![archive_id]);
                        if !is_read {
                            let _ = conn.execute("UPDATE folders SET unread_count = unread_count + 1 WHERE id = ?1", rusqlite::params![archive_id]);
                        }
                    }

                    {
                        let internet_id = get_internet_id_escaped(&db, &mail_id);
                        let conn = db.lock_db();
                        let payload = format!(
                            r#"{{"api_id":"{}","dest_folder":"{}","internet_id":"{}"}}"#,
                            api_msg_id, archive_path.replace('\\', "\\\\").replace('"', "\\\""), internet_id
                        );
                        let _ = conn.execute(
                            "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'archive', ?3, 0)",
                            rusqlite::params![account_id, mail_id, payload],
                        );
                    }
                    let db_path = db.data_dir.join("prudii.db");
                    let op_mail_id = mail_id.clone();
                    let account_id_for_registry = account_id.clone();
                    crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                        if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                            let client = outlook::api::OutlookClient::new(&credential);
                            match outlook::messages::archive_message(&client, &api_msg_id, &archive_path).await {
                                Ok(new_id) => {
                                    // Graph IDs change on move â€” persist the new one
                                    update_mail_message_id_bg(&db_path, &op_mail_id, &new_id);
                                    delete_pending_op_bg(&db_path, &op_mail_id, "archive");
                                }
                                Err(e) => log::warn!("Outlook archive failed (queued for retry): {}", e),
                            }
                        }
                    });
                }
                return Ok(());
            }
            ApiType::Imap => {}
            ApiType::Pop3 => return pop3_archive_mail(&db, &mail_id),
        }
    }

    // IMAP only: a local folder's `path` is a display name, never a mailbox â€” it
    // must not reach the server as the archive MOVE's source. Gmail and Outlook
    // addressed the message by its API id above and already returned.
    if mail_is_in_local_folder(&db, &mail_id) {
        return Err(LOCAL_FOLDER_NO_SERVER_OP.to_string());
    }

    // Read all info needed from DB.
    // `uid` may be NULL locally if a previous move cleared it before the next sync
    // re-learned the new UID â€” keep it optional and resolve via Message-ID later.
    let (account_id, source_folder_path, archive_folder_id, archive_folder_path, uid_opt, message_id, imap_host, imap_port, email, auth_type, provider) = {
        let conn = db.lock_db();

        let (account_id, source_folder_path, uid_opt, message_id): (String, String, Option<u32>, String) = conn.query_row(
            "SELECT m.account_id, f.path, m.uid, COALESCE(m.message_id, '') FROM mails m JOIN folders f ON m.folder_id = f.id WHERE m.id = ?1",
            rusqlite::params![mail_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get::<_, Option<u32>>(2)?, row.get(3)?)),
        )
        .map_err(|e| format!("Mail not found: {}", e))?;

        let (archive_folder_id, archive_folder_path): (String, String) = conn
            .query_row(
                "SELECT id, path FROM folders WHERE account_id = ?1 AND folder_type = 'archive'",
                rusqlite::params![account_id],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .map_err(|_| "No archive folder found for this account".to_string())?;

        let (imap_host, imap_port, email, auth_type, provider): (String, i32, String, String, String) = conn.query_row(
            "SELECT imap_host, imap_port, email, auth_type, provider FROM accounts WHERE id = ?1",
            rusqlite::params![account_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?)),
        )
        .map_err(|e| format!("Account not found: {}", e))?;

        (account_id, source_folder_path, archive_folder_id, archive_folder_path, uid_opt, message_id, imap_host, imap_port, email, auth_type, provider)
    };

    // If the local UID is missing (cleared by a previous move that hasn't fully synced),
    // refuse early so we don't queue a pending op without a usable UID. The user can
    // retry once the next sync has populated the row.
    let uid = match uid_opt {
        Some(u) => u,
        None => {
            if !message_id.is_empty() {
                log::info!("archive_mail: uid is NULL for mail {} (message_id={}) â€” waiting for sync", mail_id, message_id);
            }
            return Err("Mail UID is not yet synced â€” please wait for the next sync to complete and try again.".to_string());
        }
    };

    {
        let conn = db.lock_db();
        let (source_fid, is_read): (String, bool) = conn.query_row(
            "SELECT folder_id, is_read FROM mails WHERE id = ?1",
            rusqlite::params![mail_id],
            |row| Ok((row.get(0)?, row.get::<_, i32>(1)? != 0)),
        ).unwrap_or_default();
        conn.execute(
            "UPDATE mails SET folder_id = ?1, uid = NULL WHERE id = ?2",
            rusqlite::params![archive_folder_id, mail_id],
        ).map_err(|e| e.to_string())?;
        if !source_fid.is_empty() {
            let _ = conn.execute("UPDATE folders SET total_count = MAX(0, total_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
            if !is_read {
                let _ = conn.execute("UPDATE folders SET unread_count = MAX(0, unread_count - 1) WHERE id = ?1", rusqlite::params![source_fid]);
            }
        }
        let _ = conn.execute("UPDATE folders SET total_count = total_count + 1 WHERE id = ?1", rusqlite::params![archive_folder_id]);
        if !is_read {
            let _ = conn.execute("UPDATE folders SET unread_count = unread_count + 1 WHERE id = ?1", rusqlite::params![archive_folder_id]);
        }
    }

    {
        let is_gmail_imap = imap_host.contains("gmail.com") || imap_host.contains("googlemail.com");
        let payload = format!(
            r#"{{"uid":{},"source_folder":"{}","dest_folder":"{}","is_gmail":{}}}"#,
            uid,
            source_folder_path.replace('\\', "\\\\").replace('"', "\\\""),
            archive_folder_path.replace('\\', "\\\\").replace('"', "\\\""),
            is_gmail_imap,
        );
        let conn = db.lock_db();
        let _ = conn.execute(
            "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'archive', ?3, 0)",
            rusqlite::params![account_id, mail_id, payload],
        );
    }
    let db_path = db.data_dir.join("prudii.db");
    let op_mail_id = mail_id.clone();

    let app = app.clone();
    let account_id_for_registry = account_id.clone();
    let running = super::sync::claim_pending_op(&mail_id, "archive");
    crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
        let Some(_running) = running else { return };
        let pool = app.state::<ImapPool>();
        let credential = match credentials::resolve_credential(&account_id, &auth_type, &provider).await {
            Ok(p) => p,
            Err(e) => { log::error!("Archive: no credentials: {}", e); return; }
        };

        let mut session = match pool.get_session(&account_id, &imap_host, imap_port as u16, &email, &credential, &auth_type).await {
            Ok(s) => s,
            Err(e) => { log::error!("Archive: IMAP connection failed: {}", e); return; }
        };

        // Gmail: mails are already in All Mail, so archiving = just remove from Inbox (skip copy)
        let is_gmail = imap_host.contains("gmail.com") || imap_host.contains("googlemail.com");
        let skip_copy = is_gmail && source_folder_path.eq_ignore_ascii_case("INBOX");

        let result = imap::move_mail_on_server(&mut session, &source_folder_path, &archive_folder_path, uid, skip_copy, false).await;

        match &result {
            Ok(_) => {
                pool.return_session(&account_id, session).await;
                delete_pending_op_bg(&db_path, &op_mail_id, "archive");
            }
            Err(e) => {
                log::error!("Archive: IMAP failed (queued for retry): {}", e);
                let _ = session.logout().await;
                pool.release(&account_id);
            }
        }
    });

    Ok(())
}

/// Set color flags on a mail. flags is a list of color names (e.g., ["red", "blue"])
#[tauri::command(async)]
pub fn set_mail_flags(db: State<'_, Database>, mail_id: String, flags: Vec<String>) -> Result<Vec<String>, String> {
    let conn = db.lock_db();
    let flags_str = flags.join(",");

    conn.execute(
        "UPDATE mails SET flags = ?1 WHERE id = ?2",
        rusqlite::params![flags_str, mail_id],
    )
    .map_err(|e| e.to_string())?;

    Ok(flags)
}

#[tauri::command(async)]
pub fn toggle_mail_flag(db: State<'_, Database>, mail_id: String, flag: String) -> Result<Vec<String>, String> {
    let conn = db.lock_db();

    let current_flags: String = conn
        .query_row(
            "SELECT COALESCE(flags, '') FROM mails WHERE id = ?1",
            rusqlite::params![mail_id],
            |row| row.get(0),
        )
        .map_err(|e| format!("Mail not found: {}", e))?;

    let mut flags: Vec<String> = parse_flags(&current_flags);

    if flags.contains(&flag) {
        flags.retain(|f| f != &flag);
    } else {
        flags.push(flag);
    }

    let flags_str = flags.join(",");
    conn.execute(
        "UPDATE mails SET flags = ?1 WHERE id = ?2",
        rusqlite::params![flags_str, mail_id],
    )
    .map_err(|e| e.to_string())?;

    Ok(flags)
}

/// List all mails across all accounts for a given folder type (inbox, sent, trash, etc.)
#[tauri::command(async)]
pub fn list_combined_folder_mails(db: State<'_, Database>, folder_type: String, limit: Option<u32>, offset: Option<u32>, folder_filter: Option<String>, sort: Option<String>) -> Result<Vec<Mail>, String> {
    super::catch_panic(|| {
    let limit = limit.unwrap_or(500).min(2000);
    let offset = offset.unwrap_or(0);
    let extra = filter_clause(&folder_filter, "m.");
    let conn = db.read_db();
    let cols = mail_columns("m.", false);
    let sql = format!("SELECT {cols}
             FROM mails m
             JOIN folders f ON m.folder_id = f.id
             WHERE f.folder_type = ?1 AND (m.snoozed_until IS NULL OR m.snoozed_until = '' OR m.snoozed_until <= datetime('now')){}
             ORDER BY {}
             LIMIT ?2 OFFSET ?3", extra, crate::db::mail_sort::order_clause(sort.as_deref(), "m.", true));
    let mut stmt = conn
        .prepare(&sql)
        .map_err(|e| e.to_string())?;

    let mails = stmt
        .query_map(rusqlite::params![folder_type, limit, offset], map_mail_row)
        .map_err(|e| e.to_string())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| e.to_string())?;

    Ok(dedup_mails(mails, &pop3_account_ids(&conn)?))
    })
}

/// Count mails in a specific folder (from DB, not metadata)
#[tauri::command(async)]
pub fn count_folder_mails(db: State<'_, Database>, folder_id: String) -> Result<u32, String> {
    super::catch_panic(|| {
        let conn = db.read_db();
        let count: u32 = conn
            .query_row(
                "SELECT COUNT(*) FROM mails WHERE folder_id = ?1",
                rusqlite::params![folder_id],
                |row| row.get(0),
            )
            .map_err(|e| e.to_string())?;
        Ok(count)
    })
}

/// Total number of locally indexed mails (optionally scoped to one account).
/// Used by the search empty state to show how many mails were searched.
#[tauri::command(async)]
pub fn count_searchable_mails(db: State<'_, Database>, account_id: Option<String>) -> Result<u32, String> {
    super::catch_panic(|| {
        let conn = db.read_db();
        let count: u32 = match account_id {
            Some(aid) => conn.query_row(
                "SELECT COUNT(*) FROM mails WHERE account_id = ?1",
                rusqlite::params![aid],
                |row| row.get(0),
            ),
            None => conn.query_row("SELECT COUNT(*) FROM mails", [], |row| row.get(0)),
        }
        .map_err(|e| e.to_string())?;
        Ok(count)
    })
}

/// Empty trash folder - permanently delete all mails in trash (local + server)
#[tauri::command]
pub async fn empty_trash(app: tauri::AppHandle, db: State<'_, Database>, account_id: String) -> Result<u32, String> {
    empty_folder_by_type(app, db, account_id, "trash").await
}

/// Empty spam folder - permanently delete all mails in spam (local + server)
#[tauri::command]
pub async fn empty_spam(app: tauri::AppHandle, db: State<'_, Database>, account_id: String) -> Result<u32, String> {
    empty_folder_by_type(app, db, account_id, "spam").await
}

/// Count mails across all accounts for a given folder type (trash, spam, etc.)
#[tauri::command(async)]
pub fn count_combined_folder_mails(db: State<'_, Database>, folder_type: String) -> Result<u32, String> {
    super::catch_panic(|| {
        let conn = db.read_db();
        let count: u32 = conn
            .query_row(
                "SELECT COUNT(*) FROM mails m JOIN folders f ON m.folder_id = f.id WHERE f.folder_type = ?1",
                rusqlite::params![folder_type],
                |row| row.get(0),
            )
            .map_err(|e| e.to_string())?;
        Ok(count)
    })
}

#[tauri::command]
pub async fn empty_all_trash(app: tauri::AppHandle, db: State<'_, Database>) -> Result<u32, String> {
    empty_all_by_type(app, db, "trash").await
}

#[tauri::command]
pub async fn empty_all_spam(app: tauri::AppHandle, db: State<'_, Database>) -> Result<u32, String> {
    empty_all_by_type(app, db, "spam").await
}

async fn empty_all_by_type(app: tauri::AppHandle, db: State<'_, Database>, folder_type: &str) -> Result<u32, String> {
    use tauri::Manager;
    let account_ids: Vec<String> = {
        let conn = db.lock_db();
        let mut stmt = conn.prepare("SELECT id FROM accounts").map_err(|e| e.to_string())?;
        let ids = stmt.query_map([], |row| row.get(0))
            .map_err(|e| e.to_string())?
            .filter_map(|r| r.ok())
            .collect();
        ids
    };

    let mut total = 0u32;
    for account_id in account_ids {
        let db_state: State<'_, Database> = app.state();
        match empty_folder_by_type(app.clone(), db_state, account_id, folder_type).await {
            Ok(count) => total += count,
            Err(e) => log::warn!("empty_all_{} skipped account: {}", folder_type, e),
        }
    }
    Ok(total)
}

/// Domains of all contacts, for the compose window's typo check on recipient domains.
#[tauri::command(async)]
pub fn contact_domains(db: State<'_, Database>) -> Result<Vec<crate::models::ContactDomain>, String> {
    let conn = db.lock_db();
    crate::contacts::contact_domains(&conn).map_err(|e| e.to_string())
}

/// Search contacts by name or email from previously seen senders/recipients.
/// Returns up to 8 matches sorted by frequency.
#[tauri::command(async)]
pub fn search_contacts(
    db: State<'_, Database>,
    query: String,
    account_id: Option<String>,
) -> Result<Vec<Contact>, String> {
    if query.len() < 2 || query.len() > 100 {
        return Ok(Vec::new());
    }

    let conn = db.lock_db();

    // Queries the incrementally-maintained contacts table (see contacts.rs).
    // The old version LIKE-scanned the whole mails table plus two json_each
    // expansions on every keystroke, freezing the app while typing a recipient.
    let sql = if account_id.is_some() {
        "SELECT email, name, frequency FROM contacts
         WHERE account_id = ?2
           AND (email LIKE '%' || ?1 || '%' OR name LIKE '%' || ?1 || '%')
         ORDER BY frequency DESC
         LIMIT 8"
    } else {
        "SELECT email, MAX(name), SUM(frequency) as total_freq FROM contacts
         WHERE (email LIKE '%' || ?1 || '%' OR name LIKE '%' || ?1 || '%')
         GROUP BY email
         ORDER BY total_freq DESC
         LIMIT 8"
    };

    let mut stmt = conn.prepare(sql).map_err(|e| e.to_string())?;

    let contacts = if let Some(ref acc_id) = account_id {
        stmt.query_map(rusqlite::params![query, acc_id], |row| {
            Ok(Contact {
                email: row.get(0)?,
                name: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
                frequency: row.get(2)?,
            })
        })
        .map_err(|e| e.to_string())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| e.to_string())?
    } else {
        stmt.query_map(rusqlite::params![query], |row| {
            Ok(Contact {
                email: row.get(0)?,
                name: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
                frequency: row.get(2)?,
            })
        })
        .map_err(|e| e.to_string())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| e.to_string())?
    };

    Ok(contacts)
}

async fn empty_folder_by_type(app: tauri::AppHandle, db: State<'_, Database>, account_id: String, folder_type: &str) -> Result<u32, String> {
    let (api_type, provider, auth_type) = get_api_type(&db, &account_id);
    match api_type {
        ApiType::Gmail | ApiType::Outlook => {
            let folder_info: Option<String> = {
                let conn = db.lock_db();
                conn.query_row(
                    "SELECT id FROM folders WHERE account_id = ?1 AND folder_type = ?2",
                    rusqlite::params![account_id, folder_type],
                    |row| row.get(0),
                ).ok()
            };

            let folder_id = folder_info.ok_or_else(|| format!("No {} folder found", folder_type))?;

            let mails: Vec<(String, String)> = {
                let conn = db.lock_db();
                let mut stmt = conn.prepare("SELECT id, COALESCE(message_id, '') FROM mails WHERE folder_id = ?1")
                    .map_err(|e| e.to_string())?;
                let result: Vec<(String, String)> = stmt.query_map(rusqlite::params![folder_id], |row| Ok((row.get(0)?, row.get(1)?)))
                    .map_err(|e| e.to_string())?
                    .filter_map(|r| r.ok())
                    .collect();
                result
            };

            if mails.is_empty() {
                return Ok(0);
            }

            let count = mails.len() as u32;

            let data_dir = db.data_dir.clone();
            {
                let conn = db.lock_db();
                let _ = conn.execute_batch("BEGIN");
                let _ = conn.execute("DELETE FROM attachments WHERE mail_id IN (SELECT id FROM mails WHERE folder_id = ?1)", rusqlite::params![folder_id]);
                let _ = conn.execute("DELETE FROM mails WHERE folder_id = ?1", rusqlite::params![folder_id]);
                let _ = conn.execute("UPDATE folders SET unread_count = 0, total_count = 0 WHERE id = ?1", rusqlite::params![folder_id]);
                let _ = conn.execute_batch("COMMIT");
            }

            let mail_ids: Vec<String> = mails.iter().map(|(id, _)| id.clone()).collect();
            tokio::spawn(async move {
                for mid in &mail_ids {
                    if let Some(dir) = crate::safe_path::mail_attachment_dir(&data_dir, mid) {
                        let _ = tokio::fs::remove_dir_all(dir).await;
                    }
                }
            });

            let api_ids: Vec<String> = mails.into_iter()
                .filter(|(_, gid)| !gid.is_empty())
                .map(|(_, gid)| gid)
                .collect();
            let account_id_clone = account_id.clone();
            let is_gmail = matches!(api_type, ApiType::Gmail);
            let account_id_for_registry = account_id.clone();
            crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                if let Ok(credential) = credentials::resolve_credential(&account_id_clone, &auth_type, &provider).await {
                    if is_gmail {
                        let client = gmail::api::GmailClient::new(&credential);
                        for chunk in api_ids.chunks(gmail::api::BATCH_DELETE_MAX) {
                            match client.batch_delete_messages(chunk).await {
                                Ok(()) => log::info!("EmptyFolder: deleted {} Gmail mails on the server", chunk.len()),
                                Err(e) => {
                                    log::warn!("Gmail batch delete of {} mails failed, deleting one by one: {:#}", chunk.len(), e);
                                    for msg_id in chunk {
                                        if let Err(e) = client.delete_message(msg_id).await {
                                            log::warn!("Gmail delete {} failed: {:#}", msg_id, e);
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        let client = outlook::api::OutlookClient::new(&credential);
                        for msg_id in &api_ids {
                            if let Err(e) = client.delete_message(msg_id).await {
                                log::warn!("Outlook delete {} failed: {}", msg_id, e);
                            }
                        }
                    }
                }
            });

            return Ok(count);
        }
        ApiType::Imap => {}
        ApiType::Pop3 => {
            let removed = pop3_empty_folder(&db, &account_id, folder_type)?;
            crate::commands::sync::sync_after_pop3_delete(&app, &db, &account_id);
            return Ok(removed);
        }
    }

    let folder_info: Option<(String, String)> = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT id, path FROM folders WHERE account_id = ?1 AND folder_type = ?2",
            rusqlite::params![account_id, folder_type],
            |row| Ok((row.get(0)?, row.get(1)?)),
        ).ok()
    };

    let (folder_id, folder_path) = folder_info
        .ok_or_else(|| format!("No {} folder found", folder_type))?;

    // Collect mail IDs for attachment file cleanup
    let mail_ids: Vec<String> = {
        let conn = db.lock_db();
        let mut stmt = conn.prepare("SELECT id FROM mails WHERE folder_id = ?1")
            .map_err(|e| e.to_string())?;
        let ids: Vec<String> = stmt.query_map(rusqlite::params![folder_id], |row| row.get(0))
            .map_err(|e| e.to_string())?
            .filter_map(|r| r.ok())
            .collect();
        ids
    };

    if mail_ids.is_empty() {
        return Ok(0);
    }

    // Delete locally FIRST in a transaction (attachments + mails; FTS follows via trigger)
    let deleted_count: usize = {
        let conn = db.lock_db();
        conn.execute_batch("BEGIN").map_err(|e| e.to_string())?;

        let result = (|| -> Result<usize, rusqlite::Error> {
            conn.execute(
                "DELETE FROM attachments WHERE mail_id IN (SELECT id FROM mails WHERE folder_id = ?1)",
                rusqlite::params![folder_id],
            )?;
            let count = conn.execute(
                "DELETE FROM mails WHERE folder_id = ?1",
                rusqlite::params![folder_id],
            )?;
            conn.execute(
                "UPDATE folders SET unread_count = 0, total_count = 0 WHERE id = ?1",
                rusqlite::params![folder_id],
            )?;
            Ok(count)
        })();

        match result {
            Ok(count) => {
                let _ = conn.execute_batch("COMMIT");
                let data_dir = db.data_dir.clone();
                let mail_ids_clone = mail_ids;
                tokio::spawn(async move {
                    for mid in &mail_ids_clone {
                        if let Some(dir) = crate::safe_path::mail_attachment_dir(&data_dir, mid) {
                            let _ = tokio::fs::remove_dir_all(dir).await;
                        }
                    }
                });
                count
            }
            Err(e) => {
                log::error!("Failed to empty folder locally: {}", e);
                let _ = conn.execute_batch("ROLLBACK");
                return Err(format!("Failed to delete locally: {}", e));
            }
        }
    };

    let account_info: Option<(String, i32, String, String, String)> = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT imap_host, imap_port, email, auth_type, provider FROM accounts WHERE id = ?1",
            rusqlite::params![account_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?)),
        ).ok()
    };

    if let Some((imap_host, imap_port, email, auth_type, provider)) = account_info {
        let app = app.clone();
        let account_id_for_registry = account_id.clone();
        crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
            let credential = match crate::credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                Ok(c) => c,
                Err(e) => { log::error!("EmptyFolder: no credentials: {}", e); return; }
            };
            let pool = app.state::<ImapPool>();
            let (mut session, _in_use_guard) = match pool.get_session_guarded(&account_id, &imap_host, imap_port as u16, &email, &credential, &auth_type).await {
                Ok(s) => s,
                Err(e) => { log::error!("EmptyFolder: IMAP connection failed: {}", e); return; }
            };

            // Bounded so a dead connection cannot pin the pool slot.
            let result = tokio::time::timeout(
                std::time::Duration::from_secs(180),
                crate::imap::empty_folder_on_server(&mut session, &folder_path),
            )
            .await;
            match &result {
                Ok(Ok(_)) => {
                    log::info!("EmptyFolder: server folder '{}' emptied", folder_path);
                    pool.return_session(&account_id, session).await;
                }
                Ok(Err(e)) => {
                    log::error!("EmptyFolder: IMAP failed: {}", e);
                    let _ = session.logout().await;
                    pool.release(&account_id);
                }
                Err(_) => {
                    log::error!(
                        "EmptyFolder: server expunge for '{}' timed out after 180s, dropping connection",
                        folder_path
                    );
                    // Session state is unknown mid-command â€” drop without logout.
                    drop(session);
                    pool.release(&account_id);
                }
            }
        });
    }

    Ok(deleted_count as u32)
}

/// Prevents duplicate folder prefetches
static PREFETCHING_FOLDERS: std::sync::LazyLock<Mutex<HashSet<String>>> =
    std::sync::LazyLock::new(|| Mutex::new(HashSet::new()));

/// Background-prefetch bodies for the most recent mails in a folder.
/// Called by frontend when user navigates to a folder â€” fire-and-forget.
/// Bodies are cached in DB so subsequent clicks load instantly.
#[tauri::command]
pub async fn prefetch_folder(
    app: tauri::AppHandle,
    folder_id: String,
) -> Result<(), String> {
    // Atomic check-and-claim of the per-folder prefetch lock.
    {
        let mut prefetching = PREFETCHING_FOLDERS.lock().unwrap_or_else(|e| e.into_inner());
        if prefetching.contains(&folder_id) {
            return Ok(());
        }
        prefetching.insert(folder_id.clone());
    }

    // Look up folder path + account_id once, before spawning.
    let folder_info: Option<(String, String)> = {
        use tauri::Manager;
        let db = app.state::<Database>();
        let conn = db.lock_db();
        conn.query_row(
            "SELECT path, account_id FROM folders WHERE id = ?1",
            rusqlite::params![folder_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .ok()
    };

    let Some((folder_path, account_id_for_registry)) = folder_info else {
        // Folder vanished â€” release the claim and bail.
        let mut p = PREFETCHING_FOLDERS.lock().unwrap_or_else(|e| e.into_inner());
        p.remove(&folder_id);
        return Ok(());
    };

    let account_id_for_spawn = account_id_for_registry.clone();
    // Construct guard outside the future so it fires even if the future is
    // dropped before its first poll (immediate abort_account race).
    let prefetch_guard = crate::cleanup_guard::SetGuard::new(&PREFETCHING_FOLDERS, folder_id.clone());
    crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
        let _prefetch_guard = prefetch_guard;
        use tauri::Manager;

        let db = app.state::<Database>();
        let pool = app.state::<ImapPool>();
        let account_id = account_id_for_spawn;

        // API accounts (Gmail/Outlook) don't use IMAP prefetch â€” bodies fetched on-demand
        {
            let (api_type, _, _) = get_api_type(&db, &account_id);
            match api_type {
                ApiType::Gmail | ApiType::Outlook | ApiType::Pop3 => return,
                ApiType::Imap => {}
            }
        }

        let mails_to_prefetch: Vec<(String, u32)> = {
            let conn = db.lock_db();
            conn.prepare(
                "SELECT id, uid FROM mails WHERE folder_id = ?1 AND body_text = '' AND body_html = '' AND uid IS NOT NULL ORDER BY date DESC LIMIT 100",
            )
            .ok()
            .and_then(|mut stmt| {
                stmt.query_map(rusqlite::params![folder_id], |row| {
                    Ok((row.get::<_, String>(0)?, row.get::<_, u32>(1)?))
                })
                .ok()
                .map(|rows| rows.filter_map(|r| r.ok()).collect::<Vec<_>>())
            })
            .unwrap_or_default()
        };

        if mails_to_prefetch.is_empty() {
            log::info!("prefetch_folder '{}': all bodies cached, nothing to do", folder_path);
            return;
        }

        let creds: Option<(String, i32, String, String, String)> = {
            let conn = db.lock_db();
            conn.query_row(
                "SELECT imap_host, imap_port, email, auth_type, provider FROM accounts WHERE id = ?1",
                rusqlite::params![account_id],
                |row| Ok((row.get::<_, String>(0)?, row.get::<_, i32>(1)?, row.get::<_, String>(2)?, row.get::<_, String>(3)?, row.get::<_, String>(4)?)),
            )
            .ok()
        };

        let Some((imap_host, imap_port, email, auth_type, provider)) = creds else {
            return;
        };

        let credential = match crate::credentials::resolve_credential(&account_id, &auth_type, &provider).await {
            Ok(c) => c,
            Err(e) => {
                log::warn!("prefetch_folder: credential resolution failed: {}", e);
                return;
            }
        };

        log::info!(
            "prefetch_folder '{}': starting background fetch for {} mails",
            folder_path,
            mails_to_prefetch.len()
        );

        // Guarded variant: in_use slot auto-releases on cancellation.
        let session_result = pool
            .get_session_with_folder_guarded(
                &account_id,
                &imap_host,
                imap_port as u16,
                &email,
                &credential,
                &auth_type,
            )
            .await;

        let (mut session, _pool_folder, _in_use_guard) = match session_result {
            Ok(r) => r,
            Err(e) => {
                log::warn!("prefetch_folder: connection failed: {}", e);
                return;
            }
        };

        match imap::backfill_folder_bodies(
            &mut session,
            &folder_path,
            &mails_to_prefetch,
            &db,
            &app,
            None,
        )
        .await
        {
            Ok(count) => {
                log::info!("prefetch_folder '{}': {} bodies fetched", folder_path, count);
                pool.return_session_in_folder(&account_id, session, folder_path)
                    .await;
            }
            Err(e) => {
                log::warn!("prefetch_folder '{}': failed: {}", folder_path, e);
                let _ = session.logout().await;
                pool.release(&account_id);
            }
        }
    });

    Ok(())
}

/// Batch update multiple mails at once.
/// Actions: "trash", "archive", "mark_read", "mark_unread", "star", "unstar"
/// Local DB is updated first, then server sync happens in background.
/// Gmail: single batchModify API call per account (avoids 429 rate limiting).
/// Outlook: serialized calls with 200ms delay between each.
#[tauri::command]
pub async fn batch_update_mails(
    app: tauri::AppHandle,
    db: State<'_, Database>,
    mail_ids: Vec<String>,
    action: String,
) -> Result<(), String> {
    if mail_ids.is_empty() {
        return Ok(());
    }

    log::info!("batch_update_mails: action={}, count={}", action, mail_ids.len());

    match action.as_str() {
        "mark_read" | "mark_unread" => {
            let is_read = action == "mark_read";
            {
                let conn = db.lock_db();
                let _ = conn.execute_batch("BEGIN");
                for mail_id in &mail_ids {
                    let _ = conn.execute(
                        "UPDATE mails SET is_read = ?1 WHERE id = ?2",
                        rusqlite::params![is_read as i32, mail_id],
                    );
                }
                // Recalculate unread counts for affected folders
                let folder_ids: HashSet<String> = mail_ids.iter().filter_map(|mid| {
                    conn.query_row(
                        "SELECT folder_id FROM mails WHERE id = ?1",
                        rusqlite::params![mid],
                        |row| row.get::<_, String>(0),
                    ).ok()
                }).collect();
                for folder_id in &folder_ids {
                    let _ = conn.execute(
                        "UPDATE folders SET unread_count = (SELECT COUNT(*) FROM mails WHERE folder_id = ?1 AND is_read = 0) WHERE id = ?1",
                        rusqlite::params![folder_id],
                    );
                }
                let _ = conn.execute_batch("COMMIT");
            }
            // Queue pending ops + group by account for batched server sync
            let mut gmail_batches: HashMap<String, (String, String, Vec<String>)> = HashMap::new();
            let mut outlook_batches: HashMap<String, (String, String, Vec<String>)> = HashMap::new();

            for mail_id in &mail_ids {
                if let Some((api_msg_id, account_id)) = get_api_message_id(&db, mail_id) {
                    let (api_type, provider, auth_type) = get_api_type(&db, &account_id);
                    if matches!(api_type, ApiType::Pop3) {
                        continue;
                    }

                    // Queue pending op for every mail (including IMAP)
                    let payload = format!(
                        r#"{{"value":{},"api_id":"{}","internet_id":"{}"}}"#,
                        is_read, api_msg_id, get_internet_id_escaped(&db, mail_id)
                    );
                    {
                        let conn = db.lock_db();
                        let _ = conn.execute(
                            "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'set_read', ?3, 0)",
                            rusqlite::params![account_id, mail_id, payload],
                        );
                    }

                    match api_type {
                        ApiType::Gmail => {
                            gmail_batches.entry(account_id).or_insert_with(|| (provider, auth_type, Vec::new())).2.push(api_msg_id);
                        }
                        ApiType::Outlook => {
                            outlook_batches.entry(account_id).or_insert_with(|| (provider, auth_type, Vec::new())).2.push(api_msg_id);
                        }
                        ApiType::Imap => {
                            // IMAP pending ops will be processed at next sync
                        }
                        ApiType::Pop3 => {}
                    }
                }
            }

            let db_path = db.data_dir.join("prudii.db");

            // Gmail: single batchModify call per account
            for (account_id, (provider, auth_type, msg_ids)) in gmail_batches {
                let db_path = db_path.clone();
                let mail_ids_clone: Vec<String> = mail_ids.clone();
                let account_id_for_registry = account_id.clone();
                crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                    if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                        let client = gmail::api::GmailClient::new(&credential);
                        let refs: Vec<&str> = msg_ids.iter().map(|s| s.as_str()).collect();
                        if gmail::messages::batch_set_read(&client, &refs, is_read).await.is_ok() {
                            for mid in &mail_ids_clone {
                                delete_pending_op_bg(&db_path, mid, "set_read");
                            }
                        }
                    }
                });
            }

            // Outlook: serialized calls with delay
            for (account_id, (provider, auth_type, msg_ids)) in outlook_batches {
                let db_path = db_path.clone();
                let mail_ids_clone: Vec<String> = mail_ids.clone();
                let account_id_for_registry = account_id.clone();
                crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                    if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                        let client = outlook::api::OutlookClient::new(&credential);
                        let mut all_ok = true;
                        for msg_id in &msg_ids {
                            if outlook::messages::toggle_read(&client, msg_id, !is_read).await.is_err() {
                                all_ok = false;
                            }
                            tokio::time::sleep(std::time::Duration::from_millis(200)).await;
                        }
                        if all_ok {
                            for mid in &mail_ids_clone {
                                delete_pending_op_bg(&db_path, mid, "set_read");
                            }
                        }
                    }
                });
            }
        }
        "star" | "unstar" => {
            let starred = action == "star";
            {
                let conn = db.lock_db();
                let _ = conn.execute_batch("BEGIN");
                for mail_id in &mail_ids {
                    let _ = conn.execute(
                        "UPDATE mails SET is_starred = ?1 WHERE id = ?2",
                        rusqlite::params![starred as i32, mail_id],
                    );
                }
                let _ = conn.execute_batch("COMMIT");
            }
            // Queue pending ops + group by account for batched server sync
            let mut gmail_batches: HashMap<String, (String, String, Vec<String>)> = HashMap::new();
            let mut outlook_batches: HashMap<String, (String, String, Vec<String>)> = HashMap::new();

            for mail_id in &mail_ids {
                if let Some((api_msg_id, account_id)) = get_api_message_id(&db, mail_id) {
                    let (api_type, provider, auth_type) = get_api_type(&db, &account_id);
                    if matches!(api_type, ApiType::Pop3) {
                        continue;
                    }

                    let payload = format!(
                        r#"{{"value":{},"api_id":"{}","internet_id":"{}"}}"#,
                        starred, api_msg_id, get_internet_id_escaped(&db, mail_id)
                    );
                    {
                        let conn = db.lock_db();
                        let _ = conn.execute(
                            "INSERT OR REPLACE INTO pending_ops (account_id, mail_id, op_type, payload, retry_count) VALUES (?1, ?2, 'set_star', ?3, 0)",
                            rusqlite::params![account_id, mail_id, payload],
                        );
                    }

                    match api_type {
                        ApiType::Gmail => {
                            gmail_batches.entry(account_id).or_insert_with(|| (provider, auth_type, Vec::new())).2.push(api_msg_id);
                        }
                        ApiType::Outlook => {
                            outlook_batches.entry(account_id).or_insert_with(|| (provider, auth_type, Vec::new())).2.push(api_msg_id);
                        }
                        ApiType::Imap => {
                            // IMAP pending ops will be processed at next sync
                        }
                        ApiType::Pop3 => {}
                    }
                }
            }

            let db_path = db.data_dir.join("prudii.db");

            // Gmail: single batchModify call per account
            for (account_id, (provider, auth_type, msg_ids)) in gmail_batches {
                let db_path = db_path.clone();
                let mail_ids_clone: Vec<String> = mail_ids.clone();
                let account_id_for_registry = account_id.clone();
                crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                    if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                        let client = gmail::api::GmailClient::new(&credential);
                        let refs: Vec<&str> = msg_ids.iter().map(|s| s.as_str()).collect();
                        if gmail::messages::batch_set_star(&client, &refs, starred).await.is_ok() {
                            for mid in &mail_ids_clone {
                                delete_pending_op_bg(&db_path, mid, "set_star");
                            }
                        }
                    }
                });
            }

            // Outlook: serialized calls with delay
            for (account_id, (provider, auth_type, msg_ids)) in outlook_batches {
                let db_path = db_path.clone();
                let mail_ids_clone: Vec<String> = mail_ids.clone();
                let account_id_for_registry = account_id.clone();
                crate::task_registry::spawn_for_account(&account_id_for_registry, async move {
                    if let Ok(credential) = credentials::resolve_credential(&account_id, &auth_type, &provider).await {
                        let client = outlook::api::OutlookClient::new(&credential);
                        let mut all_ok = true;
                        for msg_id in &msg_ids {
                            if outlook::messages::toggle_star(&client, msg_id, !starred).await.is_err() {
                                all_ok = false;
                            }
                            tokio::time::sleep(std::time::Duration::from_millis(200)).await;
                        }
                        if all_ok {
                            for mid in &mail_ids_clone {
                                delete_pending_op_bg(&db_path, mid, "set_star");
                            }
                        }
                    }
                });
            }
        }
        "trash" => {
            // Delegate to existing trash_mail per-item (it handles all edge cases)
            for mail_id in mail_ids {
                let app_clone = app.clone();
                let db_ref = app.state::<Database>();
                if let Err(e) = trash_mail(app_clone, db_ref, mail_id.clone(), None).await {
                    log::warn!("batch trash_mail failed for {}: {}", mail_id, e);
                }
            }
        }
        "archive" => {
            // Delegate to existing archive_mail per-item
            for mail_id in mail_ids {
                let app_clone = app.clone();
                let db_ref = app.state::<Database>();
                if let Err(e) = archive_mail(app_clone, db_ref, mail_id.clone()).await {
                    log::warn!("batch archive_mail failed for {}: {}", mail_id, e);
                }
            }
        }
        _ => {
            return Err(format!("Unknown batch action: {}", action));
        }
    }

    Ok(())
}

/// Resolves team assignments (keyed by Message-ID) to local mails. Gmail keeps a
/// copy per label, so the inbox copy wins and each message appears once.
#[tauri::command(async)]
pub fn list_mails_by_message_ids(db: State<'_, Database>, message_ids: Vec<String>) -> Result<Vec<Mail>, String> {
    super::catch_panic(|| {
        let ids: Vec<String> = message_ids.into_iter().filter(|m| !m.is_empty()).collect();
        if ids.is_empty() {
            return Ok(vec![]);
        }
        let conn = db.lock_db();
        let placeholders = (1..=ids.len()).map(|i| format!("?{}", i)).collect::<Vec<_>>().join(", ");
        let sql = format!(
            "SELECT {} FROM mails WHERE message_id IN ({}) AND folder_id NOT IN (SELECT id FROM folders WHERE folder_type IN ('trash', 'spam')) ORDER BY (folder_id IN (SELECT id FROM folders WHERE folder_type = 'inbox')) DESC, date DESC",
            mail_columns("", false), placeholders
        );
        let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
        let params: Vec<&dyn rusqlite::types::ToSql> = ids.iter().map(|s| s as &dyn rusqlite::types::ToSql).collect();
        let mut seen = std::collections::HashSet::new();
        let mails = stmt
            .query_map(params.as_slice(), map_mail_row)
            .map_err(|e| e.to_string())?
            .filter_map(|r| r.ok())
            .filter(|m| seen.insert(m.message_id.clone()))
            .collect();
        Ok(mails)
    })
}


#[tauri::command(async)]
pub fn search_attachments(
    db: State<'_, Database>,
    query: String,
    account_ids: Option<Vec<String>>,
    folder_id: Option<String>,
    file_extensions: Option<Vec<String>>,
    exclude_extensions: Option<Vec<String>>,
    sort_by: Option<String>,
    sort_order: Option<String>,
    limit: Option<u32>,
    offset: Option<u32>,
) -> Result<Vec<AttachmentWithContext>, String> {
    let conn = db.lock_db();
    let lim = limit.unwrap_or(50);
    let off = offset.unwrap_or(0);
    let order = match sort_order.as_deref() {
        Some("asc") => "ASC",
        _ => "DESC",
    };
    let sort_col = match sort_by.as_deref() {
        Some("filename") => format!("a.filename {}", order),
        Some("size") => format!("a.size_bytes {}", order),
        _ => format!("m.date {}", order),
    };

    let safe_query = sanitize_fts_query(&query);
    let has_query = !safe_query.is_empty();

    let mut conditions = vec!["a.is_inline = 0".to_string()];
    let mut params: Vec<Box<dyn rusqlite::types::ToSql>> = Vec::new();
    let mut param_idx = 1;

    if let Some(ref aids) = account_ids {
        let filtered: Vec<&String> = aids.iter().filter(|s| !s.is_empty()).collect();
        if !filtered.is_empty() {
            let placeholders: Vec<String> = filtered.iter().map(|_| {
                let p = format!("?{}", param_idx);
                param_idx += 1;
                p
            }).collect();
            conditions.push(format!("m.account_id IN ({})", placeholders.join(", ")));
            for aid in filtered {
                params.push(Box::new(aid.clone()));
            }
        }
    }
    if let Some(ref fid) = folder_id {
        conditions.push(format!("m.folder_id = ?{}", param_idx));
        params.push(Box::new(fid.clone()));
        param_idx += 1;
    }
    if let Some(ref exts) = file_extensions {
        let filtered: Vec<&String> = exts.iter().filter(|s| !s.is_empty()).collect();
        if !filtered.is_empty() {
            let like_clauses: Vec<String> = filtered.iter().map(|_| {
                let p = format!("LOWER(a.filename) LIKE ?{}", param_idx);
                param_idx += 1;
                p
            }).collect();
            conditions.push(format!("({})", like_clauses.join(" OR ")));
            for ext in filtered {
                params.push(Box::new(format!("%.{}", ext.to_lowercase())));
            }
        }
    }
    if let Some(ref exts) = exclude_extensions {
        let filtered: Vec<&String> = exts.iter().filter(|s| !s.is_empty()).collect();
        if !filtered.is_empty() {
            for ext in filtered {
                conditions.push(format!("LOWER(a.filename) NOT LIKE ?{}", param_idx));
                params.push(Box::new(format!("%.{}", ext.to_lowercase())));
                param_idx += 1;
            }
        }
    }

    let where_clause = conditions.join(" AND ");

    let sql = if has_query {
        let fts_param = param_idx;
        params.push(Box::new(safe_query.clone()));
        param_idx += 1;
        let like_param = param_idx;
        params.push(Box::new(format!("%{}%", query.trim())));
        param_idx += 1;
        let lim_param = param_idx;
        params.push(Box::new(lim));
        param_idx += 1;
        let off_param = param_idx;
        params.push(Box::new(off));

        format!(
            "SELECT DISTINCT a.id, a.mail_id, a.filename, a.mime_type, a.size_bytes, a.local_path,
                    m.subject, m.from_name, m.from_email, m.date, m.folder_id,
                    COALESCE(f.name, '') as folder_name, m.account_id
             FROM attachments a
             JOIN mails m ON m.id = a.mail_id
             LEFT JOIN folders f ON f.id = m.folder_id
             WHERE {where_clause}
               AND (a.mail_id IN (SELECT m2.id FROM mails_fts JOIN mails m2 ON m2.rowid = mails_fts.rowid WHERE mails_fts MATCH ?{fts_param})
                    OR a.filename LIKE ?{like_param})
             ORDER BY {sort_col}
             LIMIT ?{lim_param} OFFSET ?{off_param}"
        )
    } else {
        let lim_param = param_idx;
        params.push(Box::new(lim));
        param_idx += 1;
        let off_param = param_idx;
        params.push(Box::new(off));

        format!(
            "SELECT a.id, a.mail_id, a.filename, a.mime_type, a.size_bytes, a.local_path,
                    m.subject, m.from_name, m.from_email, m.date, m.folder_id,
                    COALESCE(f.name, '') as folder_name, m.account_id
             FROM attachments a
             JOIN mails m ON m.id = a.mail_id
             LEFT JOIN folders f ON f.id = m.folder_id
             WHERE {where_clause}
             ORDER BY {sort_col}
             LIMIT ?{lim_param} OFFSET ?{off_param}"
        )
    };

    let param_refs: Vec<&dyn rusqlite::types::ToSql> = params.iter().map(|p| p.as_ref()).collect();
    let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
    let results = stmt
        .query_map(param_refs.as_slice(), |row| {
            Ok(AttachmentWithContext {
                id: row.get(0)?,
                mail_id: row.get(1)?,
                filename: row.get(2)?,
                mime_type: row.get(3)?,
                size_bytes: row.get(4)?,
                local_path: row.get(5)?,
                mail_subject: row.get(6)?,
                mail_from_name: row.get(7)?,
                mail_from_email: row.get(8)?,
                mail_date: row.get(9)?,
                mail_folder_id: row.get(10)?,
                folder_name: row.get(11)?,
                account_id: row.get(12)?,
            })
        })
        .map_err(|e| e.to_string())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| e.to_string())?;

    Ok(results)
}

#[tauri::command(async)]
pub fn count_attachments(
    db: State<'_, Database>,
    query: String,
    account_ids: Option<Vec<String>>,
    folder_id: Option<String>,
    file_extensions: Option<Vec<String>>,
    exclude_extensions: Option<Vec<String>>,
) -> Result<u32, String> {
    let conn = db.lock_db();

    let safe_query = sanitize_fts_query(&query);
    let has_query = !safe_query.is_empty();

    let mut conditions = vec!["a.is_inline = 0".to_string()];
    let mut params: Vec<Box<dyn rusqlite::types::ToSql>> = Vec::new();
    let mut param_idx = 1;

    if let Some(ref aids) = account_ids {
        let filtered: Vec<&String> = aids.iter().filter(|s| !s.is_empty()).collect();
        if !filtered.is_empty() {
            let placeholders: Vec<String> = filtered.iter().map(|_| {
                let p = format!("?{}", param_idx);
                param_idx += 1;
                p
            }).collect();
            conditions.push(format!("m.account_id IN ({})", placeholders.join(", ")));
            for aid in filtered {
                params.push(Box::new(aid.clone()));
            }
        }
    }
    if let Some(ref fid) = folder_id {
        conditions.push(format!("m.folder_id = ?{}", param_idx));
        params.push(Box::new(fid.clone()));
        param_idx += 1;
    }
    if let Some(ref exts) = file_extensions {
        let filtered: Vec<&String> = exts.iter().filter(|s| !s.is_empty()).collect();
        if !filtered.is_empty() {
            let like_clauses: Vec<String> = filtered.iter().map(|_| {
                let p = format!("LOWER(a.filename) LIKE ?{}", param_idx);
                param_idx += 1;
                p
            }).collect();
            conditions.push(format!("({})", like_clauses.join(" OR ")));
            for ext in filtered {
                params.push(Box::new(format!("%.{}", ext.to_lowercase())));
            }
        }
    }
    if let Some(ref exts) = exclude_extensions {
        let filtered: Vec<&String> = exts.iter().filter(|s| !s.is_empty()).collect();
        if !filtered.is_empty() {
            for ext in filtered {
                conditions.push(format!("LOWER(a.filename) NOT LIKE ?{}", param_idx));
                params.push(Box::new(format!("%.{}", ext.to_lowercase())));
                param_idx += 1;
            }
        }
    }

    let where_clause = conditions.join(" AND ");

    let sql = if has_query {
        let fts_param = param_idx;
        params.push(Box::new(safe_query.clone()));
        param_idx += 1;
        let like_param = param_idx;
        params.push(Box::new(format!("%{}%", query.trim())));

        format!(
            "SELECT COUNT(DISTINCT a.id)
             FROM attachments a
             JOIN mails m ON m.id = a.mail_id
             WHERE {where_clause}
               AND (a.mail_id IN (SELECT m2.id FROM mails_fts JOIN mails m2 ON m2.rowid = mails_fts.rowid WHERE mails_fts MATCH ?{fts_param})
                    OR a.filename LIKE ?{like_param})"
        )
    } else {
        format!(
            "SELECT COUNT(*)
             FROM attachments a
             JOIN mails m ON m.id = a.mail_id
             WHERE {where_clause}"
        )
    };

    let param_refs: Vec<&dyn rusqlite::types::ToSql> = params.iter().map(|p| p.as_ref()).collect();
    let count: u32 = conn
        .query_row(&sql, param_refs.as_slice(), |row| row.get(0))
        .map_err(|e| e.to_string())?;

    Ok(count)
}

#[tauri::command]
pub async fn bulk_save_attachments(
    db: State<'_, Database>,
    attachment_ids: Vec<String>,
    app: tauri::AppHandle,
) -> Result<BulkSaveResult, String> {
    use tauri_plugin_dialog::DialogExt;
    use std::sync::mpsc;
    use zip::write::SimpleFileOptions;

    if attachment_ids.is_empty() {
        return Err("No attachments selected".to_string());
    }

    let (tx, rx) = mpsc::channel();
    app.dialog()
        .file()
        .set_file_name("attachments.zip")
        .add_filter("ZIP Archive", &["zip"])
        .save_file(move |file_path| {
            let _ = tx.send(file_path);
        });

    let dest_file = rx
        .recv()
        .map_err(|e| format!("Dialog error: {}", e))?
        .ok_or_else(|| "Cancelled".to_string())?;

    let dest_path = dest_file
        .as_path()
        .ok_or_else(|| "Invalid file path".to_string())?;

    let dest_path = if dest_path.extension().is_some_and(|e| e.eq_ignore_ascii_case("zip")) {
        dest_path.to_path_buf()
    } else {
        dest_path.with_extension("zip")
    };

    let attachments: Vec<(String, String)> = {
        let conn = db.lock_db();
        let placeholders: Vec<String> = (0..attachment_ids.len()).map(|i| format!("?{}", i + 1)).collect();
        let sql = format!(
            "SELECT filename, local_path FROM attachments WHERE id IN ({}) AND local_path IS NOT NULL",
            placeholders.join(", ")
        );
        let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
        let params: Vec<&dyn rusqlite::types::ToSql> = attachment_ids.iter().map(|id| id as &dyn rusqlite::types::ToSql).collect();
        let results = stmt.query_map(params.as_slice(), |row| {
            Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
        })
        .map_err(|e| e.to_string())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| e.to_string())?;
        results
    };

    let zip_file = std::fs::File::create(&dest_path).map_err(|e| e.to_string())?;
    let mut zip_writer = zip::ZipWriter::new(zip_file);
    let options = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);

    let mut saved = 0u32;
    let mut failed = 0u32;
    let mut used_names = std::collections::HashSet::new();

    for (filename, local_path) in &attachments {
        let source = std::path::Path::new(local_path);
        if !source.exists() {
            failed += 1;
            continue;
        }

        // Handle duplicate filenames inside the ZIP
        let filename = &crate::imap::sanitize_filename(filename);
        let mut zip_name = filename.clone();
        if used_names.contains(&zip_name) {
            let stem = std::path::Path::new(filename)
                .file_stem()
                .map(|s| s.to_string_lossy().to_string())
                .unwrap_or_else(|| filename.clone());
            let ext = std::path::Path::new(filename)
                .extension()
                .map(|s| format!(".{}", s.to_string_lossy()))
                .unwrap_or_default();
            let mut counter = 1u32;
            loop {
                zip_name = format!("{} ({}){}", stem, counter, ext);
                if !used_names.contains(&zip_name) {
                    break;
                }
                counter += 1;
            }
        }
        used_names.insert(zip_name.clone());

        match (|| -> Result<(), String> {
            let data = std::fs::read(source).map_err(|e| e.to_string())?;
            zip_writer.start_file(&zip_name, options).map_err(|e| e.to_string())?;
            std::io::Write::write_all(&mut zip_writer, &data).map_err(|e| e.to_string())?;
            Ok(())
        })() {
            Ok(_) => saved += 1,
            Err(_) => failed += 1,
        }
    }

    zip_writer.finish().map_err(|e| e.to_string())?;

    Ok(BulkSaveResult {
        saved,
        failed,
        dest_path: dest_path.to_string_lossy().to_string(),
    })
}

#[cfg(test)]
mod dedup_mails_tests {
    use super::dedup_mails;
    use crate::models::{Mail, MailAddress};

    fn mail(id: &str, message_id: &str, subject: &str, date: &str, from: &str) -> Mail {
        Mail {
            id: id.into(),
            message_id: message_id.into(),
            subject: subject.into(),
            date: date.into(),
            from: MailAddress { name: "A".into(), email: from.into() },
            ..Default::default()
        }
    }

    #[test]
    fn collapses_same_message_id_across_bracket_formats() {
        // The same message stored as "<x>" by one sync path and "x" by another
        let mails = vec![
            mail("1", "<abc@example.com>", "Hi", "2026-01-01T10:00:00Z", "a@x.de"),
            mail("2", "abc@example.com", "Hi", "2026-01-01T10:00:00Z", "a@x.de"),
        ];
        let out = dedup_mails(mails, &Default::default());
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].id, "1", "first (earliest) copy wins");
    }

    #[test]
    fn keeps_distinct_messages() {
        let mails = vec![
            mail("1", "<a@x>", "One", "2026-01-01T10:00:00Z", "a@x.de"),
            mail("2", "<b@x>", "Two", "2026-01-01T11:00:00Z", "a@x.de"),
        ];
        assert_eq!(dedup_mails(mails, &Default::default()).len(), 2);
    }

    #[test]
    fn message_id_less_mails_key_on_their_row_id() {
        // Two drafts without Message-ID must never collapse into one
        let mails = vec![
            mail("1", "", "Draft", "2026-01-01T10:00:00Z", "a@x.de"),
            mail("2", "", "Draft", "2026-01-02T10:00:00Z", "a@x.de"),
        ];
        assert_eq!(dedup_mails(mails, &Default::default()).len(), 2);
    }

    #[test]
    fn content_pass_collapses_cross_account_copy() {
        // Same subject+date+sender under different message ids, fetched through
        // two accounts, collapses in pass 2. The accounts have to differ: the same
        // content inside one account is a real server-side twin and is kept.
        let mut a = mail("1", "<a@x>", "Same", "2026-01-01T10:00:00Z", "a@x.de");
        a.account_id = "acc1".into();
        let mut b = mail("2", "<b@y>", "Same", "2026-01-01T10:00:00Z", "a@x.de");
        b.account_id = "acc2".into();
        assert_eq!(dedup_mails(vec![a, b], &Default::default()).len(), 1);
    }

    #[test]
    fn incomplete_metadata_is_never_deduped() {
        // Delta syncs can hand back rows with only IDs — collapsing those by
        // (empty subject, empty from) would merge unrelated mails
        let mut a = mail("1", "<a@x>", "", "2026-01-01T10:00:00Z", "");
        a.subject = "".into();
        let mut b = mail("2", "<b@x>", "", "2026-01-01T10:00:00Z", "");
        b.subject = "".into();
        assert_eq!(dedup_mails(vec![a, b], &Default::default()).len(), 2);
    }
}

#[cfg(test)]
mod thread_dedupe_tests {
    use super::dedupe_thread_copies;
    use crate::models::{Mail, MailAddress};

    fn mail(id: &str, message_id: &str, date: &str, subject: &str, body: &str) -> Mail {
        Mail {
            id: id.into(),
            message_id: message_id.into(),
            date: date.into(),
            subject: subject.into(),
            body_html: body.into(),
            from: MailAddress { name: "A".into(), email: "a@x.de".into() },
            ..Default::default()
        }
    }

    #[test]
    fn drops_same_message_under_different_message_ids() {
        let mails = vec![
            mail("1", "<a@x>", "2026-08-05T15:00:06Z", "Re: X", "body"),
            mail("2", "<b@spark>", "2026-08-05T15:00:06Z", "Re: X", "body"),
            mail("3", "<c@x>", "2026-08-05T16:00:00Z", "Re: X", "other"),
        ];
        let out = dedupe_thread_copies(mails);
        assert_eq!(out.len(), 2);
        assert_eq!(out[0].id, "1");
        assert_eq!(out[1].id, "3");
    }

    #[test]
    fn keeps_distinct_messages() {
        let mails = vec![
            mail("1", "<a@x>", "2026-08-05T15:00:06Z", "Re: X", "body A"),
            mail("2", "<b@x>", "2026-08-05T15:00:06Z", "Re: X", "body B"),
        ];
        assert_eq!(dedupe_thread_copies(mails).len(), 2);
    }

    #[test]
    fn collapses_headers_only_copy_into_full_body_copy() {
        // Mails are inserted header-first with an empty body, which is
        // filled in afterwards (see imap sync: "Write body LAST"). A stray
        // headers-only row for the same message must not survive as a
        // visible duplicate next to the row that got its body.
        let mails = vec![
            mail("1", "<a@x>", "2026-08-05T15:00:06Z", "Re: X", ""),
            mail("2", "<b@spark>", "2026-08-05T15:00:06Z", "Re: X", "full body"),
        ];
        let out = dedupe_thread_copies(mails);
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].body_html, "full body");
    }

    #[test]
    fn keeps_headers_incomplete_mails_distinct() {
        // Mails with empty subject and empty sender are likely partial sync
        // rows (e.g. Outlook delta sync returning only IDs). They'd all share
        // the same blank group key, so without a guard two unrelated
        // incomplete mails would falsely collapse into one.
        let mails = vec![
            Mail { id: "1".into(), message_id: "<a@x>".into(), date: "2026-08-05T15:00:06Z".into(), subject: "".into(), from: MailAddress { name: "".into(), email: "".into() }, ..Default::default() },
            Mail { id: "2".into(), message_id: "<b@x>".into(), date: "2026-08-05T15:00:06Z".into(), subject: "".into(), from: MailAddress { name: "".into(), email: "".into() }, ..Default::default() },
        ];
        let out = dedupe_thread_copies(mails);
        assert_eq!(out.len(), 2);
    }

    #[test]
    fn matches_against_every_slot_in_the_group_not_just_the_latest() {
        // Same key (from/date/subject), three copies: body1, then a
        // distinct body2 in between, then a duplicate of body1 again.
        // The trailing duplicate must collapse into the first body1 copy
        // even though body2 currently holds the most recently added slot
        // for this key.
        let mails = vec![
            mail("1", "<a@x>", "2026-08-05T15:00:06Z", "Re: X", "body1"),
            mail("2", "<b@x>", "2026-08-05T15:00:06Z", "Re: X", "body2"),
            mail("3", "<c@x>", "2026-08-05T15:00:06Z", "Re: X", "body1"),
        ];
        let out = dedupe_thread_copies(mails);
        assert_eq!(out.len(), 2);
    }
}

#[cfg(test)]
mod local_move_tests {
    use super::{mail_is_in_local_folder, move_mail_locally};
    use crate::db::Database;

    /// Build a throwaway DB holding one account, an INBOX and a local folder,
    /// plus a single unread mail sitting in the INBOX.
    fn fixture(tag: &str) -> Database {
        let dir = std::env::temp_dir().join(format!("prudii-local-move-{}", tag));
        let _ = std::fs::remove_dir_all(&dir);
        let db = Database::new(dir).expect("temp db");
        {
            let conn = db.lock_db();
            conn.execute(
                "INSERT INTO accounts (id, email, display_name, provider, imap_host, smtp_host) \
                 VALUES ('acc', 'a@x.de', 'A', 'google', 'imap.x.de', 'smtp.x.de')",
                [],
            ).unwrap();
            conn.execute(
                "INSERT INTO folders (id, account_id, name, folder_type, path, unread_count, total_count) \
                 VALUES ('inbox', 'acc', 'INBOX', 'inbox', 'INBOX', 1, 1)",
                [],
            ).unwrap();
            conn.execute(
                "INSERT INTO folders (id, account_id, name, folder_type, path, is_local, unread_count, total_count) \
                 VALUES ('local', 'acc', 'Rechnungen', 'custom', 'Rechnungen', 1, 0, 0)",
                [],
            ).unwrap();
            conn.execute(
                "INSERT INTO mails (id, account_id, folder_id, message_id, uid, is_read) \
                 VALUES ('m1', 'acc', 'inbox', '19ff67505b6aa372', 500, 0)",
                [],
            ).unwrap();
        }
        db
    }

    #[test]
    fn filing_into_a_local_folder_rehomes_the_mail_and_keeps_its_uid() {
        let db = fixture("rehome");
        move_mail_locally(&db, "m1", "local").unwrap();

        let conn = db.lock_db();
        let (folder_id, uid): (String, Option<u32>) = conn.query_row(
            "SELECT folder_id, uid FROM mails WHERE id = 'm1'",
            [],
            |r| Ok((r.get(0)?, r.get(1)?)),
        ).unwrap();
        assert_eq!(folder_id, "local");
        assert_eq!(uid, Some(500), "the server copy is untouched, so the UID stays valid");
    }

    #[test]
    fn filing_into_a_local_folder_moves_both_counters() {
        let db = fixture("counters");
        move_mail_locally(&db, "m1", "local").unwrap();

        let conn = db.lock_db();
        let counts = |id: &str| -> (i64, i64) {
            conn.query_row(
                "SELECT total_count, unread_count FROM folders WHERE id = ?1",
                rusqlite::params![id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            ).unwrap()
        };
        assert_eq!(counts("inbox"), (0, 0));
        assert_eq!(counts("local"), (1, 1));
    }

    #[test]
    fn an_unknown_mail_is_reported_rather_than_silently_ignored() {
        let db = fixture("missing");
        assert!(move_mail_locally(&db, "nope", "local").is_err());
    }

    /// The predicate `trash_mail` and `archive_mail` gate their IMAP paths on:
    /// it must flip only once the mail actually sits in the local folder, or the
    /// folder's display name would be handed to the server as a mailbox name.
    #[test]
    fn a_mail_counts_as_local_only_after_it_has_been_filed() {
        let db = fixture("is-local");
        assert!(!mail_is_in_local_folder(&db, "m1"));
        move_mail_locally(&db, "m1", "local").unwrap();
        assert!(mail_is_in_local_folder(&db, "m1"));
    }

    /// A mail that no longer exists must not read as local â€” the callers treat a
    /// missing row as "nothing to guard", and their own lookups report it.
    #[test]
    fn an_unknown_mail_does_not_count_as_local() {
        let db = fixture("is-local-missing");
        assert!(!mail_is_in_local_folder(&db, "nope"));
    }
}

#[cfg(test)]
mod thread_tests {
    use super::*;
    use crate::db::Database;
    use rusqlite::params;

    fn temp_db() -> Database {
        Database::new(std::env::temp_dir().join(format!("prudii-thread-{}", uuid::Uuid::new_v4()))).unwrap()
    }

    /// One mail. `refs` is the References chain as stored (space-separated, no
    /// brackets) — empty means the sender wrote none, which is the common case.
    fn insert(db: &Database, id: &str, msg_id: &str, in_reply_to: &str, refs: &str, subject: &str) {
        let conn = db.lock_db();
        conn.execute(
            "INSERT OR IGNORE INTO accounts (id, email, display_name, provider, imap_host, smtp_host)
             VALUES ('acc1','a@example.com','A','imap','imap.example.com','smtp.example.com')", []).unwrap();
        conn.execute(
            "INSERT OR IGNORE INTO accounts (id, email, display_name, provider, imap_host, smtp_host)
             VALUES ('acc2','b@example.com','B','imap','imap.example.com','smtp.example.com')", []).unwrap();
        conn.execute(
            "INSERT OR IGNORE INTO folders (id, account_id, name, path) VALUES ('f1','acc1','Inbox','INBOX')", []).unwrap();
        conn.execute(
            "INSERT OR IGNORE INTO folders (id, account_id, name, path) VALUES ('f2','acc2','Inbox','INBOX')", []).unwrap();

        // thread_id mirrors the sync: References, else In-Reply-To, else own id.
        let thread_id = if !refs.is_empty() { refs } else if !in_reply_to.is_empty() { in_reply_to } else { msg_id };
        conn.execute(
            "INSERT INTO mails (id, account_id, folder_id, message_id, subject, from_name, from_email,
                                date, thread_id, in_reply_to, \"references\")
             VALUES (?1, 'acc1', 'f1', ?2, ?3, 'S', 's@example.com', ?4, ?5, ?6, ?7)",
            params![id, msg_id, subject, format!("2026-01-0{}T00:00:00Z", id.len().min(9)),
                    thread_id, in_reply_to, refs],
        ).unwrap();
    }

    fn thread_ids(db: &Database, open: &str) -> Vec<String> {
        let conn = db.lock_db();
        let mut ids: Vec<String> = get_thread_mails_inner(&conn, open).unwrap().into_iter().map(|m| m.id).collect();
        ids.sort();
        ids
    }

    /// The reported bug: a contact-form mail, the reply, and the visitor's answer.
    /// The last message names only its direct parent, so a one-hop lookup lost the
    /// mail that started the thread.
    #[test]
    fn finds_the_root_from_the_newest_message_without_a_references_chain() {
        let db = temp_db();
        insert(&db, "a", "mid-a", "", "", "Kontaktanfrage");
        insert(&db, "bb", "mid-b", "mid-a", "", "Re: Kontaktanfrage");
        insert(&db, "ccc", "mid-c", "mid-b", "", "Re: Kontaktanfrage");

        assert_eq!(thread_ids(&db, "ccc"), vec!["a", "bb", "ccc"]);
    }

    #[test]
    fn finds_descendants_from_the_root() {
        let db = temp_db();
        insert(&db, "a", "mid-a", "", "", "Kontaktanfrage");
        insert(&db, "bb", "mid-b", "mid-a", "", "Re: Kontaktanfrage");
        insert(&db, "ccc", "mid-c", "mid-b", "", "Re: Kontaktanfrage");

        assert_eq!(thread_ids(&db, "a"), vec!["a", "bb", "ccc"]);
    }

    #[test]
    fn still_works_when_the_sender_did_write_a_references_chain() {
        let db = temp_db();
        insert(&db, "a", "mid-a", "", "", "Anfrage");
        insert(&db, "bb", "mid-b", "mid-a", "mid-a", "Re: Anfrage");
        insert(&db, "ccc", "mid-c", "mid-b", "mid-a mid-b", "Re: Anfrage");

        assert_eq!(thread_ids(&db, "ccc"), vec!["a", "bb", "ccc"]);
        assert_eq!(thread_ids(&db, "a"), vec!["a", "bb", "ccc"]);
    }

    /// The guard that matters for this reporter: every contact-form mail carries
    /// the same subject and sender. Threading follows headers only, so they must
    /// stay apart.
    #[test]
    fn never_merges_unrelated_mails_that_share_a_subject() {
        let db = temp_db();
        insert(&db, "a", "mid-a", "", "", "Kontaktanfrage");
        insert(&db, "bb", "mid-b", "mid-a", "", "Re: Kontaktanfrage");
        insert(&db, "ccc", "mid-x", "", "", "Kontaktanfrage");

        assert_eq!(thread_ids(&db, "a"), vec!["a", "bb"]);
        assert_eq!(thread_ids(&db, "ccc"), vec!["ccc"]);
    }

    fn insert_in_second_account(db: &Database, id: &str, msg_id: &str, in_reply_to: &str, subject: &str, date: &str) {
        let conn = db.lock_db();
        let thread_id = if in_reply_to.is_empty() { msg_id } else { in_reply_to };
        conn.execute(
            "INSERT INTO mails (id, account_id, folder_id, message_id, subject, from_name, from_email,
                                date, thread_id, in_reply_to, \"references\")
             VALUES (?1, 'acc2', 'f2', ?2, ?3, 'S', 's@example.com', ?4, ?5, ?6, '')",
            params![id, msg_id, subject, date, thread_id, in_reply_to],
        ).unwrap();
    }

    #[test]
    fn follows_a_reply_sent_from_another_account() {
        let db = temp_db();
        insert(&db, "a", "mid-a", "", "", "Anfrage");
        insert_in_second_account(&db, "other", "mid-other", "mid-a", "Re: Anfrage", "2026-01-02T00:00:00Z");

        assert_eq!(thread_ids(&db, "a"), vec!["a", "other"]);
        assert_eq!(thread_ids(&db, "other"), vec!["a", "other"]);
    }

    #[test]
    fn follows_the_answer_that_arrives_in_the_other_account() {
        let db = temp_db();
        insert(&db, "a", "mid-a", "", "", "Anfrage");
        insert_in_second_account(&db, "other", "mid-other", "mid-a", "Re: Anfrage", "2026-01-02T00:00:00Z");
        insert_in_second_account(&db, "answer", "mid-answer", "mid-other", "Re: Anfrage", "2026-01-03T00:00:00Z");

        assert_eq!(thread_ids(&db, "a"), vec!["a", "answer", "other"]);
    }

    #[test]
    fn leaves_the_other_accounts_unrelated_mail_out() {
        let db = temp_db();
        insert(&db, "a", "mid-a", "", "", "Anfrage");
        insert_in_second_account(&db, "zz", "mid-z", "", "Anfrage", "2026-01-02T00:00:00Z");

        assert_eq!(thread_ids(&db, "a"), vec!["a"]);
        assert_eq!(thread_ids(&db, "zz"), vec!["zz"]);
    }

    #[test]
    fn shows_a_mail_lying_in_both_accounts_once_from_the_opened_one() {
        let db = temp_db();
        insert(&db, "a", "mid-a", "", "", "Anfrage");
        insert_in_second_account(&db, "twin", "mid-a", "", "Anfrage", "2026-01-01T00:00:00Z");

        assert_eq!(thread_ids(&db, "a"), vec!["a"]);
        assert_eq!(thread_ids(&db, "twin"), vec!["twin"]);
    }

    #[test]
    fn keeps_the_conversation_in_date_order_across_accounts() {
        let db = temp_db();
        insert(&db, "a", "mid-a", "", "", "Anfrage");
        insert_in_second_account(&db, "other", "mid-other", "mid-a", "Re: Anfrage", "2026-01-02T00:00:00Z");
        insert(&db, "ccc", "mid-c", "mid-other", "", "Re: Anfrage");

        let conn = db.lock_db();
        let ids: Vec<String> = get_thread_mails_inner(&conn, "a").unwrap().into_iter().map(|m| m.id).collect();
        assert_eq!(ids, vec!["a", "other", "ccc"]);
    }

    /// A malformed chain that points at itself must not spin the expansion.
    #[test]
    fn terminates_on_a_reference_cycle() {
        let db = temp_db();
        insert(&db, "a", "mid-a", "mid-b", "", "Schleife");
        insert(&db, "bb", "mid-b", "mid-a", "", "Schleife");

        assert_eq!(thread_ids(&db, "a"), vec!["a", "bb"]);
    }
}

#[cfg(test)]
mod list_tests {
    use super::*;
    use crate::db::Database;
    use crate::models::MailAddress;
    use rusqlite::params;

    fn mail(id: &str, account: &str, subject: &str, date: &str, from: &str) -> Mail {
        Mail {
            id: id.into(),
            account_id: account.into(),
            folder_id: "f".into(),
            // Distinct per row, like Gmail ids are: pass 1 must not be what merges them.
            message_id: id.into(),
            uid: None,
            subject: subject.into(),
            from: MailAddress { name: String::new(), email: from.into() },
            to: vec![],
            cc: vec![],
            bcc: vec![],
            date: date.into(),
            snippet: String::new(),
            body_text: String::new(),
            body_html: String::new(),
            is_read: false,
            is_starred: false,
            is_flagged: false,
            is_replied: false,
            is_forwarded: false,
            has_attachments: false,
            thread_id: None,
            in_reply_to: None,
            references: String::new(),
            size_bytes: None,
            flags: vec![],
            list_unsubscribe: None,
            reply_to: vec![],
            is_pinned: false,
            snoozed_until: None,
            category: None,
            high_priority: false,
            scam_level: None,
        }
    }

    const D: &str = "2018-03-02T10:58:41Z";

    /// The reported bug: a Sent folder holding the same mail twice showed one row;
    /// deleting it revealed the other and the delete looked like it had failed.
    #[test]
    fn keeps_twins_that_live_in_the_same_account() {
        let out = dedup_mails(vec![
            mail("a1", "acc1", "Rechnung", D, "me@example.com"),
            mail("a2", "acc1", "Rechnung", D, "me@example.com"),
        ], &Default::default());
        assert_eq!(out.len(), 2);
    }

    #[test]
    fn still_folds_the_same_mail_seen_through_two_accounts() {
        let out = dedup_mails(vec![
            mail("a1", "acc1", "Rechnung", D, "me@example.com"),
            mail("b1", "acc2", "Rechnung", D, "me@example.com"),
        ], &Default::default());
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].id, "a1", "the first copy wins");
    }

    #[test]
    fn keeps_every_copy_of_the_owning_account_even_after_a_foreign_one() {
        let out = dedup_mails(vec![
            mail("a1", "acc1", "Rechnung", D, "me@example.com"),
            mail("b1", "acc2", "Rechnung", D, "me@example.com"),
            mail("a2", "acc1", "Rechnung", D, "me@example.com"),
        ], &Default::default());
        assert_eq!(out.iter().map(|m| m.id.as_str()).collect::<Vec<_>>(), vec!["a1", "a2"]);
    }

    #[test]
    fn pass_one_still_folds_identical_message_ids() {
        let mut twin = mail("a2", "acc1", "Rechnung", D, "me@example.com");
        twin.message_id = "a1".into();
        let out = dedup_mails(vec![mail("a1", "acc1", "Rechnung", D, "me@example.com"), twin], &Default::default());
        assert_eq!(out.len(), 1);
    }

    #[test]
    fn never_folds_mails_whose_metadata_is_incomplete() {
        let out = dedup_mails(vec![
            mail("a1", "acc1", "(No Subject)", D, "me@example.com"),
            mail("b1", "acc2", "(No Subject)", D, "me@example.com"),
        ], &Default::default());
        assert_eq!(out.len(), 2);
    }

    fn temp_db() -> Database {
        Database::new(std::env::temp_dir().join(format!("prudii-list-{}", uuid::Uuid::new_v4()))).unwrap()
    }

    fn seed(db: &Database, account: &str, folders: &[(&str, &str)]) {
        let conn = db.lock_db();
        conn.execute(
            "INSERT OR IGNORE INTO accounts (id, email, display_name, provider, imap_host, smtp_host)
             VALUES (?1, ?1 || '@example.com', ?1, 'imap', 'imap.example.com', 'smtp.example.com')",
            params![account],
        ).unwrap();
        for (ftype, name) in folders {
            let fid = format!("{}-{}", account, ftype);
            conn.execute(
                "INSERT INTO folders (id, account_id, name, path, folder_type) VALUES (?1, ?2, ?3, ?3, ?4)",
                params![fid, account, name, ftype],
            ).unwrap();
            conn.execute(
                "INSERT INTO mails (id, account_id, folder_id, subject, from_email, date, is_starred)
                 VALUES (?1 || '-mail', ?2, ?1, 'x', 'x@example.com', '2026-01-01T00:00:00Z', 1)",
                params![fid, account],
            ).unwrap();
        }
    }

    fn count(db: &Database, where_clause: &str, ps: &[&dyn rusqlite::ToSql]) -> i64 {
        let conn = db.lock_db();
        conn.query_row(&format!("SELECT COUNT(*) FROM mails{}", where_clause), ps, |r| r.get(0)).unwrap()
    }

    /// The reported bug: junk mail carrying a flag turned up in the starred view.
    #[test]
    fn starred_view_leaves_spam_and_trash_out() {
        let db = temp_db();
        seed(&db, "acc1", &[("inbox", "Inbox"), ("spam", "Junk"), ("trash", "Trash"), ("archive", "Archive")]);

        assert_eq!(count(&db, &starred_where(false, ""), &[]), 2, "inbox and archive only");
    }

    #[test]
    fn starred_view_scopes_to_the_account_when_asked() {
        let db = temp_db();
        seed(&db, "acc1", &[("inbox", "Inbox"), ("spam", "Junk")]);
        seed(&db, "acc2", &[("inbox", "Inbox")]);

        assert_eq!(count(&db, &starred_where(false, ""), &[]), 2);
        assert_eq!(count(&db, &starred_where(true, ""), &[&"acc1"]), 1);
        assert_eq!(count(&db, &starred_where(true, ""), &[&"acc2"]), 1);
    }

    #[test]
    fn starred_view_still_takes_the_pill_filter() {
        let db = temp_db();
        seed(&db, "acc1", &[("inbox", "Inbox"), ("archive", "Archive")]);
        {
            let conn = db.lock_db();
            conn.execute("UPDATE mails SET is_read = 1 WHERE folder_id = 'acc1-archive'", []).unwrap();
        }
        // filter_clause("unread") appends this shape; the exclusion must compose with it.
        assert_eq!(count(&db, &starred_where(false, " AND is_read = 0"), &[]), 1);
    }

    #[test]
    fn starred_count_leaves_spam_and_trash_out() {
        let db = temp_db();
        seed(&db, "acc1", &[("inbox", "Inbox"), ("spam", "Junk"), ("trash", "Trash"), ("archive", "Archive")]);

        assert_eq!(count_starred(&db.lock_db()).unwrap(), 2);
    }

    #[test]
    fn starred_count_folds_the_copies_the_view_shows_once() {
        let db = temp_db();
        seed(&db, "acc1", &[("inbox", "Inbox"), ("archive", "Archive")]);
        db.lock_db().execute("UPDATE mails SET message_id = '<m1@example.com>'", []).unwrap();

        assert_eq!(count_starred(&db.lock_db()).unwrap(), 1);
    }
}

#[cfg(test)]
mod compose_preview_tests {
    use super::{launches_program, preview_file_name};

    #[test]
    fn keeps_only_the_last_path_component() {
        assert_eq!(preview_file_name("../../Angebot.docx"), "Angebot.docx");
        assert_eq!(preview_file_name(r"C:\Users\anna\Rechnung.pdf"), "Rechnung.pdf");
    }

    #[test]
    fn replaces_characters_windows_forbids() {
        assert_eq!(preview_file_name("Plan: Q4 <final>?.xlsx"), "Plan_ Q4 _final__.xlsx");
        assert_eq!(preview_file_name("Notiz\u{7}.txt"), "Notiz_.txt");
    }

    #[test]
    fn falls_back_when_nothing_usable_is_left() {
        assert_eq!(preview_file_name(""), "attachment");
        assert_eq!(preview_file_name("..."), "attachment");
        assert_eq!(preview_file_name("Bericht. "), "Bericht");
    }

    #[test]
    fn flags_programs_and_scripts() {
        assert!(launches_program("setup.EXE"));
        assert!(launches_program("tool.ps1"));
        assert!(launches_program("Verknüpfung.lnk"));
        assert!(launches_program("start.sh"));
        assert!(!launches_program("Angebot.pdf"));
        assert!(!launches_program("archiv.tar.gz"));
        assert!(!launches_program("ohne-endung"));
    }
}

#[cfg(test)]
mod category_column_tests {
    use crate::test_support::*;

    #[test]
    fn mail_rows_carry_category() {
        let db = temp_db();
        let conn = db.lock_db();
        let acc = seed_account(&conn, "anna.weber@studio-halde.example");
        let inbox = seed_folder(&conn, &acc, "inbox");
        seed_mail(&conn, &SeedMail { account_id: &acc, folder_id: &inbox, subject: "Wochenrückblick", category: Some("newsletters"), ..Default::default() });
        seed_mail(&conn, &SeedMail { account_id: &acc, folder_id: &inbox, subject: "Unsicher", category: Some(""), ..Default::default() });
        seed_mail(&conn, &SeedMail { account_id: &acc, folder_id: &inbox, subject: "Neu", category: None, ..Default::default() });
        let mails = super::list_mails_inner(&conn, &inbox, None, None, &None, None).unwrap();
        let by_subject = |s: &str| mails.iter().find(|m| m.subject == s).unwrap().category.clone();
        assert_eq!(by_subject("Wochenrückblick"), Some("newsletters".to_string()));
        assert_eq!(by_subject("Unsicher"), None);
        assert_eq!(by_subject("Neu"), None);
    }
}

#[cfg(test)]
mod scam_column_tests {
    use crate::test_support::*;

    #[test]
    fn mail_rows_carry_scam_level() {
        let db = temp_db();
        let conn = db.lock_db();
        let acc = seed_account(&conn, "anna.weber@studio-halde.example");
        let inbox = seed_folder(&conn, &acc, "inbox");
        for (subject, level) in [("Warnung", Some("warning")), ("Vorsicht", Some("caution")), ("Sauber", Some("none")), ("Neu", None)] {
            seed_mail(&conn, &SeedMail { account_id: &acc, folder_id: &inbox, subject, scam_level: level, ..Default::default() });
        }
        let mails = super::list_mails_inner(&conn, &inbox, None, None, &None, None).unwrap();
        let by_subject = |s: &str| mails.iter().find(|m| m.subject == s).unwrap().scam_level.clone();
        assert_eq!(by_subject("Warnung").as_deref(), Some("warning"));
        assert_eq!(by_subject("Vorsicht").as_deref(), Some("caution"));
        assert_eq!(by_subject("Sauber"), None);
        assert_eq!(by_subject("Neu"), None);
    }
}

#[cfg(test)]
mod body_cache_tests {
    use super::*;
    use crate::test_support::{seed_account, seed_folder, seed_mail, temp_db, SeedMail};

    #[test]
    fn scan_body_never_counts_as_a_loaded_mail() {
        let db = temp_db();
        let conn = db.lock_db();
        let account = seed_account(&conn, "me@studio-halde.example");
        let inbox = seed_folder(&conn, &account, "inbox");
        let id = seed_mail(&conn, &SeedMail { account_id: &account, folder_id: &inbox, from_email: "news@halde-shop.example", ..Default::default() });
        crate::trackers::store::store_scan_body(&conn, &id, "<p>nur zum Zählen</p>").unwrap();
        assert!(!body_cache_usable(&conn, &id));
        conn.execute("UPDATE mails SET body_html = '<p>Hallo</p>' WHERE id = ?1", [&id]).unwrap();
        assert!(body_cache_usable(&conn, &id));
    }

    #[test]
    fn announced_attachments_must_be_stored() {
        let db = temp_db();
        let conn = db.lock_db();
        let account = seed_account(&conn, "me@studio-halde.example");
        let inbox = seed_folder(&conn, &account, "inbox");
        let id = seed_mail(&conn, &SeedMail { account_id: &account, folder_id: &inbox, from_email: "news@halde-shop.example", ..Default::default() });
        conn.execute("UPDATE mails SET body_html = '<p>Hallo</p>', has_attachments = 1 WHERE id = ?1", [&id]).unwrap();
        assert!(!body_cache_usable(&conn, &id));
        conn.execute("INSERT INTO attachments (id, mail_id, filename) VALUES ('a1', ?1, 'rechnung.pdf')", [&id]).unwrap();
        assert!(body_cache_usable(&conn, &id));
    }
}

#[cfg(test)]
mod copy_tests {
    use super::*;
    use crate::test_support::{seed_account, seed_folder, seed_mail, temp_db, SeedMail};

    fn mail_in_own_account(conn: &rusqlite::Connection) -> (String, String) {
        let account = seed_account(conn, "anna@studio-halde.example");
        let inbox = seed_folder(conn, &account, "inbox");
        let mail = seed_mail(conn, &SeedMail { account_id: &account, folder_id: &inbox, from_email: "post@kunde.example", date: "2026-07-23T19:11:00Z", ..Default::default() });
        (account, mail)
    }

    fn folder_in_other_account(conn: &rusqlite::Connection, folder_type: &str) -> (String, String) {
        let other = seed_account(conn, "info@studio-halde.example");
        let folder = seed_folder(conn, &other, folder_type);
        (other, folder)
    }

    #[test]
    fn plans_a_copy_into_a_folder_of_another_account() {
        let db = temp_db();
        let (other, offers, mail) = {
            let conn = db.lock_db();
            let (_, mail) = mail_in_own_account(&conn);
            conn.execute("UPDATE mails SET is_read = 1, is_starred = 1 WHERE id = ?1", [&mail]).unwrap();
            let (other, offers) = folder_in_other_account(&conn, "custom");
            conn.execute("UPDATE folders SET path = 'Angebote' WHERE id = ?1", [&offers]).unwrap();
            (other, offers, mail)
        };

        let plan = copy_plan(&db, &mail, &offers).unwrap();
        assert_eq!(plan.dest_account_id, other);
        assert_eq!(plan.dest_path, "Angebote");
        assert_eq!(plan.flags, vec!["\\Seen", "\\Flagged"]);
        assert_eq!(plan.internal_date.as_deref(), Some("23-Jul-2026 19:11:00 +0000"));
    }

    #[test]
    fn an_unread_mail_without_a_star_carries_no_flags() {
        let db = temp_db();
        let (offers, mail) = {
            let conn = db.lock_db();
            let (_, mail) = mail_in_own_account(&conn);
            (folder_in_other_account(&conn, "custom").1, mail)
        };

        assert!(copy_plan(&db, &mail, &offers).unwrap().flags.is_empty());
    }

    #[test]
    fn refuses_a_local_folder() {
        let db = temp_db();
        let (local, mail) = {
            let conn = db.lock_db();
            let (_, mail) = mail_in_own_account(&conn);
            let (_, local) = folder_in_other_account(&conn, "custom");
            conn.execute("UPDATE folders SET is_local = 1 WHERE id = ?1", [&local]).unwrap();
            (local, mail)
        };

        assert_eq!(copy_plan(&db, &mail, &local), Err(COPY_NEEDS_SERVER_FOLDER.to_string()));
    }

    #[test]
    fn refuses_the_drafts_of_another_account() {
        let db = temp_db();
        let (drafts, mail) = {
            let conn = db.lock_db();
            let (_, mail) = mail_in_own_account(&conn);
            (folder_in_other_account(&conn, "drafts").1, mail)
        };

        assert_eq!(copy_plan(&db, &mail, &drafts), Err(COPY_NEEDS_SERVER_FOLDER.to_string()));
    }

    #[test]
    fn refuses_a_folder_of_the_mails_own_account() {
        let db = temp_db();
        let (archive, mail) = {
            let conn = db.lock_db();
            let (account, mail) = mail_in_own_account(&conn);
            (seed_folder(&conn, &account, "archive"), mail)
        };

        assert_eq!(copy_plan(&db, &mail, &archive), Err(COPY_NEEDS_SERVER_FOLDER.to_string()));
    }

    #[test]
    fn refuses_an_account_that_takes_no_imap_upload() {
        let db = temp_db();
        let (inbox, mail) = {
            let conn = db.lock_db();
            let (_, mail) = mail_in_own_account(&conn);
            let (other, inbox) = folder_in_other_account(&conn, "inbox");
            conn.execute("UPDATE accounts SET provider = 'google', auth_type = 'oauth' WHERE id = ?1", [&other]).unwrap();
            (inbox, mail)
        };

        assert_eq!(copy_plan(&db, &mail, &inbox), Err(COPY_TARGET_UNSUPPORTED.to_string()));
    }

    #[test]
    fn reports_an_unknown_mail_or_folder() {
        let db = temp_db();
        let (offers, mail) = {
            let conn = db.lock_db();
            let (_, mail) = mail_in_own_account(&conn);
            (folder_in_other_account(&conn, "custom").1, mail)
        };

        assert!(copy_plan(&db, "nope", &offers).is_err());
        assert!(copy_plan(&db, &mail, "nope").is_err());
    }
}

#[cfg(test)]
mod pop3_tests {
    use super::*;
    use crate::test_support::{seed_account, seed_folder, seed_mail, temp_db, SeedMail};

    #[test]
    fn api_type_of_pop3_wins_over_the_provider() {
        assert!(matches!(api_type_of("custom", "password", "pop3"), ApiType::Pop3));
        assert!(matches!(api_type_of("google", "oauth", "pop3"), ApiType::Pop3));
        assert!(matches!(api_type_of("google", "oauth", "imap"), ApiType::Gmail));
        assert!(matches!(api_type_of("microsoft", "oauth", "imap"), ApiType::Outlook));
        assert!(matches!(api_type_of("custom", "password", "imap"), ApiType::Imap));
    }

    #[test]
    fn pop3_accounts_are_recognised_by_account_and_by_mail() {
        let db = temp_db();
        let (account, mail) = {
            let conn = db.lock_db();
            let account = seed_account(&conn, "anna@studio-halde.example");
            let folder = seed_folder(&conn, &account, "inbox");
            let mail = seed_mail(&conn, &SeedMail { account_id: &account, folder_id: &folder, ..Default::default() });
            assert!(!is_pop3_account(&conn, &account));
            conn.execute("UPDATE accounts SET incoming_protocol = 'pop3' WHERE id = ?1", [&account]).unwrap();
            assert!(is_pop3_account(&conn, &account));
            assert!(!is_pop3_account(&conn, "missing"));
            (account, mail)
        };
        assert!(matches!(get_api_type(&db, &account).0, ApiType::Pop3));
        assert!(mail_is_pop3(&db, &mail));
        assert!(!mail_is_pop3(&db, "missing"));
    }

    #[tokio::test]
    async fn pop3_body_is_loaded_from_the_source() {
        let db = temp_db();
        let (mail, missing) = {
            let conn = db.lock_db();
            let account = seed_account(&conn, "anna@studio-halde.example");
            conn.execute("UPDATE accounts SET incoming_protocol = 'pop3' WHERE id = ?1", [&account]).unwrap();
            let inbox = seed_folder(&conn, &account, "inbox");
            let [mail, missing] = [(), ()].map(|_| seed_mail(&conn, &SeedMail { account_id: &account, folder_id: &inbox, ..Default::default() }));
            conn.execute("UPDATE mails SET body_html = '', body_text = '', has_attachments = 1", []).unwrap();
            (mail, missing)
        };
        let source = "From: Anna Weber <anna@kunde.example>\r\nSubject: Angebot\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"x\"\r\n\r\n--x\r\nContent-Type: text/plain\r\n\r\nHallo aus der Rohdatei\r\n--x\r\nContent-Type: application/pdf; name=\"Angebot.pdf\"\r\nContent-Disposition: attachment; filename=\"Angebot.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\nJVBERi0xLjQ=\r\n--x--\r\n";
        crate::pop3::store::write_source(&db.data_dir, &mail, source.as_bytes()).unwrap();

        let loaded = pop3_load_body(&db, &mail).await.unwrap();

        assert!(loaded.body_text.contains("Hallo aus der Rohdatei"));
        let attachments: i64 = db
            .lock_db()
            .query_row("SELECT COUNT(*) FROM attachments WHERE mail_id = ?1 AND filename = 'Angebot.pdf'", [&mail], |r| r.get(0))
            .unwrap();
        assert_eq!(attachments, 1);
        assert!(pop3_load_body(&db, &missing).await.is_err());
        crate::pop3::store::write_source(&db.data_dir, &missing, b"").unwrap();
        assert!(pop3_load_body(&db, &missing).await.is_err());
    }

    struct Target {
        db: Database,
        mail: String,
        account: String,
        inbox: String,
    }

    fn target() -> Target {
        let db = temp_db();
        let (mail, account, inbox) = {
            let conn = db.lock_db();
            let source = seed_account(&conn, "info@studio-halde.example");
            let folder = seed_folder(&conn, &source, "inbox");
            let mail = seed_mail(&conn, &SeedMail { account_id: &source, folder_id: &folder, date: "2026-07-23T19:11:00Z", ..Default::default() });
            conn.execute("UPDATE mails SET is_read = 1, is_starred = 1 WHERE id = ?1", [&mail]).unwrap();
            let account = seed_account(&conn, "anna@studio-halde.example");
            conn.execute("UPDATE accounts SET incoming_protocol = 'pop3' WHERE id = ?1", [&account]).unwrap();
            let inbox = seed_folder(&conn, &account, "inbox");
            (mail, account, inbox)
        };
        Target { db, mail, account, inbox }
    }

    fn raw(body: &str) -> Vec<u8> {
        format!("From: Anna Weber <anna@kunde.example>\r\nSubject: Angebot\r\nMessage-ID: <angebot@kunde.example>\r\nDate: Mon, 01 Jun 2026 10:00:00 +0000\r\n\r\n{body}\r\n").into_bytes()
    }

    async fn copy(t: &Target, bytes: &[u8]) -> Result<(), String> {
        let plan = copy_plan(&t.db, &t.mail, &t.inbox)?;
        copy_into_pop3(&t.db, &plan, &t.inbox, bytes).await
    }

    fn rows(t: &Target) -> Vec<String> {
        let conn = t.db.lock_db();
        let mut stmt = conn.prepare("SELECT id FROM mails WHERE folder_id = ?1 ORDER BY rowid").unwrap();
        let ids = stmt.query_map([&t.inbox], |r| r.get(0)).unwrap().map(Result::unwrap).collect();
        ids
    }

    fn sources(t: &Target) -> usize {
        std::fs::read_dir(t.db.data_dir.join("mail_sources")).map_or(0, |d| d.count())
    }

    fn counts(t: &Target) -> (i64, i64) {
        t.db.lock_db()
            .query_row("SELECT total_count, unread_count FROM folders WHERE id = ?1", [&t.inbox], |r| Ok((r.get(0)?, r.get(1)?)))
            .unwrap()
    }

    #[test]
    fn a_pop3_account_takes_copies_also_into_local_folders() {
        let t = target();
        assert_eq!(copy_plan(&t.db, &t.mail, &t.inbox).unwrap().dest_account_id, t.account);
        t.db.lock_db().execute("UPDATE folders SET is_local = 1, folder_type = 'custom' WHERE id = ?1", [&t.inbox]).unwrap();
        assert!(copy_plan(&t.db, &t.mail, &t.inbox).is_ok());
        t.db.lock_db().execute("UPDATE folders SET folder_type = 'drafts' WHERE id = ?1", [&t.inbox]).unwrap();
        assert_eq!(copy_plan(&t.db, &t.mail, &t.inbox), Err(COPY_NEEDS_SERVER_FOLDER.to_string()));
    }

    #[test]
    fn a_pop3_account_takes_no_copy_of_its_own_mail() {
        let t = target();
        let own = {
            let conn = t.db.lock_db();
            seed_mail(&conn, &SeedMail { account_id: &t.account, folder_id: &t.inbox, ..Default::default() })
        };
        assert_eq!(copy_plan(&t.db, &own, &t.inbox), Err(COPY_NEEDS_SERVER_FOLDER.to_string()));
    }

    #[tokio::test]
    async fn pop3_copy_stores_the_source_without_a_uidl_row() {
        let t = target();
        let bytes = raw("Hallo");
        copy(&t, &bytes).await.unwrap();

        let ids = rows(&t);
        assert_eq!(ids.len(), 1);
        assert_eq!(crate::pop3::store::read_source(&t.db.data_dir, &ids[0]).unwrap(), bytes);
        assert_eq!(sources(&t), 1);
        assert_eq!(counts(&t), (1, 0));
        let conn = t.db.lock_db();
        let (read, starred, date, body): (bool, bool, String, String) = conn
            .query_row("SELECT is_read, is_starred, date, body_text FROM mails WHERE id = ?1", [&ids[0]], |r| {
                Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
            })
            .unwrap();
        assert!(read && starred);
        assert_eq!(date, "2026-06-01T10:00:00Z");
        assert!(body.contains("Hallo"));
        let uidls: i64 = conn.query_row("SELECT COUNT(*) FROM pop3_uidls", [], |r| r.get(0)).unwrap();
        assert_eq!(uidls, 0);
    }

    #[tokio::test]
    async fn pop3_copy_without_a_date_header_takes_the_source_date() {
        let t = target();
        t.db.lock_db().execute("UPDATE mails SET is_read = 0 WHERE id = ?1", [&t.mail]).unwrap();
        copy(&t, b"Subject: Ohne Datum\r\n\r\nHallo\r\n").await.unwrap();

        let id = rows(&t)[0].clone();
        let date: String = t.db.lock_db().query_row("SELECT date FROM mails WHERE id = ?1", [&id], |r| r.get(0)).unwrap();
        assert_eq!(date, "2026-07-23T19:11:00Z");
        assert_eq!(counts(&t), (1, 1));
    }

    #[tokio::test]
    async fn pop3_copy_of_identical_bytes_adds_no_second_row() {
        let t = target();
        let bytes = raw("Hallo");
        copy(&t, &bytes).await.unwrap();
        copy(&t, &bytes).await.unwrap();

        assert_eq!(rows(&t).len(), 1);
        assert_eq!(sources(&t), 1);
        assert_eq!(counts(&t), (1, 0));
    }

    #[tokio::test]
    async fn a_failed_copy_keeps_a_mail_a_sync_has_claimed_meanwhile() {
        let t = target();
        t.db.lock_db()
            .execute_batch(
                "CREATE TRIGGER claim AFTER INSERT ON mails BEGIN
                     INSERT INTO pop3_uidls (account_id, uidl, mail_id) VALUES (NEW.account_id, 'u1', NEW.id);
                 END;
                 CREATE TRIGGER fail BEFORE UPDATE OF is_starred ON mails BEGIN SELECT RAISE(ABORT, 'disk full'); END;",
            )
            .unwrap();
        let bytes = raw("Hallo");
        assert!(copy(&t, &bytes).await.is_err());

        let ids = rows(&t);
        assert_eq!(ids.len(), 1);
        assert_eq!(crate::pop3::store::read_source(&t.db.data_dir, &ids[0]).unwrap(), bytes);
        assert_eq!(counts(&t), (1, 0));
    }

    #[tokio::test]
    async fn a_failed_copy_leaves_nothing_behind() {
        let t = target();
        t.db.lock_db()
            .execute_batch("CREATE TRIGGER fail BEFORE UPDATE OF is_starred ON mails BEGIN SELECT RAISE(ABORT, 'disk full'); END;")
            .unwrap();
        assert!(copy(&t, &raw("Hallo")).await.is_err());
        assert_eq!((rows(&t).len(), sources(&t), counts(&t)), (0, 0, (0, 0)));
    }

    #[tokio::test]
    async fn pop3_copy_of_a_different_twin_keeps_both_mails() {
        let t = target();
        let (first, second) = (raw("Erste Fassung"), raw("Zweite Fassung"));
        copy(&t, &first).await.unwrap();
        copy(&t, &second).await.unwrap();

        let ids = rows(&t);
        assert_eq!(ids.len(), 2);
        assert_eq!(crate::pop3::store::read_source(&t.db.data_dir, &ids[0]).unwrap(), first);
        assert_eq!(crate::pop3::store::read_source(&t.db.data_dir, &ids[1]).unwrap(), second);
        assert_eq!(sources(&t), 2);
        assert_eq!(counts(&t), (2, 0));
    }

    #[tokio::test]
    async fn pop3_copy_beside_a_twin_without_source_stores_its_own_row() {
        let t = target();
        let bytes = raw("Hallo");
        copy(&t, &bytes).await.unwrap();
        let first = rows(&t)[0].clone();
        std::fs::remove_file(crate::pop3::store::source_path(&t.db.data_dir, &first)).unwrap();
        copy(&t, &bytes).await.unwrap();

        let ids = rows(&t);
        assert_eq!(ids.len(), 2);
        assert_eq!(crate::pop3::store::read_source(&t.db.data_dir, &ids[1]).unwrap(), bytes);
    }

    #[tokio::test]
    async fn a_failed_pop3_copy_leaves_nothing_behind() {
        let t = target();
        assert!(copy(&t, b"").await.is_err());
        t.db.lock_db()
            .execute_batch("CREATE TRIGGER refuse_body BEFORE UPDATE OF body_text ON mails BEGIN SELECT RAISE(ABORT, 'refused'); END")
            .unwrap();
        assert!(copy(&t, &raw("Hallo")).await.is_err());
        t.db.lock_db()
            .execute_batch("CREATE TRIGGER refuse_row BEFORE INSERT ON mails BEGIN SELECT RAISE(IGNORE); END")
            .unwrap();
        assert!(copy(&t, &raw("Hallo")).await.is_err());

        assert!(rows(&t).is_empty());
        assert_eq!(sources(&t), 0);
        assert_eq!(counts(&t), (0, 0));
    }

    #[tokio::test]
    async fn the_source_of_a_pop3_mail_is_read_from_disk() {
        let t = target();
        let bytes = raw("Hallo");
        crate::pop3::store::write_source(&t.db.data_dir, &t.mail, &bytes).unwrap();
        t.db.lock_db()
            .execute("UPDATE accounts SET incoming_protocol = 'pop3' WHERE id = (SELECT account_id FROM mails WHERE id = ?1)", [&t.mail])
            .unwrap();
        let pool = ImapPool::new();
        let fetch = || crate::export::source::fetch_raw_message(&t.db, &pool, &t.mail);

        assert_eq!(fetch().await.unwrap(), bytes);
        crate::pop3::store::write_source(&t.db.data_dir, &t.mail, b"").unwrap();
        assert!(!fetch().await.unwrap_err().auth);
        std::fs::remove_file(crate::pop3::store::source_path(&t.db.data_dir, &t.mail)).unwrap();
        assert!(!fetch().await.unwrap_err().auth);
    }
}

#[cfg(test)]
mod pop3_action_tests {
    use super::*;
    use crate::test_support::{seed_account, seed_folder, seed_mail, temp_db, SeedMail};

    struct Env {
        db: Database,
        account: String,
        inbox: String,
        archive: String,
        trash: String,
        spam: String,
    }

    fn env() -> Env {
        let db = temp_db();
        let (account, [inbox, archive, trash, spam]) = {
            let conn = db.lock_db();
            let account = seed_account(&conn, "anna@studio-halde.example");
            conn.execute("UPDATE accounts SET incoming_protocol = 'pop3' WHERE id = ?1", [&account]).unwrap();
            let folders = ["inbox", "archive", "trash", "spam"].map(|t| seed_folder(&conn, &account, t));
            (account, folders)
        };
        Env { db, account, inbox, archive, trash, spam }
    }

    fn mail(e: &Env, folder: &str, message_id: &str) -> String {
        let conn = e.db.lock_db();
        let id = seed_mail(&conn, &SeedMail { account_id: &e.account, folder_id: folder, ..Default::default() });
        conn.execute("UPDATE mails SET message_id = ?1 WHERE id = ?2", [message_id, &id]).unwrap();
        conn.execute("INSERT INTO pop3_uidls (account_id, uidl, mail_id) VALUES (?1, ?2, ?2)", [&e.account, &id])
            .unwrap();
        conn.execute("UPDATE folders SET total_count = total_count + 1, unread_count = unread_count + 1 WHERE id = ?1", [folder])
            .unwrap();
        crate::pop3::store::write_source(&e.db.data_dir, &id, b"Subject: Angebot\r\n\r\nHallo").unwrap();
        std::fs::create_dir_all(e.db.data_dir.join("attachments").join(&id)).unwrap();
        id
    }

    fn folder_of(e: &Env, mail_id: &str) -> Option<String> {
        e.db.lock_db().query_row("SELECT folder_id FROM mails WHERE id = ?1", [mail_id], |r| r.get(0)).ok()
    }

    fn counts(e: &Env, folder: &str) -> (i64, i64) {
        e.db.lock_db()
            .query_row("SELECT total_count, unread_count FROM folders WHERE id = ?1", [folder], |r| Ok((r.get(0)?, r.get(1)?)))
            .unwrap()
    }

    fn marked(e: &Env, mail_id: &str) -> bool {
        e.db.lock_db()
            .query_row("SELECT local_deleted_at IS NOT NULL FROM pop3_uidls WHERE mail_id = ?1", [mail_id], |r| r.get(0))
            .unwrap()
    }

    fn queued(e: &Env) -> i64 {
        e.db.lock_db().query_row("SELECT COUNT(*) FROM pending_ops", [], |r| r.get(0)).unwrap()
    }

    fn files_exist(e: &Env, mail_id: &str) -> (bool, bool) {
        (crate::pop3::store::has_source(&e.db.data_dir, mail_id), e.db.data_dir.join("attachments").join(mail_id).exists())
    }

    #[test]
    fn pop3_toggle_read_is_local_only() {
        let e = env();
        let id = mail(&e, &e.inbox, "<a@studio-halde.example>");
        assert_eq!(toggle_read_locally(&e.db, &id), Ok((true, None)));
        assert_eq!(counts(&e, &e.inbox), (1, 0));
        assert_eq!(toggle_read_locally(&e.db, &id), Ok((false, None)));
        assert_eq!((counts(&e, &e.inbox), queued(&e)), ((1, 1), 0));
    }

    #[test]
    fn pop3_toggle_star_is_local_only() {
        let e = env();
        let id = mail(&e, &e.inbox, "<a@studio-halde.example>");
        assert_eq!(toggle_star_locally(&e.db, &id), Ok((true, None)));
        assert_eq!(toggle_star_locally(&e.db, &id), Ok((false, None)));
        assert_eq!(queued(&e), 0);
    }

    #[test]
    fn pop3_move_between_folders_is_local() {
        let e = env();
        let id = mail(&e, &e.inbox, "<a@studio-halde.example>");
        move_mail_locally(&e.db, &id, &e.spam).unwrap();
        assert_eq!(folder_of(&e, &id), Some(e.spam.clone()));
        assert_eq!((counts(&e, &e.inbox), counts(&e, &e.spam)), ((0, 0), (1, 1)));
        assert_eq!((queued(&e), marked(&e, &id)), (0, false));
    }

    #[test]
    fn a_pop3_mail_cannot_move_into_another_account() {
        let e = env();
        let id = mail(&e, &e.inbox, "<a@studio-halde.example>");
        let foreign = {
            let conn = e.db.lock_db();
            let other = seed_account(&conn, "info@studio-halde.example");
            seed_folder(&conn, &other, "inbox")
        };
        assert!(move_mail_locally(&e.db, &id, &foreign).is_err());
        assert_eq!(folder_of(&e, &id), Some(e.inbox.clone()));
        assert_eq!(counts(&e, &e.inbox), (1, 1));
    }

    #[test]
    fn pop3_archive_is_local() {
        let e = env();
        let local = {
            let conn = e.db.lock_db();
            let local = seed_folder(&conn, &e.account, "custom");
            conn.execute("UPDATE folders SET is_local = 1 WHERE id = ?1", [&local]).unwrap();
            local
        };
        for source in [&e.inbox, &local] {
            let id = mail(&e, source, "");
            pop3_archive_mail(&e.db, &id).unwrap();
            pop3_archive_mail(&e.db, &id).unwrap();
            assert_eq!(folder_of(&e, &id), Some(e.archive.clone()));
            assert_eq!(counts(&e, source), (0, 0));
            assert!(!marked(&e, &id));
        }
        assert_eq!((counts(&e, &e.archive), queued(&e)), ((2, 2), 0));
    }

    #[test]
    fn moving_to_trash_does_not_mark_server_delete() {
        let e = env();
        let id = mail(&e, &e.inbox, "<a@studio-halde.example>");
        pop3_trash_mail(&e.db, &id, false).unwrap();
        assert_eq!(folder_of(&e, &id), Some(e.trash.clone()));
        assert_eq!((marked(&e, &id), queued(&e), files_exist(&e, &id)), (false, 0, (true, true)));
    }

    #[test]
    fn permanent_delete_marks_uidl() {
        let e = env();
        let trashed = mail(&e, &e.trash, "<a@studio-halde.example>");
        pop3_trash_mail(&e.db, &trashed, false).unwrap();
        assert_eq!(folder_of(&e, &trashed), None);
        assert_eq!((marked(&e, &trashed), files_exist(&e, &trashed)), (true, (true, false)));
        assert_eq!((counts(&e, &e.trash), queued(&e)), ((0, 0), 0));
        assert_eq!(pop3_trash_mail(&e.db, &trashed, false), Ok(()));
    }

    #[test]
    fn replacing_a_draft_never_destroys_a_received_mail() {
        let e = env();
        let fetched = mail(&e, &e.inbox, "<a@studio-halde.example>");
        let pruned = mail(&e, &e.inbox, "<b@studio-halde.example>");
        e.db.lock_db().execute("DELETE FROM pop3_uidls WHERE mail_id = ?1", [&pruned]).unwrap();
        for id in [&fetched, &pruned] {
            for _ in 0..2 {
                pop3_trash_mail(&e.db, id, true).unwrap();
                assert_eq!(folder_of(&e, id), Some(e.trash.clone()));
                assert_eq!(files_exist(&e, id), (true, true));
            }
        }
        assert!(!marked(&e, &fetched));
        assert_eq!((counts(&e, &e.trash), counts(&e, &e.inbox)), ((2, 2), (0, 0)));
    }

    #[test]
    fn replacing_a_local_draft_removes_it() {
        let e = env();
        let draft = {
            let conn = e.db.lock_db();
            let drafts = seed_folder(&conn, &e.account, "drafts");
            seed_mail(&conn, &SeedMail { account_id: &e.account, folder_id: &drafts, ..Default::default() })
        };
        pop3_trash_mail(&e.db, &draft, true).unwrap();
        assert_eq!(folder_of(&e, &draft), None);
    }

    #[test]
    fn purging_checks_the_folder_itself() {
        let e = env();
        let id = mail(&e, &e.inbox, "<a@studio-halde.example>");
        assert_eq!(pop3_purge_or_target(&e.db, &id, false), Ok(Some(e.trash.clone())));
        assert_eq!((folder_of(&e, &id), marked(&e, &id)), (Some(e.inbox.clone()), false));
    }

    #[test]
    fn permanent_delete_drops_the_source_of_a_mail_without_a_server_copy() {
        let e = env();
        let id = mail(&e, &e.trash, "<a@studio-halde.example>");
        e.db.lock_db().execute("DELETE FROM pop3_uidls", []).unwrap();
        pop3_trash_mail(&e.db, &id, false).unwrap();
        assert_eq!(files_exist(&e, &id), (false, false));
    }

    #[test]
    fn without_a_trash_folder_nothing_is_deleted() {
        let e = env();
        let id = mail(&e, &e.inbox, "<a@studio-halde.example>");
        e.db.lock_db().execute("DELETE FROM folders WHERE id = ?1", [&e.trash]).unwrap();
        assert!(pop3_trash_mail(&e.db, &id, false).is_err());
        assert_eq!((folder_of(&e, &id), marked(&e, &id)), (Some(e.inbox.clone()), false));
    }

    #[test]
    fn empty_trash_marks_all_uidls() {
        let e = env();
        let first = mail(&e, &e.trash, "<a@studio-halde.example>");
        let second = mail(&e, &e.trash, "<b@studio-halde.example>");
        let kept = mail(&e, &e.inbox, "<c@studio-halde.example>");
        assert_eq!(pop3_empty_folder(&e.db, &e.account, "trash"), Ok(2));
        for id in [&first, &second] {
            assert_eq!((folder_of(&e, id), marked(&e, id), files_exist(&e, id).1), (None, true, false));
        }
        assert_eq!((marked(&e, &kept), files_exist(&e, &kept)), (false, (true, true)));
        assert_eq!((counts(&e, &e.trash), queued(&e)), ((0, 0), 0));
        assert_eq!(pop3_empty_folder(&e.db, &e.account, "trash"), Ok(0));
        assert!(pop3_empty_folder(&e.db, &e.account, "drafts").is_err());
    }

    #[test]
    fn counts_only_mails_whose_server_copy_would_go() {
        let e = env();
        let trashed = mail(&e, &e.trash, "<a@studio-halde.example>");
        let inbox = mail(&e, &e.inbox, "<b@studio-halde.example>");
        let gone = mail(&e, &e.trash, "<c@studio-halde.example>");
        let local = mail(&e, &e.trash, "<d@studio-halde.example>");
        {
            let conn = e.db.lock_db();
            conn.execute("UPDATE pop3_uidls SET state = 'server_deleted' WHERE mail_id = ?1", [&gone]).unwrap();
            conn.execute("DELETE FROM pop3_uidls WHERE mail_id = ?1", [&local]).unwrap();
        }
        let ids = [trashed.clone(), inbox, gone, local, "missing".to_string()];
        let count = || count_server_deletes(&e.db.lock_db(), &ids).unwrap();
        let set = |sql: &str| e.db.lock_db().execute(sql, []).unwrap();

        set("UPDATE accounts SET pop3_delete_with_local = 0");
        assert_eq!(count(), 0);
        set("UPDATE accounts SET pop3_delete_with_local = 1");
        assert_eq!(count(), 1);
        set("UPDATE pop3_uidls SET state = 'restored' WHERE state = 'stored'");
        assert_eq!(count(), 1);
        set("UPDATE accounts SET incoming_protocol = 'imap'");
        assert_eq!(count(), 0);
    }

    #[test]
    fn pop3_twins_stay_visible_and_match_the_counter() {
        let e = env();
        let first = mail(&e, &e.inbox, "<a@studio-halde.example>");
        let second = mail(&e, &e.inbox, "<other@studio-halde.example>");
        let conn = e.db.lock_db();
        conn.execute("UPDATE mails SET message_id = '<a@studio-halde.example>', uid = 7 WHERE id = ?1", [&second]).unwrap();
        conn.execute("UPDATE mails SET is_starred = 1 WHERE id IN (?1, ?2)", [&first, &second]).unwrap();

        let listed = list_mails_inner(&conn, &e.inbox, None, None, &None, None).unwrap();
        assert_eq!(listed.len(), 2);
        assert_eq!(count_starred(&conn), Ok(2));
    }

    #[test]
    fn a_twin_in_the_target_folder_keeps_both_mails() {
        let e = env();
        let ids: Vec<String> = (0..3)
            .map(|_| {
                let id = mail(&e, &e.inbox, "<a@studio-halde.example>");
                pop3_trash_mail(&e.db, &id, false).unwrap();
                id
            })
            .collect();
        for id in &ids {
            assert_eq!(folder_of(&e, id), Some(e.trash.clone()));
        }
        let synthetic: i64 = e.db.lock_db()
            .query_row("SELECT COUNT(DISTINCT uid) FROM mails WHERE uid > 0", [], |r| r.get(0))
            .unwrap();
        assert_eq!((synthetic, counts(&e, &e.trash)), (2, (3, 3)));

        move_mail_locally(&e.db, &ids[1], &e.inbox).unwrap();
        move_mail_locally(&e.db, &ids[2], &e.inbox).unwrap();
        pop3_archive_mail(&e.db, &ids[2]).unwrap();
        assert_eq!(folder_of(&e, &ids[1]), Some(e.inbox.clone()));
        assert_eq!(folder_of(&e, &ids[2]), Some(e.archive.clone()));
        let uid: Option<i64> = e.db.lock_db()
            .query_row("SELECT uid FROM mails WHERE id = ?1", [&ids[2]], |r| r.get(0))
            .unwrap();
        assert_eq!(uid, None);
    }
}
