# Prudii Mail für Android: Plan

> **Für Worker:** Pflicht-Skill `superpowers:subagent-driven-development`. Lies nur „Regeln für alle Etappen“, deine Etappe und den „Stand“. Schritte haben Kästchen (`- [ ]`) zum Abhaken.

**Ziel:** Eine native Android-App in Kotlin, die Mails direkt beim Anbieter holt und neue Mails meldet, ohne eigenen Server.

**Architektur:** Kotlin und Compose im Ordner `android/` dieses Repos. Das Handy spricht direkt mit IMAP, SMTP, POP3 und Microsoft Graph. Ein zentraler Planer entscheidet je Konto zwischen Dauerverbindung, 5-Minuten-Wecker und WorkManager.

**Technik:** Kotlin, Jetpack Compose, Room, Hilt, WorkManager, Angus Mail, OkHttp, jsoup. Versionen stehen in Abschnitt 4.

**Auftrag:** Bestandsaufnahme und Plan für die Android-App; die Abrufzeit soll einstellbar sein (etwa 5, 15 und 30 Minuten). Diese Datei ist Auftrag und Plan zugleich. Stand der Recherche: 22.12.2026, App-Version 1.9.8.

**Abkürzung:** `st/` steht für `src-tauri/src/`.

---

## Das Wichtigste zuerst

- **Prudii hat keinen Mail-Server.** Echtes Push über Google (FCM) braucht aber einen. Der Server müsste die Zugangsdaten der Nutzer kennen, und das bräche das README-Versprechen „No server ever sees them“ (`README.md:40`).
- **Empfehlung: kein Server, sondern eine Auswahl je Konto:**
  - **Sofort** für IMAP und Gmail: Das Handy hält eine Verbindung offen. Dafür gibt es eine kleine dauerhafte Benachrichtigung.
  - **Alle 5 Minuten**: mit genauen Weckern. Der Nutzer muss einmal den Akku auf „Uneingeschränkt“ stellen. Eine dauerhafte Benachrichtigung ist nicht nötig.
  - **15, 30 oder 60 Minuten**: sparsam und ohne Sonderrechte. Im Tiefschlaf des Handys kommen Mails später.
  - **Nur von Hand**.
- **Zuerst wird gemessen.** Etappe 1 baut nur den Abruf und testet ihn über Nacht auf echten Handys. Erst danach lohnt sich der Rest.

---

## 1. Was Prudii Mail heute kann

### 1.1 Aufbau

Prudii ist eine Tauri-2-App: Kern in Rust, Oberfläche in React, Daten in SQLite. Einen Android-Teil gibt es nicht.

### 1.2 Konten und Anmeldung

| Thema | Stand | Fundstelle |
|---|---|---|
| Anbieter-Vorlagen | Google, Microsoft, Apple, Fastmail, Proton (über Bridge), WEB.DE, GMX, eigener Server | `src/lib/providers.ts:21-135` |
| Automatische Server-Suche | nicht vorhanden | Suche nach `autoconfig`/`autodiscover` ohne Treffer |
| Google | OAuth mit PKCE, danach Gmail-REST; Rechte `https://mail.google.com/`, `openid`, `email` | `st/oauth.rs:28-31,60,141` |
| Microsoft | OAuth, danach Graph; `Mail.ReadWrite`, `Mail.Send`, `offline_access`, `openid`, `email` | `st/oauth.rs:42-47` |
| Rücksprung nach der Anmeldung | lokaler Port am PC | `st/oauth.rs:157,193` |
| Token erneuern | vorhanden | `st/oauth.rs:313`, `st/credentials.rs:312` |

Android braucht **eigene OAuth-Clients** bei Google und Microsoft. Die Desktop-Clients passen nicht, weil Google den Rücksprung über einen lokalen Port auf Android nicht mehr vorsieht [Q12].

### 1.3 Protokolle und Abruf

| Thema | Stand | Fundstelle |
|---|---|---|
| Takt | je Konto 0, 1, 5, 15, 30 oder 60 Minuten; Standard 5; 0 = von Hand | `src/components/settings/SettingsPanel.tsx:68-75`, `st/db/mod.rs:80` |
| Wer den Takt gibt | die React-Oberfläche: erste Prüfung nach 5 s, dann alle 30 s | `src/hooks/useAutoSync.ts:84-93` |
| IMAP IDLE | nur INBOX, eigene Verbindung, alle 25 min erneuert, nach Fehlern längere Pausen bis 300 s | `st/idle.rs:66,148` |
| IDLE bei Google/Microsoft mit OAuth | nein, dort nur Takt | `st/commands/sync.rs`, um Zeile 946 |
| IMAP: Änderung erkennen | `STATUS (UIDNEXT UIDVALIDITY MESSAGES)`, neue Mails über `UID SEARCH`, Flags über den ganzen Ordner | `st/imap/mod.rs:431-453,660-666,788-792` |
| Neue `UIDVALIDITY` | Ordner wird verworfen und neu geladen | `st/imap/mod.rs:707` |
| Erster Abruf | alle Kopfzeilen, keine Grenze, je 500 | `st/imap/mod.rs:806,834` |
| Gmail | `historyId`, bei Ablauf voller Abgleich | `st/gmail/api.rs:368`, `st/gmail/sync.rs:672` |
| Outlook | Delta-Link je Ordner, bei Fehler 410 neu | `st/outlook/api.rs:533` |
| POP3 | Vergleich über UIDL; behalten, nach Abruf oder nach Tagen löschen | `st/pop3/sync.rs:50-90,494-501` |
| POP3: Löschen auf dem Server | nur wenn die Mail lokal gesichert ist; dazu ein sichtbarer Warnhinweis | `st/pop3/sync.rs:147`, `st/pop3/store.rs:70` |
| Verschlüsselte Leitung | IMAP nur mit direktem TLS; SMTP mit SSL oder STARTTLS; POP3 auch mit STLS | `st/imap/client.rs:91-103`, `st/smtp/mod.rs:247-260`, `st/pop3/client.rs:197` |

**Offline-Aktionen:** Gelesen, Stern, Archiv, Papierkorb und Löschen landen in `pending_ops` (`st/db/schema.sql:154-164`). Nach 10 Fehlversuchen gehen sie aber verloren:
- Outlook löscht sie (`st/commands/sync.rs:216-227`).
- IMAP lässt sie liegen und versucht sie nie wieder (`st/commands/sync.rs:333-338`).

**Senden:** Es gibt keinen echten Postausgang (`st/commands/send.rs:175`). „Rückgängig“ ist eine Pause von 5 s in der Oberfläche. Geplantes Senden geht nur, solange die App läuft (`st/lib.rs:777-785`). Eine Sperre gegen doppeltes Senden wurde nicht gefunden.

### 1.4 Daten und Verschlüsselung

- Datenbank `prudii.db`, Schema-Version 52, Volltextsuche mit FTS5, **nicht verschlüsselt** (`st/db/mod.rs:9,21,27-34`, `st/db/schema.sql:104`).
- PGP und S/MIME gibt es nicht. `src-tauri/tauri.conf.json:37` nennt „end-to-end encryption“, dazu wurde im Code nichts gefunden.
- Das Backup ist ein ZIP mit lesbarem JSON. **Zugangsdaten können auf Wunsch hinein**, dann verschlüsselt (PBKDF2-SHA256 mit 600.000 Runden, AES-256-GCM), mit einem Passwort ab 8 Zeichen (`st/commands/backup.rs:150-155,341-345,1970-2000`, `st/crypto.rs:11-92`).

### 1.5 Backend

Für Mails gibt es **kein Backend**. `api.prudii.com` dient nur Anmeldung, Lizenz, Team und Schaltern (`st/commands/license.rs:16`, `st/commands/team.rs:60-122`, `st/commands/app_config.rs:35-57`). Bezahlt ist nur „Team“ mit gemeinsamem Postfach und Zuweisungen. Die Lizenz ist an ein Gerät gebunden und läuft ohne Netz 14 Tage weiter (`st/license/token.rs:44-90`, `st/license/mod.rs:14`).

### 1.6 Weitere Funktionen

- **Lesen:** gemeinsamer Posteingang (`src/components/layout/Sidebar.tsx:1035`), Unterhaltungen, Suche, Anhänge, Schutz vor Trackern, Betrugswarnung (`st/scam/`).
- **Ordnen:** Regeln, Kategorien, Zurückstellen, Anheften, Abmelden von Newslettern.
- **Schreiben:** Signaturen, Vorlagen, Abwesenheit über ManageSieve, geplantes Senden.
- **Daneben:** Aufgaben, lokaler Kalender mit ICS-Abo, Kontakte, Export. Die Befehle stehen in `st/lib.rs:1124-1284`.
- **KI:** nur lokal über Ollama (`st/commands/ai.rs:75-82`).
- **Sprachen:** en, de, es, fr, pt, ru, zh (`src/lib/i18n.ts:3-20`).

**Wichtig für den Nutzer:** Zwischen Geräten gleichen sich nur Dinge ab, die auf dem Mail-Server liegen: gelesen, Stern, Ordner, Abwesenheit. Regeln, Aufgaben, Kalender, Signaturen, Vorlagen, Zurückgestelltes und Einstellungen bleiben auf dem Gerät.

---

## 2. Was in die Android-App gehört (Vorschlag)

| Version 1 | Später | Nicht |
|---|---|---|
| IMAP/SMTP mit Passwort | Outlook über Graph | KI über Ollama (läuft am PC) |
| Gmail über Google-Anmeldung | POP3 mit Quellen-Regel und Warnhinweis | Proton Bridge (läuft am PC) |
| Gemeinsamer Posteingang, Ordner, Unterhaltungen | Übernahme aus dem PC-Backup | eigener Updater |
| Lesen, Suchen, Anhänge | Zurückstellen, Vorlagen, geplantes Senden | Export, mehrere Fenster |
| Schreiben, Antworten, Weiterleiten, Signatur | Kategorien, Abmelden, Regeln, Abwesenheit | eigener Mail-Server oder Push-Dienst |
| Gelesen, Stern, Archiv, Verschieben, Löschen, auch offline | Aufgaben und Kalender | |
| Benachrichtigung mit Knöpfen, Abrufzeit je Konto | Team und Lizenz | |
| Tracker-Schutz, Betrugswarnung, hell/dunkel, 7 Sprachen | | |

Anders als am Desktop:
- **Bilder aus dem Netz** sind zuerst blockiert. Am Desktop lädt die App sie standardmäßig (`st/db/mod.rs:87`).
- **Erster Abruf** nur die letzten 90 Tage; ältere Mails kommen auf Wunsch nach.
- **Offline-Aktionen** gehen nie still verloren. Was nicht klappt, zeigt die App.
- **Senden** bekommt einen echten Postausgang.

---

## 3. Abruf ohne Push-Server

### 3.1 Die Android-Regeln

- **Doze (Tiefschlaf):** Liegt das Handy still, sperrt Android Netz, Wecker und Jobs und öffnet nur kurze Fenster [Q1].
- **WorkManager:** wiederholt frühestens alle 15 Minuten und wartet im Doze auf ein Fenster [Q2].
- **App Standby:** Selten genutzte Apps dürfen weniger. In der Stufe „selten“ gibt es 1 Wecker je Stunde und kein Netz, in „eingeschränkt“ 1 Wecker am Tag [Q3][Q4].
- **Wecker im Doze:** ohne Sonderrecht höchstens 7 je Stunde [Q3]. Die Doku nennt an anderen Stellen Abstände von 9 bis 15 Minuten [Q1][Q5]. Darauf lassen sich 5 Minuten nicht bauen.
- **Akku „Uneingeschränkt“:** Der Nutzer nimmt die App von der Akku-Optimierung aus. Danach gilt:
  - Netz und Wakelocks sind auch im Doze erlaubt [Q1].
  - Für Wecker gibt es laut Doku keine Grenze [Q3].
  - Genaue Wecker gehen ohne die Extra-Berechtigung [Q5].
  - Dienste dürfen aus dem Hintergrund starten [Q6].
- **Vordergrunddienst:**
  - `dataSync` endet nach 6 Stunden am Tag und ist für Dauerbetrieb ungeeignet [Q7].
  - `specialUse` hat keine solche Grenze, Google prüft den Grund aber im Play Store [Q8].
  - `shortService` darf etwa 3 Minuten laufen und braucht keine Extra-Berechtigung [Q8].
- **Play-Regel:** Den direkten Dialog für die Akku-Ausnahme erlaubt Google nur, wenn die Kernfunktion sonst leidet. E-Mail steht nicht in der Beispieltabelle. Der Weg über die Systemeinstellungen ist den meisten Apps erlaubt [Q1]. **Wir nehmen die Systemeinstellungen.**
- **`USE_EXACT_ALARM`** ist nur für Wecker- und Kalender-Apps erlaubt [Q9]. Wir nutzen es nicht.

### 3.2 Die Wege im Vergleich

„Weckungen“ sind gerechnet, nicht gemessen. „Wachzeit“ nimmt 10 Sekunden je Weckung an.

| Weg | Neue Mail kommt nach | Weckungen/Tag | Wachzeit/Tag | Dauerhafte Benachrichtigung | Grenze |
|---|---|---|---|---|---|
| **Sofort** (IDLE im `specialUse`-Dienst) | meist Sekunden | etwa 58, dazu eine je Mail | etwa 10 min | **ja** | nur IMAP; Play-Prüfung; Hersteller können den Dienst stoppen |
| **5 min** (genauer Wecker) | bis etwa 5 min | 288 | etwa 48 min | **nein**, höchstens kurz beim Abruf | nur mit Akku „Uneingeschränkt“ |
| **15 min** (WorkManager) | wach bis etwa 15 min, im Doze deutlich später | bis 96 | bis 16 min | nein | Android bündelt und verschiebt |
| **30 min** (WorkManager) | wach bis etwa 30 min, im Doze später | bis 48 | bis 8 min | nein | wie oben |
| Push über eigenen Server | Sekunden | je Mail | gering | nein | **ausgeschlossen:** Server mit Zugangsdaten der Nutzer |

**Zum Akku:** Eine Prozentzahl wäre heute geraten. Klar ist: 5 Minuten weckt das Handy dreimal so oft wie 15 Minuten, und „Sofort“ weckt es oft seltener als der 5-Minuten-Takt. Thunderbird berichtet aus einem einzelnen privaten Test, dass zwischen 15-Minuten-Abruf und IDLE kein Unterschied zu merken war [Q10]. Etappe 1 misst es für Prudii.

### 3.3 Empfehlung

**Kein Server. „Sofort“ als Vorschlag für IMAP und Gmail, sonst 5 Minuten mit Akku-Freigabe oder 15 Minuten ohne.** Die App fragt beim ersten Konto und erklärt beide Folgen in einem Satz.

### 3.4 So geht „alle 5 Minuten“ zuverlässig, auch im Doze

1. Der Nutzer wählt 5 Minuten. Die App erklärt den Grund und öffnet die Akku-Einstellung. Danach prüft sie `isIgnoringBatteryOptimizations`.
2. Die App stellt **einen** Wecker mit `setExactAndAllowWhileIdle` für das nächste fällige Konto. Alle fälligen Konten laufen zusammen.
3. Klingelt er, stellt die App **zuerst den nächsten Wecker** und startet dann den Abruf. So reißt die Kette auch bei einem Absturz nicht.
4. Der Abruf läuft als `shortService` mit eigener Grenze von 90 Sekunden. Android zeigt solche Benachrichtigungen meist erst nach 10 Sekunden [Q11]. Bei kurzen Abrufen sieht der Nutzer darum meist nichts.
5. Nach Neustart, App-Update und Änderung der Uhrzeit baut die App die Kette neu auf.
6. Ein WorkManager-Job alle 15 Minuten prüft, ob die Kette noch lebt, und repariert sie.
7. **Ohne Akku-Freigabe** verspricht die App keine 5 Minuten. Sie holt alle 15 Minuten und zeigt: „Zurzeit alle 15 Minuten. Für 5 Minuten Akku freigeben.“
8. **Reservelösung** für schwierige Handys: Schalter „Dauerhaft aktiv halten“. Dann läuft der Dienst durch, mit dauerhafter Benachrichtigung.

Läuft wegen eines anderen Kontos schon „Sofort“, holt derselbe Dienst auch die Takt-Konten ab.

### 3.5 So geht „Sofort“

- Eine IDLE-Verbindung je Konto, nur für INBOX. Andere Ordner kommen alle 15 Minuten.
- Erneuern spätestens nach 25 Minuten, gemeinsam für alle Konten mit einem Wecker.
- Viele Netze trennen stille Verbindungen früher. Bricht eine Verbindung zweimal vor dem Erneuern ab, wird der Abstand halbiert, mindestens aber 5 Minuten.
- Nach Netzwechsel sofort neu verbinden. Nach Fehlern warten: 30 s, 60 s, 120 s, höchstens 300 s.
- Wakelock nur beim Arbeiten, nicht beim Warten.
- Kann der Server kein IDLE, wechselt das Konto auf 5 oder 15 Minuten und sagt das.

### 3.6 Was offen ist, bis gemessen wurde

- Die Android-Doku ist sich uneinig, ob ein Vordergrunddienst **ohne** Akku-Freigabe im Doze Netz hat [Q1][Q3].
- Samsung und Xiaomi stoppen Apps zusätzlich. Samsung hat zugesagt, dass Dienste von Apps ab Ziel-Android 14 seit One UI 6 laufen. Für die neuesten Versionen gibt es keine geprüfte Aussage [Q13].
- Wie lange Gmail eine IDLE-Verbindung mit OAuth hält. Vermutung: etwa eine Stunde, dann neu anmelden.
- Ob Outlook über IMAP brauchbar IDLE kann. Darum planen wir dort Graph mit Takt.

---

## 4. Architektur, Bibliotheken und Etappen

### 4.1 Entscheidungen

| Frage | Entscheidung | Grund |
|---|---|---|
| Ort | Ordner `android/` in diesem Repo | gemeinsame Testdaten mit dem Rust-Kern |
| Rust-Kern mitnutzen | nein | gewünscht ist Kotlin; der Abruf hängt am Desktop-Rahmen (`st/commands/*`, `st/idle.rs`) |
| Regeln aus Rust | nach Kotlin übertragen, gegen dieselben JSON-Testfälle geprüft | gilt für `st/scam/`, später `st/categorize/`, `st/sieve/` |
| Gmail | IMAP mit XOAUTH2 statt REST | eine Maschine für alle IMAP-Konten, IDLE inklusive |
| Google-Anmeldung | `AuthorizationClient` der Play-Dienste; ohne Play-Dienste App-Passwort | von Google für Android vorgesehen [Q12] |
| Outlook | Graph mit Delta-Links, Anmeldung mit MSAL | IDLE dort ungeklärt |
| Zugangsdaten | AES-GCM mit Schlüssel aus dem Android Keystore, nie im Klartext | `security-crypto` ist veraltet |
| Datenbank | Room, nicht extra verschlüsselt, `allowBackup=false` | liegt im geschützten App-Bereich |
| Suche | FTS4 | von Room direkt unterstützt |
| HTML-Mails | jsoup-Filter, dann WebView ohne JavaScript und ohne Netz | Vorbild `src/lib/sanitize.ts:168-285` |

**Bibliotheken (Maven, 22.12.2026):** Kotlin 2.5.0, AGP 9.5.3, Compose BOM 2026.12.00, Room 2.8.5, WorkManager 2.12.0, Navigation3 1.2.2, Paging 3.5.3, WebKit 1.18.0, DataStore 1.3.0, Hilt 2.61, OkHttp 5.5.1, jsoup 1.24.1, Angus Mail 2.0.5 (EPL-2.0), play-services-auth 22.0.0, MSAL 8.7.1. Tests: GreenMail 2.1.18, Turbine 1.2.1, Robolectric 4.18.1.

### 4.2 Module

| Modul | Aufgabe |
|---|---|
| `android/app` | Start, Navigation, Hilt, Manifest |
| `android/core/sync` | Planer, Wecker, Dienste, Wächter |
| `android/core/mail` | IMAP, SMTP, später POP3 und Graph |
| `android/core/data` | Room, Zugangsdaten, Repositories |
| `android/core/rules` | reine Kotlin-Regeln: Betrug, HTML-Filter, Tracker |
| `android/feature/*` | Bildschirme: `inbox`, `reader`, `compose`, `accounts`, `settings` |

### 4.3 Regeln für alle Etappen

- App-ID `com.prudii.mail`, Testversion `com.prudii.mail.debug`. `minSdk 29`, `targetSdk 36` (Play verlangt 36 seit 31.08.2026 [Q14]).
- Kein eigener Server, keine Telemetrie, kein FCM.
- Zugangsdaten, Betreffs und Mailinhalte stehen nie im Log.
- TLS ist Pflicht, Zertifikatsfehler lassen sich nicht wegklicken.
- Wartende Aktionen und Entwürfe werden nie still gelöscht.
- POP3 löscht auf dem Server nur, wenn die Quelle lokal gesichert ist. Der Warnhinweis ist sichtbar.
- Alle Texte in den 7 Sprachen en, de, es, fr, pt, ru, zh.
- Test zuerst, dann Code. Ein Commit je Aufgabe. Push erst am Ende der Etappe.
- **Etappen 2 bis 7:** Vor dem Bauen schreibt ein Plan-Worker `docs/android/etappe-N.md` mit Einzelschritten. Ziel, Schnittstellen, Tests und Abnahme von hier gelten dabei fest. So fließen die Messwerte aus Etappe 1 ein.

### 4.4 Worauf Prüfer besonders achten

1. Der Nutzer nimmt die Akku-Freigabe später zurück → App wechselt sichtbar auf 15 Minuten (Etappe 1, Aufgabe 2).
2. Die Uhr wird verstellt → kein Abruf-Sturm und keine tote Kette (Etappe 1, Aufgaben 2 und 3).
3. Die Verbindung bricht nach dem Senden, vor der Antwort → keine zweite Mail (Etappe 5).
4. Passwort geändert oder Zugriff entzogen → eine klare Meldung, keine endlosen Anmeldeversuche (Etappe 3).
5. Der Server vergibt neue `UIDVALIDITY` → Ordner neu laden, wartende Aktionen behalten, keine Flut alter Meldungen (Etappe 2).

---

### Etappe 1: Abruf-Prototyp und Messung

**Ergebnis:** Eine schlichte Testapp mit einem IMAP-Konto, allen Abruf-Arten und einem Messprotokoll. Danach entscheidet der Besitzer über den Rest.

#### Aufgabe 1: Projekt anlegen

**Dateien:** neu `android/settings.gradle.kts`, `android/gradle/libs.versions.toml`, `android/app/build.gradle.kts`, `android/app/src/main/AndroidManifest.xml`, `android/core/{sync,mail,data}/build.gradle.kts`, `.github/workflows/android.yml` (nur bei Änderungen in `android/**`).

- [ ] Projekt mit den Versionen aus 4.1 und `allowBackup="false"` anlegen.
- [ ] Test `ManifestTest.backupIsDisabled` in `android/app/src/test/`: `assertFalse(applicationInfo.flags and FLAG_ALLOW_BACKUP != 0)`.
- [ ] `./gradlew testDebugUnitTest lintDebug assembleDebug` in `android/` → `BUILD SUCCESSFUL`.
- [ ] Commit `feat(android): project skeleton`.

#### Aufgabe 2: Planer als reine Funktion

**Dateien:** neu `android/core/sync/src/main/kotlin/com/prudii/mail/sync/SyncPlanner.kt`; Test `.../src/test/.../SyncPlannerTest.kt`.

**Liefert:**

```kotlin
enum class SyncMode { INSTANT, EVERY_5, EVERY_15, EVERY_30, EVERY_60, MANUAL }
data class AccountSchedule(val id: String, val mode: SyncMode, val supportsIdle: Boolean, val lastRunAt: Long?)
data class DeviceState(val now: Long, val unrestricted: Boolean, val keepAlive: Boolean)
data class SyncPlan(
    val idleAccounts: Set<String>,
    val runService: Boolean,
    val nextAlarmAt: Long?,          // Epoch-Millis, nur für 5 min ohne laufenden Dienst
    val workerMinutes: Int?,         // 15, 30, 60 oder null
    val degraded: Set<String>,       // Konten, die langsamer laufen als gewählt
)
fun planSync(accounts: List<AccountSchedule>, device: DeviceState): SyncPlan
```

- [ ] Tests schreiben (`now = 1_000_000_000`, `M = 60_000L`):
  - `fiveMinutesUnrestricted`: letzter Lauf vor 2 min → `nextAlarmAt == now + 3*M`, `runService == false`, `workerMinutes == 15` (Wächter).
  - `fiveMinutesRestricted`: `nextAlarmAt == null`, `workerMinutes == 15`, `degraded == setOf("a")`.
  - `fiveMinutesKeepAlive`: `runService == true`, `nextAlarmAt == null`, `degraded` leer.
  - `instant`: `idleAccounts == setOf("a")`, `runService == true`, `workerMinutes == 15`.
  - `instantWithoutIdle`, freigegeben → verhält sich wie `EVERY_5`, `degraded == setOf("a")`.
  - `overdue`: letzter Lauf vor 20 min → `nextAlarmAt == now + 1_000`.
  - `clockMovedBack`: `lastRunAt = now + 60*M` → `nextAlarmAt == now + 5*M`.
  - `onlyThirty`: `workerMinutes == 30`, kein Wecker, kein Dienst.
  - `manualOnly`: alles leer oder `null`.
- [ ] Test starten → schlägt fehl, `planSync` fehlt. Umsetzen. `./gradlew :core:sync:testDebugUnitTest` → grün.
- [ ] Commit `feat(android): sync planner`.

#### Aufgabe 3: Wecker, kurzer Dienst und Wächter

**Dateien:** neu in `android/core/sync/src/main/kotlin/com/prudii/mail/sync/`: `SyncScheduler.kt`, `SyncAlarmReceiver.kt`, `RescheduleReceiver.kt`, `SyncBurstService.kt`, `WatchdogWorker.kt`, `SyncLog.kt`; Tests mit Robolectric.

**Nutzt:** `planSync`. **Liefert:**

```kotlin
interface MailSyncer { suspend fun sync(accountIds: Set<String>): SyncOutcome }
data class SyncOutcome(val newMails: Int, val failed: Set<String>)
class SyncScheduler { fun apply(plan: SyncPlan); suspend fun reschedule() }
data class SyncLogEntry(val plannedAt: Long?, val startedAt: Long, val endedAt: Long,
    val trigger: String, val doze: Boolean, val bucket: Int, val network: String, val result: String)
```

- [ ] Tests:
  - `receiverArmsNextAlarmBeforeSync`: `MailSyncer` wirft einen Fehler → in `ShadowAlarmManager` steht trotzdem genau ein neuer Wecker.
  - `rescheduleOnBoot`, `...OnPackageReplaced`, `...OnTimeSet` → genau ein Wecker.
  - `burstStopsAfter90Seconds`: hängender `MailSyncer` → Dienst beendet, Protokoll `timeout`.
  - `watchdogRepairsMissingAlarm`: kein Wecker gestellt, 5 min gewählt → danach genau einer.
  - `parallelTriggersRunOnce`: zwei Auslöser zugleich → `sync` läuft einmal.
- [ ] Umsetzen mit `setExactAndAllowWhileIdle(RTC_WAKEUP, …)`, Diensttyp `shortService` ab API 34, `onTimeout` ruft `stopSelf()`. `SyncLog` schreibt keine Kontonamen und Inhalte.
- [ ] Tests grün. Commit `feat(android): reliable five minute alarm chain`.

#### Aufgabe 4: IMAP-Zugang und IDLE-Dienst

**Dateien:** neu `android/core/mail/src/main/kotlin/com/prudii/mail/imap/{ImapClient,IdleConnection}.kt`, `android/core/sync/.../InstantSyncService.kt`; Tests mit GreenMail.

**Liefert:**

```kotlin
data class ImapConfig(val host: String, val port: Int, val user: String, val auth: ImapAuth)
sealed interface ImapAuth { data class Password(val value: String) : ImapAuth; data class OAuth(val token: String) : ImapAuth }
data class FolderState(val uidValidity: Long, val uidNext: Long, val messages: Int)
interface ImapClient {
    suspend fun inboxState(config: ImapConfig): FolderState
    fun idle(config: ImapConfig, refreshMillis: () -> Long): Flow<IdleEvent>
}
sealed interface IdleEvent { data object Ready : IdleEvent; data object Changed : IdleEvent; data class Lost(val afterMillis: Long) : IdleEvent }
fun nextRefresh(currentMinutes: Int, earlyDrops: Int): Int
fun backoffSeconds(attempt: Int): Int
```

- [ ] Tests: `newMailEmitsChanged` (Mail an GreenMail → `Changed` in 5 s); `serverCloseEmitsLost`; `nextRefresh(25, 1) == 25`, `nextRefresh(25, 2) == 12`, `nextRefresh(6, 2) == 5`; `backoffSeconds(1..5) == 30, 60, 120, 300, 300`; `noIdleCapability` → Konto erhält `supportsIdle = false`.
- [ ] Umsetzen. Zeitlimits: Verbinden 20 s, Lesen 30 s, beim IDLE Lesen = Erneuerung + 60 s. Dienst mit `specialUse` samt Begründung im Manifest, Benachrichtigung mit niedriger Wichtigkeit.
- [ ] Tests grün. Commit `feat(android): imap idle service`.

#### Aufgabe 5: Testbildschirm

**Dateien:** neu `android/app/src/main/kotlin/com/prudii/mail/proto/ProtoScreen.kt`; Test `ProtoScreenTest.kt`.

- [ ] Test: Bei 5 min ohne Freigabe steht dort „Zurzeit alle 15 Minuten. Für 5 Minuten Akku freigeben.“, dazu ein Knopf zu `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`. Bei Rückkehr in die App wird neu geplant.
- [ ] Umsetzen: Konto, Abruf-Art, Schalter „Dauerhaft aktiv halten“, Protokoll als CSV teilen. Das Passwort bleibt im Prototyp nur im Keystore-verschlüsselten Feld.
- [ ] Tests grün. Commit `feat(android): sync test screen`.

#### Aufgabe 6: Messen auf echten Handys

**Datei:** neu `docs/android/messung.md`.

- [ ] Doze-Schnelltest je Handy: `adb shell dumpsys battery unplug`, `adb shell dumpsys deviceidle force-idle`, 30 min warten, dann `adb shell dumpsys deviceidle unforce` und `adb shell dumpsys battery reset`.
- [ ] Nachttest, je 8 Stunden ohne Kabel, auf Pixel, Samsung und Xiaomi: aus (Vergleich), 15 min, 5 min mit Freigabe, Sofort mit und ohne Freigabe. Alle 20 min kommt eine Testmail.
- [ ] Vorher `adb shell dumpsys batterystats --reset`, danach `adb shell dumpsys batterystats com.prudii.mail.debug` sichern.
- [ ] Eintragen: Handy, Android-Version, Abstand Median/95 %/Maximum, Verzögerung der Mail, Akku in mAh und Prozent, Abbrüche.
- [ ] Extra prüfen: Neustart, Wechsel WLAN/Mobilfunk, Stufe „selten“ (`adb shell am set-standby-bucket com.prudii.mail.debug rare`), App aus der Übersicht wischen.

**Abnahme (Zielwerte, Vorschlag):**
- 5 min mit Freigabe: 95 % der Abstände höchstens 7 min, keiner über 15 min.
- Sofort: 95 % der Mails in 60 s.
- Akku: höchstens 3 Prozentpunkte mehr je Nacht als „aus“.
- Wird ein Ziel verfehlt, geht die Empfehlung aus 3.3 mit Zahlen zurück an den Besitzer, bevor Etappe 2 beginnt.

---

### Etappe 2: Daten und IMAP-Abgleich

**Ziel:** Mails liegen sicher und vollständig lokal; Aktionen gehen auch offline.

**Dateien:** `android/core/data/.../db/` (`AppDatabase`, `AccountEntity`, `FolderEntity`, `MailEntity`, `MailFts`, `PendingOpEntity`), `.../CredentialStore.kt`, `android/core/mail/.../ImapSyncer.kt`, `.../PendingOpRunner.kt`.

**Schnittstellen:** `ImapSyncer : MailSyncer`; `CredentialStore.save(accountId, Secret)/load(accountId)/delete(accountId)`; `PendingOpRunner.run(accountId): PendingResult`; `PendingOp.state: WAITING | FAILED`.

**Tests:**
- Neue `UIDVALIDITY` → Ordner neu geladen, wartende Aktionen noch da (Zuordnung über Message-ID), 0 Meldungen für alte Mails.
- Aktion scheitert 10-mal → Zustand `FAILED`, Zeile bleibt, App zeigt sie mit „Nochmal“ und „Verwerfen“.
- Offline gelesen, danach Abgleich → bleibt gelesen.
- 100.000 Mails auf dem Server → erster Abruf lädt nur 90 Tage.
- Datenbankdatei enthält nach `save` das Passwort nicht als Text.
- Abbruch mitten im Abruf → nächster Lauf ohne Lücke und ohne Doppel.

**Abnahme:** Tests gegen GreenMail grün; Probelauf mit je einem Konto bei GMX, WEB.DE und einem eigenen Server.

### Etappe 3: Konten und Anmeldung

**Ziel:** Ein Konto ist in wenigen Schritten eingerichtet.

**Dateien:** `android/feature/accounts/`, `android/core/data/.../ProviderPresets.kt` (Werte aus `src/lib/providers.ts:21-135`), `android/core/mail/.../auth/{GoogleAuth,TokenProvider}.kt`.

**Schnittstelle:** `TokenProvider.accessToken(accountId): TokenResult` mit `Ok | NeedsLogin | Offline`.

**Voraussetzung vom Besitzer:** Android-Client in der Google Cloud, je einer für Test- und Play-Signatur.

**Tests:**
- Falsches Passwort → genau ein Versuch, Konto auf „Anmeldung nötig“, Abruf pausiert, eine Benachrichtigung.
- Token abgelaufen → einmal still erneuert, dann derselbe Befehl.
- Offline → kein „Anmeldung nötig“.
- Vorlagen stimmen mit der Desktop-Liste überein; Proton Bridge fehlt absichtlich.
- Abruf-Auswahl zeigt je Art ihre Folge an.

**Abnahme:** Gmail läuft 24 h im Modus „Sofort“ ohne neue Anmeldung.

### Etappe 4: Lesen und Benachrichtigungen

**Ziel:** Die App ist als Leser im Alltag nutzbar.

**Dateien:** `android/feature/{inbox,reader,settings}/`, `android/core/rules/.../{HtmlSanitizer,ScamCheck,TrackerFilter}.kt`, `android/app/.../MailNotifier.kt`, gemeinsame Testfälle in `test-fixtures/`.

**Schnittstellen:** `HtmlSanitizer.clean(html, allowRemoteImages): String`; `ScamCheck.check(mail): ScamResult`; `MailNotifier.show(accountId, mails)`.

**Tests:**
- `<script>`, `onerror=`, `javascript:` und `<form>` sind nach dem Filter weg.
- Blockierte Bilder: Der Test-Webserver bekommt 0 Anfragen.
- Betrugsprüfung in Kotlin und Rust liefert für jede Datei in `test-fixtures/scam/` dasselbe.
- 3 neue Mails → eine Gruppe mit 3 Einträgen; dieselbe Mail nie zweimal.
- Knöpfe „Gelesen“, „Archiv“, „Löschen“ wirken auch offline.
- Benachrichtigung auf dem Sperrbildschirm ohne Inhalt, wenn der Nutzer das so einstellt.

**Abnahme:** 50.000 Mails scrollen flüssig, TalkBack bedient Liste und Leser, alle 7 Sprachen sind vollständig.

### Etappe 5: Schreiben und Postausgang

**Ziel:** Mails gehen genau einmal hinaus, auch bei schlechtem Netz.

**Dateien:** `android/feature/compose/`, `android/core/data/.../OutboxEntity.kt`, `android/core/mail/.../{SmtpSender,OutboxWorker}.kt`.

**Schnittstelle:** `OutboxState { QUEUED, SENDING, SENT, UNCERTAIN, FAILED }`; die Message-ID entsteht beim Einreihen und bleibt fest.

**Tests:**
- Verbindung bricht nach `DATA`, vor der Antwort → `UNCERTAIN`. Liegt die Message-ID in „Gesendet“, wird daraus `SENT`. Sonst fragt die App, statt von selbst neu zu senden.
- Zwei Worker zugleich → eine Mail.
- App nach dem Schreiben beendet → Entwurf ist noch da.
- „Rückgängig“ in 5 s → nichts gesendet.
- Gmail legt gesendete Mails selbst ab → keine zweite Kopie.

**Abnahme:** 20 Mails im Flugmodus schreiben, Netz an → genau 20 kommen an.

### Etappe 6: Outlook und POP3

**Ziel:** Die übrigen Kontoarten kommen dazu.

**Dateien:** `android/core/mail/.../graph/{GraphClient,GraphSyncer}.kt`, `.../pop3/{Pop3Client,Pop3Syncer}.kt`.

**Schnittstellen:** beide liefern `MailSyncer`. „Sofort“ ist hier nicht wählbar.

**Voraussetzung vom Besitzer:** Android-Plattform in der Microsoft-App-Registrierung.

**Tests:**
- Graph 410 → Ordner neu, wartende Aktionen bleiben. Graph 429 → wartet laut `Retry-After`.
- POP3: Quelle nicht gespeichert → kein `DELE`. Speichern scheitert bei vollem Speicher → kein `DELE`.
- Löschen auf dem Server ist aus; beim Einschalten erscheint ein sichtbarer Warnkasten.

**Abnahme:** Je ein echtes Outlook- und POP3-Konto läuft 24 h im 5-Minuten-Takt.

### Etappe 7: Übernahme vom PC und Veröffentlichung

**Ziel:** Umstieg leicht machen und die App ausliefern.

**Dateien:** `android/core/data/.../BackupImporter.kt`, `android/feature/settings/ImportScreen.kt`, `docs/android/play.md`, `.github/workflows/android-release.yml`.

**Schnittstelle:** `BackupImporter.read(uri, passphrase?): ImportPreview` und `apply(preview, selection)`.

**Tests:**
- Backup vom Desktop mit und ohne `credentials.enc`; falsches Passwort → klare Meldung, nichts übernommen.
- Neuere Backup-Version → abgelehnt, nichts verändert.
- OAuth-Konten → „Bitte neu anmelden“. Tokens vom PC werden nicht genutzt.
- ZIP mit `../` im Pfad oder riesigem Inhalt → abgelehnt.

**Abnahme:** Play-Angaben fertig (Begründung mit Video für `specialUse`, Datenschutz-Formular), geschlossener Test bestanden, Signaturschlüssel beim Besitzer gesichert. Team/Lizenz nur, falls in Abschnitt 5 gewünscht.

---

## 5. Offene Fragen an den Besitzer

1. **Kleine Dauer-Anzeige:** Ist eine leise, dauerhafte Benachrichtigung in Ordnung, wenn Mails dafür sofort kommen? *Vorschlag: ja, abschaltbar.*
2. **Akku-Freigabe:** Darf die App bitten, den Akku auf „Uneingeschränkt“ zu stellen? Ohne das gehen 5 Minuten nicht zuverlässig. *Vorschlag: ja.*
3. **Verteilung:** Play Store, eigene Datei (APK) oder beides? *Vorschlag: Play Store zuerst.*
4. **Konten zuerst:** Reichen am Anfang IMAP und Gmail, oder müssen Outlook oder POP3 gleich dabei sein? *Vorschlag: IMAP und Gmail.*
5. **Test-Handys:** Welche Handys gibt es zum Testen? Am besten ein Pixel, ein Samsung und ein Xiaomi.
6. **Zugänge:** Wer hat Zugriff auf die Google-Cloud- und Microsoft-Anmeldung von Prudii? Ist die Prüfung durch Google fertig?
7. **Daten vom PC:** Reicht eine einmalige Übernahme aus dem Backup? Ein laufender Abgleich von Regeln, Aufgaben und Kalender bräuchte einen Server. *Vorschlag: einmalige Übernahme.*
8. **Team und Lizenz:** Soll „Team“ in die Android-App, und zählt das Handy als eigenes Gerät? *Vorschlag: Version 1 ohne Team und kostenlos.*

---

## Quellen

- [Q1] Doze und Akku-Ausnahme: https://developer.android.com/training/monitoring-device-state/doze-standby
- [Q2] WorkManager: https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work
- [Q3] Grenzwerte: https://developer.android.com/topic/performance/power/power-details
- [Q4] App Standby: https://developer.android.com/topic/performance/appstandby
- [Q5] Genaue Wecker: https://developer.android.com/develop/background-work/services/alarms und https://developer.android.com/reference/android/app/AlarmManager
- [Q6] Dienste aus dem Hintergrund: https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start
- [Q7] Zeitgrenze `dataSync`: https://developer.android.com/develop/background-work/services/fgs/timeout
- [Q8] Diensttypen: https://developer.android.com/develop/background-work/services/fgs/service-types
- [Q9] Play-Regel `USE_EXACT_ALARM`: https://support.google.com/googleplay/android-developer/answer/16558241
- [Q10] Thunderbird für Android, RFC 0005: https://github.com/thunderbird/thunderbird-android
- [Q11] Verzögerte Dienst-Benachrichtigung: https://developer.android.com/about/versions/12/behavior-changes-all
- [Q12] Google OAuth für Apps: https://developers.google.com/identity/protocols/oauth2/native-app
- [Q13] Hersteller: https://dontkillmyapp.com/samsung und https://dontkillmyapp.com/xiaomi
- [Q14] Play-Zielversion: https://developer.android.com/google/play/requirements/target-sdk

---

## Stand

**22.12.2026:** Bestandsaufnahme und Plan fertig. Es wurde kein Code geändert, gebaut oder gemessen.

**Schon ausgewertet, nicht noch einmal suchen:** alle Fundstellen in Abschnitt 1, die Quellen Q1 bis Q14.

**Gegen den Code geprüft und anders als angenommen:**
- `pending_ops` werden doch verworfen (Outlook) oder bleiben liegen (IMAP), siehe 1.3.
- Backups können Zugangsdaten enthalten, verschlüsselt und auf Wunsch, siehe 1.4.

**Ausgeschlossen:**
- FCM und eigener Server; Gmail-Push über Pub/Sub und Graph-Webhooks, denn beide brauchen einen Server.
- `dataSync` als Dauerdienst; `USE_EXACT_ALARM`; WorkManager für 5 Minuten; Rust-Kern über UniFFI.

**Offene Vermutungen:** siehe 3.6. Alle werden in Etappe 1 oder 3 gemessen.

**Später beachten:**
- Ab `targetSdk 37` braucht Zugriff auf Geräte im Heimnetz eine eigene Erlaubnis (`ACCESS_LOCAL_NETWORK`). Das betrifft Mail-Server im Heimnetz.
- Google verlangt ab 2027 weltweit geprüfte Entwickler, auch für Apps außerhalb des Play Stores: https://developer.android.com/developer-verification

**Nächster Schritt:** Der Besitzer beantwortet Abschnitt 5, vor allem die Fragen 1, 2 und 5. Danach startet Etappe 1, Aufgabe 1.
