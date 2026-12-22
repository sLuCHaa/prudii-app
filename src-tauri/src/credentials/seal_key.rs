//! Sealing of stored account secrets on macOS and Linux: one random key in the OS
//! secret store, values in the database as AES-256-GCM ciphertext.
#![cfg_attr(windows, allow(dead_code))]

use base64::Engine;
use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_256_GCM, NONCE_LEN};
use ring::rand::SystemRandom;
use rusqlite::Connection;

pub(crate) const PREFIX: &str = "sealed1:";
pub(crate) const PASSWORD_COLUMN: &str = "accounts.stored_password";
pub(crate) const LINK_COLUMN: &str = "calendars.secret_link";
pub(crate) const LICENSE_TOKEN_COLUMN: &str = "license_cache.pb_auth_token";
pub(crate) const LICENSE_VAULT: &str = "license.vault";

#[cfg(all(any(target_os = "macos", target_os = "linux"), not(test)))]
const SERVICE: &str = "com.prudii.mail.credentials";
#[cfg(all(any(target_os = "macos", target_os = "linux"), not(test)))]
const ACCOUNT: &str = "seal-key";

pub(crate) type Key = [u8; 32];

pub(crate) enum KeyRead {
    Key(Key),
    /// The store answered and holds no key.
    Missing,
    /// Locked, denied, no service, or an unreadable entry — the key may still exist.
    Unavailable,
}

pub(crate) trait SealKeyBackend {
    fn read(&self) -> KeyRead;
    fn create(&self, key: &Key) -> bool;
}

pub(crate) fn is_sealed(stored: &str) -> bool {
    stored.starts_with(PREFIX)
}

fn b64() -> base64::engine::general_purpose::GeneralPurpose {
    base64::engine::general_purpose::STANDARD
}

fn aead(key: &Key) -> Option<LessSafeKey> {
    UnboundKey::new(&AES_256_GCM, key)
        .ok()
        .map(LessSafeKey::new)
}

/// Binding to column and row keeps a value from being copied onto another account.
fn aad(column: &str, row_id: &str) -> String {
    format!("{}|{}", column, row_id)
}

pub(crate) fn seal_with(key: &Key, column: &str, row_id: &str, value: &str) -> Option<String> {
    let nonce: [u8; NONCE_LEN] = ring::rand::generate(&SystemRandom::new()).ok()?.expose();
    let mut buf = value.as_bytes().to_vec();
    aead(key)?
        .seal_in_place_append_tag(
            Nonce::assume_unique_for_key(nonce),
            Aad::from(aad(column, row_id).as_bytes()),
            &mut buf,
        )
        .ok()?;
    let mut out = nonce.to_vec();
    out.extend_from_slice(&buf);
    Some(format!("{}{}", PREFIX, b64().encode(out)))
}

pub(crate) fn unseal_with(key: &Key, column: &str, row_id: &str, stored: &str) -> Option<String> {
    let raw = b64().decode(stored.strip_prefix(PREFIX)?).ok()?;
    if raw.len() < NONCE_LEN {
        return None;
    }
    let (nonce, ciphertext) = raw.split_at(NONCE_LEN);
    let nonce = Nonce::try_assume_unique_for_key(nonce).ok()?;
    let mut buf = ciphertext.to_vec();
    let plain = aead(key)?
        .open_in_place(nonce, Aad::from(aad(column, row_id).as_bytes()), &mut buf)
        .ok()?;
    String::from_utf8(plain.to_vec()).ok()
}

/// Sealed only if it opens again to the same value.
pub(crate) fn seal_verified(key: &Key, column: &str, row_id: &str, value: &str) -> Option<String> {
    let sealed = seal_with(key, column, row_id, value)?;
    (unseal_with(key, column, row_id, &sealed).as_deref() == Some(value)).then_some(sealed)
}

/// Any doubt counts as "sealed values exist": a fresh key would orphan them.
pub(crate) fn has_sealed_values(conn: &Connection) -> bool {
    let pattern = format!("{}%", PREFIX);
    conn.query_row(
        "SELECT EXISTS(SELECT 1 FROM accounts WHERE stored_password LIKE ?1)
             OR EXISTS(SELECT 1 FROM calendars WHERE secret_link LIKE ?1)
             OR EXISTS(SELECT 1 FROM license_cache WHERE pb_auth_token LIKE ?1)",
        rusqlite::params![pattern],
        |r| r.get::<_, bool>(0),
    )
    .unwrap_or(true)
}

fn new_key() -> Option<Key> {
    ring::rand::generate(&SystemRandom::new())
        .ok()
        .map(|k| k.expose())
}

/// A new key is only created when the store is known to be empty and no sealed
/// value exists, and only used once it reads back unchanged.
pub(crate) fn obtain(
    backend: &dyn SealKeyBackend,
    has_sealed: impl FnOnce() -> bool,
) -> Option<Key> {
    match backend.read() {
        KeyRead::Key(key) => Some(key),
        KeyRead::Unavailable => {
            log::warn!(
                "[credentials] secret store unavailable, secrets are not sealed this session"
            );
            None
        }
        KeyRead::Missing => {
            if has_sealed() {
                log::warn!("[credentials] sealing key missing while sealed values exist");
                return None;
            }
            let key = new_key()?;
            if !backend.create(&key) {
                log::warn!("[credentials] sealing key could not be stored");
                return None;
            }
            match backend.read() {
                KeyRead::Key(stored) if stored == key => Some(key),
                _ => {
                    log::warn!("[credentials] sealing key did not read back");
                    None
                }
            }
        }
    }
}

#[cfg(all(any(target_os = "macos", target_os = "linux"), not(test)))]
fn key_from_bytes(bytes: &[u8]) -> KeyRead {
    Key::try_from(bytes)
        .map(KeyRead::Key)
        .unwrap_or(KeyRead::Unavailable)
}

#[cfg(all(target_os = "macos", not(test)))]
struct KeychainKey;

#[cfg(all(target_os = "macos", not(test)))]
impl SealKeyBackend for KeychainKey {
    fn read(&self) -> KeyRead {
        const ERR_SEC_ITEM_NOT_FOUND: i32 = -25300;
        match security_framework::passwords::get_generic_password(SERVICE, ACCOUNT) {
            Ok(bytes) => key_from_bytes(&bytes),
            Err(e) if e.code() == ERR_SEC_ITEM_NOT_FOUND => KeyRead::Missing,
            Err(_) => KeyRead::Unavailable,
        }
    }

    fn create(&self, key: &Key) -> bool {
        security_framework::passwords::set_generic_password(SERVICE, ACCOUNT, key).is_ok()
    }
}

#[cfg(all(target_os = "linux", not(test)))]
struct SecretServiceKey;

/// The blocking Secret Service client runs its own executor, which must not be
/// entered from inside the app's tokio runtime.
#[cfg(all(target_os = "linux", not(test)))]
fn off_runtime<T: Send + 'static>(f: impl FnOnce() -> T + Send + 'static) -> Option<T> {
    std::thread::spawn(f).join().ok()
}

#[cfg(all(target_os = "linux", not(test)))]
impl SealKeyBackend for SecretServiceKey {
    fn read(&self) -> KeyRead {
        off_runtime(
            || match keyring::Entry::new(SERVICE, ACCOUNT).and_then(|e| e.get_secret()) {
                Ok(bytes) => key_from_bytes(&bytes),
                Err(keyring::Error::NoEntry) => KeyRead::Missing,
                Err(_) => KeyRead::Unavailable,
            },
        )
        .unwrap_or(KeyRead::Unavailable)
    }

    fn create(&self, key: &Key) -> bool {
        let key = *key;
        off_runtime(move || {
            keyring::Entry::new(SERVICE, ACCOUNT)
                .and_then(|e| e.set_secret(&key))
                .is_ok()
        })
        .unwrap_or(false)
    }
}

#[cfg(all(target_os = "macos", not(test)))]
fn platform_backend() -> Option<Box<dyn SealKeyBackend>> {
    Some(Box::new(KeychainKey))
}

#[cfg(all(target_os = "linux", not(test)))]
fn platform_backend() -> Option<Box<dyn SealKeyBackend>> {
    Some(Box::new(SecretServiceKey))
}

/// Tests never reach the real secret store.
#[cfg(all(
    not(windows),
    any(test, not(any(target_os = "macos", target_os = "linux")))
))]
fn platform_backend() -> Option<Box<dyn SealKeyBackend>> {
    None
}

#[cfg(all(test, not(windows)))]
thread_local! {
    pub(crate) static TEST_KEY: std::cell::Cell<Option<Key>> = const { std::cell::Cell::new(None) };
}

/// Looked up once per session; a store that fails now is tried again on the next start.
#[cfg(not(windows))]
pub(crate) fn session_key(conn: &Connection) -> Option<Key> {
    cached_key(|| has_sealed_values(conn))
}

#[cfg(not(windows))]
pub(crate) fn cached_key(has_sealed: impl FnOnce() -> bool) -> Option<Key> {
    #[cfg(test)]
    if let Some(key) = TEST_KEY.with(|k| k.get()) {
        return Some(key);
    }
    static KEY: std::sync::OnceLock<Option<Key>> = std::sync::OnceLock::new();
    *KEY.get_or_init(|| platform_backend().and_then(|backend| obtain(backend.as_ref(), has_sealed)))
}

/// Bypasses the session cache: a new lookup in the store.
#[cfg(not(windows))]
pub(crate) fn reads_back_fresh(key: &Key) -> bool {
    #[cfg(test)]
    if let Some(test_key) = TEST_KEY.with(|k| k.get()) {
        return test_key == *key;
    }
    platform_backend().is_some_and(|backend| matches!(backend.read(), KeyRead::Key(k) if k == *key))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::{Cell, RefCell};

    #[derive(Default)]
    struct MemoryKeyBackend {
        key: RefCell<Option<Key>>,
        creates: Cell<usize>,
    }

    impl SealKeyBackend for MemoryKeyBackend {
        fn read(&self) -> KeyRead {
            match *self.key.borrow() {
                Some(key) => KeyRead::Key(key),
                None => KeyRead::Missing,
            }
        }
        fn create(&self, key: &Key) -> bool {
            self.creates.set(self.creates.get() + 1);
            *self.key.borrow_mut() = Some(*key);
            true
        }
    }

    #[derive(Default)]
    struct UnavailableBackend {
        creates: Cell<usize>,
    }

    impl SealKeyBackend for UnavailableBackend {
        fn read(&self) -> KeyRead {
            KeyRead::Unavailable
        }
        fn create(&self, _: &Key) -> bool {
            self.creates.set(self.creates.get() + 1);
            true
        }
    }

    /// Reports success on create but never keeps the key.
    #[derive(Default)]
    struct ForgetfulBackend;

    impl SealKeyBackend for ForgetfulBackend {
        fn read(&self) -> KeyRead {
            KeyRead::Missing
        }
        fn create(&self, _: &Key) -> bool {
            true
        }
    }

    fn secret() -> String {
        uuid::Uuid::new_v4().to_string()
    }

    fn temp_db() -> crate::db::Database {
        crate::db::Database::new(
            std::env::temp_dir().join(format!("prudii-test-{}", uuid::Uuid::new_v4())),
        )
        .unwrap()
    }

    #[test]
    fn sealed_value_is_not_plaintext_and_round_trips() {
        let key = new_key().unwrap();
        let (row, value) = (secret(), secret());
        let sealed = seal_with(&key, PASSWORD_COLUMN, &row, &value).unwrap();
        assert!(is_sealed(&sealed));
        assert!(!sealed.contains(&value));
        assert_ne!(
            sealed,
            seal_with(&key, PASSWORD_COLUMN, &row, &value).unwrap(),
            "fresh nonce per seal"
        );
        assert_eq!(
            unseal_with(&key, PASSWORD_COLUMN, &row, &sealed).as_deref(),
            Some(value.as_str())
        );
    }

    #[test]
    fn value_from_another_row_does_not_unseal() {
        let key = new_key().unwrap();
        let row = secret();
        let sealed = seal_with(&key, PASSWORD_COLUMN, &row, &secret()).unwrap();
        assert_eq!(unseal_with(&key, PASSWORD_COLUMN, &secret(), &sealed), None);
        assert_eq!(unseal_with(&key, LINK_COLUMN, &row, &sealed), None);
        assert_eq!(
            unseal_with(&new_key().unwrap(), PASSWORD_COLUMN, &row, &sealed),
            None
        );
    }

    #[test]
    fn prefixed_value_that_fails_to_unseal_is_an_error() {
        let key = new_key().unwrap();
        let row = secret();
        for stored in [
            PREFIX.to_string(),
            format!("{}not-base64!", PREFIX),
            format!("{}{}", PREFIX, b64().encode(secret())),
        ] {
            assert_eq!(unseal_with(&key, PASSWORD_COLUMN, &row, &stored), None);
        }
        assert_eq!(
            unseal_with(&key, PASSWORD_COLUMN, &row, &secret()),
            None,
            "plaintext is not handled here"
        );
    }

    #[test]
    fn unavailable_backend_never_creates_a_key() {
        let backend = UnavailableBackend::default();
        assert_eq!(obtain(&backend, || false), None);
        assert_eq!(backend.creates.get(), 0);
    }

    #[test]
    fn missing_key_with_sealed_rows_does_not_create_a_new_key() {
        let backend = MemoryKeyBackend::default();
        assert_eq!(obtain(&backend, || true), None);
        assert_eq!(backend.creates.get(), 0);
    }

    #[test]
    fn new_key_is_used_only_after_it_reads_back() {
        assert_eq!(obtain(&ForgetfulBackend, || false), None);

        let backend = MemoryKeyBackend::default();
        let key = obtain(&backend, || false).unwrap();
        assert_eq!(*backend.key.borrow(), Some(key));
        assert_eq!(obtain(&backend, || false), Some(key));
        assert_eq!(backend.creates.get(), 1);
    }

    #[test]
    fn sealed_rows_are_detected_in_the_database() {
        let db = temp_db();
        let conn = db.lock_db();
        assert!(!has_sealed_values(&conn));
        let id = secret();
        conn.execute(
            "INSERT INTO calendars (id, name, color, source, secret_link) VALUES (?1, 'Feed', '#10b981', 'subscription', ?2)",
            rusqlite::params![id, format!("{}AAAA", PREFIX)],
        )
        .unwrap();
        assert!(has_sealed_values(&conn));
    }
}
