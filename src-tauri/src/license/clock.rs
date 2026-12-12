use super::vault::VaultBackend;
use super::CLOCK_TOLERANCE_SECS;
use std::sync::Mutex;
use std::time::{Duration, Instant};

const WRITE_INTERVAL: Duration = Duration::from_secs(300);

static LAST_WRITE: Mutex<Option<Instant>> = Mutex::new(None);

pub(crate) struct TrustedNow {
    pub now: i64,
    pub rolled_back: bool,
}

/// now = max(system_now, db_last_seen, vault_last_seen); rolled_back = system_now + TOL < max(last_seen)
pub(crate) fn trusted_now(system_now: i64, db_last_seen: i64, vault: Option<i64>) -> TrustedNow {
    let last_seen = db_last_seen.max(vault.unwrap_or(0));
    TrustedNow {
        now: system_now.max(last_seen),
        rolled_back: system_now + CLOCK_TOLERANCE_SECS < last_seen,
    }
}

/// Server time wins after a successful online check, even when it is smaller.
pub(crate) fn last_seen_after_online(server_time: i64, system_now: i64) -> i64 {
    if (system_now - server_time).abs() <= CLOCK_TOLERANCE_SECS {
        server_time.max(system_now)
    } else {
        server_time
    }
}

/// Writes max(old, value) to DB and vault; online=true writes the value directly.
pub(crate) fn record_last_seen(
    conn: &rusqlite::Connection,
    vault: &dyn VaultBackend,
    value: i64,
    online: bool,
) {
    if !online {
        let mut last = LAST_WRITE.lock().unwrap_or_else(|e| e.into_inner());
        if last.is_some_and(|t| t.elapsed() < WRITE_INTERVAL) {
            return;
        }
        *last = Some(Instant::now());
    }
    let sql = if online {
        "UPDATE license_cache SET last_seen = ?1 WHERE id = 1"
    } else {
        "UPDATE license_cache SET last_seen = MAX(last_seen, ?1) WHERE id = 1"
    };
    let _ = conn.execute(sql, [value]);
    let mut data = vault.load().unwrap_or_default();
    data.last_seen = if online { value } else { data.last_seen.max(value) };
    vault.save(&data);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::license::vault::{MemoryVault, VaultData};

    #[test]
    fn trusted_now_ignores_rolled_back_clock() {
        let t = trusted_now(1000, 5000, None);
        assert_eq!(t.now, 5000);
        assert!(t.rolled_back);
    }

    #[test]
    fn trusted_now_uses_vault_when_db_reset() {
        let t = trusted_now(1000, 0, Some(5000));
        assert_eq!(t.now, 5000);
        assert!(t.rolled_back);
    }

    #[test]
    fn vault_missing_falls_back_to_db_last_seen() {
        let t = trusted_now(1000, 5000, None);
        assert_eq!(t.now, 5000);
    }

    #[test]
    fn forward_clock_is_trusted() {
        let t = trusted_now(9000, 5000, None);
        assert_eq!(t.now, 9000);
        assert!(!t.rolled_back);
    }

    #[test]
    fn online_success_resets_last_seen_to_server_time() {
        assert_eq!(last_seen_after_online(1000, 400_000), 1000);
    }

    #[test]
    fn online_success_keeps_close_system_time() {
        assert_eq!(last_seen_after_online(1000, 1100), 1100);
    }

    #[test]
    fn online_record_writes_value_to_db_and_vault() {
        let conn = rusqlite::Connection::open_in_memory().unwrap();
        conn.execute_batch(
            "CREATE TABLE license_cache (id INTEGER PRIMARY KEY, last_seen INTEGER NOT NULL DEFAULT 0);
             INSERT INTO license_cache (id, last_seen) VALUES (1, 9000);",
        )
        .unwrap();
        let vault = MemoryVault(Mutex::new(Some(VaultData {
            last_seen: 9000,
            ..Default::default()
        })));
        record_last_seen(&conn, &vault, 1000, true);
        let db: i64 = conn
            .query_row("SELECT last_seen FROM license_cache WHERE id = 1", [], |r| r.get(0))
            .unwrap();
        assert_eq!(db, 1000);
        assert_eq!(vault.load().unwrap().last_seen, 1000);
    }
}
