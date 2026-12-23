# Etappe 4: Abgleich für Outlook und POP3 – Bauplan

> **Für Worker:** PFLICHT: Skill `superpowers:subagent-driven-development`, eine Aufgabe nach der anderen, je Aufgabe ein frischer Teil-Agent. Haken (`- [ ]`) zeigen den Stand. Lies nur deinen Worker-Abschnitt, die Abschnitte 1 bis 5 und den „Stand“ am Ende.

**Ziel:** Outlook- und POP3-Konten zeigen ihre Mails in der Mailliste, gleichen sie ab und können dieselben Aktionen wie IMAP, soweit ihr Protokoll es erlaubt.

**Aufbau:** Beide Kontoarten bekommen einen Syncer und Aktionen hinter denselben Schnittstellen wie IMAP. Outlook läuft über Microsoft Graph mit Delta-Abfragen. POP3 speichert jede Mail erst als Quelldatei auf dem Gerät und führt Ordner und Aktionen nur dort. Datenbank, Aktionsschlange und Oberfläche bleiben gemeinsam.

**Technik:** wie Etappe 3 (Room 2.8.5, OkHttp 5.5.1, Angus Mail 2.0.5). Keine neue Abhängigkeit in der App.

**Grundlage:** `docs/android/plan.md`, „Etappe 4“, und die Regeln in 4.3.

---

## 1. Was der Besitzer liefert

**Zum Bauen und Prüfen nichts.** Er muss kein Konto neu anmelden und kein Passwort eingeben. Die Rechte der bestehenden Outlook-Anmeldung (`GRAPH_SCOPES`) reichen schon für Lesen, Ändern und Verschieben.

| Worker | Aufgaben | Braucht vom Besitzer |
|---|---|---|
| **4A** Grundlage | 1 bis 3 | nichts |
| **4B** Outlook | 4 bis 6 | nichts |
| **4C** POP3 | 7 bis 10 | nichts |
| **4D** App und Oberfläche | 11 bis 13 | nichts (Vorgaben: siehe offene Fragen) |
| **4E** Gerätetest | 14 und 15 | nichts, läuft im Emulator |

**Später, nicht Teil dieser Etappe:** der Probelauf mit echten Konten (Outlook.com, Microsoft 365 falls vorhanden, POP3), je 24 h auf Handy und Tablet zugleich. Er gehört zur Abnahme in `plan.md` und bleibt bis dahin offen.

## 2. Regeln für alle Aufgaben

- Pfade: `DATA` = `android/core/data/src/main/kotlin/com/prudii/mail/data`, `MAIL` = `android/core/mail/src/main/kotlin/com/prudii/mail/mail`, `SYNC` = `android/core/sync/src/main/kotlin/com/prudii/mail/sync`, `APP` = `android/app/src/main/kotlin/com/prudii/mail`, `PROTO` = `APP/proto`, `INBOX` = `android/feature/inbox/src/main/kotlin/com/prudii/mail/inbox`. Tests liegen im selben Paket unter `src/test`.
- Module hängen nur in dieser Richtung ab: `app → feature/inbox → core/sync → core/mail → core/data`. `app` und `feature/inbox` nutzen dazu `core/ui`.
- `minSdk 29`, `targetSdk 36`, `compileSdk 37`, JDK-Ziel 17. Versionen nur in `android/gradle/libs.versions.toml`.
- **Vorhandene Konten werden nie gelöscht.** App-ID, Signatur, Keystore-Schlüssel und die Einstellungen `proto-accounts` bleiben. Nie `adb uninstall`, nie `pm clear`, nie „Daten löschen“ bei `com.prudii.mail.debug`. Nur `com.prudii.mail.debug.lokal` darf entfernt werden.
- Die Datenbank wird nie stillschweigend neu angelegt: kein `fallbackToDestructiveMigration`.
- Wartende Aktionen werden nie still gelöscht. Was nicht mehr geht, wird `FAILED` und steht in der Liste der Fehlschläge.
- Betreffs, Adressen, Ordnernamen, Graph-Links, UIDLs und Mailinhalte stehen nie im Log und nie in Exceptions; `toString()` neuer Datenklassen mit solchen Feldern gibt `…(redacted)` zurück. Neue Logwörter in `SyncWord.all` eintragen.
- **Das Repo ist öffentlich:** keine Adressen, keine Kontodaten, keine Beschreibung von Sicherheitsschwächen, auch nicht in Commits oder im „Stand“. Solche Befunde gehen nur an den Koordinator.
- Neue Texte in 7 Sprachen: `values` (en), `values-de`, `-es`, `-fr`, `-pt`, `-ru`, `-zh`. Begriffe aus `src/locales/*.json` übernehmen (POP3: Block `pop3`). Der Kontobildschirm bleibt deutsch, wo er es heute ist.
- Test zuerst: jeden neuen Test einmal rot sehen. Prüfung am Ende jeder Aufgabe in `android/`: `./gradlew testDebugUnitTest lintDebug`. Erwartet: `BUILD SUCCESSFUL`.
- Je Aufgabe mindestens ein lokaler Commit, ohne Co-Authored-By-Zeile. Kein Push.
- Modell: Sonnet mit medium. Ausnahmen stehen beim Worker.

## 3. Was schon geklärt ist

Nicht noch einmal suchen.

**Microsoft Graph (öffentliche Doku, 22.12.2026):**
- `GET /me/mailFolders/{id}/messages/delta` kennt `$select`, `$top`, als Filter nur `receivedDateTime ge|gt`, als Sortierung nur `receivedDateTime desc`. **Mit Filter kommen höchstens 5.000 Mails.** Seitengröße über `Prefer: odata.maxpagesize=…`. Die Parameter stecken danach in `nextLink` und `deltaLink`.
- `@removed` heißt „gelöscht **oder** in einen anderen Ordner verschoben“. Gemeldet wird es auch für Mails außerhalb des Filters.
- `Prefer: IdType="ImmutableId"` muss bei jeder Anfrage stehen. Dann bleibt die ID beim Verschieben im Postfach gleich. IDs unterscheiden Groß- und Kleinschreibung.
- Feste Ordnernamen wie `inbox`, `archive`, `deleteditems`, `sentitems`, `drafts`, `junkemail` gelten in jeder Sprache. `archive` kann fehlen (404). Unterordner liefert nur `childFolders`.
- Erfahrung vom Desktop: `$deltaToken=latest` wird bei großen Ordnern nicht fertig. Ein Delta-Link behält sein `$select`. Der bisher gespeicherte Link (Prefs `graph-state`) liefert darum nur IDs und wird **nicht** weiterbenutzt.
- Nicht belegt, erst im Probelauf prüfbar: der Delta-Link nach einer bei 5.000 gekappten Runde; Stern-Änderungen an Mails vor dem Filterdatum.

**POP3:** Das Protokoll kennt weder Ordner noch gelesen/ungelesen noch Sterne. Mailnummern gelten nur in einer Sitzung, die UIDL darüber hinaus. `DELE` wirkt erst mit `QUIT`; ohne `QUIT` verwirft der Server alle Löschungen.

**Vorhandener Code:**
- `OkHttpGraphClient` liest höchstens 1 MiB und folgt Links nur zum eigenen Host. `OutlookProbe` erneuert die Anmeldung einmal und rechnet `Retry-After` um (Standard 60 s, erlaubt 0 bis 3.600 s): Verhalten übernehmen.
- `Pop3Wire`: Zeile bis 2.048 Byte, Antwort bis 16 MiB, höchstens 100.000 UIDLs. `RETR`, `TOP`, `LIST` und `DELE` fehlen. `Pop3StateStore` hält Wartezeiten (Verdopplung bis 60 min, `LOGIN-DELAY` plus 5 s): bleibt.
- `MailStore.putPage` sucht nur über (Ordner, `remoteId`); `putFolders` mit leerer Liste löscht heute alle Ordner ohne wartende Aktion; `reconcile`, `inRange` und `lowestUid` rechnen mit Zahlen und sind nur für IMAP.
- `PendingOpRunner` nimmt die Zeile nach `Done` einer Verschiebung weg (`dropMail`); bei IMAP bringt sie der nächste Abgleich zurück, bei POP3 wäre sie verloren.
- `AccountSyncer` verzweigt über `isImap()`; `MailCore` kennt nur `ImapSyncer`; `InboxStates.kt:55-100` nimmt Konten mit `countOnly` aus Status und „Ältere laden“ heraus.
- Datenbank-Version 1, Schema in `android/core/data/schemas`. `room-testing` ist schon eingebunden.

## 4. Entscheidungen

**Gemeinsam**
1. **Schema 2** mit echter `Migration(1, 2)`: `folders.syncLink TEXT NULL`, `folders.reloadSince INTEGER NULL`, `mails.seenAt INTEGER NULL`, Index (`accountId`, `remoteId`) auf `mails`, Tabelle `pop3_mails`.
2. **Eine Schnittstelle für alle Syncer** (`MailboxSyncer`). `MailCore` und `AccountSyncer` wählen nach Kontoart. `OlderResult.NEEDS_LOGIN` ersetzt die Sonderbehandlung von `ImapLoginException`.
3. **Fortschritt:** Bei Outlook und POP3 ist `syncedUpTo` nach der ersten gespeicherten Seite 1, `backfillTo` bis zum Ende der ersten Runde 1, danach 0. „Es ging voran“ heißt: `syncedUpTo`, `backfillTo` oder `syncLink` hat sich geändert, oder die Zahl offener POP3-Mails ist gesunken.
4. **Verschieben ohne Lücke:** `ActionResult.Moved(remoteId)` sagt der Schlange, dass die Mail im Ziel unter dieser ID liegt. Sie setzt die Zeile selbst um.
5. **Serverpause:** `ActionResult.Pause(notBeforeMillis)` beendet den Lauf, die Aktion wartet ohne Fehlversuch weiter. Die Pause landet im `SyncPauseStore`. Fällt ein Abruf in die Pause, stellt der Planer genau einen Wecker auf ihr Ende.
6. Aktionen werden wie bei IMAP nach 10 abgelehnten Versuchen `FAILED`, nie gelöscht. Der Desktop verwirft sie; das wird nicht übernommen.

**Outlook**
7. **Fenster 90 Tage**, neueste zuerst. Seite 25 Mails mit Inhalt, Antwort höchstens 16 MiB; ist sie größer, derselbe Link mit Seitengröße 1 und 32 MiB. Ist auch das zu groß, gilt der Ordner in diesem Lauf als fehlgeschlagen, die anderen laufen weiter.
8. **Eine Mail ist eine Zeile je Konto:** gesucht wird über (`accountId`, `remoteId`) über alle Ordner. Wandert die Mail, wandert die Zeile samt wartenden Aktionen.
9. **`@removed`:** Liegt die Zeile schon in einem anderen Ordner, wird es übergangen. Sonst fragt der Syncer den Server nach `parentFolderId`: gefunden → Zeile umsetzen, 404 → löschen; wartende Aktionen werden dabei `FAILED/NOT_FOUND`. Jeder andere Fehler: Seite nicht speichern, Link bleibt.
10. **410:** Link weg, `reloadSince = jetzt`, neue volle Runde. Danach werden nur Zeilen mit älterem `seenAt` wie in 9 nachgefragt. IDs bleiben gültig, darum bleiben Aktionen an ihrer Mail.
11. **Gezählt** werden nur neu angelegte, ungelesene Mails im Posteingang, die noch nicht gemeldet sind (`mails.unannounced`, Schema 3; bleibt über abgebrochene Läufe erhalten, unabhängig von der Geräteuhr). Verschobene Mails zählen nicht. Die erste Runde und eine Runde nach 410 legen ihre Mails als gemeldet an (Zähler 0). Gemeldet wird beim Ende des Laufs, sonst bleibt die Marke für den nächsten.
12. **Ordner:** `path` = Graph-Ordner-ID, Rollen über die festen Namen. Ausgeblendet: Postausgang, Aufgezeichnete Unterhaltungen, Synchronisierungsprobleme (drei Unterordner eingeschlossen), Suchordner. Posteingang immer zuerst; andere nur, wenn Anzahl oder Ungelesene sich änderten, die Runde offen ist oder die letzte Prüfung über 60 min her ist.
13. **Ältere laden:** 200 Mails über `messages` mit `receivedDateTime le <Untergrenze>`, doppelte über die ID übersprungen. Die Untergrenze ist `folders.olderBound` (Schema 3): Nur die erste Runde und „Ältere laden“ senken sie, nie eine hineinverschobene Mail; ohne Wert (Ordner von vor Schema 3) gilt die älteste gespeicherte Mail. Das deckt auch mehr als 5.000 Mails in 90 Tagen ab.
14. **Endgültig löschen** ist `DELETE`, wie am Desktop.

**POP3**
15. **Quelle zuerst:** `RETR` → `files/pop3/<konto>/<uuid>.eml.tmp` → `fsync` → umbenennen → Ordner-`fsync` → Datenbank. Erst danach gilt eine Mail als gespeichert. `mails.remoteId` = diese UUID.
16. **Erster Abruf:** die neuesten 200 nach Mailnummer, der Rest wird nur vorgemerkt (`OLDER`). „Ältere laden“ holt je 200. Abgebrochene Abrufe laufen bei der nächsten offenen Mail weiter.
17. **Drei Ordner nur auf dem Gerät:** Posteingang, Archiv, Papierkorb. Aktionen laufen ohne Netz durch dieselbe Schlange, „Rückgängig“ bleibt gleich. Neue Mails sind ungelesen; die vom ersten Abruf und von „Ältere laden“ lösen keine Meldung aus.
18. **Vom Server verschwunden:** Mail bleibt lokal.
19. **Alle UIDL neu** (keine bekannte mehr auf dem Server): `TOP n 0` (sonst `RETR`) und Zuordnung über Message-ID **und** Datum an Mails, deren alte UIDL fehlt, auch an endgültig gelöschte. Ohne Message-ID entscheidet der sha256-Wert nach `RETR`. Bei mehreren Treffern gilt ebenfalls sha256. Ist nichts eindeutig, wird die Mail neu gespeichert: lieber einmal doppelt als eine verloren.
20. **`DELE` nur, wenn alles stimmt:** Regel eingeschaltet, Quelldatei vorhanden und vollständig, Datenbankeintrag geschrieben, Mailnummer in dieser Sitzung eindeutig. Neu zugeordnete Mails (19) werden vorher noch einmal geholt und Byte für Byte verglichen. Jeder Fehler beendet die Sitzung ohne `QUIT`.
21. **Regeln wie am Desktop:** auf dem Server lassen (Standard), nach dem Abruf löschen, nach N Tagen löschen; dazu „Endgültig gelöschte Mails auch auf dem Server löschen“ (Standard aus). Alte Kontodaten ohne das Feld lesen sich als Standard.
22. **Größe:** Mails über 100 MiB werden nicht geholt. Sie stehen mit Kopfzeilen in der Liste, bleiben immer auf dem Server und halten den Abruf nicht auf.
23. **Server oder Benutzer geändert:** Bei POP3 bleiben alle lokalen Mails, nur die UIDL-Zuordnung wird vergessen (kein `resetAccount`). Entfernt der Nutzer das Konto, gehen auch die Quelldateien.

**Schnittstellen:**
```kotlin
// DATA/MailSyncer.kt
enum class OlderResult { LOADED, NONE_LEFT, FAILED, NEEDS_LOGIN }
interface MailboxSyncer : MailSyncer {
    /** A folder the user has just opened. */
    suspend fun syncFolder(accountId: String, folderId: Long): SyncResult
    suspend fun loadOlder(accountId: String, folderId: Long): OlderResult
}

// MAIL/RemoteActions.kt, new cases of ActionResult
/** The mail is in the target folder now, under this id. */
data class Moved(val remoteId: String) : ActionResult
/** The server asks for a break; ends the run, no attempt counted. */
data class Pause(val notBeforeMillis: Long) : ActionResult

// SYNC/PendingOpRunner.kt
data class PendingResult(val done: Int, val waiting: Int, val failed: Int, val needsLogin: Boolean, val notBefore: Long? = null)
```

### Worauf Prüfer besonders achten

1. Das Netz oder die App bricht mitten in einem POP3-Abruf ab → keine halbe Mail, keine doppelte, nichts auf dem Server gelöscht (Aufgaben 8 bis 10).
2. Eine Outlook-Mail wird am PC verschoben, während auf dem Gerät eine Aktion für sie wartet → Mail einmal da, Aktion wirkt (Aufgaben 5, 6).
3. Verschieben kam beim Server an, die Antwort nicht → die Wiederholung verschiebt nicht noch einmal und meldet keinen Fehler (Aufgabe 6).
4. Zwei verschiedene POP3-Mails haben dieselbe oder keine Message-ID (Newsletter, Geräte) → beide bleiben (Aufgabe 9).
5. Update von einer App mit Schema 1 und wartenden Aktionen → alles noch da (Aufgabe 1).

## 5. Ablauf, Push und PR

- Die Worker 4A bis 4E arbeiten nacheinander auf `sLuCHaa/android-plan`. Die Übergabe läuft über lokale Commits und den „Stand“. Jeder Worker lässt am Ende seinen Teil von einem frischen Teil-Agenten prüfen.
- 4A bis 4D laufen auf jedem Rechner. 4E braucht den Rechner mit dem Emulator. Bei einem Rechnerwechsel muss der Koordinator vorher einen Push freigeben.
- Bis Aufgabe 11 bleibt das sichtbare Verhalten für Outlook und POP3 unverändert (nur zählen). Jeder Zwischenstand ist lauffähig.
- Ob Etappe 1 bis 4 als ein PR gehen, entscheidet der Koordinator. Danach `gh pr merge --auto --merge` und eine Wache, kein Warten auf die CI.

---

# Worker 4A: Grundlage

`ART: bau`, Sonnet, medium. Aufgaben 1 bis 3.

### Aufgabe 1: Schema 2

**Dateien:** Ändern: `DATA/db/{AppDatabase,FolderEntity,MailEntity,MailDao,FolderDao}.kt`, `DATA/MailStore.kt`. Neu: `DATA/db/{Pop3MailEntity,Pop3MailDao}.kt`, `android/core/data/schemas/…/2.json`, Test `MigrationTest`.

**Liefert:**
```kotlin
enum class Pop3State { OPEN, OLDER, STORED, DELETED, TOO_LARGE }

/** One mail of a POP3 mailbox. DELETED stays as a marker so the mail never comes back. */
@Entity(tableName = "pop3_mails") // unique (accountId, uidl), index mailId; accountId → accounts, CASCADE; no foreign key on mailId
data class Pop3MailEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: String, val uidl: String?, val mailId: Long?, val messageId: String?, val date: Long?,
    val source: String?, val sha256: String?, val state: Pop3State,
    /** From the first fetch or "load older": no notification. */ val quiet: Boolean,
    /** Assigned again after new UIDLs: compare before DELE. */ val matched: Boolean,
    val fetchedAt: Long?)

// AppDatabase
val MIGRATION_1_2: Migration

// MailStore
/** Finds rows by (accountId, remoteId) in any folder and moves them here. Writes the folder's syncLink, syncedUpTo and backfillTo in the same transaction. Returns created ids. */
suspend fun putAccountPage(folder: FolderEntity, mails: List<NewMail>, seenAt: Long): List<Long>
suspend fun moveMail(mailId: Long, folderId: Long, remoteId: String)
/** Waiting actions become FAILED/NOT_FOUND, then the row goes. */
suspend fun removeMail(mailId: Long)
```

- [ ] Fehlschlagende Tests schreiben:
  - `migrationKeepsEverything` (`MigrationTestHelper`): Version 1 mit 1 Konto, 2 Ordnern, 3 Mails samt Text, 1 wartenden und 1 fehlgeschlagenen Aktion → nach 2 alle Werte gleich, neue Spalten `NULL`, `pop3_mails` leer.
  - `openDatabaseMigrates`: `openDatabase` öffnet eine Datei der Version 1 ohne Fehler.
  - `putAccountPageMovesRow`: Mail mit ID `A` in Ordner 1, Seite von Ordner 2 enthält `A` → eine Zeile, gleiche `id`, Ordner 2, wartende Aktion noch da, Rückgabe leer.
  - `putAccountPageIsCaseSensitive`: `Ab` und `aB` → zwei Zeilen.
  - `putAccountPageKeepsWaitingFlags`: wartende Aktion „gelesen“, Server sagt ungelesen → Zeile bleibt gelesen (wie bei `putPage`).
  - `linkAndPageTogether`: `SQLiteFullException` beim Speichern → alter `syncLink`, keine Mail.
  - `emptyFolderListChangesNothing`: `putFolders(konto, emptyList())` → Ordner bleiben.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:data:testDebugUnitTest --tests '*MigrationTest' --tests '*MailStoreTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün, `2.json` ist im Commit. Commit: `feat(android): database version 2`

### Aufgabe 2: Eine Schnittstelle für alle Syncer

**Dateien:** Ändern: `DATA/MailSyncer.kt`, `MAIL/imap/ImapSyncer.kt`, `APP/{MailCore,InboxBridge}.kt`, `PROTO/{AccountSyncer,ProtoSync}.kt`, Tests `MailCoreTest`, `ImapSyncerTest`.

**Liefert:** `MailboxSyncer` und `OlderResult.NEEDS_LOGIN` aus Abschnitt 4. `ImapSyncer : MailboxSyncer`. `MailCore` und `AccountSyncer` bekommen `syncers: (AccountKind) -> MailboxSyncer?` statt `ImapSyncer`; für OUTLOOK und POP3 liefert es bis Aufgabe 11 `null`.

- [ ] Fehlschlagende Tests schreiben:
  - `olderNeedsLogin`: Anmeldung abgelehnt → `NEEDS_LOGIN`, `loginRejected` mit der Version vor dem Aufruf, in der Oberfläche `FAILED`.
  - `olderAcrossAccounts`: „Alle“, ein Konto braucht Anmeldung, eines lädt 200 → `LOADED`; hat das zweite nichts mehr → `FAILED`; alle ohne Rest → `NONE_LEFT`.
  - `openAllFetchesEach`: „Alle Posteingänge“ öffnen → jedes Konto, dessen Ordner älter als 1 min ist, wird einmal abgerufen; Konten in Pause oder ohne Anmeldung nicht.
  - `progressSeesLink`: nur `syncLink` geändert → der erste Abruf läuft weiter.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :app:testDebugUnitTest --tests '*MailCoreTest' --tests '*ProtoSyncTest'`
- [ ] Umsetzen. Alle vorhandenen IMAP-Tests bleiben ohne geänderte Erwartung grün. Commit: `refactor(android): one syncer interface`

### Aufgabe 3: Schlange und Serverpause

**Dateien:** Ändern: `MAIL/RemoteActions.kt`, `SYNC/{PendingOpRunner,SyncPauseStore,SyncPlanner,SyncSnapshot,FetchQueue}.kt`, `PROTO/AccountSyncer.kt`, zugehörige Tests.

**Liefert:** `Moved`, `Pause`, `PendingResult.notBefore`. `SyncPauseStore.missed(accountId)` merkt einen in der Pause verworfenen Abruf, ein Abruf nach der Pause löscht das. Der Schnappschuss des Planers enthält je Konto das Pausenende, wenn etwas gemerkt ist; `nextAlarmAt` ist das frühere aus Takt und Pausenende.

- [ ] Fehlschlagende Tests schreiben:
  - `movedKeepsRow`: MOVE → `Moved("B")` → gleiche Zeilen-`id`, Zielordner, `remoteId` `B`, Aktion weg; eine weitere wartende Aktion der Mail läuft danach mit `B`.
  - `doneMoveAsBefore`: `Done` verhält sich bei IMAP wie bisher.
  - `pauseEndsRun`: drei Aktionen, die erste liefert `Pause(5_000)` → die anderen werden nicht gesendet, `attempts` überall 0, `notBefore == 5_000`.
  - `pauseHoldsAccount`: danach sendet `flush` bis 5.000 nichts, danach schon; der Abruf liefert `RetryLater(5_000)`.
  - `missedSignalGetsAlarm`: Meldung von „Sofort“ während der Pause → genau ein Wecker auf das Pausenende, dort genau ein Abruf.
  - `holdWithoutSignal`: Pause ohne verworfenen Abruf → kein zusätzlicher Wecker.
  - `earlierAlarmWins`: Takt vor Pausenende → Wecker zum Takt, das Konto in Pause wird dort übersprungen, der Wecker auf das Pausenende folgt.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:sync:testDebugUnitTest --tests '*PendingOpRunnerTest' --tests '*SyncPlannerTest' --tests '*FetchQueueTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): server breaks and moved mails`. „Stand“ schreiben.

---

# Worker 4B: Outlook

`ART: bau`, Sonnet, medium. Aufgaben 4 bis 6. Alles mit `mockwebserver3`, kein echter Server.

### Aufgabe 4: `GraphClient` erweitern

**Dateien:** Ändern: `MAIL/graph/GraphClient.kt`, Test `GraphClientTest`. Neu: `MAIL/graph/GraphModels.kt`.

**Liefert:**
```kotlin
data class GraphFolder(val id: String, val name: String, val parentId: String?, val total: Int, val unread: Int)
data class GraphMail(val folderId: String, val mail: NewMail)
data class MailPage(val mails: List<GraphMail>, val removedIds: List<String>, val nextLink: String?, val deltaLink: String?)
data class MailPlace(val folderId: String, val flags: MailFlags)

interface GraphMailClient {
    /** All folders with their children, without search folders. */
    suspend fun folders(token: String): List<GraphFolder>
    /** Well-known name → folder id; missing ones are left out. */
    suspend fun wellKnown(token: String, names: List<String>): Map<String, String>
    /** [link] null starts a round with mails since [sinceMillis]. */
    suspend fun delta(token: String, folderId: String, link: String?, sinceMillis: Long): MailPage
    suspend fun older(token: String, folderId: String, beforeMillis: Long, count: Int, link: String?): MailPage
    /** Id → place; ids answered with 404 map to null. Any other error throws. */
    suspend fun places(token: String, ids: List<String>): Map<String, MailPlace?>
    suspend fun setRead(token: String, id: String, read: Boolean)
    suspend fun setStarred(token: String, id: String, starred: Boolean)
    /** Returns the id after the move. */
    suspend fun move(token: String, id: String, folderId: String): String
    suspend fun delete(token: String, id: String)
}
class GraphGoneException : GraphException("graph item gone")         // 404
class GraphRefusedException : GraphException("graph refused")        // other 4xx
```
`OkHttpGraphClient` setzt beide Schnittstellen um. `$select=subject,from,toRecipients,ccRecipients,receivedDateTime,isRead,flag,hasAttachments,internetMessageId,body,parentFolderId`. Namen der Anhänge für Mails mit `hasAttachments` über `$batch` (höchstens 20 je Anfrage), `attachments?$select=name,size,isInline`, ohne eingebettete.

- [ ] Fehlschlagende Tests schreiben:
  - `everyRequestAsksForImmutableIds`: alle neun Aufrufe tragen `IdType="ImmutableId"`, auch die Teile im `$batch`.
  - `firstPageQuery`: Filter `receivedDateTime ge` auf die Sekunde in UTC, `$orderby=receivedDateTime desc`, `odata.maxpagesize=25`; Folgeseite nutzt den Link unverändert.
  - `bigPageFallsBack`: Antwort über 16 MiB → dieselbe Adresse mit `maxpagesize=1`; über 32 MiB → `GraphUnavailableException`.
  - `foreignLinkRefused`: `nextLink` auf einen anderen Host → Ausnahme, keine Anfrage dorthin.
  - `parsesMail`: HTML-Inhalt → `html` und `text`; fehlender Absender, fehlender Betreff und `flag=flagged` sind abgedeckt.
  - `foldersWithChildren`: zwei Ebenen, zwei Seiten → alle da; Suchordner nicht.
  - `batchMixed`: im `$batch` 200, 404 und 429 → `places` wirft `GraphBusyException` mit dem `Retry-After` des Teils; nur 200 und 404 → Karte mit `null`.
  - `statusCodes`: 401 → Login, 404 → Gone, 410 → Expired, 429 und 503 → Busy, 403 und 400 → Refused, 500 → Unavailable.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*GraphClientTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): graph mail client`

### Aufgabe 5: `GraphSyncer`

**Dateien:** Neu: `MAIL/graph/{GraphSyncer,GraphCalls}.kt`, Test `GraphSyncerTest` mit Fake `FakeGraphMailbox` (Ordner, Mails, Delta-Stand im Speicher).

**Liefert:**
```kotlin
/** Token handling for syncer and actions: one renewal after 401, then GraphLoginException. */
class GraphCalls(private val tokens: TokenProvider, val client: GraphMailClient) {
    suspend fun <T> call(accountId: String, work: suspend GraphMailClient.(token: String) -> T): T
}
class GraphSyncer(private val calls: GraphCalls, private val store: MailStore, private val db: AppDatabase,
    private val clock: () -> Long, private val onTrouble: (ConnectionTrouble) -> Unit) : MailboxSyncer
```
`GraphCalls` übernimmt den Ablauf aus `OutlookProbe.kt:25-40` (`tokens.token`, `tokens.refused`, `TokenUse.GRAPH`). Der Aufrufer hält `AccountLocks`.

- [ ] Fehlschlagende Tests schreiben:
  - `firstRunLoads90Days`: Mails mit Alter 1, 89 und 91 Tage → zwei geladen, `Ok(0)`, Posteingang zuerst.
  - `abortAndResume`: Abbruch nach Seite 2 von 5 → nächster Lauf beginnt beim gespeicherten Link, alle Mails genau einmal.
  - `newMailsCount`: zwei neue ungelesene, eine gelesene → `Ok(2)`; neue in einem anderen Ordner → `Ok(0)`.
  - `movedOnPc`: Mail wandert vom Posteingang in „Projekt“. Beide Reihenfolgen (Ziel zuerst, Quelle zuerst) → genau eine Zeile in „Projekt“, gleiche `id`, wartende Aktion noch da.
  - `movedIntoSkippedFolder`: Zielordner wird in diesem Lauf nicht abgefragt → Zeile trotzdem dort.
  - `deletedOnPc`: 404 → Zeile weg; mit wartender Aktion → Aktion `FAILED`, `NOT_FOUND`.
  - `lookupFails`: `places` scheitert → keine Zeile weg, Link unverändert.
  - `expired410`: 300 Mails, 1 wartende Aktion, während der Lücke 1 Mail gelöscht und 1 neue ungelesene → nach dem Lauf 300 Zeilen, Aktion an derselben Mail, `Ok(1)`. Ohne neue Mail → `Ok(0)`.
  - `expiredAndAborted`: Abbruch in der Runde nach 410 → beim nächsten Lauf fertig, keine Mail zu Unrecht entfernt.
  - `busy429`: `Retry-After: 120` → `RetryLater(jetzt + 120.000)`, schon gespeicherte Seiten bleiben.
  - `oneFolderFails`: ein Ordner antwortet mit 500 → die anderen sind aktuell, Ergebnis `Failed`; scheitert nur ein Nebenordner und der Posteingang hat 2 neue → `Ok(2)` und `onTrouble`.
  - `unchangedFoldersAreSkipped`: gleiche Anzahl, Prüfung vor 59 min → keine Delta-Anfrage; vor 61 min → eine.
  - `noArchiveFolder`: `archive` fehlt → kein Ordner mit Rolle ARCHIVE, Lauf `Ok`.
  - `loadOlder`: 450 ältere Mails, darunter 3 in derselben Sekunde an der Grenze → `LOADED` nach 200, 400 und 450, danach `NONE_LEFT`, keine doppelt.
  - `moreThan5000`: Runde endet nach 5.000 von 5.300 → „Ältere laden“ holt die fehlenden 300.
  - `fullDisk` → `Failed`, Link unverändert; `CancellationException` wird weitergereicht; 401 zweimal → `NeedsLogin`.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*GraphSyncerTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): outlook sync`

### Aufgabe 6: `GraphActions`

**Dateien:** Neu: `MAIL/graph/GraphActions.kt`, Test `GraphActionsTest`.

**Liefert:** `class GraphActions(private val calls: GraphCalls, private val clock: () -> Long, private val onTrouble: (ConnectionTrouble) -> Unit) : RemoteActions`

- [ ] Fehlschlagende Tests schreiben:
  - `readAndStar`: je ein `PATCH` mit genau `isRead` bzw. `flag.flagStatus` (`flagged`/`notFlagged`) → `Done`.
  - `moveReturnsId` → `Moved` mit der ID aus der Antwort.
  - `moveAfterLostAnswer`: `knownAttempts = 1`, Mail liegt schon im Ziel → `Moved`, kein zweites `move`. Liegt sie noch in der Quelle → genau ein `move`.
  - `movedOnPcMeanwhile`: Mail liegt inzwischen in einem dritten Ordner → die Aktion des Nutzers gewinnt, `Moved`.
  - `deleteTwice`: `DELETE` → 404 → `Gone`.
  - `answers`: 429 mit 30 s → `Pause(jetzt + 30.000)`; 401 zweimal → `NeedsLogin`; 403 → `Refused`; 500 und Netz weg → `RetryLater`.
  - `syncerAndActions` (mit `FakeGraphMailbox` und `PendingOpRunner`): offline archivieren, am PC gelesen markieren, wieder online → eine Zeile im Archiv, gelesen.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*GraphActionsTest'` (der Gesamttest liegt in `core/sync`: `--tests '*GraphQueueTest'`)
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): outlook actions`. „Stand“ schreiben.

---

# Worker 4C: POP3

`ART: bau`, Sonnet, medium. Aufgaben 7 bis 10. Aufgabe 10 bekommt zwei unabhängige Prüfer, weil ein Fehler dort Mails kosten kann. Alles mit `ScriptedPop3Server` und `TestTls`.

### Aufgabe 7: POP3-Sitzung

**Dateien:** Ändern: `MAIL/pop3/Pop3Client.kt`, `ScriptedPop3Server.kt`, Test `Pop3ClientTest`. Neu: `MAIL/pop3/Pop3Wire.kt` (aus `Pop3Client.kt` herausgelöst).

**Liefert:**
```kotlin
data class Pop3Item(val number: Int, val uidl: String)
interface Pop3Session {
    /** In server order; the highest number is the newest. */
    val items: List<Pop3Item>
    val loginDelaySeconds: Int?
    suspend fun sizes(): Map<Int, Long>
    /** Headers only; null if the server has no TOP. */
    suspend fun headers(number: Int): ByteArray?
    /** Writes the unstuffed mail with CRLF. False: larger than [maxBytes]; the session is over then. */
    suspend fun retrieve(number: Int, into: OutputStream, maxBytes: Long): Boolean
    suspend fun delete(number: Int)
}
sealed interface Pop3Outcome<out T> {
    data class Done<T>(val value: T) : Pop3Outcome<T>
    data class Stopped(val why: Pop3Listing) : Pop3Outcome<Nothing>   // InUse, TooSoon, NeedsLogin
}
// Pop3Client
/** QUIT only if [work] returns; on any exception the connection is cut, so the server drops every DELE. */
suspend fun <T> session(config: Pop3Config, work: suspend (Pop3Session) -> T): Pop3Outcome<T>
```

- [ ] Fehlschlagende Tests schreiben:
  - `retrieveKeepsBytes`: Zeilen mit führendem Punkt, 8-Bit-Zeichen, eine Zeile mit 100.000 Zeichen → bytegleich.
  - `retrieveStreams`: 30 MiB laufen durch, ohne die Mail ganz im Speicher zu halten (Ausgabe schreibt nach dem ersten MiB schon).
  - `cutDuringRetrieve`: Verbindung reißt vor dem Schlusspunkt → `Pop3UnavailableException`, nie ein normales Ende.
  - `tooLarge`: mehr als `maxBytes` → `false`, kein `QUIT`.
  - `workThrows`: `DELE` gesendet, dann Ausnahme → Server sieht kein `QUIT`.
  - `quitFails`: `QUIT` ohne Antwort → `Pop3UnavailableException`; der Aufrufer weiß nicht, ob gelöscht wurde.
  - `noTop`: `-ERR` auf `TOP` → `null`, Sitzung läuft weiter.
  - `duplicateUidl`: zwei Nummern mit derselben UIDL → beide in `items`.
  - Die vorhandenen Tests zu `list` bleiben unverändert grün.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*Pop3ClientTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): pop3 session`

### Aufgabe 8: `Pop3Store`

**Dateien:** Neu: `MAIL/pop3/{Pop3Store,Pop3Files,RawMail}.kt`, Tests `Pop3StoreTest`, `RawMailTest`. Nutzt `MailParts.kt`.

**Liefert:**
```kotlin
/** MIME source → mail. Broken input still gives a mail, never an exception. */
fun parseRawMail(source: File, remoteId: String, receivedAt: Long): NewMail

class Pop3Files(private val root: File) {
    /** Temp file, fsync, rename, folder fsync. Returns length and sha256. */
    suspend fun write(accountId: String, name: String, fill: suspend (OutputStream) -> Unit): StoredFile
    fun complete(accountId: String, name: String, sha256: String): Boolean
    fun deleteAccount(accountId: String)
    /** Files without a row, older than one day. */
    suspend fun sweep(accountId: String, known: Set<String>, now: Long)
}
data class StoredFile(val name: String, val bytes: Long, val sha256: String)

class Pop3Store(private val db: AppDatabase, private val store: MailStore, private val files: Pop3Files, private val clock: () -> Long) {
    /** Creates inbox, archive and trash once. */
    suspend fun folders(accountId: String): Map<FolderRole, FolderEntity>
    suspend fun save(item: Pop3MailEntity, file: StoredFile, mail: NewMail): Long
    /** Server or user changed: mails stay, UIDLs are forgotten. */
    suspend fun forgetServer(accountId: String)
}
```
`receivedAt` ist das Datum aus dem obersten `Received`, sonst `Date`, sonst jetzt. Ein Datum in der Zukunft wird auf jetzt gesetzt.

- [ ] Fehlschlagende Tests schreiben:
  - `parses`: Text, HTML, Anhang, Umlaute in Betreff und Dateiname, fehlendes `Date`, kaputtes `Content-Type`, leere Datei → jeweils eine Mail.
  - `noHalfFile`: Ausnahme in `fill` → weder `.eml` noch `.tmp` bleibt.
  - `killAfterRename`: Datei da, Zeile fehlt → nächster Lauf legt genau eine Mail an, `sweep` räumt die alte Datei nach 25 h weg, nach 23 h nicht.
  - `fullDiskFile` und `fullDiskDatabase` → Mail bleibt `OPEN`, nichts in der Liste.
  - `complete`: fehlende, gekürzte und veränderte Datei → `false`.
  - `forgetServer`: 5 Mails, 1 wartende Aktion → alle da, `uidl` überall `NULL`, offene Vormerkungen (`OPEN`, `OLDER`) weg.
  - `accountsStayApart`: `deleteAccount` von Konto A lässt die Dateien von B.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*Pop3StoreTest' --tests '*RawMailTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): pop3 store`

### Aufgabe 9: `Pop3Syncer`

**Dateien:** Neu: `MAIL/pop3/{Pop3Syncer,Pop3Match}.kt`, Tests `Pop3SyncerTest`, `Pop3MatchTest`.

**Liefert:**
```kotlin
class Pop3Syncer(private val client: Pop3Client, private val configs: Pop3ConfigLookup, private val states: Pop3StateStore,
    private val pop3: Pop3Store, private val db: AppDatabase, private val events: SyncEvents,
    private val clock: () -> Long, private val onTrouble: (ConnectionTrouble) -> Unit) : MailboxSyncer
```
Wartezeiten und `InUse`/`TooSoon` wie heute in `Pop3Probe`. `knownUidls` aus `Pop3StateStore` wird nicht mehr gelesen. `serverMessages` des Posteingangs ist `Int.MAX_VALUE`, solange `OLDER` übrig ist, sonst 0. Jeder gelungene Lauf setzt `syncedAt` in allen drei Ordnern.

- [ ] Fehlschlagende Tests schreiben:
  - `firstRunNewest200`: 5.000 Mails → die Nummern 4.801 bis 5.000 geladen, neueste zuerst, 4.800 vorgemerkt, `Ok(0)`.
  - `loadOlder`: danach dreimal → 400, 600, 800 Mails, jeweils `LOADED`, ohne Meldung; bei 250 Mails auf dem Server → `LOADED` mit 50, dann `NONE_LEFT`.
  - `abortAndResume`: Abbruch nach 80 von 200, inzwischen 1 neue Mail → danach 201 Mails, jede einmal, `Ok(1)`.
  - `newMailsCount`: 3 neue → `Ok(3)`, zweiter Lauf → `Ok(0)`.
  - `goneOnServer`: Server leer → alle lokalen Mails bleiben, auch im Archiv.
  - `allUidlsNew`: 200 geladene und 300 vorgemerkte, alle UIDL neu, 1 echte neue Mail → 201 Zeilen, `Ok(1)`, zugeordnete haben `matched = true`, Ordner, Stern und wartende Aktionen unverändert.
  - `allUidlsNewKeepsDeleted`: endgültig gelöschte Mail kommt nicht zurück.
  - `sameMessageId`: zwei verschiedene Mails mit gleicher Message-ID und gleichem Datum → beide bleiben, vor und nach dem UIDL-Wechsel.
  - `noMessageId`: Zuordnung nur über sha256.
  - `tooLargeMail`: 101 MiB laut `LIST` → Zeile aus den Kopfzeilen, Zustand `TOO_LARGE`, die folgenden Mails laden.
  - `inUse`, `loginDelay` → `RetryLater` mit denselben Zeiten wie `Pop3ProbeTest`; „Ältere laden“ in der Wartezeit → `FAILED` ohne Verbindung.
  - `badPassword` → `NeedsLogin`; `fullDisk` → `Failed`, nächster Lauf lädt nach.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*Pop3SyncerTest' --tests '*Pop3MatchTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): pop3 sync`

### Aufgabe 10: Aktionen und Löschen auf dem Server

**Dateien:** Neu: `MAIL/pop3/{Pop3Actions,Pop3Cleanup}.kt`, Tests `Pop3ActionsTest`, `Pop3CleanupTest`. Ändern: `MAIL/pop3/{Pop3Syncer,Pop3Client}.kt`.

**Liefert:**
```kotlin
enum class Pop3Keep { KEEP, AFTER_FETCH, AFTER_DAYS }
/** [days] 1..365, only for AFTER_DAYS. */
data class Pop3Rule(val keep: Pop3Keep = Pop3Keep.KEEP, val days: Int = 14, val withLocal: Boolean = false)
fun interface Pop3RuleLookup { suspend fun rule(accountId: String): Pop3Rule }

/** Local only, never opens a connection. */
class Pop3Actions(private val db: AppDatabase, private val files: Pop3Files) : RemoteActions

/** Which numbers may go. Pure, no network. */
fun deletable(rule: Pop3Rule, items: List<Pop3Item>, rows: List<Pop3MailEntity>, now: Long, complete: (Pop3MailEntity) -> Boolean): List<Pop3Item>
```
`Pop3Syncer` bekommt zusätzlich `rules: Pop3RuleLookup` und löscht am Ende eines Laufs in derselben Sitzung, nachdem alle Mails des Laufs gespeichert sind. Tage zählen ab `fetchedAt`. `delete` macht aus der Zeile in `pop3_mails` die Markierung `DELETED` mit Message-ID, Datum und sha256; Mail und Quelldatei gehen weg.

- [ ] Fehlschlagende Tests schreiben:
  - `defaultNeverDeletes`: Standardregel, 10 Läufe, Mails endgültig gelöscht → Server sieht kein `DELE`.
  - `sourceMissing`: Regel „nach dem Abruf“, Quelldatei fehlt oder ist gekürzt → kein `DELE` für diese Mail, für die anderen schon.
  - `fullDiskNoDelete`: Speichern scheitert → kein `DELE` in dieser Sitzung.
  - `afterDays`: 14 Tage, geholt vor 13 Tagen und 23 h → nein, vor 14 Tagen → ja.
  - `withLocal`: endgültig gelöscht, Schalter an → `DELE`; nur im Papierkorb → kein `DELE`; Schalter aus → kein `DELE`.
  - `duplicateUidlIsKept`: zwei Nummern mit derselben UIDL → keine wird gelöscht.
  - `matchedIsCompared`: `matched = true`, Server liefert andere Bytes → kein `DELE`; gleiche Bytes → `DELE`.
  - `errorDropsAll`: `DELE` der zweiten Mail schlägt fehl → kein `QUIT`, nächster Lauf versucht beide.
  - `olderAndTooLargeStay`: vorgemerkte und zu große Mails werden nie gelöscht.
  - `actionsWithoutNetwork`: lesen, Stern, Archiv, Papierkorb, zurück in den Posteingang ohne Server → `Done` bzw. `Moved` mit gleicher `remoteId`; „Rückgängig“ in 5 s stellt alles wieder her.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*Pop3ActionsTest' --tests '*Pop3CleanupTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün, beide Prüfer ohne offenen Befund. Commit: `feat(android): pop3 actions and server cleanup`. „Stand“ schreiben.

---

# Worker 4D: App und Oberfläche

`ART: bau`, Sonnet, medium. Aufgaben 11 bis 13.

### Aufgabe 11: In die App einbauen

**Dateien:** Ändern: `PROTO/{AccountSyncer,ProtoSync,ProtoAccountStore}.kt`, `APP/{MailCore,PrudiiApp}.kt`, Tests `ProtoSyncTest`, `MailCoreTest`, `PendingOpRunnerTest`, `ProtoAccountStoreTest`. Löschen: `MAIL/graph/OutlookProbe.kt`, `MAIL/pop3/Pop3Probe.kt` samt Tests, deren Fälle in die neuen Syncer-Tests gewandert sind.

**Liefert:** `syncers` und die Aktionen liefern für alle vier Kontoarten etwas. `ServerSettings` bzw. `ProtoAccount` bekommt `pop3Rule: Pop3Rule = Pop3Rule()`. `isImap()` steuert nur noch die IMAP-Verbindung für „Sofort“; `OutlookBell` bleibt Klingel, geholt wird über Graph. `graph-state` wird nicht mehr gelesen.

- [ ] Fehlschlagende Tests schreiben:
  - `outlookFetchesMails` und `pop3FetchesMails` (ersetzen `outlookAndPop3StillCount`): Abruf → Mails in der Datenbank, Meldung zählt nur neue.
  - `firstRunAfterUpdateIsQuiet`: Konto mit altem Zähler, erster Lauf nach dem Update → 0 Meldungen.
  - `neverFetchedForAllKinds`: App öffnen → auch Outlook- und POP3-Posteingänge werden einmal geholt.
  - `firstFetchGoesOn`: beide Arten setzen den ersten Abruf in Teilen fort und geben die Sperre dazwischen frei.
  - `oldAccountJson`: gespeichertes Konto ohne `pop3Rule` → `KEEP`, alles andere unverändert.
  - `pop3ServerChanged`: neuer Host → alle Mails bleiben, `forgetServer` lief. `outlookOtherUser`: andere Anmeldung → `resetAccount`; dieselbe erneuert → nichts zurückgesetzt.
  - `deleteAccountRemovesSources`: Quelldateien weg, die anderer Konten nicht.
  - `pop3ActionsDuringHold`: POP3-Konto in Wartezeit → Archivieren wirkt trotzdem sofort lokal. `outlookActionsDuringHold` → warten bis zum Ende.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :app:testDebugUnitTest --tests '*ProtoSyncTest' --tests '*MailCoreTest' --tests '*ProtoAccountStoreTest'`
- [ ] Umsetzen. Tests grün, Prüfung und `./gradlew assembleDebug` grün. Commit: `feat(android): outlook and pop3 in the app`

### Aufgabe 12: Mailliste und Texte

**Dateien:** Ändern: `APP/InboxBridge.kt`, `INBOX/{InboxState,InboxStates,InboxScreen,InboxEmpty,MessageActions,FolderDrawer}.kt`, `strings.xml` in 7 Sprachen, Tests `InboxBridgeTest`, `InboxViewModelTest`, `InboxScreenTest`, `StringsTest`.

**Liefert:** `countOnly` und die Texte `count_only`, `count_only_named` entfallen. `HostState` bekommt `localOnly: Set<String>` (POP3-Konten) und `serverDelete: Set<String>` (POP3 mit `withLocal`).

- [ ] Fehlschlagende Tests schreiben:
  - `statusCountsAll`: je ein Konto IMAP, Outlook, POP3 → „3 von 3 Konten aktuell“.
  - `olderForAllKinds`: „Ältere laden“ erscheint bei Outlook und bei POP3 mit `OLDER`; ohne Rest nicht.
  - `deleteTexts`: endgültig löschen bei IMAP und Outlook → bisheriger Text; POP3 ohne Schalter → „wird nur auf diesem Gerät gelöscht“; mit Schalter → „auch auf dem Server“; gemischte Auswahl → der Text nennt beides.
  - `pop3InboxOnlyHint`: Ordnerliste eines POP3-Kontos zeigt den Hinweis aus `pop3.inboxOnly`, andere Konten nicht.
  - `noArchiveFolder`: Outlook ohne Archiv → vorhandene Meldung zu `NoFolder`, Mail bleibt.
  - `longList`: Ansicht bei 400, 700 und 1280 dp, hell und dunkel, mit allen drei Kontoarten: nichts abgeschnitten.
  - Texte zu wartenden Aktionen nennen bei POP3 keinen Server.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :feature:inbox:testDebugUnitTest :app:testDebugUnitTest --tests '*InboxBridgeTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): inbox shows outlook and pop3`

### Aufgabe 13: Einstellung „Mails auf dem Server“

**Dateien:** Ändern: `PROTO/{AccountForm,AccountFormPane,ProtoScreen}.kt`, `strings.xml` in 7 Sprachen. Neu: `PROTO/Pop3RulePane.kt`, Test `Pop3RulePaneTest`.

**Liefert:** `@Composable fun Pop3RulePane(rule: Pop3Rule, onChange: (Pop3Rule) -> Unit)`, nur bei POP3-Konten. Texte aus dem Block `pop3` der Desktop-Sprachdateien. Sobald etwas anderes als der Standard gewählt ist, steht direkt darunter ein Warnkasten (Symbol, Rahmen, Text, keine reine Farbe): Mails verschwinden dann auch für Handy, Tablet, PC und Webmail; was noch nicht auf allen Geräten geholt ist, fehlt dort; die einzige Kopie liegt auf diesem Gerät. Gespeichert wird erst mit „Speichern“, ein neues Passwort ist dafür nicht nötig.

- [ ] Fehlschlagende Tests schreiben:
  - `offByDefault`: neues und altes Konto → „Auf dem Server lassen“, Schalter aus, kein Warnkasten.
  - `warningAppears`: jede der drei Änderungen (nach Abruf, nach Tagen, Schalter) → Warnkasten sichtbar, bevor gespeichert ist; der Text nennt andere Geräte; TalkBack liest ihn vor.
  - `daysField`: leer, 0 und 366 → Speichern gesperrt mit Hinweis; 1 und 365 gehen.
  - `cancelKeepsRule`: ohne „Speichern“ zurück → alte Regel.
  - `ruleSavedAlone`: nur die Regel geändert → kein `forgetServer`, keine neue Anmeldung.
  - `soonerHint`: strengere Regel → Hinweis aus `ruleChange.sooner`.
  - Ansicht bei 400, 700 und 1280 dp und mit Schriftgröße 200 %: Warnkasten ganz lesbar.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :app:testDebugUnitTest --tests '*Pop3RulePaneTest'`
- [ ] Umsetzen. Tests grün, Prüfung und `./gradlew assembleDebug` grün. Commit: `feat(android): pop3 server rule`. „Stand“ schreiben.

---

# Worker 4E: Gerätetest ohne echte Konten

`ART: bau`, Sonnet, medium. Aufgaben 14 und 15. Läuft auf dem Rechner mit dem Emulator.

### Aufgabe 14: Test-Graph und Variante

**Dateien:** Neu: `docs/android/messung/{testgraph,test_testgraph}.py`, `android/app/src/{standard,lokal}/kotlin/com/prudii/mail/LocalGraph.kt`. Ändern: `android/app/build.gradle.kts`, `APP/PrudiiApp.kt`, `docs/android/testapp.md`.

**Liefert:**
- `testgraph.py`: nur Python-Standardbibliothek, HTTPS mit dem vorhandenen Test-Zertifikat, lauscht nur auf `127.0.0.1`, nur erfundene Inhalte. Kann alle Anfragen aus Aufgabe 4, dazu Steuerbefehle: Mail zustellen, am „PC“ verschieben, gelesen markieren, löschen, nächste Antwort 410 oder 429 mit `Retry-After`, Verbindung mitten in der Seite trennen. Aufruf: `--port`, `--certfile`, `--keyfile`, `--count`, `--days`.
- `fun localGraph(): LocalGraph?` mit `class LocalGraph(val baseUrl: String, val auth: MicrosoftAuthApi)`. In `standard` immer `null`. In `lokal` die Adresse aus `-PprudiiLokalGraph=<url>` und eine Anmeldung, die ohne Microsoft-Seite ein erfundenes Testkonto liefert.
- `-PprudiiLokalGraph` ohne `-PprudiiLokal` bricht den Build ab. Nur `localhost` ist erlaubt. Mit `-PprudiiLokal` gibt es keine Release-Variante.

- [ ] Fehlschlagende Tests für das Skript schreiben: Delta über zwei Seiten, Verschieben → `@removed` und neue Lage, 410, 429, `$batch`, Ablehnung jeder anderen Lauschadresse.
- [ ] Laufen lassen, erwartet: rot. `python docs/android/messung/test_testgraph.py`
- [ ] Umsetzen, Tests grün.
- [ ] Normalen Build prüfen: `./gradlew assembleDebug` ohne Schalter → Kennung `com.prudii.mail.debug`, und in den Klassen der APK (`apkanalyzer dex packages`) kommt die Testanmeldung nicht vor.
- [ ] `testapp.md`: Schritte für Outlook und POP3 in der Lokal-Variante; der Satz, dass beide nur gezählt werden, entfällt. Prüfung grün. Commit: `test(android): local graph server`

### Aufgabe 15: Gerätetest

**Dateien:** Ändern: `docs/android/{testapp,plan}.md`, dieser „Stand“. Bilder nach `.superpowers/sdd/etappe-4/geraet/` (nicht im Repo).

Nur `com.prudii.mail.debug.lokal` im Emulator. Outlook gegen `testgraph.py`, POP3 gegen Dovecot. Alle Server nur über `adb reverse`.

- [ ] **Update:** Lokal-App vom Stand `fa2deec` mit IMAP-Konto, Mails und 1 wartenden Aktion, darüber die neue APK mit `adb install -r` → Konto, Mails und Aktion noch da.
- [ ] **Outlook, 3.000 Mails:** erster Abruf vollständig ohne doppelte; App mitten darin beenden → danach vollständig. „Ältere laden“ bis zum Ende.
- [ ] **Outlook, Änderungen:** am „PC“ verschieben, lesen, löschen → auf dem Gerät gleich, die verschobene Mail genau einmal. 410 mit wartender Aktion → keine Meldung für alte Mails, Aktion wirkt. 429 mit 120 s → bis dahin keine Anfrage, danach von selbst weiter.
- [ ] **POP3, 5.000 Mails:** erster Abruf 200, „Ältere laden“ holt 200 mehr; App mitten im Abruf beenden → keine doppelte.
- [ ] **POP3, alle UIDL neu** (`pop3_uidl_format` in Dovecot ändern) → gleiche Anzahl, Archiv und Sterne unverändert.
- [ ] **POP3, Löschen:** Standard → Anzahl auf dem Server bleibt. „Nach dem Abruf“ → Warnkasten, danach nur geholte Mails weg, vorgemerkte noch da. Flugmodus oder Server aus mitten im Löschen → keine Mail verloren.
- [ ] **Offline:** beide Arten lesen, Stern, Archiv, Papierkorb, Rückgängig → danach richtiger Stand.
- [ ] **Offen aus Etappe 3:** „Ältere laden“ für die 2.000 alten IMAP-Mails; geteilter Bildschirm.
- [ ] **Ansichten:** hell, dunkel, quer, 400/700/1280 dp, mit allen Kontoarten; Bilder ablegen und ansehen.
- [ ] App-Fehler: erst ein roter Test, dann die Korrektur, eigener Commit `fix(android): …`.
- [ ] Zum Schluss `adb uninstall com.prudii.mail.debug.lokal`. Prüfung und `./gradlew assembleDebug` grün. Commit: `test(android): stage 4 on a device`. „Stand“ schreiben, offene Punkte nach `plan.md`.

**Abnahme der Etappe:** alle Tests grün, Aufgabe 15 ohne offenen Fehler. Der Probelauf mit echten Konten bleibt als offen vermerkt.

---

## Offene Fragen an den Besitzer

Keine hält den Bau auf. Ohne Antwort gilt die Vorgabe.

1. **POP3, ungelesen:** POP3 weiß nicht, was schon gelesen ist. Sollen die 200 Mails vom ersten Abruf als ungelesen erscheinen? Vorgabe: ja, aber ohne Benachrichtigung.
2. **POP3, Löschen auf dem Server:** Sollen alle drei Regeln vom Desktop in die App? Vorgabe: ja, Standard „Auf dem Server lassen“.
3. **Microsoft 365:** Gibt es ein solches Konto für den späteren Probelauf? Vorgabe: Er läuft nur mit Outlook.com.

## Stand

**22.12.2026, geplant.** Grundlage ist Commit `fa2deec` (Etappe 3 fertig, nicht gepusht).

**Aus Etappe 3 hier aufgenommen:** Meldung in einer Serverpause (Aufgabe 3); „Alle“-Ordner lösen beim Öffnen einen Abruf aus, und „Ältere laden“ scheitert dort nicht mehr wegen eines einzelnen Kontos (Aufgabe 2); „Ältere laden“ auf dem Gerät und geteilter Bildschirm (Aufgabe 15).

**Bewusst nicht aufgenommen, weiter offen in `etappe-3.md`:** Ursache der 4,5 Minuten bei „Sofort“ am Tablet; Abruf, wenn das Netz bei offener App zurückkommt; Wakelock beim ersten Abruf; Feinheiten von IMAP und Gmail; TalkBack, Haptik und Zurück-Geste auf einem echten Gerät; Durchsicht der Übersetzungen durch Muttersprachler.

**Worker 4A fertig (23.12.2026), lokal auf `sLuCHaa/android-plan`, nicht gepusht.** Aufgaben 1 bis 3, je Aufgabe Prüfung durch frischen Teil-Agenten, danach Gesamtprüfung: nichts Kritisches. Commits: `2502996` und `195e8a1` (Schema 2), `48a4ed9` und `f9c0ebb` (ein Syncer-Interface), `69ad06f` und `709aeb6` (Pause und `Moved`). `./gradlew testDebugUnitTest lintDebug` war nach jedem Commit grün.

**Für 4B bis 4D wichtig:**
- `MailStore.putAccountPage`, `moveMail`, `removeMail` stehen (`DATA/MailStore.kt`). `moveMail` hat noch keinen Aufrufer und keine Behandlung für „Zielordner hat schon eine Zeile mit dieser `remoteId`“; `PendingOpRunner.settle` (`SYNC/PendingOpRunner.kt` ca. 147-158) macht das beim `Moved` selbst (Zeile mit den Aktionen bleibt, Duplikat geht, Aktionen wandern über `PendingOpDao.moveOps`). Wer `moveMail` benutzt, braucht dieselbe Behandlung oder ruft eine gemeinsame Stelle.
- `MailCore` und `AccountSyncer` nehmen `syncers: (AccountKind) -> MailboxSyncer?`; `ProtoSync` liefert für OUTLOOK und POP3 `null` (Aufgabe 11 ersetzt das). `AccountSyncer` nimmt `remoteActions` statt `imapClient`; `ProtoSync` hat Testparameter `syncers` und `actions`.
- Verbindungsprobleme des gemeinsamen `ImapSyncer` laufen über `TroubleSink` (`MAIL/net/TroubleSink.kt`, Coroutine-Kontext); der alte `onTrouble`-Rückruf ist dort tot.
- Beim `Pause` bleibt die Aktion als „gestartet“ markiert: die Wiederholung bekommt `attempts+1` in `RemoteMailRef`, ohne dass ein Fehlversuch zählt. Bei Graph-Verschieben (idempotent) harmlos.
- Als „verpasst“ (`SyncPauseStore.missed`) gilt nur ein ausdrücklich angeforderter Abruf, nicht der bloße Takt. `SyncPauseStore.hold` und `isOnHold` sind öffentlich.
- „Alle“-Ordner lösen beim Öffnen einen Abruf aus (`MailCore.openAll`, `InboxHost.openAll`, Anzeige „öffnet“ wie bei einem Ordner). `openFolder` überspringt Konten in Pause.
- `FolderEntity.toString()` und `Pop3MailEntity.toString()` sind geschwärzt.

**Offene Kleinigkeiten (nicht dringend):** `AccountSyncer.store` ist ungenutzt (mit Argument in `ProtoSync` entfernbar); `ImapSyncer.guarded` meldet über zwei Wege; `moveMail`/`removeMail` ohne eigenen Test; ein später eintreffendes `Moved` nach neuerem Tipp schickt noch einmal dasselbe Verschieben.

**Worker 4B fertig (23.12.2026), lokal auf `sLuCHaa/android-plan`, nicht gepusht.** Aufgaben 4 bis 6, je Aufgabe Prüfung durch frischen Teil-Agenten, danach Gesamtprüfung (Opus) und eine Fix-Welle. Commits: `c8eb138` und `0b48be2` (Graph-Client), `acff526` und `3f0952d` (Syncer), `840b643` (Aktionen, `FakeGraphMailbox` nach `core/mail/src/testFixtures`, von `core/sync` als `testFixtures` eingebunden), `fb1a5ba` (Fixes der Gesamtprüfung). `./gradlew testDebugUnitTest lintDebug` war nach dem letzten Commit grün. Zwischen den Fix-Runden gab es keine eigene Wiederprüfung; die Gesamtprüfung lief vor der Fix-Welle.

**Für 4C und 4D wichtig:**
- Neue Klassen in `MAIL/graph/`: `GraphClient.kt` (`GraphMailClient`, `OkHttpGraphClient`), `GraphModels.kt`, `GraphCalls.kt`, `GraphSyncer.kt`, `GraphActions.kt`. Aufgabe 11 muss sie verdrahten (`ProtoSync` liefert für OUTLOOK noch `null`) und dabei `AccountLocks` für Syncer **und** Aktionen setzen; `AccountSyncer` nutzt für Outlook sonst noch `OutlookProbe`.
- `MailStore.moveMail` behandelt jetzt eine Zielzeile mit gleicher `remoteId` (Zwilling wird entfernt, Aktionen wandern). `MailDao.countUnreadSince` zählt den Posteingang aus der Datenbank.
- Der Ungelesen-Zähler eines Graph-Ordners liegt in `FolderEntity.serverUidNext` (beim nächsten Schemaeingriff eigenes Feld).
- `PendingOpRunner`: Nach erfolgreichem `DELETE` löscht er bei Outlook die Zeile und setzt wartende Aktionen auf `FAILED/NOT_FOUND`; IMAP unverändert.
- Ein 429 im Nebenordner nach einem Posteingang mit Neuem liefert `Ok(n)` statt `RetryLater`.

**Geparkt aus der Gesamtprüfung (nicht behoben):**
- B3: „Ältere laden“ startet bei `MIN(receivedAt)` des Ordners; eine alte, hineinverschobene Mail lässt die Grenze zurückspringen, und Mails dazwischen sind nicht mehr ladbar. Braucht eine eigene Untergrenze je Ordner (Änderung an Entscheidung 13).
- B4: Zähler über `syncedAt` und Geräteuhr: kann Mails zu wenig oder doppelt zählen (Uhr geht nach; verschobene Mails im Posteingang). Besser „neu angelegt, noch nicht gemeldet“ dauerhaft merken.
- B6: Zeitlimit oder Abbruch in einem Nebenordner verliert den Zähler des schon gestempelten Posteingangs.
- B7: Bekannte Zeilen bekommen nur Ordner und Flags, keinen neuen Inhalt (am PC bearbeiteter Entwurf bleibt alt).
- B10: `PendingOpRunner` verwirft `READ`/`STAR` still (`OP_MOOT`), wenn die Mail am Server fehlt; das widerspricht „nie still“ (Bestand aus Etappe 3).
- Kleinigkeit: Eine Mail, die in einen erst kürzlich angelegten Ordner entfernt wird, wird lokal gelöscht und kommt mit dessen erster Runde zurück.
- Im Probelauf zu prüfen: ob `GET /me/messages/{id}` für endgültig am PC gelöschte Mails (Recoverable Items) 200 oder 404 liefert.

**Worker 4C fertig (23.12.2026), lokal auf `sLuCHaa/android-plan`, nicht gepusht.** Aufgaben 7 bis 10, je Aufgabe Prüfung durch frischen Teil-Agenten (Aufgabe 10 durch zwei unabhängige Prüfer), Fix-Runden nach Befunden. Commits: `cdb6741` (Sitzung), `52327e2` (Nachbesserung Sitzung), `36aa295` (Store), `fdb3b16` und `c55daf1` (Syncer und Fixes), `68de4f7`, `96c33c4`, `7f8a0eb` (Aktionen, Löschen auf dem Server und Fixes). `./gradlew testDebugUnitTest lintDebug` war nach jedem Commit grün. Die Fix-Runden von Aufgabe 9 und 10 hatten keine eigene Wiederprüfung; die beiden Prüfer von Aufgabe 10 lasen auch den Syncer.

**Für 4D wichtig:**
- Neue Klassen in `MAIL/pop3/`: `Pop3Wire`, `Pop3Client.session` (QUIT nur nach normalem Ende von `work`), `Pop3Store`, `Pop3Files`, `RawMail`, `Pop3Syncer` (Konstruktor mit `rules: Pop3RuleLookup`, `intervalMinutes` mit Standard 5), `Pop3Match`, `Pop3Actions`, `Pop3Cleanup`. Aufgabe 11 muss sie verdrahten (`ProtoSync` liefert für POP3 noch `null`): `Pop3RuleLookup` aus den Kontodaten (Feld fehlt in alten Daten → `Pop3Rule()`), `intervalMinutes` aus dem Konto, `Pop3Files(root = files/pop3)`, `Pop3Actions` als `RemoteActions`, `Pop3Store.forgetServer` bei Server- oder Benutzerwechsel, `Pop3Files.deleteAccount` beim Entfernen, `Pop3Files.sweep` regelmäßig.
- **`AccountLocks` ist Pflicht** für Pop3Syncer (`sync`, `syncFolder`, `loadOlder`) und Aktionen: Der Syncer prüft „Zeile noch OPEN“ außerhalb der Speichertransaktion; zwei gleichzeitige Läufe pro Konto könnten dieselbe Mail doppelt speichern.
- Neue Logwörter (`TOO_LARGE`, `server-delete`, `delete-skipped`) stehen in `SyncWord.all`.
- Offen, klein: `loadOlder` verwirft den Zähler neuer Mails (keine Meldung); Zuordnung (`rematch`) ruft `TOP` auch für Nummern, deren Kandidaten längst weg sind; eine `TOO_LARGE`-Zeile wird nach UIDL-Wechsel nie zugeordnet (zweite Zeile); `parseRawMail` lässt das Dateihandle bis zum GC offen; im Reset-Fall mit Treffer gilt die 200er-Grenze nicht für Mails oberhalb des neuesten Treffers; ein Serverwechsel ohne jeden Treffer holt die neuesten 200 mit Meldung.

**Geparkte Fehler aus 4B (B3, B4, B6, B7, B10):** Keiner passte in Aufgabe 7 bis 10 (alle betreffen Graph oder `PendingOpRunner`). Feste Zuordnung: Aufgabe 11 (Worker 4D) erledigt vor der Verdrahtung B6, B4, B7 und B3 im `GraphSyncer` (B4 und B6 zusammen: „neu angelegt, noch nicht gemeldet“ dauerhaft je Mail merken, Zähler nicht verlieren; B3: eigene Untergrenze je Ordner, Entscheidung 13 anpassen) und B10 im `PendingOpRunner` (`READ`/`STAR` bei fehlender Mail `FAILED/NOT_FOUND` statt still verwerfen). Die Kleinigkeit (Mail in neu angelegten Ordner) und die Probelauf-Frage zu `GET /me/messages/{id}` bleiben für 4E.

**Worker 4D fertig (23.12.2026), lokal auf `sLuCHaa/android-plan`, nicht gepusht.** Aufgaben 11 bis 13, je Aufgabe Prüfung durch frischen Teil-Agenten (nichts Kritisches), danach Gesamtprüfung (Opus) über 4D und die Fix-Runden von Aufgabe 9 und 10, eine Fix-Welle und Wiederprüfung. Commits: `8b2258c` (B3, B4, B6, B7, B10; Schema 3 mit `mails.unannounced` und `folders.olderBound`), `5340d81` und `c54a290` (Verdrahtung), `24a835d` (Mailliste und Texte), `be11240` (POP3-Regel), `9ee5b30`, `9ae5509`, `138a4f1` (Fix-Welle). `./gradlew testDebugUnitTest lintDebug assembleDebug` war nach dem letzten Commit der Fix-Welle grün.

**Neu für 4E:**
- Schema 3: `mails.unannounced` (neu angelegt, noch nicht gemeldet; Outlook und POP3), `folders.olderBound` (Untergrenze für „Ältere laden“, Entscheidungen 11 und 13 angepasst). Ordner aus der Zeit vor Schema 3 fallen auf `MIN(receivedAt)` zurück.
- `GraphSyncer.syncFolder` meldet nichts und lässt die Marken stehen; nur `sync` meldet. Nach 410 meldet die Runde 0.
- `AccountLocks` gelten für Syncer und Aktionen aller Kontoarten. POP3-Aktionen laufen in Serverpause trotzdem lokal, Outlook wartet.
- Die POP3-Regel bleibt beim Speichern des Formulars erhalten; Speichern nur der Regel macht weder `forgetServer` noch neue Anmeldung. Der Warntext `pop3_warning` ist neu (nicht im Desktop-Block) und nur deutsch, weil der Kontobildschirm deutsch bleibt.
- POP3 `DELE`: Bytevergleich vor jedem `DELE`, außer die Mail wurde in derselben Sitzung geholt (bei „nach N Tagen“ ein erneuter `RETR` je fälliger Mail). Eine UIDL, die nicht mehr in der Liste steht oder nach bestätigtem `QUIT` gelöscht wurde, zählt nicht mehr als bekannt.

**Geparkt aus der Gesamtprüfung (nicht behoben):**
- B2: Eine fehlerhafte oder sehr langsame POP3-Mail (`-ERR` bei `RETR`, 90-s-Grenze) blockiert alle älteren; Fehlversuche je Zeile zählen und die Mail ans Ende stellen oder nur mit Kopfzeilen führen.
- B5: Zuordnung nach UIDL-Verlust (`TOP` je Servermail) speichert keinen Fortschritt und wird bei sehr großen Postfächern nie fertig.
- A2-Rest: `saveAndReset` vergisst die UIDLs vor dem Speichern des neuen Servers; scheitert das Speichern, sind die UIDLs des alten Servers vergessen (kein Datenverlust, aber offene Zeilen gehen verloren und werden leise neu geholt). Der Test dafür war nicht rot zu bekommen.
- Klein: veraltete Zeile beim Setzen der Gone-Marke im `Pop3Syncer` (gezieltes `UPDATE` besser); eine einmal in der Serverliste fehlende UIDL führt zur Doppelung; ein Graph-Deltaelement mit nur einem Teil der Felder (z. B. nur Text) wird nicht als teilweise erkannt; `MANUAL` zählt als 60 Minuten bei „Postfach in Benutzung“ (`ProtoSync.kt:187`); Konto löschen mit Absturz mittendrin lässt Dateien liegen; `resetAccount` lässt `pop3_mails`-Zeilen; gemischte IMAP/POP3-Verschiebung nennt den Server; `parseRawMail` lässt das Dateihandle offen (Test braucht unter Windows `System.gc()`).

**Worker 4E teilweise fertig (23.12.2026), lokal auf `sLuCHaa/android-plan`, nicht gepusht.** Aufgabe 14 fertig: `4760fce` (`testgraph.py` mit 18 Tests), `a54fb27` (Variante `-PprudiiLokalGraph`, `LocalGraph` in `src/standard` und `src/lokal`, öffentlicher `OkHttpGraphClient(clock, baseUrl)`, `testapp.md`). Die normale APK enthält die Testanmeldung nicht (apkanalyzer geprüft). Aus dem Stand von 4D behoben, je test-first: B2 (`ed948e8`, Fehlversuche je UIDL in `Pop3StateStore`, Fehlermail wird zuletzt geholt) und B5 (`cf99c54`, Zuordnung speichert Fortschritt, höchstens 60 s je Lauf, setzt im nächsten Lauf fort; ein unvollständiger Abgleich zählt für `continueFirstFetch` nicht als Fortschritt, das Fortsetzen kommt erst im nächsten geplanten Lauf).

**Aufgabe 15 (Gerätetest) nur teilweise, im Emulator ohne Fenster (`-no-window -gpu swiftshader_indirect`, mit Fenster stürzte er ab), kein App-Fehler gefunden.**
- Bestanden: Outlook mit 3.000 Mails (erster Abruf vollständig, ohne Doppelte, auch nach Abbruch mittendrin; Archiv, Systemordner, Unterordner); Verschieben, Lesen, Löschen und neue Mail am „PC“ (verschobene Mail genau einmal); 429 mit 120 s (Mail kommt danach von selbst); Offline-Aktionen Gelesen, Stern, Archiv, Papierkorb und Rückgängig, nachgeholt nach Ablauf der Sperre (Offline nur über die 429-Sperre nachgestellt, nicht per Flugmodus); Ansichten hell, dunkel, quer am Tablet-AVD.
- Teilweise: 410 (keine Doppelten, keine Meldung für alte Mails; neue Mail kam erst im zweiten Abruf, das passt zu „nach 410 meldet die Runde 0“; 410 mit wartender Aktion nicht geprüft); in der 429-Sperre ging keine Anfrage: nicht belegt, der Testserver protokolliert keine Anfragen.
- **Nicht geprüft:** alle POP3-Punkte am Gerät (Dovecot in WSL hat kein `dovecot-pop3d`: Abruf 200, „Ältere laden“, UIDL neu, Löschregeln, Abbruch); Update über `fa2deec`; „Ältere laden“ für die 2.000 alten IMAP-Mails und geteilter Bildschirm (Etappe 3); Breiten 400/700/1280 dp; Flugmodus.
- **Nächster Schritt:** `dovecot-pop3d` in WSL einrichten (oder anderen POP3-Server) und die offenen Punkte nachholen; Probelauf mit echten Konten bleibt offen. Der Gerätetest ist damit **nicht abgenommen**.

**POP3 im Emulator geprüft (23.12.2026), kein App-Fehler.** Server: `docs/android/messung/testpop3.py` (TLS, 5.000 erfundene Mails, nur über `adb reverse`; Dovecot in WSL hat kein `dovecot-pop3d`, sudo fehlt). Bestanden: erster Abruf holt 200, „Ältere laden“ holt 200 mehr (400, keine doppelten); alle UIDL neu: gleiche Anzahl, alle 400 Mails wieder zugeordnet, Sterne und Gelesen unverändert; „Nach dem Abruf löschen“ zeigt den Warnkasten und löscht auf dem Server genau die geholten Mails (4.600 bleiben); App mitten im Abruf beendet (150 neue Mails): danach 550 Mails ohne doppelte, alle 550 auf dem Server gelöscht. Nicht am Gerät geprüft: Flugmodus oder Server aus mitten im Löschen (nur Unit-Tests), „Nach N Tagen“, Update über `fa2deec`, Breiten 400/700/1280 dp, Etappe-3-Punkte (2.000 alte IMAP-Mails, geteilter Bildschirm), 410 mit wartender Aktion. Ungeprüft bleibt auch alles mit echten Konten („Sofort“, Messung).
