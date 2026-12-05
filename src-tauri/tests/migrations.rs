// Exercises the v38 schema work end-to-end against a real SQLite file:
// external-content FTS with trigger sync, the upgrade path from the old
// standalone FTS table, and the bracket-normalized thread-lookup columns.

use prudii_lib::db::Database;

fn temp_dir(name: &str) -> std::path::PathBuf {
    let dir = std::env::temp_dir().join(format!("prudii-test-{}-{}", name, std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

fn insert_mail(conn: &rusqlite::Connection, id: &str, subject: &str, body: &str, message_id: &str) {
    // Tests exercise FTS/contacts plumbing, not account/folder integrity.
    conn.execute_batch("PRAGMA foreign_keys=OFF;").unwrap();
    conn.execute(
        "INSERT INTO mails (id, account_id, folder_id, message_id, uid, subject, from_name, from_email, to_json, cc_json, bcc_json, date, snippet, body_text, body_html, is_read, is_starred, is_flagged, is_replied, is_forwarded, has_attachments, size_bytes)
         VALUES (?1, 'acc1', 'f1', ?4, NULL, ?2, 'Alice', 'alice@example.com', '[]', '[]', '[]', '2026-01-01T00:00:00Z', '', ?3, '', 0, 0, 0, 0, 0, 0, 0)",
        rusqlite::params![id, subject, body, message_id],
    )
    .unwrap();
}

fn fts_hits(conn: &rusqlite::Connection, query: &str) -> Vec<String> {
    let mut stmt = conn
        .prepare("SELECT m.id FROM mails_fts JOIN mails m ON m.rowid = mails_fts.rowid WHERE mails_fts MATCH ?1")
        .unwrap();
    stmt.query_map([query], |r| r.get::<_, String>(0))
        .unwrap()
        .filter_map(|r| r.ok())
        .collect()
}

#[test]
fn fresh_db_fts_triggers_keep_index_in_sync() {
    let dir = temp_dir("fresh");
    let db = Database::new(dir.clone()).unwrap();
    let conn = db.lock_db();

    insert_mail(&conn, "m1", "Quarterly report", "", "<msg-1@example.com>");
    assert_eq!(fts_hits(&conn, "quarterly"), vec!["m1".to_string()], "insert trigger indexes subject");

    conn.execute("UPDATE mails SET body_text = 'zanzibar contents' WHERE id = 'm1'", [])
        .unwrap();
    assert_eq!(fts_hits(&conn, "zanzibar"), vec!["m1".to_string()], "update trigger indexes body");

    // Updating a non-indexed column must not desync the index
    conn.execute("UPDATE mails SET is_read = 1 WHERE id = 'm1'", []).unwrap();
    assert_eq!(fts_hits(&conn, "zanzibar"), vec!["m1".to_string()]);

    conn.execute("DELETE FROM mails WHERE id = 'm1'", []).unwrap();
    assert!(fts_hits(&conn, "zanzibar").is_empty(), "delete trigger removes the row");

    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn upgrade_from_standalone_fts_rebuilds_index() {
    let dir = temp_dir("upgrade");

    // Start from a current database, then forge the pre-v38 world: standalone
    // FTS table, no triggers, user_version 37, one mail indexed the old way.
    {
        let db = Database::new(dir.clone()).unwrap();
        let conn = db.lock_db();
        conn.execute_batch(
            "DROP TRIGGER IF EXISTS mails_fts_ai;
             DROP TRIGGER IF EXISTS mails_fts_ad;
             DROP TRIGGER IF EXISTS mails_fts_au;
             DROP TABLE IF EXISTS mails_fts;
             CREATE VIRTUAL TABLE mails_fts USING fts5(
                mail_id UNINDEXED, subject, from_email, from_name, body_text,
                tokenize='unicode61'
             );",
        )
        .unwrap();
        insert_mail(&conn, "m1", "Old world mail", "legacy body", "<old-1@example.com>");
        conn.execute(
            "INSERT INTO mails_fts (mail_id, subject, from_email, from_name, body_text) VALUES ('m1', 'Old world mail', 'alice@example.com', 'Alice', 'legacy body')",
            [],
        )
        .unwrap();
        conn.pragma_update(None, "user_version", 37u32).unwrap();
    }

    // Reopen: run_migrations must swap the table and rebuild from content.
    let db = Database::new(dir.clone()).unwrap();
    let conn = db.lock_db();

    assert_eq!(fts_hits(&conn, "legacy"), vec!["m1".to_string()], "rebuild indexed existing mail");

    // Triggers must be back and functional after the swap
    insert_mail(&conn, "m2", "Post upgrade mail", "fresh body", "new-2@example.com");
    assert_eq!(fts_hits(&conn, "fresh"), vec!["m2".to_string()]);

    // Bracket-normalized generated columns serve thread lookup for both formats
    let norm: String = conn
        .query_row("SELECT message_id_norm FROM mails WHERE id = 'm1'", [], |r| r.get(0))
        .unwrap();
    assert_eq!(norm, "old-1@example.com");
    let found: i64 = conn
        .query_row(
            "SELECT COUNT(*) FROM mails WHERE account_id = 'acc1' AND message_id_norm IN ('old-1@example.com', 'new-2@example.com')",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(found, 2);

    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn cid_referenced_image_is_inline_even_when_declared_attachment() {
    // Outlook-style signature image: declared Content-Disposition: attachment
    // with a filename, but referenced via cid: in the HTML — it renders inside
    // the body and must not show up as a real attachment.
    let dir = temp_dir("cid-inline");
    let db = Database::new(dir.clone()).unwrap();
    {
        let conn = db.lock_db();
        insert_mail(&conn, "m1", "Signed mail", "", "<sig@example.com>");
    }

    let raw = concat!(
        "From: a@x.de\r\n",
        "To: b@x.de\r\n",
        "Subject: Signed mail\r\n",
        "MIME-Version: 1.0\r\n",
        "Content-Type: multipart/related; boundary=\"BOUND\"\r\n",
        "\r\n",
        "--BOUND\r\n",
        "Content-Type: text/html; charset=utf-8\r\n",
        "\r\n",
        "<p>Hello</p><img src=\"cid:logo123\">\r\n",
        "--BOUND\r\n",
        "Content-Type: image/png; name=\"image001.png\"\r\n",
        "Content-Disposition: attachment; filename=\"image001.png\"\r\n",
        "Content-ID: <logo123>\r\n",
        "Content-Transfer-Encoding: base64\r\n",
        "\r\n",
        "iVBORw0KGgoAAAANSUhEUg==\r\n",
        "--BOUND--\r\n",
    );

    tauri::async_runtime::block_on(prudii_lib::imap::store_body_and_attachments(
        &db, "m1", raw.as_bytes(),
    ))
    .unwrap();

    let conn = db.lock_db();
    let (is_inline, has_attachments): (i64, i64) = conn
        .query_row(
            "SELECT a.is_inline, m.has_attachments FROM attachments a JOIN mails m ON m.id = a.mail_id WHERE a.mail_id = 'm1'",
            [],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .unwrap();
    assert_eq!(is_inline, 1, "cid-referenced image is inline despite attachment disposition");
    assert_eq!(has_attachments, 0, "mail must not advertise attachments for embedded images");

    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn contacts_fold_populates_from_mails() {
    let dir = temp_dir("contacts");
    let db = Database::new(dir.clone()).unwrap();
    let conn = db.lock_db();

    insert_mail(&conn, "m1", "Hello", "", "<c-1@example.com>");
    conn.execute(
        "UPDATE mails SET to_json = '[{\"name\":\"Bob\",\"email\":\"Bob@Example.com\"}]' WHERE id = 'm1'",
        [],
    )
    .unwrap();

    prudii_lib::contacts::update_contacts_incremental(&conn);

    let (name, freq): (String, i64) = conn
        .query_row(
            "SELECT name, frequency FROM contacts WHERE account_id = 'acc1' AND email = 'bob@example.com'",
            [],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .unwrap();
    assert_eq!(name, "Bob");
    assert_eq!(freq, 1);

    // Second run without new rows is a no-op (high-water mark)
    prudii_lib::contacts::update_contacts_incremental(&conn);
    let freq2: i64 = conn
        .query_row(
            "SELECT frequency FROM contacts WHERE account_id = 'acc1' AND email = 'alice@example.com'",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(freq2, 1);

    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn calendar_tables_exist_with_unique_slots_and_cascade() {
    let dir = temp_dir("calendar");
    let db = Database::new(dir.clone()).unwrap();
    let conn = db.lock_db();

    let version: u32 = conn.pragma_query_value(None, "user_version", |r| r.get(0)).unwrap();
    assert_eq!(version, 51);

    conn.execute("INSERT INTO calendars (id, name, color) VALUES ('c1', 'Cal', '#3b82f6')", []).unwrap();
    let insert = |id: &str, rid: Option<&str>| {
        conn.execute(
            "INSERT INTO events (id, calendar_id, uid, recurrence_id, dtstart, dtend, start_utc)
             VALUES (?1, 'c1', 'u1', ?2, '2026-10-15T09:00:00', '2026-10-15T10:00:00', '2026-10-15T07:00:00Z')",
            rusqlite::params![id, rid],
        )
    };
    insert("e1", None).unwrap();
    assert!(insert("e2", None).is_err(), "a second master with the same uid must be rejected");
    insert("e3", Some("2026-10-22T09:00:00")).unwrap();
    assert!(insert("e4", Some("2026-10-22T09:00:00")).is_err(), "one override per slot");

    conn.execute("INSERT INTO event_alarms (id, event_id, minutes_before) VALUES ('a1', 'e1', 15)", []).unwrap();
    conn.execute("DELETE FROM calendars WHERE id = 'c1'", []).unwrap();
    let events: i64 = conn.query_row("SELECT COUNT(*) FROM events", [], |r| r.get(0)).unwrap();
    let alarms: i64 = conn.query_row("SELECT COUNT(*) FROM event_alarms", [], |r| r.get(0)).unwrap();
    assert_eq!((events, alarms), (0, 0), "events and alarms cascade with their calendar");

    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn subscription_columns_are_added_to_existing_calendars() {
    let dir = temp_dir("calendar-subscriptions");
    {
        let db = Database::new(dir.clone()).unwrap();
        let conn = db.lock_db();
        for col in ["refresh_minutes", "last_attempt_at", "last_synced_at", "last_error", "content_hash", "secret_link", "reminders_muted"] {
            conn.execute_batch(&format!("ALTER TABLE calendars DROP COLUMN {}", col)).unwrap();
        }
        conn.pragma_update(None, "user_version", 43).unwrap();
        conn.execute("INSERT INTO calendars (id, name, color) VALUES ('c1', 'Cal', '#3b82f6')", []).unwrap();
    }
    let db = Database::new(dir.clone()).unwrap();
    let conn = db.lock_db();
    let version: u32 = conn.pragma_query_value(None, "user_version", |r| r.get(0)).unwrap();
    assert_eq!(version, 51);
    let (muted, refresh): (i64, Option<i64>) =
        conn.query_row("SELECT reminders_muted, refresh_minutes FROM calendars WHERE id = 'c1'", [], |r| Ok((r.get(0)?, r.get(1)?))).unwrap();
    assert_eq!((muted, refresh), (0, None));
    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn priority_columns_are_added_to_existing_mails_and_drafts() {
    let dir = temp_dir("priority-columns");
    {
        let db = Database::new(dir.clone()).unwrap();
        let conn = db.lock_db();
        conn.execute_batch("ALTER TABLE mails DROP COLUMN high_priority").unwrap();
        conn.execute_batch("ALTER TABLE drafts DROP COLUMN high_priority").unwrap();
        conn.pragma_update(None, "user_version", 48).unwrap();
    }
    let db = Database::new(dir.clone()).unwrap();
    let conn = db.lock_db();
    let version: u32 = conn.pragma_query_value(None, "user_version", |r| r.get(0)).unwrap();
    assert_eq!(version, 51);
    for table in ["mails", "drafts"] {
        let has: bool = conn
            .query_row(&format!("SELECT COUNT(*) FROM pragma_table_info('{table}') WHERE name = 'high_priority'"), [], |r| r.get::<_, i64>(0))
            .map(|n| n == 1)
            .unwrap();
        assert!(has, "{table}.high_priority missing");
    }
    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn invite_columns_are_added_to_existing_mails() {
    let dir = temp_dir("invite-columns");
    {
        let db = Database::new(dir.clone()).unwrap();
        let conn = db.lock_db();
        conn.execute_batch("DROP INDEX IF EXISTS idx_mails_invites").unwrap();
        for col in ["invite_method", "invite_ics", "invite_partstat"] {
            conn.execute_batch(&format!("ALTER TABLE mails DROP COLUMN {}", col)).unwrap();
        }
        conn.pragma_update(None, "user_version", 44).unwrap();
    }
    let db = Database::new(dir.clone()).unwrap();
    let conn = db.lock_db();
    let version: u32 = conn.pragma_query_value(None, "user_version", |r| r.get(0)).unwrap();
    assert_eq!(version, 51);
    let cols: Vec<String> = conn
        .prepare("SELECT name FROM pragma_table_info('mails')")
        .unwrap()
        .query_map([], |r| r.get(0))
        .unwrap()
        .map(Result::unwrap)
        .collect();
    for col in ["invite_method", "invite_ics", "invite_partstat"] {
        assert!(cols.iter().any(|c| c == col), "{col} missing");
    }
    let index: Vec<String> = conn
        .prepare("SELECT sql FROM sqlite_master WHERE type = 'index' AND name = 'idx_mails_invites'")
        .unwrap()
        .query_map([], |r| r.get(0))
        .unwrap()
        .map(Result::unwrap)
        .collect();
    assert!(index.iter().any(|sql| sql.contains("WHERE invite_method = 'REQUEST'")), "idx_mails_invites missing: {index:?}");
    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn upgrade_from_46_indexes_preview_text() {
    let dir = temp_dir("preview-upgrade");
    // Forge the v46 world: external-content FTS and triggers without the
    // preview column, and a Gmail-style mail with only a preview line.
    {
        let db = Database::new(dir.clone()).unwrap();
        let conn = db.lock_db();
        conn.execute_batch(
            "DROP TRIGGER IF EXISTS mails_fts_ai;
             DROP TRIGGER IF EXISTS mails_fts_ad;
             DROP TRIGGER IF EXISTS mails_fts_au;
             DROP TABLE IF EXISTS mails_fts;
             CREATE VIRTUAL TABLE mails_fts USING fts5(
                subject, from_email, from_name, body_text,
                content='mails', content_rowid='rowid', tokenize='unicode61'
             );
             CREATE TRIGGER mails_fts_ai AFTER INSERT ON mails BEGIN
                INSERT INTO mails_fts(rowid, subject, from_email, from_name, body_text)
                VALUES (new.rowid, new.subject, new.from_email, new.from_name, new.body_text);
             END;
             CREATE TRIGGER mails_fts_ad AFTER DELETE ON mails BEGIN
                INSERT INTO mails_fts(mails_fts, rowid, subject, from_email, from_name, body_text)
                VALUES ('delete', old.rowid, old.subject, old.from_email, old.from_name, old.body_text);
             END;
             CREATE TRIGGER mails_fts_au AFTER UPDATE OF subject, from_email, from_name, body_text ON mails BEGIN
                INSERT INTO mails_fts(mails_fts, rowid, subject, from_email, from_name, body_text)
                VALUES ('delete', old.rowid, old.subject, old.from_email, old.from_name, old.body_text);
                INSERT INTO mails_fts(rowid, subject, from_email, from_name, body_text)
                VALUES (new.rowid, new.subject, new.from_email, new.from_name, new.body_text);
             END;",
        )
        .unwrap();
        insert_mail(&conn, "m1", "Booking", "", "g-1");
        conn.execute("UPDATE mails SET snippet = 'kiwi festival tickets' WHERE id = 'm1'", []).unwrap();
        assert!(fts_hits(&conn, "kiwi").is_empty(), "old index does not know the preview");
        conn.pragma_update(None, "user_version", 46u32).unwrap();
    }

    let db = Database::new(dir.clone()).unwrap();
    let conn = db.lock_db();
    assert_eq!(fts_hits(&conn, "kiwi"), vec!["m1".to_string()], "upgrade rebuilds the index with the preview");

    conn.execute("UPDATE mails SET snippet = 'mango' WHERE id = 'm1'", []).unwrap();
    assert!(fts_hits(&conn, "kiwi").is_empty(), "triggers now keep the preview in sync");
    assert_eq!(fts_hits(&conn, "mango"), vec!["m1".to_string()]);

    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn upgrade_from_45_adds_category_schema() {
    let dir = temp_dir("category-upgrade");
    {
        let db = Database::new(dir.clone()).unwrap();
        let conn = db.lock_db();
        insert_mail(&conn, "m1", "Before categories", "", "<c-1@example.com>");
        conn.execute_batch(
            "DROP INDEX IF EXISTS idx_mails_category;
             DROP INDEX IF EXISTS idx_mails_category_pending;
             DROP TABLE IF EXISTS sender_categories;
             ALTER TABLE mails DROP COLUMN category;
             ALTER TABLE mails DROP COLUMN category_source;
             ALTER TABLE mails DROP COLUMN category_confidence;
             ALTER TABLE mails DROP COLUMN category_reasons;
             ALTER TABLE mails DROP COLUMN signal_headers;
             ALTER TABLE mails ADD COLUMN auto_labels TEXT;
             CREATE INDEX idx_mails_auto_labels ON mails(auto_labels);
             CREATE TABLE inbox_splits (id TEXT PRIMARY KEY, name TEXT);",
        )
        .unwrap();
        conn.pragma_update(None, "user_version", 45u32).unwrap();
    }

    let db = Database::new(dir.clone()).unwrap();
    let conn = db.lock_db();
    let names = |sql: &str| -> Vec<String> {
        conn.prepare(sql).unwrap().query_map([], |r| r.get::<_, String>(0)).unwrap().collect::<Result<_, _>>().unwrap()
    };

    let columns = names("SELECT name FROM pragma_table_info('mails')");
    for c in ["category", "category_source", "category_confidence", "category_reasons", "signal_headers"] {
        assert!(columns.contains(&c.to_string()), "{c}");
    }
    let objects = names("SELECT name FROM sqlite_master");
    for o in ["sender_categories", "idx_mails_category", "idx_mails_category_pending"] {
        assert!(objects.contains(&o.to_string()), "{o}");
    }
    for o in ["inbox_splits", "idx_mails_auto_labels"] {
        assert!(!objects.contains(&o.to_string()), "{o}");
    }
    let category: Option<String> = conn.query_row("SELECT category FROM mails WHERE id = 'm1'", [], |r| r.get(0)).unwrap();
    assert_eq!(category, None);

    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}

fn forge_47_with_signatures(dir: &std::path::Path) {
    let db = Database::new(dir.to_path_buf()).unwrap();
    let conn = db.lock_db();
    conn.execute_batch(
        "ALTER TABLE accounts DROP COLUMN signature_id;
         DROP TABLE signatures;
         INSERT INTO accounts (id, email, display_name, provider, imap_host, smtp_host, signature_html, signature_text) VALUES
           ('a1', 'anna@studio-halde.example', 'Anna Weber', 'custom', 'imap.studio-halde.example', 'smtp.studio-halde.example', '<div>Anna Weber</div>', 'Anna Weber'),
           ('a2', 'info@studio-halde.example', 'Studio Halde Info', 'custom', 'imap.studio-halde.example', 'smtp.studio-halde.example', '<div>Anna Weber</div>', 'Anna Weber'),
           ('a3', 'anna.weber@post.example', 'Privat', 'custom', 'imap.post.example', 'smtp.post.example', '', '');",
    )
    .unwrap();
    conn.pragma_update(None, "user_version", 47u32).unwrap();
}

#[test]
fn upgrade_from_47_moves_account_signatures_into_the_list() {
    let dir = temp_dir("signature-upgrade");
    forge_47_with_signatures(&dir);
    let db = Database::new(dir.clone()).unwrap();
    let conn = db.lock_db();
    let names: Vec<String> = conn
        .prepare("SELECT name FROM signatures ORDER BY name")
        .unwrap()
        .query_map([], |r| r.get(0))
        .unwrap()
        .map(Result::unwrap)
        .collect();
    assert_eq!(names, ["Anna Weber", "Studio Halde Info"], "equal signatures are not merged");
    let assigned: Vec<Option<String>> = conn
        .prepare("SELECT signature_id FROM accounts ORDER BY id")
        .unwrap()
        .query_map([], |r| r.get(0))
        .unwrap()
        .map(Result::unwrap)
        .collect();
    assert!(assigned[0].is_some() && assigned[1].is_some() && assigned[0] != assigned[1]);
    assert_eq!(assigned[2], None);
    let html: String = conn
        .query_row("SELECT s.html FROM signatures s JOIN accounts a ON a.signature_id = s.id WHERE a.id = 'a1'", [], |r| r.get(0))
        .unwrap();
    assert_eq!(html, "<div>Anna Weber</div>");
    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn a_downgrade_and_second_upgrade_leave_the_list_alone() {
    let dir = temp_dir("signature-reupgrade");
    forge_47_with_signatures(&dir);
    {
        let db = Database::new(dir.clone()).unwrap();
        let conn = db.lock_db();
        conn.execute_batch(
            "DELETE FROM signatures WHERE id = (SELECT signature_id FROM accounts WHERE id = 'a1');
             UPDATE accounts SET signature_id = NULL WHERE id = 'a1';",
        )
        .unwrap();
        conn.pragma_update(None, "user_version", 47u32).unwrap();
    }
    let db = Database::new(dir.clone()).unwrap();
    let conn = db.lock_db();
    let count: i64 = conn.query_row("SELECT COUNT(*) FROM signatures", [], |r| r.get(0)).unwrap();
    let a1: Option<String> = conn.query_row("SELECT signature_id FROM accounts WHERE id = 'a1'", [], |r| r.get(0)).unwrap();
    assert_eq!((count, a1), (1, None));
    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn migration_adds_pop3_columns_with_defaults() {
    let dir = temp_dir("pop3-columns");
    {
        let db = Database::new(dir.clone()).unwrap();
        let conn = db.lock_db();
        for column in ["incoming_protocol", "incoming_security", "pop3_delete_mode", "pop3_delete_after_days", "pop3_delete_with_local"] {
            conn.execute_batch(&format!("ALTER TABLE accounts DROP COLUMN {column}")).unwrap();
        }
        conn.execute_batch(
            "DROP TABLE pop3_uidls;
             INSERT INTO accounts (id, email, display_name, provider, imap_host, smtp_host) VALUES
               ('a1', 'anna@studio-halde.example', 'Anna Weber', 'custom', 'imap.studio-halde.example', 'smtp.studio-halde.example');",
        )
        .unwrap();
        conn.pragma_update(None, "user_version", 49u32).unwrap();
    }
    for _ in 0..2 {
        let db = Database::new(dir.clone()).unwrap();
        let conn = db.lock_db();
        let row: (String, String, String, i64, i64) = conn
            .query_row(
                "SELECT incoming_protocol, incoming_security, pop3_delete_mode, pop3_delete_after_days, pop3_delete_with_local FROM accounts WHERE id = 'a1'",
                [],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)),
            )
            .unwrap();
        assert_eq!(row, ("imap".to_string(), "ssl".to_string(), "after_days".to_string(), 14, 0));
        conn.execute("INSERT OR IGNORE INTO pop3_uidls (account_id, uidl) VALUES ('a1', 'u1')", []).unwrap();
        let state: String = conn.query_row("SELECT state FROM pop3_uidls WHERE uidl = 'u1'", [], |r| r.get(0)).unwrap();
        assert_eq!(state, "stored");
        let version: u32 = conn.pragma_query_value(None, "user_version", |r| r.get(0)).unwrap();
        assert_eq!(version, 51);
    }
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn migration_adds_pop3_uidl_server_column() {
    let dir = temp_dir("pop3-uidl-server");
    {
        let db = Database::new(dir.clone()).unwrap();
        let conn = db.lock_db();
        let _ = conn.execute_batch("ALTER TABLE pop3_uidls DROP COLUMN server");
        conn.execute_batch(
            "INSERT INTO accounts (id, email, display_name, provider, imap_host, smtp_host) VALUES
               ('a1', 'anna@studio-halde.example', 'Anna Weber', 'custom', 'pop.studio-halde.example', 'smtp.studio-halde.example');
             INSERT INTO pop3_uidls (account_id, uidl) VALUES ('a1', 'u1');",
        )
        .unwrap();
    }
    for _ in 0..2 {
        let db = Database::new(dir.clone()).unwrap();
        let conn = db.lock_db();
        let server: Option<String> = conn.query_row("SELECT server FROM pop3_uidls WHERE uidl = 'u1'", [], |r| r.get(0)).unwrap();
        assert_eq!(server, None);
    }
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn scam_columns_table_and_index_are_added_to_existing_mails() {
    let dir = temp_dir("scam-columns");
    {
        let db = Database::new(dir.clone()).unwrap();
        let conn = db.lock_db();
        conn.execute_batch("DROP INDEX idx_mails_scam_pending").unwrap();
        conn.execute_batch("DROP TABLE scam_allowlist").unwrap();
        for col in ["scam_level", "scam_reasons"] {
            conn.execute_batch(&format!("ALTER TABLE mails DROP COLUMN {}", col)).unwrap();
        }
        conn.pragma_update(None, "user_version", 50).unwrap();
    }
    let db = Database::new(dir.clone()).unwrap();
    let conn = db.lock_db();
    let version: u32 = conn.pragma_query_value(None, "user_version", |r| r.get(0)).unwrap();
    assert_eq!(version, 51);
    for col in ["scam_level", "scam_reasons"] {
        let has: i64 = conn
            .query_row("SELECT COUNT(*) FROM pragma_table_info('mails') WHERE name = ?1", [col], |r| r.get(0))
            .unwrap();
        assert_eq!(has, 1, "mails.{col} missing");
    }
    for (kind, name) in [("table", "scam_allowlist"), ("index", "idx_mails_scam_pending")] {
        let has: i64 = conn
            .query_row("SELECT COUNT(*) FROM sqlite_master WHERE type = ?1 AND name = ?2", [kind, name], |r| r.get(0))
            .unwrap();
        assert_eq!(has, 1, "{name} missing");
    }
    drop(conn);
    let _ = std::fs::remove_dir_all(&dir);
}
