use serde_json::{Map, Value};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Verdict {
    Pass,
    Fail,
    SoftFail,
    Other,
}

impl Verdict {
    fn from_token(token: &str) -> Self {
        match token {
            "pass" => Verdict::Pass,
            "fail" => Verdict::Fail,
            "softfail" => Verdict::SoftFail,
            _ => Verdict::Other,
        }
    }

    fn as_str(self) -> &'static str {
        match self {
            Verdict::Pass => "pass",
            Verdict::Fail => "fail",
            Verdict::SoftFail => "softfail",
            Verdict::Other => "other",
        }
    }

    fn rank(self) -> u8 {
        match self {
            Verdict::Pass => 3,
            Verdict::Fail => 2,
            Verdict::SoftFail => 1,
            Verdict::Other => 0,
        }
    }
}

#[derive(Debug, Default, Clone, PartialEq)]
pub struct AuthResults {
    pub spf: Option<Verdict>,
    pub dkim: Option<Verdict>,
    pub dmarc: Option<Verdict>,
}

impl AuthResults {
    pub fn any_pass(&self) -> bool {
        [self.spf, self.dkim, self.dmarc].contains(&Some(Verdict::Pass))
    }

    pub fn to_json(&self) -> Value {
        let mut map = Map::new();
        for (key, verdict) in [("spf", self.spf), ("dkim", self.dkim), ("dmarc", self.dmarc)] {
            if let Some(v) = verdict {
                map.insert(key.to_string(), Value::String(v.as_str().to_string()));
            }
        }
        Value::Object(map)
    }

    pub fn from_json(value: &Value) -> Option<Self> {
        let obj = value.as_object()?;
        let get = |key: &str| obj.get(key).and_then(Value::as_str).map(Verdict::from_token);
        let out = Self { spf: get("spf"), dkim: get("dkim"), dmarc: get("dmarc") };
        (out != Self::default()).then_some(out)
    }
}

fn strip_comments(header: &str) -> String {
    let mut depth = 0usize;
    let mut out = String::with_capacity(header.len());
    for c in header.chars() {
        match c {
            '(' => depth += 1,
            ')' => depth = depth.saturating_sub(1),
            _ if depth == 0 => out.push(c),
            _ => {}
        }
    }
    out
}

fn merge(current: Option<Verdict>, next: Verdict) -> Verdict {
    match current {
        Some(c) if c.rank() >= next.rank() => c,
        _ => next,
    }
}

pub fn parse_auth_results(header: &str) -> Option<AuthResults> {
    let cleaned = strip_comments(header).to_ascii_lowercase();
    let mut out = AuthResults::default();
    for token in cleaned.split(|c: char| c.is_whitespace() || c == ';') {
        let Some((name, value)) = token.split_once('=') else { continue };
        let slot = match name {
            "spf" => &mut out.spf,
            "dkim" => &mut out.dkim,
            "dmarc" => &mut out.dmarc,
            _ => continue,
        };
        *slot = Some(merge(*slot, Verdict::from_token(value)));
    }
    (out != AuthResults::default()).then_some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_three_methods_ignoring_comments() {
        let r = parse_auth_results(
            "mx.example.net; spf=pass smtp.mailfrom=a.example; dkim=fail header.d=b.example; dmarc=fail (p=reject) header.from=b.example",
        )
        .unwrap();
        assert_eq!(r.spf, Some(Verdict::Pass));
        assert_eq!(r.dkim, Some(Verdict::Fail));
        assert_eq!(r.dmarc, Some(Verdict::Fail));
    }

    #[test]
    fn a_pass_beats_a_fail_of_the_same_method() {
        let r = parse_auth_results("mx.example.net; dkim=fail header.d=a.example; dkim=pass header.d=b.example").unwrap();
        assert_eq!(r.dkim, Some(Verdict::Pass));
    }

    #[test]
    fn softfail_and_other_results() {
        let r = parse_auth_results("mx.example.net; spf=softfail; dkim=none; dmarc=neutral").unwrap();
        assert_eq!(r.spf, Some(Verdict::SoftFail));
        assert_eq!(r.dkim, Some(Verdict::Other));
        assert_eq!(r.dmarc, Some(Verdict::Other));
        assert_eq!(parse_auth_results("x; spf=TempError").unwrap().spf, Some(Verdict::Other));
    }

    #[test]
    fn result_names_are_case_insensitive() {
        assert_eq!(parse_auth_results("mx.example.net; SPF=PASS").unwrap().spf, Some(Verdict::Pass));
    }

    #[test]
    fn unusable_input_gives_none() {
        assert_eq!(parse_auth_results(""), None);
        assert_eq!(parse_auth_results("quatsch"), None);
        assert_eq!(parse_auth_results("mx.example.net; auth=pass smtp.auth=a"), None);
    }

    #[test]
    fn json_round_trip_is_lossless() {
        let r = AuthResults { spf: Some(Verdict::Pass), dkim: Some(Verdict::SoftFail), dmarc: None };
        assert_eq!(AuthResults::from_json(&r.to_json()), Some(r));
        assert_eq!(AuthResults::from_json(&serde_json::json!({})), None);
    }

    #[test]
    fn any_pass_checks_all_methods() {
        assert!(AuthResults { dmarc: Some(Verdict::Pass), ..Default::default() }.any_pass());
        assert!(!AuthResults { spf: Some(Verdict::Other), ..Default::default() }.any_pass());
    }
}
