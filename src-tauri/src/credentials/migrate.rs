//! Moves plaintext database copies of account secrets to sealed values (macOS and Linux).
#![cfg_attr(windows, allow(dead_code))]

use super::seal_key::{self, Key, LINK_COLUMN, PASSWORD_COLUMN};
use rusqlite::{params, Connection, OptionalExtension};

pub(crate) const DONE_SETTING: &str = "credentials.sealed_v1";

struct Target {
    column: &'static str,
    table: &'static str,
    field: &'static str,
}

const TARGETS: [Target; 2] = [
    Target {
        column: PASSWORD_COLUMN,
        table: "accounts",
        field: "stored_password",
    },
    Target {
        column: LINK_COLUMN,
        table: "calendars",
        field: "secret_link",
    },
];

#[derive(Debug, PartialEq)]
enum Step {
    Sealed,
    /// Changed or removed meanwhile; the newer value wins.
    Skipped,
    Abort,
}

#[derive(Debug, Default, PartialEq)]
pub(crate) struct Outcome {
    pub sealed: usize,
    pub skipped: usize,
    pub aborted: bool,
}

fn plaintext_rows(conn: &Connection, t: &Target) -> rusqlite::Result<Vec<(String, String)>> {
    let sql = format!(
        "SELECT id, {f} FROM {t} WHERE {f} IS NOT NULL AND {f} != ''",
        f = t.field,
        t = t.table
    );
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
    Ok(rows
        .filter_map(|r| r.ok())
        .filter(|(_, v)| !seal_key::is_sealed(v))
        .collect())
}

/// `None` when the database cannot be read — counts as "not done".
pub(crate) fn plaintext_count(conn: &Connection) -> Option<usize> {
    TARGETS
        .iter()
        .map(|t| plaintext_rows(conn, t).ok().map(|rows| rows.len()))
        .sum()
}

/// Plaintext is only replaced after the sealed value opened in memory, and the row
/// is read back afterwards; a value that does not open again is put back.
fn seal_row(conn: &Connection, key: &Key, t: &Target, id: &str, plain: &str) -> Step {
    let Some(sealed) = seal_key::seal_with(key, t.column, id, plain) else {
        return Step::Abort;
    };
    if seal_key::unseal_with(key, t.column, id, &sealed).as_deref() != Some(plain) {
        return Step::Abort;
    }
    let update = format!(
        "UPDATE {t} SET {f} = ?1 WHERE id = ?2 AND {f} = ?3",
        f = t.field,
        t = t.table
    );
    match conn.execute(&update, params![sealed, id, plain]) {
        Ok(1) => {}
        Ok(_) => return Step::Skipped,
        Err(_) => return Step::Abort,
    }
    let select = format!(
        "SELECT {f} FROM {t} WHERE id = ?1",
        f = t.field,
        t = t.table
    );
    let stored = conn
        .query_row(&select, params![id], |r| r.get::<_, Option<String>>(0))
        .optional();
    match stored {
        Ok(Some(Some(s)))
            if s == sealed
                && seal_key::unseal_with(key, t.column, id, &s).as_deref() == Some(plain) =>
        {
            Step::Sealed
        }
        Ok(Some(Some(s))) if s != sealed => Step::Skipped,
        Ok(None) | Ok(Some(None)) => Step::Skipped,
        _ => {
            let _ = conn.execute(&update, params![plain, id, sealed]);
            Step::Abort
        }
    }
}

/// Row by row, so an interrupted run leaves every row either plaintext or sealed
/// and the next start continues.
pub(crate) fn migrate_with(conn: &Connection, key: &Key) -> Outcome {
    let mut outcome = Outcome::default();
    for t in &TARGETS {
        let Ok(rows) = plaintext_rows(conn, t) else {
            outcome.aborted = true;
            return outcome;
        };
        for (id, plain) in rows {
            match seal_row(conn, key, t, &id, &plain) {
                Step::Sealed => outcome.sealed += 1,
                Step::Skipped => outcome.skipped += 1,
                Step::Abort => {
                    outcome.aborted = true;
                    return outcome;
                }
            }
        }
    }
    outcome
}

fn mark_done(conn: &Connection, done: bool) {
    let result = if done {
        conn.execute(
            "INSERT INTO app_settings (key, value) VALUES (?1, 'done')
             ON CONFLICT(key) DO UPDATE SET value = 'done'",
            params![DONE_SETTING],
        )
    } else {
        conn.execute(
            "DELETE FROM app_settings WHERE key = ?1",
            params![DONE_SETTING],
        )
    };
    if result.is_err() {
        log::warn!("[credentials] sealing state could not be recorded");
    }
}

/// `key` is only asked for when plaintext exists; `reads_back` must confirm it with a
/// fresh store lookup before any row changes.
pub(crate) fn run_with(
    conn: &Connection,
    key: impl FnOnce() -> Option<Key>,
    reads_back: impl FnOnce(&Key) -> bool,
) -> Option<Outcome> {
    match plaintext_count(conn) {
        Some(0) => {
            mark_done(conn, true);
            return None;
        }
        None => return None,
        Some(_) => mark_done(conn, false),
    }
    let key = key()?;
    if !reads_back(&key) {
        log::warn!("[credentials] sealing key did not read back, stored secrets left as they are");
        return None;
    }
    let outcome = migrate_with(conn, &key);
    log::info!(
        "[credentials] sealed {} stored secrets ({} changed meanwhile, aborted: {})",
        outcome.sealed,
        outcome.skipped,
        outcome.aborted
    );
    if plaintext_count(conn) == Some(0) {
        mark_done(conn, true);
    }
    Some(outcome)
}

/// Without a key this session (`session_key` keeps that answer until restart) nothing changes.
#[cfg(not(windows))]
pub(crate) fn run(conn: &Connection) {
    let _ = run_with(
        conn,
        || seal_key::session_key(conn),
        seal_key::reads_back_fresh,
    );
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_db() -> crate::db::Database {
        crate::db::Database::new(
            std::env::temp_dir().join(format!("prudii-test-{}", uuid::Uuid::new_v4())),
        )
        .unwrap()
    }

    fn secret() -> String {
        uuid::Uuid::new_v4().to_string()
    }

    fn key() -> Key {
        ring::rand::generate(&ring::rand::SystemRandom::new())
            .unwrap()
            .expose()
    }

    fn add_account(conn: &Connection, stored: &str) -> String {
        let id = secret();
        conn.execute(
            "INSERT INTO accounts (id, email, display_name, provider, imap_host, smtp_host, stored_password)
             VALUES (?1, ?3, 'Anna', 'imap', 'imap.studio-halde.example', 'smtp.studio-halde.example', ?2)",
            params![id, stored, format!("anna.{}@studio-halde.example", id)],
        )
        .unwrap();
        id
    }

    fn add_calendar(conn: &Connection, link: &str) -> String {
        let id = secret();
        conn.execute(
            "INSERT INTO calendars (id, name, color, source, secret_link) VALUES (?1, 'Feed', '#10b981', 'subscription', ?2)",
            params![id, link],
        )
        .unwrap();
        id
    }

    fn stored(conn: &Connection, t: &Target, id: &str) -> String {
        conn.query_row(
            &format!("SELECT {} FROM {} WHERE id = ?1", t.field, t.table),
            params![id],
            |r| r.get(0),
        )
        .unwrap()
    }

    fn done(conn: &Connection) -> bool {
        conn.query_row(
            "SELECT value FROM app_settings WHERE key = ?1",
            params![DONE_SETTING],
            |r| r.get::<_, String>(0),
        )
        .optional()
        .unwrap()
        .as_deref()
            == Some("done")
    }

    #[test]
    fn migration_seals_plaintext_rows_and_keeps_values() {
        let db = temp_db();
        let conn = db.lock_db();
        let (password, link) = (
            secret(),
            format!("https://calendar.example/{}.ics", secret()),
        );
        let account = add_account(&conn, &password);
        let calendar = add_calendar(&conn, &link);
        let empty = add_account(&conn, "");
        let key = key();

        let outcome = run_with(&conn, || Some(key), |k| *k == key).unwrap();
        assert_eq!(
            outcome,
            Outcome {
                sealed: 2,
                skipped: 0,
                aborted: false
            }
        );

        let sealed_password = stored(&conn, &TARGETS[0], &account);
        let sealed_link = stored(&conn, &TARGETS[1], &calendar);
        assert!(seal_key::is_sealed(&sealed_password) && !sealed_password.contains(&password));
        assert!(seal_key::is_sealed(&sealed_link) && !sealed_link.contains(&link));
        assert_eq!(
            seal_key::unseal_with(&key, PASSWORD_COLUMN, &account, &sealed_password),
            Some(password)
        );
        assert_eq!(
            seal_key::unseal_with(&key, LINK_COLUMN, &calendar, &sealed_link),
            Some(link)
        );
        assert_eq!(stored(&conn, &TARGETS[0], &empty), "");
        assert!(done(&conn));
    }

    #[test]
    fn migration_leaves_rows_alone_without_a_key() {
        let db = temp_db();
        let conn = db.lock_db();
        let password = secret();
        let account = add_account(&conn, &password);

        assert_eq!(run_with(&conn, || None, |_| true), None);
        assert_eq!(stored(&conn, &TARGETS[0], &account), password);
        assert!(!done(&conn));

        let key = key();
        assert_eq!(
            run_with(&conn, || Some(key), |_| false),
            None,
            "fresh lookup failed"
        );
        assert_eq!(stored(&conn, &TARGETS[0], &account), password);
        assert!(!done(&conn));
    }

    #[test]
    fn migration_skips_a_row_changed_meanwhile() {
        let db = temp_db();
        let conn = db.lock_db();
        let old = secret();
        let account = add_account(&conn, &old);
        let newer = format!("{}x", old);
        conn.execute(
            "UPDATE accounts SET stored_password = ?1 WHERE id = ?2",
            params![newer, account],
        )
        .unwrap();

        assert_eq!(
            seal_row(&conn, &key(), &TARGETS[0], &account, &old),
            Step::Skipped
        );
        assert_eq!(stored(&conn, &TARGETS[0], &account), newer);
        assert_eq!(
            seal_row(&conn, &key(), &TARGETS[0], &secret(), &old),
            Step::Skipped
        );
    }

    #[test]
    fn migration_is_idempotent() {
        let db = temp_db();
        let conn = db.lock_db();
        let password = secret();
        let account = add_account(&conn, &password);
        let key = key();

        run_with(&conn, || Some(key), |_| true).unwrap();
        let first = stored(&conn, &TARGETS[0], &account);
        let mut asked = false;
        assert_eq!(
            run_with(
                &conn,
                || {
                    asked = true;
                    Some(key)
                },
                |_| true
            ),
            None
        );
        assert!(!asked, "no store lookup once everything is sealed");
        assert_eq!(stored(&conn, &TARGETS[0], &account), first);
        assert_eq!(migrate_with(&conn, &key), Outcome::default());
        assert!(done(&conn));
    }

    #[test]
    fn new_plaintext_clears_the_done_marker() {
        let db = temp_db();
        let conn = db.lock_db();
        assert_eq!(run_with(&conn, || None, |_| true), None);
        assert!(done(&conn));
        add_account(&conn, &secret());
        assert_eq!(run_with(&conn, || None, |_| true), None);
        assert!(!done(&conn));
    }
}
