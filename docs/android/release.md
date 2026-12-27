# Android: Release-Version mit Update-Funktion

> **Für Worker:** Lies nur deine Etappe, „Regeln“, „Entscheidungen“ und „Stand“. Je Etappe ein frischer Worker auf demselben Branch, Test zuerst, eigene Commits, am Ende den „Stand“ ergänzen.

**Ziel:** Prudii Mail für Android erscheint als signierte APK auf GitHub, hat einen festen Download-Link für die Website und aktualisiert sich nach einem Tipp selbst.

**Aufbau:** Das meiste steht seit Etappe 8 (`etappe-8.md`): Release-Ablauf, Skripte, Modul `feature/update`, Seite „Updates“. Dieser Plan schließt die Lücken bis zum ersten echten Release. Ein Branch, ein PR; der Release selbst kommt danach.

**Stack:** Kotlin, Compose, OkHttp, WorkManager, `PackageInstaller`, MSAL, GitHub Actions.

## Regeln

- Das Repo ist öffentlich: keine echten Namen, Adressen oder Mails, keine lokalen Pfade mit Benutzernamen, keine Entwürfe, keine Hinweise auf Werkzeuge in Commits.
- **Kein Schlüssel, Passwort oder Secret in Repo, Chat, Log oder Bericht.** Fingerabdrücke, Paketnamen und Client-IDs sind nicht geheim.
- `.github/workflows/release.yml` und `src-tauri/` bleiben unverändert. Tag, Release, Secrets und Repo-Einstellungen nur auf Auftrag des Besitzers.
- **Kein Android-Release darf „Latest“ sein.** Weder Update-Suche noch Download-Link der App benutzen `releases/latest`.
- `com.prudii.mail.debug` behält Paketname, Schlüssel und Daten. Nie deinstallieren oder Daten löschen.
- Neue Texte in en, de, es, fr, pt, ru, zh; `StringsTest` je Modul prüft das. Farben nur aus dem Theme, Tippflächen ab 48 dp, `LocalReducedMotion` beachten.
- Prüfbefehl in `android/`: `./gradlew testDebugUnitTest lintDebug assembleDebug`; dazu im Repo `bash scripts/test-android-release.sh`.

## Befund

### 1. Was schon da ist

| Teil | Fundstelle |
|---|---|
| Release-Ablauf: Tag `android-v*` baut, prüft, signiert, veröffentlicht; Probelauf ohne Release | `.github/workflows/android-release.yml:15-28`, Schlüssel `:85`, Zertifikat-Prüfung `:114`, Manifest `:125`, Release `:175` und `:184` |
| Release-Schlüssel nur aus der Umgebung, sonst unsignierte APK | `android/app/build.gradle.kts` `signingConfigs` und `release` |
| `versionCode` = X·10000 + Y·100 + Z, muss steigen | `scripts/android-version.sh` |
| Signatur und „Latest“ prüfen, Skript-Tests | `scripts/android-verify-apk.sh`, `android-latest-check.sh`, `test-android-release.sh` |
| Suche, Laden mit SHA-256, App-ID und Version prüfen, Installieren, Tagesprüfung | `android/feature/update/src/main/kotlin/com/prudii/mail/update/` |
| Seite „Updates“ mit Schalter „Nach Updates suchen“ (ab Werk an) | `android/feature/settings/…/UpdatePage.kt:63` |
| Anleitung de/en | `docs/android/installieren.md` |

Noch nie gelaufen ist der Ablauf selbst: Es gibt weder die `ANDROID_*`-Secrets noch ein Android-Release.

### 2. Der Desktop-Updater

- Er liest `releases/latest/download/latest.json` (`src-tauri/tauri.conf.json:63-66`). Den Desktop-Ablauf startet nur `v*` (`.github/workflows/release.yml:16-19`); `android-v*` und `android-stable` passen nicht darauf.
- GitHub nimmt als „Latest“ das neueste Release, das weder Entwurf noch Vorabversion ist, sortiert nach dem Datum des Commits. Ein Android-Release von heute läge damit vor dem Desktop. Heute schützt `--latest=false` und die Prüfung danach.
- Auch das Abzeichen in der `README.md` folgt „Latest“. Die Download-Zählung (`scripts/count-downloads.mjs`, `INSTALLER`) kennt keine `.apk`.

### 3. und 4. Lücken bis zum Release

1. **Microsoft-Anmeldung geht in der Release-App nicht:** Adresse und Hash der Testapp stehen fest in `android/app/src/main/AndroidManifest.xml:70-72` und `res/raw/msal_config.json:3`.
2. **Die Testapp würde Release-Updates anbieten**, die sie wegen des anderen Paketnamens nie installieren kann (`UPDATES` gilt für alle Bauarten).
3. **R8 ist nur in `schnell` an**, `release` ist ungeprüft und größer (`schnell` etwa 11 MB, Debug etwa 60 MB).
4. **Kein fester APK-Link:** `android-stable` enthält nur `android-latest.json`.
5. **Offline heißt „Keine neuere Version gefunden“:** `UpdateChecker.check()` gibt bei Netzfehlern `null` zurück.
6. **Nach „Weiter“ ist der Stand weg:** `UpdateRoute` ruft `settle()`, der Nutzer muss neu suchen und laden. `ApkInstaller.later` zeigt niemand an.
7. **Der Hinweis führt nicht zum Update:** Die Benachrichtigung öffnet nur die App, das Ergebnis der Tagesprüfung sieht die Seite nicht, im Posteingang steht nichts. Sind Benachrichtigungen aus, gilt die Version trotzdem als gemeldet (`DailyCheck.run`).

**Umzug von der Testapp:** Die Release-App `com.prudii.mail` ist für Android eine zweite App mit leerem Speicher.

| Was | Weg |
|---|---|
| IMAP- und POP3-Konten, Gmail mit App-Passwort: Server, Passwort, Signatur, Farbe, Abstand | Testapp „Sicherung erstellen“ (`ExportBridge.kt`), in der Release-App die Datei übernehmen |
| Gmail- und Microsoft-Anmeldung | neu anmelden |
| Mails von IMAP, Gmail und Microsoft | kommen vom Server |
| POP3-Mails, die nur noch auf dem Handy liegen | gehen nicht mit, vorher in der Testapp prüfen |
| Einstellungen, Entwürfe, Postausgang, Reihenfolge | neu einstellen; Entwürfe und Postausgang vorher leeren |
| Benachrichtigungen, Akku-Ausnahme, „Unbekannte Apps“ | für die neue App erneut erlauben |

**Anmeldungen:** Google erkennt die App an Paketname und SHA-1 des Zertifikats (im Code steht keine Client-ID, `PlayGoogleAuthApi.kt`). Microsoft braucht eine Android-Plattform mit Paketname und Base64 des SHA-1. Beide brauchen einen **zweiten** Eintrag, die der Testapp bleiben.

## Entscheidungen

- **Schlüssel:** Der Besitzer erzeugt ihn im eigenen Terminal (Befehl in `plan.md`, Abschnitt 5, Teil C) und sichert Datei und Passwort an zwei Orten außerhalb von GitHub. Eigener Schlüssel, nicht der Test-Schlüssel. Verloren heißt: nie wieder ein Update.
- **Bauen in der CI.** Die vier Secrets liegen in der GitHub-Umgebung `android-release`, erlaubt nur für `main` und `android-v*`, mit Freigabe durch den Besitzer. Lokal wird nur mit dem Test-Schlüssel gebaut.
- **Alle Android-Releases sind Vorabversion und `--latest=false`.** So können sie auch durch späteres Bearbeiten nicht „Latest“ werden. Der Preis ist das Schild „Pre-release“ auf GitHub; Website und App zeigen es nicht.
- **Fester Link für die Website:** `https://github.com/sLuCHaa/prudii-app/releases/download/android-stable/prudii-mail-android.apk`, Prüfsumme daneben mit `.sha256`. Er gilt erst ab dem ersten Release.
- **Die App liest weiter** `releases/download/android-stable/android-latest.json` (`UPDATE_MANIFEST_URL`) und lädt die APK mit Versionsnummer. „Unveränderliche Releases“ müssen im Repo aus bleiben, sonst lässt sich `android-stable` nicht erneuern.
- **Eigene Versionen**, unabhängig vom Desktop: `0.9.0` und `0.9.1` als echter Probelauf, dann `1.0.0`.
- **Nichts lädt oder installiert ohne Tipp.** Die Tagesprüfung meldet nur.
- **Im Play Store** entfiele das Modul (`-PwithoutUpdates`).
- **Freigaben des Besitzers (27.12.2026):** Die Vorschläge zu den offenen Fragen gelten, mit einer Ausnahme: **jetzt kein Google-Entwicklerkonto.** Installiert wird wie bisher per Bestätigung des Nutzers. Die Eintragung der App bei Google (Android-Client) und Microsoft (Plattform „Android“) bleibt nötig.
  - Schlüssel liegt als Secret in der geschützten Umgebung; der Besitzer erzeugt ihn selbst; gebaut wird in der CI, jeder Release mit Freigabe.
  - Versionen ab `1.0.0` mit eigener Zählung; Probelauf `0.9.0` und `0.9.1`.
  - „Neu in dieser Version“ auf Deutsch und Englisch, andere Sprachen sehen Englisch.
  - Hinweis im Posteingang zusätzlich zur Benachrichtigung, mit „Später“.
  - Der Entwurf der Update-Ansicht liegt als Bilder außerhalb des Repos (Ordner `release-mockup` im Chat-Arbeitsverzeichnis des Besitzers).

## Was der Besitzer selbst tun muss

Vor Etappe 5, die ersten vier Punkte am besten sofort. Details stehen in `plan.md`, Abschnitt 5, Teil C.

1. [ ] Release-Schlüssel erzeugen, zweifach sichern. SHA-1, SHA-256 und Microsoft-Hash dem Koordinator geben (nicht geheim).
2. [ ] Google Cloud Console, dasselbe Projekt wie bisher: „Clients“ → neuer Android-Client, `com.prudii.mail`, SHA-1 des Release-Schlüssels. „Audience“ ablesen: Bei „Testing“ laufen Anmeldungen nach 7 Tagen ab.
3. [ ] Microsoft Entra, vorhandene App: „Authentication“ → Plattform „Android“, `com.prudii.mail`, Microsoft-Hash des Release-Schlüssels.
4. [ ] ~~Android Developer Console~~ entfällt vorerst (Entscheidung 27.12.2026). Google beginnt den weltweiten Start der Entwicklerprüfung im Januar 2027; dann neu prüfen.
5. [ ] GitHub: Umgebung `android-release` mit den vier Secrets, Variable `ANDROID_CERT_SHA256`, sich selbst als Freigeber.
6. [ ] Nach dem Release: Testapp sichern, Release-App laden, Sicherung übernehmen, bei Google und Microsoft anmelden. In der Testapp Benachrichtigungen und Abruf abschalten, sonst meldet sich jede Mail doppelt.

## Etappe 1: Bauart „release“

**Modell:** Sonnet. **Dateien:** `android/app/build.gradle.kts`, `android/gradle.properties`, `app/src/main/AndroidManifest.xml`, `app/src/test/…/ManifestTest.kt`, `scripts/android-verify-apk.sh`, `docs/android/fingerabdruecke.md`.

- [x] Platzhalter `msalHost` und `msalPath` im Manifest. `defaultConfig` trägt die heutigen Testwerte, `release` trägt `com.prudii.mail` und `/<hash>` aus `prudii.releaseSignatureHash` in `android/gradle.properties` (bis zum Schlüssel leer). `schnell` behält die Testwerte.
- [x] `release` bekommt eine erzeugte `raw/msal_config.json` nach dem Muster von `lokalRes`: gleicher Inhalt, nur `redirect_uri` = `msauth://com.prudii.mail/<hash, URL-kodiert>`.
- [x] `ManifestTest.theMicrosoftRedirectComesBackToTheApp` bleibt grün. `android-verify-apk.sh` vergleicht bei `signed` zusätzlich Paketname und `msauth`-Pfad der APK mit dem SHA-1 des Zertifikats; leerer oder falscher Hash bricht ab. Skript-Tests: `msalHashMatches`, `msalHashMissingFails`, `msalHashOfTestKeyFails`.
- [x] R8 wie in `schnell` nach `release` (`isMinifyEnabled = true`, `isShrinkResources = false`, dieselben Regeln).
- [x] `UPDATES` nur in `release` wahr; in den anderen Bauarten gibt `updateHost` `null` zurück und `scheduleUpdateCheck` löscht die geplante Arbeit. Test `testAppNeverAsksForUpdates`. `UpdatePageTest` und die Modultests laufen weiter in Debug.
- [x] `assembleRelease` und `assembleSchnell` bauen. Commit `build(android): release variant with its own sign-in address`.

## Etappe 2: Suchen, Laden, Installieren

**Modell:** Opus, wegen Installationsweg und Zustände nach Prozessende. **Modul:** `feature/update`, `app/src/updates`.

- [x] `UpdateChecker.check(): CheckResult` mit `Newer(info)`, `UpToDate`, `Unreachable` (Netz, Status ungleich 200, unlesbar). Neu `UpdateState.CheckFailed`, `UpdateUi.CheckFailed`. Tests: `offlineIsNotUpToDate`, `missingManifestIsUnreachable`, `brokenJsonIsUnreachable`.
- [x] `UpdateInfo` bekommt `size: Long?` und Texte je Sprache. Manifest-Felder `size` (Zahl) und `notesByLanguage` (`{"de": "…"}`), beide freiwillig; Reihenfolge Sprache der App, dann `notes`. Tests: `oldManifestStillReads`, `notesFollowTheLanguage`.
- [x] `UpdateSettings.found` speichert das zuletzt gefundene Manifest und liest es mit derselben Prüfung. Es verfällt, sobald `versionCode` nicht mehr größer als die installierte Version ist. Controller und Tagesprüfung teilen es. Tests: `dailyFindShowsOnThePage`, `foundIsGoneAfterTheUpdate`.
- [x] `ApkVerifier` vergleicht zusätzlich das Zertifikat der Datei mit dem der installierten App (`GET_SIGNING_CERTIFICATES`), damit der Nutzer eine klare Meldung bekommt statt eines Fehlers von Android. Test `otherCertificateIsInvalid`.
- [x] Installation fortsetzen: Fehlt „Unbekannte Apps“, bleibt die geprüfte Datei liegen; kommt der Nutzer mit Erlaubnis zurück (`onResume`), geht es ohne neues Laden weiter. `ApkInstaller.later` führt zu `Blocked`, `Failed` oder zurück zu `Available`. `settle()` verwirft das Angebot nicht mehr. Tests: `permissionThenInstallsWithoutSecondDownload`, `returnWithoutPermissionOffersAgain`, `cancelInSystemDialogOffersAgain`.
- [x] Commit je Punkt, Prüfbefehl, Stand.

## Etappe 3: Seite und Hinweise

**Modell:** Opus, wegen Stil. **Module:** `feature/settings`, `feature/inbox`, `feature/update`, `app`. Vorlage ist der freigegebene Entwurf (Pfad im Auftrag).

- [ ] **Seite „Updates“** (`UpdatePage.kt`), nur vorhandene Bausteine: Version als `BigValue`; bei neuer Version „Version X ist verfügbar“, „Neu in dieser Version“ mit bis zu 5 Zeilen, Knopf „Aktualisieren · 11 MB“; Laden mit Balken und Prozent; „Prudii schließt sich kurz“ beim Installieren; `CheckFailed` als eigene Meldung mit „Noch einmal suchen“; Zeitpunkt der letzten Suche. Schalter und Auto-Blocker-Hilfe bleiben.
- [ ] **Übersicht der Einstellungen:** Zeile „Updates“ zeigt „Version X ist verfügbar“ in der Akzentfarbe (`updateSummary`).
- [ ] **Posteingang:** `Banner.Update(versionName)` im Stil von `InboxBanner`, Grund `primaryContainer`, Symbol `Download`, Knöpfe „Später“ und „Ansehen“. Es steht in `InboxStates.banner()` ganz hinten, nach „Offline“. „Später“ gilt dauerhaft für diese Version. Tests: `updateBannerComesLast`, `laterHidesOnlyThisVersion`, `bannerOpensUpdates`.
- [ ] **Benachrichtigung:** eigenes einfarbiges Symbol, Tipp öffnet die Seite „Updates“ über ein Intent-Extra wie `openOutboxIntent` in `MainActivity.kt`. Als gemeldet gilt eine Version nur, wenn die Benachrichtigung wirklich erschien. Tests: `noteOpensUpdates`, `mutedVersionIsToldLater`.
- [ ] **Nach dem Update:** Benachrichtigung „Prudii ist aktualisiert“ mit Version, einmal, Tipp öffnet die App. Test `updatedNoteOnce`.
- [ ] Bilder bei 400, 700, 1280 dp, hell und dunkel, Schrift 1,0 und 2,0 ansehen, nicht committen. Commit je Punkt.

## Etappe 4: Release-Ablauf und Download-Link

**Modell:** Sonnet. **Dateien:** `.github/workflows/android-release.yml`, `scripts/`, neu `android/release-notes/<version>/{en,de}.txt`.

- [x] Job `build` läuft in der Umgebung `android-release`.
- [x] Texte aus `android/release-notes/<version>/`; fehlt `en.txt`, bricht ein Release ab, der Probelauf nicht. Manifest mit `size` und `notesByLanguage`.
- [x] Beide `gh release create` mit `--prerelease --latest=false`, ebenso `gh release edit android-stable`.
- [x] `android-stable` bekommt erst `prudii-mail-android.apk` und `.sha256`, **zuletzt** `android-latest.json`. So zeigt das Manifest nie auf etwas, das fehlt. Danach lädt ein Schritt APK und Manifest über die öffentlichen Adressen und vergleicht SHA-256 und `versionCode`.
- [x] `android-latest-check.sh` prüft zusätzlich, dass `releases/latest/download/latest.json` lesbar ist und eine Version hat.
- [x] `mapping.txt` (R8) als Artefakt des Laufs aufheben.
- [x] `count-downloads.mjs` zählt `prudii-mail-<version>.apk` und `prudii-mail-android.apk`. Beim Erneuern der festen Datei beginnt deren Zähler neu; das nehmen wir hin.
- [x] Skript-Tests: `everyAndroidReleaseIsPrerelease`, `manifestIsUploadedLast`, `releaseYmlUntouched`; `actionlint` ohne Meldung. Commit `ci(android): stable download link`.

## Etappe 5: Anleitung, Probelauf, Release

**Modell:** Sonnet. Braucht die Punkte 1 bis 5 des Besitzers. Jeder Tag nur auf seinen Auftrag.

- [ ] `prudii.releaseSignatureHash` und `fingerabdruecke.md` mit den Werten des Release-Schlüssels füllen. `installieren.md`: fester Link, Umzug von der Testapp, erneute Erlaubnisse. In `plan.md` Abschnitt 4.6 und Teil C auf dieses Dokument verweisen.
- [ ] Unabhängige Durchsicht des Branches, Prüfbefehl, Push, PR.
- [ ] Nach dem Merge: Probelauf von Hand ohne Release (`dry_run`), APK prüfen.
- [ ] `android-v0.9.0`: Neuinstallation auf Handy und Tablet, Gmail und Microsoft anmelden, Sicherung übernehmen.
- [ ] `android-v0.9.1`: Update aus der App. Konten, Mails, Entwürfe und Abruf sind danach da. Einmal ohne Erlaubnis, einmal mit eingeschaltetem Auto Blocker, einmal offline.
- [ ] Der Desktop findet weiter seine Version: `releases/latest` ist ein `v*`-Tag.
- [ ] `android-v1.0.0`, danach den festen Link an die Website geben.

## Worauf die Durchsicht achtet

1. Der Prozess endet während der Installation: Beim nächsten Start steht die neue Version da, kein altes Angebot.
2. Update, während eine Mail gesendet wird: Es wartet (`OutboxGate`).
3. Der Nutzer überspringt Versionen: Es gibt immer nur das neueste Angebot, Migrationen laufen durch.
4. Netz bricht beim Laden ab: Datei weg, Angebot bleibt.
5. Release-App und Testapp nebeneinander: Beide laufen, keine nimmt der anderen die Anmeldung weg.

## Offene Fragen an den Besitzer

Alle beantwortet am 27.12.2026 (siehe „Entscheidungen“): 1 ja, 2 **kein Entwicklerkonto jetzt**, 3 eigene Zählung, 4 ja, 5 ja.

Offen bleibt: Ob die Entwicklerprüfung ab Januar 2027 ein Konto für die Verteilung außerhalb des Play Stores verlangt. Neu bewerten, sobald Google die Regeln für Deutschland nennt.

## Stand

**27.12.2026, Plan geschrieben.** Stand des Codes: `origin/main` (`76debcb2`). Kein App-Code, kein Schlüssel, kein Release, nichts gepusht.

**Ausgewertet, nicht noch einmal lesen:** beide Release-Abläufe, `android.yml`, alle `scripts/android-*`, `count-downloads.mjs`, `etappe-8.md` ab Aufgabe 8, `plan.md` 4.6 und Abschnitt 5, das ganze Modul `feature/update`, `UpdateWiring.kt`, `UpdatePage.kt`, `ExportBridge.kt`, `InboxBanner.kt`, `SettingsHome.kt`.

**Nicht geprüft:** ein echter Lauf des Release-Ablaufs, die Release-APK mit R8 auf einem Gerät, das Verhalten des Auto Blockers bei Updates, die Einträge in den Konsolen, ob Google für den zweiten Client eine neue Prüfung verlangt.

**Offen vor Etappe 3:** der Entwurf der Update-Ansicht (außerhalb des Repos) und seine Freigabe. Werte: Farben `core/ui/…/MailColors.kt`, Schrift `PrudiiTheme.kt`, Karten `PrudiiCard.kt` und `Rows.kt`, Seitenrahmen, Hinweise und Knöpfe `Page.kt`, Balken `feature/settings/…/Progress.kt`, Symbole `core/ui/src/main/res/drawable`. Ansichten: Übersicht mit Zeile „Updates“, Seite (aktuell, verfügbar, lädt, blockiert), Posteingang mit Hinweis, Benachrichtigung, je hell und dunkel.

**28.12.2026, Etappe 1 gebaut** (lokal committet, nicht gepusht). Branch heißt jetzt `sLuCHaa/android-release`. Entscheidungen des Besitzers stehen oben; kein Google-Entwicklerkonto jetzt.

- Manifest: `${msalHost}`, `${msalPath}` (`AndroidManifest.xml:70-72`); Werte je Bauart in `android/app/build.gradle.kts` (Testwerte in `defaultConfig` und `schnell`, `com.prudii.mail` und `prudii.releaseSignatureHash` in `release`). `gradle.properties` trägt den Hash noch leer, die Release-APK hat darum vorerst den Pfad `/`; erst der Hash des Besitzers macht sie nutzbar.
- `release` bekommt `msal_config.json` aus `build/generated/release/res/raw`, abgeleitet von der Datei in `main` (nur `redirect_uri` ändert sich, URL-kodiert).
- R8 in `release` an. APK `schnell` etwa 10,4 MB, `release` etwa 10,4 MB (beide gemessen: 10903716 und 10924108 Bytes).
- `BuildConfig.UPDATES` nur in `release` wahr (und nur ohne `-PwithoutUpdates`). `updateHost` gibt sonst `null`, `scheduleUpdateCheck` löscht die geplante Arbeit (`UpdateWiring.kt`, Test `ManifestTest.testAppNeverAsksForUpdates`).
- `android-verify-apk.sh` prüft bei `signed` Paketname und `msauth`-Adresse gegen den SHA-1 des Zertifikats (braucht `aapt2`, im Ablauf aus den build-tools). Tests mit Attrappen: `msalHashMatches`, `msalHashMissingFails`, `msalHashEmptyFails`, `msalHashOfTestKeyFails`, `msalHostOfOtherAppFails`.
- `fingerabdruecke.md` beschreibt den Release-Schlüssel (Werte folgen nach dem Erzeugen).

**Geprüft:** `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease assembleSchnell` grün (JDK 21 unter `%LOCALAPPDATA%\Programs\Java`, `ANDROID_HOME` in `%LOCALAPPDATA%\Android\Sdk`); `bash scripts/test-android-release.sh` ohne FAIL. **Nicht geprüft:** Release-APK mit R8 auf einem Gerät, `android-release.yml` ruft die Prüfung unverändert auf (braucht `aapt2` auf dem Runner, nicht ausprobiert).

**Nächster Schritt:** Etappe 2 (Suchen, Laden, Installieren). Etappe 3 braucht erst die Freigabe des Entwurfs (Bilder im Ordner `release-mockup`).

**28.12.2026, Etappe 2 gebaut** (lokal committet, nicht gepusht; fünf Commits `feat(android): …` nach Etappe 1). Der Entwurf der Update-Ansicht ist freigegeben, das gilt auch für Etappe 3.

- `CheckResult` (`Newer`, `UpToDate`, `Unreachable`) in `UpdateChecker.kt`; nur Status 200 und lesbares Manifest zählen. `UpdateState.CheckFailed` und `UpdateUi.CheckFailed` mit Meldung `update_check_failed` (7 Sprachen) und „Jetzt suchen“ auf der Seite.
- `Manifest.kt` hat `parseManifest` (eine Prüfung für Netz und Speicher) und `toManifest`. `UpdateInfo.size`, `notesByLanguage`, `notesFor(sprache)`; `UpdateUi.Available` trägt `size` (für den Knopf „Aktualisieren · 11 MB“ in Etappe 3). `UpdateWiring.kt` wählt den Text nach der Sprache der App.
- `UpdateSettings.found(installiert)` / `setFound`; Tagesprüfung und Controller teilen es, der Controller startet mit dem Angebot. Leerer Netzfehler lässt es stehen, „aktuell“ löscht es.
- `ApkVerifier.verdict` (`OK`, `INVALID`, `OTHER_CERTIFICATE`) vergleicht SHA-256 der Zertifikate (mit Schlüsselwechsel-Verlauf) von Datei und installierter App; `InstallResult.OtherCertificate`, `UpdateFailure.CERTIFICATE`, Meldung `update_failed_certificate` (7 Sprachen).
- Installation: `UpdateController` hält die geprüfte Datei (`ready`); `settle()` (jetzt `suspend`, von `UpdateRoute` bei `ON_RESUME` statt direkt nach `startActivity`) installiert mit Erlaubnis ohne neues Laden, ohne Erlaubnis zeigt es das Angebot wieder. `observe()` (im `UpdateBridge` gestartet) folgt `ApkInstaller.later`: Abbruch im Systemdialog (`ABORTED` nach der Rückfrage → `InstallResult.Cancelled`) führt zu `Available`, `BLOCKED` zu `Blocked`.
- Tests neu: `offlineIsNotUpToDate`, `missingManifestIsUnreachable`, `brokenJsonIsUnreachable`, `oldManifestStillReads`, `notesFollowTheLanguage`, `dailyFindShowsOnThePage`, `foundIsGoneAfterTheUpdate`, `otherCertificateIsInvalid`, `permissionThenInstallsWithoutSecondDownload`, `returnWithoutPermissionOffersAgain`, `cancelInSystemDialogOffersAgain` (in `UpdateFlowTest`).

**Geprüft:** `./gradlew testDebugUnitTest lintDebug assembleDebug` grün, `bash scripts/test-android-release.sh` ohne FAIL. **Nicht geprüft:** Installation, Erlaubnis-Rückkehr und Zertifikatsvergleich auf einem echten Gerät (nur mit Attrappen); ob `ON_RESUME` beim ersten Aufbau der Seite die Rückkehr falsch deutet (dann zeigt sie das Angebot nur erneut).

**Nächster Schritt:** Etappe 3 (Seite und Hinweise). Der Zustand `Action` unterscheidet Erlaubnis und Bestätigung nur im Controller (`waitingForPermission`), die Seite sieht beide gleich.

**28.12.2026, Etappe 3 halb gebaut** (lokal, nicht gepusht; drei Commits nach Etappe 2: Modullogik, Seite, Posteingang). Alle Module einzeln grün: `:feature:update`, `:feature:settings`, `:feature:inbox` (`testDebugUnitTest`). **Noch nicht gebaut: alles in `app`, dann Gesamtprüfung und Bilder.** Gradle: `JAVA_HOME=%LOCALAPPDATA%\Programs\Java\jdk-21.0.13.1+2`, `ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk`, in `android/`.

Fertig:
- `feature/update/.../UpdateWorker.kt`: `UpdateSettings` mit `lastCheck`/`checked()`, `laterVersion`, `seenVersion`, `shownOffer(installiert)` (Angebot ohne „Später“), `offers(installiert)` als Flow (hört auf SharedPreferences). `DailyCheck.tell` liefert `Boolean`; `toldVersion` wird nur gesetzt, wenn die Benachrichtigung erschien. `announce` öffnet über `openUpdatesIntent` (Launch-Intent mit Extra `EXTRA_OPEN_UPDATES = "openUpdates"`, SINGLE_TOP/CLEAR_TOP). `UpdatedNote` + `announceUpdated(context)` (einmal „Prudii ist aktualisiert“, nie beim ersten Start). Symbol `ic_stat_update`. Tests in `UpdateWorkerTest`: `mutedVersionIsToldLater`, `noteOpensUpdates`, `updatedNoteOnce`, `laterHidesOnlyThisVersion`, `checkRemembersWhenItGotAnAnswer`.
- `UpdateController`: Parameter `checked`, `UpdateState.Downloading(done,total,versionName)`.
- Seite (`UpdatePage.kt`): nach Entwurf, mit `lastCheck`, `onCancel`; Hilfsfunktion `noteLines`; Strings in 7 Sprachen; `UpdateUi.Downloading` trägt `versionName`; `UpdateHost` hat neu `lastCheck: StateFlow<Long?>` und `cancel()` (Standardwerte). Zeile „Updates“ in der Übersicht in Akzentfarbe (`SettingsHome`, Parameter `updateAvailable`). `update_available` ohne Schlusspunkt. **Abweichung vom Entwurf:** „Prudii schließt sich kurz“ sagt „Android installiert das Update. Öffne Prudii danach wieder.“, weil Android die App nach dem Update nicht selbst neu startet.
- Posteingang: `UpdateOffer(versionName, summary)`, `HostState.update`, `Banner.Update` (nach Offline), `InboxHost.laterUpdate()`/`openUpdates()`, Banner in `primaryContainer` mit „Später“/„Ansehen“. Tests `updateBannerComesLast`, `laterHidesOnlyThisVersion` (Posteingang), `bannerOpensUpdates`.

**Offen (Reihenfolge):**
1. `app/src/updates/.../UpdateWiring.kt` (und Gegenstück `app/src/noupdates/...`): in `UpdateBridge` `lastCheck` (MutableStateFlow aus `settings.lastCheck`, nach `check()`/`settle()` neu lesen), `cancel()` (Job von `update()` merken und abbrechen), `ui()` mit `versionName` für `Downloading`. Neu je Variante: `updateOffers(context): Flow<UpdateOffer?>` (Updates: `UpdateSettings(context).offers { currentVersionCode }` – `currentVersionCode` ist `internal` im Modul, ggf. öffentlich machen – gemappt auf `UpdateOffer(versionName, erste Zeile von notesFor(Sprache))`; noupdates: `flowOf(null)`), `laterUpdate(context)` (setzt `laterVersion` auf `versionCode` des Angebots), `announceUpdated` aufrufen (nur Updates, noupdates leer).
2. `InboxBridge.kt`: `states` um den Fluss `updateOffers` erweitern (`combine` mit fünf Flüssen; `hostState(..., update = …)`), `laterUpdate()`, `openUpdates()` über `AccountTargets.openUpdates()`; `MainViewModel.kt`: `openUpdates() = openSettings(SettingsPages.UPDATES)`; `MainActivity.kt`: `EXTRA_OPEN_UPDATES = "openUpdates"` in `route()` lesen, entfernen, `screens.openUpdates()` (wie `showOutboxIfAsked`); `PrudiiApp`/Start: `announceUpdated(this)` neben `scheduleUpdateCheck`. Prüfen, dass `InboxBridgeTest` (Attrappe von `AccountTargets` in `InboxBridgeTest.kt:58`) und `MainActivityTest`/`MailNavigationTest` weiter laufen, je einen Test für `openUpdates` ergänzen.
3. Prüfbefehl `./gradlew testDebugUnitTest lintDebug assembleDebug` in `android/` (lint meldet evtl. ungenutzte Strings: `update_version` wird noch von `updateSummary` genutzt, `update_downloading` ist entfernt) und `bash scripts/test-android-release.sh`.
4. Bilder bei 400, 700, 1280 dp, hell und dunkel, Schrift 1,0 und 2,0 ansehen (nicht committen), mit den Bildern in `release-mockup` vergleichen.
5. Commit je Punkt, Stand in diesem Abschnitt abhaken, `worker_done`.


**28.12.2026, Etappe 3 gebaut, dann gestoppt** (lokal committet, nicht gepusht). Der Besitzer will die App nur noch über den Play Store verteilen, kein Selbst-Update und keine APK auf GitHub: Etappe 4 und 5 sowie alles zum Selbst-Update sind damit hinfällig; über Weiterverwendung der Seite „Updates“ und der Hinweise entscheidet der Besitzer.

- Fertig, `app`: `UpdateWiring.kt` (beide Varianten) mit `updateOffers`, `laterUpdate`, `noteUpdated`; `UpdateBridge` mit `lastCheck`, `cancel()` und `versionName` im Ladezustand. `InboxBridge` nimmt den Fluss der Angebote und „Später“ an, `AccountTargets.openUpdates()` (`MainViewModel`), `MainActivity` liest `EXTRA_OPEN_UPDATES`, `PrudiiApp` ruft `noteUpdated`. `currentVersionCode` ist öffentlich. Tests: `theOfferReachesTheInboxAndLaterIsPassedOn`, `theUpdateNoteOpensTheUpdatesPage`, `openUpdatesLeadsToThePageUpdates`.
**Berichtigung (28.12.2026):** Der Stopp-Vermerk oben gilt nicht mehr. Der Besitzer verteilt nur über GitHub, kein Play Store. Etappe 4 und 5 und das Selbst-Update bleiben im Plan.

- Geprüft: `./gradlew testDebugUnitTest lintDebug assembleDebug` grün. **Nicht gelaufen:** `bash scripts/test-android-release.sh` nach dem Stopp, die Bilder (Punkt 4).

**28.12.2026, Etappe 4 gebaut** (lokal committet, nicht gepusht). Gilt der Berichtigung oben: Verteilung nur über GitHub.

- `android-release.yml`: Job `build` in der Umgebung `android-release`. Texte aus `android/release-notes/<version>/{en,de}.txt` (Beispiel `0.9.0`); fehlt `en.txt`, bricht ein Release ab, der Probelauf nimmt „Prudii Mail <version>“. Manifest mit `size`, `notes` (en, höchstens 2000 Zeichen) und `notesByLanguage`. Alle drei `gh release create/edit` mit `--prerelease --latest=false`. `android-stable` bekommt zuerst `prudii-mail-android.apk` und `.sha256`, zuletzt `android-latest.json`; danach prüft `scripts/android-verify-published.sh` die öffentlichen Adressen (versionCode, SHA-256 der festen APK und der Datei aus `url`). `mapping.txt` als Artefakt `android-mapping` (90 Tage). Der Job `build` gibt `code` aus.
- `android-latest-check.sh` prüft zusätzlich `releases/latest/download/latest.json` (lesbar, mit `version`); löscht dafür nichts. `count-downloads.mjs` zählt `prudii-mail-android.apk` und `prudii-mail-X.Y.Z.apk`.
- Desktop gegen Android: `android-release.yml` startet nur bei `android-v*`, `release.yml` nur bei `v*`; das Glob `v*` trifft `android-v…` nicht (Tests `androidStartsOnlyOnAndroidTags`, `desktopStartsOnlyOnDesktopTags`, `androidTagIsNotDesktopTag`). Jeder `gh release create/edit` im Android-Ablauf trägt `--prerelease --latest=false` (`everyAndroidReleaseIsPrerelease`), also kann er nie „Latest“ werden. `release.yml` und `src-tauri/` sind gegenüber `origin/main` unverändert (`releaseYmlUntouched`).
- Neue Tests in `scripts/test-android-release.sh`: `everyAndroidReleaseIsPrerelease`, `manifestIsUploadedLast`, `publicAddressesAreChecked`, `buildRunsInEnvironment`, `manifestHasNotesAndSize`, `mappingIsKept`, `releaseNeedsEnglishNotes`, `releaseYmlUntouched`, `latestJsonMissingFails`, `latestJsonWithoutVersionFails`, `latestJsonEmptyVersionFails`, `latestJsonProblemDeletesNothing`, `published…` (fünf).

**Geprüft:** `bash scripts/test-android-release.sh` ohne FAIL (auch der offene Punkt aus Etappe 3). Auf diesem Rechner fehlt `jq`; die Läufe nutzten eine Attrappe für die zwei einfachen `jq`-Formen der Skripte. **Nicht geprüft:** der `jq`-Ausdruck für das Manifest im Ablauf (steht nur in der CI), `actionlint` und ein YAML-Parser (beide hier nicht installiert), ein echter Lauf.

**Offen aus Etappe 3:** Punkt 4, die Bilder bei 400, 700, 1280 dp, hell und dunkel, Schrift 1,0 und 2,0. **Nächster Schritt:** Etappe 5 (braucht die Punkte 1 bis 5 des Besitzers).

**28.12.2026, Etappe 5 nur als Anleitung geschrieben** (lokal committet, nicht gepusht). `docs/android/anleitung-release.md`: Schlüssel erzeugen (nur `CN=Prudii`, zweifach sichern), Fingerabdrücke, GitHub-Umgebung `android-release` mit vier Secrets, Variable `ANDROID_CERT_SHA256` und „Immutable releases“ aus, Google- und Microsoft-Eintrag für `com.prudii.mail`, Probelauf (`dry_run`), `android-v0.9.0`, `android-v0.9.1`, `android-v1.0.0`, fester Link. Nichts davon wurde ausgeführt: kein Schlüssel, keine Secrets, kein Tag, kein Lauf.

Aus Etappe 5 **noch offen** (braucht die Werte des Besitzers): `prudii.releaseSignatureHash` und `fingerabdruecke.md` füllen, `installieren.md` (fester Link, Umzug von der Testapp, Erlaubnisse), Verweis in `plan.md` 4.6 und Teil C auf `anleitung-release.md`, Durchsicht, Push, PR, dann Probelauf und Releases auf Auftrag. Für `0.9.1` und `1.0.0` müssen vor dem Tag `android/release-notes/<version>/en.txt` (und `de.txt`) liegen. Nicht geprüft: die Anleitung gegen eine echte GitHub-Oberfläche (Menünamen aus dem Gedächtnis), Base64-Befehl und `keytool`-Aufruf nicht ausgeführt.
