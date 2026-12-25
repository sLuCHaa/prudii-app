# Android: neue Einstellungen und sortierbare Seitenleiste

> **Für Worker:** Lies nur deine Etappe, „Regeln“, „Entscheidungen“, „Werte“ und „Stand“. Je Etappe ein frischer Worker auf demselben Branch, Test zuerst, eigene Commits, am Ende den „Stand“ ergänzen. Arbeite mit `superpowers:subagent-driven-development`.

**Ziel:** Alle Einstellungsseiten bekommen Karten, sprechende Zeilen und Vorschauen, Konten stehen als Kreise oben, und Konten und Ordner der Seitenleiste lassen sich durch Ziehen ordnen.

**Aufbau:** Gemeinsame Bausteine liegen in `core/ui`, weil `feature/settings` und `feature/accounts` sich nicht kennen. Die Verbindung zieht `app`. Die Reihenfolge der Konten steht in der Kontenliste, die der Ordner in den App-Einstellungen; die Datenbank bekommt keine neue Spalte.

**Freigabe:** Der Besitzer hat den Entwurf freigegeben: Karten, Kreise, Ziehen, Handy und Tablet, hell und dunkel, hochwertige Bewegungen. Der Entwurf liegt außerhalb des Repos, den Pfad nennt der Auftrag.

## Regeln

- Branch `sLuCHaa/android-einstellungen`, er setzt auf `sLuCHaa/android-feinschliff` (`1d4f78d4`) auf. Nur lokale Commits. Kein Push, kein PR, bis der Auftrag es sagt.
- Das Repo ist öffentlich: keine echten Namen, Adressen oder Mails, keine Entwürfe, keine Hinweise auf Werkzeuge in Dateien, Commits und Trailern.
- **Der Code gilt vor dem Entwurf.** Standardwerte, Grenzen, Sichtbarkeit und Verhalten bleiben. Keine Einstellung fällt weg, keine kommt dazu (außer der Reihenfolge). Beispieldaten des Entwurfs nicht übernehmen.
- Vorhandene Texte wiederverwenden. Neue Texte in en (Standard), de, es, fr, pt, ru, zh; `StringsTest` je Modul prüft das.
- Keine neue Bibliothek. Keine `connected…AndroidTest`-Aufgaben.
- Bei `LocalReducedMotion` nur Blenden bis 120 ms, keine Wege, keine Größen.
- Tippflächen mindestens 48 dp. Rollen (`Switch`, `RadioButton`, `Button`), `heading()` und Gruppen für TalkBack bleiben. Rechts-nach-links prüfen.
- Farben nur aus dem Theme. Sicherheitsfarben folgen nie dem Akzent.
- Prüfbefehl je Etappe in `android/`: `./gradlew :<modul>:testDebugUnitTest` für die geänderten Module, am Ende der Etappe `./gradlew testDebugUnitTest lintDebug assembleDebug`. `JAVA_HOME` (JDK 21) und `ANDROID_HOME` je Shell setzen, lange Läufe im Hintergrund in eine Datei.
- Ansehen: Wegwerf-Test mit Robolectric als Bild bei 400, 700 und 1280 dp, hell und dunkel, Schrift 1,0 und 2,0. Bilder nicht committen.
- Tests mit angehaltener Uhr lassen die Bewegung zu Ende laufen, sonst laden spätere Listen im selben Prozess nicht (siehe `feinschliff.md`, `MovingMarkTest`).
- Pfade ab `android/`. Kurz: `ui/` = `core/ui/src/main/kotlin/com/prudii/mail/ui/`, `settings/`, `accounts/`, `inbox/` = Hauptquellen des jeweiligen Feature-Moduls, `app/` = `app/src/main/kotlin/com/prudii/mail/`.

## Entscheidungen

### Reihenfolge: speichern

| Was | Wo | Warum |
|---|---|---|
| Konten | Reihenfolge der Liste in `app/account/MailAccountStore.kt` (Datei `proto-accounts`) | Sie ist die Quelle für Einstellungen, Konten und Benachrichtigungen. `accounts.position` in der Datenbank ist nur ihr Spiegel, daraus lesen Seitenleiste und Listen. |
| Feste Ordner | `AppSettings`, Schlüssel `folder_order`, Namen von `FolderRole` mit Komma | Einmal für alle Konten. |
| Eigene Ordner | `AppSettings`, Schlüssel `own_folders:<accountId>`, JSON-Liste der `path` | Je Konto. `path` ist je Konto eindeutig; `id` entsteht beim Neuaufbau der Datenbank neu. |

- Standard der festen Ordner: `SENT, DRAFTS, ARCHIVE, SPAM, TRASH, IMPORTANT, ALL` (wie `inbox/FolderMenu.kt:78-82`). `INBOX` und `STARRED` sind nicht sortierbar und stehen immer oben.
- **Sichtbare Folge:** „Markiert“ rückt beim einzelnen Konto und bei Gmail von hinter dem Papierkorb direkt unter den Posteingang. So ist es freigegeben, und so ist es heute schon bei „Alle“.
- Eigene Ordner ohne gespeicherten Platz stehen hinten, untereinander wie heute nach `id`.
- Unbekannte, doppelte oder kaputte Werte werden überlesen, fehlende Rollen hinten angehängt. Ein Fehler ergibt den Standard, nie einen Absturz.
- Ist beim Ziehen nur ein Teil sichtbar (Konto ohne Archiv), tauschen nur die sichtbaren ihre Plätze; unsichtbare behalten ihren.
- „Zurücksetzen“ löscht `folder_order` und alle `own_folders:*`. Konten kommen in die Reihenfolge des Hinzufügens zurück; dafür merkt sich `MailAccountStore` beim ersten Umordnen `addedOrder` (Liste der IDs), neue Konten kommen hinten dazu, gelöschte gehen heraus.
- Postausgang, Entwürfe auf diesem Gerät und „Alle“ sind nicht sortierbar. Ausblenden gibt es nicht.
- Nebenwirkung: Hat noch niemand eine Mail geschrieben (`lastSender` leer) und ist kein Konto gewählt, nimmt `app/ComposeBridge.kt` (`newDraft`) das erste Konto, also das neue erste. Das ist gewollt.

### Reihenfolge: Sicherung und Wiederherstellung

- **Android sichert nichts:** `allowBackup="false"`, und `backup_rules.xml` sowie `data_extraction_rules.xml` schließen alles aus, auch den Umzug auf ein neues Gerät. Das bleibt. Nach Neuinstallation oder Gerätewechsel ist die Reihenfolge weg, wie alle anderen Einstellungen.
- **Die App hat keinen eigenen Export**, nur „Vom PC übernehmen“. Es ist kein Format zu ändern.
- **Übernahme vom PC:** Die Einstellungen des PCs werden schon heute übersprungen (`Skipped.SETTINGS`), und der PC kennt keine eigene Reihenfolge. Übernommene Konten kommen hinten an (`MailAccountStore.finishAdd`), in der Reihenfolge der Sicherung. Vorhandene Konten und Ordner behalten ihren Platz. Ein Test hält das fest.
- **App-Update:** keine Migration, fehlende Schlüssel ergeben den Standard. Ein neuer Aufbau der Datenbank ändert nichts, weil alles außerhalb liegt.
- **Konto löschen:** `AppSettings.forget` löscht auch `own_folders:<id>`.
- **Ordner am Server umbenannt:** Ändert sich der `path`, gilt er als neuer Ordner und steht hinten (`core/data/.../MailStore.kt:35-52` gleicht nach `path` ab).

### Aufbau der Seiten

- Übersicht: **Konten** (Kreise, „Hinzufügen“, darunter je Problem eine Zeile „Anmelden“), **Mail** (Posteingang, Lesen, Schreiben und Signaturen), **App** (Darstellung, Seitenleiste, Benachrichtigungen und Abruf, Speicher und Übernahme, Updates nur mit Update-Modul). Jede Zeile zeigt den aktuellen Wert.
- „Signaturen“ geht in „Schreiben und Signaturen“ auf. `SettingsPages.SIGNATURES` führt über `canonical` auf `WRITING`, ein gespeicherter Stapel bleibt gültig.
- „Dieses Gerät“ und „Protokoll teilen“ (nur Testversion) ziehen vom Konten-Bildschirm nach „Benachrichtigungen und Abruf“. Danach entfällt die Kontenliste; „Konten und Abruf“ in der Seitenleiste bleibt und öffnet die Übersicht.
- Ab 840 dp (`WIDE_DP`) liegt die Übersicht links (348 dp), rechts die Seite (höchstens 640 dp). Ohne gewählte Seite steht rechts „Posteingang“.

### Wo der Entwurf vom Code abweicht: so wird gebaut

1. **Kontofarbe „Automatisch“** ist kein Schalter: `AccountUi.color` ist immer gesetzt, die App kennt keinen Zustand „automatisch“. Es bleibt ein Knopf, der einmal wählt (`setColorAuto`).
2. **„In Android öffnen“** steht heute bei jedem Konto, nicht nur bei gesperrtem Kanal. Das bleibt, als ruhiger Textknopf.
3. **Adresse des Kontos** steht heute bei Bildern und Benachrichtigungen unter dem Titel. Das bleibt.
4. **Vom PC übernehmen:** Server, Hinweise, Zahlen am Ende (übernommen, übersprungen, fehlgeschlagen) bleiben vollständig. „Weiter“ ist bei leerer Passphrase aus.
5. **Samsung-Standby-Liste:** Tippen öffnet die Android-Seite, „Erledigt“ steht daneben. Kein neuer Dialog. Die Zeile gibt es nur auf Samsung-Geräten.
6. **Letzter und nächster Abruf** bleiben relativ („vor 5 Min.“), nächster nur, wenn er stimmt.
7. **Update-Hilfe** ist eingeklappt, bei `UpdateUi.Blocked` von selbst offen.
8. **Sperrbildschirm:** Standard ist verbergen (`lockScreenDetails = false`).

## Werte

Federn aus `ui/Motion.kt`: `room` 380/0,9, `fast` 700/0,9, `bounce` 600/0,6.

| Teil | Wert |
|---|---|
| Karte | `PrudiiCard`, Radius 20, Abstand zwischen Karten 12, Rand der Seite 16 (Tablet rechts 28) |
| Großer Titel | 28/34 sp fett; blendet nach 14 dp Scrollen über 30 dp in die Leiste (17 sp halbfett, 8 dp hoch), Linie darunter |
| Abschnittstitel | 14/20 sp halbfett, `onSurfaceVariant`, 22 dp oben, 8 dp unten |
| Zeile | mindestens 60 dp, innen 16/11, Symbol 24 dp, Abstand 14; Trennlinie 1 dp ab 16, mit Symbol ab 54, mit Kreis ab 66 dp |
| Titel, Text der Zeile | 15,5/21 sp mittel; 13,5/19 sp `onSurfaceVariant` |
| Kreis in der Zeile, in der Übersicht, im Kontokopf | 40 dp; 48 dp in 76 dp Breite (Tablet 44 in 60); 64 dp mit Radius 22 |
| Problem am Kreis | Punkt 12 dp in `error`, oben außen, 2,5 dp Rand in Kartenfarbe |
| Gewählter Kreis | Radius 24 auf 16, Ring 2,5 dp in `primary`, `room`; Ring kommt mit `bounce` |
| Auswahl nebeneinander | Höhe 44, Rand 4, Radius 14, innen 11; Fläche wandert mit `room` |
| Auswahl untereinander | Fläche `primaryContainer` wandert mit `room`, Haken `bounce` |
| Farbkreise | 34 dp in 48 dp, 5 je Reihe; gewählt Radius 12, Ring, Haken `bounce` |
| Stufenregler Textgröße | Knopf 26 dp, vier Stufen, `room`, ziehen und tippen |
| Blatt von unten (Handy) | Radius 28, Grund 42 % schwarz, `room`, zurück `fast`; schließt 220 ms nach der Wahl |
| Menü (Tablet) | 300 dp, Radius 18, aus 90 % Größe, `fast` |
| Aufklappen | Höhe `room`, Blende 200 ms, Pfeil dreht 180° |
| Knopf | 50 dp, Radius 16, Drücken auf 97 % |
| Seite wechseln | `pageMove` in `app/ScreenMotion.kt`: `fast`, Einblenden 140 ms, Ausblenden 90 ms; Handy 30 dp, rechts am Tablet 48 dp |
| Eintrag heben | 380 ms halten, Haptik, Schatten, 102 % mit `bounce` |
| Nachbarn rücken, Ablegen | `room`; Ziehen höchstens 14 dp über die Liste hinaus |

Bei Schrift ab 1,3 brechen Auswahlen nebeneinander auf untereinander um, statt Text zu kürzen.

---

## Etappe 1: Reihenfolge speichern

**Modell:** Sonnet. **Oberfläche:** keine. **Module:** `core/data`, `feature/inbox`, `feature/reader` (nur Tests), `app`.

**Dateien**
- Neu: `core/data/src/main/kotlin/com/prudii/mail/data/FolderOrder.kt`, Test `FolderOrderTest.kt`
- Ändern: `core/data/.../db/AccountMirror.kt`, `AccountDao.kt` (`ORDER BY position, id`), `FolderDao.kt` (`rows` liest `f.path`), `MailRepository.kt` (`FolderRow.path: String = ""`, am Ende)
- Ändern: `app/AppSettings.kt`, `app/account/MailAccountStore.kt`, `app/AppSync.kt`, `app/InboxBridge.kt`, `inbox/InboxState.kt`, `inbox/FolderMenu.kt`

**Schnittstellen**
```kotlin
// FolderOrder.kt
data class SidebarOrder(val folders: List<FolderRole> = DEFAULT_FOLDER_ORDER, val own: Map<String, List<String>> = emptyMap())
val DEFAULT_FOLDER_ORDER: List<FolderRole>
fun readFolderOrder(names: List<String>): List<FolderRole>
fun <T> List<T>.withShown(shown: List<T>): List<T>            // nur die gezeigten tauschen ihre Plätze
fun <T> List<T>.orderedBy(saved: List<String>, key: (T) -> String): List<T>   // stabil, Unbekanntes hinten

// AppSettings
var folderOrder: List<FolderRole>
fun ownFolders(accountId: String): List<String>
fun setOwnFolders(accountId: String, paths: List<String>)
fun resetFolderOrder()

// MailAccountStore, AppSync (dort über change { } wie setLook)
fun reorder(ids: List<String>)      // fehlende IDs behalten ihren Platz, unbekannte werden überlesen
fun resetOrder()
val ordered: Boolean                // weicht von addedOrder ab

data class AccountInfo(…, val position: Int = 0)
data class HostState(…, val order: SidebarOrder = SidebarOrder())
```

- [ ] Tests `FolderOrderTest`: `unknown_and_double_names_are_skipped`, `missing_roles_come_last`, `inbox_and_starred_are_never_in_the_order`, `hidden_entries_keep_their_place` (`[S,D,A,P].withShown([P,S,A])` gibt `[P,D,S,A]`), `new_own_folders_come_last`. Rot, bauen, grün.
- [ ] `AppSettingsTest`: Standard, Schreiben und Lesen, falscher Typ gibt den Standard, `forget` löscht `own_folders`. Pfade mit Komma, Zeilenumbruch und Umlaut überstehen das Speichern (darum JSON).
- [ ] Tests zum Kontenspeicher: `reorder_survives_a_restart`, `reorder_with_a_deleted_id_changes_nothing_else`, `a_new_account_comes_last`, `reset_gives_the_order_of_adding`. Eine unlesbare Liste wird nie überschrieben.
- [ ] `AccountMirrorTest`: `positions_follow_the_settings`. Position ist der Index in der **ganzen** Liste, auch bei `AccountMirrorGate.ensure` (dort wird gefiltert, `app/MailCore.kt`). Test `ensure_of_one_account_keeps_the_order`.
- [ ] `FolderMenuTest`: feste Ordner nach `app.order.folders`, eigene je Konto nach `path`, `INBOX` dann `STARRED` vorn (auch `ofAccount`), Standard sonst wie heute. Reihenfolge gilt für „Alle“ und für jedes Konto.
- [ ] `ImportBridgeTest`: `imported_accounts_come_after_the_ordered_ones`.
- [ ] Nachsehen, ob `AppSync.change` nach dem Schreiben den Spiegel nachzieht; Test in `AppSyncTest`, dass `accountsFlow()` die neue Reihenfolge liefert.
- [ ] Pfade der Ordner stehen in keinem Protokoll. Prüfbefehl, Commit, Stand.

## Etappe 2: Bausteine

**Modell:** Opus, weil Stil und Bewegung aller Seiten hier festgelegt werden. **Modul:** `core/ui`.

**Dateien (neu, dazu je ein Test):** `ui/Page.kt`, `ui/Rows.kt`, `ui/Choices.kt`, `ui/Sheet.kt`. Neue Phosphor-Duotone-Symbole wie die vorhandenen als `drawable`, dazu in `PrudiiIcons.kt`: book-open, pencil-simple-line, palette, sidebar-simple, bell, database, plus, caret-right, arrow-square-out, sort-ascending, envelope-open, minus-circle, translate, shield-check, timer, wifi-high, signature, hard-drives, battery-charging, device-mobile, push-pin, desktop, copy, clipboard-text, dots-six-vertical, arrow-counter-clockwise, upload-simple.

**Schnittstellen**
```kotlin
@Composable fun SettingsPane(title: String, onBack: (() -> Unit)?, backLabel: String, modifier: Modifier = Modifier,
    foot: (@Composable ColumnScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit)
@Composable fun SectionLabel(text: String, trailing: (@Composable () -> Unit)? = null)
@Composable fun RowCard(modifier: Modifier = Modifier, content: @Composable RowCardScope.() -> Unit)
// RowCardScope zeichnet die Trennlinien zwischen seinen Teilen:
fun row(title: String, text: String? = null, icon: Int? = null, leading: (@Composable () -> Unit)? = null,
    textColor: Color? = null, selected: Boolean = false, enabled: Boolean = true, trailing: …? = null, onClick: () -> Unit)
fun switchRow(title: String, text: String?, checked: Boolean, enabled: Boolean = true, icon: Int? = null, leading: …? = null, onChange: (Boolean) -> Unit)
fun block(content: @Composable ColumnScope.() -> Unit)
@Composable fun AccountCircle(name: String, color: Int, size: Dp, problem: Boolean = false, selected: Boolean = false)
@Composable fun <T> Segments(options: List<Pair<T, String>>, selected: T, label: String, onSelect: (T) -> Unit)
@Composable fun <T> OptionList(options: List<Option<T>>, selected: T, onSelect: (T) -> Unit)   // Option(value, title, text?, tag?)
@Composable fun <T> PickRow(…)      // Zeile, öffnet Blatt unter 840 dp, sonst Menü
@Composable fun ColorCircles(colors: List<ColorChoice>, selected: Int?, onSelect: (Int) -> Unit)
@Composable fun NoteCard(kind: NoteKind, icon: Int, title: String?, text: String, action: …? = null)  // GOOD, BAD, NEUTRAL
@Composable fun MainButton / QuietButton / DangerButton
@Composable fun Unfold(open: Boolean, content: @Composable () -> Unit)
```

- [x] Erst `Page.kt` und `Rows.kt`, dann `Choices.kt`, dann `Sheet.kt`; je Datei Test, Bau, Commit. Tests: Rollen und Zustände für TalkBack, 48 dp, Titel erscheint in der Leiste erst nach dem Scrollen, Titel wird nur einmal vorgelesen, Blatt schließt nach der Wahl und mit Zurück und gibt den Fokus zurück, `Segments` bricht bei Schrift 2,0 um, Reduced Motion ohne Weg.
- [x] `core/ui` hat keine eigenen Texte; alles kommt als Parameter.
- [x] Der Titel lässt sich lang umbrechen; `safeDrawingPadding` und die Tastatur beachten.
- [x] Alle Bausteine auf einer Probeseite ansehen (400 und 1280, hell und dunkel, 2,0, RTL). Prüfbefehl, Commit, Stand.

## Etappe 3: Ziehen zum Ordnen

**Modell:** Opus, wegen Geste, Physik und Bedienungshilfen. **Modul:** `core/ui`. Braucht Etappe 2.

**Dateien:** neu `ui/Reorder.kt`, Tests `ReorderTest.kt`.

```kotlin
class ReorderState<T : Any>           // Reihenfolge während des Ziehens, danach bis die Quelle nachzieht
@Composable fun <T : Any> rememberReorder(items: List<T>, key: (T) -> Any, scroll: ScrollableState? = null, onDone: (List<T>) -> Unit): ReorderState<T>
@Composable fun <T : Any> Modifier.reorderItem(state: ReorderState<T>, key: Any): Modifier          // rückt, hebt sich
@Composable fun <T : Any> Modifier.reorderHandle(state: ReorderState<T>, key: Any, labels: ReorderLabels): Modifier  // zieht sofort
@Composable fun <T : Any> Modifier.reorderLongPress(state: ReorderState<T>, key: Any, onStart: () -> Unit): Modifier // 380 ms
internal fun targetIndex(tops: List<Float>, heights: List<Float>, from: Int, centre: Float, slack: Float): Int
```

- [x] Rein und zuerst getestet: `targetIndex` mit ungleich hohen Zeilen, erster und letzter Platz, Umkehr ohne Flattern (6 dp Spielraum).
- [x] Gemessene Höhen, keine festen (Schrift 2,0). Die Liste scrollt am Rand mit.
- [x] Gemeldet wird nur beim Ablegen und nur bei Änderung. Bricht die Geste ab, geht alles an den alten Platz. Kommt während des Ziehens eine neue Liste (Abruf, Konto gelöscht), bleibt das Ziehen stabil; ein verschwundener Eintrag beendet es.
- [x] Nach dem Ablegen gilt die eigene Reihenfolge, bis die Quelle sie liefert: kein Zurückspringen. Test mit verspäteter Quelle.
- [x] Griff: Fokus, Pfeil hoch und runter; TalkBack bekommt die Aktionen „Nach oben“ und „Nach unten“ und die Ansage des neuen Platzes; der Fokus bleibt am Eintrag. Ein Tipp nach langem Halten öffnet nichts.
- [x] Prüfbefehl, Commit, Stand.

## Etappe 4: Übersicht, Wege und Tablet

**Modell:** Opus, wegen Architektur (Bildschirmstapel, zwei Spalten, gespeicherter Zustand). **Module:** `feature/settings`, `feature/accounts`, `app`. Braucht Etappe 2.

**Dateien:** neu `settings/SettingsHome.kt`, `settings/Summaries.kt`, `app/SettingsPanes.kt`; ändern `settings/SettingsPage.kt`, `accounts/AccountsPage.kt`, `accounts/AccountsViewModel.kt`, `app/MailNavigation.kt`, `app/MainViewModel.kt`, `app/MainActivity.kt`.

- [x] `Screen.Accounts(id, entry: AccountEntry)` mit `SIGN_IN` (heute ohne `signature`), `SIGNATURE`, `ACCOUNT`, `FETCH`. Alte Texte `accounts:` und `accountsig:` bleiben lesbar, neu `account:` und `accountfetch:`. Test in `MailNavigationTest`.
- [x] `AccountsViewModel` bekommt den Einstieg; Zurück auf der ersten Seite verlässt den Bildschirm (wie heute `DIRECT`), auch nach Drehen und Prozessende.
- [x] `SettingsHome(accounts, sync, preferences, storage, updates, selected, onOpen, onOpenAccount, onSignIn, onAdd, onBack)`. Konten aus `state.accounts`, Problem aus `sync` (`NEEDS_LOGIN`, und `FAILING` mit eigenem Text). Ohne Konto steht nur „Hinzufügen“ da.
- [x] Rein und getestet in `Summaries.kt`, je Seite ein Text: Wischen rechts und links; Textgröße und Zahl der Konten mit Bildern; Schrift, Größe, Zurückholen; Modus und Farbe; eigene oder normale Reihenfolge (kommt mit Etappe 10); „Nicht erlaubt“, „Alle aus“ oder x von y Konten (gesperrte Kanäle zählen nicht mit); Speicher; Version. Mehrzahl über `plurals`.
- [x] Tablet: Liegen oben im Stapel nur `Settings` und `Accounts`, ist das **ein** Ort in `placeOf` (fester Schlüssel, Tiefe des untersten). `SettingsPanes` zeigt links die Übersicht, rechts die oberste Seite mit eigenem Wechsel. Der Schlüssel darf sich beim Wechsel rechts nicht ändern, sonst baut sich die Übersicht neu auf.
- [x] Wahl links ersetzt, was rechts liegt: `openFromHome(screen)` nimmt die Seiten über der Übersicht weg und legt eine neue auf. Zurück geht rechts eine Seite zurück, von der ersten zur Liste der Mails. Der Stapel ist in beiden Breiten derselbe, Drehen und Falten verlieren nichts.
- [x] Von außen geöffnet („Neu anmelden“ aus einer Benachrichtigung): Zurück führt dorthin, wo man war. Seiten mit Passwort bleiben über `SecureWindow` geschützt, auch wenn links die Übersicht steht.
- [x] Die Kontenliste mit „Dieses Gerät“ bleibt noch über „Konten und Abruf“ erreichbar, bis Etappe 7 sie ersetzt. `AccountsRoute` zeichnet bei direktem Einstieg keine eigene Liste mehr.
- [x] (entschieden: nur der normale Wechsel, siehe Stand) Handy: Der Zeilentitel darf mit `LocalSharedTransition` zum Seitentitel wandern, sofern er einzeilig ist; sonst nur der normale Wechsel.
- [x] Tests: `ScreenMotionTest`, `MainActivityTest`, `ComposeNavigationTest` anpassen; neu Drehen 400 zu 1280 und zurück mit offener Unterseite. Prüfbefehl, ansehen, Commit, Stand.

## Etappe 5: Posteingang und Lesen

**Modell:** Sonnet. **Modul:** `feature/settings`. Braucht 2 und 4. Neu `settings/InboxPage.kt`, `settings/ReadingPage.kt`, `settings/SampleMail.kt`; die alten Seiten in `PreferencePages.kt` entfallen.

- [x] `SampleMail(density, clock, …)`: Beispielzeile mit `Avatar`, erfundene Namen als übersetzbare Texte, für TalkBack ausgeblendet. Etappe 6 nutzt sie auch.
- [x] Posteingang: Vorführzeile (76 dp), in beide Richtungen ziehbar, zeigt Symbol, Farbe und Text der gewählten Aktion, löst ab 30 % aus und kommt zurück; nach neuer Wahl wischt sie einmal selbst. `NOTHING` lässt sich nicht wischen. Ihre Aktion ändert nichts.
- [x] Darunter `PickRow` für rechts, links (je 4 Aktionen) und Reihenfolge der Listen (6 Werte); Schalter: Markierte ausblenden, drei Zähler, mit den heutigen Texten.
- [x] Lesen: Textprobe wächst mit, Stufenregler 100/115/130/150 % mit `setProgress` für TalkBack; Tracker-Hinweis als `NoteCard` ohne Schalter; „Tracking aus Links entfernen“; Bilder je Konto.
- [x] `SettingsPagesTest` umstellen: jede Einstellung ist da und meldet ihren Wert, Standardwerte wie in `Preferences()`. Prüfbefehl, ansehen, Commit, Stand.

## Etappe 6: Darstellung, Schreiben und Signaturen

**Modell:** Sonnet. **Modul:** `feature/settings`. Braucht 5. Neu `settings/LookPage.kt`, `settings/WritingPage.kt`.

- [x] Darstellung: Vorschau mit drei `SampleMail`, folgt Farbe, Zeilenhöhe (74/82/94 dp, `room`), Uhrzeit und Modus. Dunkelmodus als drei kleine Bilder (gezeichnet), Farben als Kreise (`Accent.colors(dark)`, „Vom Hintergrundbild“ nur mit `dynamicAvailable`), der Name der gewählten Farbe steht daneben, jeder Kreis hat einen gesprochenen Namen. Hinweis zu Grün. Zeilenhöhe und Uhrzeit als `Segments`. Sprache nur mit `languageAvailable`.
- [x] Schreiben: Probe in `ComposeFont` und Größe (vorhandene Zuordnung in `ui/ComposeTypography.kt`), `PickRow` Schrift (jede Zeile in ihrer Schrift), Größe `COMPOSE_SIZES`, Zurückholen `UNDO_SECONDS` (0 heißt „Keine Wartezeit“).
- [x] Signaturen: je Konto eine Zeile mit Anfang der Signatur, „HTML-Signatur“ oder „Keine Signatur“; öffnet die Signaturseite. Dafür `SettingsHost.signatures: Flow<Map<String, SignatureHint>>` (`None`, `Html`, `Text(first)`), im `SettingsBridge` aus `AppSettings.sender` und `SignatureStore`, Dateien auf `Dispatchers.IO`. Nach Rückkehr von der Signaturseite stimmt der Text. `toString` verrät keinen Inhalt.
- [x] `SIGNATURES` führt auf `WRITING`, Test. Leere Kontenliste zeigt `signatures_empty`. Prüfbefehl, ansehen, Commit, Stand.

## Etappe 7: Benachrichtigungen, Abruf, Dieses Gerät

**Modell:** Sonnet. **Module:** `feature/settings`, `feature/accounts`, `app`. Braucht 4.

- [x] `NotificationsPage` auf Bausteine: fehlende Erlaubnis als `NoteCard` mit Knopf; „Alle aus“ sperrt die Kontoschalter und behält ihre Wahl; je Konto Schalter, Hinweis bei gesperrtem Kanal, „In Android öffnen“; Sperrbildschirm als zwei kleine Bilder mit Auswahl.
- [x] Abruf: „Jetzt abrufen“ am Abschnitt (aus, solange einer läuft), je Konto Status, letzter und nächster Abruf wie in `SyncPage.kt`; Tippen öffnet `AccountEntry.FETCH`.
- [x] `DeviceSection` als öffentlicher Teil `DeviceCards(host: AccountsHost, settings: DeviceSettings)` in `accounts/DeviceCards.kt`: Benachrichtigungen, Akku, Samsung (nur dort, mit „Erledigt“), Dauer-Anzeige; `refreshDevice` bei `ON_RESUME`. `SettingsRoute` bekommt `device: @Composable () -> Unit`, `app` füllt es, dazu `diagnosticsFooter`.
- [x] Jetzt entfällt die Kontenliste: `openAccounts()` öffnet `Screen.Settings(null)`, `fixPause()` „Benachrichtigungen und Abruf“. Ein gespeicherter `accounts:` ohne ID wird zur Übersicht. `SettingsEntry`, `AccountsList` und tote Texte entfernen; `noAccounts` führt weiter zum Willkommen.
- [x] Tests für jeden früheren Weg zur Kontenliste (Seitenleiste, schmale Leiste, Banner, Benachrichtigung mit unbekannter ID). Prüfbefehl, ansehen, Commit, Stand.

## Etappe 8: Speicher, Übernahme, Updates

**Modell:** Sonnet. **Modul:** `feature/settings`. Braucht 4. `StoragePage` in eigene Datei, `ImportPage.kt`, `UpdatePage.kt` ändern.

- [x] Speicher: Summe groß, Balken aus drei Teilen, Legende, „Wird gemessen …“; beim Entfernen schrumpft der Teil mit `room`. Alles 0 zeichnet einen leeren Balken, kein Teilen durch 0. Knopf aus bei 0. „Vom PC übernehmen“ nur mit `importAvailable`.
- [x] Übernahme: alle Zustände von `ImportUi` auf Bausteine, Inhalt wie heute (Entscheidung 4). Passphrase nie in gespeichertem Zustand. Während `ImportUi.Applying` fragt Zurück erst nach (Dialog in `ImportRoute`), das bleibt.
- [x] Updates: Version groß, darunter der Zustand mit `liveRegion`, alle Zustände von `UpdateUi`, unbekannte Größe mit laufendem Balken; täglicher Schalter; Hilfe zum Auto Blocker mit `Unfold`.
- [x] `ImportPageTest`, `UpdatePageTest` umstellen, ohne eine Prüfung zu streichen. Prüfbefehl, ansehen, Commit, Stand.

## Etappe 9: Konto

**Modell:** Sonnet, zwei Worker nacheinander. **Modul:** `feature/accounts`. Braucht 2 und 4. Der Einrichtungs-Assistent behält sein Aussehen; gemeinsame Teile (`FetchChoice`, `Pop3RulePane`, `ProblemText`) müssen dort weiter passen.

**9a: Kontoseite und Abruf**
- [x] Kopf mit Kreis, Titel, Adresse und Art. Problem oben: „Neu anmelden“ oder „Jetzt versuchen“. Abruf und „Jetzt abrufen“ (ab 840 dp steht die Wahl offen). Name und Farbe wirken sofort; „Automatisch“ als Knopf. Benachrichtigungen, Signatur, Mails auf dem Server (nur POP3, mit aktueller Regel), Server-Einstellungen nach `hasServerSettings()`, Entfernen mit dem heutigen Dialog samt Zahlen.
- [x] Abruf: `OptionList`, Abstände klappen auf (5/15/30/60), „Vorschlag“ und Gründe wie in `FetchChoice.kt`, POP3-Hinweis, „Nur im WLAN“ nicht bei „Von Hand“.

**9b: Unterseiten**
- [x] POP3-Regel: Warnung mit `Unfold`, Tage 1 bis 365, „Speichern“ erst bei gültiger Änderung. Server: Warnsatz, Eingang, Ausgang, Passwort als Karten, „Trotzdem speichern“ nur bei `canSaveAnyway`, Rückfrage `moveWaiting` bleibt. Neu anmelden für Passwort, Google und Microsoft.
- [x] Signatur: Text mit Zähler oder HTML-Vorschau (WebView ohne Skript und Netz, unverändert), Laden, Einfügen, Übernehmen, Entfernen in einer Karte, Meldungen `SignatureProblem` und fehlende Bilder, zwei Schalter, Name beim Senden.
- [x] Passwortseiten bleiben in `SecureWindow`. Alle Tests des Moduls bleiben inhaltlich erhalten. Je Teil: Prüfbefehl, ansehen, Commit, Stand.

## Etappe 10: Seitenleiste ordnen

**Modell:** Opus, wegen Geste in der Schublade, wandernder Markierung und Zusammenspiel mit `EntriesMotion`. **Module:** `feature/settings`, `feature/inbox`, `app`. Braucht 1, 3, 4.

**Seite in den Einstellungen** (neu `settings/SidebarPage.kt`, `SettingsPages.SIDEBAR = "sidebar"`)
- [x] `SettingsHost.sidebar: Flow<SidebarUi>` (feste Rollen, Konten, eigene Ordner je Konto mit Name und Pfad, `changed`), dazu `setFolderOrder`, `setAccountOrder`, `setOwnFolders`, `resetSidebar`.
- [x] Karten: Ordner (alle sieben Rollen; bei „Wichtig“ und „Alle Mails“ der Zusatz „Nur bei Konten, die ihn haben“), Konten (ab zwei), eigene Ordner je Konto (ab zwei). „Zurücksetzen“ nur, wenn etwas geändert ist, mit rückenden Zeilen. Die Übersicht zeigt „Deine eigene Reihenfolge“ oder den normalen Text.

**In der Leiste** (`inbox/FolderDrawer.kt`, `MailLayout.kt`, `InboxState.kt`)
- [x] `InboxHost.setFolderOrder(shown)`, `setOwnFolders(accountId, shown)`, `setAccountOrder(ids)`, `resetOrder()`; die Bridge führt Sichtbares mit `withShown` zusammen.
- [x] Halten startet „Anordnen“: Titel wechselt, „Fertig“, Griffe kommen, Zahlen blenden aus, Fuß wird blass und gesperrt, Tippen öffnet nichts. Posteingang, Markiert, Kreise, Postausgang und Entwürfe haben keinen Griff. Die Konten ordnen Liste und Kreise zugleich; auch die schmale Leiste folgt.
- [x] Für TalkBack und Tastatur gibt es einen Weg ohne Halten: Aktion „Anordnen“ am Eintrag und die Seite in den Einstellungen.
- [x] Beim Anordnen: Wischen schließt die Schublade nicht (`gesturesEnabled = false`), Zurück beendet zuerst das Anordnen, Schließen und Drehen beenden es sauber. Die Markierung (`MovingMark`) blendet aus und steht danach am neuen Platz. Vor 380 ms gewinnt das Scrollen.
- [x] Tests: `FolderDrawerTest` (Halten, Ziehen, Fertig, Tipp öffnet nichts, neue Mail während des Ziehens), `FolderMenuTest`, `SettingsBridgeTest`, `InboxBridgeTest`. Ansehen, Prüfbefehl, Commit, Stand.

## Etappe 11: Abschluss

**Modell:** Opus, wegen Bildprüfung und Stil über alle Seiten.

- [ ] Alle Seiten als Bild ansehen: 400, 700, 1280, hell und dunkel, 2,0, RTL, längste Sprache (de und ru). Abweichungen vom Entwurf beheben, soweit „Entscheidungen“ nichts anderes sagt.
- [ ] Liste „Bestand“ unten gegen die App abhaken. Tote Seiten, Texte und Symbole entfernen.
- [ ] Reduced Motion auf jeder Seite, Fokusreihenfolge, Kontrast in allen Akzenten.
- [ ] Voller Prüfbefehl zweimal hintereinander (die Reihenfolge der Testklassen wechselt nach einem roten Lauf). Unabhängige Durchsicht des ganzen Branches. Push und PR erst auf Auftrag.

## Bestand, der bleiben muss

- **Posteingang:** Wischen rechts (Archiv) und links (Löschen), je 4 Aktionen; Markierte ausblenden (aus); Zähler in jedem Ordner (aus), Spam und Papierkorb (an), Markiert (aus); 6 Reihenfolgen (Neueste zuerst).
- **Lesen:** 4 Textgrößen (100 %); Tracker-Satz; Bilder je Konto (aus); Tracking aus Links (an).
- **Schreiben:** Zurückholen 0/3/5/10/15/30 s (`DEFAULT_UNDO_SECONDS`), 7 Schriften (Prudii), 5 Größen (`DEFAULT_COMPOSE_SIZE`), Signatur je Konto.
- **Darstellung:** 3 Modi (System), 10 Farben (Terrakotta), 3 Zeilenhöhen (Mittel), 3 Uhrzeiten (wie das Gerät), Sprache.
- **Benachrichtigungen und Abruf:** Erlaubnis, Alle aus, je Konto (an), Kanal, Sperrbildschirm (verbergen), Abruf mit Status, Dieses Gerät, Protokoll (Testversion).
- **Speicher, Übernahme, Updates:** 3 Größen, Anhänge entfernen, alle Zustände der Übernahme und des Updates, täglich suchen, Hilfe.
- **Konto:** Problem, Abruf, Name, 10 Farben und Automatisch, Benachrichtigungen, Signatur, POP3-Regel, Server, Entfernen, Neu anmelden, Hinzufügen.

