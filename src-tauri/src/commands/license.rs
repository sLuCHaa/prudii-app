use crate::credentials::seal_key;
use crate::db::Database;
use ed25519_dalek::{Signature, VerifyingKey};
use serde::{Deserialize, Serialize};
use sha2::Sha256;
use crate::license::clock::{last_seen_after_online, record_last_seen, trusted_now};
use crate::license::token::{entitlement_v2, verify_token};
use crate::license::vault::{self, VaultBackend};
use crate::license::{
    device_proof, entitlement_v1, load_device_key, parse_rfc3339, vault_or_null, DeviceProof,
    Entitlement,
};
use std::sync::OnceLock;
use std::time::Duration;
use tauri::State;

pub(super) const PB_URL: &str = "https://api.prudii.com";

/// Ed25519 public key (hex) used to verify server-signed license responses.
/// The matching PRIVATE key lives only on the license server and is never
/// shipped; a public key cannot forge signatures, so this is safe to publish.
const LICENSE_PUBLIC_KEY_HEX: &str =
    "fa2c74ad9c9fa5293ab2221fb038ae0a4e00fa870bb34fcc2d2d1d792473475f";

fn license_public_key() -> Option<VerifyingKey> {
    let bytes = hex_to_bytes(LICENSE_PUBLIC_KEY_HEX)?;
    let arr: [u8; 32] = bytes.try_into().ok()?;
    VerifyingKey::from_bytes(&arr).ok()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LicenseInfo {
    pub user_email: String,
    pub plan: String,
    pub license_key: String,
    pub valid_until: String,
    pub features: Vec<String>,
    pub last_verified: String,
    pub device_id: String,
    pub logged_in: bool,
    /// True when the user is still known locally (email cached) but the auth token
    /// is gone — it expired or was rejected by a reachable server. This is a SOFT
    /// hint only: paid features stay available under the grace period (server-signed
    /// `valid_until` + offline grace), and the UI shows a gentle "sign in again to
    /// keep your license in sync" prompt. It does NOT lock features on its own.
    #[serde(default)]
    pub session_expired: bool,
    /// The system clock is behind the last time the app saw.
    #[serde(default)]
    pub clock_warning: bool,
}

#[derive(Debug, Deserialize)]
struct PbAuthResponse {
    token: String,
    record: PbUserRecord,
}

#[derive(Debug, Deserialize)]
struct PbUserRecord {
    email: String,
}

#[derive(Deserialize)]
struct VerifyResponse {
    #[allow(dead_code)]
    valid: bool,
    plan: String,
    features: Vec<String>,
    valid_until: String,
    license_key: String,
    signature: String,
    verified_at: String,
    #[serde(default)]
    token: Option<String>,
}

#[derive(Deserialize)]
struct ActivateResponse {
    #[serde(flatten)]
    license: VerifyResponse,
    auth_token: String,
    user_email: String,
}

fn to_hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{:02x}", b)).collect()
}

/// Decode a hex string to bytes. Returns None on odd length or non-hex input.
fn hex_to_bytes(s: &str) -> Option<Vec<u8>> {
    if !s.len().is_multiple_of(2) {
        return None;
    }
    (0..s.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&s[i..i + 2], 16).ok())
        .collect()
}

fn embedded_key() -> Option<VerifyingKey> {
    let vk = license_public_key();
    if vk.is_none() {
        log::error!("[license] embedded license public key is invalid");
    }
    vk
}

/// Verify the Ed25519 signature the server produced over
/// JSON.stringify({valid: true, plan, valid_until, verified_at}).
fn verify_with_key(
    vk: &VerifyingKey,
    plan: &str,
    valid_until: &str,
    verified_at: &str,
    signature: &str,
) -> bool {
    if signature.is_empty() {
        return false;
    }

    // Byte-identical to the server's JS: JSON.stringify({valid: true, plan, valid_until, verified_at})
    let payload = format!(
        r#"{{"valid":true,"plan":"{}","valid_until":"{}","verified_at":"{}"}}"#,
        plan, valid_until, verified_at
    );

    let Some(sig_bytes) = hex_to_bytes(signature) else {
        return false;
    };
    let Ok(sig_arr) = <[u8; 64]>::try_from(sig_bytes) else {
        return false;
    };
    vk.verify_strict(payload.as_bytes(), &Signature::from_bytes(&sig_arr))
        .is_ok()
}

/// Verify a cached license's v1 signature (includes last_verified = verified_at).
/// Returns false if the cache has been tampered with.
fn verify_cache_integrity(conn: &rusqlite::Connection) -> bool {
    embedded_key().is_some_and(|vk| verify_cache_integrity_with_key(conn, &vk))
}

fn verify_cache_integrity_with_key(conn: &rusqlite::Connection, vk: &VerifyingKey) -> bool {
    type Row = (Option<String>, Option<String>, Option<String>, Option<String>, Option<String>);
    let result: Result<Row, _> = conn.query_row(
        "SELECT plan, valid_until, signature, last_verified, token_v2 FROM license_cache WHERE id = 1",
        [],
        |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?)),
    );

    match result {
        Ok((Some(plan), Some(valid_until), Some(sig), Some(last_verified), Some(token_v2))) => {
            // A device-bound token is verified by itself in decide_with_key.
            if !token_v2.is_empty() {
                return true;
            }
            if plan == "free" && sig.is_empty() {
                return true; // Free plan doesn't need a signature
            }
            verify_with_key(vk, &plan, &valid_until, &last_verified, &sig)
        }
        // NULL or unreadable values only come from a hand-edited database.
        Ok(_) => false,
        Err(rusqlite::Error::QueryReturnedNoRows) => true, // No cache yet
        Err(_) => false,
    }
}

/// Memoized: the macOS lookup spawns `ioreg` and `check_feature` runs often.
fn compute_device_id() -> String {
    static DEVICE_ID: OnceLock<String> = OnceLock::new();
    DEVICE_ID.get_or_init(compute_device_id_uncached).clone()
}

/// Get a stable device ID using SHA-256 of a platform-specific machine identifier.
/// - Windows: Registry MachineGuid
/// - macOS: IOPlatformUUID from ioreg
/// - Linux: /etc/machine-id
fn compute_device_id_uncached() -> String {
    use sha2::Digest;

    let raw_id = get_raw_machine_id();
    if raw_id.is_empty() {
        log::warn!("[license] Could not determine machine ID, using hostname fallback");
        let hostname = get_device_name();
        let salted = format!("prudii-device-v1:hostname:{}", hostname);
        let hash = Sha256::digest(salted.as_bytes());
        return to_hex(&hash)[..16].to_string();
    }

    let salted = format!("prudii-device-v1:{}", raw_id);
    let hash = Sha256::digest(salted.as_bytes());
    to_hex(&hash)[..16].to_string()
}

#[cfg(windows)]
fn get_raw_machine_id() -> String {
    use windows::core::w;
    use windows::Win32::System::Registry::{
        RegOpenKeyExW, RegQueryValueExW, HKEY_LOCAL_MACHINE, KEY_READ, REG_VALUE_TYPE,
    };

    let mut hkey = windows::Win32::System::Registry::HKEY::default();
    let result = unsafe {
        RegOpenKeyExW(
            HKEY_LOCAL_MACHINE,
            w!("SOFTWARE\\Microsoft\\Cryptography"),
            Some(0),
            KEY_READ,
            &mut hkey,
        )
    };

    if result.is_err() {
        log::warn!("[license] Failed to open registry key for MachineGuid");
        return String::new();
    }

    let mut buf = [0u16; 256];
    let mut buf_len = (buf.len() * 2) as u32;
    let mut reg_type = REG_VALUE_TYPE::default();
    let result = unsafe {
        RegQueryValueExW(
            hkey,
            w!("MachineGuid"),
            None,
            Some(&mut reg_type),
            Some(buf.as_mut_ptr() as *mut u8),
            Some(&mut buf_len),
        )
    };

    if result.is_err() {
        log::warn!("[license] Failed to read MachineGuid");
        return String::new();
    }

    String::from_utf16_lossy(&buf[..buf_len as usize / 2])
        .trim_end_matches('\0')
        .to_string()
}

/// macOS: read IOPlatformUUID via ioreg command.
#[cfg(target_os = "macos")]
fn get_raw_machine_id() -> String {
    // ioreg -rd1 -c IOPlatformExpertDevice outputs the Hardware UUID
    match std::process::Command::new("ioreg")
        .args(["-rd1", "-c", "IOPlatformExpertDevice"])
        .output()
    {
        Ok(output) => {
            let stdout = String::from_utf8_lossy(&output.stdout);
            // Parse: "IOPlatformUUID" = "XXXXXXXX-XXXX-XXXX-XXXX-XXXXXXXXXXXX"
            for line in stdout.lines() {
                if line.contains("IOPlatformUUID") {
                    if let Some(uuid) = line.split('"').nth(3) {
                        return uuid.trim().to_string();
                    }
                }
            }
            log::warn!("[license] IOPlatformUUID not found in ioreg output");
            String::new()
        }
        Err(e) => {
            log::warn!("[license] Failed to run ioreg: {}", e);
            String::new()
        }
    }
}

/// Linux: read /etc/machine-id (standard on systemd systems).
#[cfg(all(not(windows), not(target_os = "macos")))]
fn get_raw_machine_id() -> String {
    // /etc/machine-id is present on all systemd-based distros (Debian, Ubuntu, Fedora, Arch, etc.)
    match std::fs::read_to_string("/etc/machine-id") {
        Ok(id) => {
            let id = id.trim().to_string();
            if !id.is_empty() {
                return id;
            }
            log::warn!("[license] /etc/machine-id is empty");
        }
        Err(_) => {
            log::warn!("[license] /etc/machine-id not found, trying /var/lib/dbus/machine-id");
        }
    }
    // Fallback for non-systemd systems
    match std::fs::read_to_string("/var/lib/dbus/machine-id") {
        Ok(id) => id.trim().to_string(),
        Err(e) => {
            log::warn!("[license] No machine-id found: {}", e);
            String::new()
        }
    }
}

pub(super) fn get_device_name() -> String {
    if let Ok(name) = std::env::var("COMPUTERNAME") {
        return name;
    }
    if let Ok(name) = std::env::var("HOSTNAME") {
        return name;
    }
    // Fallback: run `hostname` command (works on macOS and Linux)
    if let Ok(output) = std::process::Command::new("hostname").output() {
        let name = String::from_utf8_lossy(&output.stdout).trim().to_string();
        if !name.is_empty() {
            return name;
        }
    }
    "Unknown Device".to_string()
}

/// Store PB auth token in license_cache (DPAPI on Windows, keychain vault on macOS).
pub(super) fn store_token(conn: &rusqlite::Connection, token: &str) {
    #[cfg(target_os = "macos")]
    {
        store_token_in_vault(conn, vault_or_null().as_ref(), token);
        return;
    }
    #[cfg(not(target_os = "macos"))]
    store_token_in_db(conn, token);
}

#[cfg_attr(target_os = "macos", allow(dead_code))]
fn store_token_in_db(conn: &rusqlite::Connection, token: &str) {
    let value: String;
    #[cfg(windows)]
    {
        value = crate::credentials::dpapi::encrypt(token).unwrap_or_else(|| {
            log::error!("[license] DPAPI encrypt failed for auth token");
            String::new()
        });
    }
    #[cfg(not(windows))]
    {
        value = db_token_value(crate::credentials::sealing_key().as_ref(), token);
    }

    let _ = conn.execute(
        "UPDATE license_cache SET pb_auth_token = ?1 WHERE id = 1",
        rusqlite::params![value],
    );
}

/// Read PB auth token from license_cache (DPAPI decrypted on Windows).
#[cfg_attr(target_os = "macos", allow(dead_code))]
pub(super) fn read_token(conn: &rusqlite::Connection) -> Option<String> {
    #[cfg(target_os = "macos")]
    {
        return read_token_from_vault(conn, vault_or_null().as_ref());
    }
    #[cfg(not(target_os = "macos"))]
    read_token_from_db(conn)
}

#[cfg_attr(target_os = "macos", allow(dead_code))]
fn read_token_from_db(conn: &rusqlite::Connection) -> Option<String> {
    let stored: String = conn
        .query_row(
            "SELECT pb_auth_token FROM license_cache WHERE id = 1",
            [],
            |row| row.get(0),
        )
        .ok()?;

    if stored.is_empty() {
        return None;
    }

    #[cfg(windows)]
    {
        if crate::credentials::dpapi::is_encrypted(&stored) {
            return crate::credentials::dpapi::decrypt(&stored);
        }
        // Plaintext — encrypt and update
        if let Some(encrypted) = crate::credentials::dpapi::encrypt(&stored) {
            let _ = conn.execute(
                "UPDATE license_cache SET pb_auth_token = ?1 WHERE id = 1",
                rusqlite::params![encrypted],
            );
        }
        Some(stored)
    }

    #[cfg(not(windows))]
    {
        let key = crate::credentials::sealing_key();
        if seal_key::is_sealed(&stored) {
            return open_db_token(key.as_ref(), &stored);
        }
        if let Some(sealed) = key.and_then(|k| seal_key::seal_verified(&k, seal_key::LICENSE_TOKEN_COLUMN, "1", &stored)) {
            let _ = conn.execute(
                "UPDATE license_cache SET pb_auth_token = ?1 WHERE id = 1 AND pb_auth_token = ?2",
                rusqlite::params![sealed, stored],
            );
        }
        Some(stored)
    }
}

/// Without a key from the OS secret store the token stays readable, as before.
#[cfg_attr(any(windows, target_os = "macos"), allow(dead_code))]
fn db_token_value(key: Option<&seal_key::Key>, token: &str) -> String {
    match key {
        Some(key) if !token.is_empty() => {
            seal_key::seal_verified(key, seal_key::LICENSE_TOKEN_COLUMN, "1", token).unwrap_or_else(|| {
                log::error!("[license] sealing the auth token failed");
                String::new()
            })
        }
        _ => token.to_string(),
    }
}

#[cfg_attr(any(windows, target_os = "macos"), allow(dead_code))]
fn open_db_token(key: Option<&seal_key::Key>, stored: &str) -> Option<String> {
    if seal_key::is_sealed(stored) {
        return seal_key::unseal_with(key?, seal_key::LICENSE_TOKEN_COLUMN, "1", stored);
    }
    Some(stored.to_string())
}

const VAULT_PLACEHOLDER: &str = "vault";

fn set_db_token(conn: &rusqlite::Connection, value: &str) {
    let _ = conn.execute(
        "UPDATE license_cache SET pb_auth_token = ?1 WHERE id = 1",
        rusqlite::params![value],
    );
}

#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
fn store_token_in_vault(conn: &rusqlite::Connection, vault: &dyn VaultBackend, token: &str) {
    if vault::update(vault, |d| d.auth_token = token.to_string()) {
        set_db_token(conn, VAULT_PLACEHOLDER);
    } else {
        log::error!("[license] vault write failed for auth token, keeping it in the database");
        set_db_token(conn, token);
    }
}

enum DbTokenAction {
    Keep,
    Clear,
    Placeholder,
}

/// Decides the token and the follow-up for the database column from the stored
/// value; touches only the vault, never the database.
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
fn resolve_vault_token(stored: &str, vault: &dyn VaultBackend) -> (Option<String>, DbTokenAction) {
    if stored.is_empty() {
        return (None, DbTokenAction::Keep);
    }
    if stored == VAULT_PLACEHOLDER {
        return match vault.load().map(|d| d.auth_token).filter(|t| !t.is_empty()) {
            Some(token) => (Some(token), DbTokenAction::Keep),
            // Marked as vaulted but nothing there: sign out so the user can log in again.
            None => (None, DbTokenAction::Clear),
        };
    }
    let action = if vault::update(vault, |d| d.auth_token = stored.to_string()) {
        DbTokenAction::Placeholder
    } else {
        DbTokenAction::Keep
    };
    (Some(stored.to_string()), action)
}

#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
fn apply_db_token_action(conn: &rusqlite::Connection, action: DbTokenAction) {
    match action {
        DbTokenAction::Keep => {}
        DbTokenAction::Clear => set_db_token(conn, ""),
        DbTokenAction::Placeholder => set_db_token(conn, VAULT_PLACEHOLDER),
    }
}

#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
fn stored_db_token(conn: &rusqlite::Connection) -> Option<String> {
    conn.query_row("SELECT pb_auth_token FROM license_cache WHERE id = 1", [], |row| row.get(0))
        .ok()
}

#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
fn read_token_from_vault(conn: &rusqlite::Connection, vault: &dyn VaultBackend) -> Option<String> {
    let stored = stored_db_token(conn)?;
    let (token, action) = resolve_vault_token(&stored, vault);
    apply_db_token_action(conn, action);
    token
}

/// Like `read_token`, but the keychain is touched without holding the database lock.
pub(super) fn read_token_unlocked(db: &Database) -> Option<String> {
    #[cfg(target_os = "macos")]
    {
        let stored = {
            let conn = db.lock_db();
            stored_db_token(&conn)?
        };
        let (token, action) = resolve_vault_token(&stored, vault_or_null().as_ref());
        {
            let conn = db.lock_db();
            apply_db_token_action(&conn, action);
        }
        return token;
    }
    #[cfg(not(target_os = "macos"))]
    {
        let conn = db.lock_db();
        read_token(&conn)
    }
}

/// Empties the token in the database and in the vault.
fn clear_token(conn: &rusqlite::Connection) {
    clear_token_with(conn, vault_or_null().as_ref());
}

fn clear_token_with(conn: &rusqlite::Connection, vault: &dyn VaultBackend) {
    set_db_token(conn, "");
    if vault.load().is_some_and(|d| !d.auth_token.is_empty()) {
        vault::update(vault, |d| d.auth_token.clear());
    }
}

/// Attempt to refresh the PocketBase auth token using the auth-refresh endpoint.
/// Works when the token is merely expired but the signing key is unchanged.
/// Fails (returns None) when the server's JWT secret was rotated (e.g. fresh PB install),
/// in which case re-login is the only option.
pub(super) async fn try_refresh_token(client: &reqwest::Client, old_token: &str) -> Option<String> {
    let resp = client
        .post(format!(
            "{}/api/collections/users/auth-refresh",
            PB_URL
        ))
        .header("Authorization", format!("Bearer {}", old_token))
        .timeout(std::time::Duration::from_secs(10))
        .send()
        .await
        .ok()?;

    if !resp.status().is_success() {
        log::info!(
            "[license] Token refresh returned {} — re-login required",
            resp.status()
        );
        return None;
    }

    let body: PbAuthResponse = resp.json().await.ok()?;
    log::info!("[license] Auth token refreshed successfully");
    Some(body.token)
}

struct HttpAnswer {
    status: reqwest::StatusCode,
    body: String,
}

/// A v2 request rejected as malformed or with a bad device signature is resent once as v1.
fn needs_v1_retry(status: u16, body: &str) -> bool {
    match status {
        400 => true,
        401 => serde_json::from_str::<serde_json::Value>(body)
            .ok()
            .and_then(|v| v.get("error").and_then(|e| e.as_str()).map(|e| e == "device_signature_invalid"))
            .unwrap_or(false),
        _ => false,
    }
}

fn with_device_proof(mut body: serde_json::Value, proof: Option<&DeviceProof>) -> serde_json::Value {
    if let (Some(p), Some(obj)) = (proof, body.as_object_mut()) {
        obj.insert("device_pub".into(), p.device_pub.clone().into());
        obj.insert("nonce".into(), p.nonce.clone().into());
        obj.insert("seq".into(), p.seq.into());
        obj.insert("device_sig".into(), p.device_sig.clone().into());
    }
    body
}

/// Returns the answer and the device proof it answers (None when it answers a v1 request).
async fn post_license(
    client: &reqwest::Client,
    path: &str,
    auth_token: Option<&str>,
    body: serde_json::Value,
    device_id: &str,
    timeout: Option<Duration>,
) -> Result<(HttpAnswer, Option<DeviceProof>), reqwest::Error> {
    let proof = device_proof(vault_or_null().as_ref(), device_id);
    let send = |proof: Option<&DeviceProof>| {
        let mut req = client
            .post(format!("{}{}", PB_URL, path))
            .json(&with_device_proof(body.clone(), proof));
        if let Some(tok) = auth_token {
            req = req.header("Authorization", format!("Bearer {}", tok));
        }
        if let Some(t) = timeout {
            req = req.timeout(t);
        }
        async move {
            let resp = req.send().await?;
            let status = resp.status();
            let body = resp.text().await.unwrap_or_default();
            Ok::<_, reqwest::Error>(HttpAnswer { status, body })
        }
    };

    let answer = send(proof.as_ref()).await?;
    if proof.is_some() && needs_v1_retry(answer.status.as_u16(), &answer.body) {
        log::info!("[license] device proof not accepted ({}), retrying without", answer.status.as_u16());
        return Ok((send(None).await?, None));
    }
    Ok((answer, proof))
}

async fn call_verify(
    client: &reqwest::Client,
    token: &str,
    device_id: &str,
    device_name: &str,
    timeout: Option<Duration>,
) -> Result<(HttpAnswer, Option<DeviceProof>), reqwest::Error> {
    let body = serde_json::json!({
        "device_id": device_id,
        "device_name": device_name,
    });
    post_license(client, "/api/license/verify", Some(token), body, device_id, timeout).await
}

/// Authenticated JSON call to the license server. `Ok(None)` when nobody is
/// logged in; a 401 gets one token refresh, a second 401 clears the token so
/// the UI shows the re-login hint (same rule as `verify_license`).
pub(super) async fn pb_request(
    db: &State<'_, Database>,
    method: reqwest::Method,
    path: &str,
    body: Option<serde_json::Value>,
) -> Result<Option<serde_json::Value>, String> {
    let token = read_token_unlocked(db);
    let Some(token) = token else {
        return Ok(None);
    };

    let client = reqwest::Client::new();
    let send = |tok: String| {
        let mut req = client
            .request(method.clone(), format!("{}{}", PB_URL, path))
            .header("Authorization", format!("Bearer {}", tok))
            .timeout(std::time::Duration::from_secs(15));
        if let Some(ref b) = body {
            req = req.json(b);
        }
        req.send()
    };

    let mut resp = send(token.clone())
        .await
        .map_err(|e| format!("Connection failed: {}", e))?;
    if resp.status().as_u16() == 401 {
        if let Some(new_token) = try_refresh_token(&client, &token).await {
            {
                let conn = db.lock_db();
                store_token(&conn, &new_token);
            }
            resp = send(new_token)
                .await
                .map_err(|e| format!("Connection failed: {}", e))?;
        }
    }

    let status = resp.status();
    if status.as_u16() == 401 {
        let conn = db.lock_db();
        clear_token(&conn);
        return Err("Session expired. Please log in again.".to_string());
    }
    let value: serde_json::Value = resp.json().await.unwrap_or(serde_json::Value::Null);
    if !status.is_success() {
        let msg = value
            .get("error")
            .and_then(|v| v.as_str())
            .unwrap_or("Request failed");
        return Err(format!("{} ({})", msg, status.as_u16()));
    }
    Ok(Some(value))
}

/// Everything an individual needs is free; a license only adds team functions.
const FREE_FEATURES: &[&str] = &[
    "basic_email", "search", "backup", "tracker_blocker", "unlimited_accounts",
    "ai_replies", "ai_summaries", "rules_filters", "snooze", "undo_send_config",
    "templates", "send_later",
];

fn feature_enabled(licensed: &[String], feature: &str) -> bool {
    FREE_FEATURES.contains(&feature) || licensed.iter().any(|f| f == feature)
}

/// Premium was folded into Free, so a cached legacy plan must not read as paid.
fn effective_plan(plan: &str) -> &'static str {
    if plan == "team" { "team" } else { "free" }
}

fn read_cache(conn: &rusqlite::Connection) -> LicenseInfo {
    conn.query_row(
        "SELECT user_email, plan, license_key, valid_until, features, last_verified, device_id, COALESCE(pb_auth_token, '') FROM license_cache WHERE id = 1",
        [],
        |row| {
            let features_json: String = row.get(4)?;
            let features: Vec<String> = serde_json::from_str(&features_json).unwrap_or_default();
            let user_email: String = row.get(0)?;
            let token: String = row.get(7)?;
            let logged_in = !user_email.is_empty();
            Ok(LicenseInfo {
                logged_in,
                // Still know the user but the token is gone → session expired (401).
                session_expired: logged_in && token.is_empty(),
                user_email,
                plan: effective_plan(&row.get::<_, String>(1)?).to_string(),
                license_key: row.get(2)?,
                valid_until: row.get(3)?,
                features,
                last_verified: row.get(5)?,
                device_id: row.get(6)?,
                clock_warning: false,
            })
        },
    )
    .unwrap_or(LicenseInfo {
        user_email: String::new(),
        plan: "free".to_string(),
        license_key: String::new(),
        valid_until: String::new(),
        features: vec![],
        last_verified: String::new(),
        device_id: String::new(),
        logged_in: false,
        session_expired: false,
        clock_warning: false,
    })
}

/// Update license cache after a successful verify/activate.
/// `verified_at` comes from the server response (part of the HMAC signature).
fn update_cache(
    conn: &rusqlite::Connection,
    email: &str,
    plan: &str,
    key: &str,
    valid_until: &str,
    features: &[String],
    signature: &str,
    verified_at: &str,
    device_id: &str,
    token_v2: &str,
) {
    let features_json = serde_json::to_string(features).unwrap_or_else(|_| "[]".to_string());

    let _ = conn.execute(
        "UPDATE license_cache SET user_email = ?1, plan = ?2, license_key = ?3, valid_until = ?4, features = ?5, signature = ?6, last_verified = ?7, device_id = ?8, token_v2 = ?9 WHERE id = 1",
        rusqlite::params![email, plan, key, valid_until, features_json, signature, verified_at, device_id, token_v2],
    );
}

/// Downgrade cache to free (keep email + device so user stays logged in).
fn downgrade_to_free(conn: &rusqlite::Connection) {
    let _ = conn.execute(
        "UPDATE license_cache SET plan = 'free', license_key = '', valid_until = '', features = '[]', signature = '' WHERE id = 1",
        [],
    );
}

fn system_now() -> i64 {
    chrono::Utc::now().timestamp()
}

fn read_db_last_seen(conn: &rusqlite::Connection) -> i64 {
    conn.query_row("SELECT last_seen FROM license_cache WHERE id = 1", [], |r| r.get(0))
        .unwrap_or(0)
}

fn free_entitlement() -> Entitlement {
    Entitlement { plan: "free", features: Vec::new() }
}

/// None when the column is NULL or unreadable, which the offline decision treats as tampering.
fn read_token_v2(conn: &rusqlite::Connection) -> Option<String> {
    match conn.query_row("SELECT token_v2 FROM license_cache WHERE id = 1", [], |r| {
        r.get::<_, Option<String>>(0)
    }) {
        Ok(token) => token,
        Err(rusqlite::Error::QueryReturnedNoRows) => Some(String::new()),
        Err(_) => None,
    }
}

/// Offline decision. A stored device-bound token is the only source when present;
/// otherwise the signed v1 cache applies.
fn decide_with_key(
    conn: &rusqlite::Connection,
    vault: &dyn VaultBackend,
    vk: &VerifyingKey,
    own_fp: &str,
    system_now: i64,
) -> (Entitlement, bool) {
    let info = read_cache(conn);
    let trusted = trusted_now(
        system_now,
        read_db_last_seen(conn),
        vault.load().map(|d| d.last_seen),
    );
    record_last_seen(conn, vault, trusted.now, false);
    // Old builds never cleared token_v2 on logout, so nobody logged in means free.
    if info.user_email.is_empty() {
        return (free_entitlement(), trusted.rolled_back);
    }
    let ent = match read_token_v2(conn) {
        None => free_entitlement(),
        Some(token_v2) if !token_v2.is_empty() => {
            match (verify_token(vk, &token_v2), load_device_key(vault)) {
                (Ok(t), Some(key)) => {
                    entitlement_v2(&t, own_fp, &key.verifying_key().to_bytes(), trusted.now)
                }
                _ => free_entitlement(),
            }
        }
        Some(_) if verify_cache_integrity_with_key(conn, vk) => entitlement_v1(
            &info.plan,
            &info.features,
            &info.valid_until,
            &info.last_verified,
            trusted.now,
        ),
        Some(_) => free_entitlement(),
    };
    (ent, trusted.rolled_back)
}

fn decide(conn: &rusqlite::Connection, vault: &dyn VaultBackend, system_now: i64) -> (Entitlement, bool) {
    match embedded_key() {
        Some(vk) => decide_with_key(conn, vault, &vk, &compute_device_id(), system_now),
        None => (free_entitlement(), false),
    }
}

/// Applies the offline grace and clock rules to the cached license.
/// `session_expired` (a dead auth token) is deliberately not a reason to lock
/// features; it is only a soft re-authentication hint for the UI.
fn resolve_license(
    conn: &rusqlite::Connection,
    vault: &dyn VaultBackend,
    system_now: i64,
) -> LicenseInfo {
    let info = read_cache(conn);
    let (ent, clock_warning) = decide(conn, vault, system_now);
    LicenseInfo {
        plan: ent.plan.to_string(),
        features: ent.features,
        clock_warning,
        ..info
    }
}

fn feature_allowed(
    conn: &rusqlite::Connection,
    vault: &dyn VaultBackend,
    feature: &str,
    system_now: i64,
) -> bool {
    feature_enabled(&decide(conn, vault, system_now).0.features, feature)
}

fn note_online_success(conn: &rusqlite::Connection, vault: &dyn VaultBackend, server_time: i64, system_now: i64) {
    record_last_seen(conn, vault, last_seen_after_online(server_time, system_now), true);
}

/// Checks a verify/activate answer and writes it to the cache. False (nothing written)
/// when the v1 signature or the device-bound token does not hold.
fn apply_verify_response_with_key(
    conn: &rusqlite::Connection,
    vault: &dyn VaultBackend,
    vk: &VerifyingKey,
    email: &str,
    device_id: &str,
    resp: &VerifyResponse,
    sent: Option<&DeviceProof>,
    system_now: i64,
) -> bool {
    if resp.plan != "free"
        && !verify_with_key(vk, &resp.plan, &resp.valid_until, &resp.verified_at, &resp.signature)
    {
        return false;
    }
    let token = resp.token.as_deref().filter(|t| !t.is_empty());
    if let (Some(raw), Some(sent)) = (token, sent) {
        let Ok(t) = verify_token(vk, raw) else {
            return false;
        };
        if t.nonce != sent.nonce || t.fp != device_id || t.dev != sent.dev {
            return false;
        }
        update_cache(
            conn,
            email,
            &resp.plan,
            &resp.license_key,
            &resp.valid_until,
            &resp.features,
            "",
            &resp.verified_at,
            device_id,
            raw,
        );
        // Free tokens carry seq 0 and must not reset the counter.
        if t.plan != "free" {
            vault::update(vault, |d| d.seq = t.seq);
        }
        note_online_success(conn, vault, t.iat, system_now);
        return true;
    }
    update_cache(
        conn,
        email,
        &resp.plan,
        &resp.license_key,
        &resp.valid_until,
        &resp.features,
        &resp.signature,
        &resp.verified_at,
        device_id,
        "",
    );
    let server_time = parse_rfc3339(&resp.verified_at).unwrap_or(system_now);
    note_online_success(conn, vault, server_time, system_now);
    true
}

fn apply_verify_response(
    conn: &rusqlite::Connection,
    vault: &dyn VaultBackend,
    email: &str,
    device_id: &str,
    resp: &VerifyResponse,
    sent: Option<&DeviceProof>,
) -> bool {
    embedded_key().is_some_and(|vk| {
        apply_verify_response_with_key(conn, vault, &vk, email, device_id, resp, sent, system_now())
    })
}

#[tauri::command]
pub async fn license_login(
    db: State<'_, Database>,
    email: String,
    password: String,
) -> Result<LicenseInfo, String> {
    let device_id = compute_device_id();
    let device_name = get_device_name();

    let client = reqwest::Client::new();
    let auth_resp = client
        .post(format!(
            "{}/api/collections/users/auth-with-password",
            PB_URL
        ))
        .json(&serde_json::json!({
            "identity": email,
            "password": password,
        }))
        .send()
        .await
        .map_err(|e| format!("Connection failed: {}", e))?;

    if !auth_resp.status().is_success() {
        let status = auth_resp.status();
        let body = auth_resp.text().await.unwrap_or_default();
        return Err(format!("Login failed ({}): {}", status, body));
    }

    let auth: PbAuthResponse = auth_resp
        .json()
        .await
        .map_err(|e| format!("Invalid response: {}", e))?;

    {
        let conn = db.lock_db();
        store_token(&conn, &auth.token);
    }

    let (answer, sent) = call_verify(&client, &auth.token, &device_id, &device_name, None)
        .await
        .map_err(|e| format!("Verify failed: {}", e))?;

    if !answer.status.is_success() {
        // Login succeeded but no license — store as free user
        let conn = db.lock_db();
        update_cache(
            &conn,
            &auth.record.email,
            "free",
            "",
            "",
            &[],
            "",
            "",
            &device_id,
            "",
        );
        return Ok(read_cache(&conn));
    }

    let verify: VerifyResponse = serde_json::from_str(&answer.body)
        .map_err(|e| format!("Invalid verify response: {}", e))?;

    let conn = db.lock_db();
    let vault = vault_or_null();
    if !apply_verify_response(&conn, vault.as_ref(), &auth.record.email, &device_id, &verify, sent.as_ref()) {
        log::error!("[license] signature mismatch — possible tampering");
        return Err("License verification failed: invalid signature".to_string());
    }

    Ok(resolve_license(&conn, vault.as_ref(), system_now()))
}

#[tauri::command(async)]
pub fn license_logout(db: State<'_, Database>) -> Result<(), String> {
    super::catch_panic(|| {
        let conn = db.lock_db();
        let _ = conn.execute(
            "UPDATE license_cache SET user_email = '', plan = 'free', license_key = '', valid_until = '', features = '[]', signature = '', last_verified = '', device_id = '', token_v2 = '' WHERE id = 1",
            [],
        );
        clear_token(&conn);
        Ok(())
    })
}

#[tauri::command(async)]
pub fn get_license_info(db: State<'_, Database>) -> Result<LicenseInfo, String> {
    super::catch_panic(|| {
        let conn = db.lock_db();

        if !verify_cache_integrity(&conn) {
            log::error!("[license] Cache integrity check failed — resetting to free");
            downgrade_to_free(&conn);
        }

        Ok(resolve_license(&conn, vault_or_null().as_ref(), system_now()))
    })
}

#[tauri::command]
pub async fn verify_license(db: State<'_, Database>) -> Result<LicenseInfo, String> {
    let device_id = compute_device_id();
    let device_name = get_device_name();

    let token = read_token_unlocked(&db);

    let Some(token) = token else {
        return Err("Not logged in".to_string());
    };

    let client = reqwest::Client::new();
    let (mut answer, mut sent) = call_verify(&client, &token, &device_id, &device_name, None)
        .await
        .map_err(|e| format!("Verify failed: {}", e))?;

    // On 401, try a single auth-refresh + retry before giving up.
    if answer.status.as_u16() == 401 {
        if let Some(new_token) = try_refresh_token(&client, &token).await {
            {
                let conn = db.lock_db();
                store_token(&conn, &new_token);
            }
            (answer, sent) = call_verify(&client, &new_token, &device_id, &device_name, None)
                .await
                .map_err(|e| format!("Verify failed: {}", e))?;
        }
    }

    if !answer.status.is_success() {
        let status = answer.status;
        let body = answer.body;
        if status.as_u16() == 401 {
            let conn = db.lock_db();
            clear_token(&conn);
            // Clear the dead token so the UI shows a soft re-auth hint, but do NOT
            // downgrade: the signed cache still governs entitlement via the grace
            // period (valid_until + offline grace). Return an error so the manual
            // "Verify" action gives the user clear feedback that re-login is needed.
            return Err("Session expired. Please log in again.".to_string());
        }
        return Err(format!("Verify failed ({}): {}", status, body));
    }

    let verify: VerifyResponse = serde_json::from_str(&answer.body)
        .map_err(|e| format!("Invalid response: {}", e))?;

    let conn = db.lock_db();
    let email: String = conn
        .query_row(
            "SELECT user_email FROM license_cache WHERE id = 1",
            [],
            |row| row.get(0),
        )
        .unwrap_or_default();

    let vault = vault_or_null();
    if !apply_verify_response(&conn, vault.as_ref(), &email, &device_id, &verify, sent.as_ref()) {
        log::error!("[license] signature mismatch on verify");
        return Err("License verification failed: invalid signature".to_string());
    }

    Ok(resolve_license(&conn, vault.as_ref(), system_now()))
}

/// Startup license check: applies grace period, re-verifies if stale (>7 days).
/// Never fails — returns best-effort LicenseInfo.
#[tauri::command]
pub async fn check_license_startup(db: State<'_, Database>) -> Result<LicenseInfo, String> {
    let info = {
        let conn = db.lock_db();

        if !verify_cache_integrity(&conn) {
            log::error!("[license] Cache tampered — resetting to free");
            downgrade_to_free(&conn);
        }

        read_cache(&conn)
    };

    if !info.logged_in {
        return Ok(info);
    }

    // Always attempt one online verification when logged in, so a server-side
    // token invalidation (e.g. a PocketBase update rotating the JWT secret) is
    // detected on the next app start instead of only after a staleness window.
    // Offline/network errors fall through to the cached grace period below.
    {
        log::info!("[license] Verifying license/session online");
        let device_id = compute_device_id();
        let device_name = get_device_name();

        let token = read_token_unlocked(&db);

        if let Some(token) = token {
            let client = reqwest::Client::new();
            // The token that ultimately talked to the server successfully. Tracked
            // so we can proactively roll its window forward on success (below).
            let mut active_token = token.clone();
            let mut refreshed_during_retry = false;
            let timeout = Some(Duration::from_secs(10));
            let mut startup_resp = call_verify(&client, &token, &device_id, &device_name, timeout).await;

            // On 401, try a single auth-refresh + retry before giving up.
            if let Ok((ref r, _)) = startup_resp {
                if r.status.as_u16() == 401 {
                    if let Some(new_token) = try_refresh_token(&client, &token).await {
                        {
                            let conn = db.lock_db();
                            store_token(&conn, &new_token);
                        }
                        active_token = new_token.clone();
                        refreshed_during_retry = true;
                        startup_resp =
                            call_verify(&client, &new_token, &device_id, &device_name, timeout).await;
                    }
                }
            }

            match startup_resp {
                Ok((answer, sent)) if answer.status.is_success() => {
                    if let Ok(verify) = serde_json::from_str::<VerifyResponse>(&answer.body) {
                        let accepted = {
                            let conn = db.lock_db();
                            let vault = vault_or_null();
                            apply_verify_response(
                                &conn,
                                vault.as_ref(),
                                &info.user_email,
                                &device_id,
                                &verify,
                                sent.as_ref(),
                            )
                        };
                        if accepted {
                            // Proactively roll the auth-token window forward while it
                            // is still valid, so a regularly-active user never hits
                            // token expiry. auth-refresh needs a live token — which we
                            // have, verify just passed. Skip if we already minted a
                            // fresh token during the 401 retry above.
                            if !refreshed_during_retry {
                                if let Some(rolled) = try_refresh_token(&client, &active_token).await {
                                    let conn = db.lock_db();
                                    store_token(&conn, &rolled);
                                }
                            }
                            let conn = db.lock_db();
                            log::info!("[license] Online verification succeeded: plan={}", verify.plan);
                            return Ok(resolve_license(&conn, vault_or_null().as_ref(), system_now()));
                        }
                        log::warn!("[license] Online answer failed verification — using cached license");
                    }
                }
                Ok((answer, _)) if answer.status.as_u16() == 401 => {
                    // Token is dead (expired, or JWT secret rotated after a PB update)
                    // and refresh could not salvage it. This is NOT grounds to lock the
                    // user out: the cached license is signed and still governs
                    // entitlement via its own valid_until + offline grace.
                    // Clear the dead token (so read_cache reports session_expired = a
                    // soft "re-authenticate" hint) but keep the signed cache and ride
                    // the grace period instead of downgrading to free.
                    {
                        let conn = db.lock_db();
                        clear_token(&conn);
                    }
                    let graced = {
                        let conn = db.lock_db();
                        resolve_license(&conn, vault_or_null().as_ref(), system_now())
                    };
                    log::info!("[license] Auth token expired/rejected — riding grace period on signed cache (re-auth prompt shown)");
                    return Ok(graced);
                }
                _ => {
                    log::info!("[license] Offline — using cached license with grace period");
                }
            }
        }
    }

    let conn = db.lock_db();
    Ok(resolve_license(&conn, vault_or_null().as_ref(), system_now()))
}

#[tauri::command]
pub async fn activate_license_key(
    db: State<'_, Database>,
    key: String,
    email: String,
) -> Result<LicenseInfo, String> {
    let device_id = compute_device_id();
    let device_name = get_device_name();

    let client = reqwest::Client::new();
    let body = serde_json::json!({
        "key": key,
        "email": email,
        "device_id": device_id,
        "device_name": device_name,
    });
    let (answer, sent) = post_license(&client, "/api/license/activate", None, body, &device_id, None)
        .await
        .map_err(|e| format!("Activation failed: {}", e))?;

    if !answer.status.is_success() {
        return Err(format!("Activation failed: {}", answer.body));
    }

    let activate: ActivateResponse = serde_json::from_str(&answer.body)
        .map_err(|e| format!("Invalid response: {}", e))?;

    let conn = db.lock_db();
    let vault = vault_or_null();
    if !apply_verify_response(
        &conn,
        vault.as_ref(),
        &activate.user_email,
        &device_id,
        &activate.license,
        sent.as_ref(),
    ) {
        return Err("Activation failed: invalid signature".to_string());
    }
    store_token(&conn, &activate.auth_token);

    Ok(resolve_license(&conn, vault.as_ref(), system_now()))
}

#[tauri::command(async)]
pub fn check_feature(db: State<'_, Database>, feature: String) -> Result<bool, String> {
    super::catch_panic(|| {
        let conn = db.lock_db();
        Ok(feature_allowed(&conn, vault_or_null().as_ref(), &feature, system_now()))
    })
}

#[tauri::command(async)]
pub fn get_device_id() -> Result<String, String> {
    Ok(compute_device_id())
}

#[cfg(test)]
mod tests {
    use super::*;
    use ed25519_dalek::{Signer, SigningKey};

    #[test]
    fn hex_to_bytes_roundtrips_and_rejects_bad_input() {
        assert_eq!(
            hex_to_bytes(&to_hex(&[0x00, 0x0f, 0xa0, 0xff])).unwrap(),
            vec![0x00, 0x0f, 0xa0, 0xff]
        );
        assert!(hex_to_bytes("abc").is_none()); // odd length
        assert!(hex_to_bytes("zz").is_none()); // non-hex chars
    }

    #[test]
    fn valid_ed25519_signature_verifies_and_tampering_is_rejected() {
        let sk = SigningKey::from_bytes(&[42u8; 32]);
        let vk = sk.verifying_key();

        let (plan, valid_until, verified_at) =
            ("pro", "2030-01-01T00:00:00Z", "2026-07-05T00:00:00Z");
        let payload = format!(
            r#"{{"valid":true,"plan":"{}","valid_until":"{}","verified_at":"{}"}}"#,
            plan, valid_until, verified_at
        );
        let sig_hex = to_hex(&sk.sign(payload.as_bytes()).to_bytes());

        // Genuine signature verifies.
        assert!(verify_with_key(&vk, plan, valid_until, verified_at, &sig_hex));
        // Any tampered field breaks it.
        assert!(!verify_with_key(&vk, "enterprise", valid_until, verified_at, &sig_hex));
        // A different key cannot verify it.
        let other = SigningKey::from_bytes(&[7u8; 32]).verifying_key();
        assert!(!verify_with_key(&other, plan, valid_until, verified_at, &sig_hex));
        // Malformed / empty signatures are rejected, never panic.
        assert!(!verify_with_key(&vk, plan, valid_until, verified_at, "deadbeef"));
        assert!(!verify_with_key(&vk, plan, valid_until, verified_at, ""));
    }

    #[test]
    fn free_features_need_no_license() {
        assert!(feature_enabled(&[], "rules_filters"));
        assert!(feature_enabled(&[], "unlimited_accounts"));
        assert!(!feature_enabled(&[], "shared_inbox"));
        assert!(feature_enabled(&["shared_inbox".to_string()], "shared_inbox"));
    }

    #[test]
    fn check_feature_rejects_injected_feature_on_free_cache() {
        let conn = rusqlite::Connection::open_in_memory().unwrap();
        conn.execute_batch(
            "CREATE TABLE license_cache (
                id INTEGER PRIMARY KEY, user_email TEXT NOT NULL DEFAULT '',
                plan TEXT NOT NULL DEFAULT 'free', license_key TEXT NOT NULL DEFAULT '',
                valid_until TEXT NOT NULL DEFAULT '', features TEXT NOT NULL DEFAULT '[]',
                signature TEXT NOT NULL DEFAULT '', last_verified TEXT NOT NULL DEFAULT '',
                device_id TEXT NOT NULL DEFAULT '', pb_auth_token TEXT NOT NULL DEFAULT '',
                last_seen INTEGER NOT NULL DEFAULT 0, token_v2 TEXT NOT NULL DEFAULT ''
            );
            INSERT INTO license_cache (id, plan, signature, features)
            VALUES (1, 'free', '', '[\"shared_inbox\"]');",
        )
        .unwrap();
        let vault = crate::license::vault_or_null();
        assert!(!feature_allowed(&conn, vault.as_ref(), "shared_inbox", 1_800_000_000));
        assert!(feature_allowed(&conn, vault.as_ref(), "search", 1_800_000_000));
    }

    #[test]
    fn only_team_survives_as_a_plan() {
        assert_eq!(effective_plan("team"), "team");
        assert_eq!(effective_plan("premium"), "free");
        assert_eq!(effective_plan("free"), "free");
        assert_eq!(effective_plan(""), "free");
    }

    use crate::license::vault::{MemoryVault, VaultData};
    use crate::license::{DeviceProof, Entitlement, OFFLINE_GRACE_DAYS};
    use base64::engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD};
    use base64::Engine;

    const FP: &str = "0123456789abcdef";
    const EMAIL: &str = "anna.weber@studio-halde.example";
    const VERIFIED: &str = "2026-12-01T00:00:00Z";
    const VALID_UNTIL: &str = "2030-01-01T00:00:00Z";
    fn random_nonce() -> String {
        let bytes: [u8; 16] = ring::rand::generate(&ring::rand::SystemRandom::new()).unwrap().expose();
        bytes.iter().map(|b| format!("{b:02x}")).collect()
    }

    fn nonce() -> &'static str {
        static N: std::sync::OnceLock<String> = std::sync::OnceLock::new();
        N.get_or_init(random_nonce)
    }
    const DAY: i64 = 86400;

    fn server_key() -> SigningKey {
        SigningKey::from_bytes(&[7u8; 32])
    }

    fn vk() -> VerifyingKey {
        server_key().verifying_key()
    }

    fn device_pub() -> [u8; 32] {
        SigningKey::from_bytes(&[9u8; 32]).verifying_key().to_bytes()
    }

    fn verified_ts() -> i64 {
        parse_rfc3339(VERIFIED).unwrap()
    }

    fn feats() -> Vec<String> {
        vec!["shared_inbox".to_string()]
    }

    fn cache_db() -> rusqlite::Connection {
        let conn = rusqlite::Connection::open_in_memory().unwrap();
        conn.execute_batch(
            "CREATE TABLE license_cache (
                id INTEGER PRIMARY KEY CHECK (id = 1), user_email TEXT NOT NULL DEFAULT '',
                plan TEXT NOT NULL DEFAULT 'free', license_key TEXT NOT NULL DEFAULT '',
                valid_until TEXT NOT NULL DEFAULT '', features TEXT NOT NULL DEFAULT '[]',
                signature TEXT NOT NULL DEFAULT '', last_verified TEXT NOT NULL DEFAULT '',
                device_id TEXT NOT NULL DEFAULT '', pb_auth_token TEXT NOT NULL DEFAULT '',
                last_seen INTEGER NOT NULL DEFAULT 0, token_v2 TEXT NOT NULL DEFAULT ''
            );
            INSERT INTO license_cache (id) VALUES (1);",
        )
        .unwrap();
        conn
    }

    fn device_vault(seq: u64) -> MemoryVault {
        MemoryVault(std::sync::Mutex::new(Some(VaultData {
            device_sk_hex: "09".repeat(32),
            seq,
            ..Default::default()
        })))
    }

    fn v1_sig(plan: &str) -> String {
        let payload = format!(
            r#"{{"valid":true,"plan":"{plan}","valid_until":"{VALID_UNTIL}","verified_at":"{VERIFIED}"}}"#
        );
        to_hex(&server_key().sign(payload.as_bytes()).to_bytes())
    }

    fn token(plan: &str, fp: &str, dev: &[u8; 32], nonce: &str, seq: u64) -> String {
        let features: Vec<String> = if plan == "team" { feats() } else { Vec::new() };
        let payload = serde_json::json!({
            "v": 2, "plan": plan, "features": features, "lic_until": 0,
            "iat": verified_ts(), "fp": fp, "dev": STANDARD.encode(dev),
            "nonce": nonce, "seq": seq,
        })
        .to_string();
        let sig = server_key().sign(payload.as_bytes());
        format!("{}.{}", URL_SAFE_NO_PAD.encode(&payload), URL_SAFE_NO_PAD.encode(sig.to_bytes()))
    }

    fn own_token(plan: &str, seq: u64) -> String {
        token(plan, FP, &device_pub(), nonce(), seq)
    }

    fn response(plan: &str, token: Option<String>) -> VerifyResponse {
        let team = plan == "team";
        VerifyResponse {
            valid: true,
            plan: plan.to_string(),
            features: if team { feats() } else { Vec::new() },
            valid_until: if team { VALID_UNTIL.to_string() } else { String::new() },
            license_key: if team { "KEY-EXAMPLE-0001".to_string() } else { String::new() },
            signature: if team { v1_sig(plan) } else { String::new() },
            verified_at: VERIFIED.to_string(),
            token,
        }
    }

    fn sent(nonce: &str, dev: [u8; 32]) -> DeviceProof {
        DeviceProof {
            device_pub: String::new(),
            nonce: nonce.to_string(),
            seq: 0,
            device_sig: String::new(),
            dev,
        }
    }

    fn apply(conn: &rusqlite::Connection, vault: &MemoryVault, resp: &VerifyResponse, now: i64) -> bool {
        apply_verify_response_with_key(conn, vault, &vk(), EMAIL, FP, resp, Some(&sent(nonce(), device_pub())), now)
    }

    fn column(conn: &rusqlite::Connection, name: &str) -> String {
        conn.query_row(&format!("SELECT {name} FROM license_cache WHERE id = 1"), [], |r| r.get(0))
            .unwrap()
    }

    fn decide_at(conn: &rusqlite::Connection, vault: &MemoryVault, now: i64) -> Entitlement {
        decide_with_key(conn, vault, &vk(), FP, now).0
    }

    fn seed_v1_team(conn: &rusqlite::Connection) {
        update_cache(conn, EMAIL, "team", "KEY-EXAMPLE-0001", VALID_UNTIL, &feats(), &v1_sig("team"), VERIFIED, FP, "");
    }

    fn seed_v2_team(conn: &rusqlite::Connection) {
        update_cache(conn, EMAIL, "team", "KEY-EXAMPLE-0001", VALID_UNTIL, &feats(), "", VERIFIED, FP, &own_token("team", 1));
    }

    #[test]
    fn legacy_v1_cache_honoured_within_grace() {
        let conn = cache_db();
        seed_v1_team(&conn);
        let (e, clock_warning) = decide_with_key(&conn, &device_vault(0), &vk(), FP, verified_ts() + DAY);
        assert_eq!(e.plan, "team");
        assert_eq!(e.features, feats());
        assert!(!clock_warning);
    }

    #[test]
    fn legacy_v1_cache_expires_after_grace() {
        let conn = cache_db();
        seed_v1_team(&conn);
        let e = decide_at(&conn, &device_vault(0), verified_ts() + OFFLINE_GRACE_DAYS * DAY);
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    #[test]
    fn v2_token_overrides_legacy_fields() {
        let conn = cache_db();
        seed_v1_team(&conn);
        conn.execute("UPDATE license_cache SET token_v2 = ?1 WHERE id = 1", [own_token("free", 0)])
            .unwrap();
        let e = decide_at(&conn, &device_vault(0), verified_ts() + DAY);
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    #[test]
    fn copied_v2_token_without_device_key_is_free() {
        let conn = cache_db();
        seed_v2_team(&conn);
        let empty = MemoryVault(std::sync::Mutex::new(None));
        assert_eq!(decide_at(&conn, &empty, verified_ts() + DAY).plan, "free");
        let foreign = MemoryVault(std::sync::Mutex::new(Some(VaultData {
            device_sk_hex: "05".repeat(32),
            ..Default::default()
        })));
        assert_eq!(decide_at(&conn, &foreign, verified_ts() + DAY).plan, "free");
        let (e, _) = decide_with_key(&conn, &device_vault(0), &vk(), "fedcba9876543210", verified_ts() + DAY);
        assert_eq!(e.plan, "free");
        assert_eq!(decide_at(&conn, &device_vault(0), verified_ts() + DAY).plan, "team");
    }

    #[test]
    fn missing_device_key_is_not_entitled_until_online() {
        let conn = cache_db();
        seed_v2_team(&conn);
        let vault = MemoryVault(std::sync::Mutex::new(Some(VaultData {
            last_seen: verified_ts(),
            ..Default::default()
        })));
        assert_eq!(decide_at(&conn, &vault, verified_ts() + DAY).plan, "free");
        assert!(crate::license::load_device_key(&vault).is_none());

        let key = crate::license::device_key(&vault).unwrap();
        let dev = key.verifying_key().to_bytes();
        let resp = response("team", Some(token("team", FP, &dev, nonce(), 1)));
        assert!(apply_verify_response_with_key(
            &conn, &vault, &vk(), EMAIL, FP, &resp, Some(&sent(nonce(), dev)), verified_ts()
        ));
        assert_eq!(decide_at(&conn, &vault, verified_ts() + DAY).plan, "team");
    }

    #[test]
    fn response_without_token_uses_v1_path() {
        let conn = cache_db();
        seed_v2_team(&conn);
        let vault = device_vault(3);
        let resp = response("team", None);
        assert!(apply(&conn, &vault, &resp, verified_ts()));
        assert_eq!(column(&conn, "signature"), resp.signature);
        assert_eq!(column(&conn, "token_v2"), "");
        assert_eq!(column(&conn, "plan"), "team");
        assert_eq!(column(&conn, "user_email"), EMAIL);
        assert_eq!(vault.load().unwrap().seq, 3);
        assert!(verify_cache_integrity_with_key(&conn, &vk()));
        let e = decide_at(&conn, &vault, verified_ts() + DAY);
        assert_eq!(e.plan, "team");
        assert_eq!(e.features, feats());
    }

    #[test]
    fn response_with_foreign_nonce_rejected() {
        let conn = cache_db();
        let vault = device_vault(4);
        let foreign = loop {
            let n = random_nonce();
            if n != nonce() {
                break n;
            }
        };
        let replay = token("team", FP, &device_pub(), &foreign, 5);
        assert!(!apply(&conn, &vault, &response("team", Some(replay)), verified_ts()));
        assert_eq!(column(&conn, "plan"), "free");
        assert_eq!(column(&conn, "token_v2"), "");
        assert_eq!(column(&conn, "user_email"), "");
        assert_eq!(vault.load().unwrap().seq, 4);
        assert_eq!(decide_at(&conn, &vault, verified_ts() + DAY).plan, "free");
    }

    #[test]
    fn response_with_foreign_fingerprint_rejected() {
        let conn = cache_db();
        let vault = device_vault(4);
        for foreign in [
            token("team", "fedcba9876543210", &device_pub(), nonce(), 5),
            token("team", FP, &[2u8; 32], nonce(), 5),
            format!("{}x", own_token("team", 5)),
        ] {
            assert!(!apply(&conn, &vault, &response("team", Some(foreign)), verified_ts()));
            assert_eq!(column(&conn, "plan"), "free");
            assert_eq!(column(&conn, "token_v2"), "");
            assert_eq!(vault.load().unwrap().seq, 4);
        }
    }

    #[test]
    fn valid_token_response_stores_token_and_seq() {
        let conn = cache_db();
        let vault = device_vault(4);
        let tok = own_token("team", 5);
        assert!(apply(&conn, &vault, &response("team", Some(tok.clone())), verified_ts() + 2 * DAY));
        assert_eq!(column(&conn, "token_v2"), tok);
        assert_eq!(column(&conn, "signature"), "");
        assert_eq!(column(&conn, "plan"), "team");
        assert_eq!(column(&conn, "user_email"), EMAIL);
        assert_eq!(column(&conn, "device_id"), FP);
        let data = vault.load().unwrap();
        assert_eq!(data.seq, 5);
        assert_eq!(data.last_seen, verified_ts());
        assert_eq!(read_db_last_seen(&conn), verified_ts());
        assert!(verify_cache_integrity_with_key(&conn, &vk()));
        let e = decide_at(&conn, &vault, verified_ts() + DAY);
        assert_eq!(e.plan, "team");
        assert_eq!(e.features, feats());
    }

    #[test]
    fn free_token_does_not_reset_seq() {
        let conn = cache_db();
        let vault = device_vault(5);
        let tok = own_token("free", 0);
        assert!(apply(&conn, &vault, &response("free", Some(tok.clone())), verified_ts()));
        assert_eq!(column(&conn, "token_v2"), tok);
        assert_eq!(vault.load().unwrap().seq, 5);
        assert_eq!(decide_at(&conn, &vault, verified_ts() + DAY).plan, "free");
    }

    #[test]
    fn blanked_token_v2_with_v2_cache_is_free() {
        let conn = cache_db();
        let vault = device_vault(4);
        assert!(apply(&conn, &vault, &response("team", Some(own_token("team", 5))), verified_ts()));
        assert_eq!(decide_at(&conn, &vault, verified_ts() + DAY).plan, "team");
        conn.execute("UPDATE license_cache SET token_v2 = '' WHERE id = 1", []).unwrap();
        assert!(!verify_cache_integrity_with_key(&conn, &vk()));
        let e = decide_at(&conn, &vault, verified_ts() + DAY);
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    #[test]
    fn unsigned_v1_team_answer_rejected_even_with_token() {
        let conn = cache_db();
        let vault = device_vault(4);
        let mut resp = response("team", Some(own_token("team", 5)));
        resp.signature = String::new();
        assert!(!apply(&conn, &vault, &resp, verified_ts()));
        assert_eq!(column(&conn, "token_v2"), "");
    }

    #[test]
    fn token_ignored_when_no_device_proof_was_sent() {
        let conn = cache_db();
        let vault = device_vault(4);
        let resp = response("team", Some(own_token("team", 5)));
        assert!(apply_verify_response_with_key(&conn, &vault, &vk(), EMAIL, FP, &resp, None, verified_ts()));
        assert_eq!(column(&conn, "token_v2"), "");
        assert_eq!(column(&conn, "signature"), resp.signature);
        assert_eq!(vault.load().unwrap().seq, 4);
    }

    fn loose_cache_db() -> rusqlite::Connection {
        let conn = rusqlite::Connection::open_in_memory().unwrap();
        conn.execute_batch(
            "CREATE TABLE license_cache (
                id INTEGER PRIMARY KEY, user_email TEXT, plan TEXT, license_key TEXT,
                valid_until TEXT, features TEXT, signature TEXT, last_verified TEXT,
                device_id TEXT, pb_auth_token TEXT, last_seen INTEGER NOT NULL DEFAULT 0, token_v2
            );",
        )
        .unwrap();
        conn.execute(
            "INSERT INTO license_cache (id, user_email, plan, license_key, valid_until, features, signature, last_verified, device_id, pb_auth_token, token_v2)
             VALUES (1, ?1, 'team', 'KEY-EXAMPLE-0001', ?2, '[\"shared_inbox\"]', '', ?3, ?4, '', '')",
            [EMAIL, VALID_UNTIL, VERIFIED, FP],
        )
        .unwrap();
        conn
    }

    #[test]
    fn null_token_v2_column_is_not_trusted() {
        let conn = loose_cache_db();
        conn.execute("UPDATE license_cache SET token_v2 = NULL WHERE id = 1", []).unwrap();
        assert!(!verify_cache_integrity_with_key(&conn, &vk()));
        assert_eq!(decide_at(&conn, &device_vault(0), verified_ts() + DAY).plan, "free");

        let conn = loose_cache_db();
        conn.execute("UPDATE license_cache SET signature = NULL WHERE id = 1", []).unwrap();
        assert!(!verify_cache_integrity_with_key(&conn, &vk()));
        assert_eq!(decide_at(&conn, &device_vault(0), verified_ts() + DAY).plan, "free");
    }

    #[test]
    fn integrity_read_error_is_tampering() {
        let conn = loose_cache_db();
        conn.execute("UPDATE license_cache SET signature = ?1 WHERE id = 1", [v1_sig("team")])
            .unwrap();
        assert!(verify_cache_integrity_with_key(&conn, &vk()));
        assert_eq!(decide_at(&conn, &device_vault(0), verified_ts() + DAY).plan, "team");

        conn.execute("UPDATE license_cache SET token_v2 = 5 WHERE id = 1", []).unwrap();
        assert!(!verify_cache_integrity_with_key(&conn, &vk()));
        assert_eq!(decide_at(&conn, &device_vault(0), verified_ts() + DAY).plan, "free");

        let conn = cache_db();
        conn.execute("DELETE FROM license_cache", []).unwrap();
        assert!(verify_cache_integrity_with_key(&conn, &vk()));
        assert_eq!(decide_at(&conn, &device_vault(0), verified_ts() + DAY).plan, "free");
    }

    #[test]
    fn token_v2_without_logged_in_user_is_free() {
        let conn = cache_db();
        seed_v2_team(&conn);
        assert_eq!(decide_at(&conn, &device_vault(0), verified_ts() + DAY).plan, "team");
        conn.execute("UPDATE license_cache SET user_email = '' WHERE id = 1", []).unwrap();
        let e = decide_at(&conn, &device_vault(0), verified_ts() + DAY);
        assert_eq!(e.plan, "free");
        assert!(e.features.is_empty());
    }

    #[test]
    fn needs_v1_retry_cases() {
        assert!(needs_v1_retry(400, ""));
        assert!(needs_v1_retry(400, r#"{"error":"bad_request"}"#));
        assert!(needs_v1_retry(401, r#"{"error":"device_signature_invalid"}"#));
        assert!(!needs_v1_retry(401, r#"{"error":"unauthorized"}"#));
        assert!(!needs_v1_retry(401, ""));
        assert!(!needs_v1_retry(401, "device_signature_invalid"));
        assert!(!needs_v1_retry(403, r#"{"error":"device_signature_invalid"}"#));
        assert!(!needs_v1_retry(200, r#"{"error":"device_signature_invalid"}"#));
        assert!(!needs_v1_retry(500, ""));
    }

    #[test]
    fn activate_response_reads_token() {
        let body = serde_json::json!({
            "valid": true, "plan": "team", "features": ["shared_inbox"],
            "valid_until": VALID_UNTIL, "license_key": "KEY-EXAMPLE-0001", "signature": "ab",
            "auth_token": "session-example", "user_email": EMAIL, "verified_at": VERIFIED,
            "token": "a.b",
        });
        let parsed: ActivateResponse = serde_json::from_value(body.clone()).unwrap();
        assert_eq!(parsed.license.token.as_deref(), Some("a.b"));
        assert_eq!(parsed.user_email, EMAIL);
        let mut old = body;
        old.as_object_mut().unwrap().remove("token");
        let parsed: ActivateResponse = serde_json::from_value(old).unwrap();
        assert!(parsed.license.token.is_none());
    }

    struct FailingVault;

    impl VaultBackend for FailingVault {
        fn load(&self) -> Option<VaultData> {
            None
        }
        fn save(&self, _data: &VaultData) -> bool {
            false
        }
    }

    fn token_conn(stored: &str) -> rusqlite::Connection {
        let conn = rusqlite::Connection::open_in_memory().unwrap();
        conn.execute_batch(
            "CREATE TABLE license_cache (id INTEGER PRIMARY KEY, pb_auth_token TEXT NOT NULL DEFAULT '');",
        )
        .unwrap();
        conn.execute(
            "INSERT INTO license_cache (id, pb_auth_token) VALUES (1, ?1)",
            rusqlite::params![stored],
        )
        .unwrap();
        conn
    }

    fn db_token(conn: &rusqlite::Connection) -> String {
        conn.query_row("SELECT pb_auth_token FROM license_cache WHERE id = 1", [], |r| r.get(0))
            .unwrap()
    }

    #[test]
    fn db_token_is_sealed_when_a_key_exists() {
        let token = uuid::Uuid::new_v4().to_string();
        assert_eq!(db_token_value(None, &token), token);
        assert_eq!(open_db_token(None, &token).as_deref(), Some(token.as_str()));

        let key: seal_key::Key = ring::rand::generate(&ring::rand::SystemRandom::new()).unwrap().expose();
        let sealed = db_token_value(Some(&key), &token);
        assert!(seal_key::is_sealed(&sealed) && !sealed.contains(&token));
        assert_eq!(open_db_token(Some(&key), &sealed).as_deref(), Some(token.as_str()));
        assert_eq!(open_db_token(None, &sealed), None);
        assert_eq!(db_token_value(Some(&key), ""), "");
    }

    fn memory_vault() -> MemoryVault {
        MemoryVault(std::sync::Mutex::new(None))
    }

    #[test]
    fn token_roundtrip_via_vault_backend() {
        let conn = token_conn("");
        let vault = memory_vault();
        store_token_in_vault(&conn, &vault, "auth-token-example");
        assert_eq!(db_token(&conn), "vault");
        assert_eq!(vault.load().unwrap().auth_token, "auth-token-example");
        assert_eq!(read_token_from_vault(&conn, &vault).as_deref(), Some("auth-token-example"));
    }

    #[test]
    fn clear_token_empties_vault_and_db() {
        let conn = token_conn("");
        let vault = memory_vault();
        store_token_in_vault(&conn, &vault, "auth-token-example");
        clear_token_with(&conn, &vault);
        assert_eq!(db_token(&conn), "");
        assert_eq!(vault.load().unwrap().auth_token, "");
        assert_eq!(read_token_from_vault(&conn, &vault), None);
    }

    #[test]
    fn legacy_plaintext_token_moves_into_vault() {
        let conn = token_conn("auth-token-example");
        let vault = memory_vault();
        assert_eq!(read_token_from_vault(&conn, &vault).as_deref(), Some("auth-token-example"));
        assert_eq!(db_token(&conn), "vault");
        assert_eq!(vault.load().unwrap().auth_token, "auth-token-example");
    }

    #[test]
    fn vault_write_failure_keeps_token_in_db() {
        let conn = token_conn("");
        store_token_in_vault(&conn, &FailingVault, "auth-token-example");
        assert_eq!(db_token(&conn), "auth-token-example");

        let legacy = token_conn("auth-token-example");
        assert_eq!(
            read_token_from_vault(&legacy, &FailingVault).as_deref(),
            Some("auth-token-example")
        );
        assert_eq!(db_token(&legacy), "auth-token-example");
    }

    struct UnreadableVault;

    impl VaultBackend for UnreadableVault {
        fn load(&self) -> Option<VaultData> {
            None
        }
        fn read(&self) -> vault::VaultRead {
            vault::VaultRead::Unreadable
        }
        fn save(&self, _data: &VaultData) -> bool {
            panic!("an unreadable vault must not be written");
        }
    }

    fn cache_with_user(stored: &str) -> rusqlite::Connection {
        let conn = cache_db();
        conn.execute(
            "UPDATE license_cache SET user_email = 'anna.weber@studio-halde.example', pb_auth_token = ?1 WHERE id = 1",
            rusqlite::params![stored],
        )
        .unwrap();
        conn
    }

    #[test]
    fn placeholder_without_vault_content_counts_as_signed_out() {
        let conn = cache_with_user("vault");
        assert!(!read_cache(&conn).session_expired);
        assert_eq!(read_token_from_vault(&conn, &memory_vault()), None);
        assert_eq!(db_token(&conn), "");
        let info = read_cache(&conn);
        assert!(info.session_expired);
        assert_eq!(info.plan, "free");
    }

    #[test]
    fn placeholder_with_unreadable_vault_counts_as_signed_out_without_writing() {
        let conn = cache_with_user("vault");
        assert_eq!(read_token_from_vault(&conn, &UnreadableVault), None);
        assert_eq!(db_token(&conn), "");
    }

    #[test]
    fn legacy_token_stays_in_db_when_vault_is_unreadable() {
        let conn = token_conn("auth-token-example");
        assert_eq!(
            read_token_from_vault(&conn, &UnreadableVault).as_deref(),
            Some("auth-token-example")
        );
        assert_eq!(db_token(&conn), "auth-token-example");
    }

    #[test]
    fn placeholder_with_vault_content_is_kept() {
        let conn = token_conn("vault");
        let vault = memory_vault();
        vault.save(&VaultData { auth_token: "auth-token-example".into(), ..Default::default() });
        assert_eq!(read_token_from_vault(&conn, &vault).as_deref(), Some("auth-token-example"));
        assert_eq!(db_token(&conn), "vault");
    }

    #[test]
    fn placeholder_without_vault_entry_reads_none() {
        let conn = token_conn("vault");
        assert_eq!(read_token_from_vault(&conn, &memory_vault()), None);
        assert_eq!(read_token_from_vault(&conn, &FailingVault), None);
        assert_eq!(read_token_from_vault(&token_conn(""), &memory_vault()), None);
    }
}
