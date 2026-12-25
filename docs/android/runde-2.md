# Android Runde 2: Bauplan nach dem ersten Test auf dem Handy

> **Für Worker:** Lies nur deinen Etappen-Abschnitt, „Regeln“ und „Stand“. Pflicht-Skill: `superpowers:subagent-driven-development` (je Aufgabe ein frischer Teil-Agent, meist Sonnet). Schritte mit `- [ ]` abhaken. Test zuerst, ein Commit je Aufgabe.

**Ziel:** Die App wirkt hochwertig und bewegt sich flüssig, kann HTML-Signaturen, zeigt den gemeinsamen Posteingang immer an erster Stelle und hat die Einstellungen der Desktop-App, die auf dem Handy Sinn ergeben.

**Architektur:** Die vorhandene Aufteilung bleibt: `feature/*` zeichnet, `app/*Bridge` verbindet, `core/*` rechnet und speichert. Neu sind ein Bewegungs-Satz in `core/ui`, ein Dateispeicher für Signaturen in `core/data` und weitere Werte in `AppSettings`.

**Stack:** Kotlin, Compose (BOM 2026.09.00, Material 3, adaptive 1.3.0), Room 2.8.5, jsoup 1.24.1, Robolectric. Keine neue Bibliothek nötig.

**Grundlage:** Rückmeldung des Besitzers in vier Punkten (die Etappen tragen dieselben Nummern), `docs/android/plan.md` 4.3 und 4.5, dieselben Funktionen der Desktop-App.

## Regeln

- Alles aus `plan.md` 4.3 gilt. Das Repo ist öffentlich: keine echten Namen, Adressen oder Mail-Inhalte in Code, Tests, Bildern oder Commits. Signaturen, Betreffs und Texte nie loggen.
- Neue Texte in en (Standard), de, es, fr, pt, ru, zh.
- Neue Bildschirme bei 400, 700 und 1280 dp prüfen, hell und dunkel.
- Alle vier Kontoarten beachten: IMAP, Gmail, Outlook, POP3.
- Prüfbefehl je Aufgabe: `./gradlew :<modul>:testDebugUnitTest --tests '*<Klasse>'` in `android/`. Am Ende jeder Etappe: `./gradlew testDebugUnitTest lintDebug assembleDebug`.
- Dass Mails nicht angezeigt werden, behebt ein anderer Worker. Vor dem Bauen `origin/main` holen und mit dessen Änderungen beginnen.

## Etappen

| Etappe | Inhalt | Freigabe nötig? | Branch und PR | Modell |
|---|---|---|---|---|
| 1A | Stil: Schrift, Formen, Knopf, Bewegungs-Satz | **ja, Vorschau** | `sLuCHaa/android-runde2-stil`, ein PR | Opus, `OPUS-GRUND: Stil` |
| 1B | die neun Bewegungen | **ja, Vorschau** | wie 1A | Opus, `OPUS-GRUND: Animation` |
| 2 | HTML-Signatur | nein | `sLuCHaa/android-runde2`, ein PR für 2 bis 4 | Sonnet medium |
| 3 | gemeinsamer Posteingang | nein | wie 2 | Sonnet medium |
| 4A | Einstellungen: Posteingang und Liste | nein | wie 2 | Sonnet medium |
| 4B | Einstellungen: Aussehen, Lesen, Schreiben | nein | wie 2 | Sonnet medium |

Reihenfolge 2 → 3 → 4A → 4B. 4A braucht die Schublade aus 3, 4B das HTML-Senden aus 2. Etappe 1 startet nach der Freigabe, am besten nach dem Merge von 2 bis 4, weil sie dieselben Bildschirme anfasst. Gepusht wird je Branch einmal am Ende.

## Review Focus

| Was schiefgehen kann | Erwartet | Test in |
|---|---|---|
| Outlook speichert Signaturen als `.htm` in windows-1252 mit Bildern in einem Nachbarordner | Umlaute stimmen; die App sagt, wie viele Bilder fehlen | 2.1 |
| Absenderkonto wechselt, nachdem die HTML-Signatur für diese Mail entfernt wurde | sie bleibt weg | 2.3 |
| Markierte ausgeblendet, dann wird eine offene Mail markiert | die Mail bleibt offen, „nächste“ und „vorige“ gehen weiter | 4A.1 |
| Gmail zeigt eine Mail in mehreren Ordnern | im gemeinsamen Posteingang steht sie einmal und zählt einmal | 3.2 |
| System-Animationen aus, oder die App dreht sich während einer Bewegung | kein halb offener Bildschirm, höchstens 120 ms Blende | 1B.1 |

---

## Etappe 1: Stil und Bewegung

Vorschau für den Besitzer: `runde2-bewegung.html` (liegt außerhalb des Repos). Sie benutzt genau die Werte aus der Tabelle unten. **Vom Besitzer freigegeben am 24.12.2026, ohne Änderungen.**

### Warum es heute nicht hochwertig wirkt

- Systemschrift statt der Desktop-Schriften, keine eigenen `shapes` im Theme (`core/ui/.../PrudiiTheme.kt`).
- „Verfassen“ ist ein kleiner runder Knopf ohne Text in `primaryContainer` (`feature/inbox/.../MailLayout.kt:~165`).
- Harte Schnitte überall: Bildschirme wechseln per if/else in `MainActivity.Screens()` (~:300-390), dazu Auswahlleiste, Filter, Ordner, Hinweise und gewischte Zeilen. Bewegt werden nur `SyncEdge` (`InboxTopBar.kt:125`) und `SwipeRow.kt:72`.
- Die Zurück-Geste zeigt keine Vorschau: `enableOnBackInvokedCallback` fehlt im Manifest.

### 1A: Stil

**1A.1 Bewegungs-Satz und Formen.** Neu: `core/ui/.../Motion.kt`, ändern: `PrudiiTheme.kt`.

```kotlin
object PrudiiMotion {
    fun <T> room() = spring<T>(dampingRatio = 0.9f, stiffness = 380f)   // große Flächen
    fun <T> fast() = spring<T>(dampingRatio = 0.9f, stiffness = 700f)   // zurück, kleine Teile
    fun <T> bounce() = spring<T>(dampingRatio = 0.6f, stiffness = 600f) // Bestätigung
    val Standard = CubicBezierEasing(.4f, 0f, .2f, 1f)
    val Decelerate = CubicBezierEasing(.05f, .7f, .1f, 1f)
    val Accelerate = CubicBezierEasing(.3f, 0f, .8f, .15f)
    val Out = CubicBezierEasing(.215f, .61f, .355f, 1f)
}
val LocalReducedMotion: ProvidableCompositionLocal<Boolean> // true, wenn ANIMATOR_DURATION_SCALE == 0
```

Formen: small 12, medium 16, large 20, extraLarge 28 dp.
- [x] Test `MotionTest.reduced_motion_follows_system_scale`: Skala 0 → `true`, 1 → `false`.
- [x] Bauen, Test grün, Commit.

**1A.2 Schrift.** Amulya (Überschriften, 700) und Synonym (Text, 400/500/600) aus `src/assets/fonts/` als TTF nach `core/ui/src/main/res/font/`. Kyrillisch und Chinesisch fallen auf die Systemschrift zurück.
- [x] **Zuerst die Lizenz prüfen.** Ergebnis: Sie erlaubt es nicht, die Systemschrift bleibt. Im Repo liegt keine. Erlaubt sie das Einbetten oder Umwandeln nicht: Systemschrift behalten, im „Stand“ vermerken, dem Besitzer melden.
- Entfällt: Test `FontTest.headline_uses_amulya_body_uses_synonym`; Bilder mit den vorhandenen `*Shots.kt` bei Schriftgröße 1,0 und 2,0 in de, ru und zh, nichts abgeschnitten.

**1A.3 Liste und Knopf.** „Verfassen“: 56 dp hoch, Radius 20, Verlauf in Akzentfarbe, Symbol und Text; beim Herunterscrollen nur das Symbol. Zeile mit Bild 44 dp und Kontopunkt, ungelesen mit Akzentstrich links und halbfett. Karten Radius 20 mit weichem Schatten, dunkel mit Linie statt Schatten.
- [x] Test `ComposeButtonTest.label_shows_at_top_and_hides_on_scroll`; TalkBack liest immer „Verfassen“.

### 1B: Bewegungen

Feder = Steifigkeit/Dämpfung. Kurven stehen in 1A.1.

| Nr. | Bewegung | Dauer und Kurve | Umsetzung in Compose |
|---|---|---|---|
| 1 | Liste erscheint: Zeilen 8 dp hoch und einblenden, nur beim Start, höchstens 9 Zeilen | 220 ms `Out`, je Zeile +25 ms | `Animatable` je Zeile in `graphicsLayer`; Merker im ViewModel, damit es nur einmal läuft |
| 2 | Mail öffnen: Zeile wächst zur Mail, Bild und Absender wandern, Rest blendet ab 30 % ein, Liste dahinter 97 % groß und 12 % dunkler | Feder 380/0,9; zurück 700/0,9, Inhalt aus in 110 ms | `SharedTransitionLayout`, `sharedBounds` für die Zeile, `sharedElement` für Bild und Absender. Die WebView erst nach der Bewegung einblenden |
| 3 | Zurück-Geste: folgt dem Finger, bis 90 % Größe und 22 dp seitlich | Loslassen: Feder 700/0,9 | `enableOnBackInvokedCallback="true"`, `PredictiveBackHandler` treibt `SeekableTransitionState` |
| 4 | Wischen: 1:1; ab Schwelle springt das Symbol auf 1,15 und das Handy tippt kurz | Abbruch Feder 600/0,6; hinaus 180 ms `Accelerate`; Lücke zu 700/0,9, Rückgängig auf 380/0,9 | `SwipeRow.kt`, `HapticFeedbackType.GestureThresholdActivate`, `Modifier.animateItem` |
| 5 | Verfassen: Knopf wächst zum Blatt, Inhalt steigt 18 dp; Senden fliegt 110 dp nach oben | Feder 380/0,9, zurück 700/0,9; senden 250 ms `Accelerate` | `sharedBounds` vom Knopf, `AnimatedVisibility` für den Inhalt |
| 6 | Schublade: Einträge gleiten 14 dp nach, Liste rückt 28 dp mit | Feder 700/0,9, zu 200 ms `Accelerate`; Einträge 220 ms, +16 ms | `ModalNavigationDrawer`, Versatz aus `DrawerState.currentOffset` |
| 7 | Ordner oder Filter wechseln: überblenden, Markierung wandert | aus 90 ms linear, ein 210 ms `Decelerate` ab 98 %; Markierung 290 ms | `AnimatedContent` mit Schlüssel aus Bereich und Filter, nicht aus den Mails |
| 8 | Einstellungen: Seite schiebt 30 dp seitlich; Schalter; Hell/Dunkel | 300 ms `Standard`; 180 ms; 240 ms | `AnimatedContent` (`slideIntoContainer` und `fade`), `animateColorAsState` im Theme |
| 9 | Auswahl: Bild wird zum Haken, Leiste kommt; Stern hüpft | Haken und Stern Feder 600/0,6; Leiste 200 ms `Decelerate` | `AnimatedContent` für die Leiste, `animateFloatAsState` für Haken und Stern |

Bei `LocalReducedMotion` nur Blenden bis 120 ms, keine Wege und keine Größen.

- [ ] **1B.1 Bildschirmwechsel** (2, 3, 5, 8): `MainActivity.Screens()` auf einen `AnimatedContent` in `SharedTransitionLayout` über `MailNavigation.stack` umstellen; `rememberSaveableStateHolder` behalten. Zuerst mit einem kleinen Versuch klären, ob `AnimatedPane` in `ListDetailPaneScaffold` einen `AnimatedVisibilityScope` für `sharedBounds` liefert. Wenn nicht: auf dem Handy eigener `AnimatedContent`, das Scaffold nur ab 700 dp.
  Tests `ScreenMotionTest`: `back_gesture_cancel_keeps_mail_open`, `rotation_during_open_ends_on_mail`, `reduced_motion_has_no_bounds_change`, `list_keeps_scroll_position_after_back`.
- [ ] **1B.2 Liste** (1, 4, 7, 9). Tests: `SwipeTest.haptic_fires_once_per_crossing`, `InboxScreenTest.entry_animation_runs_once`, `InboxScreenTest.new_mail_does_not_fade_whole_list`.
- [ ] **1B.3 Schublade** (6) und Leiste ab 700 dp: `FolderDrawerTest.entries_are_clickable_while_moving`.
- [ ] **1B.4 Gerätetest:** Release-Bau, 60 Sekunden durch alle neun Bewegungen, `adb shell dumpsys gfxinfo com.prudii.mail`: höchstens 5 % verspätete Bilder. Dann Prüfbefehl, Push, PR.

---

## Etappe 2: HTML-Signatur

**Geklärt**
- Heute reiner Text: `SenderSettings.signature` in SharedPreferences (`app/.../AppSettings.kt:16`), Seite `feature/accounts/.../SignaturePage.kt:39`. Einfügen in `ReplyFactory.kt:29,80`, `ComposeBridge.kt:194`, `ComposeViewModel.kt:174,265-268,313`, `BoxScreens.kt:95`.
- HTML entsteht nur mit HTML-Zitat (`OutboxBridge.kt:~56`, `composed()`). `ComposedFile.contentId` für Bilder im Text gibt es schon (`MimeBuilder.kt:26`), auch Outlook behält sie (`GraphClient.kt:522`).
- Die Übernahme vom PC macht aus HTML Text (`account/AccountMapper.kt:127-140`).
- `DraftStore.sweep()` (`DraftStore.kt:248`) löscht nach einer Stunde Dateien, die es nicht kennt.

**Entscheidungen**
- Eine Signatur je Konto, als Text oder HTML, dazu „Von anderem Konto übernehmen“. Keine Bibliothek wie am PC.
- Textsignaturen bleiben im Textfeld wie heute. Eine HTML-Signatur steht als fertiger Block unter dem Text, mit X zum Weglassen für diese Mail.
- HTML liegt als Datei, nicht in den Prefs. Der Entwurf bekommt eine eigene Kopie, keine Room-Migration.

**2.1 Import und Bereinigung.** Neu: `core/rules/.../SignatureHtml.kt`, Test `SignatureHtmlTest`.

```kotlin
data class SignatureImport(val html: String, val text: String, val missingImages: Int)
sealed interface SignatureResult {
    data class Ok(val import: SignatureImport) : SignatureResult
    data object Empty : SignatureResult
    data object TooLarge : SignatureResult
}
fun importSignature(bytes: ByteArray): SignatureResult   // höchstens 1 MB lesen, Ergebnis höchstens 500 KB
```

Zeichensatz: BOM, dann `<meta charset>`, dann gültiges UTF-8, sonst windows-1252. Regeln aus `<style>` vor dem Bereinigen per jsoup-Selektor in `style`-Attribute schreiben (vorhandene Attribute gewinnen), danach `HtmlSanitizer.clean(html, allowRemoteImages = true)`. Bilder mit relativem Pfad oder `file:` entfernen und zählen; `https:` und `data:image` bleiben.
- [ ] Tests: `outlook_windows1252_keeps_umlauts`, `relative_images_are_counted_and_removed`, `style_block_becomes_inline`, `script_and_event_handlers_are_removed`, `plain_text_file_becomes_paragraphs`, `empty_file_is_Empty`, `over_limit_is_TooLarge`.

**2.2 Speicher und Seite.** Neu: `core/data/.../SignatureStore.kt`; ändern: `SignaturePage.kt`, `AccountsViewModel.kt:195,226`, `AccountsBridge.kt:104`, `AppSettings.forget`, `AccountMapper.kt`.

```kotlin
class SignatureStore(root: File) {            // filesDir/signatures/<accountId>.html
    fun html(accountId: String): String?
    fun set(accountId: String, html: String?) // null löscht; Schreiben über Temp-Datei und Umbenennen
}
```

Seite: Vorschau auf weißem Grund (WebView ohne JavaScript, Netz aus), „HTML-Datei laden“ (`OpenDocument` mit `text/html`, `application/xhtml+xml`, `text/plain`), „HTML einfügen“, „Von anderem Konto übernehmen“, „Entfernen“. Fehlen Bilder: „2 Bilder fehlen, weil sie neben der Datei lagen. Am PC die Signatur mit eingebetteten Bildern speichern.“
- [ ] Tests: `SignatureStoreTest.account_id_cannot_leave_folder`, `SignatureStoreTest.forget_removes_file`, `SignaturePageTest.import_shows_preview_and_missing_images`, `SignaturePageTest.remove_brings_back_text_field`, `AccountMapperTest.html_signature_is_kept`.

**2.3 Verfassen.** Kopie in `draftsRoot/<draftId>/signature.html`; `sweep()` nimmt genau diesen Namen aus. Beim Kontowechsel neu schreiben, außer sie wurde für diese Mail entfernt (leere Datei als Merker). Die Schalter für neue Mails und Antworten gelten auch für HTML.
- [ ] Tests: `DraftStoreTest.sweep_keeps_signature`, `ComposeViewModelTest.removed_signature_stays_removed_after_account_change`, `ComposeViewModelTest.account_change_swaps_html_signature`, `ComposeViewModelTest.only_html_signature_is_empty_draft`, `ComposeScreenTest.signature_block_can_be_removed`.

**2.4 Senden.** In `OutboxMails.composed()`: HTML = Text, Signatur, Zitat, auch ohne HTML-Zitat. Der Textteil bekommt die Textfassung der Signatur. `data:`-Bilder werden Dateien im Entwurfsordner mit `contentId` = erste 16 Hex-Zeichen von SHA-256 + `@prudii`; gleiche Bilder nur einmal.
- [x] Tests: `OutboxBridgeTest.html_signature_without_quote_sends_html_and_text`, `OutboxBridgeTest.signature_stands_above_quote`, `OutboxBridgeTest.data_image_becomes_cid_part_once`, `OutboxBridgeTest.text_only_mail_stays_text_only`.
- [ ] Prüfbefehl für alles, „Stand“ schreiben, Commit. Kein Push.

---

## Etappe 3: Gemeinsamer Posteingang

**Geklärt:** Es gibt ihn schon, er ist sogar die Startansicht (`MailScope.AllOf(INBOX)`, `MailDao.roleList`). Man findet ihn nur nicht:
- Ist ein Konto gewählt, verschwindet er aus der Schublade (`FolderMenu.kt`, `folderMenu()`: `merged` nur bei `account == null`).
- Ein Konto antippen ändert nur das Menü, nicht die Liste (`InboxViewModel.choose()`).
- Oben steht nur „Posteingang“ (`InboxTopBar.kt:67`).
- Dass Mails gar nicht angezeigt wurden, hat ihn zusätzlich verdeckt.

**3.1 Schublade und Kopfzeile.** Ändern: `FolderMenu.kt`, `FolderDrawer.kt`, `FolderRail.kt`, `InboxTopBar.kt`, `InboxViewModel.kt`. Ab zwei Konten stehen oben immer „Alle Posteingänge“ (Summe der Ungelesenen) und „Markiert“, darunter die Konten mit ihrer Zahl, darunter die Ordner des gewählten Kontos oder aller Konten. Ein Konto antippen öffnet seinen Posteingang. Titel „Alle Posteingänge“, Unterzeile „3 Konten, vor 2 Minuten“ (ältester Abruf). Mit einem Konto bleibt alles wie heute.

`FolderMenu` bekommt `val top: List<MenuFolder>` (leer bei einem Konto); `choose(accountId)` öffnet `MailScope.Folder(inboxId)`, `choose(null)` öffnet `AllOf(INBOX)`.
- [ ] Tests: `FolderMenuTest.top_stays_when_account_is_chosen`, `FolderMenuTest.top_unread_is_sum`, `FolderMenuTest.single_account_has_no_top`, `InboxViewModelTest.choose_opens_inbox_of_account`, `InboxViewModelTest.choose_account_without_inbox_keeps_list`, `InboxScreenTest.title_is_all_inboxes`, `FolderDrawerTest.starred_and_all_inboxes_first`.

**3.2 Blättern und Tempo.** `olderThan` und `newerThan` gehen nur durch den Ordner der Mail (`MailDao.kt:112-128`). Neu:

```kotlin
suspend fun neighbour(id: Long, older: Boolean, scope: MailScope, filter: MailFilter): Long?
```

Gleiche Bedingungen und Reihenfolge wie die sichtbare Liste. Index auf `mails(receivedAt, id)` mit der nächsten freien Schema-Version (heute 5; vorher prüfen, ob der andere Worker sie erhöht hat).
- [ ] Tests: `MailRepositoryTest.neighbour_crosses_accounts_in_all_inboxes`, `MailRepositoryTest.neighbour_respects_filter`, `MailRepositoryTest.gmail_copy_counts_once_in_all_inboxes`, `MigrationTest` für die neue Version, Abfrageplan der `roleList` nutzt den Index.
- [ ] Antworten aus dem gemeinsamen Posteingang nimmt das Konto der Mail (so ist es heute, `ReplyFactory.kt:80`): `ReplyFactoryTest.reply_uses_account_of_mail` sichern.
- [ ] Prüfbefehl, „Stand“, Commit. Kein Push.

---

## Etappe 4: Einstellungen

### Alle Desktop-Einstellungen

Quelle: `src-tauri/src/commands/settings.rs`, `src/components/settings/SettingsPanel.tsx`, Kontotabelle, `localStorage`.

**Übernehmen**

| Desktop | Auf Android | Ab Werk | Etappe |
|---|---|---|---|
| Markierte im Posteingang ausblenden (`hide_starred_in_inbox`) | Schalter | aus | 4A |
| Zähler: alle Ordner, Aufräumen (Spam, Papierkorb), Markiert | drei Schalter | aus, an, aus | 4A |
| Sortierung (`mail_sort`) | Datum, Absender, Betreff, auf- und absteigend | Datum, neueste zuerst | 4A |
| Kontofarbe | 10 Farben je Konto | automatisch | 4A |
| Dichte (`density`) | 74, 82, 94 dp je Zeile | mittel | 4B |
| Akzentfarbe (`accent_color`) | 10 Farben neben „Farben vom Handy“ | Terrakotta | 4B |
| Uhrzeit 12/24 Stunden | System, 12, 24 | System | 4B |
| Sprache | App-Sprache über Android (`localeConfig`) | System | 4B |
| Systemschrift | Schalter, erst wenn 1A.2 eigene Schriften bringt | aus | 1A |
| Textgröße der Mail | 100, 115, 130, 150 % | 100 % | 4B |
| Senden zurückholen (`undo_send_delay`) | 0, 3, 5, 10, 15, 30 s | 5 s | 4B |
| Schrift und Größe beim Schreiben | 7 Schriften, 10 bis 16 pt | wie Desktop, 11 pt | 4B |
| Mitteilungen insgesamt aus | ein Schalter über allen Konten | an | 4B |
| Signatur je Konto | Etappe 2 | | 2 |

**Gibt es schon:** Hell/Dunkel, Tracking aus Links entfernen, Anzeigename, Abrufabstand, Bilder laden je Konto, Passwort und Server, POP3-Löschregel, Signatur-Schalter, Updates.

**Sinnlos auf Android**

| Desktop | Grund |
|---|---|
| Durchsichtige Seitenleiste | Fenster-Effekt von Windows und macOS |
| Mit dem System starten | Android holt Mails selbst im Hintergrund |
| Symbol im Infobereich | gibt es nicht, dafür Mitteilungen |
| Verfassen angedockt | braucht mehrere Fenster |
| Mitteilungston | gehört dem System-Kanal; die Seite verlinkt dorthin |
| KI ein, Ollama-Adresse, Modell | läuft auf dem PC |
| Abruf jede Minute | leert den Akku; „Sofort“ meldet neue Mails |
| Fensterbreiten, Spalten, Befehlspalette | keine frei teilbaren Fenster |
| Backup-Export | Android übernimmt nur vom PC |

**Vorschlag für später** (eigene Planung, nicht in Runde 2)

| Desktop | Hinweis |
|---|---|
| Chat-Ansicht (`thread_view`) | neue Leseansicht |
| Abwesenheitsnotiz | IMAP mit Sieve; Gmail und Outlook brauchen eigene Rechte |
| Kategorien und ausgeblendete Kategorien | Sortierung fehlt auf Android ganz |
| Regeln, Vorlagen | Vorlagen zuerst, kleiner Aufwand |
| Erinnerung „Anhang vergessen“, Wiedervorlage, hohe Priorität | Anhang-Erinnerung ist klein |
| Kalender- und Aufgaben-Einstellungen | erst mit Kalender und Aufgaben |
| Einstellungen aus dem PC-Backup übernehmen | `app_settings.json` liegt schon im Backup |
| Lizenz | wenn es sie auf Android gibt |

### 4A: Posteingang und Liste

**4A.1 Markierte ausblenden.** Vorbild `src-tauri/src/inbox_view.rs:5-20`: gilt im gemeinsamen Posteingang und im Posteingang je Konto, nicht beim Filter „Markiert“ und nicht in anderen Ordnern. Auf dem Server ändert sich nichts. Die Zahl der Ungelesenen zählt ausgeblendete nicht mit.

Parameter `hideStarred: Int` in `folderList`, `roleList`, `neighbour` und `FolderDao.rows` (mit `STAR_M`, damit noch nicht gesendete Änderungen zählen). Wert aus `AppSettings.changes`, Liste und Zähler folgen sofort.
- [x] Tests: `MailRepositoryTest.starred_hidden_in_inbox_only`, `MailRepositoryTest.starred_filter_still_shows_them`, `MailRepositoryTest.unread_count_skips_hidden`, `MailRepositoryTest.neighbour_works_when_open_mail_is_hidden`, `InboxViewModelTest.starring_open_mail_keeps_it_open`.

**4A.2 Zähler und Sortierung.** `folderMenu(…, counts: Counts)` mit `data class Counts(val allFolders: Boolean, val cleanup: Boolean, val starred: Boolean)`; Markiert steht heute fest auf 0 (`FolderMenu.kt`, `merged`). `enum class MailSort { DATE_DESC, DATE_ASC, SENDER_ASC, SENDER_DESC, SUBJECT_ASC, SUBJECT_DESC }`; Betreff ohne „Re:“, „Fwd:“, „AW:“, „WG:“. Tagesüberschriften nur bei Datum. `neighbour` folgt der Sortierung.
- [x] Tests: `FolderMenuTest.counts_follow_switches`, `MailRepositoryTest.sort_by_subject_ignores_prefix`, `MailRepositoryTest.neighbour_follows_sort`, `DateGroupsTest.no_headers_when_sorted_by_sender`.

**4A.3 Seiten.** `SettingsPages` neu ordnen: Posteingang (mit Wischen), Signaturen (Kontoliste → Seite aus 2.2), Aussehen, Lesen, Schreiben, Mitteilungen und Abruf, Speicher und Übernahme, Updates. Alte Schlüssel bleiben gültig, damit ein gespeicherter Bildschirmstapel nicht abstürzt. „Einstellungen“ direkt unten in Schublade und Leiste statt nur über die Kontoliste. Farbwähler auf der Kontoseite.
- [x] Tests: `SettingsPagesTest.every_page_opens_and_goes_back`, `SettingsPagesTest.old_key_opens_new_page`, `FolderDrawerTest.settings_entry_opens_settings`, `SettingsBridgeTest.account_color_is_saved_and_kept_after_sync`.
- [x] Prüfbefehl, „Stand“, Commit. Kein Push.

### 4B: Aussehen, Lesen, Schreiben

**4B.1 Aussehen und Lesen.** `Preferences` (`SettingsHost.kt:45`) erweitern um `density`, `accent`, `clock`, `mailTextSize`; gespeichert in `AppSettings`, unbekannte Werte fallen auf den Standard. Akzentwerte aus `src/lib/accents.ts`; daraus helle und dunkle Farben mit mindestens 4,5:1 Kontrast für Text auf Akzent. Textgröße über `WebSettings.textZoom`, malgenommen mit der Schriftgröße des Systems.
- [x] Tests: `AccentTest.all_accents_have_contrast_light_and_dark`, `AppSettingsTest.unknown_values_use_default`, `MailWebTest.text_zoom_combines_with_system`, `InboxScreenTest.row_grows_with_large_font_in_compact`.

**4B.2 Schreiben und Mitteilungen.** Wartezeit statt `UNDO_MILLIS` an `OutboxBridge.kt:116-117` und `MainActivity.kt:400`. **Nicht** für Verschieben und Löschen (`MailActions.kt:56,75`), dort bleiben 5 s. Bei 0 s kein „Rückgängig“ nach dem Senden. Schrift und Größe wie `src/lib/outgoingHtml.ts:47,59`; weicht eine vom Standard ab, geht die Mail als HTML mit Textteil hinaus. Der Schalter für alle Mitteilungen lässt die Einstellungen je Konto stehen.
- [x] Tests: `OutboxBridgeTest.undo_delay_is_used`, `OutboxBridgeTest.zero_delay_sends_at_once`, `OutboxBridgeTest.font_makes_html_with_text_part`, `SettingsBridgeTest.global_switch_keeps_account_choices`.

**4B.3 Abnahme von 2 bis 4.**
- [ ] Prüfbefehl für alles; Bilder bei 400, 700 und 1280 dp, hell und dunkel.
- [ ] Emulator: Signatur aus einer Testdatei laden und an ein Testkonto senden, Konto wählen und zurück zu „Alle Posteingänge“, Markierte ausblenden.
- [ ] Push, PR, `gh pr merge --auto --merge`, `worker_done`. Nicht auf CI warten.

---

## Offene Fragen an den Besitzer

1. Vorschau: Passt sie so, oder soll eine Bewegung ruhiger, schneller oder weg? (sperrt nur Etappe 1)
2. Dürfen Amulya und Synonym in die Android-App? Dafür brauchen wir den Lizenztext. (sperrt nur 1A.2)
3. Sollen sich einzelne Konten aus „Alle Posteingänge“ herausnehmen lassen? Vorgabe: nein, wie am PC.
4. Was aus „Vorschlag für später“ kommt zuerst? Empfehlung: Erinnerung „Anhang vergessen“ und Vorlagen.

## Stand

- **Plan fertig (24.12.2026).**
- **Ausgewertet, nicht noch einmal lesen:** Desktop-Einstellungen (`settings.rs`, `SettingsPanel.tsx`, `localStorage`), Signaturweg der Android-App und des Desktops, Posteingang und Zähler, Stil und Bewegungen beider Apps.
- **Ausgeschlossen:** Der gemeinsame Posteingang muss nicht neu gebaut werden. Eine Room-Migration für Signaturen ist nicht nötig. Auch der Desktop kann keine HTML-Datei als Signatur laden, es gibt dort also kein Vorbild.
- **Offen, vor dem Bauen prüfen:** `AnimatedVisibilityScope` in `AnimatedPane` (1B.1); freie Schema-Version (3.2); Zeilennummern mit `~` sind ungefähr.
- **Vorschau geprüft** in Chrome am Rechner und bei 390 px Breite: alle neun Bewegungen laufen durch, keine Fehler. Auf einem echten Handy nicht getestet.
- **Etappe 2 gebaut (24.12.2026)**, lokal auf `sLuCHaa/android-runde2`, nicht gepusht: Commits `2bdb5e16` bis `e119339c` (Import, Speichern, Verfassen, Senden). `testDebugUnitTest lintDebug assembleDebug` grün.
- **Nicht auf dem Gerät geprüft:** WebView-Vorschau und Signaturblock bei 400, 700 und 1280 dp, hell und dunkel.
- **Randfunde:** Remote-Bilder erscheinen in der Verfassen-Vorschau nicht. Alte Entwürfe ohne `signature.html` bekommen die Kontosignatur beim Öffnen.
- **Etappe 3 gebaut (24.12.2026)**, lokal, nicht gepusht: `41c42f76` (Schublade, Kopfzeile), `950f0eab` (neighbour, Index, Schema 6), dazu ein Commit für `step()` mit Bereich und Filter. `origin/main` (Mailanzeige) vorher eingemergt. `testDebugUnitTest lintDebug assembleDebug` grün.
- **Randfunde 3:** Konten in der Schublade zeigen keine Ungelesenen-Zahl, nur unten bei „Alle“. `MailScope.Starred` hat noch kein eigenes neighbour (Ordner der Mail springt ein). 400/700/1280 dp nicht auf dem Gerät geprüft.
- **Etappe 4A gebaut (24.12.2026)**, lokal, nicht gepusht: `911503da` (Markierte ausblenden), `6728ed8a` (Zähler, Sortierung), dazu ein Commit `feat(android): settings pages, inbox page, account colour` (Seiten, Posteingang-Seite, Kontofarbe, „Einstellungen“ in Schublade und Leiste). Alte Seitenschlüssel (`display`, `swipe`, `privacy`, `sync`) führen auf die neue Seite. `testDebugUnitTest lintDebug assembleDebug` grün.
- **Randfunde 4A:** Der ungeordnete SQL-Weg bei Sortierung nach Absender oder Betreff hat keinen Index. `lower()` in SQLite kennt nur ASCII, Umlaute sortieren darum nach dem Code. Die erste Liste lädt mit der Standard-Einstellung und baut sich dann neu auf. Die Farbe „Automatisch“ nimmt die freie Farbe zum Zeitpunkt des Tippens; die Farbe eines alten Kontos ohne gespeicherte Farbe zeigt `ACCOUNT_COLORS.first()`, was von der Spiegelfarbe abweichen kann. Nicht auf dem Gerät geprüft (400, 700, 1280 dp, hell und dunkel).
- **Etappe 4B gebaut (24.12.2026)**: `b7026edd` (Aussehen, Lesen), `0051955a` (Kontrast, Akzentpunkt), `35fea1e1` (Senden zurückholen, Schrift, globaler Mitteilungsschalter), `7d61840d` (Review-Fixes: Rückgängig-Dauer, Schrift beim Einreihen festgehalten). `origin/main` eingemergt (Konflikt in `MailWeb.kt`, beides behalten). `testDebugUnitTest lintDebug assembleDebug` grün. Reviews ohne Critical.
- **Randfunde 4B:** Sprache nur ab Android 13 (Systemseite). Uhrzeit gilt in Liste und Suche, nicht in Leser und Verfassen. Textgröße (Faktor mal Systemschrift) auf dem Gerät prüfen: kein Doppelzählen. 4B.3 Emulator und Bilder bei 400/700/1280 dp nicht gemacht.

### Stand Etappe 1 (Branch `sLuCHaa/android-runde2-stil`, nur lokal)

- **1A ist gebaut und geprüft.** Prüfbefehl: `testDebugUnitTest lintDebug assembleDebug` grün am 24.12.2026 (2211 Tests, 0 Fehler, 223 übersprungen, vor allem Bilder).
- **1A.1:** `core/ui/.../Motion.kt` (`PrudiiMotion`, `LocalReducedMotion`, folgt der Systemeinstellung auch bei offener App), Formen in `PrudiiTheme.kt`.
- **1A.2 entfällt:** Die Lizenz erlaubt keine Schriftdateien im öffentlichen Repo. Die Systemschrift bleibt.
- **1A.3:** `ComposeButton.kt` (Handy, zwei Spalten, Leiste), Zeile in `MailRowItem.kt`, `core/ui/.../PrudiiCard.kt` für Entwürfe, Ausgang und die offene Mail. `compose_new` heißt jetzt „Verfassen“ / „Compose“. Die Liste hat unten 104 dp Platz für den Knopf.
- **Entschieden:** Bild 44 dp wie im Plan (Vorschau: 42). Der Kartenschatten ist `Modifier.shadow`, nicht `dropShadow`: `dropShadow` legt ein Bitmap in Kartengröße an und bricht bei sehr langen Mails ab. Er wirkt darum etwas enger als in der Vorschau.
- **Offen:** Die Einstellungen stehen noch nicht in Karten, weil die Etappen 4A und 4B dieselben Dateien ändern; danach dort `PrudiiCard` einsetzen. Der Hinweisbalken liegt weiter über dem Knopf; in der Vorschau rückt der Knopf nach oben (gehört zu 1B).
- **Nicht am Gerät gesehen:** HTML-Mail in der Karte (weiße Seite, dunkles Aussehen, langes Scrollen), Kartenschatten, Hintergrundbild-Farben, TalkBack.
- **1B angehalten am 24.12.2026**, weil der Rechner neu aufgesetzt wird. Alles liegt nur in lokalen Commits, nichts ist gepusht.
- **1B.1, Teil 1 (Bewegungen 5 und 8) ist gebaut und geprüft** (`08cd93cb` bis `ba1660fb`): `app/.../ScreenMotion.kt` (ein `AnimatedContent` über den gezeigten Ort), `core/ui/.../SharedMotion.kt` (Scopes als CompositionLocals, `Modifier.inert`), `core/ui/.../ThemeMotion.kt`. Der Material-Schalter behält seine eigene Bewegung.
- **1B.1, Teil 2 (Bewegungen 2 und 3) ist gebaut, aber noch nicht geprüft** (`05084c4a`, Vergleich ab `ba1660fb`). Tests laut Teil-Agent grün (1139, 0 Fehler, 223 übersprungen); Lint lief ohne `:feature:compose`.
  - Versuch: `AnimatedPane` trägt die Bewegung nicht (die Liste verschwindet, das Schließen springt). Auf dem Handy bleibt die Liste darum immer unter der Mail stehen und hat einen eigenen Übergang.
  - Abweichungen: Die Mailanzeige hat kein Bild, das Bild blendet mit der Zeile aus. Der Absender wandert mit `sharedBounds` und Blende. Die Zurück-Geste zeigt nur bei der Mail eine Vorschau, nicht bei Einstellungen, Konten, Ausgang und Entwürfen.
  - `ScreenMotionTest` löst einen hängenden Compose-Verteiler per Reflection; andere `:app`-Tests mit Mailzeilen brauchen das vielleicht auch.
- **Bekannte Kleinigkeiten:** Beim Antworten ab 1000 dp teilen sich zwei Mailanzeigen kurz ein ViewModel (`ReaderScreen.kt:92`). Die Liste nimmt etwa 300 ms keine Tipps an, während ein Blatt darüber schließt. Abdunklung und 97 % springen für ein Bild, wenn ein zweiter Wechsel ein Blatt unterbricht (`ScreenMotion.kt:~207`). Ein Farbwechsel zeichnet etwa 15 Bilder lang alles neu.
- **Es fehlt:** Review von `05084c4a`; 1B.2 (1, 4, 7, 9); 1B.3 (6); Review des ganzen Teils; 1B.4 am Gerät. Bisher lief nichts von 1B auf einem Gerät.
- **Festlegungen für 1B.2 und 1B.3:**
  - 4: Symbol wächst von 0,6 auf 0,9 bis zur Schwelle, dann 1,15. Haptik einmal je Überschreitung. Behält eine Aktion die Zeile, federt sie zurück. `animateItem` darf nicht bei Filter- oder Ordnerwechsel, nicht beim Nachladen und nicht gegen `KeepTheTop` laufen.
  - 1: Merker als einfaches Feld im ViewModel; Start mit den ersten Mails, nicht mit den Platzhaltern.
  - 7: Die gehende Liste zeigt weiter ihre eigenen Mails; jede Liste behält ihren Platz.
  - 9: Haken und Stern hüpfen nur beim Setzen, nicht beim Scrollen. Die Auswahlleiste kommt 10 dp von oben.
  - Hinweisbalken: Auf dem Handy rückt der Knopf mit 700/0,9 darüber; der Balken geht 40 dp nach unten in 150 ms `Accelerate`. `SendBar` in `MainActivity` gleich behandeln.
  - 6: Die 28 dp folgen `drawer.currentOffset`, auch unter dem Finger, in RTL gespiegelt. Einträge starten nach 40 ms, spätestens nach etwa 300 ms. Die Markierung wandert 290 ms `Standard` in Schublade und Leiste; die Schublade schließt etwa 170 ms nach der Wahl.
- **Nächster Schritt:** 1B ist in `sLuCHaa/android-feinschliff` eingemergt; weiter geht es dort nach `feinschliff.md`.
