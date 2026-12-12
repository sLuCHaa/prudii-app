use super::{Entitlement, OFFLINE_GRACE_DAYS};
use base64::engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD};
use base64::Engine;
use ed25519_dalek::{Signature, VerifyingKey};
use serde::Deserialize;

pub(crate) struct TokenV2 {
    pub plan: String,
    pub features: Vec<String>,
    pub lic_until: i64,
    pub iat: i64,
    pub fp: String,
    pub dev: [u8; 32],
    pub nonce: String,
    pub seq: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum TokenError {
    Format,
    Signature,
    Version,
    Payload,
}

#[derive(Deserialize)]
struct VersionField {
    v: Option<i64>,
}

#[derive(Deserialize)]
struct RawPayload {
    plan: String,
    features: Vec<String>,
    lic_until: i64,
    iat: i64,
    fp: String,
    dev: String,
    nonce: String,
    seq: u64,
}

/// Verifies the signature over the raw payload bytes before any JSON parse; only v 2 is accepted.
pub(crate) fn verify_token(vk: &VerifyingKey, token: &str) -> Result<TokenV2, TokenError> {
    let mut parts = token.split('.');
    let (Some(payload_b64), Some(sig_b64), None) = (parts.next(), parts.next(), parts.next()) else {
        return Err(TokenError::Format);
    };
    let payload = URL_SAFE_NO_PAD.decode(payload_b64).map_err(|_| TokenError::Format)?;
    let sig_bytes = URL_SAFE_NO_PAD.decode(sig_b64).map_err(|_| TokenError::Format)?;
    let sig = Signature::from_slice(&sig_bytes).map_err(|_| TokenError::Format)?;
    vk.verify_strict(&payload, &sig).map_err(|_| TokenError::Signature)?;

    let version: VersionField = serde_json::from_slice(&payload).map_err(|_| TokenError::Payload)?;
    if version.v != Some(2) {
        return Err(TokenError::Version);
    }
    let raw: RawPayload = serde_json::from_slice(&payload).map_err(|_| TokenError::Payload)?;
    let dev: [u8; 32] = STANDARD
        .decode(&raw.dev)
        .ok()
        .and_then(|d| d.try_into().ok())
        .ok_or(TokenError::Payload)?;
    Ok(TokenV2 {
        plan: raw.plan,
        features: raw.features,
        lic_until: raw.lic_until,
        iat: raw.iat,
        fp: raw.fp,
        dev,
        nonce: raw.nonce,
        seq: raw.seq,
    })
}

pub(crate) fn entitlement_v2(t: &TokenV2, own_fp: &str, own_dev: &[u8; 32], now: i64) -> Entitlement {
    let free = Entitlement { plan: "free", features: Vec::new() };
    if t.fp != own_fp || t.dev != *own_dev {
        return free;
    }
    if now >= t.iat.saturating_add(OFFLINE_GRACE_DAYS * 86400) {
        return free;
    }
    if t.lic_until != 0 && now >= t.lic_until {
        return free;
    }
    if t.plan != "team" {
        return free;
    }
    Entitlement { plan: "team", features: t.features.clone() }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::license::clock::trusted_now;
    use ed25519_dalek::{Signer, SigningKey};

    const PAYLOAD: &str = r#"{"v":2,"plan":"team","features":["shared_inbox"],"lic_until":1830000000,"iat":1796000000,"fp":"0123456789abcdef","dev":"AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=","nonce":"00112233445566778899aabbccddeeff","seq":17}"#;
    const TOKEN: &str = "eyJ2IjoyLCJwbGFuIjoidGVhbSIsImZlYXR1cmVzIjpbInNoYXJlZF9pbmJveCJdLCJsaWNfdW50aWwiOjE4MzAwMDAwMDAsImlhdCI6MTc5NjAwMDAwMCwiZnAiOiIwMTIzNDU2Nzg5YWJjZGVmIiwiZGV2IjoiQVFFQkFRRUJBUUVCQVFFQkFRRUJBUUVCQVFFQkFRRUJBUUVCQVFFQkFRRT0iLCJub25jZSI6IjAwMTEyMjMzNDQ1NTY2Nzc4ODk5YWFiYmNjZGRlZWZmIiwic2VxIjoxN30.7OyJ3e26hr5GrgTe0m4ntaPSeJeMQphk1IG5zEwAa3uiatXnDWGIVirL3-1kdAl7U8qlTuB7Q9hbMjOOTOnHAA";
    const FP: &str = "0123456789abcdef";
    const DEV: [u8; 32] = [1u8; 32];
    const DAY: i64 = 86400;

    fn server_key() -> SigningKey {
        SigningKey::from_bytes(&[7u8; 32])
    }

    fn sign(payload: &str) -> String {
        let sig = server_key().sign(payload.as_bytes());
        format!("{}.{}", URL_SAFE_NO_PAD.encode(payload), URL_SAFE_NO_PAD.encode(sig.to_bytes()))
    }

    fn vector() -> TokenV2 {
        verify_token(&server_key().verifying_key(), TOKEN).unwrap()
    }

    fn short_license() -> TokenV2 {
        TokenV2 { lic_until: 1_796_000_000 + 3 * DAY, ..vector() }
    }

    #[test]
    fn server_test_vector_verifies() {
        let vk = server_key().verifying_key();
        assert_eq!(
            super::super::hex_encode(vk.as_bytes()),
            "ea4a6c63e29c520abef5507b132ec5f9954776aebebe7b92421eea691446d22c"
        );
        assert_eq!(sign(PAYLOAD), TOKEN);
        let t = verify_token(&vk, TOKEN).unwrap();
        assert_eq!(t.plan, "team");
        assert_eq!(t.features, vec!["shared_inbox".to_string()]);
        assert_eq!(t.lic_until, 1_830_000_000);
        assert_eq!(t.iat, 1_796_000_000);
        assert_eq!(t.fp, FP);
        assert_eq!(t.dev, DEV);
        assert_eq!(t.nonce, "00112233445566778899aabbccddeeff");
        assert_eq!(t.seq, 17);
    }

    #[test]
    fn valid_token_on_own_device_is_team() {
        let e = entitlement_v2(&vector(), FP, &DEV, 1_796_000_000 + DAY);
        assert_eq!(e.plan, "team");
        assert_eq!(e.features, vec!["shared_inbox".to_string()]);
    }

    #[test]
    fn tampered_payload_rejected() {
        let vk = server_key().verifying_key();
        let sig = TOKEN.split('.').nth(1).unwrap();
        let forged = PAYLOAD.replace("1830000000", "1930000000");
        let token = format!("{}.{}", URL_SAFE_NO_PAD.encode(forged), sig);
        assert_eq!(verify_token(&vk, &token).err(), Some(TokenError::Signature));
        let other_key = SigningKey::from_bytes(&[9u8; 32]).verifying_key();
        assert_eq!(verify_token(&other_key, TOKEN).err(), Some(TokenError::Signature));
    }

    #[test]
    fn tampered_signature_rejected() {
        let vk = server_key().verifying_key();
        let (payload, sig) = TOKEN.split_once('.').unwrap();
        let mut bytes = URL_SAFE_NO_PAD.decode(sig).unwrap();
        bytes[10] ^= 0x01;
        let token = format!("{payload}.{}", URL_SAFE_NO_PAD.encode(&bytes));
        assert_eq!(verify_token(&vk, &token).err(), Some(TokenError::Signature));
    }

    #[test]
    fn malformed_token_rejected() {
        let vk = server_key().verifying_key();
        let (payload, sig) = TOKEN.split_once('.').unwrap();
        let short = URL_SAFE_NO_PAD.encode(&URL_SAFE_NO_PAD.decode(sig).unwrap()[..63]);
        for bad in [
            String::new(),
            payload.to_string(),
            format!("{TOKEN}."),
            format!("{payload}.{sig}.{sig}"),
            format!("{payload}.{short}"),
            format!("{payload}=.{sig}"),
            format!("{payload}.{sig}=="),
            TOKEN.replace('.', ""),
        ] {
            assert_eq!(verify_token(&vk, &bad).err(), Some(TokenError::Format), "{bad}");
        }
    }

    #[test]
    fn wrong_version_rejected() {
        let vk = server_key().verifying_key();
        let v3 = sign(&PAYLOAD.replace(r#""v":2"#, r#""v":3"#));
        assert_eq!(verify_token(&vk, &v3).err(), Some(TokenError::Version));
        let no_v = sign(&PAYLOAD.replace(r#""v":2,"#, ""));
        assert_eq!(verify_token(&vk, &no_v).err(), Some(TokenError::Version));
    }

    #[test]
    fn signed_but_malformed_payload_rejected() {
        let vk = server_key().verifying_key();
        let short_dev = STANDARD.encode([1u8; 31]);
        for payload in [
            "not json".to_string(),
            PAYLOAD.replace("AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=", &short_dev),
            PAYLOAD.replace("AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=", "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE"),
            PAYLOAD.replace(r#","seq":17"#, ""),
            PAYLOAD.replace(r#""seq":17"#, r#""seq":-1"#),
        ] {
            assert_eq!(verify_token(&vk, &sign(&payload)).err(), Some(TokenError::Payload), "{payload}");
        }
    }

    #[test]
    fn token_on_other_fingerprint_is_free() {
        let e = entitlement_v2(&vector(), "fedcba9876543210", &DEV, 1_796_000_000 + DAY);
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    #[test]
    fn token_with_other_device_key_is_free() {
        let e = entitlement_v2(&vector(), FP, &[2u8; 32], 1_796_000_000 + DAY);
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    #[test]
    fn expired_token_is_free() {
        let grace_end = 1_796_000_000 + OFFLINE_GRACE_DAYS * DAY;
        assert_eq!(entitlement_v2(&vector(), FP, &DEV, grace_end - 1).plan, "team");
        let e = entitlement_v2(&vector(), FP, &DEV, grace_end);
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    #[test]
    fn token_past_lic_until_is_free() {
        let t = short_license();
        assert_eq!(entitlement_v2(&t, FP, &DEV, t.lic_until - 1).plan, "team");
        let e = entitlement_v2(&t, FP, &DEV, t.lic_until);
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
        let open_end = TokenV2 { lic_until: 0, ..vector() };
        assert_eq!(entitlement_v2(&open_end, FP, &DEV, 1_796_000_000 + DAY).plan, "team");
    }

    #[test]
    fn non_team_plan_is_free_without_features() {
        let t = TokenV2 { plan: "free".to_string(), ..vector() };
        let e = entitlement_v2(&t, FP, &DEV, 1_796_000_000 + DAY);
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    #[test]
    fn huge_iat_does_not_overflow() {
        let t = TokenV2 { iat: i64::MAX - 10, ..vector() };
        assert_eq!(entitlement_v2(&t, FP, &DEV, 1_796_000_000 + DAY).plan, "team");
    }

    #[test]
    fn rolled_back_clock_does_not_revive_token() {
        let system_now = 1_796_000_000 + DAY;
        let last_seen = 1_796_000_000 + (OFFLINE_GRACE_DAYS + 1) * DAY;
        assert_eq!(entitlement_v2(&vector(), FP, &DEV, system_now).plan, "team");
        for t in [trusted_now(system_now, last_seen, None), trusted_now(system_now, 0, Some(last_seen))] {
            assert!(t.rolled_back);
            let e = entitlement_v2(&vector(), FP, &DEV, t.now);
            assert_eq!(e.plan, "free");
            assert!(e.features.is_empty());
        }
    }
}
