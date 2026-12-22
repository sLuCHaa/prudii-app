//! Wipes what plaintext copies left in the database file: freed pages and WAL frames.
#![cfg_attr(windows, allow(dead_code))]

use super::migrate;
use rusqlite::{params, Connection, OptionalExtension};
use std::path::{Path, PathBuf};

pub(crate) const DONE_SETTING: &str = "credentials.vacuum_v1";

fn is_done(conn: &Connection, key: &str) -> bool {
    conn.query_row(
        "SELECT value FROM app_settings WHERE key = ?1",
        params![key],
        |r| r.get::<_, String>(0),
    )
    .optional()
    .ok()
    .flatten()
    .as_deref()
        == Some("done")
}

fn sidecar(db_path: &Path, suffix: &str) -> PathBuf {
    let mut name = db_path.as_os_str().to_os_string();
    name.push(suffix);
    PathBuf::from(name)
}

fn len(path: &Path) -> u64 {
    std::fs::metadata(path).map(|m| m.len()).unwrap_or(0)
}

/// `true` when the WAL was fully folded back and emptied.
fn truncate_wal(conn: &Connection) -> bool {
    conn.query_row("PRAGMA wal_checkpoint(TRUNCATE)", [], |r| {
        r.get::<_, i64>(0)
    })
    .is_ok_and(|busy| busy == 0)
}

/// Free bytes on the volume holding `path`; `None` when unknown.
#[cfg(unix)]
pub(crate) fn free_space(path: &Path) -> Option<u64> {
    use std::os::unix::ffi::OsStrExt;
    let dir = path.parent()?;
    let c_path = std::ffi::CString::new(dir.as_os_str().as_bytes()).ok()?;
    let mut stat: libc::statvfs = unsafe { std::mem::zeroed() };
    if unsafe { libc::statvfs(c_path.as_ptr(), &mut stat) } != 0 {
        return None;
    }
    (stat.f_bavail as u64).checked_mul(stat.f_frsize as u64)
}

#[cfg(not(unix))]
pub(crate) fn free_space(_path: &Path) -> Option<u64> {
    None
}

/// Once, after every stored secret is sealed: checkpoint, VACUUM, checkpoint. VACUUM
/// writes a full copy first and swaps it in at the end, so an abort or a full disk
/// leaves the original untouched; without room for that copy it waits for the next start.
pub(crate) fn compact_if_due(
    conn: &Connection,
    db_path: &Path,
    free_space: impl Fn(&Path) -> Option<u64>,
) -> bool {
    if !is_done(conn, migrate::DONE_SETTING) || is_done(conn, DONE_SETTING) {
        return false;
    }
    let needed = len(db_path).saturating_add(len(&sidecar(db_path, "-wal")));
    if !free_space(db_path).is_some_and(|free| free >= needed) {
        log::info!("[credentials] database compaction postponed, not enough free space known");
        return false;
    }
    truncate_wal(conn);
    if conn.execute_batch("VACUUM").is_err() {
        log::warn!("[credentials] database compaction did not finish, will retry on next start");
        return false;
    }
    let mut emptied = truncate_wal(conn);
    for _ in 0..5 {
        if emptied {
            break;
        }
        std::thread::sleep(std::time::Duration::from_secs(1));
        emptied = truncate_wal(conn);
    }
    if !emptied {
        log::warn!("[credentials] write-ahead log could not be emptied after compaction");
    }
    if conn
        .execute(
            "INSERT INTO app_settings (key, value) VALUES (?1, 'done')
             ON CONFLICT(key) DO UPDATE SET value = 'done'",
            params![DONE_SETTING],
        )
        .is_err()
    {
        log::warn!("[credentials] compaction state could not be recorded");
    }
    true
}

/// Owner-only access to the database and its sidecar files.
#[cfg(unix)]
pub(crate) fn restrict_files(db_path: &Path) {
    use std::os::unix::fs::PermissionsExt;
    for suffix in ["", "-wal", "-shm"] {
        let path = sidecar(db_path, suffix);
        if path.exists()
            && std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600)).is_err()
        {
            log::warn!("[credentials] database file permissions could not be tightened");
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::credentials::seal_key::Key;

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

    fn files_contain(db_path: &Path, needle: &str) -> bool {
        ["", "-wal"].iter().any(|s| {
            std::fs::read(sidecar(db_path, s))
                .map(|bytes| bytes.windows(needle.len()).any(|w| w == needle.as_bytes()))
                .unwrap_or(false)
        })
    }

    #[test]
    fn secure_delete_is_on_for_every_connection() {
        let db = temp_db();
        let value =
            |c: &Connection| c.query_row("PRAGMA secure_delete", [], |r| r.get::<_, i64>(0));
        assert_eq!(value(&db.lock_db()).unwrap(), 2);
        assert_eq!(value(&db.read_db()).unwrap(), 2);
        let other = crate::credentials::open_at(&db.data_dir.join("prudii.db")).unwrap();
        assert_eq!(value(&other).unwrap(), 2);
    }

    #[test]
    fn plaintext_is_gone_from_the_file_after_migration() {
        let db = temp_db();
        let path = db.data_dir.join("prudii.db");
        let password = secret();
        let conn = db.lock_db();
        // Written before secure_delete mattered: switch it off to mimic an older database.
        conn.execute_batch("PRAGMA secure_delete=OFF").unwrap();
        let id = secret();
        conn.execute(
            "INSERT INTO accounts (id, email, display_name, provider, imap_host, smtp_host, stored_password)
             VALUES (?1, ?2, 'Anna', 'imap', 'imap.studio-halde.example', 'smtp.studio-halde.example', ?3)",
            params![id, format!("anna.{}@studio-halde.example", id), password],
        )
        .unwrap();
        truncate_wal(&conn);
        assert!(
            files_contain(&path, &password),
            "setup must leave the value on disk"
        );

        let key = key();
        migrate::run_with(&conn, || Some(key), |_| true).unwrap();
        assert!(compact_if_due(&conn, &path, |_| Some(u64::MAX)));
        assert!(is_done(&conn, DONE_SETTING));
        assert!(!files_contain(&path, &password));
    }

    #[test]
    fn compaction_waits_without_room_and_before_sealing_is_done() {
        let db = temp_db();
        let path = db.data_dir.join("prudii.db");
        let conn = db.lock_db();
        assert!(!compact_if_due(&conn, &path, |_| Some(u64::MAX)));
        let _ = migrate::run_with(&conn, || None, |_| true);
        assert!(!compact_if_due(&conn, &path, |_| Some(0)));
        assert!(!compact_if_due(&conn, &path, |_| None));
        assert!(!is_done(&conn, DONE_SETTING));
        assert!(compact_if_due(&conn, &path, |_| Some(u64::MAX)));
        assert!(!compact_if_due(&conn, &path, |_| Some(u64::MAX)));
    }

    #[cfg(unix)]
    #[test]
    fn db_files_are_private() {
        use std::os::unix::fs::PermissionsExt;
        let db = temp_db();
        let path = db.data_dir.join("prudii.db");
        db.lock_db()
            .execute_batch("CREATE TABLE IF NOT EXISTS probe (x); INSERT INTO probe VALUES (1);")
            .unwrap();
        restrict_files(&path);
        for suffix in ["", "-wal", "-shm"] {
            let p = sidecar(&path, suffix);
            if p.exists() {
                assert_eq!(
                    std::fs::metadata(&p).unwrap().permissions().mode() & 0o777,
                    0o600
                );
            }
        }
    }
}
