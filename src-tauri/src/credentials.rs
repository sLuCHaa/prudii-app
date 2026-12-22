use anyhow::Result;
use rusqlite::Connection;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::Mutex;

mod migrate;
pub(crate) mod seal_key;
mod tidy;
use seal_key::{LINK_COLUMN, PASSWORD_COLUMN};

/// In-memory cache of secrets for the current app session (never written to disk).
static PASSWORD_CACHE: std::sync::LazyLock<Mutex<HashMap<String, String>>> =
    std::sync::LazyLock::new(|| Mutex::new(HashMap::new()));

/// Path to the SQLite database — set once during app startup.
static DB_PATH: std::sync::LazyLock<Mutex<Option<PathBuf>>> =
    std::sync::LazyLock::new(|| Mutex::new(None));

/// Initialize the credentials module with the DB path. Called once during app setup.
pub fn init(db_path: PathBuf) {
    let mut path = DB_PATH.lock().unwrap_or_else(|e| e.into_inner());
    *path = Some(db_path);
}

/// Seals plaintext copies left from earlier versions; meant for a background thread.
#[cfg(not(windows))]
pub fn seal_plaintext_copies() {
    #[cfg(unix)]
    if let Some(path) = DB_PATH.lock().unwrap_or_else(|e| e.into_inner()).clone() {
        tidy::restrict_files(&path);
    }
    if let Some(conn) = open_db() {
        migrate::run(&conn);
    }
}

/// One-time compaction once everything is sealed; `conn` is the app's own write connection
/// so writers queue behind it instead of failing on a busy database.
#[cfg(not(windows))]
pub fn compact_after_sealing(conn: &Connection, db_path: &std::path::Path) {
    tidy::compact_if_due(conn, db_path, tidy::free_space);
}

/// Key for secrets kept outside the account tables; same key and session cache.
#[cfg(not(windows))]
pub(crate) fn sealing_key() -> Option<seal_key::Key> {
    seal_key::cached_key(|| open_db().is_none_or(|conn| seal_key::has_sealed_values(&conn)))
}

/// How stored account secrets are protected: "dpapi", "sealed" or "unprotected".
pub fn storage_status() -> &'static str {
    #[cfg(windows)]
    return "dpapi";
    #[cfg(not(windows))]
    return if sealing_key().is_some() { "sealed" } else { "unprotected" };
}

/// Open a connection to the credentials DB with proper settings.
/// NOTE: This creates a second SQLite connection separate from the Database mutex.
/// Must use matching PRAGMAs to avoid SQLITE_BUSY conflicts.
fn open_db() -> Option<Connection> {
    let path_guard = DB_PATH.lock().unwrap_or_else(|e| e.into_inner());
    open_at(path_guard.as_ref()?)
}

fn open_at(db_path: &std::path::Path) -> Option<Connection> {
    let conn = Connection::open(db_path)
        .map_err(|e| log::error!("[credentials] Failed to open DB: {}", e))
        .ok()?;
    // Match main Database connection PRAGMAs
    let _ = conn.execute_batch("PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA secure_delete=FAST; PRAGMA busy_timeout=30000;");
    Some(conn)
}

#[cfg(windows)]
pub(crate) mod dpapi {
    use base64::Engine;
    use windows::Win32::Security::Cryptography::{
        CryptProtectData, CryptUnprotectData, CRYPT_INTEGER_BLOB,
    };
    use windows::Win32::Foundation::LocalFree;

    const PREFIX: &str = "dpapi:";

    pub fn is_encrypted(stored: &str) -> bool {
        stored.starts_with(PREFIX)
    }

    pub fn encrypt(plaintext: &str) -> Option<String> {
        let data = plaintext.as_bytes();
        let input = CRYPT_INTEGER_BLOB {
            cbData: data.len() as u32,
            pbData: data.as_ptr() as *mut u8,
        };
        let mut output = CRYPT_INTEGER_BLOB {
            cbData: 0,
            pbData: std::ptr::null_mut(),
        };

        let result = unsafe {
            CryptProtectData(
                &input,
                None,               // description
                None,               // optional entropy
                None,               // reserved
                None,               // prompt struct
                0,                  // flags
                &mut output,
            )
        };

        if let Err(e) = result {
            log::warn!("[dpapi] CryptProtectData failed: {}", e);
            return None;
        }

        let encrypted = unsafe {
            std::slice::from_raw_parts(output.pbData, output.cbData as usize)
        };
        let encoded = base64::engine::general_purpose::STANDARD.encode(encrypted);

        // Free the buffer allocated by CryptProtectData
        unsafe {
            let _ = LocalFree(Some(windows::Win32::Foundation::HLOCAL(output.pbData as _)));
        }

        Some(format!("{}{}", PREFIX, encoded))
    }

    pub fn decrypt(stored: &str) -> Option<String> {
        let b64 = stored.strip_prefix(PREFIX)?;
        let encrypted = base64::engine::general_purpose::STANDARD.decode(b64).ok()?;

        let input = CRYPT_INTEGER_BLOB {
            cbData: encrypted.len() as u32,
            pbData: encrypted.as_ptr() as *mut u8,
        };
        let mut output = CRYPT_INTEGER_BLOB {
            cbData: 0,
            pbData: std::ptr::null_mut(),
        };

        let result = unsafe {
            CryptUnprotectData(
                &input,
                None,               // description out
                None,               // optional entropy
                None,               // reserved
                None,               // prompt struct
                0,                  // flags
                &mut output,
            )
        };

        if let Err(e) = result {
            log::warn!("[dpapi] CryptUnprotectData failed: {}", e);
            return None;
        }

        let decrypted = unsafe {
            std::slice::from_raw_parts(output.pbData, output.cbData as usize)
        };
        let plaintext = String::from_utf8(decrypted.to_vec()).ok();

        // Free the buffer allocated by CryptUnprotectData
        unsafe {
            let _ = LocalFree(Some(windows::Win32::Foundation::HLOCAL(output.pbData as _)));
        }

        plaintext
    }
}

/// Read a password from the accounts.stored_password column.
/// On Windows: migrates plaintext to DPAPI.
fn get_password_from_db(account_id: &str) -> Option<String> {
    let conn = open_db()?;
    let stored: String = conn.query_row(
        "SELECT stored_password FROM accounts WHERE id = ?1 AND stored_password IS NOT NULL AND stored_password != ''",
        rusqlite::params![account_id],
        |row| row.get::<_, String>(0),
    )
    .map_err(|e| log::warn!("[credentials] DB read failed: {}", e))
    .ok()?;

    #[cfg(windows)]
    if !dpapi::is_encrypted(&stored) && !seal_key::is_sealed(&stored) {
        let plaintext = stored;
        if let Some(encrypted) = dpapi::encrypt(&plaintext) {
            match conn.execute(
                "UPDATE accounts SET stored_password = ?1 WHERE id = ?2",
                rusqlite::params![encrypted, account_id],
            ) {
                Ok(_) => log::info!("[credentials] Migrated a plaintext password to DPAPI"),
                Err(e) => log::warn!("[credentials] DPAPI migration write failed: {}", e),
            }
        }
        return Some(plaintext);
    }

    let password = unseal(&conn, PASSWORD_COLUMN, account_id, &stored);
    if password.is_none() {
        log::warn!("[credentials] a stored password could not be unsealed");
    }
    password
}

/// Write a password, sealed, to the accounts.stored_password column.
/// Returns whether the value actually reached the column — callers need to know
/// when a secret only survives in the session cache.
fn store_password_to_db(account_id: &str, password: &str) -> bool {
    let Some(conn) = open_db() else { return false };

    let value_to_store = if password.is_empty() {
        String::new()
    } else {
        match seal(&conn, PASSWORD_COLUMN, account_id, password) {
            Some(sealed) => sealed,
            None => {
                log::error!("[credentials] sealing a password failed, not stored in the database");
                return false;
            }
        }
    };

    match conn.execute(
        "UPDATE accounts SET stored_password = ?1 WHERE id = ?2",
        rusqlite::params![value_to_store, account_id],
    ) {
        Ok(rows) => {
            if rows == 0 {
                log::warn!("[credentials] DB store: 0 rows updated (account may not exist yet)");
                return false;
            }
            true
        }
        Err(e) => {
            log::error!("[credentials] DB store failed: {}", e);
            false
        }
    }
}

/// Blank the stored_password column when an account is deleted. Kept separate
/// from `store_password_to_db` so no string literal is passed as a password.
fn clear_password_in_db(account_id: &str) {
    let Some(conn) = open_db() else { return };
    if let Err(e) = conn.execute(
        "UPDATE accounts SET stored_password = '' WHERE id = ?1",
        rusqlite::params![account_id],
    ) {
        log::warn!("[credentials] DB clear failed: {}", e);
    }
}

pub fn store_password(account_id: &str, password: &str) -> Result<()> {
    {
        let mut cache = PASSWORD_CACHE.lock().unwrap_or_else(|e| e.into_inner());
        cache.insert(account_id.to_string(), password.to_string());
    }

    // Only the session cache holds it now — the caller has to be able to see that.
    if !store_password_to_db(account_id, password) {
        anyhow::bail!("password could not be persisted (database write failed)");
    }
    Ok(())
}

pub fn get_password(account_id: &str) -> Result<String> {
    // 1. Try memory cache first (fastest)
    {
        let cache = PASSWORD_CACHE.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(pw) = cache.get(account_id) {
            return Ok(pw.clone());
        }
    }

    // 2. Read the sealed copy from the database
    if let Some(pw) = get_password_from_db(account_id) {
        let mut cache = PASSWORD_CACHE.lock().unwrap_or_else(|e| e.into_inner());
        cache.insert(account_id.to_string(), pw.clone());
        return Ok(pw);
    }

    anyhow::bail!("No password found in memory cache or database")
}

/// Resolve the credential for an account.
/// For password accounts: returns stored password.
/// For OAuth accounts: returns valid access_token (refreshes if expired).
pub async fn resolve_credential(account_id: &str, auth_type: &str, provider: &str) -> Result<String> {
    if auth_type == "oauth" {
        if let Some(token) = crate::oauth::get_cached_token(account_id) {
            return Ok(token);
        }
        let refresh_token = get_password(account_id)?;
        let tokens = crate::oauth::refresh_access_token(provider, &refresh_token).await?;
        crate::oauth::cache_token(account_id, &tokens.access_token, tokens.expires_in);
        // A rotated refresh token that can't be persisted must not abort the running sync —
        // the session cache carries it, and the problem resurfaces on the next refresh.
        if tokens.refresh_token != refresh_token && store_password(account_id, &tokens.refresh_token).is_err() {
            log::warn!("[credentials] Rotated refresh token not persisted");
        }
        Ok(tokens.access_token)
    } else {
        get_password(account_id)
    }
}

pub fn delete_password(account_id: &str) -> Result<()> {
    {
        let mut cache = PASSWORD_CACHE.lock().unwrap_or_else(|e| e.into_inner());
        cache.remove(account_id);
    }

    clear_password_in_db(account_id);

    Ok(())
}

fn calendar_link_key(calendar_id: &str) -> String {
    format!("calendar-subscription:{}", calendar_id)
}

/// Without a key from the OS secret store the value stays readable in the database,
/// protected only by file permissions.
fn seal(conn: &Connection, column: &str, row_id: &str, value: &str) -> Option<String> {
    #[cfg(windows)]
    {
        let _ = (conn, column, row_id);
        dpapi::encrypt(value)
    }
    #[cfg(not(windows))]
    {
        match seal_key::session_key(conn) {
            Some(key) => seal_key::seal_with(&key, column, row_id, value),
            None => Some(value.to_string()),
        }
    }
}

/// A sealed value that does not open is an error, never plaintext.
fn unseal(conn: &Connection, column: &str, row_id: &str, stored: &str) -> Option<String> {
    if seal_key::is_sealed(stored) {
        #[cfg(windows)]
        {
            let _ = (conn, column, row_id);
            return None;
        }
        #[cfg(not(windows))]
        {
            let key = seal_key::session_key(conn)?;
            return seal_key::unseal_with(&key, column, row_id, stored);
        }
    }
    #[cfg(windows)]
    if dpapi::is_encrypted(stored) {
        return dpapi::decrypt(stored);
    }
    Some(stored.to_string())
}

/// Second copy of a subscription link, sealed like `accounts.stored_password`.
pub(crate) fn link_to_db(conn: &Connection, calendar_id: &str, url: &str) -> bool {
    let Some(sealed) = seal(conn, LINK_COLUMN, calendar_id, url) else {
        log::error!("[credentials] sealing a calendar link failed, not stored in the database");
        return false;
    };
    matches!(
        conn.execute("UPDATE calendars SET secret_link = ?1 WHERE id = ?2", rusqlite::params![sealed, calendar_id]),
        Ok(1)
    )
}

pub(crate) fn link_from_db(conn: &Connection, calendar_id: &str) -> Option<String> {
    let stored: String = conn
        .query_row(
            "SELECT secret_link FROM calendars WHERE id = ?1 AND secret_link IS NOT NULL AND secret_link != ''",
            rusqlite::params![calendar_id],
            |r| r.get(0),
        )
        .ok()?;
    unseal(conn, LINK_COLUMN, calendar_id, &stored)
}

/// Only the database copy is certain to survive a restart.
fn require_db_copy(db_stored: bool) -> Result<()> {
    if db_stored {
        Ok(())
    } else {
        anyhow::bail!("calendar link could not be persisted (database copy failed)")
    }
}

/// Same storage as passwords; the database copy must succeed.
pub fn store_calendar_link(calendar_id: &str, url: &str) -> Result<()> {
    let key = calendar_link_key(calendar_id);
    let db_stored = open_db().is_some_and(|conn| link_to_db(&conn, calendar_id, url));
    require_db_copy(db_stored)?;
    PASSWORD_CACHE.lock().unwrap_or_else(|e| e.into_inner()).insert(key, url.to_string());
    Ok(())
}

pub fn get_calendar_link(calendar_id: &str) -> Result<String> {
    let key = calendar_link_key(calendar_id);
    if let Some(url) = PASSWORD_CACHE.lock().unwrap_or_else(|e| e.into_inner()).get(&key) {
        return Ok(url.clone());
    }
    let url = open_db()
        .and_then(|conn| link_from_db(&conn, calendar_id))
        .ok_or_else(|| anyhow::anyhow!("no stored calendar link"))?;
    PASSWORD_CACHE.lock().unwrap_or_else(|e| e.into_inner()).insert(key, url.clone());
    Ok(url)
}

/// The database copy goes with the calendar row.
pub fn delete_calendar_link(calendar_id: &str) {
    let key = calendar_link_key(calendar_id);
    PASSWORD_CACHE.lock().unwrap_or_else(|e| e.into_inner()).remove(&key);
}

/// Indirection over the secret storage so backup code can be tested without the app database.
pub trait SecretStore {
    fn get(&self, account_id: &str) -> Result<String, String>;
    fn set(&self, account_id: &str, secret: &str) -> Result<(), String>;
}

/// Production implementation — the same cache/database chain the app uses everywhere else.
pub struct KeyringStore;

impl SecretStore for KeyringStore {
    fn get(&self, account_id: &str) -> Result<String, String> {
        get_password(account_id).map_err(|e| e.to_string())
    }

    fn set(&self, account_id: &str, secret: &str) -> Result<(), String> {
        store_password(account_id, secret).map_err(|e| e.to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn calendar_db() -> (crate::db::Database, String) {
        let db = crate::db::Database::new(std::env::temp_dir().join(format!("prudii-test-{}", uuid::Uuid::new_v4()))).unwrap();
        let id = uuid::Uuid::new_v4().to_string();
        db.lock_db()
            .execute("INSERT INTO calendars (id, name, color, source) VALUES (?1, 'Feed', '#10b981', 'subscription')", rusqlite::params![id])
            .unwrap();
        (db, id)
    }

    #[test]
    fn calendar_links_round_trip_through_the_database_fallback() {
        let (db, id) = calendar_db();
        let conn = db.lock_db();
        let url = "https://calendar.example.com/private-abc/basic.ics";
        assert!(link_to_db(&conn, &id, url));
        assert_eq!(link_from_db(&conn, &id).as_deref(), Some(url));
        let stored: String = conn.query_row("SELECT secret_link FROM calendars WHERE id = ?1", rusqlite::params![id], |r| r.get(0)).unwrap();
        if cfg!(windows) {
            assert!(stored.starts_with("dpapi:"), "the fallback copy is sealed on Windows");
        }
    }

    #[tokio::test]
    async fn a_changed_password_is_what_the_next_login_resolves() {
        let id = uuid::Uuid::new_v4().to_string();
        let _ = store_password(&id, "old-secret");
        assert_eq!(resolve_credential(&id, "password", "custom").await.unwrap(), "old-secret");
        let _ = store_password(&id, "new-secret");
        assert_eq!(resolve_credential(&id, "password", "custom").await.unwrap(), "new-secret");
        let _ = delete_password(&id);
    }

    /// Windows keeps DPAPI, so the sealed login path only exists on macOS and Linux.
    #[cfg(not(windows))]
    #[tokio::test]
    async fn login_after_migration_resolves_the_same_secret() {
        let path = std::env::temp_dir().join(format!("prudii-test-{}", uuid::Uuid::new_v4()));
        let db = crate::db::Database::new(path.clone()).unwrap();
        init(path.join("prudii.db"));
        let (id, secret) = (uuid::Uuid::new_v4().to_string(), uuid::Uuid::new_v4().to_string());
        let key: seal_key::Key = ring::rand::generate(&ring::rand::SystemRandom::new()).unwrap().expose();
        seal_key::TEST_KEY.with(|k| k.set(Some(key)));
        {
            let conn = db.lock_db();
            conn.execute(
                "INSERT INTO accounts (id, email, display_name, provider, imap_host, smtp_host, stored_password)
                 VALUES (?1, 'anna.weber@studio-halde.example', 'Anna', 'imap', 'imap.studio-halde.example', 'smtp.studio-halde.example', ?2)",
                rusqlite::params![id, secret],
            )
            .unwrap();
            assert_eq!(migrate::migrate_with(&conn, &key).sealed, 1);
            let stored: String = conn
                .query_row("SELECT stored_password FROM accounts WHERE id = ?1", rusqlite::params![id], |r| r.get(0))
                .unwrap();
            assert!(seal_key::is_sealed(&stored));
        }
        assert_eq!(resolve_credential(&id, "password", "custom").await.unwrap(), secret);
        seal_key::TEST_KEY.with(|k| k.set(None));
    }

    #[test]
    fn store_password_fails_when_the_db_copy_fails() {
        let id = uuid::Uuid::new_v4().to_string();
        assert!(store_password(&id, &uuid::Uuid::new_v4().to_string()).is_err());
        let _ = delete_password(&id);
    }

    #[test]
    fn prefixed_link_that_fails_to_unseal_is_not_returned() {
        let (db, id) = calendar_db();
        let conn = db.lock_db();
        conn.execute(
            "UPDATE calendars SET secret_link = ?1 WHERE id = ?2",
            rusqlite::params![format!("{}{}", seal_key::PREFIX, uuid::Uuid::new_v4()), id],
        )
        .unwrap();
        assert_eq!(link_from_db(&conn, &id), None);
    }

    #[test]
    fn link_storage_requires_the_database_copy() {
        assert!(require_db_copy(true).is_ok());
        assert!(require_db_copy(false).is_err());
    }

    #[test]
    fn links_for_unknown_calendars_are_not_stored() {
        let (db, _) = calendar_db();
        let conn = db.lock_db();
        assert!(!link_to_db(&conn, "missing", "https://example.com/a.ics"));
        assert_eq!(link_from_db(&conn, "missing"), None);
    }
}
