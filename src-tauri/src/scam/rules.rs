use std::collections::HashSet;

use super::auth::Verdict;
use super::brands::BRANDS;
use super::domain::{address_in_text, domain_of, is_confusable, is_lookalike, registrable_domain};
use super::{Assessment, Level, Reason};
use crate::categorize::heuristics::fold;
use crate::categorize::signals::HeaderSignals;

pub struct ScamInput<'a> {
    pub from_name: &'a str,
    pub from_email: &'a str,
    pub reply_to: &'a [String],
    pub signals: &'a HeaderSignals,
    pub own_domains: &'a HashSet<String>,
    pub known_domains: &'a HashSet<String>,
    pub known_addresses: &'a HashSet<String>,
    pub allowed: bool,
}

struct Found {
    reason: Reason,
    strong: bool,
}

const FREEMAIL: &[&str] = &[
    "gmail.com", "outlook.com", "hotmail.com", "live.com", "web.de", "gmx.de", "gmx.net", "gmx.com", "gmx.at", "yahoo.com",
    "icloud.com", "me.com", "proton.me", "protonmail.com", "t-online.de", "aol.com", "freenet.de", "posteo.de", "mailbox.org",
];

pub fn is_bulk_sender(signals: &HeaderSignals) -> bool {
    signals.is_bulk() || signals.esp.is_some()
}

fn contains_domain(set: &HashSet<String>, host: &str, reg: &str) -> bool {
    set.contains(host) || set.contains(reg)
}

fn brand_in_name(name: &str) -> Option<(&'static str, &'static [&'static str])> {
    let padded = format!(" {} ", fold(name).split_whitespace().collect::<Vec<_>>().join(" "));
    BRANDS
        .iter()
        .find(|(brand, _)| {
            padded.contains(&format!(" {} ", fold(brand).trim()))
                && (*brand != "ing" || name.split(|c: char| !c.is_alphanumeric()).any(|w| w == "ING"))
        })
        .copied()
}

fn none_assessment() -> Assessment {
    Assessment { level: Level::None, reasons: Vec::new() }
}

pub fn assess(input: &ScamInput) -> Assessment {
    let Some(domain) = domain_of(input.from_email) else { return none_assessment() };
    let reg = registrable_domain(&domain);
    let is_own = contains_domain(input.own_domains, &domain, &reg);
    let is_known = is_own || contains_domain(input.known_domains, &domain, &reg);
    let bulk = is_bulk_sender(input.signals);
    let brand_known = is_known && !FREEMAIL.contains(&reg.as_str());
    let mut found: Vec<Found> = Vec::new();

    if let Some(addr) = address_in_text(input.from_name) {
        if let Some(addr_domain) = domain_of(&addr) {
            if registrable_domain(&addr_domain) != reg {
                found.push(Found {
                    reason: Reason::new("name_has_other_address").with("address", addr).with("domain", &domain),
                    strong: true,
                });
            }
        }
    }

    if let Some(auth) = &input.signals.auth {
        let failed = if auth.dmarc == Some(Verdict::Fail) {
            Some("dmarc")
        } else if auth.spf == Some(Verdict::Fail) && auth.dkim != Some(Verdict::Pass) && auth.dmarc != Some(Verdict::Pass) {
            Some("spf")
        } else if is_own && !auth.any_pass() {
            Some("none_passed")
        } else {
            None
        };
        if let Some(failed) = failed {
            found.push(Found { reason: Reason::new("auth_fail").with("domain", &domain).with("failed", failed), strong: is_known });
        }
    }

    let brand_domains: Vec<&str> = BRANDS.iter().flat_map(|(_, d)| d.iter().copied()).collect();
    if !brand_known && !brand_domains.contains(&reg.as_str()) {
        let mut similar: Vec<&str> = brand_domains.iter().copied().filter(|b| is_lookalike(&reg, b)).collect();
        similar.extend(input.own_domains.iter().map(String::as_str).filter(|k| is_lookalike(&reg, k)));
        similar.extend(
            input.known_domains.iter().map(String::as_str).filter(|k| is_confusable(&reg, k)),
        );
        similar.sort_unstable();
        if let Some(target) = similar.first() {
            found.push(Found { reason: Reason::new("lookalike_domain").with("domain", &domain).with("similar_to", target), strong: true });
        }
    }

    if !is_known && domain.split('.').any(|label| label.starts_with("xn--")) {
        found.push(Found { reason: Reason::new("punycode_domain").with("domain", &domain), strong: false });
    }

    if !brand_known {
        if let Some((brand, domains)) = brand_in_name(input.from_name) {
            if !domains.contains(&reg.as_str()) {
                found.push(Found { reason: Reason::new("name_brand_mismatch").with("brand", brand).with("domain", &domain), strong: false });
            }
        }
    }

    if !bulk {
        let other = input.reply_to.iter().find_map(|r| {
            let addr = address_in_text(r).unwrap_or_else(|| r.trim().to_string());
            let d = domain_of(&addr)?;
            (registrable_domain(&d) != reg).then_some(d)
        });
        if let Some(d) = other {
            found.push(Found { reason: Reason::new("reply_to_differs").with("domain", d), strong: false });
        }
    }

    let has_auth_fail = found.iter().any(|f| f.reason.code == "auth_fail");
    if !bulk && !has_auth_fail && is_known && !is_own {
        let address = input.from_email.trim().to_lowercase();
        let unseen = !input.known_addresses.contains(&address);
        if unseen && input.signals.auth.as_ref().is_some_and(|a| !a.any_pass()) {
            found.push(Found { reason: Reason::new("new_address_on_known_domain").with("domain", &domain), strong: false });
        }
    }

    if input.allowed {
        found.retain(|f| f.reason.code == "auth_fail" && is_own);
    }

    let level = if found.is_empty() {
        Level::None
    } else if found.iter().any(|f| f.strong) || (found.len() > 1 && found.iter().any(|f| f.reason.code == "name_brand_mismatch")) {
        Level::Warning
    } else {
        Level::Caution
    };
    Assessment { level, reasons: found.into_iter().map(|f| f.reason).collect() }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::scam::auth::AuthResults;

    fn set(items: &[&str]) -> HashSet<String> {
        items.iter().map(|s| s.to_string()).collect()
    }

    fn auth(spf: Option<Verdict>, dkim: Option<Verdict>, dmarc: Option<Verdict>) -> Option<AuthResults> {
        Some(AuthResults { spf, dkim, dmarc })
    }

    fn run_with(name: &str, email: &str, reply_to: &[&str], signals: HeaderSignals, allowed: bool) -> Assessment {
        let reply_to: Vec<String> = reply_to.iter().map(|s| s.to_string()).collect();
        let own = set(&["firma.example"]);
        let known = set(&["firma.example", "partner.example", "paypal.com"]);
        let addresses = HashSet::new();
        assess(&ScamInput {
            from_name: name,
            from_email: email,
            reply_to: &reply_to,
            signals: &signals,
            own_domains: &own,
            known_domains: &known,
            known_addresses: &addresses,
            allowed,
        })
    }

    fn run(name: &str, email: &str, reply_to: &[&str], signals: HeaderSignals) -> Assessment {
        run_with(name, email, reply_to, signals, false)
    }

    fn with_auth(a: Option<AuthResults>) -> HeaderSignals {
        HeaderSignals { auth: a, ..Default::default() }
    }

    fn codes(a: &Assessment) -> Vec<&str> {
        a.reasons.iter().map(|r| r.code.as_str()).collect()
    }

    #[test]
    fn name_with_foreign_address_warns() {
        let a = run("finanzen@firma.example", "x7@mailer.invalid", &[], HeaderSignals::default());
        assert_eq!(a.level, Level::Warning);
        let r = &a.reasons[0];
        assert_eq!(r.code, "name_has_other_address");
        assert_eq!(r.params["address"], "finanzen@firma.example");
        assert_eq!(r.params["domain"], "mailer.invalid");
    }

    #[test]
    fn name_with_address_of_same_domain_is_fine() {
        let a = run("Anna (anna@firma.example)", "anna@firma.example", &[], HeaderSignals::default());
        assert_eq!(a.level, Level::None);
        assert!(a.reasons.is_empty());
    }

    #[test]
    fn spoofed_own_domain_warns() {
        let a = run("", "finanzen@firma.example", &[], with_auth(auth(None, None, Some(Verdict::Fail))));
        assert_eq!(a.level, Level::Warning);
        assert_eq!(a.reasons[0].code, "auth_fail");
        assert_eq!(a.reasons[0].params["failed"], "dmarc");
    }

    #[test]
    fn own_domain_without_any_pass_warns() {
        let a = run("", "finanzen@firma.example", &[], with_auth(auth(Some(Verdict::Other), Some(Verdict::Other), None)));
        assert_eq!(a.level, Level::Warning);
        assert_eq!(a.reasons[0].params["failed"], "none_passed");
    }

    #[test]
    fn own_domain_with_pass_is_fine() {
        let a = run("", "finanzen@firma.example", &[], with_auth(auth(Some(Verdict::Pass), None, None)));
        assert_eq!(a.level, Level::None);
    }

    #[test]
    fn no_auth_data_gives_no_auth_reason() {
        let a = run("", "finanzen@firma.example", &[], HeaderSignals::default());
        assert_eq!(a.level, Level::None);
        assert!(a.reasons.is_empty());
    }

    #[test]
    fn auth_fail_on_unknown_domain_is_caution() {
        let s = with_auth(auth(None, None, Some(Verdict::Fail)));
        assert_eq!(run("", "a@fremd.example", &[], s.clone()).level, Level::Caution);
        assert_eq!(run("", "a@partner.example", &[], s).level, Level::Warning);
    }

    #[test]
    fn brand_name_on_foreign_domain_is_caution_alone() {
        let a = run("PayPal Service", "info@mailer.example", &[], HeaderSignals::default());
        assert_eq!(a.level, Level::Caution);
        assert_eq!(a.reasons[0].code, "name_brand_mismatch");
        assert_eq!(a.reasons[0].params["brand"], "paypal");
    }

    #[test]
    fn brand_name_on_brand_domain_is_fine() {
        assert_eq!(run("PayPal Service", "service@paypal.com", &[], HeaderSignals::default()).level, Level::None);
    }

    #[test]
    fn brand_plus_reply_to_difference_warns() {
        let a = run("PayPal Service", "info@mailer.example", &["x@andere.example"], HeaderSignals::default());
        assert_eq!(a.level, Level::Warning);
        assert_eq!(codes(&a), ["name_brand_mismatch", "reply_to_differs"]);
    }

    #[test]
    fn brand_is_matched_as_a_whole_word() {
        assert_eq!(run("Shopping Team", "info@mailer.example", &[], HeaderSignals::default()).level, Level::None);
        assert_eq!(run("Deutsche  Bank", "info@mailer.example", &[], HeaderSignals::default()).level, Level::Caution);
    }

    #[test]
    fn ing_matches_only_when_written_uppercase() {
        assert_eq!(run("Dipl.-Ing. Hans Meier", "hans@fremd.example", &[], HeaderSignals::default()).level, Level::None);
        assert_eq!(run("ING Service", "info@mailer.example", &[], HeaderSignals::default()).level, Level::Caution);
    }

    #[test]
    fn lookalike_warns() {
        let a = run("", "service@paypa1.com", &[], HeaderSignals::default());
        assert_eq!(a.level, Level::Warning);
        assert_eq!(a.reasons[0].code, "lookalike_domain");
        assert_eq!(a.reasons[0].params["similar_to"], "paypal.com");
    }

    #[test]
    fn punycode_domain_is_caution() {
        let a = run("", "a@xn--mller-kva.example", &[], HeaderSignals::default());
        assert_eq!(a.level, Level::Caution);
        assert_eq!(codes(&a), ["punycode_domain"]);
    }

    #[test]
    fn reply_to_differs_alone_is_caution() {
        let a = run("", "a@fremd.example", &["Anna <b@andere.example>"], HeaderSignals::default());
        assert_eq!(a.level, Level::Caution);
        assert_eq!(a.reasons[0].params["domain"], "andere.example");
    }

    #[test]
    fn reply_to_differs_is_ignored_for_bulk() {
        let s = HeaderSignals { list_id: true, ..Default::default() };
        assert_eq!(run("", "a@fremd.example", &["b@andere.example"], s).level, Level::None);
    }

    #[test]
    fn new_address_on_known_domain_needs_auth_data() {
        let weak = with_auth(auth(Some(Verdict::Other), Some(Verdict::Other), Some(Verdict::Other)));
        let a = run("", "neu@partner.example", &[], weak);
        assert_eq!(a.level, Level::Caution);
        assert_eq!(a.reasons[0].code, "new_address_on_known_domain");
        assert_eq!(run("", "neu@partner.example", &[], HeaderSignals::default()).level, Level::None);
    }

    #[test]
    fn allowed_sender_silences_weak_and_lookalike() {
        let a = run_with("", "service@paypa1.com", &[], HeaderSignals::default(), true);
        assert_eq!(a.level, Level::None);
        assert!(a.reasons.is_empty());
        let s = with_auth(auth(None, None, Some(Verdict::Fail)));
        assert_eq!(run_with("", "finanzen@firma.example", &[], s.clone(), true).level, Level::Warning);
        assert_eq!(run_with("", "a@fremd.example", &[], s, true).level, Level::None);
    }

    fn run_known(name: &str, email: &str, known: &[&str], signals: HeaderSignals) -> Assessment {
        let own = set(&["firma.example"]);
        let known = set(known);
        let addresses = HashSet::new();
        assess(&ScamInput {
            from_name: name,
            from_email: email,
            reply_to: &[],
            signals: &signals,
            own_domains: &own,
            known_domains: &known,
            known_addresses: &addresses,
            allowed: false,
        })
    }

    #[test]
    fn freemail_domain_never_excuses_a_brand_name() {
        let freemail = ["gmail.com", "outlook.com", "web.de", "gmx.de", "icloud.com", "t-online.de", "posteo.de"];
        for domain in freemail {
            let a = run_known("PayPal Service", &format!("x@{domain}"), &freemail, HeaderSignals::default());
            assert_eq!(codes(&a), ["name_brand_mismatch"], "{domain}");
        }
    }

    #[test]
    fn freemail_in_known_domains_still_counts_for_auth_fail() {
        let s = with_auth(auth(None, None, Some(Verdict::Fail)));
        assert_eq!(run_known("", "a@gmail.com", &["gmail.com"], s).level, Level::Warning);
    }

    #[test]
    fn known_domain_is_not_flagged_for_punycode() {
        let a = run_known("", "anna@xn--mller-kva.example", &["xn--mller-kva.example"], HeaderSignals::default());
        assert_eq!(a.level, Level::None);
        let a = run_known("", "anna@xn--mller-kva.example", &[], HeaderSignals::default());
        assert_eq!(codes(&a), ["punycode_domain"]);
    }

    #[test]
    fn broken_sender_gives_none() {
        for email in ["", "kein-at"] {
            let a = run("PayPal", email, &["x@andere.example"], HeaderSignals::default());
            assert_eq!(a.level, Level::None);
            assert!(a.reasons.is_empty());
        }
    }

    #[test]
    fn unicode_names_do_not_panic() {
        for name in ["Анна", "王芳", "Müller"] {
            assert_eq!(run(name, "a@fremd.example", &[], HeaderSignals::default()).level, Level::None);
        }
    }

    #[test]
    fn typical_bulk_mail_never_warns() {
        let github = HeaderSignals { list_id: true, ..Default::default() };
        let newsletter = HeaderSignals { esp: Some("Mailchimp"), ..Default::default() };
        let shop = HeaderSignals { unsubscribe: true, ..Default::default() };
        let cases = [
            ("GitHub", "notifications@github.com", vec!["noreply@github.com"], github),
            ("Studio Halde", "news@halde.example", vec!["hallo@studio-halde.example"], newsletter),
            ("Shop", "noreply@shop.example", vec![], shop),
        ];
        for (name, email, reply_to, signals) in cases {
            let reply_to: Vec<&str> = reply_to.to_vec();
            let a = run(name, email, &reply_to, signals);
            assert_ne!(a.level, Level::Warning, "{email}");
        }
    }
}
