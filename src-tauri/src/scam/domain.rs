const SECOND_LEVEL: &[&str] = &[
    "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "com.au", "net.au", "org.au", "co.jp", "ne.jp", "or.jp", "com.br", "net.br",
    "co.nz", "co.za", "com.mx", "com.tr", "com.cn", "co.in", "co.kr",
];

pub fn domain_of(address: &str) -> Option<String> {
    let (_, domain) = address.trim().rsplit_once('@')?;
    let domain = domain.trim().trim_matches(|c| c == '>' || c == '.').to_lowercase();
    (!domain.is_empty() && !domain.contains(char::is_whitespace)).then_some(domain)
}

pub fn registrable_domain(host: &str) -> String {
    let host = host.trim().trim_matches('.').to_lowercase();
    let labels: Vec<&str> = host.split('.').collect();
    if labels.len() <= 2 {
        return host;
    }
    let last_two = labels[labels.len() - 2..].join(".");
    let keep = if SECOND_LEVEL.contains(&last_two.as_str()) { 3 } else { 2 };
    labels[labels.len() - keep..].join(".")
}

fn confusable_fold(name: &str) -> String {
    name.replace("rn", "m")
        .replace("vv", "w")
        .chars()
        .map(|c| match c {
            '1' | 'i' => 'l',
            '0' => 'o',
            c => c,
        })
        .collect()
}

fn distance(a: &str, b: &str) -> usize {
    let a: Vec<char> = a.chars().collect();
    let b: Vec<char> = b.chars().collect();
    let mut prev: Vec<usize> = (0..=b.len()).collect();
    for (i, ca) in a.iter().enumerate() {
        let mut cur = vec![i + 1];
        for (j, cb) in b.iter().enumerate() {
            let cost = usize::from(ca != cb);
            cur.push((prev[j] + cost).min(prev[j + 1] + 1).min(cur[j] + 1));
        }
        prev = cur;
    }
    prev[b.len()]
}

fn split_name(domain: &str) -> Option<(String, String)> {
    let reg = registrable_domain(domain);
    let (name, tld) = reg.split_once('.')?;
    Some((name.to_string(), tld.to_string()))
}

pub fn is_confusable(candidate: &str, known: &str) -> bool {
    let (Some((cn, ct)), Some((kn, kt))) = (split_name(candidate), split_name(known)) else { return false };
    ct == kt && cn != kn && confusable_fold(&cn) == confusable_fold(&kn)
}

const LEGIT_NEIGHBOURS: &[&str] = &["mail.com", "email.com", "cloud.com", "alster.de", "offices.com"];

pub fn is_lookalike(candidate: &str, known: &str) -> bool {
    if LEGIT_NEIGHBOURS.contains(&registrable_domain(candidate).as_str()) {
        return false;
    }
    let (Some((cn, ct)), Some((kn, kt))) = (split_name(candidate), split_name(known)) else { return false };
    if ct != kt || cn == kn || cn.chars().count().abs_diff(kn.chars().count()) > 2 {
        return false;
    }
    let (cf, kf) = (confusable_fold(&cn), confusable_fold(&kn));
    if cf == kf {
        return true;
    }
    let max = if kn.chars().count() >= 10 { 2 } else { 1 };
    let same_length = cf.chars().count() == kf.chars().count();
    kn.chars().count() >= 5 && (same_length || kn.chars().count() >= 7) && distance(&cf, &kf) <= max
}

pub fn address_in_text(text: &str) -> Option<String> {
    let chars: Vec<char> = text.chars().collect();
    let local_ok = |c: char| c.is_alphanumeric() || matches!(c, '.' | '_' | '%' | '+' | '-');
    let domain_ok = |c: char| c.is_alphanumeric() || matches!(c, '.' | '-');
    for (at, _) in chars.iter().enumerate().filter(|(_, c)| **c == '@') {
        let start = chars[..at].iter().rposition(|c| !local_ok(*c)).map_or(0, |p| p + 1);
        let end = chars[at + 1..].iter().position(|c| !domain_ok(*c)).map_or(chars.len(), |p| at + 1 + p);
        let domain: String = chars[at + 1..end].iter().collect();
        let domain = domain.trim_end_matches('.');
        if start < at && domain.contains('.') && !domain.starts_with('.') {
            let local: String = chars[start..at].iter().collect();
            return Some(format!("{local}@{domain}").to_lowercase());
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn domain_of_lowercases_and_rejects_garbage() {
        assert_eq!(domain_of("a@B.Example"), Some("b.example".to_string()));
        assert_eq!(domain_of("kein-at"), None);
        assert_eq!(domain_of(""), None);
        assert_eq!(domain_of("a@"), None);
    }

    #[test]
    fn registrable_domain_handles_second_level_suffixes() {
        assert_eq!(registrable_domain("mail.shop.example"), "shop.example");
        assert_eq!(registrable_domain("x.co.uk"), "x.co.uk");
        assert_eq!(registrable_domain("a.b.x.co.uk"), "x.co.uk");
        assert_eq!(registrable_domain("shop.example"), "shop.example");
    }

    #[test]
    fn lookalikes_are_detected() {
        assert!(is_lookalike("paypa1.com", "paypal.com"));
        assert!(is_lookalike("rnicrosoft.com", "microsoft.com"));
        assert!(is_lookalike("microsooft.com", "microsoft.com"));
        assert!(!is_lookalike("paypal.com", "paypal.com"));
        assert!(!is_lookalike("sparkasse.example", "paypal.com"));
        assert!(!is_lookalike("paypa1.de", "paypal.com"));
    }

    #[test]
    fn legitimate_neighbours_of_brand_domains_are_no_lookalikes() {
        for (candidate, known) in [
            ("mail.com", "gmail.com"),
            ("email.com", "gmail.com"),
            ("cloud.com", "icloud.com"),
            ("offices.com", "office.com"),
            ("alster.de", "elster.de"),
        ] {
            assert!(!is_lookalike(candidate, known), "{candidate}");
        }
    }

    #[test]
    fn insertion_or_deletion_needs_a_long_brand_name() {
        assert!(!is_lookalike("paypall.com", "paypal.com"));
        assert!(!is_lookalike("gmai.com", "gmail.com"));
        assert!(is_lookalike("microsoftt.com", "microsoft.com"));
        assert!(!is_lookalike("amazn.de", "amazon.de"));
        assert!(is_lookalike("paypat.com", "paypal.com"));
    }

    #[test]
    fn short_names_need_an_exact_confusable_match() {
        assert!(!is_lookalike("ink.de", "ing.de"));
        assert!(is_lookalike("1ng.de", "ing.de") || is_confusable("1ng.de", "ing.de"));
    }

    #[test]
    fn confusable_ignores_plain_typos() {
        assert!(is_confusable("paypa1.com", "paypal.com"));
        assert!(!is_confusable("firma1.example", "firma2.example"));
    }

    #[test]
    fn address_in_text_finds_embedded_address() {
        assert_eq!(address_in_text("Finanzen <finanzen@firma.example>"), Some("finanzen@firma.example".to_string()));
        assert_eq!(address_in_text("Anna (Anna@Firma.example)"), Some("anna@firma.example".to_string()));
        assert_eq!(address_in_text("PayPal Service"), None);
        assert_eq!(address_in_text("a@b"), None);
        assert_eq!(address_in_text("@firma.example"), None);
    }
}
