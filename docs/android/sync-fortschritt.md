# Android: Fortschritt beim ersten Abruf

> **Zum Bauen:** Lies nur „Regeln“, „Entscheidungen“, „Stand“ und deinen Etappen-Abschnitt. Schritte mit `- [ ]` abhaken, Test zuerst, ein Commit je Aufgabe.

**Ziel:** Beim ersten Abruf zeigt eine Karte über der Liste, welches Konto lädt, bei welchem Ordner es ist und wie viele Mails da sind. Danach verschwindet sie von selbst.

**Architektur:** Die Syncer melden je Ordner einen Schritt. Ein neuer `FirstFetchTracker` in `app` verbindet diese Schritte mit den Cursorn und Mailzahlen aus der Datenbank. So stimmt der Stand auch über mehrere Teil-Läufe. Die Karte hat einen eigenen Flow neben dem `InboxState`, damit neue Zahlen nicht den ganzen Bildschirm neu zeichnen.

**Stack:** Kotlin, Compose, Room, Robolectric. Keine neue Bibliothek, keine Datenbank-Migration.

**Vorlage:** Mockup `prudii-sync-fortschritt-mockup.html`, Variante B, vom Besitzer gewählt. Es liegt außerhalb des Repos, den Pfad nennt der Auftrag. Alle nötigen Werte stehen auch hier.

## Regeln

- Das Repo ist öffentlich: keine echten Namen, Adressen oder Mail-Inhalte in Code, Tests, Bildern und Commits. Ordnernamen nie loggen.
- Keine Prozentwerte und keine Restzeit, auch nicht für TalkBack.
- Die abgenommene Sync-Animation (`SyncEdge`, `SyncIcon`, `SyncChip`) bleibt unverändert.
- Neue Texte in en (Standard), de, es, fr, pt, ru, zh. `StringsTest` und `PluralsTest` prüfen Schlüssel und Formen.
- Prüfbefehl je Aufgabe, in `android/`: `./gradlew :<modul>:testDebugUnitTest --tests '*<Klasse>'`. Am Ende jeder Etappe: `./gradlew testDebugUnitTest lintDebug assembleDebug`.
- Branch `sLuCHaa/sync-on-app-start`, ein PR für alles. Etappe 1 pusht nicht.

## Stand

| Etappe | Inhalt | Stand |
|---|---|---|
| 1 | Daten: Syncer melden, Tracker rechnet, ViewModel liefert den Zustand der Karte | fertig (1.1 bis 1.4), alles lokal committet, nicht gepusht; Prüfbefehl am Etappen-Ende grün |
| 2 | Karte: Aussehen, Bewegung, Texte, TalkBack, Messung | 2.1 und 2.2 fertig, lokal committet, nicht gepusht; aus 2.3 fehlen Messung und Handprüfung |

**Nächster Schritt:** Messung und Handprüfung aus 2.3, sobald ein Gerät oder Emulator benutzt werden darf. Danach Push und PR nach der Vorgabe im Auftrag.

**Stand Etappe 2** (Pfade ab `android/`):

- 2.1: `core/ui/.../FolderTicks.kt`, `FolderTicksTest.kt` (9 Tests, grün). Gezeichnet wird mit `drawWithCache` statt `drawBehind`, damit die Formen nicht je Bild neu entstehen; es bleibt ein einziges `Spacer`. Bewegte Werte werden nur beim Zeichnen gelesen. Für Tests: Das Licht läuft nur, wenn `autoAdvance` schon vor dem Wechsel auf `RUNNING` aus ist.
- 2.2: `feature/inbox/.../FirstFetchCardView.kt` mit `FirstFetchPlace` (sammelt den Flow, `Unfold`, letzter Inhalt beim Gehen), `CardPlace` (NONE, OPEN, DONE; mehr liest `InboxScreen` nicht) und `CardLook` (Namen, Farben, online). Die Ansage ist ein eigenes Element mit dem Test-Tag `FETCH_NEWS` (`"fetch-news"`); ihr Text wird je Anlass einmal festgehalten.
- Einbau in `InboxScreen.kt`: unter dem Banner, auf niedrigem Schirm als Listen-Element `"first-fetch"`. `Banner.FirstFetch`, `first_title` und `first_text` sind weg, Texte in sieben Sprachen sind da. `Banner.Offline` entfällt, solange die Karte offen ist.
- Tests der Karte: elf in `InboxScreenTest` (`card…`), auf Telefon, zwei Tablets und mit Schrift 200 %. Bilder: elf in `InboxShots` (`card…`, Dateien `karte-…`), nur mit der Umgebungsvariable `PRUDII_SHOTS=<Ordner>`. Damit das Licht im Bild steht, hält der Test die Uhr an, bevor das Konto läuft.
- Mit dem Mockup verglichen und behoben: Einzelne Zeilen waren niedriger als im Entwurf (jetzt volle Zeilenhöhe, `FullLines`). Bei Schrift 200 % blieb von „Danach: …“ nur der Anfang; jetzt rutscht es unter die Mailzahl.
- Geprüft: `testDebugUnitTest lintDebug assembleDebug assembleSchnell` grün.

Abweichungen Etappe 2:

- Aufgeklappt werden die Konten höchstens 45 % des Schirms hoch und scrollen dann in der Karte. Sonst verdeckten viele Konten die Liste. In der Liste (niedriger Schirm) gilt keine Grenze.
- Auf niedrigem Schirm kommt und geht die Karte ohne Bewegung, wie dort auch das Banner. Mit Bewegung müsste ein leeres Listen-Element stehen bleiben.
- „x Mails aus n Ordnern“ steht nur bei mehr als einem Ordner.
- Gegenüber dem Mockup nach den Texten in 2.2: „1.204 Mails geladen aus 11 Ordnern“ statt „1.204 Mails aus 11 Ordnern“, bei „wartet“ und „sucht Ordner“ kein Satz darunter, beim Fehler weder Ordnernummer noch Mailzahl, der Knopf ist 48 statt 40 dp hoch.
- Geht die Karte, ist sie beim nächsten ersten Abruf wieder zugeklappt.

In Bildern angesehen: Bei Schrift 200 % passt die Kopfzeile auf das Telefon, lange Namen enden dort früh mit „…“; 60 Ordner sind auf dem Telefon ein Balken. Noch auf einem Gerät zu prüfen: die Trefferfläche des Kopfes im Zustand `SEARCHING` (sichtbar etwa 42 dp hoch). Wird ein Ordner übersprungen, ohne fertig zu sein, behält der Strich seine alte Füllung, bis der neue Ordner sie überholt.

**Stand Etappe 1** (Pfade ab `android/`).

Commits (lokal, nicht gepusht): `feat(android): tell how far the first fetch of a folder is` (1.1), `feat(android): numbers for the first fetch from the database` (1.2), `feat(android): track how far the first fetch of each account is` (1.3), `feat(android): card state for the first fetch in the inbox model` (1.4). Grün geprüft: `:core:mail` (Imap/Gmail/Graph-Tests), `:core:data` FirstFetchQueriesTest, `:app` FirstFetchTrackerTest und MailCoreTest.

Abweichungen von den Schnittstellen oben:

- `FolderStep` steht in `core/data/.../data/FolderStep.kt`; Syncer-Parameter `onStep` ist der letzte; `AppSync` ruft jetzt mit `onTrouble = {}` und `onStep = tracker::step`.
- `FirstFetchFolder` steht in `core/data/.../db/FolderDao.kt` (Paket `data.db`). `done` ist `syncedUpTo IS NOT NULL AND backfillTo IS 0`.
- `FirstFetchTracker` ist `class` (öffentlich, nicht `internal`), weil `AccountSyncer` ihn im Konstruktor nimmt. Er hat einen dritten Konstruktorparameter `kindOf: (String) -> AccountKind?`, weil `consider` und `ended` die Kontoart für `countsForFirstFetch` brauchen. `consider` gilt nur beim ersten Eintrag eines Kontos als „neu“; ein schon eingetragenes Konto räumt die fertigen anderen nicht weg (sonst verschwand das erste Konto mitten im Wechsel).
- Der Merker `done` wird gesetzt, sobald in `states` alle Ordner fertig sind, in `ended` bei fertigen Ordnern oder `stuck`, und still in `consider`. Ist er gesetzt und das Konto eingetragen, ist die Phase `DONE`, auch wenn später ein Ordner wieder offen ist.
- `AccountSyncer` hat den letzten Parameter `firstFetches: FirstFetchTracker? = null`; `continueFirstFetch` liefert intern `Continuing(goesOn, stuck)`; `ended` läuft am Ende des `finally` von `fetch`.
- `AppSync.firstFetches: Flow<List<FirstFetch>>` und `AccountState.active` sind da. `consider` läuft in `startFetch` vor `fetchNow` und in `AccountSyncer.sync`.
- `FetchPhase`, `FirstFetch`, `CurrentFolder` stehen in `feature/inbox/.../FirstFetch.kt`.
- Tests: `FirstFetchTrackerTest` (app, braucht `@Config(application = Application::class)`), neuer Test in `MailCoreTest`, `FirstFetchQueriesTest` statt `AppDatabaseTest`.

1.4 fertig und getestet (Pfade ab `android/`): `feature/inbox/.../FirstFetchCard.kt` (Typ `FirstFetchCard`, `firstFetchCard(before, accounts)`, `CARD_LINGER_MILLIS`), `InboxHost.firstFetches` und `fetch(accountId)` in `InboxState.kt`, im `InboxViewModel` die Flows `cardAccounts` (privat), `firstFetchCard: StateFlow<FirstFetchCard?>` (`transformLatest`, 4000 ms nach `done`, Standard `WhileSubscribed(5_000)`) und `retryFetch(accountId)`; `InboxBridge` reicht `sync.firstFetches` und `sync.fetch` durch. Tests: `FirstFetchCardTest` (Logik, Hilfe `fetch(id, phase, mails)`), sechs neue in `InboxViewModelTest` (Karte und 4000 ms, Fehler bleibt, anderer Ordner und keine Wiederkehr, nur Konten der Ansicht, `state` unverändert bei neuen Zahlen, `retryFetch`), ein neuer in `InboxBridgeTest`; `FakeHost.firstFetches` ist ein `MutableStateFlow`, `fetch` schreibt `fetch <id>` in `calls`.

Abweichungen 1.4: Die Karte hängt nur an Posteingängen: `AllOf(INBOX)` (alle Konten) oder `Folder` mit Rolle INBOX (ein Konto), sonst null. Die „fertig“-Karte wird beim Ansichtswechsel nicht gemerkt: Wer bei laufendem Abruf den Ordner verlässt und nach dem Ende zurückkommt, sieht sie nicht (`before == null` und alle `DONE` ergibt null). Das ViewModel hält die Karte vor dem Wechsel in einem `private var card`. Geprüft: `./gradlew testDebugUnitTest lintDebug assembleDebug` grün (Etappe 1 am Ende).

Hinweis für Etappe 2: Der Tracker gibt höchstens zwei Werte je Sekunde. `FirstFetch.folders`/`foldersDone` sind 0 für POP3; „i von n“ rechnet die Karte als `min(foldersDone + 1, folders)`.

**Gefunden** (Zeilen vom Stand `120be287`, Pfade ab `android/`):

- Ordnerschleifen: `ImapSyncer.syncAccount` (`core/mail/.../imap/ImapSyncer.kt:102`), `GraphSyncer.syncAccount` (`core/mail/.../graph/GraphSyncer.kt:143`).
- Ein langer Abruf läuft in Teilen von 40 s (`AppSync.loadRest`, `app/.../AppSync.kt:957`). Dazwischen kommen andere Konten dran: Bei zwei großen Konten wechseln sich die Konten ab, das zweite wartet nicht bis zum Ende des ersten.
- Jeder Teil holt zuerst wieder den Posteingang, auch wenn dieser schon fertig ist. Daraus darf keine Anzeige „Posteingang“ werden.
- Läufe sind durch den Mutex in `SyncRunner.kt:45` getrennt. Innerhalb eines Laufs mit mehreren Konten arbeiten diese aber gleichzeitig (`SyncRunner.kt:100`).
- Welche Ordner zählen, steht in `AccountSyncer.continueFirstFetch` (`app/.../account/AccountSyncer.kt:299`).
- `FolderEntity`: Ein Ordner ist fertig, wenn `syncedUpTo` gesetzt und `backfillTo` 0 ist. Das gilt für IMAP, Microsoft und POP3.
- `AccountDao.mailCount` zählt bei Gmail eine Mail in zwei Ordnern doppelt.
- POP3 lädt beim ersten Mal die neuesten 200 Mails, nicht 90 Tage (`Pop3Syncer.kt`, `BATCH`).
- `AppSync.states` baut bei jeder Änderung den ganzen Zustand neu (`currentState()`). Für Zahlen, die sich ständig ändern, ist das der falsche Weg.
- Für das Auf- und Zuklappen gibt es `Unfold` und `UnfoldCaret` (`core/ui/.../Page.kt`). Beide achten schon auf reduzierte Bewegung.

## Entscheidungen

**Was ein erster Abruf ist.** An den Cursorn allein ist er nicht zu erkennen: Ein später angelegter Ordner oder eine neue UIDVALIDITY sieht genauso aus. Darum merkt sich die App je Konto, dass der erste Abruf vorbei ist (SharedPreferences `first-fetch`, String-Set `done`).

- Hat das Konto keinen Posteingang mit `syncedAt`, wird der Merker gelöscht. Das deckt neue Konten und einen Serverwechsel ab.
- Ist der Merker gesetzt, gibt es keine Karte.
- Fehlt der Merker und sind alle Ordner fertig, wird er still gesetzt. So sehen bestehende Nutzer nach dem Update keine Karte.
- Endet ein Lauf mit `Ok`, kam aber nicht weiter, obwohl noch Ordner offen sind, gilt der erste Abruf als vorbei. Sonst stünde die Karte wegen eines einzigen kaputten Ordners für immer da.

**Zahlen**

| Anzeige | Rechnung |
|---|---|
| n | alle auswählbaren Ordner des Kontos, bei Gmail ohne `ALL`, `STARRED`, `IMPORTANT` |
| i | fertige Ordner + 1, höchstens n |
| Mails geladen | Mails des Kontos in der Datenbank, bei Gmail jede `gmailId` einmal |
| IMAP, Gmail: x von y im Ordner | aus der vollen UID-Liste des Fensters, siehe 1.1 |
| Microsoft: im Ordner | keine Zahl, nur das laufende Licht |
| POP3 | nur Mails geladen: kein „Ordner i von n“, keine Striche |

**Zustände je Konto**

| Zustand | Wann |
|---|---|
| `SEARCHING` | ein Abruf läuft, noch keine Ordner in der Datenbank |
| `RUNNING` | ein Abruf läuft, Ordner sind da |
| `WAITING` | offen, läuft gerade nicht, letzter Ausgang ohne Störung |
| `FAILED` | offen, kein Abruf läuft oder wartet, letzter Ausgang ist eine Störung (`isTrouble`) |
| `DONE` | alle Ordner fertig, oder der erste Abruf gilt als vorbei |

- Zwischen zwei Teilen ist kurz kein Konto aktiv. Dann behält das zuletzt aktive seinen Zustand, solange es noch in `fetching` steht. Sonst flackert die Karte.
- Konten mit abgelehnter Anmeldung stehen nicht in der Karte, dafür gibt es das Banner.

**Wo und wann die Karte steht**

- Nur in Posteingängen (`role == INBOX`), mit den Konten dieser Ansicht.
- Sie ersetzt `Banner.FirstFetch`. `Banner.Offline` entfällt, solange die Karte ein offenes Konto zeigt. Andere Banner stehen darüber.
- Sind alle Konten `DONE`, bleibt sie 4000 ms und geht dann, auch aufgeklappt. Ein Fehler lässt sie stehen.
- War sie vor dem Ende nie zu sehen, erscheint sie auch nicht nur für „fertig“.

## Review Focus

| Was schiefgehen kann | Erwartet | Test in |
|---|---|---|
| Alltag: ein neuer Ordner auf dem Server oder eine neue UIDVALIDITY | keine Karte | 1.3 |
| Der Abruf geht nach 40 s im nächsten Teil weiter | i, n und x fallen nicht zurück, kein kurzes „Posteingang“ | 1.1, 1.3 |
| Zwei große Konten wechseln sich ab | genau ein Konto im Kopf, beide behalten ihren Stand | 1.3, 1.4 |
| Ein Ordner scheitert bei jedem Lauf | die Karte schließt sich trotzdem | 1.3 |
| Sehr viele Ordner auf einem schmalen Schirm | durchgehender Balken statt unsichtbarer Striche | 2.1 |

---

## Etappe 1: Daten

Nach dieser Etappe sieht die App aus wie vorher. `Banner.FirstFetch` bleibt bis Etappe 2.

### 1.1 Die Syncer melden den Ordner

**Dateien:** neu `core/data/.../data/FolderStep.kt`; ändern `ImapSyncer.kt`, `GraphSyncer.kt`; Tests `ImapSyncerTest.kt`, `GmailSyncTest.kt`, `GraphSyncerTest.kt`.

**Liefert:**

```kotlin
/** Where the first fetch of a folder stands. [loaded] and [total] are null if the server does not tell. */
data class FolderStep(val accountId: String, val folderId: Long, val loaded: Int? = null, val total: Int? = null)
```

Beide Syncer bekommen als letzten Parameter `onStep: (FolderStep) -> Unit = {}`. Vorhandene Aufrufe mit `onTrouble` als Lambda am Ende müssen dieses dann in die Klammer nehmen (`AppSync.kt:228` und `:231`, mehrere Tests).

- [ ] Tests schreiben und scheitern sehen:
  - IMAP, 250 Mails im Fenster: Schritte `(null, null)`, `(0, 250)`, `(100, 250)`, `(200, 250)`, `(250, 250)`.
  - IMAP, Abbruch nach 100, zweiter Lauf: Der erste Schritt mit Zahlen ist `(100, 250)`.
  - IMAP, Fortsetzung in einem anderen Ordner: kein Schritt für den schon fertigen Posteingang.
  - IMAP, eine Mail kommt zwischen `open` und der Suche an: Sie zählt weder in `loaded` noch in `total`.
  - Gmail: kein Schritt für `ALL`, `STARRED`, `IMPORTANT`.
  - Microsoft: je offenem Ordner genau ein Schritt ohne Zahlen, keiner für fertige Ordner.
- [ ] Umsetzen. Gemeldet wird nur, wenn der Ordner beim Start offen ist (`syncedUpTo == null || backfillTo != 0L`).
  - IMAP: ein Schritt ohne Zahlen am Anfang von `syncFolder`, einer nach der Suche und einer nach jedem gespeicherten Paket.
  - `uidsSince(windowStart())` liefert immer das ganze Fenster, erst der Filter `< below` macht daraus den Rest. Darum: `window` = Liste ohne UIDs über `syncedUpTo`, `total = window.size`, `loaded` = Anzahl in `window` ab `below`. Es braucht keine zweite Suche.
  - Microsoft: ein Schritt am Anfang von `syncOne`.
- [ ] Tests grün, Commit `feat(android): tell how far the first fetch of a folder is`.

### 1.2 Zahlen aus der Datenbank

**Dateien:** `core/data/.../db/FolderDao.kt`, `AccountDao.kt`, Test `AppDatabaseTest.kt`; `AccountSyncer.kt`.

**Liefert:**

```kotlin
data class FirstFetchFolder(val id: Long, val accountId: String, val name: String, val role: FolderRole, val done: Boolean, val syncedAt: Long?)
// FolderDao
fun firstFetchFolders(accountIds: Set<String>): Flow<List<FirstFetchFolder>>   // selectable = 1, nach id
// AccountDao
fun loadedMails(accountId: String): Flow<Int>   // COUNT(DISTINCT ifnull(gmailId, id))
// app, account/FirstFetch.kt
internal fun countsForFirstFetch(kind: AccountKind, role: FolderRole): Boolean
```

- [ ] Tests:
  - `done` ist falsch, wenn `syncedUpTo` oder `backfillTo` null ist oder `backfillTo` nicht 0. In SQL braucht es dafür `backfillTo IS 0`.
  - `loadedMails` zählt zwei Zeilen mit gleicher `gmailId` einmal und zwei Zeilen ohne `gmailId` zweimal.
- [ ] Umsetzen. `continueFirstFetch` benutzt ab jetzt `countsForFirstFetch`, damit es die Regel nur einmal gibt.
- [ ] Tests grün, Commit.

### 1.3 `FirstFetchTracker`

**Dateien:** neu `app/.../account/FirstFetchTracker.kt` und `FirstFetchTrackerTest.kt`; ändern `AccountSyncer.kt`, `AppSync.kt`; Test `MailCoreTest.kt`. Der Typ steht in `feature/inbox/.../FirstFetch.kt`.

**Liefert:**

```kotlin
// feature/inbox
enum class FetchPhase { SEARCHING, RUNNING, WAITING, FAILED, DONE }

data class FirstFetch(
    val accountId: String,
    val phase: FetchPhase,
    /** Folders that are finished, of [folders]. Both 0 for POP3 and while they are searched for. */
    val foldersDone: Int,
    val folders: Int,
    val mails: Int,
    /** The folder being loaded; null if none is known. */
    val folder: CurrentFolder?,
    val pop3: Boolean,
)

data class CurrentFolder(val name: String, val role: FolderRole, val loaded: Int?, val total: Int?)

// app
internal class FirstFetchTracker(private val db: AppDatabase, private val prefs: SharedPreferences) {
    suspend fun consider(accountId: String)              // gehört das Konto in die Karte?
    fun step(step: FolderStep)                           // von den Syncern, aus jedem Thread
    suspend fun ended(accountId: String, stuck: Boolean) // stuck: Ok, aber nicht weitergekommen
    fun states(app: Flow<AppState>): Flow<List<FirstFetch>>
}
```

**Verhalten:**

- `consider` setzt die Regeln aus „Was ein erster Abruf ist“ um. Mehrfache Aufrufe schaden nicht. Sind alle bisherigen Einträge `DONE`, räumt ein neues Konto sie vorher weg.
- Aufrufer von `consider`: der Job in `AppSync.startFetch` vor `fetchNow`, damit ein wartendes Konto sofort in der Karte steht, und `AccountSyncer.sync` für Abrufe im Hintergrund.
- `ended` wird im `finally` von `AccountSyncer.fetch` gerufen. `stuck` gilt, wenn `continueFirstFetch` an `!timeLimit && !gotFurther` endet.
- `step` merkt sich je Konto den letzten Schritt. Er gilt, bis ein neuer kommt oder der Ordner in der Datenbank fertig ist, also auch über Teile hinweg. Die Schritte liegen in einem `MutableStateFlow` und werden mit `update` geändert.
- „Aktiv“ heißt `run.running` und nicht nur `asked`: Dafür zählt `FetchCount.active > 0`. `AccountState` bekommt dazu `val active: Boolean = false`.
- `states` fragt die Datenbank nur für Konten des Trackers ab. Ist keins da, liefert er `emptyList()` ohne Abfrage.
- Höchstens zwei neue Werte je Sekunde: `conflate()` und danach `delay(500)` nach jedem `emit`. **Nicht `sample`:** Dessen Taktgeber endet nie und lässt `advanceUntilIdle` in den Tests hängen.

- [ ] Tests im Tracker:
  - Zwei Ordner fertig, einer offen: `foldersDone == 2`, `folders == 3`; der Schritt des offenen Ordners steht in `folder`.
  - Ein neuer Ordner nach dem Ende des ersten Abrufs: leere Liste. Ebenso nach `MailStore.startReload`.
  - Ein bestehendes Konto ohne Merker, alles fertig: leere Liste, der Merker ist gesetzt.
  - Nach `resetAccount` ist das Konto wieder im ersten Abruf.
  - `stuck` ergibt `DONE`, obwohl ein Ordner offen ist.
  - Zwischen zwei Teilen bleibt `RUNNING`.
  - Anmeldung abgelehnt: Das Konto fehlt in der Liste.
  - POP3: `folders == 0`, `folder == null`, `mails` zählt hoch.
- [ ] Test in `MailCoreTest` nach dem Muster von `aLongFirstFetchLetsTheOthersTakeTheirTurn`: Zwei Konten mit je 2000 Mails. Zu jeder Zeit höchstens ein `RUNNING`, `mails` und `foldersDone` jedes Kontos fallen nie, am Ende sind beide `DONE`.
- [ ] Umsetzen, in `AppSync` verdrahten: `onStep = tracker::step` in beiden Syncern, `val firstFetches = tracker.states(states)`.
- [ ] Tests grün, Commit.

### 1.4 Zustand der Karte im ViewModel

**Dateien:** `InboxState.kt` (`InboxHost`), `InboxViewModel.kt`, neu `FirstFetchCard.kt` (nur Logik) und `FirstFetchCardTest.kt`; `InboxBridge.kt`; Tests `InboxViewModelTest.kt`, `InboxBridgeTest.kt`, `TestInbox.kt`.

**Liefert:**

```kotlin
// InboxHost
val firstFetches: Flow<List<FirstFetch>> get() = flowOf(emptyList())
fun fetch(accountId: String) = Unit   // InboxBridge: sync.fetch(accountId)

/** What the card says. [head]: the account in its first line. */
data class FirstFetchCard(val accounts: List<FirstFetch>, val head: FirstFetch, val next: String?, val done: Boolean) {
    val mails: Int get() = accounts.sumOf { it.mails }
}

internal fun firstFetchCard(before: FirstFetchCard?, accounts: List<FirstFetch>): FirstFetchCard?

// InboxViewModel
val firstFetchCard: StateFlow<FirstFetchCard?>
fun retryFetch(accountId: String)
```

- `head`: Das bisherige Konto bleibt, solange es `SEARCHING` oder `RUNNING` ist. Sonst gilt das erste in der Reihenfolge `SEARCHING`/`RUNNING`, `FAILED`, `WAITING`, `DONE`, bei Gleichstand die Reihenfolge der Konten.
- `next`: die ID des ersten anderen Kontos in `WAITING`, sonst null.
- `before == null` und alle `DONE`: Ergebnis null.
- Das ViewModel filtert auf die Konten der Ansicht und liefert außerhalb der Posteingänge null. Bei `done` wartet es 4000 ms und liefert dann null (`transformLatest`).
- Ein Wechsel der Ansicht zeigt die „fertig“-Karte nicht noch einmal.
- Die Karte steht bewusst **nicht** im `InboxState`: Sonst zeichnet jede neue Zahl Kopfzeile, Chips und Liste neu.

- [ ] Tests: Reihenfolge von `head`, kein Wechsel des Kopfes bei zwei gleichzeitig aktiven Konten, `next`, 3999 ms noch da und 4000 ms weg, Fehler bleibt stehen, Ordner-Ansicht ohne Karte, `state` liefert keinen neuen Wert, wenn sich nur `mails` ändert.
- [ ] Umsetzen, Tests grün, Commit.
- [ ] Prüfbefehl am Etappen-Ende, dann „Stand“ ergänzen (Abweichungen von den Schnittstellen oben!), Commit. Nicht pushen.

---

## Etappe 2: Karte

**Benutzt aus Etappe 1:** `InboxViewModel.firstFetchCard: StateFlow<FirstFetchCard?>`, `retryFetch(accountId)`, `FirstFetch`, `CurrentFolder`, `FetchPhase` (Schnittstellen in 1.3 und 1.4).

### 2.1 Die Striche

**Dateien:** neu `core/ui/.../FolderTicks.kt`, Test `FolderTicksTest.kt`.

```kotlin
/** One tick for each folder. [part]: how much of the current one is there; null: the light runs. */
@Composable
fun FolderTicks(done: Int, count: Int, part: Float?, phase: TickPhase, color: Color, modifier: Modifier = Modifier)
enum class TickPhase { STILL, RUNNING, FAILED }

/** Null: too narrow for ticks, so one bar is drawn. */
internal fun tickWidth(width: Float, count: Int, gap: Float, least: Float): Float?
```

- Höhe 6 dp, Abstand 2 dp, Radius außen 3 dp und innen 2 dp. Grund: `onSurface` mit 10 % (dunkel 14 %).
- Fertige Striche haben die Kontofarbe, bei `FAILED` ist der aktuelle Strich `error`.
- `part` füllt den aktuellen Strich, `tween(200, easing = PrudiiMotion.Out)`. Wechselt der Ordner, beginnt der neue Strich ohne Bewegung bei 0. Die Füllung läuft nie rückwärts.
- `part == null` und `RUNNING`: Das Licht läuft im aktuellen Strich, 60 % breit, mit der gemeinsamen Uhr `lightAt`, damit es im Takt der Linie darüber bleibt.
- Wäre ein Strich schmaler als 4 dp: ein durchgehender Balken, gefüllt bis `(done + (part ?: 0)) / count`. Ohne `part` läuft das Licht im Rest des Balkens.
- Reduzierte Bewegung: keine Füll-Bewegung. Statt des Lichts steht der Strich mit 50 % Deckkraft, wie bei `SyncEdge`.
- **Gegen Ruckeln:** ein einziges `Spacer` mit `drawBehind` für alle Striche. Bewegte Werte werden nur beim Zeichnen gelesen. Die Bilder-Schleife läuft nur, solange das Licht zu sehen ist.

- [x] Tests: `tickWidth` für 11 und 200 Ordner bei 300 dp; ein `count` von 0 stürzt nicht ab; nach dem Ordnerwechsel ist die Füllung sofort 0; bei `STILL` fordert nichts neue Bilder an.
- [x] Umsetzen, Tests grün, Commit.

### 2.2 Karte, Texte und TalkBack

**Dateien:** neu `feature/inbox/.../FirstFetchCardView.kt`; ändern `InboxScreen.kt`, `InboxBanner.kt`, `InboxState.kt`, `InboxStates.kt`, `strings.xml` in sieben Sprachen; Tests `InboxScreenTest.kt`, `InboxViewModelTest.kt`, `InboxShots.kt`.

**Aussehen:** `surfaceVariant`, Radius 20 dp, außen 12 dp (links, rechts, oben), innen 16 dp waagerecht und 13 dp senkrecht. Zeilenabstand 8 dp. Farben, Schrift und Icons kommen aus dem Theme. Zahlen mit `tnum` und `NumberFormat` der Sprache.

| Zustand | Zeile 1 | darunter |
|---|---|---|
| `SEARCHING` | Punkt, Konto, „sucht Ordner“, Pfeil | nichts |
| `RUNNING` | Punkt, Konto, „Ordner i von n“, Pfeil | Striche; „x Mails geladen“, rechts „Danach: Konto“ oder der Ordnername |
| `RUNNING`, POP3 | Punkt, Konto, Pfeil | „x Mails geladen“ |
| `WAITING` | Punkt, Konto, „wartet“, Pfeil | Striche ohne Licht, wenn Ordner bekannt sind |
| `FAILED` | Warnung (`error`), „Konto unterbrochen“, Pfeil | Striche; „Antippen und erneut versuchen.“ |
| fertig | Haken (`signal`), „x Mails geladen“, Pfeil | nichts |
| aufgeklappt, nicht fertig | „Erster Abruf“, Pfeil | je Konto ein Block |

- Darunter steht immer der 90-Tage-Hinweis in `textFaint`.
- Block je Konto: Punkt, Name, Zustand rechts, Striche, Zeile „x Mails geladen“ und „Gerade: Ordner, a von b“. Zwischen den Blöcken eine Linie in `outlineVariant`. Bei `FAILED` steht der Knopf „Erneut versuchen“ (`errorContainer`, mindestens 48 dp hoch) und ruft `retryFetch`.
- Den Grund „Keine Verbindung“ nennt die Karte nur, wenn `online` falsch ist. Sonst steht dort nur „unterbrochen“.
- Ordner mit fester Rolle heißen wie in der Seitenleiste (`FolderRole.word()`). Lange Namen werden mit „…“ gekürzt, Zahlen nie.

**Texte** (de / en, die übrigen fünf Sprachen im Ton der vorhandenen Texte; Mailzahlen als `plurals`):

| Schlüssel | de | en |
|---|---|---|
| `fetch_title` | Erster Abruf | First sync |
| `fetch_searching` | sucht Ordner | finding folders |
| `fetch_folder` | Ordner %1$d von %2$d | Folder %1$d of %2$d |
| `fetch_mails` (plurals) | %1$s Mail geladen / %1$s Mails geladen | %1$s mail loaded / %1$s mails loaded |
| `fetch_mails_folders` | %1$s aus %2$d Ordnern | %1$s from %2$d folders |
| `fetch_next` | Danach: %1$s | Next: %1$s |
| `fetch_now_in` | Gerade: %1$s | Now: %1$s |
| `fetch_now_in_part` | Gerade: %1$s, %2$s von %3$s | Now: %1$s, %2$s of %3$s |
| `fetch_waiting` | wartet | waiting |
| `fetch_done` | fertig | done |
| `fetch_stopped` | unterbrochen | interrupted |
| `fetch_stopped_title` | %1$s unterbrochen | %1$s interrupted |
| `fetch_stopped_text` | Antippen und erneut versuchen. | Tap to try again. |
| `fetch_stopped_offline` | Keine Verbindung. | No connection. |
| `fetch_stopped_kept` | Die geladenen Mails bleiben da. | The loaded mails stay here. |
| `fetch_window` | Prudii lädt nur die letzten 90 Tage. Ältere Mails bleiben auf dem Server, du lädst sie am Ende der Liste nach. | Prudii only loads the last 90 days. Older mails stay on the server; load them at the end of the list. |
| `fetch_window_done` | Das sind die letzten 90 Tage. Ältere Mails lädst du am Ende der Liste nach. | These are the last 90 days. Load older mails at the end of the list. |
| `fetch_window_pop3` | Prudii lädt nur die neuesten Mails. Ältere lädst du am Ende der Liste nach. | Prudii only loads the newest mails. Load older ones at the end of the list. |

`fetch_mails_folders` bekommt als `%1$s` den fertigen Text aus `fetch_mails`. `fetch_window_pop3` gilt, wenn nur POP3-Konten in der Karte stehen. Für den Knopf reicht `offline_retry`. `first_title` und `first_text` entfallen.

**Bewegung:**

- Karte kommt und geht mit `Unfold(card != null)`, beim Gehen mit dem letzten Inhalt. `Unfold` federt mit `PrudiiMotion.room`, das ist etwa ein Fünftel einer Sekunde.
- Aufklappen: ein `Unfold(open)` für die Blöcke und ein `Unfold(!open)` für Striche und Unterzeile des Kopfes. So springt die Höhe nicht. Pfeil: `UnfoldCaret`.
- Zahlen und Texte wechseln ohne Bewegung. `animateContentSize` wird nicht benutzt.
- Im `PullToRefreshBox`, in Zeilen und in der Linie ändert sich nichts.

**Einbau:**

- `InboxScreen`: unter `SyncEdge` nach dem Banner. Bei niedrigem Schirm (`fixedBanner == false`) als eigenes Listen-Element mit dem festen Schlüssel `"first-fetch"`, nach dem Banner. `KeepTheTop` bekommt diesen Schlüssel, wenn kein Banner da ist.
- Den Flow sammelt nur die Karte selbst. `InboxScreen` liest für den Einbau in die Liste nur ein Boolean „Karte da“ (`map` und `distinctUntilChanged`).
- `open` liegt in `rememberSaveable` in `InboxScreen`, damit Drehen und Scrollen es behalten.
- `Banner.FirstFetch` entfällt samt Aufrufern. `InboxState.firstFetch` bleibt für Statuszeile und Platzhalter-Zeilen. `Banner.Offline` entfällt, solange „Karte da“ und nicht `done` gilt; das entscheidet `InboxScreen`.

**TalkBack:**

- Der Kopf ist ein Knopf und liest seine Zeilen als einen Satz. Er hat die Aktionen `expand` und `collapse`.
- Die Striche sind stumm (`clearAndSetSemantics {}`). Kein `progressBarRangeInfo`: TalkBack würde daraus Prozente machen.
- Zahlen sind keine Live-Region, sonst redet TalkBack ununterbrochen. Nur `FAILED` und „fertig“ werden einmal angesagt, über ein eigenes Element neben dem Knopf mit `LiveRegionMode.Polite`. Den Beginn sagt schon die Statuszeile an.

- [x] Tests in `InboxScreenTest`: jede Zeile der Zustandstabelle; Aufklappen und Zuklappen; „Erneut versuchen“ ruft `fetch a`; kein Text mit „%“; POP3 ohne „Ordner“ und mit eigenem Hinweis; niedriger Schirm und Schrift 200 % haben die Karte in der Liste; offline ohne zweites Banner; eine Änderung der Mailzahl löst keine Ansage aus.
- [x] `FakeHost` bekommt dafür `firstFetches` als `MutableStateFlow` und hält `fetch` in `calls` fest.
- [x] Umsetzen, Tests grün, Commit.
- [x] Bilder in `InboxShots`: läuft zu, läuft offen, zweites Konto, Fehler offen, fertig, 60 Ordner, Schrift 200 %. Größen und hell/dunkel kommen aus dem vorhandenen Satz. Bilder ansehen und mit dem Mockup vergleichen, Abweichungen beheben, Commit.

### 2.3 Messen und abschließen

- [ ] Im Emulator mit dem Testserver (`docs/android/testapp.md`) ein IMAP-Konto mit mindestens 5000 Mails und 20 Ordnern zum ersten Mal abrufen. Dabei scrollen und die Karte mehrmals auf- und zuklappen.
- [ ] `adb shell dumpsys gfxinfo <paket> reset`, 30 s bedienen, `dumpsys gfxinfo <paket>` lesen. Dasselbe mit dem Stand vor Etappe 2 (`git worktree`). Der Anteil ruckelnder Bilder darf mit Karte nicht höher sein. Ist er höher, zuerst mit dem Layout Inspector prüfen, ob `MailList` bei neuen Zahlen neu zusammengesetzt wird. Beide Werte in den „Stand“ schreiben.
- [ ] Von Hand prüfen: App während des Abrufs verlassen und zurückkehren, Netz trennen und „Erneut versuchen“, Animationen im System aus, TalkBack an, Gerät drehen. Was nicht geprüft werden konnte, steht im „Stand“.
- [ ] Prüfbefehl am Etappen-Ende, „Stand“ ergänzen, Commit. Push und PR nach der Vorgabe im Auftrag.
