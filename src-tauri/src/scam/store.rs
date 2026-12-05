use super::domain::{domain_of, registrable_domain};
use super::rules::{assess, is_bulk_sender, ScamInput};
use super::{Level, Reason};
use crate::categorize::signals::HeaderSignals;
use crate::categorize::store::{addresses, load_correspondents};
use crate::db::Database;
use rusqlite::{params, Connection};
use serde::Serialize;
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, Ordering};

pub const BATCH: usize = 500;

const MIN_DOMAIN_MAILS: i64 = 3;
const MIN_ADDRESS_MAILS: i64 = 2;

static RUNNING: AtomicBool = AtomicBool::new(false);

struct RunGuard;

impl Drop for RunGuard {
    fn drop(&mut self) {
        RUNNING.store(false, Ordering::SeqCst);
    }
}

#[derive(Default)]
pub struct Context {
    pub own_domains: HashSet<String>,
    pub known_domains: HashSet<String>,
    pub known_addresses: HashSet<String>,
    pub allowed: HashSet<String>,
}

#[derive(Serialize)]
pub struct ScamInfo {
    pub level: String,
    pub reasons: Vec<Reason>,
    pub sender: String,
    pub allowed: bool,
}

struct Pending {
    id: String,
    from_name: String,
    from_email: String,
    reply_to_json: String,
    signal_headers: String,
    list_unsubscribe: String,
}

fn add_domain(set: &mut HashSet<String>, domain: &str) {
    set.insert(domain.to_string());
    set.insert(registrable_domain(domain));
}

pub fn load_context(conn: &Connection) -> Context {
    let mut ctx = Context::default();

    let own: Vec<String> = conn
        .prepare("SELECT lower(trim(email)) FROM accounts")
        .and_then(|mut s| s.query_map([], |r| r.get::<_, String>(0))?.collect::<Result<_, _>>())
        .unwrap_or_default();
    for email in own {
        if let Some(domain) = domain_of(&email) {
            add_domain(&mut ctx.own_domains, &domain);
            add_domain(&mut ctx.known_domains, &domain);
        }
        ctx.known_addresses.insert(email);
    }

    for address in load_correspondents(conn).into_keys() {
        if let Some(domain) = domain_of(&address) {
            add_domain(&mut ctx.known_domains, &domain);
        }
        ctx.known_addresses.insert(address);
    }

    // Flagged and still-recent mail does not make its own sender look familiar.
    let senders: Vec<(String, i64)> = conn
        .prepare(
            "SELECT lower(trim(m.from_email)), COUNT(*) FROM mails m JOIN folders f ON m.folder_id = f.id
             WHERE COALESCE(f.folder_type, '') NOT IN ('spam', 'trash') AND COALESCE(m.from_email, '') != ''
               AND COALESCE(m.scam_level, '') NOT IN ('caution', 'warning')
               AND substr(m.date, 1, 10) < date('now', '-7 days')
             GROUP BY 1",
        )
        .and_then(|mut s| s.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?)))?.collect::<Result<_, _>>())
        .unwrap_or_default();
    let mut per_domain: HashMap<String, i64> = HashMap::new();
    for (address, count) in senders {
        if let Some(domain) = domain_of(&address) {
            *per_domain.entry(registrable_domain(&domain)).or_insert(0) += count;
        }
        if count >= MIN_ADDRESS_MAILS {
            ctx.known_addresses.insert(address);
        }
    }
    ctx.known_domains.extend(per_domain.into_iter().filter(|(_, n)| *n >= MIN_DOMAIN_MAILS).map(|(d, _)| d));

    ctx.allowed = conn
        .prepare("SELECT lower(trim(email)) FROM scam_allowlist")
        .and_then(|mut s| s.query_map([], |r| r.get::<_, String>(0))?.collect::<Result<_, _>>())
        .unwrap_or_default();
    ctx
}

fn reasons_json(reasons: &[Reason]) -> String {
    serde_json::to_string(reasons).unwrap_or_else(|_| "[]".into())
}

fn assess_rows(conn: &Connection, ctx: &Context, limit: usize, only: Option<&str>, sender: Option<&str>) -> rusqlite::Result<usize> {
    let pending: Vec<Pending> = conn
        .prepare(
            "SELECT m.id, COALESCE(m.from_name, ''), COALESCE(m.from_email, ''), COALESCE(m.reply_to_json, '[]'),
                    COALESCE(m.signal_headers, ''), COALESCE(m.list_unsubscribe, '')
             FROM mails m JOIN folders f ON m.folder_id = f.id
             WHERE f.folder_type = 'inbox' AND m.scam_level IS NULL AND (?2 IS NULL OR m.id = ?2)
                   AND (?3 IS NULL OR lower(trim(m.from_email)) = ?3)
             ORDER BY m.date DESC LIMIT ?1",
        )?
        .query_map(params![limit as i64, only, sender], |r| {
            Ok(Pending {
                id: r.get(0)?,
                from_name: r.get(1)?,
                from_email: r.get(2)?,
                reply_to_json: r.get(3)?,
                signal_headers: r.get(4)?,
                list_unsubscribe: r.get(5)?,
            })
        })?
        .collect::<Result<_, _>>()?;

    let tx = conn.unchecked_transaction()?;
    for mail in &pending {
        let signals = HeaderSignals::parse(&mail.signal_headers, &mail.list_unsubscribe);
        let reply_to = addresses(&mail.reply_to_json);
        let sender = mail.from_email.trim().to_lowercase();
        let assessment = assess(&ScamInput {
            from_name: &mail.from_name,
            from_email: &mail.from_email,
            reply_to: &reply_to,
            signals: &signals,
            own_domains: &ctx.own_domains,
            known_domains: &ctx.known_domains,
            known_addresses: &ctx.known_addresses,
            allowed: ctx.allowed.contains(&sender),
        });
        tx.prepare_cached("UPDATE mails SET scam_level = ?1, scam_reasons = ?2 WHERE id = ?3")?
            .execute(params![assessment.level.as_str(), reasons_json(&assessment.reasons), mail.id])?;
    }
    tx.commit()?;
    Ok(pending.len())
}

pub fn assess_batch(conn: &Connection, ctx: &Context, limit: usize) -> rusqlite::Result<usize> {
    assess_rows(conn, ctx, limit, None, None)
}

pub fn assess_sender_batch(conn: &Connection, ctx: &Context, sender: &str, limit: usize) -> rusqlite::Result<usize> {
    assess_rows(conn, ctx, limit, None, Some(sender))
}

fn has_pending(conn: &Connection) -> bool {
    conn.query_row(
        "SELECT EXISTS(SELECT 1 FROM mails m JOIN folders f ON m.folder_id = f.id
         WHERE f.folder_type = 'inbox' AND m.scam_level IS NULL)",
        [],
        |r| r.get::<_, bool>(0),
    )
    .unwrap_or(true)
}

pub fn assess_all_pending(db: &Database) -> usize {
    if RUNNING.swap(true, Ordering::SeqCst) {
        return 0;
    }
    let _guard = RunGuard;

    let ctx = {
        let conn = db.lock_db();
        if !has_pending(&conn) {
            return 0;
        }
        load_context(&conn)
    };
    let mut total = 0;
    loop {
        let result = assess_batch(&db.lock_db(), &ctx, BATCH);
        match result {
            Ok(0) => break,
            Ok(n) => total += n,
            Err(_) => {
                log::error!("scam assessment batch failed");
                break;
            }
        }
        std::thread::sleep(std::time::Duration::from_millis(5));
    }
    total
}

pub fn info(conn: &Connection, mail_id: &str) -> rusqlite::Result<Option<ScamInfo>> {
    let row = conn.query_row(
        "SELECT scam_level, scam_reasons, COALESCE(from_email, '') FROM mails WHERE id = ?1",
        params![mail_id],
        |r| Ok((r.get::<_, Option<String>>(0)?, r.get::<_, Option<String>>(1)?, r.get::<_, String>(2)?)),
    );
    let (level, reasons, from_email) = match row {
        Ok(v) => v,
        Err(rusqlite::Error::QueryReturnedNoRows) => return Ok(None),
        Err(e) => return Err(e),
    };
    let sender = from_email.trim().to_lowercase();
    let allowed = conn
        .query_row("SELECT EXISTS(SELECT 1 FROM scam_allowlist WHERE email = ?1)", params![sender], |r| r.get::<_, bool>(0))
        .unwrap_or(false);
    Ok(Some(ScamInfo {
        level: level.unwrap_or_else(|| Level::None.as_str().to_string()),
        reasons: reasons.and_then(|j| serde_json::from_str(&j).ok()).unwrap_or_default(),
        sender,
        allowed,
    }))
}

pub fn allow_sender(conn: &Connection, mail_id: &str) -> Result<String, String> {
    let err = |e: rusqlite::Error| e.to_string();
    let sender: String = conn
        .query_row("SELECT lower(trim(COALESCE(from_email, ''))) FROM mails WHERE id = ?1", params![mail_id], |r| r.get(0))
        .map_err(err)?;
    if sender.is_empty() {
        return Err("mail has no sender".into());
    }
    let tx = conn.unchecked_transaction().map_err(err)?;
    tx.execute("INSERT OR IGNORE INTO scam_allowlist (email) VALUES (?1)", params![sender]).map_err(err)?;
    tx.execute(
        "UPDATE mails SET scam_level = NULL, scam_reasons = NULL WHERE lower(trim(from_email)) = ?1",
        params![sender],
    )
    .map_err(err)?;
    tx.commit().map_err(err)?;
    Ok(sender)
}

fn stored_assessment(conn: &Connection, mail_id: &str) -> Result<(Option<String>, Vec<Reason>), String> {
    let (level, reasons) = conn
        .query_row("SELECT scam_level, scam_reasons FROM mails WHERE id = ?1", params![mail_id], |r| {
            Ok((r.get::<_, Option<String>>(0)?, r.get::<_, Option<String>>(1)?))
        })
        .map_err(|e| e.to_string())?;
    Ok((level, reasons.and_then(|j| serde_json::from_str(&j).ok()).unwrap_or_default()))
}

pub fn add_reasons(conn: &Connection, mail_id: &str, reasons: &[Reason]) -> Result<(), String> {
    let in_inbox: bool = conn
        .query_row(
            "SELECT COALESCE(f.folder_type, '') = 'inbox' FROM mails m JOIN folders f ON m.folder_id = f.id WHERE m.id = ?1",
            params![mail_id],
            |r| r.get(0),
        )
        .map_err(|e| e.to_string())?;
    let reasons: Vec<&Reason> = reasons.iter().filter(|r| r.code == "link_mismatch").collect();
    if !in_inbox || reasons.is_empty() {
        return Ok(());
    }

    let (sender, signal_headers, list_unsubscribe): (String, String, String) = conn
        .query_row(
            "SELECT lower(trim(COALESCE(from_email, ''))), COALESCE(signal_headers, ''), COALESCE(list_unsubscribe, '') FROM mails WHERE id = ?1",
            params![mail_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .map_err(|e| e.to_string())?;
    let allowed = conn
        .query_row("SELECT EXISTS(SELECT 1 FROM scam_allowlist WHERE email = ?1)", params![sender], |r| r.get::<_, bool>(0))
        .map_err(|e| e.to_string())?;
    if allowed || is_bulk_sender(&HeaderSignals::parse(&signal_headers, &list_unsubscribe)) {
        return Ok(());
    }

    let (mut level, mut stored) = stored_assessment(conn, mail_id)?;
    if level.is_none() {
        assess_rows(conn, &load_context(conn), 1, Some(mail_id), None).map_err(|e| e.to_string())?;
        (level, stored) = stored_assessment(conn, mail_id)?;
    }

    let mut added = Vec::new();
    for reason in reasons {
        if !stored.contains(reason) {
            stored.push((*reason).clone());
            added.push(reason);
        }
    }
    if added.is_empty() {
        return Ok(());
    }

    let current = level.as_deref().unwrap_or(Level::None.as_str());
    let next = if added.iter().any(|r| r.code == "link_mismatch") {
        Level::Warning.as_str()
    } else if current == Level::None.as_str() {
        Level::Caution.as_str()
    } else {
        current
    };
    conn.execute(
        "UPDATE mails SET scam_level = ?1, scam_reasons = ?2 WHERE id = ?3",
        params![next, reasons_json(&stored), mail_id],
    )
    .map_err(|e| e.to_string())?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::*;

    struct Fixture {
        db: Database,
        account: String,
        inbox: String,
    }

    fn fixture() -> Fixture {
        let db = temp_db();
        let (account, inbox) = {
            let conn = db.lock_db();
            let account = seed_account(&conn, "me@studio-halde.example");
            let inbox = seed_folder(&conn, &account, "inbox");
            (account, inbox)
        };
        Fixture { db, account, inbox }
    }

    fn inbox_mail<'a>(f: &'a Fixture, from: &'a str) -> SeedMail<'a> {
        SeedMail { account_id: &f.account, folder_id: &f.inbox, from_email: from, subject: "Hallo", ..Default::default() }
    }

    fn stored(conn: &Connection, id: &str) -> (Option<String>, Option<String>) {
        conn.query_row("SELECT scam_level, scam_reasons FROM mails WHERE id = ?1", params![id], |r| Ok((r.get(0)?, r.get(1)?))).unwrap()
    }

    fn run_all(conn: &Connection) -> usize {
        assess_batch(conn, &load_context(conn), BATCH).unwrap()
    }

    fn now() -> String {
        chrono::Utc::now().format("%Y-%m-%d %H:%M:%S").to_string()
    }

    const DMARC_FAIL: &str = r#"{"auth":{"dmarc":"fail"}}"#;

    #[test]
    fn context_collects_known_domains_and_addresses() {
        let f = fixture();
        let conn = f.db.lock_db();
        let sent = seed_folder(&conn, &f.account, "sent");
        let spam = seed_folder(&conn, &f.account, "spam");
        seed_mail(
            &conn,
            &SeedMail {
                folder_id: &sent,
                to_json: r#"[{"name":"Anna Weber","email":"Anna.Weber@Partner.example"}]"#,
                ..inbox_mail(&f, "me@studio-halde.example")
            },
        );
        for _ in 0..3 {
            seed_mail(&conn, &inbox_mail(&f, "rechnung@lieferant.example"));
        }
        for _ in 0..3 {
            seed_mail(&conn, &SeedMail { folder_id: &spam, ..inbox_mail(&f, "x@spam-versand.example") });
        }
        seed_mail(&conn, &inbox_mail(&f, "einmal@selten.example"));
        let now = now();
        for _ in 0..3 {
            seed_mail(&conn, &SeedMail { date: &now, ..inbox_mail(&f, "neu@frisch.example") });
        }
        conn.execute("INSERT INTO scam_allowlist (email) VALUES ('ok@freund.example')", []).unwrap();

        let ctx = load_context(&conn);
        assert!(ctx.own_domains.contains("studio-halde.example"));
        assert!(ctx.known_domains.contains("studio-halde.example"));
        assert!(ctx.known_domains.contains("partner.example"));
        assert!(ctx.known_domains.contains("lieferant.example"));
        assert!(!ctx.known_domains.contains("spam-versand.example"));
        assert!(!ctx.known_domains.contains("selten.example"));
        assert!(!ctx.known_domains.contains("frisch.example"));
        assert!(ctx.known_addresses.contains("anna.weber@partner.example"));
        assert!(ctx.known_addresses.contains("rechnung@lieferant.example"));
        assert!(!ctx.known_addresses.contains("einmal@selten.example"));
        assert!(ctx.allowed.contains("ok@freund.example"));
    }

    #[test]
    fn spoofed_own_domain_is_marked_warning_once() {
        let f = fixture();
        let conn = f.db.lock_db();
        let spoofed = seed_mail(&conn, &SeedMail { signal_headers: DMARC_FAIL, ..inbox_mail(&f, "buchhaltung@studio-halde.example") });
        let plain = seed_mail(&conn, &SeedMail { signal_headers: "{}", ..inbox_mail(&f, "anna.weber@partner.example") });

        assert_eq!(run_all(&conn), 2);
        let (level, reasons) = stored(&conn, &spoofed);
        assert_eq!(level.as_deref(), Some("warning"));
        assert!(reasons.unwrap().contains("auth_fail"));
        assert_eq!(stored(&conn, &plain).0.as_deref(), Some("none"));
        assert_eq!(run_all(&conn), 0);
    }

    #[test]
    fn only_pending_inbox_mails_are_assessed() {
        let f = fixture();
        let conn = f.db.lock_db();
        let spam = seed_folder(&conn, &f.account, "spam");
        let in_spam = seed_mail(&conn, &SeedMail { folder_id: &spam, signal_headers: DMARC_FAIL, ..inbox_mail(&f, "buchhaltung@studio-halde.example") });
        let done = seed_mail(&conn, &SeedMail { scam_level: Some("none"), signal_headers: DMARC_FAIL, ..inbox_mail(&f, "buchhaltung@studio-halde.example") });

        assert_eq!(run_all(&conn), 0);
        assert_eq!(stored(&conn, &in_spam).0, None);
        assert_eq!(stored(&conn, &done).0.as_deref(), Some("none"));
    }

    #[test]
    fn reply_to_and_name_are_part_of_the_input() {
        let f = fixture();
        let conn = f.db.lock_db();
        let id = seed_mail(
            &conn,
            &SeedMail {
                from_name: "Rechnungen finanzen@studio-halde.example",
                signal_headers: "{}",
                ..inbox_mail(&f, "x7@mailer.invalid")
            },
        );
        run_all(&conn);
        let (level, reasons) = stored(&conn, &id);
        assert_eq!(level.as_deref(), Some("warning"));
        assert!(reasons.unwrap().contains("name_has_other_address"));
    }

    #[test]
    fn allowing_a_sender_resets_and_silences_it() {
        let f = fixture();
        let conn = f.db.lock_db();
        let now = now();
        let recent = |from| SeedMail { date: &now, ..inbox_mail(&f, from) };
        let a = seed_mail(&conn, &recent("Service@Paypa1.com"));
        let b = seed_mail(&conn, &recent("service@paypa1.com"));
        let other = seed_mail(&conn, &recent("info@paypa1.com"));
        run_all(&conn);
        assert_eq!(stored(&conn, &a).0.as_deref(), Some("warning"));

        allow_sender(&conn, &a).unwrap();
        assert_eq!(stored(&conn, &a), (None, None));
        assert_eq!(stored(&conn, &b), (None, None));
        assert_ne!(stored(&conn, &other).0, None);

        assert_eq!(run_all(&conn), 2);
        assert_eq!(stored(&conn, &a).0.as_deref(), Some("none"));
        assert_eq!(stored(&conn, &b).0.as_deref(), Some("none"));
        let info = info(&conn, &a).unwrap().unwrap();
        assert!(info.allowed);
        assert_eq!(info.sender, "service@paypa1.com");
    }

    #[test]
    fn info_reports_level_and_reasons() {
        let f = fixture();
        let conn = f.db.lock_db();
        let id = seed_mail(&conn, &SeedMail { signal_headers: DMARC_FAIL, ..inbox_mail(&f, "buchhaltung@studio-halde.example") });
        run_all(&conn);
        let got = info(&conn, &id).unwrap().unwrap();
        assert_eq!(got.level, "warning");
        assert_eq!(got.reasons[0].code, "auth_fail");
        assert!(!got.allowed);
        assert!(info(&conn, "missing").unwrap().is_none());
    }

    #[test]
    fn added_reasons_are_appended_without_duplicates() {
        let f = fixture();
        let conn = f.db.lock_db();
        let id = seed_mail(&conn, &SeedMail { signal_headers: "{}", ..inbox_mail(&f, "anna.weber@partner.example") });
        run_all(&conn);
        assert_eq!(stored(&conn, &id).0.as_deref(), Some("none"));

        let link = Reason::new("link_mismatch").with("shown", "bank.example").with("target", "evil.invalid");
        add_reasons(&conn, &id, &[link.clone()]).unwrap();
        add_reasons(&conn, &id, &[link.clone()]).unwrap();
        let other = Reason::new("link_mismatch").with("shown", "bank.example").with("target", "other.invalid");
        add_reasons(&conn, &id, &[other]).unwrap();

        let got = info(&conn, &id).unwrap().unwrap();
        assert_eq!(got.level, "warning");
        assert_eq!(got.reasons.len(), 2);
        assert_eq!(got.reasons[0], link);
    }

    #[test]
    fn added_reasons_keep_existing_ones_and_never_lower_the_level() {
        let f = fixture();
        let conn = f.db.lock_db();
        let id = seed_mail(&conn, &SeedMail { signal_headers: DMARC_FAIL, ..inbox_mail(&f, "buchhaltung@studio-halde.example") });
        run_all(&conn);
        add_reasons(&conn, &id, &[Reason::new("link_mismatch").with("target", "evil.invalid")]).unwrap();
        let got = info(&conn, &id).unwrap().unwrap();
        assert_eq!(got.level, "warning");
        assert_eq!(got.reasons.iter().map(|r| r.code.as_str()).collect::<Vec<_>>(), ["auth_fail", "link_mismatch"]);
    }

    #[test]
    fn reasons_for_a_pending_mail_are_added_to_its_assessment() {
        let f = fixture();
        let conn = f.db.lock_db();
        let id = seed_mail(&conn, &SeedMail { signal_headers: DMARC_FAIL, ..inbox_mail(&f, "buchhaltung@studio-halde.example") });
        add_reasons(&conn, &id, &[Reason::new("link_mismatch").with("target", "evil.invalid")]).unwrap();
        let got = info(&conn, &id).unwrap().unwrap();
        assert_eq!(got.reasons.len(), 2);
    }

    #[test]
    fn only_link_mismatch_reasons_are_accepted() {
        let f = fixture();
        let conn = f.db.lock_db();
        let id = seed_mail(&conn, &SeedMail { signal_headers: "{}", ..inbox_mail(&f, "anna.weber@partner.example") });
        run_all(&conn);

        add_reasons(&conn, &id, &[Reason::new("auth_fail"), Reason::new("made_up")]).unwrap();
        let got = info(&conn, &id).unwrap().unwrap();
        assert_eq!(got.level, "none");
        assert!(got.reasons.is_empty());

        add_reasons(&conn, &id, &[Reason::new("made_up"), Reason::new("link_mismatch").with("target", "evil.invalid")]).unwrap();
        let got = info(&conn, &id).unwrap().unwrap();
        assert_eq!(got.level, "warning");
        assert_eq!(got.reasons.iter().map(|r| r.code.as_str()).collect::<Vec<_>>(), ["link_mismatch"]);
    }

    #[test]
    fn reasons_for_mails_outside_the_inbox_are_ignored() {
        let f = fixture();
        let conn = f.db.lock_db();
        let sent = seed_folder(&conn, &f.account, "sent");
        let id = seed_mail(&conn, &SeedMail { folder_id: &sent, signal_headers: "{}", ..inbox_mail(&f, "me@studio-halde.example") });

        add_reasons(&conn, &id, &[Reason::new("link_mismatch").with("target", "evil.invalid")]).unwrap();
        assert_eq!(stored(&conn, &id), (None, None));
    }

    #[test]
    fn allowed_sender_gets_no_added_reasons() {
        let f = fixture();
        let conn = f.db.lock_db();
        let id = seed_mail(&conn, &SeedMail { signal_headers: "{}", ..inbox_mail(&f, "Service@Fremd.example") });
        allow_sender(&conn, &id).unwrap();
        add_reasons(&conn, &id, &[Reason::new("link_mismatch").with("target", "evil.invalid")]).unwrap();
        assert_eq!(stored(&conn, &id), (None, None));
    }

    #[test]
    fn bulk_mail_gets_no_link_mismatch() {
        let f = fixture();
        let conn = f.db.lock_db();
        let link = [Reason::new("link_mismatch").with("target", "evil.invalid")];
        let list = seed_mail(&conn, &SeedMail { signal_headers: r#"{"list-id":"<news.fremd.example>"}"#, ..inbox_mail(&f, "news@fremd.example") });
        let esp = seed_mail(&conn, &SeedMail { signal_headers: r#"{"x-mailgun-sid":"abc"}"#, ..inbox_mail(&f, "news@fremd.example") });
        let unsub = seed_mail(&conn, &SeedMail { signal_headers: "{}", list_unsubscribe: "<mailto:u@fremd.example>", ..inbox_mail(&f, "news@fremd.example") });
        let plain = seed_mail(&conn, &SeedMail { signal_headers: "{}", ..inbox_mail(&f, "news@fremd.example") });
        for id in [&list, &esp, &unsub, &plain] {
            add_reasons(&conn, id, &link).unwrap();
        }
        for id in [&list, &esp, &unsub] {
            assert!(!info(&conn, id).unwrap().unwrap().reasons.iter().any(|r| r.code == "link_mismatch"));
        }
        assert_eq!(stored(&conn, &plain).0.as_deref(), Some("warning"));
    }

    #[test]
    fn unknown_mail_is_an_error() {
        let f = fixture();
        let conn = f.db.lock_db();
        assert!(allow_sender(&conn, "missing").is_err());
        assert!(add_reasons(&conn, "missing", &[Reason::new("link_mismatch")]).is_err());
    }

    #[test]
    fn concurrent_run_is_skipped() {
        let f = fixture();
        seed_mail(&f.db.lock_db(), &SeedMail { signal_headers: DMARC_FAIL, ..inbox_mail(&f, "buchhaltung@studio-halde.example") });
        RUNNING.store(true, Ordering::SeqCst);
        let skipped = assess_all_pending(&f.db);
        RUNNING.store(false, Ordering::SeqCst);
        assert_eq!(skipped, 0);
        assert_eq!(assess_all_pending(&f.db), 1);
    }
}
