pub(crate) mod clock;
pub(crate) mod token;
pub(crate) mod vault;

use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use ed25519_dalek::{Signer, SigningKey};
use rand::TryRng;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use zeroize::Zeroizing;

pub(crate) const CLOCK_TOLERANCE_SECS: i64 = 300;
pub(crate) const OFFLINE_GRACE_DAYS: i64 = 14;

static DATA_DIR: OnceLock<PathBuf> = OnceLock::new();

/// Called at startup next to `credentials::init` with the DB file path.
pub(crate) fn init(db_path: &Path) {
    if let Some(dir) = db_path.parent() {
        let _ = DATA_DIR.set(dir.to_path_buf());
    }
}

pub(crate) fn vault() -> Option<Box<dyn vault::VaultBackend>> {
    DATA_DIR.get().map(|dir| vault::platform_vault(dir))
}

struct NullVault;

impl vault::VaultBackend for NullVault {
    fn load(&self) -> Option<vault::VaultData> {
        None
    }
    fn save(&self, _data: &vault::VaultData) -> bool {
        false
    }
}

/// Without a data dir the clock check falls back to the database alone.
pub(crate) fn vault_or_null() -> Box<dyn vault::VaultBackend> {
    vault().unwrap_or_else(|| Box::new(NullVault))
}

pub(crate) struct Entitlement {
    pub plan: &'static str,
    pub features: Vec<String>,
}

pub(crate) fn parse_rfc3339(value: &str) -> Option<i64> {
    chrono::DateTime::parse_from_rfc3339(value).ok().map(|d| d.timestamp())
}

/// v1 cache: signature is already verified; only the signed plan grants features.
pub(crate) fn entitlement_v1(
    plan: &str,
    features: &[String],
    valid_until: &str,
    verified_at: &str,
    now: i64,
) -> Entitlement {
    let free = Entitlement { plan: "free", features: Vec::new() };
    if plan != "team" {
        return free;
    }
    let Some(verified) = parse_rfc3339(verified_at) else {
        return free;
    };
    if now >= verified + OFFLINE_GRACE_DAYS * 86400 {
        return free;
    }
    if !valid_until.is_empty() && parse_rfc3339(valid_until).is_none_or(|until| now >= until) {
        return free;
    }
    Entitlement { plan: "team", features: features.to_vec() }
}

fn hex_encode(bytes: &[u8]) -> String {
    const DIGITS: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        out.push(DIGITS[(b >> 4) as usize] as char);
        out.push(DIGITS[(b & 0x0f) as usize] as char);
    }
    out
}

fn hex_decode_32(hex: &str) -> Option<Zeroizing<[u8; 32]>> {
    let raw = hex.as_bytes();
    if raw.len() != 64 {
        return None;
    }
    let mut out = Zeroizing::new([0u8; 32]);
    for (slot, [hi, lo]) in out.iter_mut().zip(raw.as_chunks::<2>().0) {
        let hi = (*hi as char).to_digit(16)?;
        let lo = (*lo as char).to_digit(16)?;
        *slot = (hi * 16 + lo) as u8;
    }
    Some(out)
}

fn parse_device_key(data: &vault::VaultData) -> Option<SigningKey> {
    hex_decode_32(&data.device_sk_hex).map(|seed| SigningKey::from_bytes(&seed))
}

/// Loads the device key; never creates one (offline decisions use this).
pub(crate) fn load_device_key(vault: &dyn vault::VaultBackend) -> Option<SigningKey> {
    parse_device_key(&vault.load()?)
}

/// Loads or creates the device key. None only when the vault cannot be written.
pub(crate) fn device_key(vault: &dyn vault::VaultBackend) -> Option<SigningKey> {
    if let Some(key) = load_device_key(vault) {
        return Some(key);
    }
    let mut key = None;
    let mut rng_failed = false;
    let saved = vault::update(vault, |data| {
        if let Some(existing) = parse_device_key(data) {
            key = Some(existing);
            return;
        }
        let mut seed = Zeroizing::new([0u8; 32]);
        if rand::rngs::SysRng.try_fill_bytes(&mut seed[..]).is_err() {
            rng_failed = true;
            return;
        }
        let created = SigningKey::from_bytes(&seed);
        data.device_sk_hex = hex_encode(&*Zeroizing::new(created.to_bytes()));
        key = Some(created);
    });
    if !saved || rng_failed {
        return None;
    }
    key
}

pub(crate) fn device_sig_message(device_id: &str, nonce: &str, seq: u64) -> String {
    format!("prudii-license-v2|{device_id}|{nonce}|{seq}")
}

pub(crate) struct DeviceProof {
    pub device_pub: String,
    pub nonce: String,
    pub seq: u64,
    pub device_sig: String,
    pub dev: [u8; 32],
}

/// None means a plain v1 request: no device key can be kept or the OS RNG failed.
pub(crate) fn device_proof(vault: &dyn vault::VaultBackend, device_id: &str) -> Option<DeviceProof> {
    let key = device_key(vault)?;
    let mut raw = [0u8; 16];
    rand::rngs::SysRng.try_fill_bytes(&mut raw).ok()?;
    let nonce = hex_encode(&raw);
    let seq = vault.load().map(|d| d.seq).unwrap_or(0);
    let dev = key.verifying_key().to_bytes();
    let sig = key.sign(device_sig_message(device_id, &nonce, seq).as_bytes());
    Some(DeviceProof {
        device_pub: STANDARD.encode(dev),
        nonce,
        seq,
        device_sig: STANDARD.encode(sig.to_bytes()),
        dev,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use vault::VaultBackend;

    const VERIFIED: &str = "2026-12-01T00:00:00Z";

    fn verified_ts() -> i64 {
        parse_rfc3339(VERIFIED).unwrap()
    }

    fn feats() -> Vec<String> {
        vec!["shared_inbox".to_string()]
    }

    #[test]
    fn team_within_grace_is_team() {
        let e = entitlement_v1("team", &feats(), "2030-01-01T00:00:00Z", VERIFIED, verified_ts() + 86400);
        assert_eq!(e.plan, "team");
        assert_eq!(e.features, feats());
    }

    #[test]
    fn team_after_grace_is_free() {
        let now = verified_ts() + OFFLINE_GRACE_DAYS * 86400;
        let e = entitlement_v1("team", &feats(), "", VERIFIED, now);
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    #[test]
    fn team_past_valid_until_is_free() {
        let now = verified_ts() + 86400;
        let e = entitlement_v1("team", &feats(), "2026-12-01T12:00:00Z", VERIFIED, now);
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    #[test]
    fn free_plan_ignores_cached_features() {
        let e = entitlement_v1("free", &feats(), "", VERIFIED, verified_ts());
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    #[test]
    fn legacy_premium_is_free() {
        let e = entitlement_v1("premium", &feats(), "", VERIFIED, verified_ts());
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    #[test]
    fn unparseable_verified_at_is_free() {
        let e = entitlement_v1("team", &feats(), "", "not a date", verified_ts());
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    struct CountingVault {
        inner: vault::MemoryVault,
        saves: std::sync::atomic::AtomicUsize,
    }

    impl vault::VaultBackend for CountingVault {
        fn load(&self) -> Option<vault::VaultData> {
            self.inner.load()
        }
        fn save(&self, data: &vault::VaultData) -> bool {
            self.saves.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
            self.inner.save(data)
        }
    }

    fn counting_vault(data: Option<vault::VaultData>) -> CountingVault {
        CountingVault {
            inner: vault::MemoryVault(std::sync::Mutex::new(data)),
            saves: std::sync::atomic::AtomicUsize::new(0),
        }
    }

    #[test]
    fn device_key_is_stable_across_loads() {
        let v = counting_vault(None);
        assert!(load_device_key(&v).is_none());
        assert_eq!(v.inner.load(), None);
        let created = device_key(&v).unwrap();
        let loaded = load_device_key(&v).unwrap();
        assert_eq!(created.verifying_key(), loaded.verifying_key());
        assert_eq!(device_key(&v).unwrap().verifying_key(), created.verifying_key());
    }

    #[test]
    fn device_key_created_once() {
        let v = counting_vault(Some(vault::VaultData {
            last_seen: 1_800_000_000,
            seq: 3,
            auth_token: "token-example".to_string(),
            ..Default::default()
        }));
        let first = device_key(&v).unwrap();
        let second = device_key(&v).unwrap();
        assert_eq!(first.verifying_key(), second.verifying_key());
        assert_eq!(v.saves.load(std::sync::atomic::Ordering::SeqCst), 1);
        let data = v.inner.load().unwrap();
        assert_eq!(data.device_sk_hex.len(), 64);
        assert_eq!(data.last_seen, 1_800_000_000);
        assert_eq!(data.seq, 3);
        assert_eq!(data.auth_token, "token-example");
    }

    #[test]
    fn device_key_replaces_malformed_hex() {
        for bad in ["", "zz".repeat(32).as_str(), "ab".repeat(31).as_str(), "ab".repeat(33).as_str()] {
            let v = counting_vault(Some(vault::VaultData {
                device_sk_hex: bad.to_string(),
                ..Default::default()
            }));
            assert!(load_device_key(&v).is_none());
            let key = device_key(&v).unwrap();
            assert_eq!(load_device_key(&v).unwrap().verifying_key(), key.verifying_key());
        }
    }

    #[test]
    fn device_key_loads_stored_seed() {
        let v = counting_vault(Some(vault::VaultData {
            device_sk_hex: "07".repeat(32),
            ..Default::default()
        }));
        let expected = ed25519_dalek::SigningKey::from_bytes(&[7u8; 32]).verifying_key();
        assert_eq!(load_device_key(&v).unwrap().verifying_key(), expected);
        assert_eq!(device_key(&v).unwrap().verifying_key(), expected);
        assert_eq!(v.saves.load(std::sync::atomic::Ordering::SeqCst), 0);
    }

    #[test]
    fn device_key_none_when_vault_unwritable() {
        assert!(device_key(&NullVault).is_none());
        assert!(load_device_key(&NullVault).is_none());
    }

    #[test]
    fn device_proof_signed_by_device_key() {
        use base64::engine::general_purpose::STANDARD;
        use base64::Engine;
        let v = counting_vault(Some(vault::VaultData {
            device_sk_hex: "09".repeat(32),
            seq: 17,
            ..Default::default()
        }));
        let p = device_proof(&v, "0123456789abcdef").unwrap();
        let vk = SigningKey::from_bytes(&[9u8; 32]).verifying_key();
        assert_eq!(p.dev, vk.to_bytes());
        assert_eq!(STANDARD.decode(&p.device_pub).unwrap(), p.dev.to_vec());
        assert_eq!(p.seq, 17);
        assert_eq!(p.nonce.len(), 32);
        assert!(p.nonce.chars().all(|c| matches!(c, '0'..='9' | 'a'..='f')));
        let sig = ed25519_dalek::Signature::from_slice(&STANDARD.decode(&p.device_sig).unwrap()).unwrap();
        vk.verify_strict(device_sig_message("0123456789abcdef", &p.nonce, 17).as_bytes(), &sig)
            .unwrap();
        assert_ne!(device_proof(&v, "0123456789abcdef").unwrap().nonce, p.nonce);
    }

    #[test]
    fn device_proof_none_without_writable_vault() {
        assert!(device_proof(&NullVault, "0123456789abcdef").is_none());
    }

    #[test]
    fn device_sig_message_format() {
        let bytes: [u8; 16] = ring::rand::generate(&ring::rand::SystemRandom::new()).unwrap().expose();
        let nonce: String = bytes.iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(
            device_sig_message("0123456789abcdef", &nonce, 17),
            format!("prudii-license-v2|0123456789abcdef|{nonce}|17")
        );
    }
}
