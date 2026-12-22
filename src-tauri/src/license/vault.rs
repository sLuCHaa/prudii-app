use crate::credentials::seal_key::{self, Key};
use serde::{Deserialize, Serialize};
use std::path::Path;

#[derive(Default, Clone, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub(crate) struct VaultData {
    pub last_seen: i64,
    pub seq: u64,
    pub device_sk_hex: String,
    pub auth_token: String,
}

impl std::fmt::Debug for VaultData {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("VaultData")
            .field("last_seen", &self.last_seen)
            .field("seq", &self.seq)
            .field("device_sk_hex", &"<redacted>")
            .field("auth_token", &"<redacted>")
            .finish()
    }
}

pub(crate) enum VaultRead {
    Missing,
    Data(VaultData),
    Unreadable,
}

fn parse_entry(bytes: &[u8]) -> VaultRead {
    match serde_json::from_slice(bytes) {
        Ok(data) => VaultRead::Data(data),
        Err(_) => VaultRead::Unreadable,
    }
}

pub(crate) trait VaultBackend: Send + Sync {
    fn load(&self) -> Option<VaultData>;
    /// Tells "nothing stored" apart from "stored but not readable".
    fn read(&self) -> VaultRead {
        match self.load() {
            Some(data) => VaultRead::Data(data),
            None => VaultRead::Missing,
        }
    }
    fn save(&self, data: &VaultData) -> bool;
}

static UPDATE_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

/// Process-wide serialized read-modify-write of the vault. Returns save() result;
/// an entry that exists but cannot be read is never overwritten.
pub(crate) fn update(vault: &dyn VaultBackend, f: impl FnOnce(&mut VaultData)) -> bool {
    let _guard = UPDATE_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let mut data = match vault.read() {
        VaultRead::Data(data) => data,
        VaultRead::Missing => VaultData::default(),
        VaultRead::Unreadable => return false,
    };
    f(&mut data);
    vault.save(&data)
}

#[cfg(not(target_os = "macos"))]
struct FileVault {
    path: std::path::PathBuf,
}

#[cfg(not(target_os = "macos"))]
impl VaultBackend for FileVault {
    fn load(&self) -> Option<VaultData> {
        match self.read() {
            VaultRead::Data(data) => Some(data),
            _ => None,
        }
    }

    fn read(&self) -> VaultRead {
        let raw = match std::fs::read_to_string(&self.path) {
            Ok(raw) => raw,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return VaultRead::Missing,
            Err(_) => return VaultRead::Unreadable,
        };
        if raw.trim().is_empty() {
            return VaultRead::Missing;
        }
        #[cfg(windows)]
        let Some(json) = crate::credentials::dpapi::decrypt(raw.trim()) else {
            return VaultRead::Unreadable;
        };
        #[cfg(not(windows))]
        let json = match open_content(raw.trim(), crate::credentials::sealing_key) {
            Ok(json) => json,
            Err(read) => return read,
        };
        parse_entry(json.as_bytes())
    }

    fn save(&self, data: &VaultData) -> bool {
        let Ok(json) = serde_json::to_string(data) else {
            return false;
        };
        #[cfg(windows)]
        let Some(content) = crate::credentials::dpapi::encrypt(&json) else {
            return false;
        };
        #[cfg(not(windows))]
        let Some(content) = seal_content(json, crate::credentials::sealing_key()) else {
            return false;
        };
        write_private(&self.path, content.as_bytes())
    }
}

/// `key` is only asked for sealed content.
#[cfg_attr(any(windows, target_os = "macos"), allow(dead_code))]
fn open_content(raw: &str, key: impl FnOnce() -> Option<Key>) -> Result<String, VaultRead> {
    if !seal_key::is_sealed(raw) {
        return Ok(raw.to_string());
    }
    match key() {
        None => Err(VaultRead::Unreadable),
        // The store's key will never open it: start over like an empty vault.
        Some(key) => {
            seal_key::unseal_with(&key, seal_key::LICENSE_VAULT, "1", raw).ok_or(VaultRead::Missing)
        }
    }
}

/// Without a key from the OS secret store the vault stays a private plain file, as before.
#[cfg_attr(any(windows, target_os = "macos"), allow(dead_code))]
fn seal_content(json: String, key: Option<Key>) -> Option<String> {
    match key {
        Some(key) => seal_key::seal_verified(&key, seal_key::LICENSE_VAULT, "1", &json),
        None => Some(json),
    }
}

#[cfg(all(not(target_os = "macos"), unix))]
fn write_private(path: &Path, bytes: &[u8]) -> bool {
    use std::io::Write;
    use std::os::unix::fs::{OpenOptionsExt, PermissionsExt};
    let Ok(mut file) = std::fs::OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .mode(0o600)
        .open(path)
    else {
        return false;
    };
    let _ = file.set_permissions(std::fs::Permissions::from_mode(0o600));
    file.write_all(bytes).is_ok()
}

#[cfg(all(not(target_os = "macos"), not(unix)))]
fn write_private(path: &Path, bytes: &[u8]) -> bool {
    std::fs::write(path, bytes).is_ok()
}

#[cfg(target_os = "macos")]
struct KeychainVault;

#[cfg(target_os = "macos")]
impl VaultBackend for KeychainVault {
    fn load(&self) -> Option<VaultData> {
        match self.read() {
            VaultRead::Data(data) => Some(data),
            _ => None,
        }
    }

    fn read(&self) -> VaultRead {
        const ERR_SEC_ITEM_NOT_FOUND: i32 = -25300;
        match security_framework::passwords::get_generic_password(
            "com.prudii.mail.license",
            "vault",
        ) {
            Ok(bytes) => parse_entry(&bytes),
            Err(e) if e.code() == ERR_SEC_ITEM_NOT_FOUND => VaultRead::Missing,
            Err(_) => VaultRead::Unreadable,
        }
    }

    fn save(&self, data: &VaultData) -> bool {
        let Ok(json) = serde_json::to_vec(data) else {
            return false;
        };
        security_framework::passwords::set_generic_password(
            "com.prudii.mail.license",
            "vault",
            &json,
        )
        .is_ok()
    }
}

#[cfg(target_os = "macos")]
pub(crate) fn platform_vault(_data_dir: &Path) -> Box<dyn VaultBackend> {
    Box::new(KeychainVault)
}

#[cfg(not(target_os = "macos"))]
pub(crate) fn platform_vault(data_dir: &Path) -> Box<dyn VaultBackend> {
    Box::new(FileVault {
        path: data_dir.join("license.vault"),
    })
}

#[cfg(test)]
pub(crate) struct MemoryVault(pub std::sync::Mutex<Option<VaultData>>);

#[cfg(test)]
impl VaultBackend for MemoryVault {
    fn load(&self) -> Option<VaultData> {
        self.0.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    fn save(&self, data: &VaultData) -> bool {
        *self.0.lock().unwrap_or_else(|e| e.into_inner()) = Some(data.clone());
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample() -> VaultData {
        VaultData {
            last_seen: 1_800_000_000,
            seq: 7,
            device_sk_hex: "ab".repeat(32),
            auth_token: "token-example".to_string(),
        }
    }

    #[test]
    fn debug_redacts_secrets() {
        let out = format!("{:?}", sample());
        assert!(!out.contains(&"ab".repeat(32)));
        assert!(!out.contains("token-example"));
        assert!(out.contains("1800000000"));
        assert!(out.contains('7'));
    }

    #[test]
    fn memory_vault_roundtrip() {
        let vault = MemoryVault(std::sync::Mutex::new(None));
        assert_eq!(vault.load(), None);
        assert!(vault.save(&sample()));
        assert_eq!(vault.load(), Some(sample()));
    }

    #[test]
    fn update_serializes_concurrent_writers() {
        let vault = std::sync::Arc::new(MemoryVault(std::sync::Mutex::new(Some(sample()))));
        let handles: Vec<_> = (0..8)
            .map(|i| {
                let vault = vault.clone();
                std::thread::spawn(move || {
                    for _ in 0..25 {
                        if i % 2 == 0 {
                            assert!(update(vault.as_ref(), |d| d.seq += 1));
                        } else {
                            assert!(update(vault.as_ref(), |d| d.last_seen += 1));
                        }
                    }
                })
            })
            .collect();
        for h in handles {
            h.join().unwrap();
        }
        let data = vault.load().unwrap();
        assert_eq!(data.seq, 7 + 100);
        assert_eq!(data.last_seen, 1_800_000_000 + 100);
        assert_eq!(data.auth_token, "token-example");
    }

    #[test]
    #[cfg(not(target_os = "macos"))]
    fn file_vault_roundtrip_in_tempdir() {
        let dir = std::env::temp_dir().join(format!("prudii-vault-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let vault = platform_vault(&dir);
        assert_eq!(vault.load(), None);
        assert!(vault.save(&sample()));
        assert_eq!(vault.load(), Some(sample()));

        std::fs::write(dir.join("license.vault"), b"not a vault").unwrap();
        assert_eq!(vault.load(), None);
        assert!(matches!(vault.read(), VaultRead::Unreadable));
        assert!(!update(vault.as_ref(), |d| d.seq = 1));
        assert_eq!(
            std::fs::read(dir.join("license.vault")).unwrap(),
            b"not a vault"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    fn test_key() -> Key {
        ring::rand::generate(&ring::rand::SystemRandom::new())
            .unwrap()
            .expose()
    }

    #[test]
    fn sealed_vault_content_opens_only_with_its_key() {
        let json = serde_json::to_string(&sample()).unwrap();
        assert_eq!(
            seal_content(json.clone(), None).as_deref(),
            Some(json.as_str())
        );

        let key = test_key();
        let sealed = seal_content(json.clone(), Some(key)).unwrap();
        assert!(seal_key::is_sealed(&sealed) && !sealed.contains("token-example"));
        assert_eq!(open_content(&sealed, || Some(key)).ok(), Some(json.clone()));
        assert!(matches!(
            open_content(&sealed, || None),
            Err(VaultRead::Unreadable)
        ));
        assert!(matches!(
            open_content(&sealed, || Some(test_key())),
            Err(VaultRead::Missing)
        ));

        let mut asked = false;
        let plain = open_content(&json, || {
            asked = true;
            None
        });
        assert_eq!(plain.ok(), Some(json));
        assert!(!asked, "plain content needs no key");
    }

    struct Unreadable;

    impl VaultBackend for Unreadable {
        fn load(&self) -> Option<VaultData> {
            None
        }
        fn read(&self) -> VaultRead {
            VaultRead::Unreadable
        }
        fn save(&self, _data: &VaultData) -> bool {
            panic!("an unreadable vault must not be written");
        }
    }

    #[test]
    fn update_does_not_overwrite_an_unreadable_entry() {
        assert!(!update(&Unreadable, |d| d.seq = 1));
    }

    #[test]
    fn update_starts_fresh_when_nothing_is_stored() {
        let vault = MemoryVault(std::sync::Mutex::new(None));
        assert!(update(&vault, |d| d.seq = 3));
        assert_eq!(vault.load().unwrap().seq, 3);
    }

    #[test]
    fn parse_tolerates_missing_and_unknown_fields() {
        match parse_entry(br#"{"seq":5,"added_later":true}"#) {
            VaultRead::Data(d) => {
                assert_eq!(d.seq, 5);
                assert_eq!(d.auth_token, "");
            }
            _ => panic!("expected data"),
        }
        assert!(matches!(
            parse_entry(b"{\"seq\":\"x\"}"),
            VaultRead::Unreadable
        ));
        assert!(matches!(parse_entry(b"garbage"), VaultRead::Unreadable));
    }
}
