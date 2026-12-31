use crate::db::Database;
use crate::models::{normalize_mail_text_size, AppSettings};
use tauri::State;
use tauri_plugin_autostart::ManagerExt;

fn normalize_choice(value: String, allowed: &[&str], default: &str) -> String {
    if allowed.contains(&value.as_str()) {
        value
    } else {
        default.to_string()
    }
}

#[tauri::command(async)]
pub fn get_app_settings(db: State<'_, Database>) -> Result<AppSettings, String> {
    super::catch_panic(|| {
        let conn = db.lock_db();

        // One round-trip for the whole table instead of one query_row per key.
        let mut values = std::collections::HashMap::<String, String>::new();
        let mut stmt = conn
            .prepare("SELECT key, value FROM app_settings")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |row| Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?)))
            .map_err(|e| e.to_string())?;
        for row in rows.flatten() {
            values.insert(row.0, row.1);
        }

        let get_bool = |key: &str, default: bool| -> bool {
            values.get(key).map(|v| v == "true" || v == "1").unwrap_or(default)
        };
        let get_string = |key: &str, default: &str| -> String {
            values.get(key).cloned().unwrap_or_else(|| default.to_string())
        };
        let get_u32 = |key: &str, default: u32| -> u32 {
            values.get(key).and_then(|v| v.parse().ok()).unwrap_or(default)
        };

        Ok(AppSettings {
            launch_on_startup: get_bool("launch_on_startup", false),
            show_in_tray: get_bool("show_in_tray", true),
            // None = never chosen; the frontend falls back to the OS clock convention
            use_24h_clock: values.get("use_24h_clock").map(|v| v == "true" || v == "1"),
            show_all_unread_counts: get_bool("show_all_unread_counts", false),
            show_cleanup_counts: get_bool("show_cleanup_counts", true),
            show_starred_count: get_bool("show_starred_count", false),
            notifications_enabled: get_bool("notifications_enabled", true),
            notification_sound: get_bool("notification_sound", true),
            language: get_string("language", "system"),
            density: get_string("density", "comfortable"),
            accent_color: get_string("accent_color", "terracotta"),
            ai_enabled: get_bool("ai_enabled", false),
            ollama_url: get_string("ollama_url", "http://localhost:11434"),
            ai_model: get_string("ai_model", ""),
            undo_send_delay: get_u32("undo_send_delay", 5),
            // "" = never explicitly set — the frontend must not override localStorage with it
            theme_mode: get_string("theme_mode", ""),
            transparent_sidebar: get_bool("transparent_sidebar", true),
            strip_tracking_params: get_bool("strip_tracking_params", true),
            use_system_font: get_bool("use_system_font", false),
            compose_font: get_string("compose_font", "prudii"),
            compose_font_size: get_u32("compose_font_size", 11),
            mail_sort: get_string("mail_sort", "date_desc"),
            thread_view: get_string("thread_view", "classic"),
            sorting_enabled: get_bool("sorting_enabled", true),
            hidden_categories: values
                .get("hidden_categories")
                .and_then(|v| serde_json::from_str(v).ok())
                .unwrap_or_default(),
            hide_starred_in_inbox: get_bool(crate::inbox_view::SETTING, false),
            compose_docked: get_bool("compose_docked", false),
            mail_text_size: normalize_mail_text_size(get_u32("mail_text_size", 100)),
            seasons_enabled: get_bool("seasons_enabled", false),
            seasons_mode: normalize_choice(
                get_string("seasons_mode", "auto"),
                &["auto", "spring", "summer", "autumn", "winter"],
                "auto",
            ),
            seasons_intensity: normalize_choice(
                get_string("seasons_intensity", "normal"),
                &["subtle", "normal", "lots"],
                "normal",
            ),
            seasons_pointer: get_bool("seasons_pointer", true),
            seasons_sidebar_object: get_bool("seasons_sidebar_object", true),
            seasons_send_plane: get_bool("seasons_send_plane", true),
            seasons_empty_scene: get_bool("seasons_empty_scene", true),
            seasons_occasions: get_bool("seasons_occasions", true),
            seasons_folder_hats: get_bool("seasons_folder_hats", true),
        })
    })
}

#[tauri::command(async)]
pub fn update_app_settings(
    db: State<'_, Database>,
    app: tauri::AppHandle,
    settings: AppSettings,
) -> Result<(), String> {
    super::catch_panic(|| {
        let conn = db.lock_db();
        conn.execute_batch("BEGIN").map_err(|e| e.to_string())?;

        fn set_setting(conn: &rusqlite::Connection, key: &str, value: bool) -> Result<(), String> {
            conn.execute(
                "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
                rusqlite::params![key, if value { "true" } else { "false" }],
            )
            .map_err(|e| e.to_string())?;
            Ok(())
        }

        set_setting(&conn, "launch_on_startup", settings.launch_on_startup)?;
        set_setting(&conn, "show_in_tray", settings.show_in_tray)?;
        if let Some(use_24h) = settings.use_24h_clock {
            set_setting(&conn, "use_24h_clock", use_24h)?;
        }
        set_setting(&conn, "show_all_unread_counts", settings.show_all_unread_counts)?;
        set_setting(&conn, "show_cleanup_counts", settings.show_cleanup_counts)?;
        set_setting(&conn, "show_starred_count", settings.show_starred_count)?;
        set_setting(&conn, "notifications_enabled", settings.notifications_enabled)?;
        set_setting(&conn, "notification_sound", settings.notification_sound)?;
        set_setting(&conn, "transparent_sidebar", settings.transparent_sidebar)?;
        set_setting(&conn, "strip_tracking_params", settings.strip_tracking_params)?;
        set_setting(&conn, "use_system_font", settings.use_system_font)?;
        set_setting(&conn, crate::inbox_view::SETTING, settings.hide_starred_in_inbox)?;
        set_setting(&conn, "compose_docked", settings.compose_docked)?;
        set_setting(&conn, "seasons_enabled", settings.seasons_enabled)?;
        set_setting(&conn, "seasons_pointer", settings.seasons_pointer)?;
        set_setting(&conn, "seasons_sidebar_object", settings.seasons_sidebar_object)?;
        set_setting(&conn, "seasons_send_plane", settings.seasons_send_plane)?;
        set_setting(&conn, "seasons_empty_scene", settings.seasons_empty_scene)?;
        set_setting(&conn, "seasons_occasions", settings.seasons_occasions)?;
        set_setting(&conn, "seasons_folder_hats", settings.seasons_folder_hats)?;
        for (key, value) in [
            ("seasons_mode", &settings.seasons_mode),
            ("seasons_intensity", &settings.seasons_intensity),
        ] {
            conn.execute(
                "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
                rusqlite::params![key, value],
            )
            .map_err(|e| e.to_string())?;
        }

        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["language", &settings.language],
        )
        .map_err(|e| e.to_string())?;

        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["density", &settings.density],
        )
        .map_err(|e| e.to_string())?;

        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["accent_color", &settings.accent_color],
        )
        .map_err(|e| e.to_string())?;

        set_setting(&conn, "ai_enabled", settings.ai_enabled)?;

        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["ollama_url", &settings.ollama_url],
        )
        .map_err(|e| e.to_string())?;

        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["ai_model", &settings.ai_model],
        )
        .map_err(|e| e.to_string())?;

        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["undo_send_delay", settings.undo_send_delay.to_string()],
        )
        .map_err(|e| e.to_string())?;

        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["theme_mode", &settings.theme_mode],
        )
        .map_err(|e| e.to_string())?;

        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["compose_font", &settings.compose_font],
        )
        .map_err(|e| e.to_string())?;

        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["compose_font_size", settings.compose_font_size.to_string()],
        )
        .map_err(|e| e.to_string())?;

        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["mail_sort", &settings.mail_sort],
        )
        .map_err(|e| e.to_string())?;

        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["thread_view", &settings.thread_view],
        )
        .map_err(|e| e.to_string())?;

        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["mail_text_size", normalize_mail_text_size(settings.mail_text_size).to_string()],
        )
        .map_err(|e| e.to_string())?;

        set_setting(&conn, "sorting_enabled", settings.sorting_enabled)?;
        conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value) VALUES (?1, ?2)",
            rusqlite::params!["hidden_categories", serde_json::to_string(&settings.hidden_categories).map_err(|e| e.to_string())?],
        )
        .map_err(|e| e.to_string())?;

        conn.execute_batch("COMMIT").map_err(|e| e.to_string())?;
        drop(conn);

        // Update autostart setting (skip in dev builds to avoid registering debug exe path)
        if !cfg!(debug_assertions) {
            let autostart = app.autolaunch();
            if settings.launch_on_startup {
                let _ = autostart.enable();
            } else {
                let _ = autostart.disable();
            }
        }

        Ok(())
    })
}
