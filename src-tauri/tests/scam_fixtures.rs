//! Runs the shared cases in `test-fixtures/scam/`. The Android app checks the same files
//! (`ScamFixturesTest`). If both sides differ, the Rust rules are the truth.

use std::collections::{BTreeMap, HashSet};
use std::path::PathBuf;

use prudii_lib::categorize::signals::{signal_headers_json, HeaderSignals};
use prudii_lib::scam::rules::{assess, ScamInput};
use serde_json::Value;

fn strings(value: &Value, key: &str) -> Vec<String> {
    value[key].as_array().map(|a| a.iter().filter_map(|v| v.as_str().map(str::to_string)).collect()).unwrap_or_default()
}

fn set(value: &Value, key: &str) -> HashSet<String> {
    strings(value, key).into_iter().collect()
}

#[test]
fn every_fixture_matches() {
    let dir = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../test-fixtures/scam");
    let mut files: Vec<PathBuf> = std::fs::read_dir(&dir)
        .expect("fixture folder")
        .map(|e| e.unwrap().path())
        .filter(|p| p.extension().is_some_and(|e| e == "json"))
        .collect();
    files.sort();
    assert!(!files.is_empty(), "no fixtures found in {}", dir.display());

    for path in files {
        let name = path.file_name().unwrap().to_string_lossy().to_string();
        let case: Value = serde_json::from_str(&std::fs::read_to_string(&path).unwrap()).unwrap_or_else(|e| panic!("{name}: {e}"));

        let headers: BTreeMap<String, String> = case["headers"]
            .as_object()
            .map(|o| o.iter().filter_map(|(k, v)| v.as_str().map(|v| (k.to_ascii_lowercase(), v.to_string()))).collect())
            .unwrap_or_default();
        let lookup = |n: &str| headers.get(&n.to_ascii_lowercase()).cloned();
        let signals_json = signal_headers_json(lookup, None);
        let unsubscribe = lookup("List-Unsubscribe").unwrap_or_default();
        let signals = HeaderSignals::parse(&signals_json, &unsubscribe);

        let reply_to = strings(&case, "reply_to");
        let own = set(&case, "own_domains");
        let known = set(&case, "known_domains");
        let addresses = set(&case, "known_addresses");
        let result = assess(&ScamInput {
            from_name: case["from_name"].as_str().unwrap_or(""),
            from_email: case["from_email"].as_str().unwrap_or(""),
            reply_to: &reply_to,
            signals: &signals,
            own_domains: &own,
            known_domains: &known,
            known_addresses: &addresses,
            allowed: case["allowed"].as_bool().unwrap_or(false),
        });

        let expect = &case["expect"];
        assert_eq!(result.level.as_str(), expect["level"].as_str().unwrap(), "{name}: level");
        let want = expect["reasons"].as_array().expect("reasons");
        assert_eq!(result.reasons.len(), want.len(), "{name}: number of reasons");
        for (got, want) in result.reasons.iter().zip(want) {
            assert_eq!(got.code, want["code"].as_str().unwrap(), "{name}: code");
            let want_params: BTreeMap<String, String> = want["params"]
                .as_object()
                .map(|o| o.iter().map(|(k, v)| (k.clone(), v.as_str().unwrap().to_string())).collect())
                .unwrap_or_default();
            assert_eq!(got.params, want_params, "{name}: params of {}", got.code);
        }
    }
}
