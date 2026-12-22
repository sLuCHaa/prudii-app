pub mod mail_sort;
pub(crate) mod signatures;

use anyhow::Result;
use rusqlite::Connection;
use std::path::PathBuf;
use std::sync::{Mutex, MutexGuard};

pub(crate) const SCHEMA_VERSION: u32 = 52;

pub struct Database {
    pub conn: Mutex<Connection>,
    // UI reads; under WAL they run while `conn` is busy writing (e.g. a sync batch).
    read_conn: Mutex<Connection>,
    pub data_dir: PathBuf,
}

impl Database {
    pub fn new(app_data_dir: PathBuf) -> Result<Self> {
        std::fs::create_dir_all(&app_data_dir)?;
        let db_path = app_data_dir.join("prudii.db");

        // Migration is fully incremental — never delete the DB.
        // schema.sql uses CREATE TABLE IF NOT EXISTS, ALTER TABLE migrations
        // silently ignore "duplicate column" errors, and version is bumped last.

        let conn = Connection::open(&db_path)?;
        // WAL mode allows concurrent readers with one writer, preventing UI freezes during sync
        // busy_timeout prevents immediate SQLITE_BUSY errors during concurrent access
        conn.execute_batch("PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA secure_delete=FAST; PRAGMA foreign_keys=ON; PRAGMA busy_timeout=30000;")?;
        mail_sort::register_functions(&conn)?;

        let read_conn = Connection::open(&db_path)?;
        read_conn.execute_batch("PRAGMA secure_delete=FAST; PRAGMA busy_timeout=30000; PRAGMA query_only=ON;")?;
        mail_sort::register_functions(&read_conn)?;

        let db = Self {
            conn: Mutex::new(conn),
            read_conn: Mutex::new(read_conn),
            data_dir: app_data_dir,
        };
        db.run_migrations()?;
        Ok(db)
    }

    /// Lock the database connection, recovering from a poisoned mutex.
    /// If a previous thread panicked while holding the lock, we recover
    /// instead of propagating the panic.
    pub fn lock_db(&self) -> MutexGuard<'_, Connection> {
        self.conn.lock().unwrap_or_else(|poisoned| {
            log::warn!("Database mutex was poisoned, recovering...");
            poisoned.into_inner()
        })
    }

    /// Read-only connection for UI queries, never blocked by writes on `lock_db`.
    /// Must not be held while taking `lock_db`, or vice versa.
    pub fn read_db(&self) -> MutexGuard<'_, Connection> {
        self.read_conn.lock().unwrap_or_else(|poisoned| {
            log::warn!("Read connection mutex was poisoned, recovering...");
            poisoned.into_inner()
        })
    }

    fn run_migrations(&self) -> Result<()> {
        let conn = self.lock_db();
        let schema = include_str!("schema.sql");
        conn.execute_batch(schema)?;

        // Read the current schema version once before running any migrations.
        // Individual versioned migrations and expensive cleanup are gated on this value.
        let prev_version: u32 = conn.pragma_query_value(None, "user_version", |row| row.get(0)).unwrap_or(0);

        // Run all ALTER TABLE migrations (silently ignore "duplicate column" errors)
        // stored_password holds the sealed account secret (see credentials.rs)
        let _ = conn.execute_batch("ALTER TABLE attachments ADD COLUMN declared_inline INTEGER NOT NULL DEFAULT 0;");
        let _ = conn.execute_batch("ALTER TABLE accounts ADD COLUMN stored_password TEXT DEFAULT '';");
        let _ = conn.execute_batch("ALTER TABLE accounts ADD COLUMN signature_html TEXT DEFAULT '';");
        let _ = conn.execute_batch("ALTER TABLE accounts ADD COLUMN signature_text TEXT DEFAULT '';");
        let _ = conn.execute_batch("ALTER TABLE accounts ADD COLUMN sync_interval_minutes INTEGER DEFAULT 5;");
        let _ = conn.execute_batch("ALTER TABLE accounts ADD COLUMN signature_on_compose INTEGER DEFAULT 1;");
        let _ = conn.execute_batch("ALTER TABLE accounts ADD COLUMN signature_on_reply INTEGER DEFAULT 1;");
        let _ = conn.execute_batch("ALTER TABLE folders ADD COLUMN is_local INTEGER DEFAULT 0;");
        let _ = conn.execute_batch("ALTER TABLE folders ADD COLUMN color TEXT DEFAULT '';");
        let _ = conn.execute_batch("ALTER TABLE mails ADD COLUMN flags TEXT DEFAULT '';");
        let _ = conn.execute_batch("ALTER TABLE accounts ADD COLUMN smtp_security TEXT DEFAULT 'ssl';");
        let _ = conn.execute_batch("ALTER TABLE accounts ADD COLUMN load_external_images TEXT NOT NULL DEFAULT 'always';");
        let _ = conn.execute_batch("ALTER TABLE folders ADD COLUMN uid_validity INTEGER DEFAULT 0;");
        let _ = conn.execute_batch("ALTER TABLE folders ADD COLUMN uid_next INTEGER DEFAULT 0;");
        let _ = conn.execute_batch("ALTER TABLE accounts ADD COLUMN gmail_history_id TEXT DEFAULT '';");
        let _ = conn.execute_batch("ALTER TABLE folders ADD COLUMN delta_link TEXT DEFAULT '';");
        let _ = conn.execute_batch("ALTER TABLE folders ADD COLUMN dates_checked INTEGER NOT NULL DEFAULT 0;");
        let _ = conn.execute_batch("ALTER TABLE mails ADD COLUMN list_unsubscribe TEXT DEFAULT '';");
        let _ = conn.execute_batch("ALTER TABLE mails ADD COLUMN is_pinned INTEGER NOT NULL DEFAULT 0;");
        let _ = conn.execute_batch("ALTER TABLE mails ADD COLUMN snoozed_until TEXT DEFAULT '';");
        let _ = conn.execute_batch("CREATE INDEX IF NOT EXISTS idx_mails_pinned ON mails(is_pinned) WHERE is_pinned = 1;");
        let _ = conn.execute_batch("CREATE INDEX IF NOT EXISTS idx_mails_snoozed ON mails(snoozed_until) WHERE snoozed_until != '';");
        // Composite indexes for common query patterns (folder listing, starred view)
        let _ = conn.execute_batch("CREATE INDEX IF NOT EXISTS idx_mails_folder_date ON mails(folder_id, date DESC);");
        let _ = conn.execute_batch("CREATE INDEX IF NOT EXISTS idx_mails_starred_date ON mails(is_starred, date DESC) WHERE is_starred = 1;");
        // list_mails orders by is_pinned DESC, date DESC — without the pinned
        // column in the index SQLite sorts the whole folder on every page.
        let _ = conn.execute_batch("CREATE INDEX IF NOT EXISTS idx_mails_folder_pinned_date ON mails(folder_id, is_pinned DESC, date DESC);");
        // search_attachments/count_attachments filter on is_inline = 0
        let _ = conn.execute_batch("CREATE INDEX IF NOT EXISTS idx_attachments_inline ON attachments(is_inline, mail_id);");
        // Body prefetch and backfill look for mails without a body; without this they read every body in the folder.
        let _ = conn.execute_batch("CREATE INDEX IF NOT EXISTS idx_mails_folder_missing_body ON mails(folder_id, date DESC) WHERE body_text = '' AND uid IS NOT NULL;");
        {
            use crate::models::*;
            for column in [
                format!("incoming_protocol TEXT NOT NULL DEFAULT '{DEFAULT_INCOMING_PROTOCOL}'"),
                format!("incoming_security TEXT NOT NULL DEFAULT '{DEFAULT_INCOMING_SECURITY}'"),
                format!("pop3_delete_mode TEXT NOT NULL DEFAULT '{DEFAULT_POP3_DELETE_MODE}'"),
                format!("pop3_delete_after_days INTEGER NOT NULL DEFAULT {DEFAULT_POP3_DELETE_AFTER_DAYS}"),
                format!("pop3_delete_with_local INTEGER NOT NULL DEFAULT {}", DEFAULT_POP3_DELETE_WITH_LOCAL as i32),
            ] {
                let _ = conn.execute_batch(&format!("ALTER TABLE accounts ADD COLUMN {column};"));
            }
        }
        let _ = conn.execute_batch("ALTER TABLE pop3_uidls ADD COLUMN server TEXT;");

        let _ = conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS ai_cache (
                id TEXT PRIMARY KEY,
                mail_id TEXT NOT NULL,
                cache_type TEXT NOT NULL,
                result TEXT NOT NULL,
                model TEXT NOT NULL,
                created_at TEXT NOT NULL DEFAULT (datetime('now')),
                UNIQUE(mail_id, cache_type)
            );"
        );

        // Upgrade-gated: full-table cleanup scans ran on every start and could
        // stall the launch for seconds on a cold cache.
        if prev_version < SCHEMA_VERSION {
            let att_dupes: usize = conn.execute(
                "DELETE FROM attachments WHERE rowid NOT IN (
                    SELECT MIN(rowid) FROM attachments GROUP BY mail_id, filename
                )",
                [],
            ).unwrap_or(0);
            if att_dupes > 0 {
                log::info!("DB cleanup: removed {} duplicate attachments", att_dupes);
            }
        }
        let _ = conn.execute_batch(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_attachments_unique ON attachments(mail_id, filename);"
        );

        let _ = conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS app_settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );"
        );

        // License cache table (singleton: id=1 enforced)
        let _ = conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS license_cache (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                user_email TEXT NOT NULL DEFAULT '',
                plan TEXT NOT NULL DEFAULT 'free',
                license_key TEXT NOT NULL DEFAULT '',
                valid_until TEXT NOT NULL DEFAULT '',
                features TEXT NOT NULL DEFAULT '[]',
                signature TEXT NOT NULL DEFAULT '',
                last_verified TEXT NOT NULL DEFAULT '',
                device_id TEXT NOT NULL DEFAULT '',
                pb_auth_token TEXT NOT NULL DEFAULT ''
            );"
        );
        let _ = conn.execute_batch(
            "INSERT OR IGNORE INTO license_cache (id) VALUES (1);"
        );
        let _ = conn.execute_batch("ALTER TABLE license_cache ADD COLUMN last_seen INTEGER NOT NULL DEFAULT 0;");
        let _ = conn.execute_batch("ALTER TABLE license_cache ADD COLUMN token_v2 TEXT NOT NULL DEFAULT '';");

        // Reply-To header support (RFC 2822)
        let _ = conn.execute_batch("ALTER TABLE mails ADD COLUMN reply_to_json TEXT DEFAULT '[]';");

        // v38: bracket-normalized message-id columns for thread lookup.
        // Message-IDs are stored inconsistently (with/without <>) depending on
        // the sync path; get_thread_mails used to strip brackets with REPLACE()
        // inside the WHERE clause, which made every lookup an unindexable full
        // scan × 3. VIRTUAL generated columns stay correct on every insert path
        // without touching the writers, and the indexes make thread lookup a
        // handful of point reads.
        let _ = conn.execute_batch(
            "ALTER TABLE mails ADD COLUMN message_id_norm TEXT GENERATED ALWAYS AS (REPLACE(REPLACE(COALESCE(message_id, ''), '<', ''), '>', '')) VIRTUAL;"
        );
        let _ = conn.execute_batch(
            "ALTER TABLE mails ADD COLUMN in_reply_to_norm TEXT GENERATED ALWAYS AS (REPLACE(REPLACE(COALESCE(in_reply_to, ''), '<', ''), '>', '')) VIRTUAL;"
        );
        let _ = conn.execute_batch(
            "ALTER TABLE mails ADD COLUMN thread_id_norm TEXT GENERATED ALWAYS AS (REPLACE(REPLACE(COALESCE(thread_id, ''), '<', ''), '>', '')) VIRTUAL;"
        );
        let _ = conn.execute_batch("CREATE INDEX IF NOT EXISTS idx_mails_msgid_norm ON mails(account_id, message_id_norm);");
        let _ = conn.execute_batch("CREATE INDEX IF NOT EXISTS idx_mails_irt_norm ON mails(account_id, in_reply_to_norm);");
        let _ = conn.execute_batch("CREATE INDEX IF NOT EXISTS idx_mails_tid_norm ON mails(account_id, thread_id_norm);");

        // v38: swap mails_fts from a standalone table (mail_id UNINDEXED — every
        // body write/delete full-scanned the whole index) to external content
        // over mails, kept in sync by the triggers in schema.sql.
        // MUST run before any migration below that writes mails rows: on an old
        // database the triggers created by schema.sql already exist while the
        // OLD table is still in place, and a fired trigger against it would
        // fail the migration. One-time index rebuild on upgrade.
        if prev_version < 38 {
            let t0 = std::time::Instant::now();
            let _ = conn.execute_batch("DROP TABLE IF EXISTS mails_fts;");
            let _ = conn.execute_batch(
                "CREATE VIRTUAL TABLE mails_fts USING fts5(
                    subject,
                    from_email,
                    from_name,
                    body_text,
                    snippet,
                    content='mails',
                    content_rowid='rowid',
                    tokenize='unicode61'
                );"
            );
            let _ = conn.execute_batch("INSERT INTO mails_fts(mails_fts) VALUES('rebuild');");
            log::info!("DB v38: rebuilt mails_fts as external content in {:?}", t0.elapsed());
        }

        // v47: the index gains the preview column. schema.sql only creates
        // missing objects, so an older index and its triggers are replaced
        // here — before any migration below writes mails rows. One transaction,
        // so a crash mid-rebuild cannot leave an empty index behind; detected
        // rather than version-gated, so a failed attempt is retried next start.
        let fts_has_snippet = conn
            .query_row(
                "SELECT COUNT(*) FROM pragma_table_info('mails_fts') WHERE name = 'snippet'",
                [],
                |row| row.get::<_, i64>(0),
            )
            .map(|n| n > 0)
            .unwrap_or(true);
        if !fts_has_snippet {
            let t0 = std::time::Instant::now();
            let rebuild = format!(
                "BEGIN;
                 DROP TRIGGER IF EXISTS mails_fts_ai;
                 DROP TRIGGER IF EXISTS mails_fts_ad;
                 DROP TRIGGER IF EXISTS mails_fts_au;
                 DROP TABLE IF EXISTS mails_fts;
                 {schema}
                 INSERT INTO mails_fts(mails_fts) VALUES('rebuild');
                 COMMIT;"
            );
            match conn.execute_batch(&rebuild) {
                Ok(()) => log::info!("DB v47: rebuilt mails_fts with the preview column in {:?}", t0.elapsed()),
                Err(e) => {
                    let _ = conn.execute_batch("ROLLBACK;");
                    log::error!("DB v47: rebuilding mails_fts failed, keeping the old index: {}", e);
                }
            }
        }

        // v38: compose-window autosave snapshots (crash/quit safety net).
        let _ = conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS compose_autosaves (
                id TEXT PRIMARY KEY,
                payload TEXT NOT NULL,
                updated_at TEXT NOT NULL DEFAULT (datetime('now'))
            );"
        );

        // v38: contacts table for recipient autocomplete — populated
        // incrementally from synced mail (see contacts.rs). Searching this
        // instead of LIKE-scanning the whole mails table per keystroke.
        let _ = conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS contacts (
                account_id TEXT NOT NULL,
                email TEXT NOT NULL,
                name TEXT NOT NULL DEFAULT '',
                last_seen TEXT NOT NULL DEFAULT '',
                frequency INTEGER NOT NULL DEFAULT 1,
                PRIMARY KEY (account_id, email)
            );"
        );

        // Drafts table: add missing columns for scheduled sends
        let _ = conn.execute_batch("ALTER TABLE drafts ADD COLUMN attachments_json TEXT DEFAULT '';");
        let _ = conn.execute_batch("ALTER TABLE drafts ADD COLUMN references_header TEXT DEFAULT '';");
        let _ = conn.execute_batch("ALTER TABLE drafts ADD COLUMN retry_count INTEGER NOT NULL DEFAULT 0;");

        let _ = conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS email_templates (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                subject TEXT NOT NULL DEFAULT '',
                body_html TEXT NOT NULL DEFAULT '',
                body_text TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL DEFAULT (datetime('now')),
                updated_at TEXT NOT NULL DEFAULT (datetime('now'))
            );"
        );

        // Always log total mail count for diagnostics (fast, always runs)
        let total_mails: i32 = conn.query_row("SELECT COUNT(*) FROM mails", [], |row| row.get(0)).unwrap_or(0);
        log::info!("DB startup: {} total mails (schema v{}, prev v{})", total_mails, SCHEMA_VERSION, prev_version);

        // Expensive duplicate diagnostic: only run during schema upgrades
        if prev_version < SCHEMA_VERSION {
            let dup_count: i32 = conn.query_row(
                "SELECT COUNT(*) FROM mails WHERE rowid NOT IN (
                    SELECT MIN(rowid) FROM mails
                    GROUP BY account_id, folder_id, COALESCE(NULLIF(message_id, ''), id)
                )",
                [],
                |row| row.get(0),
            ).unwrap_or(0);
            log::info!("DB upgrade: {} duplicates found (schema v{})", dup_count, SCHEMA_VERSION);
        }

        // Fix mails with empty date (caused by Outlook messages missing receivedDateTime).
        // Set to current UTC time so the frontend doesn't crash on Invalid Date.
        // Use RFC3339 with `T` and `Z` so parseISO interprets it as UTC, not local time.
        if prev_version < SCHEMA_VERSION {
            let fixed_dates: usize = conn.execute(
                "UPDATE mails SET date = strftime('%Y-%m-%dT%H:%M:%SZ', 'now') WHERE date IS NULL OR date = ''",
                [],
            ).unwrap_or(0);
            if fixed_dates > 0 {
                log::info!("DB cleanup: fixed {} mails with empty date", fixed_dates);
            }
        }

        // v33 fix: rewrite Gmail/Outlook mail dates from "YYYY-MM-DD HH:MM:SS" (UTC values
        // without a timezone marker) to RFC3339 "YYYY-MM-DDTHH:MM:SSZ". The old format was
        // parsed as local time by the frontend, causing UTC numbers to be displayed
        // verbatim (e.g. an email arriving 16:30 CEST showed as 14:30).
        if prev_version < 33 {
            let fixed_tz: usize = conn.execute(
                "UPDATE mails SET date = REPLACE(date, ' ', 'T') || 'Z' \
                 WHERE date GLOB '????-??-?? ??:??:??'",
                [],
            ).unwrap_or(0);
            if fixed_tz > 0 {
                log::info!("DB v33 fix: normalized {} mail dates to RFC3339 UTC (T...Z)", fixed_tz);
            }
        }

        // v35 fix: has_attachments used to count inline parts (embedded signature
        // images), so headers announced attachments for a list the UI correctly
        // showed as empty. For mails whose body was fetched, the attachments
        // table is authoritative — clear the flag when no real attachment exists.
        if prev_version < 35 {
            let fixed: usize = conn.execute(
                "UPDATE mails SET has_attachments = 0
                 WHERE has_attachments = 1
                   AND (body_html != '' OR body_text != '')
                   AND id NOT IN (SELECT mail_id FROM attachments WHERE is_inline = 0)",
                [],
            ).unwrap_or(0);
            if fixed > 0 {
                log::info!("DB v35 fix: cleared inline-only has_attachments on {} mails", fixed);
            }
        }

        // v36 fix: S/MIME/PGP signature parts (smime.p7s) are mail metadata, not
        // attachments — mark existing rows inline and clear the attachment flag
        // for mails whose only "attachments" were signatures.
        if prev_version < 36 {
            let sigs: usize = conn.execute(
                "UPDATE attachments SET is_inline = 1
                 WHERE is_inline = 0
                   AND (LOWER(filename) LIKE '%.p7s' OR LOWER(filename) LIKE '%.p7m'
                        OR LOWER(COALESCE(mime_type,'')) LIKE '%pkcs7-signature%'
                        OR LOWER(COALESCE(mime_type,'')) LIKE '%pkcs7-mime%'
                        OR LOWER(COALESCE(mime_type,'')) LIKE '%pgp-signature%')",
                [],
            ).unwrap_or(0);
            let flags: usize = conn.execute(
                "UPDATE mails SET has_attachments = 0
                 WHERE has_attachments = 1
                   AND (body_html != '' OR body_text != '')
                   AND id NOT IN (SELECT mail_id FROM attachments WHERE is_inline = 0)",
                [],
            ).unwrap_or(0);
            if sigs > 0 || flags > 0 {
                log::info!("DB v36 fix: {} signature parts marked inline, {} attachment flags cleared", sigs, flags);
            }
        }

        // v37: bodies used to inline embedded images as base64 (multi-MB DOMs
        // that bog down the shared render process). Clear oversized refetchable
        // bodies so they reload with file references.
        if prev_version < 37 {
            let cleared: usize = conn.execute(
                "UPDATE mails SET body_html = '', body_text = ''
                 WHERE length(body_html) > 1000000
                   AND uid IS NOT NULL
                   AND body_html LIKE '%;base64,%'",
                [],
            ).unwrap_or(0);
            if cleared > 0 {
                log::info!("DB v37 fix: cleared {} oversized inlined bodies for refetch", cleared);
            }
        }

        // v39: embedded images (signature logos etc.) that senders declare as
        // regular attachments. Their cid: reference was rewritten to the stored
        // file's local_path at fetch time — that path appearing in body_html is
        // the ground truth that the image renders inline. New fetches classify
        // this correctly; this reclassifies what's already in the database.
        if prev_version < 39 {
            let reclassified: usize = conn.execute(
                "UPDATE attachments SET is_inline = 1
                 WHERE is_inline = 0
                   AND LOWER(COALESCE(mime_type, '')) LIKE 'image/%'
                   AND COALESCE(content_id, '') != ''
                   AND COALESCE(local_path, '') != ''
                   AND EXISTS (SELECT 1 FROM mails m WHERE m.id = attachments.mail_id
                               AND instr(m.body_html, attachments.local_path) > 0)",
                [],
            ).unwrap_or(0);
            let flags: usize = conn.execute(
                "UPDATE mails SET has_attachments = 0
                 WHERE has_attachments = 1
                   AND (body_html != '' OR body_text != '')
                   AND id NOT IN (SELECT mail_id FROM attachments WHERE is_inline = 0)",
                [],
            ).unwrap_or(0);
            if reclassified > 0 || flags > 0 {
                log::info!("DB v39: {} embedded images reclassified as inline, {} attachment flags cleared", reclassified, flags);
            }
        }

        // v41: inline-ness used to be inferred from a Content-ID, which senders
        // stamp on genuine attachments too (an Exchange invoice arrives with one
        // beside Content-Disposition: attachment). The sender's own declaration
        // is now stored and believed — but only a fresh fetch can learn it, and
        // the header is long gone from what is cached here. Clear the bodies this
        // actually affects: a mail showing an image reference nothing in the
        // database resolves, while an image sits in its attachment list. All
        // three account types refetch a cleared body on next open.
        if prev_version < 41 {
            let cleared: usize = conn.execute(
                "UPDATE mails SET body_html = '', body_text = ''
                 WHERE (body_html != '' OR body_text != '')
                   AND (instr(body_html, 'blob:') > 0 OR instr(body_html, 'cid:') > 0)
                   AND id IN (SELECT mail_id FROM attachments
                              WHERE is_inline = 0
                                AND LOWER(COALESCE(mime_type, '')) LIKE 'image/%')",
                [],
            ).unwrap_or(0);
            if cleared > 0 {
                log::info!("DB v41: cleared {} bodies whose inline images need reclassifying", cleared);
            }
        }

        // v42: parts the sender left nameless all fell back to the same name on
        // the Gmail and Graph paths, so they were written to one file and
        // overwrote each other — every cid: in the body then resolved to whichever
        // was stored last. The tell is one stored image whose path the body uses
        // for more than one reference; clear those bodies so they fetch again with
        // the parts kept apart.
        if prev_version < 42 {
            let cleared: usize = conn.execute(
                "UPDATE mails SET body_html = '', body_text = ''
                 WHERE (body_html != '' OR body_text != '')
                   AND id IN (
                     SELECT a.mail_id FROM attachments a
                     JOIN mails m ON m.id = a.mail_id
                     WHERE a.is_inline = 1
                       AND a.filename = 'attachment'
                       AND COALESCE(a.local_path, '') != ''
                       AND length(m.body_html)
                           - length(replace(m.body_html, replace(a.local_path, char(92), '/'), ''))
                           > length(a.local_path)
                   )",
                [],
            ).unwrap_or(0);
            if cleared > 0 {
                log::info!("DB v42: cleared {} bodies whose inline images shared one file", cleared);
            }
        }

        // v27 one-time recovery: clear all Outlook delta_links and Gmail history_ids
        // to force a full re-sync. Recovers mails lost by a buggy v26 migration.
        {
            if prev_version < 27 {
                let cleared_delta: usize = conn.execute(
                    "UPDATE folders SET delta_link = '' WHERE account_id IN \
                     (SELECT id FROM accounts WHERE provider = 'microsoft' AND auth_type = 'oauth')",
                    [],
                ).unwrap_or(0);
                let cleared_gmail: usize = conn.execute(
                    "UPDATE accounts SET gmail_history_id = '' WHERE provider = 'google' AND auth_type = 'oauth'",
                    [],
                ).unwrap_or(0);
                if cleared_delta > 0 || cleared_gmail > 0 {
                    log::info!("DB v27 recovery: cleared {} Outlook delta_links and {} Gmail history_ids — full re-sync will run",
                        cleared_delta, cleared_gmail);
                }
            }
        }

        // v28 one-time fix: scheduled drafts had attachments_json stored in in_reply_to column.
        // Move JSON data from in_reply_to → attachments_json where it looks like JSON.
        {
            if prev_version < 28 {
                let fixed: usize = conn.execute(
                    "UPDATE drafts SET attachments_json = in_reply_to, in_reply_to = '' \
                     WHERE in_reply_to LIKE '[%' AND scheduled_at IS NOT NULL AND scheduled_at != ''",
                    [],
                ).unwrap_or(0);
                if fixed > 0 {
                    log::info!("DB v28 fix: moved attachments from in_reply_to to attachments_json for {} scheduled drafts", fixed);
                }
            }
        }

        // v29 one-time fix: clear Outlook delta_links that were acquired with $select=id.
        // These delta_links cause incremental sync to return messages with only the id field,
        // resulting in empty subject/from/to. Clearing forces re-acquisition with full field list.
        {
            if prev_version < 29 {
                let cleared: usize = conn.execute(
                    "UPDATE folders SET delta_link = '' WHERE delta_link LIKE '%$select=id%' OR delta_link LIKE '%select=id&%'",
                    [],
                ).unwrap_or(0);
                if cleared > 0 {
                    log::info!("DB v29 fix: cleared {} Outlook delta_links with $select=id — will re-acquire with full fields", cleared);
                }
            }
        }

        // v31 fix: re-run the v29 delta_link cleanup for databases that were already at v29+.
        // The v29 fix only ran for prev_version < 29, so databases upgraded past v29 before
        // the fix shipped still have corrupted delta_links with $select=id.
        // Note: delta_links are opaque tokens — we can only match the known broken pattern,
        // NOT check for the presence of field names (they may be encoded in the token).
        {
            if prev_version < 31 {
                let cleared: usize = conn.execute(
                    "UPDATE folders SET delta_link = '' WHERE delta_link LIKE '%$select=id%' OR delta_link LIKE '%select=id&%'",
                    [],
                ).unwrap_or(0);
                if cleared > 0 {
                    log::info!("DB v31 fix: cleared {} corrupted Outlook delta_links with $select=id", cleared);
                }
            }
        }

        // Expensive cleanup: only run when schema version has changed (i.e., on upgrade).
        // On normal startup (prev_version == SCHEMA_VERSION) these are skipped entirely.
        if prev_version < SCHEMA_VERSION {
            // POP3 accounts are exempt from both deletes: the local mail is the only copy.
            // Clean up duplicate API mails (Gmail/Outlook where uid IS NULL).
            // UNIQUE(account_id, folder_id, uid) does NOT prevent NULL uid duplicates.
            // Keep the earliest inserted row per (account_id, folder_id, message_id).
            // Safety: only target mails that actually have a message_id (never group NULLs).
            let api_dupes: usize = conn.execute(
                "DELETE FROM mails WHERE uid IS NULL AND message_id IS NOT NULL AND message_id != '' AND rowid NOT IN (
                    SELECT MIN(rowid) FROM mails WHERE uid IS NULL AND message_id IS NOT NULL AND message_id != ''
                    GROUP BY account_id, folder_id, message_id
                ) AND account_id NOT IN (SELECT id FROM accounts WHERE incoming_protocol = 'pop3')",
                [],
            ).unwrap_or(0);
            // Also clean duplicates where message_id matches across same folder (catches uid != NULL edge cases too)
            // COALESCE(message_id, id) ensures mails without message_id keep their unique primary key as group key.
            let general_dupes: usize = conn.execute(
                "DELETE FROM mails WHERE rowid NOT IN (
                    SELECT MIN(rowid) FROM mails
                    GROUP BY account_id, folder_id, COALESCE(NULLIF(message_id, ''), id)
                ) AND account_id NOT IN (SELECT id FROM accounts WHERE incoming_protocol = 'pop3')",
                [],
            ).unwrap_or(0);
            if api_dupes > 0 || general_dupes > 0 {
                log::info!("DB cleanup: removed {} API duplicates + {} general duplicates", api_dupes, general_dupes);
            }
            // FTS orphan cleanup / backfill removed in v38: mails_fts is
            // external content kept in sync by triggers — it cannot drift.
        }
        // Ensure the API dedup index exists (recreate if it failed before due to duplicates).
        // Mails without a Message-ID are excluded: SQLite treats empty strings as equal, so
        // two Message-ID-less mails (drafts) in one folder would collide once uid is NULL.
        // Rebuild only on upgrades — DROP forced a full index rebuild every start.
        if prev_version < SCHEMA_VERSION {
            let _ = conn.execute_batch("DROP INDEX IF EXISTS idx_mails_gmail_dedup;");
        }
        let _ = conn.execute_batch(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_mails_gmail_dedup ON mails(account_id, folder_id, message_id) \
             WHERE uid IS NULL AND message_id IS NOT NULL AND message_id != '';"
        );
        // Ensure IMAP UID dedup index exists — the table-level UNIQUE(account_id, folder_id, uid)
        // is not applied to databases created before it was added (CREATE TABLE IF NOT EXISTS
        // does not alter existing tables). This explicit index enforces uniqueness retroactively.
        if prev_version < SCHEMA_VERSION {
            let _ = conn.execute_batch("DROP INDEX IF EXISTS idx_mails_imap_uid_dedup;");
        }
        let _ = conn.execute_batch(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_mails_imap_uid_dedup ON mails(account_id, folder_id, uid) WHERE uid IS NOT NULL;"
        );

        // Fix attachments incorrectly marked as inline — many email clients
        // set Content-Disposition: inline for PDFs and other file attachments.
        // Only images with a Content-ID are genuinely inline (embedded in HTML).
        // Signature parts are non-image AND inline by design (v36) — exclude them.
        if prev_version < SCHEMA_VERSION {
            let fixed_inline = conn.execute(
                "UPDATE attachments SET is_inline = 0
                 WHERE is_inline = 1
                   AND (mime_type IS NULL OR mime_type NOT LIKE 'image/%')
                   AND LOWER(COALESCE(filename,'')) NOT LIKE '%.p7s'
                   AND LOWER(COALESCE(filename,'')) NOT LIKE '%.p7m'
                   AND LOWER(COALESCE(mime_type,'')) NOT LIKE '%pkcs7%'
                   AND LOWER(COALESCE(mime_type,'')) NOT LIKE '%pgp-signature%'",
                [],
            ).unwrap_or(0);
            if fixed_inline > 0 {
                log::info!("DB cleanup: fixed {} non-image attachments incorrectly marked as inline", fixed_inline);
            }
        }

        let _ = conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS tasks (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                description_html TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL DEFAULT 'open' CHECK (status IN ('open','in_progress','done')),
                priority TEXT NOT NULL DEFAULT 'normal' CHECK (priority IN ('low','normal','high')),
                due_at TEXT,
                sort_order REAL NOT NULL DEFAULT 0,
                reminder_sent INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL DEFAULT (datetime('now')),
                updated_at TEXT NOT NULL DEFAULT (datetime('now')),
                completed_at TEXT
            );
            CREATE TABLE IF NOT EXISTS task_checklist (
                id TEXT PRIMARY KEY, task_id TEXT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
                text TEXT NOT NULL, done INTEGER NOT NULL DEFAULT 0, sort_order REAL NOT NULL DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS task_mail_links (
                task_id TEXT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
                mail_id TEXT NOT NULL,
                account_id TEXT NOT NULL,
                subject TEXT NOT NULL DEFAULT '', from_name TEXT NOT NULL DEFAULT '', from_email TEXT NOT NULL DEFAULT '',
                mail_date TEXT, created_at TEXT NOT NULL DEFAULT (datetime('now')),
                PRIMARY KEY (task_id, mail_id)
            );
            CREATE TABLE IF NOT EXISTS task_attachments (
                id TEXT PRIMARY KEY, task_id TEXT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
                filename TEXT NOT NULL, mime_type TEXT NOT NULL DEFAULT 'application/octet-stream',
                size_bytes INTEGER NOT NULL DEFAULT 0, local_path TEXT NOT NULL,
                created_at TEXT NOT NULL DEFAULT (datetime('now'))
            );
            CREATE INDEX IF NOT EXISTS idx_tasks_status_order ON tasks(status, sort_order);
            CREATE INDEX IF NOT EXISTS idx_task_links_mail ON task_mail_links(mail_id);"
        );

        if let Err(e) = conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS calendars (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                color TEXT NOT NULL,
                is_default INTEGER NOT NULL DEFAULT 0,
                visible INTEGER NOT NULL DEFAULT 1,
                sort_order REAL NOT NULL DEFAULT 0,
                source TEXT NOT NULL DEFAULT 'local',
                account_id TEXT,
                remote_id TEXT,
                sync_token TEXT,
                created_at TEXT NOT NULL DEFAULT (datetime('now')),
                updated_at TEXT NOT NULL DEFAULT (datetime('now'))
            );
            CREATE TABLE IF NOT EXISTS events (
                id TEXT PRIMARY KEY,
                calendar_id TEXT NOT NULL REFERENCES calendars(id) ON DELETE CASCADE,
                uid TEXT NOT NULL,
                recurrence_id TEXT,
                title TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                location TEXT NOT NULL DEFAULT '',
                all_day INTEGER NOT NULL DEFAULT 0,
                dtstart TEXT NOT NULL,
                dtend TEXT NOT NULL,
                tzid TEXT,
                start_utc TEXT NOT NULL,
                range_end_utc TEXT,
                rrule TEXT,
                exdates TEXT NOT NULL DEFAULT '[]',
                rdates TEXT NOT NULL DEFAULT '[]',
                status TEXT NOT NULL DEFAULT 'confirmed' CHECK (status IN ('confirmed','tentative','cancelled')),
                transparency TEXT NOT NULL DEFAULT 'opaque' CHECK (transparency IN ('opaque','transparent')),
                sequence INTEGER NOT NULL DEFAULT 0,
                organizer_email TEXT,
                organizer_name TEXT,
                is_organizer INTEGER NOT NULL DEFAULT 0,
                my_partstat TEXT,
                account_id TEXT,
                ical_raw TEXT,
                etag TEXT,
                remote_href TEXT,
                created_at TEXT NOT NULL DEFAULT (datetime('now')),
                updated_at TEXT NOT NULL DEFAULT (datetime('now'))
            );
            CREATE UNIQUE INDEX IF NOT EXISTS idx_events_uid ON events(calendar_id, uid, IFNULL(recurrence_id, ''));
            CREATE INDEX IF NOT EXISTS idx_events_range ON events(start_utc, range_end_utc);
            CREATE TABLE IF NOT EXISTS event_alarms (
                id TEXT PRIMARY KEY,
                event_id TEXT NOT NULL REFERENCES events(id) ON DELETE CASCADE,
                minutes_before INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_event_alarms_event ON event_alarms(event_id);
            CREATE TABLE IF NOT EXISTS event_attendees (
                event_id TEXT NOT NULL REFERENCES events(id) ON DELETE CASCADE,
                email TEXT NOT NULL,
                name TEXT NOT NULL DEFAULT '',
                role TEXT NOT NULL DEFAULT 'req-participant' CHECK (role IN ('req-participant','opt-participant','chair','non-participant')),
                partstat TEXT NOT NULL DEFAULT 'needs-action' CHECK (partstat IN ('needs-action','accepted','tentative','declined','delegated')),
                rsvp INTEGER NOT NULL DEFAULT 1,
                comment TEXT NOT NULL DEFAULT '',
                updated_at TEXT NOT NULL DEFAULT (datetime('now')),
                PRIMARY KEY (event_id, email)
            );
            CREATE TABLE IF NOT EXISTS event_reminders_sent (
                event_id TEXT NOT NULL,
                occurrence_start TEXT NOT NULL,
                minutes_before INTEGER NOT NULL,
                sent_at TEXT NOT NULL DEFAULT (datetime('now')),
                PRIMARY KEY (event_id, occurrence_start, minutes_before)
            );"
        ) {
            log::error!("calendar schema migration failed: {}", e);
        }

        // Subscriptions (schema 44); "duplicate column" on re-runs is expected.
        for sql in [
            "ALTER TABLE calendars ADD COLUMN refresh_minutes INTEGER",
            "ALTER TABLE calendars ADD COLUMN last_attempt_at TEXT",
            "ALTER TABLE calendars ADD COLUMN last_synced_at TEXT",
            "ALTER TABLE calendars ADD COLUMN last_error TEXT",
            "ALTER TABLE calendars ADD COLUMN content_hash TEXT",
            "ALTER TABLE calendars ADD COLUMN secret_link TEXT",
            "ALTER TABLE calendars ADD COLUMN reminders_muted INTEGER NOT NULL DEFAULT 0",
        ] {
            let _ = conn.execute_batch(sql);
        }

        // Invitations (schema 45); "duplicate column" on re-runs is expected.
        for sql in [
            "ALTER TABLE mails ADD COLUMN invite_method TEXT",
            "ALTER TABLE mails ADD COLUMN invite_ics TEXT",
            "ALTER TABLE mails ADD COLUMN invite_partstat TEXT",
            "CREATE INDEX IF NOT EXISTS idx_mails_invites ON mails(account_id) WHERE invite_method = 'REQUEST'",
        ] {
            let _ = conn.execute_batch(sql);
        }

        // Mail categories (schema 46); "duplicate column" on re-runs is expected.
        for sql in [
            "ALTER TABLE mails ADD COLUMN category TEXT",
            "ALTER TABLE mails ADD COLUMN category_source TEXT",
            "ALTER TABLE mails ADD COLUMN category_confidence REAL",
            "ALTER TABLE mails ADD COLUMN category_reasons TEXT",
            "ALTER TABLE mails ADD COLUMN signal_headers TEXT",
            "CREATE TABLE IF NOT EXISTS sender_categories (
                email TEXT PRIMARY KEY,
                category TEXT NOT NULL,
                created_at TEXT NOT NULL DEFAULT (datetime('now'))
            )",
            "CREATE INDEX IF NOT EXISTS idx_mails_category ON mails(folder_id, category) WHERE category IS NOT NULL AND category != ''",
            "CREATE INDEX IF NOT EXISTS idx_mails_category_pending ON mails(folder_id) WHERE category IS NULL",
            "DROP TABLE IF EXISTS inbox_splits",
            "DROP INDEX IF EXISTS idx_mails_auto_labels",
            "DROP INDEX IF EXISTS idx_mails_unclassified",
        ] {
            let _ = conn.execute_batch(sql);
        }

        if let Err(e) = signatures::install(&conn) {
            log::error!("DB v48: signature list not installed: {}", e);
        }

        // Mail priority (schema 49); "duplicate column" on re-runs is expected.
        for sql in [
            "ALTER TABLE mails ADD COLUMN high_priority INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE drafts ADD COLUMN high_priority INTEGER NOT NULL DEFAULT 0",
        ] {
            let _ = conn.execute_batch(sql);
        }

        // Scam warnings (schema 51); "duplicate column" on re-runs is expected.
        for sql in [
            "ALTER TABLE mails ADD COLUMN scam_level TEXT",
            "ALTER TABLE mails ADD COLUMN scam_reasons TEXT",
            "CREATE TABLE IF NOT EXISTS scam_allowlist (email TEXT PRIMARY KEY, created_at TEXT NOT NULL DEFAULT (datetime('now')))",
            "CREATE INDEX IF NOT EXISTS idx_mails_scam_pending ON mails(folder_id) WHERE scam_level IS NULL",
        ] {
            let _ = conn.execute_batch(sql);
        }

        // Only bump version AFTER all migrations have run
        conn.pragma_update(None, "user_version", SCHEMA_VERSION)?;

        Ok(())
    }

}

#[cfg(test)]
mod tests {
    use crate::test_support::*;

    fn count_after_upgrade(protocol: &str, uids: [Option<i64>; 2]) -> i64 {
        let db = temp_db();
        let account = {
            let conn = db.lock_db();
            let account = seed_account(&conn, "anna.weber@studio-halde.example");
            conn.execute(
                "UPDATE accounts SET incoming_protocol = ?1 WHERE id = ?2",
                rusqlite::params![protocol, account],
            )
            .unwrap();
            let folder = seed_folder(&conn, &account, "inbox");
            conn.execute_batch("DROP INDEX idx_mails_gmail_dedup;").unwrap();
            for uid in uids {
                let id = seed_mail(&conn, &SeedMail { account_id: &account, folder_id: &folder, ..Default::default() });
                conn.execute(
                    "UPDATE mails SET uid = ?1, message_id = '<angebot@studio-halde.example>' WHERE id = ?2",
                    rusqlite::params![uid, id],
                )
                .unwrap();
            }
            conn.pragma_update(None, "user_version", 0).unwrap();
            account
        };
        db.run_migrations().unwrap();
        let conn = db.lock_db();
        conn.query_row("SELECT COUNT(*) FROM mails WHERE account_id = ?1", [&account], |row| row.get(0))
            .unwrap()
    }

    #[test]
    fn upgrade_keeps_pop3_mails_sharing_a_message_id() {
        assert_eq!(count_after_upgrade("pop3", [Some(1), Some(2)]), 2);
    }

    #[test]
    fn upgrade_keeps_pop3_mails_without_uid() {
        assert_eq!(count_after_upgrade("pop3", [None, None]), 2);
    }

    #[test]
    fn upgrade_still_deduplicates_imap_mails() {
        assert_eq!(count_after_upgrade("imap", [Some(1), Some(2)]), 1);
        assert_eq!(count_after_upgrade("imap", [None, None]), 1);
    }
}
