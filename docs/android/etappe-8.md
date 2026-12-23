# Etappe 8: Übernahme vom PC, APK und Updates: Bauplan

> **Für Worker:** Lies nur deinen Etappen-Abschnitt, „Regeln“ und „Stand“. Pflicht-Skill: `superpowers:subagent-driven-development` (je Aufgabe ein frischer Teil-Agent, meist Sonnet). Schritte mit `- [ ]` abhaken. Test zuerst, ein Commit je Aufgabe, gepusht wird erst am Ende von Worker 8E.

**Ziel:** Der Nutzer holt Konten, Signaturen und POP3-Post aus einem PC-Backup aufs Handy. Die APK wird signiert über GitHub Releases verteilt, und die App aktualisiert sich selbst nach Tipp.

**Architektur:** `BackupImporter` (neu, `core/data`) liest das ZIP vom Desktop ohne je etwas Entschlüsseltes auf die Platte zu legen, liefert eine Vorschau, und `apply` schreibt nur die gewählten Teile in `AccountStore`/`CredentialStore`/Room. Das neue Modul `feature/update` (Plan 4.2) holt `android-latest.json`, lädt die APK, prüft sie und übergibt sie an `PackageInstaller`. `android-release.yml` baut, signiert und legt den Release mit `--latest=false` an.

**Stack:** Kotlin, `java.util.zip`, `javax.crypto` (PBKDF2WithHmacSHA256, AES/GCM/NoPadding), `org.json`, OkHttp (vorhanden), `PackageInstaller`, GitHub Actions.

**Grundlage:** `docs/android/plan.md` Etappe 8 (Zeilen 756-777), 4.3, 4.6, Abschnitt 5 Teil C; Desktop-Format in `src-tauri/src/commands/backup.rs` und `src-tauri/src/crypto.rs`. Branch `sLuCHaa/android-etappe8` (ein PR für die ganze Etappe).

## Regeln für alle Aufgaben

- Alles aus Plan 4.3 gilt. Besonders: Geheimnisse nur über den `CredentialStore` (Keystore), nie als Datei, Log, Extra oder WorkManager-Datum. Das Repo ist öffentlich.
- Alle neuen Texte in en, de, es, fr, pt, ru, zh. Handy und Tablet: neue Bildschirme bei 400, 700 und 1280 dp prüfen.
- Alle vier Kontoarten testen (IMAP, Gmail, Outlook, POP3). Was bei einer Art nicht geht, sagt die App.
- Der Besitzer-Teil C (Schlüssel, Google-Konto, Secrets) ist **noch nicht erledigt**. 8A bis 8C bauen ohne ihn. 8D bis 8E laufen bis zum echten Release mit dem Test-Schlüssel (`prudiiTest`); das Gerät mit `com.prudii.mail` und Veröffentlichungs-Schlüssel gibt es erst nach Teil C.
- Teil-Agenten lesen lange Dateien (`backup.rs` hat 4351 Zeilen), der Worker nur gezielt per Graph/Grep/Read mit offset.

## Was schon geklärt ist (nicht noch einmal suchen)

**Format des Desktop-Backups** (`backup.rs`, `crypto.rs`):
- ZIP mit Deflate. Dateien: `manifest.json` (`version: 1`, `schema_version`, `created_at`, `includes{app_settings, accounts, folders, mails, attachments, tasks, calendar, credentials}`, `stats`), `accounts.json`, `signatures.json`, `app_settings.json`, `mail_rules.json`, `folders.json`, `mails.json`, `drafts.json`, `attachments.json`, `pop3_uidls.json`, `mail_sources/<mailId>.eml`, `credentials.enc`, dazu Aufgaben, Kalender und weitere.
- Neuere Version: `manifest.schema_version > 52` (Desktop-`SCHEMA_VERSION`, `db/mod.rs:9`) lehnt der Desktop ab (`backup.rs:124`). Android lehnt ab, wenn `manifest.version != 1` oder `schema_version > 52`, und kennt 52 als Konstante `SUPPORTED_BACKUP_SCHEMA`.
- `accounts.json`-Felder: `id, email, display_name, provider, color, imap_host, imap_port, smtp_host, smtp_port, smtp_security, auth_type, signature_id, sync_interval_minutes, signature_on_compose, signature_on_reply, load_external_images, created_at, updated_at, incoming_protocol, incoming_security, pop3_delete_mode, pop3_delete_after_days, pop3_delete_with_local` (`backup.rs:1521-1560`). `auth_type` ist `password` oder ein OAuth-Wert.
- `pop3_uidls.json`-Spalten: `account_id, uidl, mail_id, fetched_at, state, local_deleted_at, server` (`backup.rs:633`). `.eml`-Quellen sind höchstens 100 MiB je Mail (`pop3/client.rs:11`).
- `credentials.enc`: JSON-Hülle `{v:1, kdf:"pbkdf2-sha256", iterations, salt, nonce, ciphertext}`, alles Base64. Schlüssel = PBKDF2-HMAC-SHA256(Passwort, salt, iterations, 32 Byte). AES-256-GCM, **AAD** = `"{v}|{kdf}|{iterations}|{salt_b64}"`, Tag hinten am Ciphertext. Iterationen 1 bis 10.000.000 zulässig (`crypto.rs:21-22`), Desktop schreibt 600.000. Passwort mindestens 8 Zeichen. Klartext = JSON-Liste `{account_id, email, secret, kind?}`; Einträge mit `kind` (Kalender-Links) werden nicht übernommen. Falsches Passwort und kaputte Datei sind absichtlich nicht zu unterscheiden.
- Beim Desktop-Import gilt: Zugangsdaten gehen nur an Konten, die wirklich übernommen wurden, nach `account_id` (`restore_credentials`, `backup.rs:2038-2056`).

**Stand der Android-App** (Etappe 7 auf `main`, PR 64):
- Konten liegen in `MailAccountStore` (`app/.../account/MailAccountStore.kt:31-68`: `ServerSettings`, `MailAccount`); Anlegen mit Prüfung macht `AccountSetup.add` (`AccountSetup.kt:66`). Es gibt kein `createWithoutCheck`; das ist neu in 8B.
- Passwörter: `CredentialStore.save(accountId, secret)` (`core/data/.../CredentialStore.kt:39`).
- Absendername und Signatur je Konto: `SenderSettings` in `app/.../AppSettings.kt:13-34` (Schlüssel `NAME`/`SIGNATURE` + Konto-ID; Signatur höchstens `MAX_SIGNATURE` Zeichen).
- POP3: Tabelle `pop3_mails` (`Pop3MailEntity`, Zustände `OPEN, OLDER, STORED, DELETED, TOO_LARGE`), Löschregel `Pop3Rule` in `ServerSettings.pop3Rule`.
- Einstellungen: `feature/settings`, Seiten in `SettingsPage.kt` (`SettingsPages`), Brücke `app/.../SettingsBridge.kt`.
- Es gibt weder `feature/update` noch `android-release.yml`. `android.yml` baut nur Debug (`testDebugUnitTest lintDebug assembleDebug`). Release-Build hat bewusst keine `signingConfig` (`app/build.gradle.kts:105-109`), `versionCode = 1`, `versionName = "0.1.0"` (Zeilen 48-49).
- Desktop-`release.yml` reagiert nur auf Tags `v*` und legt einen Entwurf an (Zeilen 16-18, 63). Der Desktop-Updater liest `releases/latest/download/latest.json`.

## Entscheidungen (Vorgabe, bis der Besitzer anders sagt)

1. **Einmalige Übernahme** (Frage 6 in plan.md Abschnitt 6): kein laufender Abgleich.
2. **Was übernommen wird:** Konten (Server, Anzeigename, Farbe, Absendername, Signatur, Signatur-Schalter, Abrufabstand → `SyncMode`), Passwörter von IMAP/POP3/App-Passwort-Konten, POP3-Post samt UIDL-Markern. **Nicht:** IMAP-/Gmail-/Outlook-Mails (kommen vom Server), Entwürfe, Regeln, Aufgaben, Kalender, Einstellungen des PC, Anhänge. Die Vorschau nennt, was fehlt.
3. **Google und Microsoft:** Konto wird angelegt, aber als „Bitte neu anmelden“ markiert (kein Token vom PC). Die vorhandene Anmelde-Maschine aus Etappe 5 (`AccountLogins.googleAgain`/`microsoftAgain`) übernimmt den Rest.
4. **POP3:** `pop3_delete_mode`, `…after_days` und `…with_local` werden **nicht** übernommen; Android startet mit „Auf dem Server löschen: aus“ (Plan 4.1). Die Vorschau sagt es.
5. **Konto mit gleicher Adresse und gleichem Server gibt es schon:** überspringen, in der Vorschau als „schon da“. Nie überschreiben.
6. **Update-Prüfung:** URL fest `https://github.com/sLuCHaa/prudii-app/releases/download/android-stable/android-latest.json` (Repo-Name beim Bauen aus `git remote` prüfen). Einmal am Tag über `WorkManager`, Schalter in den Einstellungen, ab Werk an. Kein Header mit Nutzerdaten.
7. **Release-Schlüssel nur als Secret-Datei im Runner:** `ANDROID_KEYSTORE_BASE64` wird im Job in `$RUNNER_TEMP` entpackt, Gradle liest Pfad und Passwörter aus Umgebungsvariablen, die Datei wird am Ende gelöscht. Nie `echo`, nie als Artefakt.

## Dateien

| Datei | Aufgabe |
|---|---|
| `android/core/data/.../backup/BackupArchive.kt` | sicheres Lesen des ZIP (Pfade, Größen), Manifest |
| `android/core/data/.../backup/BackupCrypto.kt` | `credentials.enc` entschlüsseln |
| `android/core/data/.../backup/BackupImporter.kt` | `read` und `apply`, Typen `ImportPreview`, `ImportSelection`, `ImportResult` |
| `android/feature/settings/.../ImportPage.kt` | Bildschirm „Vom PC übernehmen“ |
| `android/app/.../ImportBridge.kt` | verbindet `BackupImporter` mit `MailAccountStore`, `CredentialStore`, Room |
| `android/feature/update/` (neues Modul) | `UpdateInfo`, `UpdateChecker`, `UpdateDownloader`, `ApkInstaller`, `UpdateScreen`, `UpdateWorker` |
| `android/settings.gradle.kts`, `android/app/build.gradle.kts` | Modul eintragen; Release-`signingConfig` aus Umgebung |
| `.github/workflows/android-release.yml` | Tag `android-v*` → Test, Bau, Signatur, Release, `android-stable` |
| `docs/android/installieren.md` | Anleitung für Nutzer (en/de im Text, Auto Blocker) |

## Worker-Etappen

| Worker | Inhalt | Aufgaben | Modell |
|---|---|---|---|
| 8A | Lesen des Backups: ZIP, Manifest, Entschlüsselung, Vorschau | 1 bis 3 | Sonnet medium (Krypto-Aufgabe 2 prüft ein Opus-Teil-Agent) |
| 8B | Übernehmen: Konten, Passwörter, POP3-Post, Bildschirm | 4 bis 7 | Sonnet medium |
| 8C | Update in der App: Prüfen, Laden, Installieren | 8 bis 11 | Sonnet medium; `OPUS-GRUND` nur für die Installationslogik, falls nötig |
| 8D | Release-Ablauf und Anleitung | 12 bis 14 | Sonnet medium |
| 8E | Gerätetest, Abnahme, Push, PR | 15 bis 16 | Sonnet medium |

8A bis 8D sind unabhängig genug, um nacheinander auf demselben Branch zu laufen. 8B braucht die Typen aus 8A, 8D braucht den Modulnamen aus 8C.

## Review Focus

Diese Fälle nennt der Plan nicht ausdrücklich, sie treffen aber den Nutzer. Jeder hat unten einen Test.

1. Backup einer **sehr alten** Desktop-Version ohne `signatures.json`, `incoming_protocol`, `pop3_*` → Konto kommt als IMAP mit Standardwerten an, kein Absturz (Aufgabe 3).
2. **Zwei Konten mit derselben Adresse** im Backup, oder ein Konto auf dem Handy mit dieser Adresse → nur eines, nie doppelt, keine Passwort-Verwechslung (Aufgabe 4).
3. **Unterbrochene Übernahme** (Prozess stirbt, Speicher voll): kein halbes Konto ohne Passwort, das still synchronisiert; beim nächsten Start ist es entweder ganz da oder gar nicht (Aufgabe 5).
4. **Abbruch während des Downloads** oder volles Handy: halbe APK wird gelöscht, die laufende App bleibt unberührt (Aufgabe 9).
5. **Update schon installiert** (`versionCode` gleich) oder Release-Datei mit Schreibfehler/leer → keine Update-Anzeige statt Absturz (Aufgabe 8).

---

## Worker 8A: Backup lesen

**ART: bau** · **PLAN: docs/android/etappe-8.md**

### Aufgabe 1: Sicheres Öffnen und Manifest

**Dateien:** Create `core/data/src/main/kotlin/com/prudii/mail/data/backup/BackupArchive.kt`; Test `core/data/src/test/kotlin/com/prudii/mail/data/backup/BackupArchiveTest.kt`.

**Schnittstellen — Produziert:**
```kotlin
class BackupArchive private constructor(...) : Closeable {
    companion object { fun open(file: File): BackupArchive } // wirft BackupException
    val manifest: BackupManifest
    fun json(name: String): JSONArray?                  // null = Datei fehlt
    fun entries(prefix: String): List<String>           // sichere Namen, z. B. "mail_sources/"
    fun stream(name: String): InputStream               // auf MAX_ENTRY begrenzt
}
data class BackupManifest(val version: Int, val schemaVersion: Int, val createdAt: String, val includes: Set<String>)
sealed class BackupException(val kind: Kind) : Exception() {
    enum class Kind { NOT_A_BACKUP, NEWER, TOO_BIG, UNSAFE, WRONG_PASSPHRASE, DAMAGED }
}
const val SUPPORTED_BACKUP_SCHEMA = 52
```
Grenzen: ein Eintrag höchstens `MAX_ENTRY = 100 MiB` entpackt (wie `pop3::MAX_MESSAGE_BYTES`), alle JSON-Dateien zusammen höchstens 64 MiB, höchstens 100.000 Einträge, Verhältnis entpackt:gepackt höchstens 200 (Zip-Bombe). Zählen beim Lesen, nicht nach der Größenangabe im ZIP.

- [ ] Test `rejectsParentTraversal`: Eintrag `../evil.json` und `mail_sources/../../x.eml` → `UNSAFE`; ebenso absoluter Pfad und `C:\x`.
- [ ] Test `rejectsZipBomb`: 1 GiB Nullen, kleine Datei → `TOO_BIG`, ohne mehr als 100 MiB Speicher/Platte zu nutzen.
- [ ] Test `rejectsNewerBackup`: `schema_version` 53 und `version` 2 → `NEWER`; `rejectsNotABackup`: ZIP ohne `manifest.json` und eine Nicht-ZIP-Datei → `NOT_A_BACKUP`.
- [ ] Test `readsOldBackupWithoutOptionalFiles`: nur `manifest.json` + `accounts.json` → `json("signatures.json")` ist `null`.
- [ ] Teste die Tests mit einem ZIP, das das Desktop-Programm geschrieben hat: Fixture `test-fixtures/android/backup/desktop-min.zip` (ohne Zugangsdaten) legt Aufgabe 1 an; das Rust-Fixture dazu schreibt `cargo test -p prudii --lib backup::tests::write_android_fixture -- --ignored` (nur lokal, ein `#[ignore]`-Test in `backup.rs`, der `export` mit festen Testdaten in die Datei schreibt; die Fixture-Datei wird eingecheckt, höchstens 100 KB).
- [ ] Implementiere `BackupArchive` mit `java.util.zip.ZipFile`; Einträge mit `isDirectory` ignorieren; Namen gegen `[A-Za-z0-9_./-]+` und ohne `..`-Segment prüfen.
- [ ] Commit `feat(android): read desktop backups safely`.

### Aufgabe 2: `credentials.enc` entschlüsseln

**Dateien:** Create `.../backup/BackupCrypto.kt`; Test `.../backup/BackupCryptoTest.kt`; Fixture `test-fixtures/android/backup/credentials-sample.enc` plus `.expected.json` (vom Rust-Test `crypto::tests` mit festem Passwort `test-passwort-123` und 1000 Iterationen geschrieben, damit der Test schnell ist).

**Produziert:**
```kotlin
object BackupCrypto {
    fun decrypt(envelope: String, passphrase: CharArray): List<StoredSecret> // wirft BackupException(WRONG_PASSPHRASE | DAMAGED)
}
class StoredSecret(val accountId: String, val email: String, val secret: CharArray, val kind: String?) {
    override fun toString() = "StoredSecret(redacted)"
}
```
- [ ] Test `decryptsDesktopEnvelope`: Fixture → erwartete Einträge (Gegenprobe gegen das, was der Desktop schrieb, nicht gegen eigenen Code).
- [ ] Test `wrongPassphraseAndTamperLookTheSame`: falsches Passwort und ein geändertes Ciphertext-Byte → beide `WRONG_PASSPHRASE`.
- [ ] Test `headerIsAuthenticated`: `iterations` im Umschlag geändert (aber gleiche Zahl im Klartext-Header genutzt) → `WRONG_PASSPHRASE`; `iterations = 0` und `= 10_000_001` → `DAMAGED`, ohne die Ableitung zu starten (Zeit unter 100 ms).
- [ ] Test `unknownVersionOrKdf`: `v = 2` oder `kdf = "argon2"` → `DAMAGED`.
- [ ] Test `noSecretInMessage`: Text der Ausnahme und `toString` enthalten weder Passwort noch Geheimnis.
- [ ] Implementiere mit `SecretKeyFactory("PBKDF2WithHmacSHA256")` (`PBEKeySpec(passphrase, salt, iterations, 256)`), `Cipher("AES/GCM/NoPadding")`, `GCMParameterSpec(128, nonce)`, `updateAAD("$v|$kdf|$iterations|$saltB64")`. Passwortarray und Schlüssel am Ende mit Nullen überschreiben (`Arrays.fill`). Keine Datei, kein Log.
- [ ] Commit `feat(android): decrypt desktop credentials in memory`.

### Aufgabe 3: Vorschau

**Dateien:** Create `.../backup/BackupImporter.kt` (nur `read`), `ImportPreview.kt`; Test `BackupImporterReadTest.kt`.

**Produziert:**
```kotlin
class BackupImporter(/* Abhängigkeiten aus 8B */) {
    suspend fun read(file: File, passphrase: CharArray?): ImportPreview  // wirft BackupException
}
data class ImportPreview(
    val createdAt: String,
    val accounts: List<ImportAccount>,
    val signaturesFound: Boolean,
    val hasCredentials: Boolean,       // credentials.enc vorhanden
    val skipped: Set<Skipped>,         // MAILS, DRAFTS, RULES, TASKS, CALENDAR, SETTINGS, ATTACHMENTS: im Backup, nicht übernommen
)
data class ImportAccount(
    val id: String, val address: String, val displayName: String,
    val kind: AccountKind,             // IMAP, POP3, GMAIL, OUTLOOK (aus provider/auth_type/incoming_protocol)
    val needsSignIn: Boolean,          // Google, Microsoft, oder Passwort fehlt
    val pop3Mails: Int,                // Anzahl .eml
    val alreadyHere: Boolean,
    val notes: Set<Note>,              // POP3_DELETE_OFF, ...
)
```
`read` hält das Entschlüsselte nur im Arbeitsspeicher; `ImportPreview` enthält **kein** Geheimnis (die Geheimnisse bleiben im `BackupImporter`-Zustand `Pending`, getrennt von der Vorschau, mit `Arrays.fill` nach `apply` oder `cancel()`).

- [ ] Test `previewOfDesktopFixture`: Konten, Art, Zahl der POP3-Mails stimmen mit der Fixture überein.
- [ ] Test `oldBackupGetsDefaults` (Review Focus 1): Konto ohne `incoming_protocol` → IMAP.
- [ ] Test `googleAndMicrosoftNeedSignIn`; `pop3DeleteSwitchedOff` (Note, auch wenn das Backup „löschen“ sagt).
- [ ] Test `backupWithCredentialsButNoPassphrase` → Ausnahme `WRONG_PASSPHRASE`, nichts gespeichert; `backupWithoutCredentialsIgnoresPassphrase`.
- [ ] Test `previewHasNoSecret`: `toString()` der Vorschau enthält kein Geheimnis aus der Fixture.
- [ ] Implementiere `read` mit `BackupArchive` und `BackupCrypto`; Zuordnung `provider` → `AccountKind` in einer reinen Funktion `kindOf(accountJson)`.
- [ ] Commit `feat(android): preview of a desktop backup`.

---

## Worker 8B: Übernehmen

**ART: bau** · **PLAN: docs/android/etappe-8.md**

### Aufgabe 4: Zuordnung von Konten

**Dateien:** Modify `ImportPreview.kt`; Create `.../backup/AccountMapper.kt`; Test `AccountMapperTest.kt`.

**Produziert:** `fun mapAccount(json: JSONObject, existing: List<MailAccount>): MappedAccount` mit `MappedAccount(account: MailAccount, sender: SenderSettings, pop3Source: Boolean, alreadyHere: Boolean)`. `SyncMode` aus `sync_interval_minutes`: 0 → Vorgabe `EVERY_15`, kleiner 15 → `EVERY_5` nur wenn das Konto IDLE kann, sonst `EVERY_15`; alles andere → `EVERY_15`. `smtp_security` `ssl|starttls|none` → `MailSecurity`; `none` wird abgelehnt (TLS ist Pflicht, Plan 4.3): Konto kommt ohne SMTP an, „SMTP neu einrichten“ in den Hinweisen.

- [ ] Test `sameAddressAndServerIsSkipped` und `twoSameInBackupKeepsFirst` (Review Focus 2); `newAccountGetsFreshIdIfIdCollides`.
- [ ] Test `signatureComesFromSignaturesJson` über `signature_id`, bei alten Backups aus `signature_text`; Schalter `signature_on_compose/reply` übernommen; gekürzt auf `MAX_SIGNATURE`; HTML wird zu Text (gleiche Funktion wie im Leser, `core/rules` jsoup-Filter).
- [ ] Test `plainTextOnlyNoHtmlLeaks`: `<script>` in der Signatur kommt nicht an.
- [ ] Implementiere `mapAccount` rein, ohne Android-Klassen.
- [ ] Commit `feat(android): map desktop accounts`.

### Aufgabe 5: `apply`

**Dateien:** Modify `BackupImporter.kt`; Create `app/.../ImportBridge.kt`; Test `app/src/test/.../ImportBridgeTest.kt`.

**Produziert:**
```kotlin
suspend fun apply(preview: ImportPreview, selection: ImportSelection): ImportResult
data class ImportSelection(val accountIds: Set<String>, val withPop3Mails: Boolean)
data class ImportResult(val imported: List<String>, val needSignIn: List<String>, val failed: List<String>, val pop3Mails: Int)
fun cancel()  // überschreibt gehaltene Geheimnisse
```
Reihenfolge je Konto: (1) `CredentialStore.encrypt` im Speicher, (2) `MailAccountStore.beginAdd`, (3) Passwort `save`, (4) `finishAdd`, (5) Absender in `AppSettings`, (6) POP3-Mails. Schlägt (3) fehl, wird (2) mit `finished`/`remove` zurückgenommen: kein Konto ohne Passwort. Konten mit `needsSignIn` kommen mit `pause`-Zustand „Anmeldung nötig“ (`SyncPauseStore`), sodass der Planer sie nicht in Schleifen versucht (Plan 4.4 Nr. 4).

- [ ] Test `passwordGoesStraightToStore`: Fake-`CredentialStore` sieht den Wert; ein Test mit `StrictMode`-artigem Datei-Wächter beweist, dass während `apply` keine neue Datei im `filesDir`/`cacheDir` mit dem Geheimnis entsteht (alle neuen Dateien nach `apply` durchsuchen).
- [ ] Test `failureInStoreRollsBack` (Review Focus 3): `save` wirft → kein Konto in `MailAccountStore`, `failed` nennt es.
- [ ] Test `processDeathBetweenSteps`: abgebrochen nach (2) → beim nächsten Start räumt die vorhandene `pending`-Logik (`beginAdd`/`finished`) das Konto weg (Test nutzt den bestehenden Weg aus Etappe 5).
- [ ] Test `oauthAccountsHaveNoToken`: Google/Microsoft-Eintrag in `credentials.enc` wird ignoriert, Konto steht in `needSignIn`.
- [ ] Test `pop3MailsComeAsStored`: `.eml` → `Pop3MailEntity` (`STORED`, `quiet = true`, `sha256` gesetzt, keine Meldung), UIDL-Marker `DELETED`/`STORED` aus `pop3_uidls.json`, Mail in `mails`/`mail_bodies` über denselben Weg wie der POP3-Abruf (Dedupe nach `Message-ID` und `sha256`); zweiter Aufruf `apply` ändert nichts (Idempotenz).
- [ ] Test `pop3DeleteOffAfterImport`: `ServerSettings.pop3Rule` hat „Auf dem Server löschen“ aus, auch bei `pop3_delete_mode = "immediately"` im Backup.
- [ ] Test `tooBigMailIsSkipped`: `.eml` über 25 MB wird gezählt als übersprungen, nicht geladen.
- [ ] Implementiere `apply`; schreibe in Gruppen von 50 Mails je Transaktion; Fortschritt als `Flow<Progress>`.
- [ ] Commit `feat(android): apply a desktop backup`.

### Aufgabe 6: Bildschirm „Vom PC übernehmen“

**Dateien:** Create `feature/settings/.../ImportPage.kt`, Strings in `values*/strings.xml` (7 Sprachen); Modify `SettingsPage.kt` (`SettingsPages.IMPORT = "import"`, neue Zeile), `SettingsViewModel.kt`, `SettingsBridge.kt`; Test `feature/settings/src/test/.../ImportPageTest.kt`.

Ablauf des Bildschirms: Datei wählen (`ActivityResultContracts.OpenDocument`, `application/zip`) → in den App-Cache kopieren (`cacheDir/import.zip`, danach **immer** gelöscht, auch bei Abbruch) → Passwortfeld erscheint, wenn `hasCredentials` → Vorschau mit Häkchen je Konto, Block „Nicht übernommen: …“, Schalter „POP3-Post übernehmen“ → Fortschritt → Ergebnis mit Knopf „Jetzt anmelden“ für jedes `needSignIn`-Konto.

- [ ] Test `showsWrongPassphraseMessage`; `newerBackupShowsMessageAndChangesNothing`; `cacheFileIsDeleted` (nach Erfolg, Fehler und Abbruch).
- [ ] Test `layoutAt400And700And1280dp` (Robolectric-Compose, kein Abschneiden, 48-dp-Ziele).
- [ ] Test `stringsInAllSevenLanguages` und `darkText` wie bei den anderen Seiten (`StringsTest`, `DarkTextTest`-Muster, siehe 7E-Stand: dort fehlten sie, hier nachholen).
- [ ] Implementiere; das Passwort liegt als `CharArray` im ViewModel und wird nach `read` überschrieben, nicht in `SavedStateHandle`.
- [ ] Commit `feat(android): import screen`.

### Aufgabe 7: Erste Meldung nach der Übernahme und Abruf

- [ ] Test `importedAccountsAreSyncedOnce`: nach `apply` plant `SyncScheduler` je Konto einen Lauf (außer `needSignIn`); der erste Lauf eines IMAP-Kontos meldet keine alten Mails (Etappe-3-Regel „erster Abruf leise“, nur prüfen).
- [ ] Verdrahte `ImportBridge` in `MainViewModel` und baue den Bildschirm in `MailNavigation` ein; Zurück-Taste während des Imports fragt nach.
- [ ] Commit `feat(android): wire the import`.

---

## Worker 8C: Update in der App

**ART: bau** · **PLAN: docs/android/etappe-8.md**

### Aufgabe 8: Modul und Prüfung

**Dateien:** Create `android/feature/update/build.gradle.kts` und `src/main/kotlin/com/prudii/mail/update/UpdateChecker.kt`, `UpdateInfo.kt`; Modify `android/settings.gradle.kts` (`include(":feature:update")`), `app/build.gradle.kts`; Test `UpdateCheckerTest.kt`.

**Produziert:**
```kotlin
data class UpdateInfo(val versionCode: Int, val versionName: String, val url: String, val sha256: String, val notes: String)
class UpdateChecker(client: OkHttpClient, url: String, currentVersionCode: Int) {
    suspend fun check(): UpdateInfo?   // null: nichts Neues oder nicht lesbar
}
```
`url` muss `https://` und Host `github.com`, `objects.githubusercontent.com` oder `release-assets.githubusercontent.com` haben, sonst wird sie abgelehnt. `sha256` ist genau 64 Hex-Zeichen. Antwort höchstens 64 KiB.

- [x] Test `newerVersionIsReturned`; `sameOrOlderIsNull` (Review Focus 5); `emptyOrBrokenJsonIsNull`; `missingFieldIsNull`; `badShaIsNull`; `httpUrlIsNull`; `foreignHostIsNull`; `hugeResponseIsNull`.
- [x] Test `sendsNoUserData`: Anfrage hat nur die Standard-Header, keinen `Authorization`, keine Cookies, `User-Agent: Prudii-Android`.
- [x] Implementiere; Modul hängt nur von `core/data` ab (Plan 4.2), damit es für den Play Store wegfallen kann (`app` bindet es über `ServiceLoader`-freie Schnittstelle `UpdateFeature`, die ohne das Modul leer ist: `if (BuildConfig.UPDATES)` als Build-Schalter, ab Werk an).
- [x] Commit `feat(android): update check`.

### Aufgabe 9: Laden und Prüfen der APK

**Produziert:**
```kotlin
class UpdateDownloader(client: OkHttpClient, dir: File) {
    suspend fun download(info: UpdateInfo, progress: (Long, Long) -> Unit): File // wirft UpdateException
}
class ApkVerifier(context: Context) {
    fun verify(file: File, info: UpdateInfo, installedVersionCode: Long): Boolean // sha256, packageName == context.packageName, versionCode > installed
}
```
Datei in `cacheDir/updates/`, nur `.apk` mit festem Namen; vor jedem Laden wird der Ordner geleert. `sha256` wird beim Laden mitgerechnet.

- [x] Test `wrongShaIsInvalidAndDeleted`; `foreignAppIdIsInvalid`; `lowerVersionCodeIsInvalid`; `truncatedFileIsDeleted` (Review Focus 4); `cancelDeletesPartialFile`; `outOfSpaceIsReported` (Fake-Dateisystem, `IOException`).
- [x] Test `redirectStaysOnAllowedHosts`: GitHub leitet zu `release-assets.githubusercontent.com` um (früher `objects.githubusercontent.com`); ein Sprung auf einen fremden Host bricht ab.
- [x] Implementiere; App-ID und `versionCode` über `PackageManager.getPackageArchiveInfo`.
- [x] Commit `feat(android): download and verify update`.

### Aufgabe 10: Installieren

**Produziert:**
```kotlin
sealed interface InstallResult { Done; NeedsUserAction(val intent: Intent); Blocked(val autoBlocker: Boolean); Invalid }
class ApkInstaller(context: Context, outbox: OutboxGate) {
    suspend fun install(file: File, info: UpdateInfo): InstallResult
}
interface OutboxGate { suspend fun awaitNoSending() } // wartet, bis keine Zeile SENDING ist (OutboxStore)
```
`PackageInstaller.SessionParams.MODE_FULL_INSTALL`, `setRequireUserAction(USER_ACTION_NOT_REQUIRED)` (ab API 31, ab Werk nur wenn erlaubt), Ergebnis über `BroadcastReceiver` mit `PendingIntent.FLAG_MUTABLE` (nötig für `EXTRA_INTENT`). Manifest: `REQUEST_INSTALL_PACKAGES` und `UPDATE_PACKAGES_WITHOUT_USER_ACTION`. `STATUS_PENDING_USER_ACTION` → `NeedsUserAction`; `STATUS_FAILURE_BLOCKED`/`_INVALID`/`_CONFLICT`/`_ABORTED` → `Blocked`, `Invalid`.

- [x] Test `waitsWhileSending` (Plan: „Update während `SENDING` → wartet“): Fake-Gate hält, `install` startet erst danach; Timeout 10 min → `Blocked`, Datei bleibt.
- [x] Test `invalidFileNeverReachesSession`: `verify` falsch → `Invalid`, Datei weg, keine Sitzung geöffnet.
- [x] Test `abortShowsAutoBlockerHint`: `STATUS_FAILURE_ABORTED` und `STATUS_FAILURE_BLOCKED` auf Samsung (`Build.MANUFACTURER == "samsung"`) → `Blocked(autoBlocker = true)`; auf anderen Herstellern nur allgemeiner Hinweis.
- [x] Test `firstTimePermissionAndLaterSilent`: `canRequestPackageInstalls()` falsch → `NeedsUserAction` zur Einstellung (`ACTION_MANAGE_UNKNOWN_APP_SOURCES`); Ergebnis `STATUS_SUCCESS` ohne Dialog → `Done`. Beide Pfade laufen (Plan 4.6, Q22).
- [x] Implementiere; `Done` wird nur gemeldet, wenn die App danach neu startet (`MY_PACKAGE_REPLACED` baut den Abruf neu auf: `SyncScheduler.rebuildAll()` aus dem vorhandenen `BootReceiver`-Weg, hier Test `rebuildsSyncAfterReplace`).
- [x] Commit `feat(android): install update`.

### Aufgabe 11: Bildschirm, Hinweis und Tagesprüfung

**Dateien:** `UpdateScreen.kt`, `UpdateWorker.kt` (täglich, `UniquePeriodicWork`, nur mit Netz, keine Akkuausnahme nötig), Seite „Updates“ in `feature/settings` (Schalter „Nach Updates suchen“, Knopf „Jetzt suchen“, Version, Hinweis zum Auto Blocker mit Weg und Nachteil), Texte in 7 Sprachen.

- [x] Test `dailyCheckCanBeSwitchedOff`: Schalter aus → `UpdateWorker` plant nicht, `check()` wird nie aufgerufen (Test mit Fake-Client, null Anfragen).
- [x] Test `noInstallWithoutTap`: Worker lädt keine APK, zeigt nur einen Hinweis; geladen wird erst nach „Aktualisieren“.
- [x] Test `layoutAt400And700And1280dp`, `StringsTest`, `DarkTextTest`.
- [x] Test `failedUpdateShowsAutoBlockerSteps` (Text „Einstellungen → Sicherheit und Datenschutz → Auto Blocker“).
- [x] Commit `feat(android): update screen and daily check`.

---

## Worker 8D: Release-Ablauf und Anleitung

**ART: bau** · **PLAN: docs/android/etappe-8.md**

### Aufgabe 12: Signierter Release-Build

**Dateien:** Modify `android/app/build.gradle.kts` (Zeilen 82-109): `signingConfigs.create("prudiiRelease")` nur wenn `ANDROID_KEYSTORE_PATH` gesetzt ist, Werte aus `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`; `release { signingConfigs.findByName("prudiiRelease")?.let { signingConfig = it } }`. `versionCode`/`versionName` kommen aus Gradle-Eigenschaften `-PversionCode`, `-PversionName` (Standard wie bisher). Ohne Schlüssel bleibt Release unsigniert (der Kommentar in Zeile 109 gilt weiter).

- [ ] Test (Gradle-Testlauf `./gradlew :app:assembleRelease` ohne Umgebung): erzeugt eine **unsignierte** APK, kein Fehler; Prüfung in einem Skript `scripts/android-verify-apk.sh` mit `apksigner verify` (erwartet: ohne Schlüssel „nicht signiert“).
- [ ] Prüfe `minifyEnabled`/R8 an Release: `proguard-rules.pro` hält Hilt, Room, MSAL, Angus Mail; `assembleRelease` und Start der Release-APK auf dem Emulator (Konto öffnen, Abruf) laufen. Fehlende Regeln ergänzen.
- [ ] Test `versionCodeMustRise`: Skript `scripts/android-version.sh` rechnet `versionCode` aus `X.Y.Z` = `X*10000 + Y*100 + Z` und schlägt fehl, wenn er nicht größer als der in `android-stable` ist.
- [ ] Commit `build(android): signed release build from environment`.

### Aufgabe 13: `android-release.yml`

**Dateien:** Create `.github/workflows/android-release.yml`. Aktionen mit festem Commit-SHA wie in `android.yml`; `permissions: contents: write`; Auslöser `push: tags: ['android-v*']` und `workflow_dispatch` (nur Bau, kein Release, wie `release.yml`); `timeout-minutes: 45`.

Schritte (jeder als eigener Abschnitt mit Namen):
1. Checkout, Java 21, Tag → `versionName` (`android-v1.2.3` → `1.2.3`), `versionCode` über `scripts/android-version.sh`.
2. `./gradlew testDebugUnitTest lintDebug` (die Prüfungen müssen grün sein, sonst kein Release).
3. Schlüssel entpacken: `echo "$ANDROID_KEYSTORE_BASE64" | base64 -d > "$RUNNER_TEMP/release.jks"`, Pfad in `ANDROID_KEYSTORE_PATH`; **kein** `set -x`, am Ende `rm -f` (`if: always()`). Fehlt ein Secret, bricht der Job mit klarer Meldung ab (kein stiller unsignierter Release).
4. `./gradlew assembleRelease`, dann `apksigner verify --print-certs`; der SHA-256 des Zertifikats muss zum Wert in der Variable `ANDROID_CERT_SHA256` (GitHub-Variable, öffentlich) passen.
5. APK nach `prudii-mail-<version>.apk`, `sha256sum`, `android-latest.json` schreiben (`versionCode`, `versionName`, `url` auf das Release-Asset, `sha256`, `notes` aus dem Tag-Text).
6. `gh release create "$TAG" --latest=false --title … --notes … <apk>`; danach **Prüfung**: `gh api repos/$GH_REPO/releases/latest --jq .tag_name` muss mit `v` beginnen, sonst `gh release delete` und Fehler.
7. `android-stable` anlegen oder aktualisieren: `gh release upload android-stable android-latest.json --clobber`, ebenfalls `--latest=false`; auch hier dieselbe „Latest“-Prüfung.

- [ ] Test `scripts/test-android-release.sh` gegen ein **Test-Repo** (das der Koordinator vorher anlegt, Fork des Repos mit einem Platzhalter-Release `v0.0.1` als „Latest“): Lauf per `workflow_dispatch` mit Eingabe `dry_run=false` und Test-Schlüssel erzeugt `android-v0.0.1-test`, „Latest“ bleibt `v0.0.1`, `android-stable` hat `android-latest.json` (Plan: „Release-Ablauf in einem Test-Repo“). Ohne Test-Repo: der Worker schreibt die Prüfung als Skript, führt sie mit `act` oder gegen eine Fake-`gh`-Funktion aus (Test `latestCheckFailsWhenAndroidIsLatest`, `latestCheckPassesForDesktopTag`) und meldet im Stand, dass der echte Lauf aussteht.
- [ ] Test `workflowLint`: `actionlint` (SHA-gepinnt, im Job `android.yml` ergänzen) meldet nichts. Außerdem: `release.yml` bleibt unverändert (Diff leer).
- [ ] Ergänze `android.yml`: `concurrency` hat schon `cancel-in-progress`; das doppelte Bauen bei PR+Push und das fehlende Zeitlimit stehen im Stand von Etappe 1 als offen. Zeitlimit gibt es seit `timeout-minutes: 30` — nur noch das doppelte Bauen beseitigen (nur `pull_request`, plus `push` auf `main`).
- [ ] Commit `ci(android): release workflow that never becomes Latest`.

### Aufgabe 14: `installieren.md`

**Datei:** `docs/android/installieren.md`, deutsch und englisch (je ein Abschnitt), Schritt für Schritt, mit den echten Menünamen der Samsung-Geräte aus 7F.

- [ ] Abschnitte: APK laden (GitHub-Release, Prüfsumme prüfen), „Unbekannte Apps installieren“ erlauben, **Auto Blocker** (Weg, Nachteil, ausschalten für Installation **und jedes Update**, danach wieder einschalten), Update in der App, Übernahme vom PC (Backup mit Zugangsdaten erstellen, Mindestlänge 8 Zeichen, Datei aufs Handy, `Einstellungen → Vom PC übernehmen`), Google/Microsoft neu anmelden, Entwicklerprüfung von Google (ab 2027: ADB-Weg, Wartezeit von einem Tag) mit Verweis auf Plan 4.6, was bei Schlüsselverlust passiert.
- [ ] Test `scripts/check-links.sh` (vorhandene Links, die Datei nennt keine Passwörter oder echten Schlüssel; `grep -iE "password|\.jks"` nur in Erklärtexten).
- [ ] Commit `docs(android): installation guide`.

---

## Worker 8E: Gerätetest, Abnahme, PR

**ART: bau** · **PLAN: docs/android/etappe-8.md**

### Aufgabe 15: Gerätetest (Emulator, soweit ohne Teil C möglich)

Mit dem Muster aus 7F (`docs/android/testapp.md`, lokale Testserver, Emulator `prudii_tab`). Die Sonderfälle Update-Dialog und Auto Blocker gibt es nur auf dem Samsung; sie gehören in die Abnahme des Besitzers.

- [ ] Backup auf dem PC erzeugen (Desktop-Programm, mit Zugangsdaten, Passwort ≥ 8, je ein IMAP- und POP3-Testkonto plus ein Google-Konto), per `adb push` aufs Gerät. Import → Konten da, Passwörter da (Abruf klappt ohne neue Anmeldung), Google-Konto steht auf „neu anmelden“, POP3-Post liegt im Postfach, „Auf dem Server löschen“ aus.
- [ ] Falsches Passwort, Backup einer erfundenen Version 99, Backup mit `../` im ZIP: je klare Meldung, Zahl der Konten und Mails davor und danach gleich.
- [ ] Update: zwei APKs mit `versionCode` 1 und 2 (Test-Schlüssel), lokaler Server liefert `android-latest.json`; Knopf „Aktualisieren“ installiert; danach sind Konten, Entwürfe, Postausgang und Abruf wie vorher (Zählung wie in 7F). Falsche Prüfsumme, andere App-ID, kleinerer `versionCode` → `Invalid`, Datei weg. Update bei laufendem Senden (Testserver hält `SMTP DATA`) wartet.
- [ ] 400/700/1280 dp, Drehen, Schrift 200 %, dunkles Thema für Import- und Update-Seite.
- [ ] Trage Ergebnis und offene Geräteprüfungen im „Stand“ ein. Commit `test(android): stage 8 on a device`.

### Aufgabe 16: Prüfung, Push, PR

- [ ] Ein unabhängiger Prüfer (Opus-Teil-Agent, `OPUS-GRUND: Krypto und Installationsweg`) liest nur die Diffs von `BackupCrypto`, `BackupArchive`, `ApkInstaller`, `android-release.yml` und sucht Wege zu Klartext auf der Platte, Pfad-Ausbruch, „Latest“-Verwechslung, Schlüssel im Log. Funde beheben, je Fund Test.
- [ ] Lokal: `cd android && ./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease` grün.
- [ ] Push, PR (ein PR für die Etappe), `gh pr merge --auto --merge`, Wache für CI (`orca automations watch-pr … --model claude-sonnet-5-5`). Nicht auf CI warten, `worker_done`.

---

## Offene Fragen an den Besitzer

Keine hält den Bau von 8A bis 8D auf; ohne Antwort gilt die Vorgabe.

1. **Test-Repo für den Release-Ablauf:** Darf der Koordinator ein privates Fork-Repo anlegen, in dem `android-release.yml` echt läuft? Ohne das bleibt Aufgabe 13 bei Skript-Prüfungen.
2. **Teil C:** Schlüssel, Google-Entwicklerkonto und die vier Secrets (plan.md Abschnitt 5, Teil C) fehlen für die Abnahme in 8E („App-ID und Schlüssel sind bei Google angemeldet“, „Schlüssel zweifach gesichert“). Vorher gibt es keinen echten Release.
3. **Entwürfe und Regeln vom PC** mit übernehmen? Vorgabe: nein.
4. **Name der Update-Datei:** `android-stable` mit `android-latest.json` (Plan 4.6) ist festgelegt; ist der Repo-Name `sLuCHaa/prudii-app` richtig?

## Abnahme (aus plan.md, unverändert)

Neuinstallation und ein Update auf Handy und Tablet nach `docs/android/installieren.md`; Konten, Entwürfe und Abruf überstehen das Update; App-ID und Schlüssel sind bei Google angemeldet; der Schlüssel ist zweifach gesichert. Danach läuft der Desktop-Updater nachweislich weiter (`releases/latest/download/latest.json` zeigt weiter auf einen `v*`-Release).

## Stand

**23.12.2026, Plan geschrieben (Plan-Worker).** Nichts gebaut, nichts gemessen. Branch `sLuCHaa/android-etappe8`, lokal, nicht gepusht. Etappe 7 ist auf `main` (PR 64).

**Ausgewertet, nicht noch einmal lesen:** `plan.md` Etappe 8, 4.1 bis 4.6, Abschnitt 5 Teil C, Abschnitt 6, Stand 9.7; `backup.rs` (Manifest, `accounts.json`, `pop3_uidls.json`, `credentials.enc`, `restore_credentials`) und `crypto.rs` (Hülle, KDF, AAD); `MailAccountStore.kt`, `AccountSetup.kt`, `Pop3MailEntity.kt`, `SettingsPage.kt`, `AppSettings.kt` (nur Köpfe); `settings.gradle.kts`, `app/build.gradle.kts`, `android.yml`, `release.yml` (Kopf).

**Nicht geprüft, beim Bauen klären:**
- Genaue Werte von `provider` und `auth_type` für Google/Microsoft in `accounts.json` (Aufgabe 3, `kindOf`): `src-tauri/src/commands/accounts*.rs` und `st/oauth.rs` lesen.
- Ob `pop3_uidls.state` die Werte `stored`/`deleted` hat (Aufgabe 5): `src-tauri/src/pop3/store.rs`.
- Wie der POP3-Abruf ein `.eml` in `mails`/`mail_bodies` legt, damit der Import denselben Weg nimmt (Aufgabe 5): `core/sync` und `core/mail/pop3` per Graph (`search_graph "Pop3Syncer"`).
- Ob die Fixture-Erzeugung über einen `#[ignore]`-Rust-Test sinnvoll ist oder ein kleines Skript in `test-fixtures/android/` einfacher ist (Aufgabe 1).
- Ob `REQUEST_INSTALL_PACKAGES` die Play-Store-Prüfung stört; nur im Update-Modul-Manifest eintragen, damit es mit dem Modul wegfällt.
- Ob R8 für Release schon einmal gebaut wurde (Aufgabe 12): bisher nur Debug-Builds in CI.

**Nächster Schritt:** siehe unten (8A erledigt).

**23.12.2026, Worker 8A fertig (Aufgaben 1 bis 3), lokal committet, nicht gepusht.** `:core:data:testDebugUnitTest` und `:core:data:lintDebug` sind grün.

**Gebaut** (Paket `com.prudii.mail.data.backup` in `android/core/data/src/main/kotlin/...`):
- `BackupArchive.kt`: `open`, `json`, `entries`, `stream`, `BackupException(kind)`, `BackupManifest`, `SUPPORTED_BACKUP_SCHEMA = 52`. Grenzen: Eintrag 100 MiB (`stream`), einzelne JSON-Datei 32 MiB (`MAX_JSON_FILE`, strenger als der Plan, damit ein Bomben-Eintrag nicht 100 MiB in den Speicher lädt), alle JSON zusammen 64 MiB, 100.000 Einträge, Verhältnis 200 (Untergrenze 64 KiB). `LimitedStream.available()` gibt 0 zurück, sonst reserviert `readBytes()` die ganze entpackte Größe.
- `BackupCrypto.kt`: `decrypt(envelope, passphrase)` und `StoredSecret` (mit `wipe()`). Falsches Passwort, falscher Tag und falsche Iterationen im AAD sind `WRONG_PASSPHRASE`; Version, KDF, Iterationen außerhalb 1 bis 10.000.000, kaputtes Base64/JSON sind `DAMAGED` (vor der Ableitung).
- `ImportPreview.kt` (`ImportPreview`, `ImportAccount`, `Skipped`, `Note.POP3_DELETE_OFF`) und `BackupImporter.kt`: `read(file, passphrase)`, `cancel()`, `pending: Pending(file, preview, secrets)`, `kindOf(accountJson)`, `fun interface KnownAccounts { exists(address, host) }` (Konstruktorargument, 8B reicht den echten Abgleich mit `MailAccountStore` hinein). `AccountKind` ist das vorhandene Enum aus `AccountSchedule.kt` (`IMAP, GMAIL, OUTLOOK, POP3`).
- Vorschau-Regeln: Google = `provider google` + `auth_type` ungleich `password`, Microsoft analog; POP3 = `incoming_protocol pop3`; sonst IMAP. `needsSignIn` = OAuth-Konto oder kein Passwort für die ID im entschlüsselten Teil. `alreadyHere` = `KnownAccounts` kennt Adresse+Host, oder dieselbe Adresse+Host steht im Backup schon früher (Groß/Klein egal). `pop3Mails` = UIDL-Zeilen des Kontos, deren `mail_id` als `mail_sources/<id>.eml` existiert. `Skipped` kommt aus `manifest.includes` plus nicht leere `drafts.json`/`mail_rules.json`.
- Tests: `BackupArchiveTest`, `BackupCryptoTest`, `BackupImporterReadTest`, Hilfen in `BackupTestSupport.kt` (`fixture()`, `zipOf()`); sie laufen mit Robolectric, weil sie echtes `org.json` brauchen.

**Abweichungen vom Plan, offen für 8E/Besitzer:**
- `cargo` gibt es auf diesem Rechner nicht. Die Fixtures in `test-fixtures/android/backup/` (`desktop-min.zip`, `credentials-sample.enc` + `.expected.json`, `credentials-umlaut.enc`) schreibt deshalb `make_fixtures.py` (Python, `cryptography` als unabhängige AES-GCM-Gegenprobe, Format nach `crypto.rs`/`backup.rs`), nicht ein Rust-Test. Sie sind also **nicht** vom Desktop-Programm geschrieben. Wo `cargo` da ist, sollte der `#[ignore]`-Test `write_android_fixture` nachgezogen und die Fixtures verglichen werden (Aufgabe 1, letzter Punkt noch offen).
- `desktop-min.zip` hat keine Zugangsdaten; der Importer-Test fügt `credentials.enc` im Test hinzu.
- Den Opus-Krypto-Review (Aufgabe 2) habe ich nicht als Teil-Agent laufen lassen (Auftrag: keine Teil-Agenten); die Gegenprobe gegen Python deckt AAD, PBKDF2 und UTF-8-Passwörter ab. Wer will, lässt `BackupCrypto.kt` noch einmal lesen.

**Geklärt aus „Nicht geprüft“:** `provider` ist `google`/`microsoft`, `auth_type` `oauth` (`accounts.rs:31-33`, `send.rs:222`); Gmail mit App-Passwort (`auth_type password`) bleibt IMAP. Noch offen: `pop3_uidls.state` (Werte `stored`/`deleted`?) und der POP3-Ablageweg (`mails`/`mail_bodies`) für 8B, sowie die übrigen Punkte oben für 8C/8D.

**Nächster Schritt:** Worker 8B (Aufgaben 4 bis 7): `ImportBridge`, `apply`, Bildschirm. `BackupImporter.pending.secrets` ist `internal` in `core:data`; `apply` gehört in dieselbe Klasse.

**23.12.2026, Worker 8B fertig (Aufgaben 4 bis 7), lokal committet (4 Commits bis `3555ba24`), nicht gepusht.** `:app:testDebugUnitTest`, `:feature:settings:testDebugUnitTest`, `:core:data:testDebugUnitTest` und `lintDebug` sind grün.

**Gebaut:**
- `android/app/.../account/AccountMapper.kt`: `mapAccounts`/`mapAccount` (Gmail/Outlook-Host, POP3-Sicherheit, SMTP `none` wird verworfen, Dubletten nach Adresse+Host, neue UUID bei belegter ID, Signatur aus `signatures.json` mit HTML zu Text über `plain()`); Test `AccountMapperTest` (13).
- `android/app/.../ImportBridge.kt`: `apply` (je Konto `AccountLogins.add`, also verschlüsseln, Marke, speichern, Marke weg, mit Rückbau; Konten ohne Passwort/OAuth werden mit `pauses.loginRejected` angehalten und stehen in `needSignIn`), POP3-Post (`importMails`: bekannte UIDLs übersprungen, `.eml` über `Pop3Files.write` mit 25-MB-Grenze, Dublette nach sha256/Message-ID, `server_deleted` oder lokal gelöscht ohne `.eml` gibt nur eine DELETED-Marke, sonst `Pop3Store.save(... STORED, announce=false)`, Zeile `quiet`). Der Fortschritt ist `StateFlow<ImportProgress?>`. `AppSync.importBridge(openSignIn, saved)` (Zeile um 503), `accountSaved` stößt den ersten Abruf an. Test `ImportBridgeTest` (10, darunter `importedAccountsAreSyncedOnce`).
- `feature/settings`: `ImportHost` in `SettingsHost.kt`, `ImportUi`/Import-Teil in `SettingsViewModel.kt` (Passphrase als `CharArray`, nur im ViewModel, nach `read` überschrieben; Kopie `cacheDir/import.zip` wird nach Erfolg, Fehler und Abbruch gelöscht), `ImportPage.kt` (`ImportRoute`, `ImportPage`; Zurück während der Übernahme fragt nach), `SettingsPages.IMPORT` + Zeile in `SettingsPage.kt` (nur wenn `importer != null`), 41 Texte + 5 Plurale in 7 Sprachen. Tests in `ImportPageTest` (inkl. `backDuringImportAsksFirst`).
- `SettingsBridge(context, sync, openSignIn)` setzt `importer`; `MainActivity` reicht `screens::signInAgain` durch („Jetzt anmelden“ öffnet die Kontenseite des Kontos).

**Abweichungen vom Plan:** `mapAccounts` und `apply` liegen im Modul `app` (nicht in `BackupImporter`), weil `MailAccount`, `SenderSettings` und `Pop3Store` aus `core:data` nicht sichtbar sind. `apply(selection)` ohne Vorschau-Parameter (nimmt `importer.pending`); `BackupImporter` hat dafür `Pending.passwordOf` und `withArchive`. Die 50-Mails-Gruppierung in einer Transaktion fehlt (jedes `pop3.save` ist eine eigene Transaktion). Sync-Modus: Intervall 1 bis 14 und nicht POP3 gibt EVERY_5, sonst EVERY_15. Passphrase-Fehler und „nicht lesbar“ zeigt der Bildschirm ohne Detail. `pop3_uidls.state` hat `stored`/`restored`/`server_deleted` (geklärt). Teil-Agenten gab es nicht.

**Offen / für 8E:** Gerätetest der Übernahme mit einem echten Desktop-Backup (die Fixtures sind aus Python, nicht vom Desktop); „Jetzt anmelden“ bei Google/Microsoft öffnet nur die Kontenseite, der OAuth-Gang selbst ist dort nicht neu getestet; nach dem Import eines POP3-Kontos löscht der erste Abruf lokale Zeilen, deren UIDL nicht mehr auf dem Server steht (`?gone:`), das ist das normale Verhalten. Der letzte Worker prüft Lint/Tests einmal ganz und öffnet den PR.

**23.12.2026, Worker 8C fertig (Aufgaben 8 bis 11), lokal committet (4 Commits), nicht gepusht.** Grün: `:feature:update:testDebugUnitTest`+`lintDebug`, `:feature:settings:testDebugUnitTest`+`lintDebug`, `:app:testDebugUnitTest`+`lintDebug`+`assembleDebug`, `-PwithoutUpdates :app:compileDebugKotlin`.

**Gebaut:**
- Modul `android/feature/update` (Paket `com.prudii.mail.update`, hängt nur von `core:data`, plus OkHttp und WorkManager). `UpdateInfo.kt` (`HostPolicy`, `get()` mit Hand-Weiterleitung, jede Station geprüft), `UpdateChecker` (Manifest-Felder `versionCode` (Zahl), `versionName`, `url`, `sha256`, optional `notes`; APK-URL nur `https://github.com` oder `objects.githubusercontent.com`; 64 KiB), `UpdateDownloader` + `ApkVerifier` + `UpdateException` (Datei `cacheDir/updates/prudii-update.apk`, 200 MiB Grenze), `ApkInstaller` (+ `InstallResult`, `OutboxGate`, interne `InstallSessions`/`PackageInstallerSessions`), `UpdateController` (`check()`, `update()` erst nach Tipp), `UpdateWorker` + `UpdateScheduler` + `UpdateSettings` + `DailyCheck` (1 Tag, nur mit Netz, Hinweis als Benachrichtigung, dieselbe Version nur einmal), Texte der Benachrichtigung in 7 Sprachen. `REQUEST_INSTALL_PACKAGES` steht nur im Manifest dieses Moduls.
- `feature/settings`: `UpdateHost`/`UpdateUi`/`UpdateFailure` in `SettingsHost.kt`, `SettingsHost.updater` (null = Seite fehlt), `UpdatePage.kt` (Schalter, Version, „Jetzt suchen“, Aktualisieren, Fortschritt, Auto-Blocker-Weg und Nachteil), `SettingsPages.UPDATES`, 22 Texte in 7 Sprachen.
- `app`: Build-Schalter `-PwithoutUpdates` (Modul weg, `BuildConfig.UPDATES` false; Quellordner `src/updates` oder `src/noupdates` mit `UpdateWiring.kt`), `SettingsBridge.updater`, `PrudiiApp` plant die Tagesprüfung, `AppSync.isSendingNow()` für das Warten.
- Tests: `UpdateCheckerTest` (10), `UpdateDownloaderTest` (9), `ApkInstallerTest` (6), `UpdateWorkerTest` (3, mit WorkManager-Test), `UpdatePageTest` (6, inkl. 400/700/1280 dp, Dunkeltext). `StringsTest` deckt die neuen Texte ab.

**Abweichungen vom Plan:** `UpdateScreen.kt` gibt es nicht im Modul: die Seite liegt in `feature/settings` (`UpdatePage.kt`), weil Settings das Modul nicht sehen darf (es muss wegfallen können). `rebuildsSyncAfterReplace` ist kein neuer Test: `RescheduleReceiver` hört schon auf `MY_PACKAGE_REPLACED`, getestet in `AlarmChainTest.rescheduleOnPackageReplaced` (`SyncScheduler.rebuildAll()` gibt es nicht). Der Opus-Review der Installationslogik lief nicht. Nach `PENDING_USER_ACTION` bleibt der Empfänger für das Endergebnis registriert; es kommt über `ApkInstaller.later` (noch nicht in der Oberfläche gezeigt, der Nutzer sieht nach dem Dialog wieder „Aktualisieren“). `ArchiveInfo` prüft keine Signatur (das macht Android beim Einspielen).

**Für 8D:** Das Manifest `android-latest.json` muss genau diese Felder haben: `{"versionCode": <Zahl>, "versionName": "...", "url": "https://github.com/sLuCHaa/prudii-app/releases/download/<tag>/<apk>", "sha256": "<64 Hex>", "notes": "..."}`. URL des Manifests: Konstante `UPDATE_MANIFEST_URL` in `UpdateWorker.kt` (Repo `sLuCHaa/prudii-app` stimmt mit `git remote`). Play-Store-Bau: `-PwithoutUpdates`.

**Offen / für 8E:** Echter Installationslauf auf dem Gerät (Sitzung, `USER_ACTION_NOT_REQUIRED`, Samsung Auto Blocker) ist nur mit Fakes getestet. Ob R8 im Release-Bau die Modulklassen (WorkManager-Worker per Name) behält, ist noch ungeprüft (8D, Aufgabe 12).

**Nächster Schritt:** (8D erledigt, siehe unten).

**23.12.2026, Worker 8D fertig (Aufgaben 12 bis 14), lokal committet (3 Commits), nicht gepusht.** Grün: `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleRelease -PversionCode=10203 -PversionName=1.2.3` (ohne Umgebung: `app-release-unsigned.apk`, `apksigner verify` meldet „nicht signiert“), `scripts/test-android-release.sh` (7 Prüfungen), `scripts/check-links.sh`, `actionlint` 1.7.12 lokal auf `android.yml` und `android-release.yml` ohne Meldung; `release.yml` unverändert.

**Gebaut:**
- `app/build.gradle.kts`: `signingConfigs.prudiiRelease` nur mit `ANDROID_KEYSTORE_PATH` (+ `_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`); `versionCode`/`versionName` aus `-PversionCode`/`-PversionName` (Standard 1 / 0.1.0).
- Skripte in `scripts/`: `android-version.sh` (X.Y.Z → X*10000+Y*100+Z, Anstieg gegen `CURRENT_VERSION_CODE` oder `android-latest.json` aus `android-stable`, `SKIP_RISE_CHECK=1` für Bau ohne Release), `android-verify-apk.sh <apk> signed|unsigned [sha256]`, `android-latest-check.sh` (Latest muss `v*` sein, sonst Release mit `DELETE_TAG` löschen), `test-android-release.sh` (Fake-`gh`), `check-links.sh`.
- `.github/workflows/android-release.yml`: Tag `android-v*` und `workflow_dispatch` (`dry_run` Standard true, `tag`); Tests+Lint, Schlüssel aus Secrets (fehlt eins oder `ANDROID_CERT_SHA256`: Abbruch), Signatur und Zertifikat-SHA-256 prüfen, Schlüssel löschen (`if: always()`), APK + `.sha256` + `android-latest.json`, `gh release create --latest=false`, Latest-Prüfung, `android-stable` anlegen/aktualisieren mit `--clobber`, erneute Prüfung. Bei `dry_run=true` nur Artefakt.
- `android.yml`: Job `actionlint` (gepinnt auf Version und SHA-256) plus `test-android-release.sh`; Pfadfilter um den Release-Workflow und die Skripte erweitert. Das „doppelte Bauen“ gab es schon nicht mehr (`push` nur auf `main`, sonst `pull_request`).
- `docs/android/installieren.md` (de/en, Menünamen aus den App-Texten und `testapp.md`).

**Offen / für 8E und den Besitzer:**
- **Echter Lauf des Release-Workflows gegen ein Test-Repo steht aus** (kein Test-Repo, kein Schlüssel hier). Nur die Skripte sind mit Fake-`gh` geprüft. Vor dem ersten echten Tag: Secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` und Variable `ANDROID_CERT_SHA256` anlegen; Release-Schlüssel erzeugen und zweifach außerhalb von GitHub sichern.
- **R8 ist im Release nicht eingeschaltet** (kein `isMinifyEnabled`, keine `proguard-rules.pro`); die Release-APK enthält also alle Klassen, und die Sorge um WorkManager-Worker per Name entfällt. Wer R8 will, braucht Regeln und einen Gerätelauf; nicht gemacht. Start der Release-APK auf dem Emulator wurde nicht geprüft (unsigniert, nicht installierbar ohne eigene Signatur).
- Der Workflow nimmt den Tag-Text für `notes` nur aus annotierten Tags, die der Checkout holt (sonst „Prudii Mail X.Y.Z“).
- `installieren.md` nennt die Samsung-Menünamen aus `testapp.md`/Plan; sie sind auf dem Gerät nicht neu geprüft (8E). Der „Latest“-Test nutzt `apksigner` nur lokal mit `ANDROID_HOME`.

**Nächster Schritt:** Worker 8E (Gerätetest, Abnahme, PR).

**23.12.2026, Worker 8E: Gerätetest nicht möglich, lokale Prüfung grün.** `cd android && gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease` endet mit Exit 0.

**Gerätetest:** `adb devices` ist auf diesem Rechner leer (das Samsung-Tablet hängt an PC 1), ein Emulator läuft nicht. Der AVD `prudii_tab` existiert, ich habe ihn nicht gestartet: Der Lauf bräuchte ein echtes Desktop-Backup, lokale Testserver (IMAP/POP3/SMTP, Manifest-Server) und zwei signierte APKs. Aufgabe 15 ist darum **nicht ausgeführt**; die Punkte sind alle offen.

**Offen für den Besitzer / Gerätelauf (nichts davon umgangen):**
- Import mit einem **echten Desktop-Backup** (IMAP, POP3, Google; Passwort ≥ 8): Konten, Passwörter, Google auf „neu anmelden“, POP3-Post, „Auf dem Server löschen“ aus. Die Fixtures sind aus Python, nicht vom Desktop-Programm (`cargo`-Test `write_android_fixture` fehlt noch).
- Falsches Passwort, Version 99, `../` im ZIP auf dem Gerät (Unit-Tests decken sie ab).
- Update mit zwei APKs (versionCode 1 und 2), Knopf „Aktualisieren“, Zählung wie in 7F; falsche Prüfsumme, andere App-ID, kleinerer versionCode; Update bei laufendem SMTP-`DATA`.
- Samsung: Update-Dialog und Auto Blocker; Menünamen in `installieren.md` auf dem Gerät prüfen.
- 400/700/1280 dp, Drehen, Schrift 200 %, dunkles Thema (Robolectric-Tests laufen, Gerät nicht).
- OAuth-Neuanmeldung nach Import (Google/Microsoft).
- Release-Workflow echt gegen ein Test-Repo; Release-Schlüssel, vier Secrets, Variable `ANDROID_CERT_SHA256`, Schlüssel zweifach sichern, App-ID bei Google anmelden (Teil C).
- R8 ist im Release aus; Start der signierten Release-APK ungeprüft.
- Opus-Review der Backup-, Import-, Update- und Release-Dateien: nachgeholt am 24.12.2026 (Branch `sLuCHaa/android-etappe8-pruefung`), Korrekturen mit Tests. POP3-Post, die auf dem Server gelöscht, aber noch auf dem PC ist, kommt jetzt mit. Der Probelauf des Release-Workflows baut ohne Tag-Eingabe `android-v0.0.1`.
- `OutboxNotifierTest.onlyWhenTheAppIsNotOpen` fiel einmal in drei Läufen aus, unabhängig von diesen Änderungen; noch nicht behoben.

**Nächster Schritt:** PR ist offen; die Wache übernimmt CI.

**24.12.2026, Nachprüfung (Branch `sLuCHaa/android-etappe8-pruefung`).** Drei Punkte aus der Opus-Prüfung behoben, je mit Test: (a) Import-Vorschau zeigt je Konto die Server (`ImportAccount.incoming/outgoing`, `ServerLine`; Gmail/Outlook keine, SMTP ohne Verschlüsselung nicht, wie die Übernahme es verwirft); (b) `android-release.yml`: Job `build` mit `contents: read`, nur Job `publish` mit `contents: write` (lädt das Artefakt, legt Releases an); `test-android-release.sh` prüft das; (c) `android-latest-check.sh` löscht nur bei gelungener Abfrage mit Latest ohne `v*`, nicht bei Abfragefehler oder leerer Antwort. Dazu: numerische HTML-Entities (`&#10;`) in Zitaten bei Antwort/Weiterleiten und in Signaturen beim Import werden jetzt decodiert (`decodeHtmlEntities`).

**Emulator (Teil-Agent, `prudii_tab`, Variante `-PprudiiLokal`):** geprüft und ohne Fehler: Import mit Python-Fixture (falsches Passwort, Version 99, `../` im ZIP: je klare Meldung; richtiges Passwort: Vorschau mit Servern, 4 Konten da, Google/Outlook „neu anmelden“, 2 POP3-Mails); Vorschau, Ergebnis und Update-Seite bei 400/700/1280 dp, Drehen, Schrift 200 %, dunkles Thema. Kleinigkeiten ohne Fehler: „Übernehmen“ sitzt bei 400 dp/200 % eng über der Navigationsleiste; „Jetzt suchen“ wirkt im dunklen Thema blass. Emulator beendet.

**Nicht geprüft:** Backup mit dem echten Desktop-Exportcode (kein `cargo`/MSVC auf diesem Rechner; Fixtures weiter aus Python). Update-Lauf mit zwei APKs gegen lokalen Server: nicht möglich ohne Änderung am Produktionscode, `UPDATE_MANIFEST_URL` ist fest `https://github.com/...` und die Host-Regel lässt nur GitHub zu; Update bleibt durch Unit-Tests mit Fakes abgedeckt. Kontenzahl vor/nach Fehlversuch nicht einzeln gezählt (Liste erst nach Erfolg geöffnet). Abruf der importierten Konten (kein Server), Samsung, OAuth, echter Release-Lauf, Release-Schlüssel (Teil C) weiter offen. `actionlint` lokal nicht vorhanden, `android-release.yml` nur per Skript-Test geprüft.

**Nächster Schritt:** PR ist offen; die Wache übernimmt CI.
