use crate::db::Database;
use crate::scam::store::{self, ScamInfo};
use crate::scam::Reason;
use rusqlite::Connection;
use tauri::State;

#[tauri::command(async)]
pub fn assess_pending_scam_mails(db: State<'_, Database>) -> Result<u32, String> {
    super::catch_panic(|| Ok(store::assess_all_pending(&db) as u32))
}

#[tauri::command(async)]
pub fn get_scam_info(db: State<'_, Database>, mail_id: String) -> Result<Option<ScamInfo>, String> {
    super::catch_panic(|| store::info(&db.lock_db(), &mail_id).map_err(|e| e.to_string()))
}

pub(crate) fn allow_sender_and_reassess(conn: &Connection, mail_id: &str) -> Result<(), String> {
    let sender = store::allow_sender(conn, mail_id)?;
    let ctx = store::load_context(conn);
    while store::assess_sender_batch(conn, &ctx, &sender, store::BATCH).map_err(|e| e.to_string())? > 0 {}
    Ok(())
}

#[tauri::command(async)]
pub fn allow_scam_sender(db: State<'_, Database>, mail_id: String) -> Result<(), String> {
    super::catch_panic(|| allow_sender_and_reassess(&db.lock_db(), &mail_id))
}

#[tauri::command(async)]
pub fn add_scam_reasons(db: State<'_, Database>, mail_id: String, reasons: Vec<Reason>) -> Result<(), String> {
    super::catch_panic(|| store::add_reasons(&db.lock_db(), &mail_id, &reasons))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::*;

    #[test]
    fn allowing_a_sender_leaves_other_pending_mails_alone() {
        let db = temp_db();
        let conn = db.lock_db();
        let account = seed_account(&conn, "me@studio-halde.example");
        let inbox = seed_folder(&conn, &account, "inbox");
        let mail = |from: &'static str| SeedMail { account_id: &account, folder_id: &inbox, from_email: from, ..Default::default() };
        let a = seed_mail(&conn, &mail("service@paypa1.com"));
        let pending = seed_mail(&conn, &mail("anna.weber@partner.example"));

        allow_sender_and_reassess(&conn, &a).unwrap();

        assert_eq!(store::info(&conn, &a).unwrap().unwrap().level, "none");
        let level: Option<String> = conn.query_row("SELECT scam_level FROM mails WHERE id = ?1", [&pending], |r| r.get(0)).unwrap();
        assert_eq!(level, None);
    }

    #[test]
    fn allowing_a_sender_reassesses_its_mails_at_once() {
        let db = temp_db();
        let conn = db.lock_db();
        let account = seed_account(&conn, "me@studio-halde.example");
        let inbox = seed_folder(&conn, &account, "inbox");
        let now = chrono::Utc::now().format("%Y-%m-%d %H:%M:%S").to_string();
        let mail = |from: &'static str| SeedMail { account_id: &account, folder_id: &inbox, from_email: from, date: &now, ..Default::default() };
        let a = seed_mail(&conn, &mail("service@paypa1.com"));
        let b = seed_mail(&conn, &mail("service@paypa1.com"));
        let other = seed_mail(&conn, &mail("info@paypa1.com"));
        store::assess_batch(&conn, &store::load_context(&conn), store::BATCH).unwrap();
        assert_eq!(store::info(&conn, &a).unwrap().unwrap().level, "warning");

        allow_sender_and_reassess(&conn, &a).unwrap();

        for id in [&a, &b] {
            let info = store::info(&conn, id).unwrap().unwrap();
            assert_eq!(info.level, "none");
            assert!(info.allowed);
        }
        assert_eq!(store::info(&conn, &other).unwrap().unwrap().level, "warning");
    }
}
