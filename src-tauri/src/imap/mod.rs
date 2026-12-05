pub mod client;

use std::collections::{HashMap, HashSet};

use anyhow::{Context, Result};
use mail_parser::{MessageParser, MimeHeaders};
use tauri::Emitter;

use crate::db::Database;
use crate::models::{Folder, SyncProgress, SyncStats};

pub use client::ImapClient;
pub type ImapSession = ImapClient;

/// Owned data extracted from a single IMAP fetch
struct FetchedMail {
    uid: u32,
    raw_bytes: Vec<u8>,
    flags: Vec<String>,
    size: u32,
    internal_date: Option<chrono::DateTime<chrono::Utc>>,
}

/// Connect to an IMAP server with TLS and login.
pub async fn connect(
    host: &str,
    port: u16,
    email: &str,
    password: &str,
) -> Result<ImapSession> {
    ImapClient::connect(host, port, email, password).await
}

/// Connect using the appropriate auth method (password or OAuth).
pub async fn connect_with_auth(
    host: &str,
    port: u16,
    email: &str,
    auth_type: &str,
    credential: &str,
) -> Result<ImapSession> {
    if auth_type == "oauth" {
        ImapClient::connect_oauth(host, port, email, credential).await
    } else {
        ImapClient::connect(host, port, email, credential).await
    }
}

/// Test IMAP connection: connect, login, list mailboxes, logout
pub async fn test_connection(
    host: &str,
    port: u16,
    email: &str,
    password: &str,
) -> Result<String> {
    let mut session = connect(host, port, email, password).await?;

    let mailboxes = session
        .list(Some(""), Some("*"))
        .await
        .context("Failed to list mailboxes")?;

    let count = mailboxes.len();
    let _ = session.logout().await;
    Ok(format!("Connection successful. Found {} folders.", count))
}

pub async fn test_connection_with_auth(
    host: &str,
    port: u16,
    email: &str,
    auth_type: &str,
    credential: &str,
) -> Result<String> {
    let mut session = connect_with_auth(host, port, email, auth_type, credential).await?;

    let mailboxes = session
        .list(Some(""), Some("*"))
        .await
        .context("Failed to list mailboxes")?;

    let count = mailboxes.len();
    let _ = session.logout().await;
    Ok(format!("Connection successful. Found {} folders.", count))
}

/// Sync IMAP folders to the local database
pub async fn sync_folders(
    session: &mut ImapSession,
    account_id: &str,
    db: &Database,
) -> Result<Vec<Folder>> {
    let mailbox_results = session
        .list(Some(""), Some("*"))
        .await
        .context("Failed to list mailboxes")?;

    let conn = db.lock_db();
    let mut folders = Vec::new();

    // Gmail-Erkennung: Prüfen ob [Gmail] oder [Google Mail] Namespace existiert
    let is_gmail = mailbox_results.iter().any(|m| {
        let p = m.name.to_lowercase();
        p.starts_with("[gmail]") || p.starts_with("[google mail]")
    });

    conn.execute_batch("BEGIN IMMEDIATE")?;

    let result = (|| -> Result<()> {
        for entry in &mailbox_results {
            // Skip non-selectable folders (e.g. [Gmail], [Google Mail] containers)
            let is_noselect = entry.attributes.iter().any(|attr| {
                let a = attr.to_lowercase();
                a.contains("noselect") || a.contains("nonexistent")
            });
            if is_noselect {
                continue;
            }

            let path = &entry.name;
            let path_lower = path.to_lowercase();

            // Skip Gmail namespace containers
            if path_lower == "[gmail]" || path_lower == "[google mail]" {
                continue;
            }

            // Bei Gmail: Nur echte Systemordner synchronisieren (INBOX + [Google Mail]/...)
            // Custom Labels (Top-Level-Ordner ohne Präfix) werden übersprungen.
            if is_gmail
                && path_lower != "inbox"
                && !path_lower.starts_with("[gmail]/")
                && !path_lower.starts_with("[google mail]/")
            {
                continue;
            }

            // Bei Gmail: Virtuelle Ordner überspringen — Starred und Important
            if is_gmail {
                let last_seg = path_lower.rsplit('/').next().unwrap_or(&path_lower);
                let is_virtual_by_path = matches!(
                    last_seg,
                    "starred" | "markiert" | "favoris" | "destacados" | "con estrella"
                        | "important" | "wichtig" | "importants" | "importantes"
                );

                let is_virtual_by_attr = entry.attributes.iter().any(|attr| {
                    let a = attr.to_lowercase();
                    a.contains("\\flagged") || a.contains("flagged")
                        || a.contains("\\important") || a.contains("important")
                });

                if is_virtual_by_path || is_virtual_by_attr {
                    log::debug!("Gmail: Überspringe virtuellen Ordner '{}'", path);
                    continue;
                }
            }

            let raw_name = path.rsplit('/').next().unwrap_or(path);
            let raw_name = raw_name.rsplit('.').next().unwrap_or(raw_name);
            let name = utf7_imap::decode_utf7_imap(raw_name.to_string());

            let folder_type = detect_folder_type(path, &entry.attributes);

            log::debug!(
                "Sync Ordner: path='{}', name='{}', type='{}', attrs={:?}",
                path, name, folder_type, entry.attributes
            );

            let folder_id: String = {
                let existing: Option<String> = conn
                    .query_row(
                        "SELECT id FROM folders WHERE account_id = ?1 AND path = ?2",
                        rusqlite::params![account_id, path],
                        |row| row.get(0),
                    )
                    .ok();

                if let Some(id) = existing {
                    conn.execute(
                        "UPDATE folders SET name = ?1, folder_type = ?2, path = ?3, is_local = 0 WHERE id = ?4",
                        rusqlite::params![name, folder_type, path, id],
                    )?;
                    id
                } else {
                    let id = uuid::Uuid::new_v4().to_string();
                    conn.execute(
                        "INSERT INTO folders (id, account_id, name, folder_type, path, is_local) VALUES (?1, ?2, ?3, ?4, ?5, 0)",
                        rusqlite::params![id, account_id, name, folder_type, path],
                    )?;
                    id
                }
            };

            // Bei Gmail: Duplikat-Systemordner auflösen
            if is_gmail && folder_type != "custom" {
                let other: Option<(String, String)> = conn
                    .query_row(
                        "SELECT id, path FROM folders WHERE account_id = ?1 AND folder_type = ?2 AND id != ?3",
                        rusqlite::params![account_id, folder_type, folder_id],
                        |row| Ok((row.get(0)?, row.get(1)?)),
                    )
                    .ok();

                if let Some((other_id, other_path)) = other {
                    let (remove_id, remove_is_self) = if path.len() >= other_path.len() {
                        (other_id.clone(), false)
                    } else {
                        (folder_id.clone(), true)
                    };

                    let _ = conn.execute(
                        "DELETE FROM folders WHERE id = ?1",
                        rusqlite::params![remove_id],
                    );

                    if remove_is_self {
                        continue;
                    } else {
                        folders.retain(|f: &Folder| f.id != other_id);
                    }
                }
            }

            folders.push(Folder {
                id: folder_id,
                account_id: account_id.to_string(),
                name: name.to_string(),
                folder_type: folder_type.to_string(),
                path: path.to_string(),
                unread_count: 0,
                total_count: 0,
                is_local: false,
                color: String::new(),
            });
        }
        Ok(())
    })();

    match result {
        Ok(()) => conn.execute_batch("COMMIT")?,
        Err(e) => {
            let _ = conn.execute_batch("ROLLBACK");
            return Err(e);
        }
    }

    // Stale-folder cleanup: remove local non-local folders that no longer exist on server
    let server_paths: HashSet<String> = folders.iter().map(|f| f.path.clone()).collect();
    let stale_folders: Vec<(String, String)> = {
        let mut stmt = conn.prepare(
            "SELECT id, path FROM folders WHERE account_id = ?1 AND is_local = 0"
        )?;
        let rows: Vec<(String, String)> = stmt.query_map(rusqlite::params![account_id], |row| {
            Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
        })?.filter_map(|r| r.ok()).collect();
        rows.into_iter()
            .filter(|(_, path)| !server_paths.contains(path))
            .collect()
    };

    if !stale_folders.is_empty() {
        for (stale_id, stale_path) in &stale_folders {
            let _ = conn.execute("DELETE FROM mails WHERE folder_id = ?1", rusqlite::params![stale_id]);
            let _ = conn.execute("DELETE FROM folders WHERE id = ?1", rusqlite::params![stale_id]);
            log::info!("Removed stale folder '{}' (no longer on server)", stale_path);
        }
    }

    Ok(folders)
}

fn detect_folder_type(
    path: &str,
    attrs: &[String],
) -> &'static str {
    // Phase 1: IMAP special-use attributes (RFC 6154) — authoritative
    for attr in attrs {
        let attr_lower = attr.to_lowercase();
        if attr_lower.contains("inbox") {
            return "inbox";
        }
        if attr_lower.contains("sent") {
            return "sent";
        }
        if attr_lower.contains("drafts") || attr_lower.contains("draft") {
            return "drafts";
        }
        if attr_lower.contains("trash") || attr_lower.contains("deleted") {
            return "trash";
        }
        if attr_lower.contains("junk") || attr_lower.contains("spam") {
            return "spam";
        }
        if attr_lower.contains("archive") || attr_lower.contains("all") {
            return "archive";
        }
    }

    // Phase 2: Path-based fallback
    let lower = path.to_lowercase();
    let last_segment = lower.rsplit('/').next().unwrap_or(&lower);
    let last_segment = last_segment.rsplit('.').next().unwrap_or(last_segment);

    match last_segment {
        "inbox" => "inbox",
        "sent" | "sent mail" | "sent items" | "sent messages" | "gesendet" | "envoy\u{e9}s" | "enviados" => "sent",
        "drafts" | "draft" | "entw\u{fc}rfe" | "brouillons" | "borradores" => "drafts",
        "trash" | "deleted items" | "deleted" | "deleted messages" | "papierkorb" | "bin" | "corbeille" | "papelera" => "trash",
        "spam" | "junk" | "junk e-mail" | "junk-e-mail" | "bulk mail" => "spam",
        "archive" | "all mail" | "alle nachrichten" | "tous les messages" => "archive",
        _ => "custom",
    }
}

/// UID reconciliation + flag sync: EXAMINE the folder, UID FETCH 1:* FLAGS,
/// remove local mails whose UIDs no longer exist on the server, and update
/// flags (read/starred/replied) for existing mails that differ from the server.
/// S/MIME signature parts (smime.p7s) are mail metadata, not attachments:
/// Apple Mail and Outlook hide them. Treated like inline parts so neither the
/// paperclip flag nor the attachment list announces them.
pub fn is_signature_part(filename: &str, mime_type: Option<&str>) -> bool {
    let f = filename.to_ascii_lowercase();
    if f.ends_with(".p7s") || f.ends_with(".p7m") {
        return true;
    }
    matches!(
        mime_type.map(|m| m.to_ascii_lowercase()),
        Some(m) if m.contains("pkcs7-signature") || m.contains("pkcs7-mime") || m.contains("pgp-signature")
    )
}

/// A `file://` URL for a stored attachment, in the three-slash form.
///
/// Worth a function because the obvious `format!("file:///{}", path)` is wrong
/// on every platform whose paths already start with a slash: it yields
/// `file:////Users/...`, and that fourth slash survives decoding, so the reading
/// pane can no longer match the URL against the path it has on file and lists
/// the image as an attachment instead of recognising the body shows it.
pub fn local_file_url(path: &std::path::Path) -> String {
    let posix = path.to_string_lossy().replace('\\', "/");
    format!("file:///{}", posix.trim_start_matches('/'))
}

/// Give a part a name no other part of the same message has taken.
///
/// Senders may leave every inline image nameless: a booking.com confirmation
/// carries nine, each with nothing but a Content-ID. They would all be written
/// to one file and overwrite each other, and since the cid: references in the
/// body are rewritten to that path, every image in the message would end up
/// showing whichever part happened to be stored last.
pub fn unique_filename(name: &str, taken: &mut std::collections::HashSet<String>) -> String {
    if taken.insert(name.to_string()) {
        return name.to_string();
    }
    let (stem, ext) = match name.rfind('.') {
        Some(pos) => (&name[..pos], &name[pos..]),
        None => (name, ""),
    };
    let mut counter = 2;
    loop {
        let candidate = format!("{}_{}{}", stem, counter, ext);
        if taken.insert(candidate.clone()) {
            return candidate;
        }
        counter += 1;
    }
}

/// Whether a part belongs to the message body rather than being a file the
/// sender attached. The one classifier all three sync paths share.
///
/// A Content-ID is *not* evidence of this, which is what the three paths used
/// to assume independently. Exchange stamps one on every part, genuine
/// attachments included — an invoice arrives as
/// `Content-Disposition: attachment` with a Content-ID beside it — so the rule
/// hid real photos, and the reading pane compensated by re-listing inline
/// images the body never displayed. That compensation in turn re-listed
/// signature images whose reference we cannot resolve, which is the bug this
/// replaces.
///
/// `disposition_inline` carries the declared Content-Disposition: `Some(true)`
/// for `inline`, `Some(false)` for `attachment`, `None` when the part has no
/// such header.
pub fn is_body_part(
    filename: &str,
    mime_type: Option<&str>,
    content_id: Option<&str>,
    disposition_inline: Option<bool>,
    has_real_filename: bool,
    body_html: &str,
) -> bool {
    // S/MIME and PGP signatures are message metadata, never a visible file.
    if is_signature_part(filename, mime_type) {
        return true;
    }
    // Only images are ever drawn into a body. Everything else a sender calls
    // inline — PDFs above all — is still a file the user wants to see listed.
    if !mime_type.map(|m| m.starts_with("image/")).unwrap_or(false) {
        return false;
    }
    // A cid: reference in the HTML outranks the declared disposition, because
    // Outlook-style senders declare signature images "attachment" and render
    // them inline anyway.
    // Gmail hands the Content-ID back with its angle brackets, the IMAP path
    // strips them; trim here so every caller can pass the header as it found it.
    let cid = content_id
        .map(|c| c.trim_matches(|ch| ch == '<' || ch == '>'))
        .filter(|c| !c.is_empty());
    if let Some(cid) = cid {
        if body_html.contains(&format!("cid:{}", cid)) {
            return true;
        }
    }
    match disposition_inline {
        // Taken at face value. Apple Mail declares signature images inline
        // without a Content-ID and points at a blob: URL only the sender's own
        // session could load, so no amount of scanning the body confirms it.
        Some(true) => true,
        Some(false) => false,
        // No disposition header at all: an unnamed image carrying a Content-ID
        // is an embedded image whose reference we failed to match.
        None => cid.is_some() && !has_real_filename,
    }
}

/// Server-rejected commands are logged and swallowed (the session is still
/// usable), but timeouts are returned as errors: a timed-out command was
/// dropped mid-read and leaves the response half-consumed in the stream
/// buffer, so the session must not be reused afterwards.
async fn reconcile_and_sync_flags(
    session: &mut ImapSession,
    folder: &Folder,
    db: &Database,
) -> Result<()> {
    // EXAMINE to get read-only access
    match tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.examine(&folder.path),
    ).await {
        Ok(Ok(_)) => {}
        Ok(Err(e)) => {
            log::warn!("reconcile '{}': EXAMINE failed: {}", folder.name, e);
            return Ok(());
        }
        Err(_) => {
            anyhow::bail!("reconcile '{}': EXAMINE timed out", folder.name);
        }
    }

    match tokio::time::timeout(
        std::time::Duration::from_secs(30),
        session.uid_fetch("1:*", "FLAGS"),
    ).await {
        Ok(Ok(fetched)) => {
            // Build server state: UID → (is_read, is_starred, is_replied)
            let mut server_flags: HashMap<u32, (bool, bool, bool)> = HashMap::new();
            for item in &fetched {
                if let Some(uid) = item.uid {
                    let is_read = item.flags.iter().any(|f| f.contains("Seen"));
                    let is_starred = item.flags.iter().any(|f| f.contains("Flagged"));
                    let is_replied = item.flags.iter().any(|f| f.contains("Answered"));
                    server_flags.insert(uid, (is_read, is_starred, is_replied));
                }
            }

            let local_mails: Vec<(String, u32, bool, bool, bool)> = {
                let conn = db.lock_db();
                let mut stmt = match conn.prepare(
                    "SELECT id, uid, is_read, is_starred, is_replied FROM mails WHERE folder_id = ?1 AND uid IS NOT NULL"
                ) {
                    Ok(s) => s,
                    Err(e) => { log::warn!("reconcile '{}': prepare failed: {}", folder.name, e); return Ok(()); }
                };
                stmt.query_map(rusqlite::params![folder.id], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, u32>(1)?,
                        row.get::<_, i32>(2)? != 0,
                        row.get::<_, i32>(3)? != 0,
                        row.get::<_, i32>(4)? != 0,
                    ))
                }).unwrap()
                .filter_map(|r| r.ok())
                .collect()
            };

            let server_uid_set: HashSet<u32> = server_flags.keys().copied().collect();
            let mut stale_ids: Vec<String> = Vec::new();
            let mut flag_updates: Vec<(String, bool, bool, bool)> = Vec::new();

            for (mail_id, uid, local_read, local_starred, local_replied) in &local_mails {
                if let Some(&(server_read, server_starred, server_replied)) = server_flags.get(uid) {
                    if *local_read != server_read || *local_starred != server_starred || *local_replied != server_replied {
                        flag_updates.push((mail_id.clone(), server_read, server_starred, server_replied));
                    }
                } else if !server_uid_set.is_empty() {
                    // UID not on server — stale mail (only if server returned UIDs)
                    stale_ids.push(mail_id.clone());
                }
            }

            if !stale_ids.is_empty() {
                let conn = db.lock_db();
                for stale_id in &stale_ids {
                    let _ = conn.execute(
                        "DELETE FROM mails WHERE id = ?1",
                        rusqlite::params![stale_id],
                    );
                }
                log::info!(
                    "reconcile '{}': removed {} stale mails (UIDs no longer on server)",
                    folder.name, stale_ids.len()
                );
            }

            if !flag_updates.is_empty() {
                let conn = db.lock_db();
                for (mail_id, is_read, is_starred, is_replied) in &flag_updates {
                    let _ = conn.execute(
                        "UPDATE mails SET is_read = ?1, is_starred = ?2, is_replied = ?3 WHERE id = ?4",
                        rusqlite::params![*is_read as i32, *is_starred as i32, *is_replied as i32, mail_id],
                    );
                }
                log::info!(
                    "reconcile '{}': updated flags on {} mails",
                    folder.name, flag_updates.len()
                );
            }
        }
        Ok(Err(e)) => {
            log::warn!("reconcile '{}': UID FETCH FLAGS failed: {}", folder.name, e);
        }
        Err(_) => {
            anyhow::bail!("reconcile '{}': UID FETCH FLAGS timed out", folder.name);
        }
    }
    Ok(())
}

/// Mails synced before the INTERNALDATE fallback may carry their sync time as date.
async fn repair_sync_time_dates(session: &mut ImapSession, folder: &Folder, db: &Database) {
    let checked = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT COALESCE(dates_checked, 0) FROM folders WHERE id = ?1",
            rusqlite::params![folder.id],
            |row| row.get::<_, i64>(0),
        )
        .map(|v| v != 0)
        .unwrap_or(true)
    };
    if checked {
        return;
    }

    match tokio::time::timeout(std::time::Duration::from_secs(15), session.examine(&folder.path)).await {
        Ok(Ok(_)) => {}
        Ok(Err(e)) => {
            log::warn!("date repair '{}': EXAMINE failed: {}", folder.name, e);
            return;
        }
        Err(_) => {
            log::warn!("date repair '{}': EXAMINE timed out", folder.name);
            return;
        }
    }
    let fetched = match tokio::time::timeout(
        std::time::Duration::from_secs(60),
        session.uid_fetch("1:*", "(UID INTERNALDATE)"),
    ).await {
        Ok(Ok(fetched)) => fetched,
        Ok(Err(e)) => {
            log::warn!("date repair '{}': UID FETCH INTERNALDATE failed: {}", folder.name, e);
            return;
        }
        Err(_) => {
            log::warn!("date repair '{}': UID FETCH INTERNALDATE timed out", folder.name);
            return;
        }
    };
    let arrivals: HashMap<u32, chrono::DateTime<chrono::Utc>> = fetched
        .iter()
        .filter_map(|item| Some((item.uid?, item.internal_date?)))
        .collect();
    // Empty answer for a non-empty folder: retry on the next sync
    if arrivals.is_empty() {
        return;
    }

    let fixed = fix_dates_from_arrivals(db, &folder.id, &arrivals);
    {
        let conn = db.lock_db();
        let _ = conn.execute(
            "UPDATE folders SET dates_checked = 1 WHERE id = ?1",
            rusqlite::params![folder.id],
        );
    }
    if fixed > 0 {
        log::info!("date repair '{}': moved {} mails back to their arrival date", folder.name, fixed);
    }
}

const PLAUSIBLE_ARRIVAL_SINCE: i64 = 631_152_000; // 1990-01-01

/// A date days after the server arrival can only be a sync-time stamp.
fn fix_dates_from_arrivals(
    db: &Database,
    folder_id: &str,
    arrivals: &HashMap<u32, chrono::DateTime<chrono::Utc>>,
) -> usize {
    let conn = db.lock_db();
    let stored: Vec<(String, u32, String)> = match conn.prepare(
        "SELECT id, uid, date FROM mails WHERE folder_id = ?1 AND uid IS NOT NULL",
    ) {
        Ok(mut stmt) => stmt
            .query_map(rusqlite::params![folder_id], |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)))
            .map(|rows| rows.filter_map(|r| r.ok()).collect())
            .unwrap_or_default(),
        Err(_) => return 0,
    };

    let mut fixed = 0;
    for (id, uid, date) in stored {
        let (Some(arrival), Ok(stored_date)) = (arrivals.get(&uid), chrono::DateTime::parse_from_rfc3339(&date)) else {
            continue;
        };
        if arrival.timestamp() < PLAUSIBLE_ARRIVAL_SINCE {
            continue;
        }
        if stored_date.with_timezone(&chrono::Utc) - *arrival > chrono::Duration::days(2) {
            let corrected = arrival.format("%Y-%m-%dT%H:%M:%SZ").to_string();
            if conn.execute("UPDATE mails SET date = ?1 WHERE id = ?2", rusqlite::params![corrected, id]).is_ok() {
                fixed += 1;
            }
        }
    }
    fixed
}

/// Sync mails from a single IMAP folder — HEADERS ONLY (UID-based incremental).
pub async fn sync_mails(
    session: &mut ImapSession,
    folder: &Folder,
    account_id: &str,
    db: &Database,
    progress_ctx: Option<(&tauri::AppHandle, u32, u32, u32)>,
) -> Result<SyncStats> {
    let t0 = std::time::Instant::now();

    let (stored_uid_validity, stored_uid_next): (u32, u32) = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT COALESCE(uid_validity, 0), COALESCE(uid_next, 0) FROM folders WHERE id = ?1",
            rusqlite::params![folder.id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .unwrap_or((0, 0))
    };

    // Phase 1: lightweight STATUS to check UIDNEXT/UIDVALIDITY
    let status = tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.status(&folder.path, "(UIDNEXT UIDVALIDITY MESSAGES)"),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Folder status timed out"))?
    .context(format!("Failed to get status for folder: {}", folder.path))?;

    let server_uid_validity = status.uid_validity.unwrap_or(0);
    let server_uid_next = status.uid_next.unwrap_or(0);
    let server_exists = status.exists;

    log::debug!(
        "sync_mails '{}': STATUS took {:?} (EXISTS={}, UIDNEXT={}, UIDVALIDITY={})",
        folder.name, t0.elapsed(), server_exists, server_uid_next, server_uid_validity
    );

    // Case 0: the server folder is authoritatively empty (STATUS EXISTS=0). Any
    // server-synced local mails (uid IS NOT NULL) were deleted or moved on
    // another client — e.g. Trash emptied elsewhere. reconcile_and_sync_flags
    // can't clear these because a UID FETCH on an empty folder returns nothing
    // and its empty-set guard bails to avoid wiping on a transient error. The
    // STATUS EXISTS count is authoritative, so remove them here. Optimistic
    // local moves (uid NULL, not yet pushed to the server) are preserved.
    if server_exists == 0 {
        let removed = {
            let conn = db.lock_db();
            conn.execute(
                "DELETE FROM mails WHERE folder_id = ?1 AND uid IS NOT NULL",
                rusqlite::params![folder.id],
            ).unwrap_or(0)
        };
        if removed > 0 {
            log::info!(
                "sync_mails '{}': server folder empty (EXISTS=0), removed {} stale local mails",
                folder.name, removed
            );
        }
        update_folder_counts(db, folder, server_exists, server_uid_validity, server_uid_next)?;
        return Ok(SyncStats { new_mails: 0, folder_name: folder.name.clone() });
    }

    repair_sync_time_dates(session, folder, db).await;

    // Case 1: UIDVALIDITY changed
    if stored_uid_validity > 0 && server_uid_validity != stored_uid_validity {
        log::info!(
            "sync_mails '{}': UIDVALIDITY changed ({} → {}), clearing folder for re-sync",
            folder.name, stored_uid_validity, server_uid_validity
        );
        let conn = db.lock_db();
        let _ = conn.execute("DELETE FROM mails WHERE folder_id = ?1", rusqlite::params![folder.id]);
        drop(conn);
    }
    // Case 2: UIDNEXT unchanged — check for missing or stale local mails
    else if stored_uid_next > 0 && server_uid_next == stored_uid_next {
        let local_count: u32 = {
            let conn = db.lock_db();
            conn.query_row(
                "SELECT COUNT(*) FROM mails WHERE folder_id = ?1",
                rusqlite::params![folder.id],
                |row| row.get::<_, u32>(0),
            ).unwrap_or(0)
        };
        if server_exists > 0 && (local_count == 0 || local_count * 3 < server_exists) {
            log::info!(
                "sync_mails '{}': UIDNEXT unchanged but local mails missing (local={}, server={}), re-fetching all",
                folder.name, local_count, server_exists
            );
            // Reset stored state so we fetch from UID 1
            let conn = db.lock_db();
            let _ = conn.execute(
                "DELETE FROM mails WHERE folder_id = ?1",
                rusqlite::params![folder.id],
            );
            drop(conn);
            // Fall through to Case 3 to re-fetch
        } else if local_count > server_exists && server_exists > 0 {
            // Local has MORE mails than server — mails were moved/deleted on another client.
            // Run UID reconciliation to remove stale local mails.
            log::info!(
                "sync_mails '{}': UIDNEXT unchanged but local has more mails than server (local={}, server={}), reconciling",
                folder.name, local_count, server_exists
            );
            reconcile_and_sync_flags(session, folder, db).await?;
            update_folder_counts(db, folder, server_exists, server_uid_validity, server_uid_next)?;
            return Ok(SyncStats {
                new_mails: 0,
                folder_name: folder.name.clone(),
            });
        } else {
            log::debug!(
                "sync_mails '{}': UIDNEXT unchanged ({}), syncing flags ({:?} total)",
                folder.name, server_uid_next, t0.elapsed()
            );
            reconcile_and_sync_flags(session, folder, db).await?;
            update_folder_counts(db, folder, server_exists, server_uid_validity, server_uid_next)?;
            return Ok(SyncStats {
                new_mails: 0,
                folder_name: folder.name.clone(),
            });
        }
    }

    // Case 3: New mails — EXAMINE folder for UID FETCH
    let t_examine = std::time::Instant::now();
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.examine(&folder.path),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Folder examine timed out"))?
    .context(format!("Failed to examine folder: {}", folder.path))?;
    log::debug!("sync_mails '{}': EXAMINE took {:?}", folder.name, t_examine.elapsed());

    let last_uid: u32 = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT COALESCE(MAX(uid), 0) FROM mails WHERE account_id = ?1 AND folder_id = ?2",
            rusqlite::params![account_id, folder.id],
            |row| row.get::<_, u32>(0),
        )
        .unwrap_or(0)
    };

    // Resolve the concrete UIDs, then fetch in bounded chunks — each with its
    // own timeout, immediate commit and progress event.
    let search_range = format!("UID {}:*", last_uid + 1);
    let mut uids = tokio::time::timeout(
        std::time::Duration::from_secs(30),
        session.uid_search(&search_range),
    )
    .await
    .map_err(|_| anyhow::anyhow!("IMAP search timed out after 30s"))?
    .context("Failed to search for new mails")?;
    // `{n}:*` clamps to the highest existing UID, so a folder with no new mail
    // returns its newest message — filter it out instead of refetching it.
    uids.retain(|u| *u > last_uid);
    uids.sort_unstable();
    uids.dedup();

    let parser = MessageParser::default();
    let mut new_count: u32 = 0;
    let mut all_new_mail_ids: Vec<String> = Vec::new();
    let batch_size = 500;

    // Message-IDs of mails this account has filed into a local folder — computed
    // once per sync, not per 500-message chunk (it scans the whole account).
    // See the duplicate-prevention notes at the skip site in process_header_batch.
    let local_message_ids: HashSet<String> = if uids.is_empty() {
        HashSet::new()
    } else {
        let conn = db.lock_db();
        let mut ids = HashSet::new();
        if let Ok(mut stmt) = conn.prepare(
            "SELECT m.message_id FROM mails m JOIN folders f ON m.folder_id = f.id \
             WHERE m.account_id = ?1 AND m.message_id IS NOT NULL AND m.message_id != '' \
             AND COALESCE(f.is_local, 0) = 1",
        ) {
            if let Ok(rows) = stmt.query_map(rusqlite::params![account_id], |row| row.get::<_, String>(0)) {
                ids.extend(rows.filter_map(|r| r.ok()));
            }
        }
        ids
    };

    for (chunk_idx, chunk) in uids.chunks(batch_size).enumerate() {
        // The chunk is a run of consecutive entries from the sorted UID list,
        // so first:last addresses exactly these messages.
        let set = format!("{}:{}", chunk[0], chunk[chunk.len() - 1]);
        let fetched = tokio::time::timeout(
            std::time::Duration::from_secs(60),
            session.uid_fetch(&set, "(UID RFC822.HEADER FLAGS RFC822.SIZE INTERNALDATE)"),
        )
        .await
        .map_err(|_| anyhow::anyhow!("IMAP fetch timed out after 60s"))?
        .context("Failed to fetch mails")?;

        let batch: Vec<FetchedMail> = fetched
            .into_iter()
            .filter_map(|item| match item.uid {
                Some(uid) if uid > last_uid => Some(FetchedMail {
                    uid,
                    raw_bytes: item.data.unwrap_or_default(),
                    flags: item.flags,
                    size: item.size.unwrap_or(0),
                    internal_date: item.internal_date,
                }),
                _ => None,
            })
            .collect();

        if batch.is_empty() {
            continue;
        }
        let (count, ids) = process_header_batch(&batch, &parser, account_id, folder, db, &local_message_ids);
        new_count += count;
        all_new_mail_ids.extend(ids);

        if let Some((app, folder_idx, folder_count, base_new)) = progress_ctx {
            let _ = app.emit("sync-progress", &SyncProgress {
                account_id: account_id.to_string(),
                status: "syncing_mails".into(),
                folder_name: Some(folder.name.clone()),
                folder_index: folder_idx,
                folder_count,
                folder_done: ((chunk_idx + 1) * batch_size).min(uids.len()) as u32,
                folder_total: uids.len() as u32,
                new_mails: base_new + new_count,
                message: format!(
                    "Syncing {} ({}/{})... {} mails",
                    folder.name, folder_idx + 1, folder_count, base_new + new_count,
                ),
            });
        }
    }

    if !all_new_mail_ids.is_empty() {
        let remaining = crate::unsubscribe::sweep::sweep_new_mails(account_id, &all_new_mail_ids, db);
        crate::rules::apply_rules_to_mails(account_id, &remaining, db);
    }

    let local_count_after: u32 = {
        let conn = db.lock_db();
        conn.query_row(
            "SELECT COUNT(*) FROM mails WHERE folder_id = ?1",
            rusqlite::params![folder.id],
            |row| row.get::<_, u32>(0),
        ).unwrap_or(0)
    };
    if local_count_after > server_exists && server_exists > 0 {
        log::info!(
            "sync_mails '{}': local has more mails than server (local={}, server={}), reconciling UIDs",
            folder.name, local_count_after, server_exists
        );
        reconcile_and_sync_flags(session, folder, db).await?;
    }

    log::info!(
        "sync_mails '{}': {} new mails, total {:?}",
        folder.name, new_count, t0.elapsed()
    );

    update_folder_counts(db, folder, server_exists, server_uid_validity, server_uid_next)?;

    Ok(SyncStats {
        new_mails: new_count,
        folder_name: folder.name.clone(),
    })
}

/// Update folder counts and store UIDVALIDITY/UIDNEXT after sync.
fn update_folder_counts(
    db: &Database,
    folder: &Folder,
    server_exists: u32,
    uid_validity: u32,
    uid_next: u32,
) -> Result<()> {
    let conn = db.lock_db();
    let unread: i32 = conn
        .query_row(
            "SELECT COUNT(*) FROM mails WHERE folder_id = ?1 AND is_read = 0",
            rusqlite::params![folder.id],
            |row| row.get(0),
        )
        .unwrap_or(0);

    let db_total: i32 = conn
        .query_row(
            "SELECT COUNT(*) FROM mails WHERE folder_id = ?1",
            rusqlite::params![folder.id],
            |row| row.get(0),
        )
        .unwrap_or(0);

    let total = db_total.max(server_exists as i32);

    conn.execute(
        "UPDATE folders SET unread_count = ?1, total_count = ?2, uid_validity = ?3, uid_next = ?4, last_sync = datetime('now') WHERE id = ?5",
        rusqlite::params![unread, total, uid_validity, uid_next, folder.id],
    )?;

    Ok(())
}

pub(crate) fn message_signal_headers(msg: &mail_parser::Message) -> String {
    crate::categorize::signals::signal_headers_json(
        |name| {
            msg.headers_raw()
                .find(|(n, _)| n.eq_ignore_ascii_case(name))
                .map(|(_, v)| v.split_whitespace().collect::<Vec<_>>().join(" "))
        },
        None,
    )
}

fn message_high_priority(msg: &mail_parser::Message) -> bool {
    crate::priority::is_high_priority(|name| msg.header_raw(name.to_string()).map(str::to_string))
}

/// Header fields extracted from one fetched message, parsed without the DB lock.
struct ParsedHeader {
    uid: u32,
    size: u32,
    subject: String,
    from_name: String,
    from_email: String,
    to_json: String,
    cc_json: String,
    bcc_json: String,
    reply_to_json: String,
    date: String,
    message_id: String,
    in_reply_to: Option<String>,
    thread_id: Option<String>,
    has_attachments: bool,
    list_unsubscribe: String,
    signal_headers: String,
    references_str: String,
    is_read: bool,
    is_starred: bool,
    is_replied: bool,
    high_priority: bool,
}

/// Process a batch of header-only fetches: parse headers, insert into DB.
/// Returns (new_count, new_mail_ids) for rule engine integration.
///
/// `local_message_ids` (computed once per sync by the caller): mails this account
/// has filed into a local folder. Filing is a purely local re-home: the message is
/// still sitting in its original server mailbox, and moving it out lowers this
/// folder's MAX(uid), so the next `UID <last_uid+1>:*` search hands it straight
/// back. Nothing further down catches it — the claim-by-message-id UPDATE below
/// only matches rows in *this* folder with uid IS NULL, and the unique index is
/// (account_id, folder_id, uid), so INSERT OR IGNORE happily creates a second row.
/// The mail would reappear in the source folder while also sitting in the local
/// folder. Deliberately *not* fixed by widening `last_uid` across folders: IMAP
/// UIDs are per-mailbox, so a shared high-water mark would silently skip real new
/// mail. Mirrors the same filter in gmail::sync and outlook::sync.
/// The References header is a *list* of message ids by definition. mail-parser
/// hands back a `TextList` for anything with more than one entry, and `as_text()`
/// returns None for those — so reading it that way silently dropped the ancestry
/// of every real thread and left only single-entry chains behind. In-Reply-To
/// right below already guards for the same mismatch.
///
/// Returns the ids space-separated and without angle brackets, matching how
/// in_reply_to is stored.
fn parse_references(msg: &mail_parser::Message) -> Option<String> {
    let header = msg.header("References")?;
    let joined = match header.as_text_list() {
        Some(list) => list
            .iter()
            .map(|s| s.trim().trim_matches(|c| c == '<' || c == '>'))
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>()
            .join(" "),
        None => header
            .as_text()
            .map(|s| s.trim().trim_matches(|c| c == '<' || c == '>').to_string())
            .unwrap_or_default(),
    };
    let joined = joined.trim().to_string();
    if joined.is_empty() { None } else { Some(joined) }
}

/// mail_parser rejects many real-world Date headers (no zone, ISO, localized names).
fn mail_date(header: Option<&mail_parser::DateTime>, internal: Option<chrono::DateTime<chrono::Utc>>) -> String {
    header
        .and_then(|d| chrono::DateTime::from_timestamp(d.to_timestamp(), 0))
        .or(internal)
        .unwrap_or_else(chrono::Utc::now)
        .format("%Y-%m-%dT%H:%M:%SZ")
        .to_string()
}

fn process_header_batch(
    batch: &[FetchedMail],
    parser: &MessageParser,
    account_id: &str,
    folder: &Folder,
    db: &Database,
    local_message_ids: &HashSet<String>,
) -> (u32, Vec<String>) {
    // MIME parsing is CPU-bound and needs no database access — do all of it
    // BEFORE taking the DB mutex. Holding the lock across the parse blocked
    // every UI-facing read for the duration of a 500-message batch.
    let mut parsed_batch: Vec<ParsedHeader> = Vec::with_capacity(batch.len());
    for fetched in batch {
        let parsed = parser.parse(&fetched.raw_bytes);

        let (
            subject, from_name, from_email, to_json, cc_json, bcc_json, reply_to_json,
            date, message_id, in_reply_to, thread_id, has_attachments, list_unsubscribe,
            signal_headers, references_str,
        ) = if let Some(msg) = &parsed {
            let subject = msg.subject().unwrap_or_default().to_string();
            let (from_name, from_email) = extract_first_address(msg.from());
            let to_json = addresses_to_json(msg.to());
            let cc_json = addresses_to_json(msg.cc());
            let bcc_json = addresses_to_json(msg.bcc());
            let reply_to_json = addresses_to_json(msg.reply_to());

            let date = mail_date(msg.date(), fetched.internal_date);

            let message_id = msg.message_id().unwrap_or_default().to_string();
            // Try as_text_list first, fall back to as_text for In-Reply-To
            // (some headers may not be parsed as a list by mail_parser)
            let in_reply_to = msg
                .in_reply_to()
                .as_text_list()
                .and_then(|list| list.first().map(|s| s.to_string()))
                .or_else(|| msg.in_reply_to().as_text().map(|s| s.to_string()))
                .map(|s| s.trim_matches(|c| c == '<' || c == '>').to_string())
                .filter(|s| !s.is_empty());

            let references = parse_references(msg);

            let thread_id = references.clone()
                .or_else(|| in_reply_to.clone())
                .or_else(|| Some(message_id.clone()));

            let references_str = references.unwrap_or_default();

            let has_attachments = msg
                .content_type()
                .map(|ct| {
                    let ctype = ct.ctype();
                    let sub = ct.subtype().unwrap_or("");
                    // multipart/mixed is standard, but related (inline images), signed,
                    // and encrypted can also contain file attachments
                    ctype == "multipart" && (sub == "mixed" || sub == "related" || sub == "signed")
                })
                .unwrap_or(false);

            let list_unsubscribe = msg.header("List-Unsubscribe")
                .and_then(|v| v.as_text())
                .unwrap_or_default().to_string();
            let signal_headers = message_signal_headers(msg);

            (
                subject, from_name, from_email, to_json, cc_json, bcc_json, reply_to_json,
                date, message_id, in_reply_to, thread_id, has_attachments, list_unsubscribe,
                signal_headers, references_str,
            )
        } else {
            (
                String::new(), String::new(), String::new(),
                "[]".to_string(), "[]".to_string(), "[]".to_string(), "[]".to_string(),
                mail_date(None, fetched.internal_date),
                String::new(), None, None, false, String::new(),
                "{}".to_string(), String::new(),
            )
        };

        let is_read = fetched.flags.iter().any(|f| f.contains("Seen"));
        let is_starred = fetched.flags.iter().any(|f| f.contains("Flagged"));
        let is_replied = fetched.flags.iter().any(|f| f.contains("Answered"));
        let high_priority = parsed.as_ref().is_some_and(message_high_priority);

        parsed_batch.push(ParsedHeader {
            uid: fetched.uid,
            size: fetched.size,
            subject, from_name, from_email, to_json, cc_json, bcc_json, reply_to_json,
            date, message_id, in_reply_to, thread_id, has_attachments, list_unsubscribe,
            signal_headers, references_str, is_read, is_starred, is_replied, high_priority,
        });
    }

    let mut guard = db.lock_db();
    let conn = &mut *guard;
    let mut new_count: u32 = 0;
    let mut new_mail_ids: Vec<String> = Vec::new();

    // Use Transaction so that any panic mid-loop auto-rolls-back on drop
    // instead of leaving a dangling BEGIN that blocks the next writer with SQLITE_BUSY.
    let tx = match conn.transaction() {
        Ok(tx) => tx,
        Err(e) => {
            log::error!("Failed to begin batch insert transaction: {}", e);
            return (0, Vec::new());
        }
    };

    for p in &parsed_batch {
        let mail_id = uuid::Uuid::new_v4().to_string();

        // Already filed into a local folder (see `local_message_ids` docs) —
        // re-inserting it here would duplicate the mail, not recover it.
        if !p.message_id.is_empty() && local_message_ids.contains(&p.message_id) {
            log::debug!(
                "sync_mails '{}': uid {} is filed in a local folder, skipping re-insert",
                folder.name, p.uid
            );
            continue;
        }

        // If a locally-moved mail exists with uid=NULL and matching message_id,
        // claim it by updating the UID instead of inserting a duplicate.
        if !p.message_id.is_empty() {
            let claimed = tx.execute(
                "UPDATE mails SET uid = ?1 WHERE account_id = ?2 AND folder_id = ?3 AND message_id = ?4 AND uid IS NULL",
                rusqlite::params![p.uid, account_id, folder.id, p.message_id],
            ).unwrap_or(0);
            if claimed > 0 {
                continue;
            }
        }

        let insert_result = tx.execute(
            "INSERT OR IGNORE INTO mails (id, account_id, folder_id, message_id, uid, subject, from_name, from_email, to_json, cc_json, bcc_json, date, snippet, body_text, body_html, is_read, is_starred, is_flagged, is_replied, is_forwarded, has_attachments, thread_id, in_reply_to, size_bytes, list_unsubscribe, reply_to_json, \"references\", signal_headers, high_priority) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, '', '', '', ?13, ?14, 0, ?15, 0, ?16, ?17, ?18, ?19, ?20, ?21, ?22, ?23, ?24)",
            rusqlite::params![
                mail_id, account_id, folder.id, p.message_id, p.uid,
                p.subject, p.from_name, p.from_email, p.to_json, p.cc_json, p.bcc_json, p.date,
                p.is_read as i32, p.is_starred as i32, p.is_replied as i32,
                p.has_attachments as i32, p.thread_id, p.in_reply_to, p.size as i64,
                p.list_unsubscribe, p.reply_to_json, p.references_str, p.signal_headers,
                p.high_priority as i32,
            ],
        );

        if let Ok(rows) = insert_result {
            if rows > 0 {
                new_mail_ids.push(mail_id.clone());
                new_count += 1;
            }
        }
    }

    if let Err(e) = tx.commit() {
        log::error!("Failed to commit batch insert transaction: {}", e);
        return (0, Vec::new());
    }
    (new_count, new_mail_ids)
}

pub enum InsertOutcome {
    Inserted(String),
    Existing(String),
    NotStored,
}

pub(crate) struct LocalMailFields {
    subject: String,
    from_name: String,
    from_email: String,
    to_json: String,
    cc_json: String,
    bcc_json: String,
    reply_to_json: String,
    date: String,
    message_id: String,
    in_reply_to: Option<String>,
    references: String,
    thread_id: Option<String>,
    has_attachments: bool,
    list_unsubscribe: String,
    signal_headers: String,
    body_text: String,
    body_html: String,
    snippet: String,
    high_priority: bool,
}

pub(crate) fn local_mail_fields(raw_bytes: &[u8]) -> Option<LocalMailFields> {
    let msg = MessageParser::default().parse(raw_bytes)?;

    let subject = msg.subject().unwrap_or_default().to_string();
    let (from_name, from_email) = extract_first_address(msg.from());
    let to_json = addresses_to_json(msg.to());
    let cc_json = addresses_to_json(msg.cc());
    let bcc_json = addresses_to_json(msg.bcc());
    let reply_to_json = addresses_to_json(msg.reply_to());

    let date = msg
        .date()
        .and_then(|d| chrono::DateTime::from_timestamp(d.to_timestamp(), 0))
        .map(|dt| dt.format("%Y-%m-%dT%H:%M:%SZ").to_string())
        .unwrap_or_else(|| chrono::Utc::now().format("%Y-%m-%dT%H:%M:%SZ").to_string());

    let message_id = msg.message_id().unwrap_or_default().to_string();

    let in_reply_to = msg
        .in_reply_to()
        .as_text_list()
        .and_then(|list| list.first().map(|s| s.to_string()))
        .or_else(|| msg.in_reply_to().as_text().map(|s| s.to_string()))
        .map(|s| s.trim_matches(|c| c == '<' || c == '>').to_string())
        .filter(|s| !s.is_empty());

    let references_raw = parse_references(&msg);
    let references = references_raw.clone().unwrap_or_default();

    let thread_id = references_raw
        .or_else(|| in_reply_to.clone())
        .or_else(|| Some(message_id.clone()));

    let has_attachments = msg
        .content_type()
        .map(|ct| {
            let ctype = ct.ctype();
            let sub = ct.subtype().unwrap_or("");
            ctype == "multipart" && (sub == "mixed" || sub == "related" || sub == "signed")
        })
        .unwrap_or(false);

    let list_unsubscribe = msg
        .header("List-Unsubscribe")
        .and_then(|v| v.as_text())
        .unwrap_or_default()
        .to_string();
    let signal_headers = message_signal_headers(&msg);

    let body_text = msg.body_text(0).unwrap_or_default().to_string();
    let body_html = msg.body_html(0).unwrap_or_default().to_string();
    let snippet: String = {
        let basis = if body_text.is_empty() {
            // Fall back to a minimal tag-stripped HTML preview when there is no plain part.
            let mut out = String::with_capacity(body_html.len());
            let mut in_tag = false;
            for c in body_html.chars() {
                match c {
                    '<' => in_tag = true,
                    '>' => in_tag = false,
                    _ if !in_tag => out.push(c),
                    _ => {}
                }
            }
            out
        } else {
            body_text.clone()
        };
        basis.split_whitespace().collect::<Vec<_>>().join(" ").chars().take(200).collect()
    };

    Some(LocalMailFields {
        subject,
        from_name,
        from_email,
        to_json,
        cc_json,
        bcc_json,
        reply_to_json,
        date,
        message_id,
        in_reply_to,
        references,
        thread_id,
        has_attachments,
        list_unsubscribe,
        signal_headers,
        body_text,
        body_html,
        snippet,
        high_priority: message_high_priority(&msg),
    })
}

/// Subject, sender address and date exactly as a local insert of these bytes would store them.
pub(crate) fn local_mail_identity(raw_bytes: &[u8]) -> (String, String, String) {
    let f = local_mail_fields(raw_bytes).unwrap_or_else(|| placeholder_mail_fields(raw_bytes));
    (f.subject, f.from_email, f.date)
}

fn placeholder_mail_fields(raw_bytes: &[u8]) -> LocalMailFields {
    let head = &raw_bytes[..raw_bytes.len().min(64 * 1024)];
    let head_text = String::from_utf8_lossy(head);
    let from_line = head_text
        .lines()
        .take_while(|l| !l.trim().is_empty())
        .find(|l| l.len() >= 5 && l.is_char_boundary(5) && l[..5].eq_ignore_ascii_case("from:"))
        .map(|l| l[5..].trim().to_string())
        .unwrap_or_default();
    let (from_name, from_email) = match from_line.rfind('<') {
        Some(open) if from_line.ends_with('>') => (
            from_line[..open].trim().trim_matches('"').to_string(),
            from_line[open + 1..from_line.len() - 1].trim().to_string(),
        ),
        _ => (String::new(), from_line),
    };
    LocalMailFields {
        subject: String::new(),
        from_name,
        from_email,
        to_json: "[]".into(),
        cc_json: "[]".into(),
        bcc_json: "[]".into(),
        reply_to_json: "[]".into(),
        date: chrono::Utc::now().format("%Y-%m-%dT%H:%M:%SZ").to_string(),
        message_id: String::new(),
        in_reply_to: None,
        references: String::new(),
        thread_id: None,
        has_attachments: false,
        list_unsubscribe: String::new(),
        signal_headers: String::new(),
        body_text: String::new(),
        body_html: String::new(),
        snippet: String::new(),
        high_priority: false,
    }
}

/// Returns the number of rows inserted (0 when the dedup index ignored the row).
fn insert_local_row(
    conn: &rusqlite::Connection,
    account_id: &str,
    folder_id: &str,
    mail_id: &str,
    f: &LocalMailFields,
    size: i64,
    is_read: bool,
    uid: Option<i64>,
) -> Result<usize> {
    // The star/flag/reply/forward flags default to 0.
    conn.execute(
        "INSERT OR IGNORE INTO mails (id, account_id, folder_id, message_id, uid, subject, from_name, from_email, to_json, cc_json, bcc_json, date, snippet, body_text, body_html, is_read, is_starred, is_flagged, is_replied, is_forwarded, has_attachments, thread_id, in_reply_to, size_bytes, list_unsubscribe, reply_to_json, \"references\", signal_headers, high_priority) VALUES (?1, ?2, ?3, ?4, ?25, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?24, 0, 0, 0, 0, ?15, ?16, ?17, ?18, ?19, ?20, ?21, ?22, ?23)",
        rusqlite::params![
            mail_id, account_id, folder_id, f.message_id,
            f.subject, f.from_name, f.from_email, f.to_json, f.cc_json, f.bcc_json, f.date,
            f.snippet, f.body_text, f.body_html,
            f.has_attachments as i32, f.thread_id, f.in_reply_to, size,
            f.list_unsubscribe, f.reply_to_json, f.references, f.signal_headers,
            f.high_priority as i32, is_read as i32, uid,
        ],
    )
    .context("Failed to insert local mail")
}

/// Insert a just-sent mail into the local DB immediately after a successful IMAP
/// APPEND to the Sent folder, so it shows up without waiting for the next server
/// sync to re-fetch it. Relying on that round-trip was unreliable (e.g. GMX's
/// STATUS UIDNEXT can lag, causing the "UIDNEXT unchanged" fast-path in
/// `sync_mails` to skip fetching new mail), which made sent mail go missing.
///
/// The row is stored with `uid = NULL` and the full body (so it is viewable
/// offline and opening it does not require an IMAP fetch by a UID it doesn't have
/// yet). When a later sync fetches the same message from the server, the
/// claim-by-Message-ID step in `process_header_batch` updates this row's UID in
/// place instead of inserting a duplicate.
pub fn insert_local_sent_mail(
    db: &Database,
    account_id: &str,
    folder_id: &str,
    raw_bytes: &[u8],
) -> Result<String> {
    let fields = local_mail_fields(raw_bytes)
        .ok_or_else(|| anyhow::anyhow!("Failed to parse sent message for local insert"))?;
    let mail_id = uuid::Uuid::new_v4().to_string();
    let conn = db.lock_db();
    insert_local_row(&conn, account_id, folder_id, &mail_id, &fields, raw_bytes.len() as i64, true, None)?;
    Ok(mail_id)
}

/// Stores a raw message as a local mail row (uid = NULL) with its bodies. Unparseable
/// bytes become a placeholder row so the mail is never lost.
pub fn insert_local_mail(
    db: &Database,
    account_id: &str,
    folder_id: &str,
    mail_id: &str,
    raw_bytes: &[u8],
    is_read: bool,
) -> Result<InsertOutcome> {
    let fields = local_mail_fields(raw_bytes).unwrap_or_else(|| placeholder_mail_fields(raw_bytes));
    let conn = db.lock_db();
    let changed = insert_local_row(&conn, account_id, folder_id, mail_id, &fields, raw_bytes.len() as i64, is_read, None)?;
    if changed > 0 {
        return Ok(InsertOutcome::Inserted(mail_id.to_string()));
    }
    if fields.message_id.is_empty() {
        return Ok(InsertOutcome::NotStored);
    }
    let existing: Option<String> = conn
        .query_row(
            "SELECT id FROM mails WHERE account_id = ?1 AND folder_id = ?2 AND message_id = ?3 AND uid IS NULL",
            rusqlite::params![account_id, folder_id, fields.message_id],
            |r| r.get(0),
        )
        .ok();
    Ok(existing.map_or(InsertOutcome::NotStored, InsertOutcome::Existing))
}

/// A local row beside a same-Message-ID twin; the synthetic uid keeps it clear of the dedup index.
pub(crate) fn insert_local_twin(
    conn: &rusqlite::Connection,
    account_id: &str,
    folder_id: &str,
    mail_id: &str,
    raw_bytes: &[u8],
    is_read: bool,
    uid: i64,
) -> Result<()> {
    let fields = local_mail_fields(raw_bytes).unwrap_or_else(|| placeholder_mail_fields(raw_bytes));
    let changed = insert_local_row(conn, account_id, folder_id, mail_id, &fields, raw_bytes.len() as i64, is_read, Some(uid))?;
    anyhow::ensure!(changed == 1, "The mail could not be stored.");
    Ok(())
}

/// Fetch the full body of a single mail from IMAP and update the DB.
/// Full RFC822 source of one message, exactly as the server holds it.
///
/// BODY.PEEK[] rather than BODY[]: looking at the source must never mark an
/// unread mail as seen. Nothing is stored — the source is several times the
/// size of the parsed body once attachments are counted, and it is only ever
/// wanted for the message currently on screen.
pub async fn fetch_mail_source(
    session: &mut ImapSession,
    folder_path: &str,
    uid: u32,
    skip_examine: bool,
) -> Result<Vec<u8>> {
    if !skip_examine {
        tokio::time::timeout(
            std::time::Duration::from_secs(30),
            session.examine(folder_path),
        )
        .await
        .map_err(|_| anyhow::anyhow!("Folder examine timed out"))?
        .context("Failed to examine folder")?;
    }

    let items = tokio::time::timeout(
        std::time::Duration::from_secs(120),
        session.uid_fetch(&uid.to_string(), "(UID BODY.PEEK[])"),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Source fetch timed out after 120s"))?
    .context("Failed to fetch mail source")?;

    items
        .into_iter()
        .find(|f| f.uid == Some(uid) || f.uid.is_none())
        .and_then(|f| f.data)
        .ok_or_else(|| anyhow::anyhow!("Server returned no source for UID {}", uid))
}

pub async fn fetch_mail_body(
    session: &mut ImapSession,
    folder_path: &str,
    uid: u32,
    mail_id: &str,
    message_id: Option<&str>,
    db: &Database,
    skip_examine: bool,
) -> Result<()> {
    let t0 = std::time::Instant::now();

    if skip_examine {
        log::debug!("  imap::fetch_mail_body SKIPPING EXAMINE '{}' (session already in folder)", folder_path);
    } else {
        tokio::time::timeout(
            std::time::Duration::from_secs(15),
            session.examine(folder_path),
        )
        .await
        .map_err(|_| anyhow::anyhow!("Folder examine timed out"))?
        .context("Failed to examine folder")?;

        log::debug!("  imap::fetch_mail_body EXAMINE '{}' took {:?}", folder_path, t0.elapsed());
    }

    // Phase 1: UID Fetch body
    let body_bytes: Option<Vec<u8>> = {
        let t_fetch = std::time::Instant::now();
        let fetch_range = format!("{}", uid);
        let items = tokio::time::timeout(
            std::time::Duration::from_secs(120),
            session.uid_fetch(&fetch_range, "(UID BODY.PEEK[])"),
        )
        .await
        .map_err(|_| anyhow::anyhow!("Body fetch timed out after 120s"))?
        .context("Failed to fetch mail body")?;

        let result = items
            .into_iter()
            .find(|f| f.uid == Some(uid) || f.uid.is_none())
            .and_then(|f| f.data);

        log::debug!("  imap::fetch_mail_body UID FETCH took {:?}, got {} bytes",
            t_fetch.elapsed(), result.as_ref().map(|b| b.len()).unwrap_or(0));
        result
    };

    // Phase 2: Fallback — SEARCH by Message-ID
    let body_bytes = match body_bytes {
        Some(b) if !b.is_empty() => b,
        Some(_) => anyhow::bail!("Server returned empty body for UID {} in {}", uid, folder_path),
        None => {
            if let Some(mid) = message_id.filter(|s| !s.is_empty()) {
                log::info!("UID {} not found in {}, searching by Message-ID", uid, folder_path);
                let safe_mid = mid.replace('\\', "\\\\").replace('"', "\\\"");
                let search_query = format!("HEADER Message-ID \"{}\"", safe_mid);
                let search_result = tokio::time::timeout(
                    std::time::Duration::from_secs(15),
                    session.uid_search(&search_query),
                )
                .await
                .map_err(|_| anyhow::anyhow!("SEARCH timed out"))?
                .context("SEARCH by Message-ID failed")?;

                let new_uid = search_result.into_iter().next();
                if let Some(new_uid) = new_uid {
                    log::info!("Found UID {} via Message-ID in {}", new_uid, folder_path);
                    {
                        let conn = db.lock_db();
                        let _ = conn.execute(
                            "UPDATE mails SET uid = ?1 WHERE id = ?2",
                            rusqlite::params![new_uid, mail_id],
                        );
                    }
                    let fetch_range = format!("{}", new_uid);
                    let items = tokio::time::timeout(
                        std::time::Duration::from_secs(120),
                        session.uid_fetch(&fetch_range, "(UID BODY.PEEK[])"),
                    )
                    .await
                    .map_err(|_| anyhow::anyhow!("Body fetch timed out"))?
                    .context("Failed to fetch mail body with resolved UID")?;

                    items
                        .into_iter()
                        .find(|f| f.uid == Some(new_uid) || f.uid.is_none())
                        .and_then(|f| f.data)
                        .filter(|b| !b.is_empty())
                        .ok_or_else(|| anyhow::anyhow!(
                            "Body fetch failed for resolved UID {} in {}", new_uid, folder_path
                        ))?
                } else {
                    anyhow::bail!(
                        "Mail nicht gefunden in {} (UID {} veraltet, Message-ID Suche ohne Ergebnis)",
                        folder_path, uid
                    );
                }
            } else {
                anyhow::bail!("UID {} nicht gefunden in {}", uid, folder_path);
            }
        }
    };

    // Phase 3: Parse body and write to DB
    store_body_and_attachments(db, mail_id, &body_bytes)
        .await
        .with_context(|| format!("Body konnte nicht verarbeitet werden für Mail {} in {}", mail_id, folder_path))
}

/// Parse a raw RFC822 message and persist its body, inline images and attachments.
/// Attachment files are written to `{data_dir}/attachments/{mail_id}`.
///
/// Shared by the IMAP body fetch and by the local mirror of a mail we wrote ourselves
/// (a sent copy or a saved draft). The mirror already holds the raw bytes, so it can
/// store the attachments immediately instead of waiting for the server to hand them
/// back on the next sync — without this, a freshly saved draft reopens with its
/// attachments missing.
pub async fn store_body_and_attachments(db: &Database, mail_id: &str, body_bytes: &[u8]) -> Result<()> {
    let parser = MessageParser::default();
    if let Some(msg) = parser.parse(body_bytes) {
        let mut body_text = msg.body_text(0).unwrap_or_default().to_string();
        let mut body_html = msg.body_html(0).unwrap_or_default().to_string();
        let invite = crate::calendar::invite_mail::choose(crate::calendar::invite_mail::candidates_from_message(&msg));
        crate::calendar::invite_mail::fill_empty_body(&mut body_text, &mut body_html, invite.as_ref());
        let snippet = {
            let s = if body_text.len() > 200 {
                let mut end = 200;
                while end > 0 && !body_text.is_char_boundary(end) { end -= 1; }
                &body_text[..end]
            } else {
                &body_text
            };
            s.replace('\n', " ").replace('\r', "")
        };
        let Some(attach_dir) = crate::safe_path::mail_attachment_dir(&db.data_dir, mail_id) else {
            anyhow::bail!("unusable mail id, attachments not stored");
        };
        let _ = tokio::fs::create_dir_all(&attach_dir).await;

        let mut processed_filenames = std::collections::HashSet::new();
        // Only non-inline parts count toward has_attachments.
        let mut real_attachment_count: u32 = 0;

        for part in msg.attachments() {
            // The invitation itself, not a file the sender attached.
            if crate::calendar::invite_mail::is_inline_calendar(part) {
                continue;
            }
            let raw_filename = part.attachment_name().unwrap_or("unnamed").to_string();
            let filename = unique_filename(&raw_filename, &mut processed_filenames);

            let safe_name = sanitize_filename(&filename);
            let mime_type = part.content_type().map(|ct: &mail_parser::ContentType| {
                let sub = ct.subtype().unwrap_or("octet-stream");
                format!("{}/{}", ct.ctype(), sub)
            });
            let raw_cid = part.content_id().map(|s| s.to_string());
            let content_id = raw_cid.map(|s| s.trim_matches(|c| c == '<' || c == '>').to_string());
            let has_real_filename = part.attachment_name().is_some() && raw_filename != "unnamed";
            // Tri-state on purpose: a part carrying no Content-Disposition at all
            // is a different case from one that declares "attachment".
            let declared_inline = part.content_disposition().map(|cd| cd.ctype() == "inline");
            let is_inline = is_body_part(
                &filename,
                mime_type.as_deref(),
                content_id.as_deref(),
                declared_inline,
                has_real_filename,
                &body_html,
            );
            let sender_declared_inline = declared_inline == Some(true);
            if !is_inline {
                real_attachment_count += 1;
            }
            let data = part.contents();
            let size = data.len() as i64;

            if data.len() > 50 * 1024 * 1024 {
                log::warn!("Skipping oversized attachment '{}' ({} bytes)", filename, data.len());
                continue;
            }

            let file_path = attach_dir.join(&safe_name);
            match tokio::fs::write(&file_path, data).await {
                Ok(_) => {
                    // Reference the stored file instead of inlining base64 —
                    // embedded images ballooned body_html to multiple MB.
                    if let Some(ref cid) = content_id {
                        let url = format!("file://{}", file_path.to_string_lossy());
                        body_html = body_html.replace(&format!("cid:{}", cid), &url);
                    }
                    let path_str = file_path.to_string_lossy().to_string();
                    let conn = db.lock_db();
                    // Check if attachment already exists for this mail+filename to preserve its ID
                    let existing: Option<String> = conn.query_row(
                        "SELECT id FROM attachments WHERE mail_id = ?1 AND filename = ?2",
                        rusqlite::params![mail_id, filename],
                        |row| row.get(0),
                    ).ok();
                    let att_id = existing.unwrap_or_else(|| uuid::Uuid::new_v4().to_string());
                    if let Err(e) = conn.execute(
                        "INSERT OR REPLACE INTO attachments (id, mail_id, filename, mime_type, size_bytes, content_id, is_inline, local_path, declared_inline) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
                        rusqlite::params![att_id, mail_id, filename, mime_type, size, content_id, is_inline as i32, path_str, sender_declared_inline as i32],
                    ) {
                        log::error!("Failed to insert attachment '{}' for mail {}: {}", filename, mail_id, e);
                    }
                }
                Err(e) => {
                    log::error!("Failed to write attachment '{}' for mail {}: {}", filename, mail_id, e);
                }
            }
        }

        crate::calendar::invite_store::store_invite(db, mail_id, invite.as_ref());
        let conn = db.lock_db();
        conn.execute(
            "UPDATE mails SET body_text = ?1, body_html = ?2, snippet = ?3, has_attachments = ?4 WHERE id = ?5",
            rusqlite::params![body_text, body_html, snippet, (real_attachment_count > 0) as i32, mail_id],
        )?;
    } else {
        anyhow::bail!("Body konnte nicht geparst werden für Mail {}", mail_id);
    }

    Ok(())
}

fn extract_first_address(addr: Option<&mail_parser::Address<'_>>) -> (String, String) {
    match addr {
        Some(addr) => match addr.first() {
            Some(a) => (
                a.name().unwrap_or_default().to_string(),
                a.address().unwrap_or_default().to_string(),
            ),
            None => (String::new(), String::new()),
        },
        None => (String::new(), String::new()),
    }
}

pub(crate) fn sanitize_filename(name: &str) -> String {
    let sanitized: String = name
        .chars()
        .map(|c| match c {
            '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|' | '\0' => '_',
            _ => c,
        })
        .collect();
    if sanitized.is_empty() {
        return "unnamed".to_string();
    }
    let stem = sanitized.split('.').next().unwrap_or("").to_uppercase();
    let reserved = ["CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"];
    if reserved.contains(&stem.as_str()) {
        format!("_{}", sanitized)
    } else {
        sanitized
    }
}

fn addresses_to_json(addr: Option<&mail_parser::Address<'_>>) -> String {
    let mut result = Vec::new();
    if let Some(addr) = addr {
        for a in addr.iter() {
            let name = a.name().unwrap_or_default().to_string();
            let email = a.address().unwrap_or_default().to_string();
            result.push(serde_json::json!({"name": name, "email": email}));
        }
    }
    serde_json::to_string(&result).unwrap_or_else(|_| "[]".to_string())
}

/// Backfill full bodies for a batch of mails in a single IMAP folder.
/// `cumulative` is an optional (account_id, offset, total) tuple for account-level progress tracking.
/// When provided, per-chunk `backfill-progress` events include cumulative counts.
pub async fn backfill_folder_bodies(
    session: &mut ImapSession,
    folder_path: &str,
    mails: &[(String, u32)],
    db: &Database,
    app: &tauri::AppHandle,
    cumulative: Option<(&str, u32, usize)>,
) -> Result<u32> {
    let t_examine = std::time::Instant::now();
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.examine(folder_path),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Folder examine timed out"))?
    .context(format!("Failed to examine folder: {}", folder_path))?;
    log::debug!("backfill_folder_bodies EXAMINE '{}' took {:?}", folder_path, t_examine.elapsed());

    let mut processed: u32 = 0;

    for chunk in mails.chunks(200) {
        let uid_list: String = chunk
            .iter()
            .map(|(_, uid)| uid.to_string())
            .collect::<Vec<_>>()
            .join(",");

        let fetched_items = match tokio::time::timeout(
            std::time::Duration::from_secs(120),
            session.uid_fetch(&uid_list, "(UID BODY.PEEK[])"),
        )
        .await
        {
            Ok(Ok(items)) => items,
            Ok(Err(e)) => {
                log::error!("Backfill fetch error in {}: {}", folder_path, e);
                continue;
            }
            Err(_) => {
                log::error!("Backfill fetch timed out in {}", folder_path);
                continue;
            }
        };

        for item in &fetched_items {
            let uid = match item.uid {
                Some(u) => u,
                None => continue,
            };
            let body_bytes = match &item.data {
                Some(d) if !d.is_empty() => d,
                _ => continue,
            };

            let mail_id = match chunk.iter().find(|(_, u)| *u == uid) {
                Some((id, _)) => id,
                None => continue,
            };

            if store_body_and_attachments(db, mail_id, body_bytes).await.is_ok() {
                processed += 1;
            }
        }

        if let Some((account_id, offset, total)) = cumulative {
            let _ = app.emit("backfill-progress", serde_json::json!({
                "account_id": account_id,
                "processed": offset + processed,
                "total": total,
            }));
        }
    }

    Ok(processed)
}

pub async fn search_uid_by_message_id(
    session: &mut ImapSession,
    folder_path: &str,
    message_id: &str,
) -> Result<Option<u32>> {
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.select(folder_path),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Folder select timed out"))?
    .context("Failed to select folder")?;

    let safe_id = message_id.replace('\\', "\\\\").replace('"', "\\\"");
    let query = format!("HEADER Message-ID \"{}\"", safe_id);
    let uids = tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.uid_search(&query),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Search timed out"))?
    .context("IMAP SEARCH failed")?;

    Ok(uids.into_iter().next())
}

/// Find Gmail's "All Mail" folder path.
pub async fn find_all_mail_folder(session: &mut ImapSession) -> Result<Option<String>> {
    let entries = tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.list(Some(""), Some("*")),
    )
    .await
    .map_err(|_| anyhow::anyhow!("LIST timed out"))?
    .context("Failed to list folders")?;

    for entry in &entries {
        let has_all_attr = entry.attributes.iter().any(|a| {
            let lower = a.to_lowercase();
            lower.contains("all")
        });
        if has_all_attr {
            return Ok(Some(entry.name.clone()));
        }
    }
    Ok(None)
}

/// Gmail-specific: Move a mail to Trash via X-GM-LABELS.
pub async fn gmail_trash_mail(
    session: &mut ImapSession,
    folder_path: &str,
    trash_folder_path: &str,
    uid: u32,
    message_id: &str,
) -> Result<()> {
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.select(folder_path),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Folder select timed out"))?
    .context("Failed to select folder")?;

    let uid_str = format!("{}", uid);

    // Approach 1: Try Gmail's X-GM-LABELS extension
    let gm_result = tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.uid_store(&uid_str, "+X-GM-LABELS (\\Trash)"),
    )
    .await;

    match gm_result {
        Ok(Ok(())) => {
            log::debug!("Gmail: added \\Trash label via X-GM-LABELS for uid={}", uid);
            // Remove \Inbox label so the mail disappears from Inbox
            let _ = tokio::time::timeout(
                std::time::Duration::from_secs(15),
                session.uid_store(&uid_str, "-X-GM-LABELS (\\Inbox)"),
            )
            .await;
            return Ok(());
        }
        Ok(Err(e)) => {
            log::warn!("Gmail X-GM-LABELS failed: {}, trying COPY via INBOX", e);
        }
        Err(_) => {
            log::warn!("Gmail X-GM-LABELS timed out, trying COPY via INBOX");
        }
    }

    // Approach 2: Fallback — COPY to INBOX, then from INBOX to Trash
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.select(folder_path),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Folder select timed out"))?
    .context("Failed to select folder")?;

    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.uid_copy(&uid_str, "INBOX"),
    )
    .await
    .map_err(|_| anyhow::anyhow!("COPY to INBOX timed out"))?
    .context("Failed to COPY from archive to INBOX")?;

    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.select("INBOX"),
    )
    .await
    .map_err(|_| anyhow::anyhow!("INBOX select timed out"))?
    .context("Failed to select INBOX")?;

    let safe_id = message_id.replace('\\', "\\\\").replace('"', "\\\"");
    let query = format!("HEADER Message-ID \"{}\"", safe_id);
    let uids = tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.uid_search(&query),
    )
    .await
    .map_err(|_| anyhow::anyhow!("INBOX search timed out"))?
    .context("INBOX search failed")?;

    let inbox_uid = uids
        .into_iter()
        .next()
        .ok_or_else(|| anyhow::anyhow!("Mail not found in INBOX after COPY"))?;
    let inbox_uid_str = format!("{}", inbox_uid);

    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.uid_copy(&inbox_uid_str, trash_folder_path),
    )
    .await
    .map_err(|_| anyhow::anyhow!("COPY to Trash timed out"))?
    .context("Failed to COPY from INBOX to Trash")?;

    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.uid_store(&inbox_uid_str, "+FLAGS (\\Deleted)"),
    )
    .await
    .map_err(|_| anyhow::anyhow!("INBOX cleanup timed out"))?
    .context("Failed to clean up INBOX copy")?;

    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.close(),
    )
    .await
    .map_err(|_| anyhow::anyhow!("INBOX close timed out"))?
    .context("Failed to close INBOX")?;

    log::debug!("Gmail: trashed via INBOX intermediary for uid={}", uid);
    Ok(())
}

/// Delete a mail from the IMAP server permanently.
pub async fn delete_mail_from_server(
    session: &mut ImapSession,
    folder_path: &str,
    uid: u32,
) -> Result<()> {
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.select(folder_path),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Folder select timed out"))?
    .context("Failed to select folder")?;

    let uid_str = format!("{}", uid);
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.uid_store(&uid_str, "+FLAGS (\\Deleted)"),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Store flag timed out"))?
    .context("Failed to set Deleted flag")?;

    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.close(),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Close/expunge timed out"))?
    .context("Failed to close/expunge folder")?;

    Ok(())
}

/// Permanently delete a message from the IMAP server, resolving its UID first.
///
/// The UID is taken from `uid` if present, otherwise searched by Message-ID in
/// `folder_path` (and, for Gmail, in the All Mail folder). For Gmail the Trash
/// label is applied first so the message actually disappears, then it is
/// expunged from Trash; other servers are expunged in place.
///
/// If the message cannot be found on the server it is treated as already gone
/// and `Ok(())` is returned, so a retrying caller does not loop forever.
pub async fn permanent_delete_on_server(
    session: &mut ImapSession,
    folder_path: &str,
    uid: Option<u32>,
    message_id: &str,
    trash_folder_path: Option<&str>,
    is_gmail: bool,
) -> Result<()> {
    // Resolve the correct UID: stored value, or search by Message-ID.
    let resolved = if let Some(u) = uid {
        Some((folder_path.to_string(), u))
    } else if !message_id.is_empty() {
        let found = search_uid_by_message_id(session, folder_path, message_id).await.unwrap_or(None);
        if let Some(u) = found {
            Some((folder_path.to_string(), u))
        } else if is_gmail {
            if let Ok(Some(all_mail_path)) = find_all_mail_folder(session).await {
                search_uid_by_message_id(session, &all_mail_path, message_id)
                    .await
                    .unwrap_or(None)
                    .map(|u| (all_mail_path, u))
            } else {
                None
            }
        } else {
            None
        }
    } else {
        None
    };

    let (actual_folder, real_uid) = match resolved {
        Some(x) => x,
        None => {
            log::info!("permanent_delete_on_server: message not found on server (already gone?), nothing to do");
            return Ok(());
        }
    };

    if is_gmail {
        let trash_path = trash_folder_path.unwrap_or("[Google Mail]/Papierkorb");
        if actual_folder != trash_path {
            // Add the Trash label first, then expunge from Trash.
            gmail_trash_mail(session, &actual_folder, trash_path, real_uid, message_id).await?;
            if let Ok(Some(trash_uid)) = search_uid_by_message_id(session, trash_path, message_id).await {
                delete_mail_from_server(session, trash_path, trash_uid).await?;
            }
            Ok(())
        } else {
            delete_mail_from_server(session, &actual_folder, real_uid).await
        }
    } else {
        delete_mail_from_server(session, &actual_folder, real_uid).await
    }
}

pub async fn mark_as_read_on_server(
    session: &mut ImapSession,
    folder_path: &str,
    uid: u32,
) -> Result<()> {
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.select(folder_path),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Folder select timed out"))?
    .context("Failed to select folder")?;

    let uid_str = format!("{}", uid);
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.uid_store(&uid_str, "+FLAGS (\\Seen)"),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Store flag timed out"))?
    .context("Failed to set Seen flag")?;

    Ok(())
}

pub async fn set_seen_flag_on_server(
    session: &mut ImapSession,
    folder_path: &str,
    uid: u32,
    seen: bool,
) -> Result<()> {
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.select(folder_path),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Folder select timed out"))?
    .context("Failed to select folder")?;

    let uid_str = format!("{}", uid);
    let action = if seen { "+FLAGS (\\Seen)" } else { "-FLAGS (\\Seen)" };
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.uid_store(&uid_str, action),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Store flag timed out"))?
    .context("Failed to update Seen flag")?;

    Ok(())
}

/// Set or remove the \Flagged (starred) flag on the IMAP server.
pub async fn set_flagged_on_server(
    session: &mut ImapSession,
    folder_path: &str,
    uid: u32,
    flagged: bool,
) -> Result<()> {
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.select(folder_path),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Folder select timed out"))?
    .context("Failed to select folder")?;

    let uid_str = format!("{}", uid);
    let action = if flagged { "+FLAGS (\\Flagged)" } else { "-FLAGS (\\Flagged)" };
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.uid_store(&uid_str, action),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Store flag timed out"))?
    .context("Failed to update Flagged flag")?;

    Ok(())
}

pub async fn move_mail_on_server(
    session: &mut ImapSession,
    source_folder: &str,
    dest_folder: &str,
    uid: u32,
    skip_copy: bool,
    skip_delete: bool,
) -> Result<()> {
    tokio::time::timeout(
        std::time::Duration::from_secs(15),
        session.select(source_folder),
    )
    .await
    .map_err(|_| anyhow::anyhow!("Folder select timed out"))?
    .context("Failed to select source folder")?;

    let uid_str = format!("{}", uid);

    if !skip_copy {
        tokio::time::timeout(
            std::time::Duration::from_secs(30),
            session.uid_copy(&uid_str, dest_folder),
        )
        .await
        .map_err(|_| anyhow::anyhow!("Copy timed out"))?
        .context(format!("Failed to copy mail to {}", dest_folder))?;
    }

    if !skip_delete {
        tokio::time::timeout(
            std::time::Duration::from_secs(15),
            session.uid_store(&uid_str, "+FLAGS (\\Deleted)"),
        )
        .await
        .map_err(|_| anyhow::anyhow!("Store flag timed out"))?
        .context("Failed to mark original as deleted")?;

        tokio::time::timeout(
            std::time::Duration::from_secs(15),
            session.close(),
        )
        .await
        .map_err(|_| anyhow::anyhow!("Close/expunge timed out"))?
        .context("Failed to close/expunge source folder")?;
    }

    Ok(())
}

pub async fn create_folder(
    session: &mut ImapSession,
    folder_name: &str,
) -> Result<String> {
    session.create(folder_name).await
        .context(format!("Failed to create folder: {}", folder_name))?;

    let _ = session.subscribe(folder_name).await;

    let entries = session.list(Some(""), Some(folder_name)).await
        .context("Failed to list created folder")?;

    // The server echoes back the path it actually created, which can differ from
    // what we asked for (delimiter, personal-namespace prefix) — that is the one
    // callers must store. A server that lists nothing leaves us the request.
    Ok(entries
        .first()
        .map(|entry| entry.name.clone())
        .unwrap_or_else(|| folder_name.to_string()))
}

pub async fn delete_folder(
    session: &mut ImapSession,
    folder_path: &str,
) -> Result<()> {
    let _ = session.unsubscribe(folder_path).await;
    session.delete(folder_path).await
        .context(format!("Failed to delete folder: {}", folder_path))?;
    Ok(())
}

pub async fn rename_folder(
    session: &mut ImapSession,
    old_path: &str,
    new_path: &str,
) -> Result<()> {
    session.rename(old_path, new_path).await
        .context(format!("Failed to rename folder from {} to {}", old_path, new_path))?;
    Ok(())
}

pub async fn empty_folder_on_server(
    session: &mut ImapSession,
    folder_path: &str,
) -> Result<()> {
    let mailbox = session.select(folder_path).await
        .context("Failed to select folder")?;

    if mailbox.exists == 0 {
        return Ok(());
    }

    session.store("1:*", "+FLAGS (\\Deleted)").await
        .context("Failed to mark messages as deleted")?;

    session.expunge().await
        .context("Failed to expunge")?;

    Ok(())
}

/// Append a message (draft) to a folder on the IMAP server.
/// A stored mail date in the form APPEND takes as internal date, e.g. `23-Jul-2026 19:11:00 +0000`.
pub fn internal_date(stored: &str) -> Option<String> {
    chrono::DateTime::parse_from_rfc3339(stored)
        .ok()
        .map(|date| date.format("%d-%b-%Y %H:%M:%S %z").to_string())
}

pub async fn append_to_folder(
    session: &mut ImapSession,
    folder_path: &str,
    message: &[u8],
    flags: &[&str],
    internal_date: Option<&str>,
) -> Result<()> {
    let flags_str = if flags.is_empty() {
        None
    } else {
        Some(format!("({})", flags.join(" ")))
    };

    session.append(folder_path, flags_str.as_deref(), internal_date, message).await
        .context(format!("Failed to append message to {}", folder_path))?;

    Ok(())
}

#[cfg(test)]
mod internal_date_tests {
    use super::internal_date;

    #[test]
    fn writes_a_stored_date_the_way_append_expects_it() {
        assert_eq!(internal_date("2026-07-23T19:11:00Z").as_deref(), Some("23-Jul-2026 19:11:00 +0000"));
    }

    #[test]
    fn keeps_the_offset_and_pads_the_day() {
        assert_eq!(internal_date("2026-07-03T09:05:00+02:00").as_deref(), Some("03-Jul-2026 09:05:00 +0200"));
    }

    #[test]
    fn has_no_date_for_text_that_is_not_one() {
        assert_eq!(internal_date(""), None);
        assert_eq!(internal_date("gestern"), None);
    }
}

#[cfg(test)]
mod local_file_url_tests {
    use super::local_file_url;
    use std::path::Path;

    // Three slashes, not four: the path already carries the leading one.
    #[test]
    fn a_posix_path_gets_exactly_three_slashes() {
        let url = local_file_url(Path::new("/Users/p/att/logo.png"));
        assert_eq!(url, "file:///Users/p/att/logo.png");
    }

    #[test]
    fn a_windows_path_keeps_its_drive_letter() {
        let url = local_file_url(Path::new("C:\\att\\logo.png"));
        assert_eq!(url, "file:///C:/att/logo.png");
    }
}

#[cfg(test)]
mod unique_filename_tests {
    use super::unique_filename;
    use std::collections::HashSet;

    // A booking.com confirmation: nine inline images, not one of them named.
    #[test]
    fn nameless_parts_never_share_a_file() {
        let mut taken = HashSet::new();
        let names: Vec<String> = (0..9).map(|_| unique_filename("attachment", &mut taken)).collect();
        assert_eq!(names[0], "attachment");
        assert_eq!(names[1], "attachment_2");
        assert_eq!(names[8], "attachment_9");
        assert_eq!(names.iter().collect::<HashSet<_>>().len(), 9);
    }

    #[test]
    fn the_extension_survives_the_counter() {
        let mut taken = HashSet::new();
        assert_eq!(unique_filename("logo.png", &mut taken), "logo.png");
        assert_eq!(unique_filename("logo.png", &mut taken), "logo_2.png");
        assert_eq!(unique_filename("logo.png", &mut taken), "logo_3.png");
    }

    #[test]
    fn distinct_names_are_left_alone() {
        let mut taken = HashSet::new();
        assert_eq!(unique_filename("a.pdf", &mut taken), "a.pdf");
        assert_eq!(unique_filename("b.pdf", &mut taken), "b.pdf");
    }

    // A sender may already have named a part the way the counter would.
    #[test]
    fn steps_past_a_name_the_sender_already_used() {
        let mut taken = HashSet::new();
        assert_eq!(unique_filename("logo.png", &mut taken), "logo.png");
        assert_eq!(unique_filename("logo_2.png", &mut taken), "logo_2.png");
        assert_eq!(unique_filename("logo.png", &mut taken), "logo_3.png");
    }
}

#[cfg(test)]
mod body_part_tests {
    use super::is_body_part;

    const JPEG: Option<&str> = Some("image/jpeg");
    const PDF: Option<&str> = Some("application/pdf");

    // Apple Mail on iPhone: the signature image declares itself inline, carries
    // no Content-ID at all, and the body points at a blob: URL of the sender's
    // own session. The declaration is the only signal there is.
    #[test]
    fn trusts_a_declared_inline_image_without_a_content_id() {
        let body = r#"<img src="blob:null/4e83da26" alt="image001.png">"#;
        assert!(is_body_part("Outlook-lurd1yg3.jpg", JPEG, None, Some(true), true, body));
    }

    // Same message: the spreadsheets say "attachment" and must stay listed.
    #[test]
    fn lists_a_declared_attachment() {
        assert!(!is_body_part(
            "Zaehlerstammdaten2.xlsx",
            Some("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            None,
            Some(false),
            true,
            "",
        ));
    }

    // Exchange stamps a Content-ID on genuine attachments. Treating that as
    // evidence of inline-ness is what hid real files; the invoice must be listed
    // even though it has one.
    #[test]
    fn a_content_id_alone_never_makes_a_part_inline() {
        let cid = Some("154B203019D811469F802BA7DB8293DE@EURP190.PROD.OUTLOOK.COM");
        assert!(!is_body_part("Rechnung_RE-2609.pdf", PDF, cid, Some(false), true, ""));
        // The same is true once the part is an image — a photo attached from Outlook.
        assert!(!is_body_part("IMG_0042.jpg", JPEG, cid, Some(false), true, ""));
    }

    // The rest of that message: a logo the body genuinely draws.
    #[test]
    fn a_cid_reference_in_the_body_outranks_the_declaration() {
        let body = r#"<img src="cid:signatureLogo" alt="Logo">"#;
        assert!(is_body_part("ATT00001.jpg", JPEG, Some("signatureLogo"), Some(true), true, body));
        // ...and it wins even when the sender called the part an attachment.
        assert!(is_body_part("ATT00001.jpg", JPEG, Some("signatureLogo"), Some(false), true, body));
    }

    // Gmail hands the header back with its angle brackets, the IMAP path without.
    #[test]
    fn matches_a_content_id_with_or_without_angle_brackets() {
        let body = r#"<img src="cid:logo@x">"#;
        assert!(is_body_part("logo.png", Some("image/png"), Some("<logo@x>"), None, true, body));
        assert!(is_body_part("logo.png", Some("image/png"), Some("logo@x"), None, true, body));
    }

    #[test]
    fn a_pdf_called_inline_is_still_a_file_the_user_wants() {
        assert!(!is_body_part("offer.pdf", PDF, None, Some(true), true, ""));
    }

    #[test]
    fn signature_parts_are_metadata_whatever_they_declare() {
        assert!(is_body_part("smime.p7s", Some("application/pkcs7-signature"), None, Some(false), true, ""));
    }

    // No Content-Disposition header at all: an unnamed image carrying a
    // Content-ID is embedded, one with a real filename is not.
    #[test]
    fn falls_back_to_the_filename_when_no_disposition_is_declared() {
        assert!(is_body_part("unnamed", Some("image/png"), Some("x@y"), None, false, ""));
        assert!(!is_body_part("holiday.png", Some("image/png"), Some("x@y"), None, true, ""));
        assert!(!is_body_part("unnamed", Some("image/png"), None, None, false, ""));
        assert!(!is_body_part("unnamed", Some("image/png"), Some(""), None, false, ""));
    }
}

#[cfg(test)]
mod header_batch_tests {
    use super::{fix_dates_from_arrivals, process_header_batch, FetchedMail};
    use crate::db::Database;
    use crate::models::Folder;
    use mail_parser::MessageParser;
    use std::collections::{HashMap, HashSet};

    fn header_mail(uid: u32, extra: &str) -> FetchedMail {
        let raw = format!("From: Anna Weber <anna.weber@studio-halde.example>\r\nSubject: Angebot\r\nMessage-ID: <p{uid}@studio-halde.example>\r\nDate: Mon, 05 Jan 2026 10:00:00 +0000\r\n{extra}\r\n");
        FetchedMail { uid, size: raw.len() as u32, raw_bytes: raw.into_bytes(), flags: Vec::new(), internal_date: None }
    }

    fn stored_priority(db: &Database, where_clause: &str) -> i64 {
        db.lock_db().query_row(&format!("SELECT high_priority FROM mails WHERE {where_clause}"), [], |r| r.get(0)).unwrap()
    }

    #[test]
    fn batch_stores_importance_high() {
        let db = fixture("importance");
        let batch = vec![header_mail(21, "Importance: high\r\n"), header_mail(22, "")];
        process_header_batch(&batch, &MessageParser::default(), "acc", &inbox(), &db, &HashSet::new());
        assert_eq!(stored_priority(&db, "uid = 21"), 1);
        assert_eq!(stored_priority(&db, "uid = 22"), 0);
    }

    #[test]
    fn high_priority_header_is_stored() {
        let db = fixture("x-priority");
        let raw = "From: Anna Weber <anna.weber@studio-halde.example>\r\nTo: sam@studio-halde.example\r\nSubject: Dringend\r\nMessage-ID: <dringend@studio-halde.example>\r\nX-Priority: 1 (Highest)\r\n\r\nBitte heute noch.\r\n";
        let id = super::insert_local_sent_mail(&db, "acc", "inbox", raw.as_bytes()).unwrap();
        assert_eq!(stored_priority(&db, &format!("id = '{id}'")), 1);
    }

    fn built_mail(subject: &str, high_priority: bool) -> Vec<u8> {
        let config = crate::smtp::SmtpConfig {
            host: "smtp.studio-halde.example".into(),
            port: 465,
            security: "ssl".into(),
            email: "anna.weber@studio-halde.example".into(),
            password: String::new(),
            auth_type: "password".into(),
            display_name: "Anna Weber".into(),
        };
        let message = crate::smtp::EmailMessage {
            to: vec!["sam@studio-halde.example".into()],
            cc: vec![],
            bcc: vec![],
            subject: subject.into(),
            body_text: "Hallo Sam".into(),
            body_html: None,
            in_reply_to: None,
            references: None,
            attachments: vec![],
            calendar_part: None,
            high_priority,
        };
        crate::smtp::build_message(config, message).unwrap()
    }

    #[test]
    fn reopened_draft_keeps_high_priority() {
        let db = fixture("draft-priority");
        super::insert_local_sent_mail(&db, "acc", "inbox", &built_mail("Dringend", true)).unwrap();
        super::insert_local_sent_mail(&db, "acc", "inbox", &built_mail("Normal", false)).unwrap();

        let mails = crate::commands::mails::list_mails_inner(&db.lock_db(), "inbox", None, None, &None, None).unwrap();
        let priority_of = |subject: &str| mails.iter().find(|m| m.subject == subject).map(|m| m.high_priority);
        assert_eq!(priority_of("Dringend"), Some(true));
        assert_eq!(priority_of("Normal"), Some(false));
    }

    fn fixture(tag: &str) -> Database {
        let dir = std::env::temp_dir().join(format!("prudii-header-batch-{}-{}", tag, std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let db = Database::new(dir).expect("temp db");
        {
            let conn = db.lock_db();
            conn.execute(
                "INSERT INTO accounts (id, email, display_name, provider, imap_host, smtp_host) \
                 VALUES ('acc', 'a@x.de', 'A', 'imap', 'imap.x.de', 'smtp.x.de')",
                [],
            ).unwrap();
            conn.execute(
                "INSERT INTO folders (id, account_id, name, folder_type, path, unread_count, total_count) \
                 VALUES ('inbox', 'acc', 'INBOX', 'inbox', 'INBOX', 0, 0)",
                [],
            ).unwrap();
        }
        db
    }

    fn inbox() -> Folder {
        Folder {
            id: "inbox".into(),
            account_id: "acc".into(),
            name: "INBOX".into(),
            folder_type: "inbox".into(),
            path: "INBOX".into(),
            unread_count: 0,
            total_count: 0,
            is_local: false,
            color: String::new(),
        }
    }

    fn fetched(uid: u32, subject: &str, message_id: &str, refs: Option<&str>) -> FetchedMail {
        let mut raw = format!(
            "From: Alice <alice@example.com>\r\nTo: Bob <bob@example.com>\r\nSubject: {}\r\nMessage-ID: {}\r\nDate: Mon, 05 Jan 2026 10:00:00 +0000\r\n",
            subject, message_id
        );
        if let Some(r) = refs {
            raw.push_str(&format!("References: {}\r\n", r));
        }
        raw.push_str("\r\n");
        let size = raw.len() as u32;
        FetchedMail { uid, raw_bytes: raw.into_bytes(), flags: vec![r"\Seen".to_string()], size, internal_date: None }
    }

    #[test]
    fn an_unreadable_date_header_falls_back_to_the_internal_date() {
        let db = fixture("internaldate");
        let parser = MessageParser::default();
        let raw = "From: Alice <alice@example.com>\r\nSubject: Old\r\nMessage-ID: <old@example.com>\r\nDate: Fri, 13 Oct 2023 08:15:00\r\n\r\n";
        let internal = chrono::DateTime::parse_from_rfc3339("2023-10-13T06:15:30Z").unwrap().with_timezone(&chrono::Utc);
        let batch = vec![FetchedMail {
            uid: 3,
            raw_bytes: raw.as_bytes().to_vec(),
            flags: Vec::new(),
            size: raw.len() as u32,
            internal_date: Some(internal),
        }];
        process_header_batch(&batch, &parser, "acc", &inbox(), &db, &HashSet::new());

        let conn = db.lock_db();
        let date: String = conn.query_row("SELECT date FROM mails WHERE uid = 3", [], |r| r.get(0)).unwrap();
        assert_eq!(date, "2023-10-13T06:15:30Z");
    }

    #[test]
    fn bulk_headers_are_stored_as_signal_headers() {
        let db = fixture("signals");
        let parser = MessageParser::default();
        let raw = "From: news@designweekly.example\r\nSubject: Wochenrückblick\r\nMessage-ID: <wr@designweekly.example>\r\nDate: Mon, 05 Jan 2026 10:00:00 +0000\r\nList-Id: <wr.designweekly.example>\r\nPRECEDENCE: Bulk\r\nX-Mailer: Brevo\r\n  Mailer 3\r\n\r\n";
        let batch = vec![FetchedMail { uid: 9, raw_bytes: raw.as_bytes().to_vec(), flags: Vec::new(), size: raw.len() as u32, internal_date: None }];
        process_header_batch(&batch, &parser, "acc", &inbox(), &db, &HashSet::new());

        let conn = db.lock_db();
        let stored: String = conn.query_row("SELECT signal_headers FROM mails WHERE uid = 9", [], |r| r.get(0)).unwrap();
        let v: serde_json::Value = serde_json::from_str(&stored).unwrap();
        assert_eq!(v["list-id"], "<wr.designweekly.example>");
        assert_eq!(v["precedence"], "Bulk");
        assert_eq!(v["x-mailer"], "Brevo Mailer 3");
        assert!(v.get("auto-submitted").is_none());
    }

    const FORGED_RAW: &str = "Authentication-Results: mx.example.net; spf=pass; dkim=pass; dmarc=fail\r\nFrom: Anna Weber <anna.weber@studio-halde.example>\r\nSubject: Rechnung\r\nMessage-ID: <auth@studio-halde.example>\r\nDate: Mon, 05 Jan 2026 10:00:00 +0000\r\nAuthentication-Results: x.example; dmarc=pass\r\n\r\nHallo\r\n";

    #[test]
    fn topmost_authentication_results_decide() {
        let msg = MessageParser::default().parse(FORGED_RAW.as_bytes()).unwrap();
        let v: serde_json::Value = serde_json::from_str(&super::message_signal_headers(&msg)).unwrap();
        assert_eq!(v["auth"]["dmarc"], "fail");
        assert_eq!(v["auth"]["dkim"], "pass");
    }

    #[test]
    fn local_mail_fields_keep_authentication_results() {
        let fields = super::local_mail_fields(FORGED_RAW.as_bytes()).unwrap();
        let v: serde_json::Value = serde_json::from_str(&fields.signal_headers).unwrap();
        assert_eq!(v["auth"]["dmarc"], "fail");
    }

    #[test]
    fn repair_moves_only_sync_time_stamps_back_to_the_arrival_date() {
        let db = fixture("repairdates");
        let parser = MessageParser::default();
        let mail = |uid: u32, date: &str| {
            let raw = format!("From: a@example.com\r\nSubject: m{uid}\r\nMessage-ID: <m{uid}@example.com>\r\nDate: {date}\r\n\r\n");
            FetchedMail { uid, raw_bytes: raw.into_bytes(), flags: Vec::new(), size: 0, internal_date: None }
        };
        process_header_batch(
            &[
                mail(1, "Tue, 13 Oct 2026 09:00:00 +0000"),
                mail(2, "Mon, 05 Jan 2026 10:00:00 +0000"),
                mail(3, "Mon, 05 Jan 2015 10:00:00 +0000"),
            ],
            &parser, "acc", &inbox(), &db, &HashSet::new(),
        );
        let at = |s: &str| chrono::DateTime::parse_from_rfc3339(s).unwrap().with_timezone(&chrono::Utc);
        let arrivals = HashMap::from([
            (1, at("2023-10-13T06:15:00Z")),
            (2, at("2026-01-05T10:02:00Z")),
            (3, at("2024-06-01T00:00:00Z")),
        ]);

        assert_eq!(fix_dates_from_arrivals(&db, "inbox", &arrivals), 1);

        let conn = db.lock_db();
        let date = |uid: u32| conn.query_row("SELECT date FROM mails WHERE uid = ?1", [uid], |r| r.get::<_, String>(0)).unwrap();
        assert_eq!(date(1), "2023-10-13T06:15:00Z");
        assert_eq!(date(2), "2026-01-05T10:00:00Z");
        assert_eq!(date(3), "2015-01-05T10:00:00Z");
    }

    #[test]
    fn repair_ignores_an_implausible_arrival_date() {
        let db = fixture("repairepoch");
        let parser = MessageParser::default();
        let raw = "From: a@example.com\r\nSubject: s\r\nMessage-ID: <e@example.com>\r\nDate: Mon, 05 Jan 2015 10:00:00 +0000\r\n\r\n";
        let mail = FetchedMail { uid: 9, raw_bytes: raw.as_bytes().to_vec(), flags: Vec::new(), size: 0, internal_date: None };
        process_header_batch(&[mail], &parser, "acc", &inbox(), &db, &HashSet::new());
        let epoch = chrono::DateTime::parse_from_rfc3339("1970-01-01T00:00:00Z").unwrap().with_timezone(&chrono::Utc);

        assert_eq!(fix_dates_from_arrivals(&db, "inbox", &HashMap::from([(9, epoch)])), 0);

        let conn = db.lock_db();
        let date: String = conn.query_row("SELECT date FROM mails WHERE uid = 9", [], |r| r.get(0)).unwrap();
        assert_eq!(date, "2015-01-05T10:00:00Z");
    }

    #[test]
    fn a_readable_date_header_wins_over_the_internal_date() {
        let db = fixture("dateheader");
        let parser = MessageParser::default();
        let mut mail = fetched(4, "Fresh", "<fresh@example.com>", None);
        mail.internal_date = Some(chrono::DateTime::parse_from_rfc3339("2026-01-05T10:02:00Z").unwrap().with_timezone(&chrono::Utc));
        process_header_batch(&[mail], &parser, "acc", &inbox(), &db, &HashSet::new());

        let conn = db.lock_db();
        let date: String = conn.query_row("SELECT date FROM mails WHERE uid = 4", [], |r| r.get(0)).unwrap();
        assert_eq!(date, "2026-01-05T10:00:00Z");
    }

    #[test]
    fn inserts_parse_headers_and_index_search() {
        let db = fixture("insert");
        let parser = MessageParser::default();
        let batch = vec![
            fetched(1, "Quarterly numbers", "<q1@example.com>", None),
            fetched(2, "Re: Quarterly numbers", "<q2@example.com>", Some("<q1@example.com>")),
        ];
        let (count, ids) = process_header_batch(&batch, &parser, "acc", &inbox(), &db, &HashSet::new());
        assert_eq!(count, 2);
        assert_eq!(ids.len(), 2);

        let conn = db.lock_db();
        let subj: String = conn.query_row(
            "SELECT subject FROM mails WHERE uid = 1", [], |r| r.get(0),
        ).unwrap();
        assert_eq!(subj, "Quarterly numbers");

        // Reply threads onto the parent via References (mail_parser hands the
        // header value back without angle brackets)
        let thread: String = conn.query_row(
            "SELECT thread_id FROM mails WHERE uid = 2", [], |r| r.get(0),
        ).unwrap();
        assert_eq!(thread, "q1@example.com");

        // The FTS trigger indexed the freshly inserted headers
        let hits: i64 = conn.query_row(
            "SELECT COUNT(*) FROM mails_fts WHERE mails_fts MATCH 'quarterly'", [], |r| r.get(0),
        ).unwrap();
        assert_eq!(hits, 2);
    }

    #[test]
    fn refetch_of_same_uids_is_idempotent() {
        let db = fixture("refetch");
        let parser = MessageParser::default();
        let batch = vec![fetched(7, "Once", "<once@example.com>", None)];
        let (first, _) = process_header_batch(&batch, &parser, "acc", &inbox(), &db, &HashSet::new());
        let (second, _) = process_header_batch(&batch, &parser, "acc", &inbox(), &db, &HashSet::new());
        assert_eq!(first, 1);
        assert_eq!(second, 0, "unique (account, folder, uid) makes refetch a no-op");

        let conn = db.lock_db();
        let rows: i64 = conn.query_row("SELECT COUNT(*) FROM mails", [], |r| r.get(0)).unwrap();
        assert_eq!(rows, 1);
    }

    #[test]
    fn mail_filed_into_local_folder_is_not_reinserted() {
        let db = fixture("localskip");
        let parser = MessageParser::default();
        let mut local_ids = HashSet::new();
        local_ids.insert("filed@example.com".to_string());

        let batch = vec![fetched(3, "Filed away", "<filed@example.com>", None)];
        let (count, _) = process_header_batch(&batch, &parser, "acc", &inbox(), &db, &local_ids);
        assert_eq!(count, 0, "locally filed mail must not reappear in the source folder");
    }

    #[test]
    fn locally_moved_row_is_claimed_by_uid_instead_of_duplicated() {
        let db = fixture("claim");
        {
            let conn = db.lock_db();
            // A locally-moved mail: sits in this folder with no UID yet.
            // message_id stored the way the parser produces it (no brackets).
            conn.execute(
                "INSERT INTO mails (id, account_id, folder_id, message_id, uid, subject, from_name, from_email, to_json, cc_json, bcc_json, date, snippet, body_text, body_html, is_read, is_starred, is_flagged, is_replied, is_forwarded, has_attachments, size_bytes) \
                 VALUES ('moved', 'acc', 'inbox', 'moved@example.com', NULL, 'Moved', 'A', 'alice@example.com', '[]', '[]', '[]', '2026-01-01T00:00:00Z', '', '', '', 0, 0, 0, 0, 0, 0, 0)",
                [],
            ).unwrap();
        }
        let parser = MessageParser::default();
        let batch = vec![fetched(42, "Moved", "<moved@example.com>", None)];
        let (count, _) = process_header_batch(&batch, &parser, "acc", &inbox(), &db, &HashSet::new());
        assert_eq!(count, 0, "claimed, not inserted");

        let conn = db.lock_db();
        let (rows, uid): (i64, Option<u32>) = conn.query_row(
            "SELECT COUNT(*), MAX(uid) FROM mails WHERE account_id = 'acc'", [], |r| Ok((r.get(0)?, r.get(1)?)),
        ).unwrap();
        assert_eq!(rows, 1);
        assert_eq!(uid, Some(42), "existing row got the server UID");
    }
}

#[cfg(test)]
mod invite_tests {
    use super::store_body_and_attachments;
    use crate::db::Database;
    use base64::Engine;

    const ICS: &str = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nMETHOD:REQUEST\r\nBEGIN:VEVENT\r\nUID:review-1@example.com\r\nDTSTART:20261020T070000Z\r\nDTEND:20261020T080000Z\r\nSUMMARY:Review\r\nORGANIZER:mailto:robin@example.com\r\nATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE:mailto:sam@example.com\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";

    fn fixture() -> Database {
        let db = Database::new(std::env::temp_dir().join(format!("prudii-invite-imap-{}", uuid::Uuid::new_v4()))).expect("temp db");
        {
            let conn = db.lock_db();
            conn.execute(
                "INSERT INTO accounts (id, email, display_name, provider, imap_host, smtp_host) VALUES ('acc', 'sam@example.com', 'Sam', 'imap', 'imap.example.com', 'smtp.example.com')",
                [],
            )
            .unwrap();
            conn.execute("INSERT INTO folders (id, account_id, name, folder_type, path) VALUES ('inbox', 'acc', 'INBOX', 'inbox', 'INBOX')", []).unwrap();
            conn.execute("INSERT INTO mails (id, account_id, folder_id, uid, from_email) VALUES ('m1', 'acc', 'inbox', 1, 'robin@example.com')", []).unwrap();
        }
        db
    }

    fn invitation(with_file: bool) -> Vec<u8> {
        let file = if with_file {
            format!(
                "--mixed\r\nContent-Type: application/ics; name=\"invite.ics\"\r\nContent-Disposition: attachment; filename=\"invite.ics\"\r\nContent-Transfer-Encoding: base64\r\n\r\n{}\r\n",
                base64::engine::general_purpose::STANDARD.encode(ICS)
            )
        } else {
            String::new()
        };
        format!(
            "From: Robin <robin@example.com>\r\nTo: sam@example.com\r\nSubject: Invitation: Review\r\nMessage-ID: <review-1@example.com>\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"mixed\"\r\n\r\n--mixed\r\nContent-Type: multipart/alternative; boundary=\"alt\"\r\n\r\n--alt\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nYou are invited.\r\n--alt\r\nContent-Type: text/calendar; charset=UTF-8; method=REQUEST\r\n\r\n{}\r\n--alt--\r\n{}--mixed--\r\n",
            ICS, file
        )
        .into_bytes()
    }

    fn state(db: &Database) -> (Option<String>, Vec<String>, i64) {
        let conn = db.lock_db();
        let method: Option<String> = conn.query_row("SELECT invite_method FROM mails WHERE id = 'm1'", [], |r| r.get(0)).unwrap();
        let files: Vec<String> = conn
            .prepare("SELECT filename FROM attachments WHERE mail_id = 'm1' ORDER BY filename")
            .unwrap()
            .query_map([], |r| r.get(0))
            .unwrap()
            .map(Result::unwrap)
            .collect();
        let has: i64 = conn.query_row("SELECT has_attachments FROM mails WHERE id = 'm1'", [], |r| r.get(0)).unwrap();
        (method, files, has)
    }

    #[tokio::test]
    async fn an_inline_invitation_is_recorded_but_not_listed_as_a_file() {
        let db = fixture();
        store_body_and_attachments(&db, "m1", &invitation(false)).await.unwrap();
        assert_eq!(state(&db), (Some("REQUEST".to_string()), vec![], 0));
    }

    #[tokio::test]
    async fn an_attached_invite_file_stays_visible() {
        let db = fixture();
        store_body_and_attachments(&db, "m1", &invitation(true)).await.unwrap();
        assert_eq!(state(&db), (Some("REQUEST".to_string()), vec!["invite.ics".to_string()], 1));
    }

    const WITH_TEXT: &str = "SUMMARY:Review\r\nDESCRIPTION:Hello Sam\\,\\n\\nplease join.\\n\r\nX-ALT-DESC;FMTTYPE=text/html:<p>Hello Sam\\, please join.</p>\r\n";

    fn body(db: &Database) -> (String, String, String) {
        db.lock_db()
            .query_row("SELECT body_text, body_html, snippet FROM mails WHERE id = 'm1'", [], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))
            .unwrap()
    }

    #[tokio::test]
    async fn a_calendar_only_invitation_shows_what_the_organizer_wrote() {
        let db = fixture();
        let raw = format!(
            "From: Robin <robin@example.com>\r\nTo: sam@example.com\r\nSubject: Review\r\nMessage-ID: <review-2@example.com>\r\nMIME-Version: 1.0\r\nContent-Type: text/calendar; charset=UTF-8; method=REQUEST\r\n\r\n{}",
            ICS.replace("SUMMARY:Review\r\n", WITH_TEXT)
        );
        store_body_and_attachments(&db, "m1", raw.as_bytes()).await.unwrap();
        assert_eq!(
            body(&db),
            ("Hello Sam,\n\nplease join.".to_string(), "<p>Hello Sam, please join.</p>".to_string(), "Hello Sam,  please join.".to_string())
        );
        assert_eq!(state(&db), (Some("REQUEST".to_string()), vec![], 0));
    }

    #[tokio::test]
    async fn the_text_of_the_mail_wins_over_the_event_description() {
        let db = fixture();
        let raw = String::from_utf8(invitation(false)).unwrap().replace("SUMMARY:Review\r\n", WITH_TEXT);
        store_body_and_attachments(&db, "m1", raw.as_bytes()).await.unwrap();
        let (text, html, _) = body(&db);
        assert_eq!(text.trim(), "You are invited.");
        assert!(!html.contains("please join"));
    }
}

#[cfg(test)]
mod local_mail_tests {
    use super::{insert_local_mail, insert_local_sent_mail, InsertOutcome};
    use crate::test_support::{seed_account, seed_folder, temp_db};

    const RAW: &str = "From: Anna Weber <anna@studio-halde.example>\r\nTo: sam@studio-halde.example\r\nSubject: Angebot\r\nMessage-ID: <angebot@studio-halde.example>\r\nDate: Mon, 05 Jan 2026 10:00:00 +0000\r\n\r\nHallo Sam\r\n";

    fn setup() -> (crate::db::Database, String, String) {
        let db = temp_db();
        let (account, folder) = {
            let conn = db.lock_db();
            let account = seed_account(&conn, "sam@studio-halde.example");
            let folder = seed_folder(&conn, &account, "inbox");
            (account, folder)
        };
        (db, account, folder)
    }

    fn row(db: &crate::db::Database, id: &str) -> (String, String, String, i64) {
        db.lock_db()
            .query_row(
                "SELECT subject, from_email, body_text, is_read FROM mails WHERE id = ?1",
                [id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .unwrap()
    }

    #[test]
    fn inserts_parsed_mail_with_bodies_and_read_flag() {
        let (db, account, folder) = setup();
        let outcome = insert_local_mail(&db, &account, &folder, "m1", RAW.as_bytes(), false).unwrap();
        assert!(matches!(outcome, InsertOutcome::Inserted(ref id) if id == "m1"));
        let (subject, from, body, is_read) = row(&db, "m1");
        assert_eq!(subject, "Angebot");
        assert_eq!(from, "anna@studio-halde.example");
        assert!(body.contains("Hallo Sam"));
        assert_eq!(is_read, 0);
    }

    #[test]
    fn duplicate_message_id_maps_to_existing_row() {
        let (db, account, folder) = setup();
        insert_local_mail(&db, &account, &folder, "m1", RAW.as_bytes(), false).unwrap();
        let outcome = insert_local_mail(&db, &account, &folder, "m2", RAW.as_bytes(), false).unwrap();
        assert!(matches!(outcome, InsertOutcome::Existing(ref id) if id == "m1"));
        let count: i64 = db.lock_db().query_row("SELECT COUNT(*) FROM mails", [], |r| r.get(0)).unwrap();
        assert_eq!(count, 1);
    }

    #[test]
    fn same_message_id_in_other_folder_is_inserted() {
        let (db, account, folder) = setup();
        let other = seed_folder(&db.lock_db(), &account, "archive");
        insert_local_mail(&db, &account, &folder, "m1", RAW.as_bytes(), false).unwrap();
        let outcome = insert_local_mail(&db, &account, &other, "m2", RAW.as_bytes(), false).unwrap();
        assert!(matches!(outcome, InsertOutcome::Inserted(_)));
    }

    #[test]
    fn mails_without_message_id_never_collide() {
        let (db, account, folder) = setup();
        let raw = "From: Anna Weber <anna@studio-halde.example>\r\nSubject: Ohne ID\r\n\r\nHallo\r\n";
        let a = insert_local_mail(&db, &account, &folder, "m1", raw.as_bytes(), false).unwrap();
        let b = insert_local_mail(&db, &account, &folder, "m2", raw.as_bytes(), false).unwrap();
        assert!(matches!(a, InsertOutcome::Inserted(_)));
        assert!(matches!(b, InsertOutcome::Inserted(_)));
    }

    #[test]
    fn placeholder_fields_keep_the_raw_sender() {
        let raw = b"From: Anna Weber <anna@studio-halde.example>\r\n\xff\xfe\x00 not a header";
        let f = super::placeholder_mail_fields(raw);
        assert_eq!(f.subject, "");
        assert_eq!(f.from_name, "Anna Weber");
        assert_eq!(f.from_email, "anna@studio-halde.example");
    }

    #[test]
    fn empty_bytes_still_insert_a_placeholder() {
        let (db, account, folder) = setup();
        assert!(super::local_mail_fields(b"").is_none());
        let outcome = insert_local_mail(&db, &account, &folder, "m1", b"", false).unwrap();
        assert!(matches!(outcome, InsertOutcome::Inserted(_)));
        assert_eq!(row(&db, "m1").0, "");
    }

    #[test]
    fn sent_mail_is_stored_as_read() {
        let (db, account, folder) = setup();
        let id = insert_local_sent_mail(&db, &account, &folder, RAW.as_bytes()).unwrap();
        assert_eq!(row(&db, &id).3, 1);
    }
}
