use serde::{Deserialize, Serialize};
use std::path::Path;

#[derive(Default, Clone, Serialize, Deserialize, PartialEq)]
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

pub(crate) trait VaultBackend: Send + Sync {
    fn load(&self) -> Option<VaultData>;
    fn save(&self, data: &VaultData) -> bool;
}

static UPDATE_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

/// Process-wide serialized read-modify-write of the vault. Returns save() result.
pub(crate) fn update(vault: &dyn VaultBackend, f: impl FnOnce(&mut VaultData)) -> bool {
    let _guard = UPDATE_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let mut data = vault.load().unwrap_or_default();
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
        let raw = std::fs::read_to_string(&self.path).ok()?;
        #[cfg(windows)]
        let json = crate::credentials::dpapi::decrypt(raw.trim())?;
        #[cfg(not(windows))]
        let json = raw;
        serde_json::from_str(&json).ok()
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
        let content = json;
        write_private(&self.path, content.as_bytes())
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
        let bytes = security_framework::passwords::get_generic_password(
            "com.prudii.mail.license",
            "vault",
        )
        .ok()?;
        serde_json::from_slice(&bytes).ok()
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
        let _ = std::fs::remove_dir_all(&dir);
    }
}
