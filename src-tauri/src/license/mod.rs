pub(crate) mod clock;
pub(crate) mod vault;

use std::path::{Path, PathBuf};
use std::sync::OnceLock;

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

#[cfg(test)]
mod tests {
    use super::*;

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
}
