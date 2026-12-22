# Etappe 3: Daten, Abgleich für IMAP und Gmail – Bauplan

> **Für Worker:** PFLICHT: Skill `superpowers:subagent-driven-development`, eine Aufgabe nach der anderen, je Aufgabe ein frischer Teil-Agent. Haken (`- [ ]`) zeigen den Stand. Lies nur deinen Worker-Abschnitt, die Abschnitte 1 bis 5 und den „Stand“ am Ende.

**Ziel:** Mails aus IMAP- und Gmail-Konten liegen sicher und vollständig auf dem Gerät. Gelesen, Stern, Archivieren und Löschen gehen auch offline. Die App zeigt das in einer Mailliste nach den Mockups.

**Aufbau:** Eine Room-Datenbank ist die einzige Quelle für die Oberfläche. `ImapSyncer` füllt sie in kleinen Stücken und merkt sich nach jedem Stück, wo er war. Aktionen landen zuerst in der Warteschlange `pending_ops` und wirken sofort in der Anzeige; `PendingOpRunner` bringt sie danach auf den Server.

**Technik:** Kotlin 2.5.0, Room 2.8.5 mit KSP 2.3.16, Paging 3.5.3, Material 3 Adaptive 1.3.0, vorhandenes Angus Mail 2.0.5. Tests: GreenMail 2.1.18, Robolectric 4.18.1, Turbine 1.2.1.

**Grundlage:** `docs/android/plan.md`, Abschnitt „Etappe 3“, Regeln 4.3. Oberfläche: `git show sLuCHaa/android-mockups:docs/android/mockups.html` (Commit `9f0ee9d`), Abschnitte `posteingang`, `ordner`, `tablet`, `umsetzung`.

---

## 1. Was der Besitzer liefert

**Zum Bauen und Prüfen nichts.** Er muss kein Konto neu anmelden und kein Passwort eingeben.

| Worker | Aufgaben | Braucht vom Besitzer |
|---|---|---|
| **3A** Review und Datenbank | 1 bis 3 | nichts |
| **3B** Abruf über IMAP und Gmail | 4 bis 6 | nichts |
| **3C** Aktionen, auch offline | 7 bis 9 | nichts |
| **3D** Oberfläche | 10 bis 13 | nichts (Schriften: siehe offene Fragen) |
| **3E** Gerätetest ohne echte Konten | 14 | Tablet an PC 1 **oder** die Erlaubnis, einen Emulator zu installieren |

**Später, nicht Teil dieser Etappe:** der Probelauf mit echten Konten bei Gmail, GMX, WEB.DE und einem eigenen Server. Er gehört zur Abnahme in `plan.md` und bleibt bis dahin offen.

## 2. Regeln für alle Aufgaben

- Pfade: `DATA` = `android/core/data/src/main/kotlin/com/prudii/mail/data`, `MAIL` = `android/core/mail/src/main/kotlin/com/prudii/mail/mail`, `SYNC` = `android/core/sync/src/main/kotlin/com/prudii/mail/sync`, `PROTO` = `android/app/src/main/kotlin/com/prudii/mail/proto`, `UI` = `android/core/ui/src/main/kotlin/com/prudii/mail/ui`, `INBOX` = `android/feature/inbox/src/main/kotlin/com/prudii/mail/inbox`. Tests liegen im selben Paket unter `src/test`.
- Module hängen nur in dieser Richtung ab: `app → feature/inbox → core/sync → core/mail → core/data`. `app` und `feature/inbox` nutzen dazu `core/ui`, das selbst von keinem anderen Modul abhängt.
- `minSdk 29`, `targetSdk 36`, `compileSdk 37`, JDK-Ziel 17. Versionen nur in `android/gradle/libs.versions.toml`.
- **Vorhandene Konten werden nie gelöscht.** App-ID, Signatur, Keystore-Schlüssel und die Einstellungen `proto-accounts` bleiben. Nie `adb uninstall`, nie `pm clear`, nie „Daten löschen“ bei `com.prudii.mail.debug`.
- Die Datenbank wird nie stillschweigend neu angelegt: kein `fallbackToDestructiveMigration`.
- Wartende Aktionen werden nie still gelöscht. Was als erledigt gilt, steht in Entscheidung 6.
- Betreffs, Adressen, Ordnernamen und Mailinhalte stehen nie im Log und nie in Exceptions. Neue Logwörter in `SyncWord.all` eintragen.
- **Das Repo ist öffentlich:** keine Adressen, keine Kontodaten, keine Beschreibung von Sicherheitsschwächen, auch nicht in Commits oder im „Stand“. Solche Befunde gehen nur an den Koordinator.
- Neue Bildschirme in 7 Sprachen: `values` (en), `values-de`, `-es`, `-fr`, `-pt`, `-ru`, `-zh`. Begriffe aus `src/locales/*.json` übernehmen. Der Testbildschirm bleibt deutsch.
- Test zuerst: jeden neuen Test einmal rot sehen. Prüfung am Ende jeder Aufgabe in `android/`: `./gradlew testDebugUnitTest lintDebug`. Erwartet: `BUILD SUCCESSFUL`.
- Je Aufgabe mindestens ein lokaler Commit, ohne Co-Authored-By-Zeile. Kein Push.
- Modell: Sonnet mit medium. Ausnahmen stehen beim Worker.

## 3. Was schon geklärt ist

Nicht noch einmal suchen.

**Bibliotheken** (Maven, 22.12.2026):
- Room 2.8.5 (`room-runtime`, `room-paging`, `room-testing`, `room-compiler`), Paging 3.5.3 und Adaptive 1.3.0 sind veröffentlicht. KSP steht bei 2.3.16. Ob KSP 2.3.16 mit Kotlin 2.5.0 und dem eingebauten Kotlin von AGP 9.5.3 baut, ist **nicht ausprobiert**, das zeigt Aufgabe 2 als Erstes.
- Hilt und Navigation3 kommen erst in Etappe 6. Die Klassen werden wie bisher in `ProtoSync` von Hand verbunden.

**Angus Mail 2.0.5**, Klasse `IMAPProtocol` (darauf baut `ImapWire` in `MAIL/imap/ImapSession.kt`):
- Vorhanden: `list`, `select`, `examine`, `uidexpunge`, `moveuid`, `copyuid`, `getFetchItems` (überschreibbar, für `X-GM-MSGID`).
- `fetch`, `storeFlags`, `move` und `search` arbeiten mit **Folgenummern**, nicht mit UIDs. Für `UID FETCH`, `UID SEARCH`, `UID STORE`, `UID MOVE` und `UID COPY` `command(…)` nehmen.
- Kein eigenes Gmail-Paket (`gimap`) im Projekt, es wird auch nicht gebraucht.

**GreenMail 2.1.18:** kann `MOVE`, `COPY`, `UIDPLUS`, `SEARCH`. Kann **kein** `SPECIAL-USE` und kein `X-GM-…`. Dafür `ScriptedImapServer` in den Tests von `core/mail` erweitern.

**Vorhandener Code:**
- `ImapSession` öffnet, meldet an und bricht sauber ab (Abbruch schließt den Socket). Neue Befehle dort ergänzen, keinen zweiten Verbindungsweg bauen. Das einmalige Erneuern eines Tokens macht `Attempt` in `AngusImapClient`.
- `SyncRunner` beendet einen Lauf nach 90 s (`RUN_LIMIT_MILLIS`). Ein großer erster Abruf passt da nicht hinein und muss fortsetzbar sein.
- `ProtoAccountStore.read()` liefert bei beschädigten Einstellungen eine **leere Liste**. Eine fehlende Zeile heißt also nicht „gelöscht“.
- Farben für hell und dunkel stehen schon in `PROTO/PrudiiTheme.kt`.
- Avatar-Farben und Initialen: `src/lib/gradientFromEmail.ts`. Kontofarben: `ACCOUNT_COLORS` in `src/components/settings/SettingsPanel.tsx:113`. Ordnerarten nach Namen: `detect_folder_type` in `src-tauri/src/imap/mod.rs:273`.
- Auf dem Desktop gehen Aktionen nach 10 Fehlversuchen verloren (`plan.md` 1.3). Das wird nicht übernommen.

**Geräte:** DESKTOP-187I9HT hat kein Tablet, keinen Emulator und kein System-Image, aber die Datei des Test-Schlüssels. Das Tablet hängt an PC 1.

## 4. Entscheidungen

Die Schnittstellen aus `plan.md` gelten. Dazu kommt:

1. **Umfang:** Datenbank, Abruf und Aktionen für IMAP und Gmail, dazu Mailliste, Ordner und eine einfache Textansicht. **Nicht dabei:** HTML-Ansicht, Anhänge öffnen, Benachrichtigungen, Suchfeld (Etappe 6), Schreiben (7), Mails aus Outlook und POP3 (4), Ordner anlegen und Papierkorb leeren. Für nicht Gebautes gibt es keinen Knopf, auch nicht „Verfassen“.
2. **Konten bleiben in `proto-accounts`.** `AccountEntity` ist nur ein Spiegel mit Name und Farbe, damit Mails zu einem Konto gehören. Der Spiegel legt an und ändert, löscht aber nie. Mails eines Kontos verschwinden nur, wenn der Nutzer das Konto löscht. Der Umzug der Konten kommt mit Etappe 5.
3. **Die Warteschlange überdeckt den Serverstand.** Eine Aktion ändert die Mail-Zeile nicht. Die Abfragen rechnen sie ein: `READ` und `STAR` ersetzen den Wert, `MOVE` und `DELETE` blenden die Mail aus. So kann kein Abgleich eine Aktion zurückdrehen. „Rückgängig“ und „Verwerfen“ löschen nur die Aktion.
4. **Abruf in Stücken von 100 Mails, neueste zuerst.** Mails und Lesezeichen des Ordners werden in **einer** Transaktion gespeichert. Der erste Abruf nimmt die letzten 90 Tage. „Ältere laden“ holt je 200 weitere.
5. **Nur echte Ablehnungen zählen als Fehlversuch.** Kein Netz, Zeitlimit und abgelaufene Anmeldung zählen nicht, sonst wäre eine Aktion nach einem Tag im Funkloch gescheitert. Nach 10 Ablehnungen: `FAILED`.
6. **Mail auf dem Server schon weg:** `DELETE` ist erreicht. `READ` und `STAR` sind gegenstandslos und enden mit dem Logwort `op-moot`. `MOVE` wird `FAILED` mit Grund `NOT_FOUND`, denn das Ziel wurde nicht erreicht.
7. **Löschen heißt „in den Papierkorb“.** Endgültig gelöscht wird nur, was schon im Papierkorb liegt, nach Rückfrage und nur mit `UID EXPUNGE` für genau diese Mail. Kann der Server das nicht, wird die Mail nur als gelöscht markiert. Ein einfaches `EXPUNGE` gibt es nie, es träfe auch fremde Mails.
8. **Archivieren ist `move`** in den Archivordner, bei Gmail in „Alle Nachrichten“. Hat ein Konto keinen Archivordner oder Papierkorb, sagt die App das und tut nichts. Sie legt keinen Ordner an.
9. **Gmail:** „Alle Nachrichten“, „Markiert“ und „Wichtig“ enthalten Kopien. Sie werden nur geladen, wenn der Nutzer sie öffnet. Über `X-GM-MSGID` zeigt eine gemeinsame Liste jede Mail nur einmal.
10. **Neu gezählt** werden nur ungelesene Mails im Posteingang, die nach dem ersten Abruf ankamen.
11. **Mailtext:** Beim Abruf kommen nur die Textteile, höchstens 512 KB je Teil, immer mit `BODY.PEEK`. Anhänge werden nur mit Name und Größe gemerkt. HTML wird gespeichert, aber bis Etappe 6 nie als HTML angezeigt.
12. **Navigation nach den Mockups**, nicht nach `plan.md` 4.5: Handy mit Schublade, Tablet quer mit schmaler Leiste, Tablet hoch mit Schublade und Lesebereich.

```kotlin
// DATA/db
enum class FolderRole { INBOX, SENT, DRAFTS, ARCHIVE, SPAM, TRASH, ALL, STARRED, IMPORTANT, CUSTOM }
enum class OpType { READ, STAR, MOVE, DELETE }
enum class OpState { WAITING, FAILED }
enum class OpReason { REFUSED, NOT_FOUND }

// MAIL/RemoteActions.kt
/** [knownAttempts] > 0: an earlier try may have reached the server. */
data class RemoteMailRef(val folderPath: String, val remoteId: String, val messageId: String?, val knownAttempts: Int)
sealed interface ActionResult {
    data object Done : ActionResult
    data object Gone : ActionResult          // the mail is not there any more
    data object Refused : ActionResult       // counts as an attempt
    data object RetryLater : ActionResult    // network, time limit, server busy
    data object NeedsLogin : ActionResult
}
interface RemoteActions {
    suspend fun markRead(accountId: String, mail: RemoteMailRef, read: Boolean): ActionResult
    suspend fun star(accountId: String, mail: RemoteMailRef, starred: Boolean): ActionResult
    suspend fun move(accountId: String, mail: RemoteMailRef, targetPath: String): ActionResult
    /** Deletes for good. Moving to the trash is [move]. */
    suspend fun delete(accountId: String, mail: RemoteMailRef): ActionResult
}

// SYNC/PendingOpRunner.kt
data class PendingResult(val done: Int, val waiting: Int, val failed: Int, val needsLogin: Boolean)
```

### Worauf Prüfer besonders achten

1. **Zwei Mails mit derselben Message-ID oder eine ohne** → keine Aktion trifft die falsche Mail; ist sie nicht eindeutig, wird sie `FAILED` (Aufgaben 5 und 7).
2. **Verbindung reißt, nachdem der Server verschoben hat, aber vor der Antwort** → beim nächsten Versuch keine zweite Kopie (Aufgabe 7).
3. **Speicher voll mitten im Abruf** → Lesezeichen bleibt stehen, nächster Lauf holt dieselben Mails, kein Absturz (Aufgabe 5).
4. **Kaputte Mail** (falscher Zeichensatz, kein Datum, 20 MB Text) → sie erscheint mit dem, was lesbar ist, und hält die übrigen nicht auf (Aufgabe 4).
5. **Nutzer tippt schnell hin und her**, während die Aktion gerade läuft → der letzte Tipp gewinnt auf Gerät und Server (Aufgabe 8).

## 5. Ablauf, Push und PR

- Die Worker 3A bis 3E arbeiten nacheinander auf `sLuCHaa/android-plan`. Die Übergabe läuft über lokale Commits und den „Stand“. Jeder Worker lässt am Ende seinen Teil von einem frischen Teil-Agenten prüfen.
- 3A bis 3D laufen auf jedem Rechner. 3E läuft dort, wo Tablet oder Emulator ist. Bei einem Rechnerwechsel muss der Koordinator vorher einen Push freigeben.
- Die Historie wurde neu geschrieben. Nichts Altes mergen, alte Hashes aus `etappe-2.md` nicht benutzen.
- Ob Etappe 1 bis 3 als ein PR gehen, entscheidet der Koordinator. Danach `gh pr merge --auto --merge` und eine Wache, kein Warten auf die CI.

---

# Worker 3A: Review und Datenbank

`ART: bau`, Sonnet, medium. Aufgaben 1 bis 3. Die Prüf-Agenten in Aufgabe 1 laufen mit Opus, `OPUS-GRUND: Nebenläufigkeit und Architektur über den ganzen Branch`.

### Aufgabe 1: Gesamt-Review des Branches

Der Review aus Etappe 2 steht noch aus. Er kommt zuerst, weil alles Weitere auf diesem Code aufbaut.

**Bereich:** `git diff $(git merge-base main HEAD)..HEAD -- android .github` (Basis `5522f3f67`, 133 Dateien, rund 14.000 Zeilen).

- [x] Drei Prüf-Agenten gleichzeitig, jeder liest nur seinen Teil und ändert nichts: (a) `core/sync`, (b) `core/mail` und `core/data`, (c) `app` und CI. Auftrag: Fehler mit Auslöser und Folge als `Datei:Zeile`, nach Schwere sortiert, keine Stilfragen.
- [x] Auftrag (a) zusätzlich: Kann „Sofort“ eine neue Mail melden, ohne dass ein Abruf folgt? Weg: `IdleConnections` → `FetchQueue` → `SyncRunner`. Am Tablet kam 4,5 Minuten lang kein Abruf. Das Diagnose-Log ist eingebaut (`b647822`). Nur belegte Ursachen beheben, sonst bleibt der Punkt offen.
- [x] Die drei Schwachstellen in den Tests von Etappe 2 nachholen: `OTHER_ACCOUNT`-Prüfung, `usesLogin` und `tryTheBellAgain` je einmal kaputt machen. Wird kein Test rot, einen ergänzen. Den Code danach zurücksetzen.
- [x] Jeden Befund selbst am Code prüfen. Echte Fehler mit Test beheben. Kleines, das bleibt, in den „Stand“. Sicherheitsbefunde nur an den Koordinator.
- [x] Prüfung grün. Commit je Thema: `fix(android): <was>`

### Aufgabe 2: Datenbank und Konten-Spiegel

**Dateien:** Neu: `DATA/db/{AppDatabase,AccountEntity,FolderEntity,MailEntity,MailBodyEntity,MailFts,PendingOpEntity,AccountDao}.kt`, `DATA/db/AccountMirror.kt`, `android/core/data/schemas/`, Tests `db/AppDatabaseTest`, `db/AccountMirrorTest`. Ändern: `libs.versions.toml`, `android/build.gradle.kts`, `core/data/build.gradle.kts`.

**Liefert:**
```kotlin
@Entity(tableName = "accounts") data class AccountEntity(@PrimaryKey val id: String, val kind: AccountKind, val name: String, val color: Int, val position: Int)
@Entity(tableName = "folders") data class FolderEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val accountId: String, val path: String, val name: String, val role: FolderRole,
    val selectable: Boolean, val uidValidity: Long?, val syncedUpTo: Long?, /** Everything from here up is loaded; 0: the window is complete. */ val backfillTo: Long?,
    val serverUidNext: Long?, val serverMessages: Int?, val flagsCheckedAt: Long?, val syncedAt: Long?)
@Entity(tableName = "mails") data class MailEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val accountId: String, val folderId: Long, /** Null while the folder is reloaded. */ val remoteId: String?,
    val messageId: String?, val gmailId: String?, val subject: String, val fromName: String, val fromAddress: String, val recipients: String,
    val receivedAt: Long, val preview: String, val read: Boolean, val starred: Boolean, val attachments: List<AttachmentInfo>)
data class AttachmentInfo(val name: String, val bytes: Long)
@Entity(tableName = "mail_bodies") data class MailBodyEntity(@PrimaryKey val mailId: Long, val subject: String, val sender: String, val text: String, val html: String?)
@Entity(tableName = "pending_ops") data class PendingOpEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val accountId: String, val mailId: Long, val type: OpType, val value: Boolean?, val targetFolderId: Long?,
    val revision: Int, /** A try has begun; its answer may be lost. */ val started: Boolean, /** Refusals only. */ val attempts: Int, val state: OpState, val reason: OpReason?, val notBefore: Long, val createdAt: Long)

data class AccountInfo(val id: String, val kind: AccountKind, val name: String)
class AccountMirror(private val db: AppDatabase) {
    /** Adds and updates, never deletes. */
    suspend fun update(accounts: List<AccountInfo>)
    /** Only when the user deletes the account. */
    suspend fun delete(accountId: String)
}
fun openDatabase(context: Context): AppDatabase   // "prudii.db"
```

Indizes: `folders(accountId, path)` eindeutig, `mails(folderId, remoteId)` eindeutig, `mails(folderId, receivedAt)`, `mails(accountId, messageId)`, `pending_ops(mailId, type)` eindeutig, `pending_ops(accountId, state)`. Fremdschlüssel mit `CASCADE`: Ordner und Aktionen → Konto, Mail → Ordner, Text → Mail. **Kein** `CASCADE` von Mail auf Aktion.

- [x] Zuerst nur KSP und Room einbauen und `./gradlew :core:data:assembleDebug` laufen lassen. Scheitert KSP 2.3.16, die nächste passende stabile Version nehmen und im „Stand“ vermerken.
- [x] Fehlschlagende Tests schreiben (Robolectric, Datenbank in einer Datei):
  - `mirrorNeverDeletes`: Konto A mit einer Mail, dann `update(emptyList())` → Konto und Mail noch da.
  - `mirrorKeepsColor`: neuer Name bei gleicher ID → Name neu, Farbe gleich. Neue Konten bekommen die nächste freie Farbe aus `ACCOUNT_COLORS`.
  - `deleteRemovesOnlyThisAccount`: A gelöscht → Ordner, Mails, Texte und Aktionen von A weg, die von B da.
  - `searchFindsSubjectSenderAndText`: FTS4 mit `unicode61` findet „Müller“ über „müller“ im Text; nach dem Löschen der Mail kein Treffer.
  - `sameUidTwiceIsRefused`: gleiche `folderId` und `remoteId` → Konflikt. Zwei Zeilen mit `remoteId = null` sind erlaubt.
  - `schemaIsExported`: `MigrationTestHelper` öffnet Version 1.
- [x] Laufen lassen, erwartet: rot. `./gradlew :core:data:testDebugUnitTest --tests '*AppDatabaseTest' --tests '*AccountMirrorTest'`
- [x] Umsetzen. `MailFts` ist `@Fts4(contentEntity = MailBodyEntity::class)` über `subject`, `sender`, `text`; Room legt die Trigger an.
- [x] Tests grün, Prüfung grün. Commit: `feat(android): mail database`

### Aufgabe 3: Speichern, Lesen und Überdecken

**Dateien:** Neu: `DATA/db/{MailDao,FolderDao,PendingOpDao}.kt`, `DATA/{MailStore,MailRepository}.kt`, Tests `MailStoreTest`, `MailRepositoryTest`.

**Liefert:**
```kotlin
data class MailFlags(val read: Boolean, val starred: Boolean)
data class NewMail(val remoteId: String, val messageId: String?, val gmailId: String?, val subject: String, val fromName: String, val fromAddress: String, val recipients: String,
    val receivedAt: Long, val flags: MailFlags, val attachments: List<AttachmentInfo>, val text: String, val html: String?)
data class RemoteFolder(val path: String, val name: String, val role: FolderRole, val selectable: Boolean)

/** Writing side, for the syncers. Every function is one transaction. */
class MailStore(private val db: AppDatabase) {
    /** Folders missing on the server go, unless an action waits in them. */
    suspend fun putFolders(accountId: String, folders: List<RemoteFolder>): List<FolderEntity>
    /** Returns the ids of rows that did not exist before. */
    suspend fun putPage(folder: FolderEntity, mails: List<NewMail>): List<Long>   // also writes the cursors of [folder]
    /** [present]: every UID the server has from [fromUid] to [toUid]. Rows missing there are removed. */
    suspend fun reconcile(folderId: Long, fromUid: Long, toUid: Long, present: Map<Long, MailFlags>)
    suspend fun startReload(folderId: Long, uidValidity: Long)     // remoteId = null, cursors = null
    suspend fun finishReload(folderId: Long)                       // drops rows still without remoteId; their ops: FAILED, NOT_FOUND
}

data class MailRow(val id: Long, val accountId: String, val accountColor: Int, val fromName: String, val fromAddress: String, val subject: String, val preview: String,
    val receivedAt: Long, val read: Boolean, val starred: Boolean, val hasAttachments: Boolean)
sealed interface MailScope { data class Folder(val id: Long) : MailScope; data class AllOf(val role: FolderRole) : MailScope; data class Starred(val accountId: String?) : MailScope }
enum class MailFilter { ALL, UNREAD, STARRED, ATTACHMENTS }
data class FolderRow(val id: Long, val accountId: String, val name: String, val role: FolderRole, val unread: Int, val syncedAt: Long?, val loading: Boolean)
data class MailText(val row: MailRow, val recipients: String, val text: String, val attachments: List<AttachmentInfo>)
data class FailedOp(val id: Long, val type: OpType, val reason: OpReason, val subject: String, val accountName: String)

/** Reading side, for the screens. Pending actions are already applied. */
class MailRepository(private val db: AppDatabase) {
    fun mails(scope: MailScope, filter: MailFilter): PagingSource<Int, MailRow>
    fun folders(): Flow<List<FolderRow>>
    fun accounts(): Flow<List<AccountEntity>>
    fun mail(id: Long): Flow<MailText?>
    fun failedOps(): Flow<List<FailedOp>>
}
```

Damit eine gescheiterte Aktion ihren Betreff behält, wird eine Mail-Zeile mit Aktion bei `reconcile` und `finishReload` nicht entfernt. Sie bekommt `remoteId = null` und verschwindet mit ihrer letzten Aktion.

- [x] Fehlschlagende Tests schreiben:
  - `readOverlayWins`: Mail ungelesen, Aktion `READ=true` → Zeile gelesen, Zähler des Ordners 0. Danach `reconcile` mit `read=false` → weiter gelesen.
  - `moveHidesTheMail`: Aktion `MOVE` oder `DELETE`, auch `FAILED` → nicht in der Liste. Aktion gelöscht → wieder da, an derselben Stelle.
  - `pageIsAllOrNothing`: Fehler bei der 50. Mail → keine Mail und kein Lesezeichen gespeichert.
  - `pageTwiceIsHarmless`: dieselbe Seite zweimal → gleich viele Zeilen, zweites Ergebnis leer.
  - `reconcileOnlyInRange`: UID 5 fehlt bei Bereich 10 bis 20 → bleibt. UID 12 fehlt → weg.
  - `reloadKeepsIdsByMessageId`: nach `startReload` kommt dieselbe Mail mit neuer UID → gleiche `id`, Aktion noch da.
  - `reloadDoesNotGuess`: zwei Zeilen mit gleicher Message-ID → Zuordnung nur bei gleichem `receivedAt`, sonst neue Zeile. Ohne Message-ID immer neue Zeile.
  - `gmailCopyShowsOnce`: gleiche `gmailId` in zwei Ordnern → in `Starred` und `AllOf` genau eine Zeile.
  - `accountDeletedMeanwhile`: `putPage` für ein gelöschtes Konto → leeres Ergebnis, kein Absturz.
  - `listUsesTheIndex`: `EXPLAIN QUERY PLAN` für einen Ordner nennt den Index auf `folderId, receivedAt`.
- [x] Laufen lassen, erwartet: rot. `./gradlew :core:data:testDebugUnitTest --tests '*MailStoreTest' --tests '*MailRepositoryTest'`
- [x] Umsetzen. Vorschau: die ersten 200 Zeichen des Textes, Leerraum zusammengefasst.
- [x] Tests grün, Prüfung grün. Commit: `feat(android): store and read mails`. „Stand“ schreiben.

---

# Worker 3B: Abruf über IMAP und Gmail

`ART: bau`, Sonnet, medium. Aufgaben 4 bis 6.

### Aufgabe 4: IMAP-Befehle zum Laden

**Dateien:** Neu: `MAIL/imap/{ImapMailbox,FolderRoles,MailParts}.kt`, Tests `ImapMailboxTest`, `FolderRolesTest`, `MailPartsTest`. Ändern: `MAIL/imap/{ImapSession,ImapClient,AngusImapClient}.kt`, `ScriptedImapServer.kt`.

**Liefert:**
```kotlin
interface ImapClient { /* inboxState and idle stay */
    /** One connection for [work]. A rejected token is renewed once, before [work] starts. */
    suspend fun <T> mailbox(config: ImapConfig, work: suspend ImapMailbox.() -> T): T
}
interface ImapMailbox {
    val isGmail: Boolean                       // capability X-GM-EXT-1
    suspend fun folders(): List<RemoteFolder>
    suspend fun status(path: String): FolderState
    suspend fun open(path: String, writable: Boolean): FolderState
    /** UIDs of the open folder, ascending. */
    suspend fun uidsSince(day: LocalDate): List<Long>
    suspend fun uidsAbove(uid: Long): List<Long>
    suspend fun uidsBelow(uid: Long): List<Long>
    suspend fun uidsByMessageId(messageId: String): List<Long>
    suspend fun flags(fromUid: Long, toUid: Long): Map<Long, MailFlags>
    suspend fun mails(uids: List<Long>): List<NewMail>
}
fun folderRole(path: String, attributes: List<String>, delimiter: Char?): FolderRole
```

- [ ] Fehlschlagende Tests schreiben:
  - `loadsPlainAndHtml` (GreenMail): Text, HTML, Umlaute in Betreff und Absender, Anhang mit Name und Größe. Danach ist die Mail auf dem Server **weiter ungelesen**.
  - `attachmentIsNotLoaded` (Testserver mit Befehlsliste): kein Abruf des Anhang-Teils.
  - `uidsAboveSkipsTheLast`: höchste UID 7, `uidsAbove(7)` → leer. (`8:*` liefert auf dem Server trotzdem Mail 7.)
  - `brokenMailDoesNotStopTheOthers`: unbekannter Zeichensatz, fehlendes Datum, kaputte Struktur zwischen zwei guten Mails → alle drei kommen. Ohne Datum gilt `INTERNALDATE`.
  - `hugeTextIsCut`: 20 MB Text → höchstens 512 KB angefordert.
  - `htmlOnlyGetsText`: nur HTML → `text` ohne Tags, ohne Inhalt von `<style>` und `<script>`.
  - `rolesFromAttributes`: `\Sent`, `\Trash`, `\Junk`, `\Drafts`, `\Archive`, `\All`, `\Flagged`, `\Important`. `rolesFromNames`: die Namen aus `detect_folder_type`, außer „Alle Nachrichten“ → dort `ALL` statt Archiv. Attribute schlagen Namen, jede Rolle außer `CUSTOM` gibt es je Konto nur einmal.
  - `noselectIsNotSelectable`, `umlautFolderNames` (Modified UTF-7, Pfad bleibt unverändert für den Server).
  - `messageIdIsQuoted`: Anführungszeichen, Backslash und Zeilenumbruch in der Message-ID → kein zweiter Befehl auf der Leitung.
  - `cancelClosesTheSocket` mitten in `mails`.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*ImapMailboxTest' --tests '*FolderRolesTest' --tests '*MailPartsTest'`
- [ ] Umsetzen auf `ImapSession`. `mails` holt erst `UID FLAGS INTERNALDATE ENVELOPE BODYSTRUCTURE` (bei Gmail dazu `X-GM-MSGID`), dann je Mail die Textteile mit `BODY.PEEK[n]<0.524288>`.
- [ ] Tests grün, Prüfung grün. Commit: `feat(android): imap folders and mails`

### Aufgabe 5: `ImapSyncer`

**Dateien:** Neu: `MAIL/imap/ImapSyncer.kt`, `DATA/AccountLocks.kt`, Test `ImapSyncerTest`.

**Liefert:**
```kotlin
/** One job per account at a time: fetching or sending actions. */
class AccountLocks { suspend fun <T> withAccount(accountId: String, work: suspend () -> T): T }

class ImapSyncer(private val client: ImapClient, private val configs: ImapConfigLookup, private val store: MailStore, private val db: AppDatabase,
    private val clock: () -> Long, private val onTrouble: (ConnectionTrouble) -> Unit) : MailSyncer {
    override suspend fun sync(accountId: String): SyncResult
    /** A folder the user has just opened. */
    suspend fun syncFolder(accountId: String, folderId: Long): SyncResult
    /** 200 more, below the oldest one. False: there are no older ones. */
    suspend fun loadOlder(accountId: String, folderId: Long): Boolean
}
```
Der Aufrufer hält `AccountLocks`, der Syncer selbst nicht.

**Reihenfolge je Ordner:** `UIDVALIDITY` prüfen → neue Mails über `syncedUpTo`, aufsteigend → Merkmale und Gelöschtes im geladenen Bereich → fehlender Teil der 90 Tage unter `backfillTo`, absteigend. Beim ersten Mal ist `syncedUpTo = UIDNEXT - 1`. **Reihenfolge der Ordner:** Posteingang immer zuerst. Andere nur, wenn sich `UIDNEXT` oder die Anzahl laut `STATUS` geändert hat, Mails fehlen oder der letzte Merkmal-Abgleich über 6 Stunden her ist.

- [ ] Fehlschlagende Tests schreiben (GreenMail, wo es geht; sonst ein Fake für `ImapMailbox`):
  - `firstRunLoads90Days`: Mails mit Alter 1, 89 und 91 Tage → zwei geladen, `Ok(0)`.
  - `hundredThousandMails` (Fake): 100.000 UIDs, 300 davon in 90 Tagen → genau 300 geladen, in 3 Stücken, neueste zuerst.
  - `abortAndResume`: Abbruch nach dem 2. von 5 Stücken, währenddessen kommt eine neue Mail → nach dem nächsten Lauf alle Mails genau einmal da.
  - `newMailsCount`: zwei neue ungelesene und eine schon gelesene → `Ok(2)`. Neue Mail in einem anderen Ordner → `Ok(0)`.
  - `newUidValidity`: Ordner neu geladen, wartende Aktion noch an derselben Mail, `Ok(0)`. Liegt die Mail außerhalb der 90 Tage, wird sie über die Message-ID gesucht; findet der Server zwei → Aktion `FAILED`, `NOT_FOUND`.
  - `deletedElsewhere`, `readElsewhere`: am PC geändert → nach dem Abgleich gleich.
  - `cutConnectionDeletesNothing`: Verbindung reißt mitten in `flags` → keine Mail entfernt.
  - `fullDisk`: `SQLiteFullException` beim Speichern → `Failed`, Lesezeichen unverändert, nächster Lauf lädt nach.
  - `loadOlder`: 450 ältere Mails → `true` nach 200, 400 und 450, danach `false`.
  - `olderMailsSurviveSync`: nachgeladene Mails, die älter als 90 Tage sind, bleiben beim nächsten Lauf.
  - `ImapLoginException` → `NeedsLogin`; `ImapUnavailableException` → `Failed` und `onTrouble`; `CancellationException` wird weitergereicht.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*ImapSyncerTest'`
- [ ] Umsetzen.
- [ ] Tests grün, Prüfung grün. Commit: `feat(android): imap sync`

### Aufgabe 6: Besonderheiten von Gmail

**Dateien:** Ändern: `MAIL/imap/{ImapSyncer,ImapMailbox}.kt`, `ScriptedImapServer.kt`. Neu: Test `GmailSyncTest`.

- [ ] Fehlschlagende Tests schreiben, `ScriptedImapServer` spielt Gmail (`X-GM-EXT-1`, `SPECIAL-USE`, `[Gmail]` als `\Noselect`):
  - `twoLabelsCountOnce`: neue Mail in Posteingang und „Alle Nachrichten“ → `Ok(1)`, nach `syncFolder` von „Alle Nachrichten“ weiter keine zweite.
  - `virtualFoldersOnlyWhenOpened`: `sync` öffnet `ALL`, `STARRED` und `IMPORTANT` nicht; `syncFolder` schon.
  - `gmailIdIsStored`: große `X-GM-MSGID` (über 2^63) bleibt als Text erhalten.
  - `readSpreadsToCopies`: Merkmal einer Zeile ändert sich → alle Zeilen desselben Kontos mit gleicher `gmailId` folgen.
  - `imapServerWithoutExtension`: kein `X-GM-MSGID` in der Anfrage.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*GmailSyncTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): gmail labels in sync`. „Stand“ schreiben.

---

# Worker 3C: Aktionen, auch offline

`ART: bau`, Sonnet, medium. Aufgaben 7 bis 9.

### Aufgabe 7: Aktionen auf dem IMAP-Server

**Dateien:** Neu: `MAIL/RemoteActions.kt`, `MAIL/imap/ImapActions.kt`, Test `ImapActionsTest`. Ändern: `MAIL/imap/ImapMailbox.kt`.

**Liefert:** `RemoteActions` und `ActionResult` aus Abschnitt 4, dazu:
```kotlin
class ImapActions(private val client: ImapClient, private val configs: ImapConfigLookup) : RemoteActions
// ImapMailbox, only after open(path, writable = true):
suspend fun setFlag(uid: Long, flag: MailFlag, on: Boolean)   // enum class MailFlag { SEEN, FLAGGED, DELETED }
suspend fun move(uid: Long, targetPath: String)               // UID MOVE; without MOVE: COPY, \Deleted, UID EXPUNGE
suspend fun expunge(uid: Long)                                // UID EXPUNGE; without UIDPLUS: nothing
```

- [ ] Fehlschlagende Tests schreiben (GreenMail; Testserver für fehlende Fähigkeiten):
  - `markRead`, `star`: an und aus, auf dem Server sichtbar. Fehlt die UID → `Gone`.
  - `moveKeepsOneCopy`: Mail im Ziel, nicht mehr in der Quelle.
  - `lostReplyMakesNoSecondCopy`: Server verschiebt, Verbindung reißt vor der Antwort → `RetryLater`. Zweiter Versuch mit `knownAttempts = 1` findet die Message-ID im Ziel → `Done`, genau eine Kopie.
  - `lostReplyAfterCopy`: ohne `MOVE`, Abriss nach `COPY` → der zweite Versuch kopiert nicht noch einmal, die Quelle ist danach weg.
  - `ambiguousTargetIsNotDone`: UID fehlt, Message-ID ist leer oder kommt im Ziel zweimal vor → `Gone`.
  - `deleteTouchesOnlyThisMail`: eine andere Mail trägt schon `\Deleted` → sie bleibt. Ohne `UIDPLUS` kein `EXPUNGE` in der Befehlsliste.
  - `NO` → `Refused`; `NO [UNAVAILABLE]`, `NO [INUSE]` und Netzfehler → `RetryLater`; Anmeldung abgelehnt → `NeedsLogin`.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*ImapActionsTest'`
- [ ] Umsetzen. Mails mit `\Deleted` zeigt `flags` als nicht vorhanden, damit sie auch lokal verschwinden.
- [ ] Tests grün, Prüfung grün. Commit: `feat(android): imap actions`

### Aufgabe 8: Warteschlange

**Dateien:** Neu: `SYNC/{PendingOpRunner,MailActions}.kt`, Tests `PendingOpRunnerTest`, `MailActionsTest`. Ändern: `DATA/db/PendingOpDao.kt`, `SYNC/SyncLog.kt` (`OP_FAILED = "op-failed"`, `OP_MOOT = "op-moot"`).

**Liefert:**
```kotlin
const val MAX_ATTEMPTS = 10
const val UNDO_MILLIS = 5_000L
class PendingOpRunner(private val db: AppDatabase, private val actions: (AccountKind) -> RemoteActions?, private val events: SyncEvents, private val clock: () -> Long) {
    /** The caller holds the account lock. No connection if nothing is due. */
    suspend fun run(accountId: String): PendingResult
}
sealed interface QueueResult { data class Queued(val opIds: List<Long>) : QueueResult; data class NoFolder(val role: FolderRole) : QueueResult }
class MailActions(private val db: AppDatabase, private val clock: () -> Long, private val send: (accountId: String, delayMillis: Long) -> Unit) {
    suspend fun markRead(mailIds: Set<Long>, read: Boolean): QueueResult
    suspend fun star(mailIds: Set<Long>, starred: Boolean): QueueResult
    suspend fun archive(mailIds: Set<Long>): QueueResult
    suspend fun trash(mailIds: Set<Long>): QueueResult
    /** Only for mails in the trash, after the user has confirmed. */
    suspend fun deleteForever(mailIds: Set<Long>): QueueResult
    suspend fun undo(opIds: List<Long>): Boolean      // false: already on its way
    suspend fun retry(opId: Long)                     // WAITING, attempts = 0
    suspend fun discard(opId: Long)
}
```

- [ ] Fehlschlagende Tests schreiben:
  - `offlineReadStaysRead`: ohne Netz gelesen, Abgleich mit Serverstand „ungelesen“ → gelesen. Danach mit Netz → Server gelesen, Aktion weg.
  - `tenRefusalsFail`: 10-mal `Refused` → `FAILED`, Zeile bleibt, Logwort `op-failed`. `retry` → wieder `WAITING`.
  - `offlineNeverFails`: 50-mal `RetryLater` → `WAITING`, `attempts` bleibt 0, `started` ist gesetzt, `knownAttempts` beim nächsten Versuch über 0.
  - `needsLoginStops`: erste Aktion `NeedsLogin` → keine weitere Anfrage für dieses Konto, alle warten.
  - `lastTapWins`: Während `READ=true` läuft, kommt `READ=false` → die Aktion bleibt mit neuer `revision` stehen, der nächste Lauf sendet `false`.
  - `oneFailureDoesNotBlock`: erste Aktion `FAILED`, zweite läuft.
  - `goneFollowsTheRules`: Entscheidung 6 für alle vier Arten.
  - `undoInTime`: innerhalb von 5 s keine Anfrage an den Server. `undo` nach dem Senden → `false`.
  - `moveThenRead`: beide Aktionen an derselben Mail → erst `READ`, dann `MOVE`.
  - `noArchiveFolder` → `NoFolder(ARCHIVE)`, keine Aktion. Bei gemischter Auswahl aus zwei Konten entsteht dann gar keine.
  - `successIsOneTransaction`: Abbruch zwischen Server und Datenbank → Aktion noch da, zweiter Lauf schadet nicht.
  - `kindsWithoutActions`: Outlook und POP3 → `actions` ist `null`, Aktion wartet, kein Absturz.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:sync:testDebugUnitTest --tests '*PendingOpRunnerTest' --tests '*MailActionsTest'`
- [ ] Umsetzen. `started` wird vor der Anfrage gespeichert. `knownAttempts` ist `attempts`, plus 1, wenn `started` schon vorher gesetzt war.
- [ ] Tests grün, Prüfung grün. Commit: `feat(android): offline actions`

### Aufgabe 9: In die App einbauen

**Dateien:** Neu: `app/src/main/kotlin/com/prudii/mail/MailCore.kt`, Tests `MailCoreTest`, `DatabaseSecretsTest`. Ändern: `PROTO/{AccountSyncer,ProtoSync}.kt`, vorhandene Tests dazu.

**Liefert:** `class MailCore(db, repository, actions, syncer, locks)`, erreichbar als `ProtoSync.mail`, dazu:
```kotlin
suspend fun openFolder(folderId: Long)            // syncs it if it is older than 1 minute
suspend fun loadOlder(scope: MailScope): Boolean
```

**Verhalten:** `AccountSyncer` nimmt für IMAP und Gmail statt `ImapProbe` erst `PendingOpRunner`, dann `ImapSyncer`, beides unter `AccountLocks`. Outlook und POP3 bleiben bei ihren Proben. Ist die App sichtbar und der erste Abruf noch nicht fertig, startet gleich der nächste Lauf.

- [ ] Fehlschlagende Tests schreiben:
  - `existingAccountsAppear`: Einstellungen `proto-accounts` im Format von heute mit je einem Konto jeder Art → alle vier im Spiegel, Einstellungen Zeichen für Zeichen unverändert, Zugangsdaten lesbar.
  - `damagedSettingsKeepMails`: `proto-accounts` unlesbar → Mails bleiben in der Datenbank.
  - `noSecretInTheDatabase`: IMAP-Konto mit Passwort und Gmail-Konto mit Fake-Token abrufen → `prudii.db`, `-wal` und `-shm` enthalten weder Passwort noch Token, auch nicht als Base64.
  - `actionsBeforeFetch`: erst senden, dann laden. `NeedsLogin` beim Senden → kein zweiter Anmeldeversuch beim Laden.
  - `flushAndFetchNeverOverlap`: Aktion während eines Abrufs → nie zwei Verbindungen für dieses Konto.
  - `firstFetchContinuesWhileVisible` und `…StopsInBackground`.
  - `deletedAccountLeavesNothing`: Konto während eines Abrufs gelöscht → danach keine Zeile in der Datenbank.
  - `outlookAndPop3StillCount`: Ergebnis wie vorher, keine Mails.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :app:testDebugUnitTest --tests '*MailCoreTest' --tests '*DatabaseSecretsTest'`
- [ ] Umsetzen. `ImapProbe` und `PrefsImapStateStore` entfernen, wenn niemand sie mehr nutzt. `inboxState` und `idle` bleiben für „Sofort“.
- [ ] Tests grün, Prüfung und `./gradlew assembleDebug` grün. Commit: `feat(android): sync mails in the app`. „Stand“ schreiben.

---

# Worker 3D: Oberfläche

`ART: bau`, Opus, medium, `OPUS-GRUND: Stil und Layout nach den Mockups`. Aufgaben 10 bis 13. Die Teil-Agenten für reine Logik laufen mit Sonnet.

Texte und Maße stehen in den Mockups. Hier steht nur, was dort fehlt oder abweicht.

### Aufgabe 10: Gemeinsames Aussehen

**Dateien:** Neu: Modul `android/core/ui` mit `UI/{PrudiiTheme,MailColors,Avatar,PrudiiIcons}.kt`, Schriften in `res/font`, Symbole in `res/drawable`, Tests `AvatarTest`, `MailColorsTest`. Ändern: `settings.gradle.kts`, `PROTO/PrudiiTheme.kt` (entfällt), `MainActivity.kt`, `THIRD_PARTY`-Hinweise, falls vorhanden.

**Liefert:** `PrudiiTheme(content)`; `LocalMailColors` mit `star`, `signal`, `signalContainer`, `warning`, `warningContainer`, `textFaint`; `@Composable fun Avatar(name: String, address: String, size: Dp = 40.dp)`; `fun avatarColors(address: String): Pair<Color, Color>`; `fun initials(name: String, address: String): String`.

- [x] Fehlschlagende Tests: `avatarColors` und `initials` liefern für 10 erfundene Adressen (`…@example.org`) dasselbe wie `src/lib/gradientFromEmail.ts`, Emoji im Namen zerreißt kein Zeichen. Jede Textfarbe hat auf ihrem Grund mindestens 4,5:1, hell und dunkel.
- [x] Laufen lassen, erwartet: rot. `./gradlew :core:ui:testDebugUnitTest`
- [x] Umsetzen. Im Repo liegen nur `woff2`, Android braucht TTF oder OTF. Die Dateien **unverändert vom Hersteller (Fontshare)** nehmen, vorher die Lizenz lesen und beilegen. Erlaubt sie die Weitergabe in einem öffentlichen Repo nicht eindeutig, die Systemschrift nehmen und im „Stand“ vermerken. Nur die benutzten Phosphor-Symbole als Vektoren übernehmen, MIT-Text beilegen.
- [x] Tests grün, Prüfung grün. Commit: `feat(android): shared look`

### Aufgabe 11: Mailliste und Zustände

**Dateien:** Neu: Modul `android/feature/inbox` mit `INBOX/{InboxScreen,InboxViewModel,MailRowItem,InboxBanner,DateGroups}.kt`, 7 × `strings.xml`, Tests `InboxViewModelTest`, `InboxScreenTest`, `DateGroupsTest`, `StringsTest`.

**Liefert:**
```kotlin
sealed interface Banner {
    data object Offline : Banner
    data class LoginExpired(val accountId: String, val name: String, val since: Long?) : Banner
    data class Paused(val from: Long, val to: Long) : Banner
    data class FirstFetch(val name: String) : Banner
    data class ActionsFailed(val count: Int) : Banner
}
data class InboxState(val title: String, val scope: MailScope, val filter: MailFilter, val syncing: Set<String>, val upToDate: Int, val accounts: Int, val syncedAt: Long?, val banner: Banner?, val selection: Set<Long>)
/** What the screens need from the app; implemented in `app`. */
interface InboxHost { val states: Flow<HostState>; fun fetchAll(); fun signInAgain(accountId: String); fun fixPause(); fun openAccounts() }
data class HostState(val online: Boolean, val fetching: Set<String>, val needsLogin: Map<String, Long?>, val pause: LongRange?, val countOnly: Set<String>)
enum class DateGroup { TODAY, YESTERDAY, LAST_WEEK, OLDER }
fun dateGroup(receivedAt: Long, now: Long, zone: ZoneId): DateGroup
```

Nur ein Banner zugleich, Vorrang: Anmeldung, gescheiterte Aktionen, angehalten, offline, erster Abruf.

- [x] Fehlschlagende Tests schreiben:
  - `dateGroup`: Mitternacht, Zeitumstellung, Datum in der Zukunft → heute, 7 Tage alt → letzte Woche, 8 Tage → älter.
  - Je Zustand aus den Mockups ein Test auf Titelzeile, Text und Knopf: aktuell, lädt, offline, Anmeldung abgelaufen, erster Abruf, angehalten, leer.
  - `noAccounts`: Hinweis und Knopf zum Anlegen, der zum vorhandenen Kontobildschirm führt.
  - `countOnlyAccount`: nur Outlook oder POP3 → „Mails aus diesem Konto zeigt Prudii noch nicht.“ statt „Alles erledigt“.
  - `emptyFilterIsNotDone`: Filter „Ungelesen“ ohne Treffer → „Keine ungelesenen Nachrichten“.
  - `loadOlder`: Knopf am Ende der Liste, weg nach `false`, offline mit Hinweis.
  - `rowIsSpoken`: TalkBack liest Absender, ungelesen, Betreff, Zeit, Anhang und Stern als einen Satz.
  - `newMailKeepsThePlace`: neue Mail kommt, während die Liste gescrollt ist → Scrollstelle bleibt.
  - `StringsTest`: alle 7 Sprachen haben dieselben Schlüssel und Platzhalter.
  - Alle Bildschirmtests bei 400, 700 und 1280 dp, dazu einmal mit Schriftgröße 200 %.
- [x] Laufen lassen, erwartet: rot. `./gradlew :feature:inbox:testDebugUnitTest`
- [x] Umsetzen. `MainActivity` startet mit der Liste. Der Testbildschirm bleibt unverändert erreichbar.
- [x] Tests grün, Prüfung grün. Commit: `feat(android): mail list`

### Aufgabe 12: Ordner, Tablet und Textansicht

**Dateien:** Neu: `INBOX/{FolderDrawer,FolderRail,MailLayout,MailTextScreen}.kt`, Tests `FolderDrawerTest`, `MailLayoutTest`, `MailTextScreenTest`.

- [x] Fehlschlagende Tests schreiben:
  - Schublade: oben die Konten, darunter Ordner. Tipp auf ein Konto wechselt die Ordner, die Schublade bleibt offen. „Alle“ zeigt zusammengefasste Ordner. Reihenfolge: Posteingang, Gesendet, Entwürfe, Archiv, Spam, Papierkorb, dann eigene. Unten „Konten und Abruf“ zum Testbildschirm.
  - Leerer Ordner und leerer Papierkorb zeigen den passenden Text.
  - Breite 400: eine Spalte. 1280 × 800: Leiste, Liste und Mail. 800 × 1280: Liste und Mail, Leiste hinter dem Menü. 700 × 500 im geteilten Bildschirm: eine Spalte.
  - Drehen und Neuaufbau behalten Mail, Ordner, Filter und Scrollstelle.
  - Zurück: bei einer Spalte von der Mail zur Liste, dann zum Posteingang, dann aus der App.
  - Öffnen einer ungelesenen Mail erzeugt genau eine Aktion `READ`, auch offline.
  - Textansicht: Betreff, Absender, Empfänger, Zeit, Text, Namen der Anhänge und „Anhänge und Formatierung kommen später.“ Links im Text sind nicht antippbar. Enthält der Text `<b>`, steht er so da.
  - Die offene Mail wird am PC gelöscht → Hinweis statt leerer Fläche.
- [x] Laufen lassen, erwartet: rot. `./gradlew :feature:inbox:testDebugUnitTest`
- [x] Umsetzen mit `ListDetailPaneScaffold`. Hochformat mit 800 dp braucht die zweite Spalte ausdrücklich, von selbst kommt sie erst ab 840 dp.
- [x] Tests grün, Prüfung grün. Commit: `feat(android): folders and tablet layout`

### Aufgabe 13: Aktionen in der Oberfläche

**Dateien:** Neu: `INBOX/{SelectionBar,FailedActionsSheet}.kt`, Tests `SelectionTest`, `FailedActionsTest`. Ändern: `InboxScreen.kt`, `InboxViewModel.kt`, `MailTextScreen.kt`.

- [x] Fehlschlagende Tests schreiben:
  - Wischen nach rechts archiviert, nach links legt in den Papierkorb. „Rückgängig“ holt die Mail zurück. Kam es zu spät: „Schon auf dem Server. Du findest die Mail im Archiv.“
  - Jede Wisch-Aktion gibt es auch als TalkBack-Aktion und in der Auswahl.
  - Langer Druck startet die Auswahl, „3 ausgewählt“, Menü mit den vier Einträgen aus den Mockups. Zurück beendet nur die Auswahl. Sie überlebt das Drehen.
  - `NoFolder(ARCHIVE)` → „Dieses Konto hat keinen Archivordner.“, die Mail bleibt in der Liste.
  - Im Papierkorb heißt Löschen „Endgültig löschen“ und fragt vorher.
  - Banner „2 Aktionen haben nicht geklappt“ öffnet die Liste: Betreff, Konto, was geplant war, Grund, **„Nochmal“** und **„Verwerfen“**. „Verwerfen“ sagt vorher, was dann gilt, zum Beispiel „Die Mail liegt wieder im Posteingang“.
- [x] Laufen lassen, erwartet: rot. `./gradlew :feature:inbox:testDebugUnitTest`
- [x] Umsetzen. Prüfung und `./gradlew assembleDebug` grün. Commit: `feat(android): swipe, select and undo`. „Stand“ schreiben.

---

# Worker 3E: Gerätetest ohne echte Konten

`ART: bau`, Sonnet, medium. Aufgabe 14. Auf PC 1 mit Tablet oder auf einem Rechner mit Emulator.

### Aufgabe 14: Eigene Test-Variante, Gerätetest, Doku

Der Test läuft in einer **zweiten App** neben der vorhandenen. So bleiben deren Konten unberührt.

**Dateien:** Ändern: `android/app/build.gradle.kts`, `docs/android/testapp.md`, `docs/android/plan.md` (Stand), diese Datei. Neu: `docs/android/messung/testpostfach.py` mit Test.

- [ ] Gradle-Schalter `-PprudiiLokal`: App-ID `com.prudii.mail.debug.lokal`, Name „Prudii Lokal“. Dazu `-PprudiiLokalCa=<Datei>`: Nur diese Variante vertraut dem Test-Zertifikat, es kommt nie ins Repo. **Kein Zertifikat auf dem Gerät installieren**, denn ihm würde auch die vorhandene App vertrauen. Ohne Schalter ändert sich nichts. Prüfen mit `aapt2 dump packagename <apk>`.
- [ ] `testpostfach.py`: füllt ein Postfach auf `localhost` über IMAP `APPEND` mit erfundenen Mails (`--count`, `--days`, Umlaute, HTML, Anhänge). Verweigert jeden anderen Server.
- [ ] Vor dem Test: `adb shell pm path com.prudii.mail.debug` notieren. Lokalen Mailserver (GreenMail) mit einem Test-Zertifikat für `localhost` starten und über `adb reverse` verbinden. Schritt 2 aus `testapp.md` (Zertifikat installieren) entfällt. Konto und Passwort dort sind erfunden, der Besitzer gibt nichts ein.
- [ ] Prüfen und Ergebnis je Punkt notieren:
  - 3.000 Mails in 90 Tagen und 2.000 ältere: Zeit bis zur ersten lesbaren Mail, Zeit bis fertig, Anzahl stimmt.
  - App mitten im ersten Abruf mit `adb shell am force-stop …lokal` beenden → danach vollständig, keine doppelten.
  - Flugmodus: lesen, Stern, archivieren, löschen → Netz an → Server stimmt überein.
  - Server aus und wieder an, falsches Passwort am Server, `UIDVALIDITY` durch neu angelegten Ordner.
  - „Sofort“ mit dem lokalen Server: 5 Mails im Abstand von 2 Minuten, Bildschirm aus. Je Mail die Zeit bis zum Abruf und die Diagnose-Wörter aus dem Protokoll notieren.
  - Hell, dunkel, hoch, quer, geteilter Bildschirm, TalkBack: Screenshots neben die Mockups halten, Abweichungen beheben.
- [ ] Update der vorhandenen App nur, wenn die Signatur passt: `adb install -r`. Meldet Android eine andere Signatur, **abbrechen und nicht deinstallieren**. Klappt es: alle Konten noch da, keine neue Anmeldung nötig.
- [ ] Am Ende nur `com.prudii.mail.debug.lokal` entfernen.
- [ ] `testapp.md` anpassen: Die App zeigt jetzt Mails und ändert auf dem Server Gelesen, Stern und Ordner. Der alte Satz „Auf dem Server ändert und löscht sie nichts“ stimmt dann nicht mehr.
- [ ] Prüfung und `./gradlew assembleDebug` grün. Commit: `test(android): stage 3 on a device`. „Stand“ schreiben, offene Punkte nach `plan.md`.

**Abnahme der Etappe:** alle Tests grün, Aufgabe 14 ohne offenen Fehler. Der Probelauf mit echten Konten bleibt als offen vermerkt.

---

## Antworten des Besitzers (22.12.2026)

1. **Gerätetest (Aufgabe 14):** darf in einem Emulator auf diesem Rechner laufen, die Installation ist erlaubt, falls er gut funktioniert. Sonst das Tablet.
2. **Schriften Amulya und Synonym:** dürfen als TTF ins öffentliche Repo, sofern die Lizenz es erlaubt. Lizenz vorher prüfen und die Lizenzdatei beilegen. Bis dahin Systemschrift.
3. **Test mit echten Konten:** macht der Besitzer selbst, wenn es fertig ist. Es werden keine Testkonten gebraucht.

## Stand

**22.12.2026, Worker 3A fertig (Aufgaben 1 bis 3), lokal committet, nicht gepusht.** Branch `sLuCHaa/android-plan`, Ausgangspunkt `8ae7cb6`, Stand `97fdcf6`. `./gradlew testDebugUnitTest lintDebug` war nach jedem Thema grün.

**Aufgabe 1 (Review, drei Prüfer):**
- Behoben mit Test: Abruf nach „Sofort“ wird nach einem Fehlschlag einmal wiederholt (`806c0c3`); ein einziger Abrufarbeiter in `FetchQueue` (`63bca1a`); Abruf, solange IDLE nicht bereit ist (`17f318d`); Wartezeit verkürzt Wecker- und Watchdog-Läufe nicht mehr (`ee7b050`); Play-Dienste im Update pausieren Gmail nicht (`7138959`); Netzabriss im IMAP-Befehl gilt als nicht erreichbar (`d1e22ee`); `BAD` beim IDLE-Erneuern gilt als verlorene Verbindung (`7b0ddf2`); klare POP3-Störungen pausieren nicht (`13ff42c`); Graph-Seitengröße (`6822601`, Wirkung nicht gemessen); Token-Anfragen bei Google je Adresse gesperrt (`efe01e2`).
- Die drei Schwachstellen der Etappe-2-Tests sind geprüft: Alle drei Änderungen machten Tests rot, es war kein neuer Test nötig.
- **Offen, bewusst nicht geändert:** (a) Verworfene Abrufanfragen nach zwei Runden (`FetchQueue.kt:71-81`, nur bei Lauf über 180 s oder Store-Fehler); (b) Meldung in einer Server-Pause (nur Outlook über Graph, braucht Wecker im Planer); (c) bei `timeout` fehlt der Wiederholungsversuch; (d) Drehen oder Spaltenwechsel während der Microsoft- oder Google-Anmeldung verliert das Ergebnis (`SignIn.kt`, `ProtoScreen.kt`), größerer Umbau; (e) kleine Befunde N2 bis N6 (hängendes `STOPPED`, Wakelock beim Verbinden, Netzsperre, Lücken im Diagnose-Log); (f) Befund zum Debug-Build und Nutzerzertifikaten geht an den Koordinator; (g) CI baut nie Release; (h) zwei Hinweise zu Outlook/POP3 aus dem Bericht (niedrig).
- **„Sofort“ am Tablet: Ursache weiter offen.** Im Code sind Wege belegt, auf denen eine Meldung ohne Abruf bleibt (siehe oben a, b), aber keiner erklärt die 4,5 Minuten sicher. Wenn „idle-ready“ im Diagnose-Log fehlt, liegt es am Verbinden (Fall M4, jetzt abgefangen). Aufgabe 14 prüft das mit lokalem Server.

**Aufgabe 2:** Room 2.8.5 mit KSP 2.3.16 baut mit Kotlin 2.5.0 und AGP 9.5.3, keine Ausweichversion. `AccountKind` lag schon in `core/data`. Schema 1 liegt in `android/core/data/schemas/`. `ACCOUNT_COLORS` steht als ARGB-Liste in `AccountMirror.kt`. Sind alle 10 Farben vergeben, wiederholen sie sich.

**Aufgabe 3:** `MailStore`, `MailRepository` und die DAOs stehen. Festgelegt beim Bauen: `Starred` schließt Papierkorb und Spam aus; `folders()` zeigt nur wählbare Ordner; `loading` heißt Lesezeichen leer; nach `startReload` zählt eine Zuordnung nur bei gleicher Message-ID und gleichem `receivedAt` und genau einer Zeile; `finishReload` setzt MOVE auf `FAILED/NOT_FOUND`, löscht READ, STAR und DELETE. Bekannt, nicht behoben: Der Ordnerzähler `unread` zählt Gmail-Kopien in „Alle Nachrichten“ doppelt (Aufgabe 6 prüfen); `putPage` schreibt Cursor aus dem übergebenen Ordner zurück, Aufrufer müssen je Ordner nacheinander arbeiten; `putFolders` löscht bei leerer Serverliste alle Ordner ohne Aktion.

**Messung (Etappe 2, Aufgabe 12)** und **Rest von Aufgabe 11:** unverändert offen; der Test mit echten Konten macht der Besitzer selbst.

**Nicht geprüft, zeigt sich beim Bauen:** wie GreenMail mit `SEARCH SINCE` und `INTERNALDATE` umgeht (Aufgabe 5); ob Gmail ein `UID MOVE` nach „Alle Nachrichten“ und in den Papierkorb so behandelt wie erwartet (erst mit echtem Konto).

**22.12.2026, Worker 3B fertig (Aufgaben 4 bis 6), lokal committet, nicht gepusht.** Commits `549cdfd` (imap folders and mails), `19fd8de` und `8312714` (imap sync, Fix), `35438c1` (gmail labels in sync). `./gradlew testDebugUnitTest lintDebug` war nach jeder Aufgabe grün. Je Aufgabe ein Prüfer; bei Aufgabe 5 zwei Important-Befunde behoben (Zählung nur neu angelegter Mails, `failOps` nur für wartende Aktionen), die Fix-Runde wurde nicht eigens nachgeprüft.

**Festgelegt beim Bauen:**
- `ImapClient.mailbox` hat eine Standardimplementierung, die `UnsupportedOperationException` wirft; Fakes in `app` und `core/sync` blieben unberührt. Aufgabe 9 muss `ImapSyncer` mit echtem Client verdrahten.
- `ImapSyncer` zählt „neu“ über `MailStore.unreadAmong(created)`. `MailStore`/`putPage` sind `open` (für den Test „Speicher voll“). `finishReload` überspringt `FAILED`-Aktionen. Neu im Store: `lowestUid`, `hasDetached`, `detachedWithWaitingOps`, `failOps`.
- Bei zwei exakten Message-ID-Treffern nach UIDVALIDITY-Wechsel gehen alle Aktionen der Mail auf `FAILED/NOT_FOUND`. `loadOlder` gibt bei Verbindungs- oder DB-Fehler `false` zurück und meldet `onTrouble`. Kein neues Logwort, `core/mail` kennt `SyncWord` nicht.
- Gmail: `X-GM-MSGID` wird als Text gelesen (als `Long` ergab alles über 2^63 den Wert -1; behoben). `setFlagsOfCopies` gleicht Kopien gleicher `gmailId` im selben Konto an. Der `unread`-Zähler in ALL/STARRED/IMPORTANT zählt nur Mails ohne anderen Ort im Konto (`COUNTED_ONCE`, `FolderDao`); damit ist der Doppelzähler aus Aufgabe 3 behoben.
- „All Mail“ und „Tous les messages“ gelten wie „Alle Nachrichten“ als `ALL`.

**Offen, nicht behoben:**
- `ImapSyncerTest` läuft gegen einen Fake-`ImapMailbox`; der Weg Syncer → `SessionMailbox` ist mit GreenMail nicht zusammen getestet. `uidsSince` filtert nach Server-INTERNALDATE, `receivedAt` ist der Date-Header (Grenzfall Tag 90).
- `flags(lowest, syncedUpTo)` holt je Lauf den ganzen geladenen Bereich; wächst mit `loadOlder`, braucht später eine Obergrenze.
- `uidsByMessageId` trifft Teilstrings (Syncer vergleicht exakt). `DROPPED_BLOCKS` in `MailParts.kt` (Regex auf bis zu 512 KB) kann bei vielen offenen `<script>` langsam werden. Ein `text/plain`-Teil mit Dateiname ohne Disposition gilt als Text, nicht als Anhang.
- Kein Index auf `(accountId, gmailId)` geprüft (Unterabfrage in `COUNTED_ONCE`). Tests für `unread` mit Papierkorb/Spam-Kopie, wartendem MOVE und Fremdkonto fehlen.
- Ein Fehler in einem Ordner bricht den ganzen `sync` ab (fortsetzbar).

**Nächster Schritt:** Worker 3C, Aufgabe 7. Berichte der Prüfer liegen lokal unter `.superpowers/sdd/etappe-3/` (nicht im Repo).

**22.12.2026, Worker 3C fertig (Aufgaben 7 bis 9), lokal committet, nicht gepusht.** Commits: `a38a121` und `9029cd1` (imap actions, Fix), `1459bfd` und `3929d5e` (offline actions, Fix), `43eebf5` (GreenMail-Gesamttest Syncer), `60a0d2b`, `41f8d4e` und `a054a0c` (in die App eingebaut, Fixes). `./gradlew testDebugUnitTest lintDebug assembleDebug` war am Ende grün. Je Aufgabe ein Prüfer, dazu eine breite Abschlussprüfung; alle Important-Befunde sind behoben, die Fix-Runden wurden nur von der Abschlussprüfung (bis `41f8d4e`) nachgeprüft, `a054a0c` nicht.

**Festgelegt beim Bauen:**
- `ImapActions.move`: Quelle noch da und Message-ID mehrfach im Ziel → `Gone`, nichts wird entfernt. Fehlender Zielordner (NO bei SELECT) → `Refused`, damit der Zähler läuft; `[INUSE]`, `[UNAVAILABLE]` und Netz → `RetryLater`.
- `PendingOpRunner`: `RetryLater` überspringt die Aktion und spätere Aktionen derselben Mail im Lauf. Ein `IOException` oder `NeedsLogin` beendet den Lauf für das Konto. `markStarted` ist bedingt (Revision, `WAITING`). Nach MOVE/DELETE wird nur die eigene Aktion gelöscht; bleiben andere Aktionen, wird die Mail-Zeile abgelöst und bleibt bis zum nächsten Abgleich sichtbar. Fehlt die Mail-Zeile: READ/STAR/DELETE → `op-moot`/erledigt, MOVE → `FAILED/NOT_FOUND`.
- `MailCore` hängt an `ProtoSync.mail`. Ändert der Nutzer Host oder Benutzer eines IMAP-Kontos, setzt `ProtoSync.save` unter `AccountLocks` den Mailstand zurück (`MailStore.resetAccount`; wartende Aktionen → `FAILED/NOT_FOUND`, nie gelöscht, Kontospiegel bleibt). Kein Schema-Umbau. `SyncPauseStore.loginRejected(id, versionVorDemAufruf)` ist die öffentliche Stelle für abgelehnte Anmeldungen.
- `ImapProbe` und `PrefsImapStateStore` sind entfernt; die Datei `imap-state` bleibt auf Geräten als Waise.

**Offen, nicht behoben:**
- `ImapActions` kennt keine UIDVALIDITY (nicht in `RemoteMailRef`); ein Wechsel zwischen letztem Abgleich und Aktion bleibt unsichtbar.
- `ImapActions.move` ohne Wiederholungsbeweis: Bei genau einem Treffer der Message-ID im Ziel und noch vorhandener Quelle (`knownAttempts > 0`) wird die Quelle entfernt, auch wenn der Treffer eine fremde Mail gleicher ID sein könnte.
- Fenster zwischen Speichern und Zurücksetzen bei Serverwechsel ist durch die Sperre geschlossen, aber die `imap-state`-Waise, `flags()`-Wachstum und die Punkte aus 3B bleiben.
- Das 90-Tage-Fenster rechnet in UTC, das Server-`SINCE` je nach Zeitzone des Servers: Abweichung um einen Tag möglich.
- Der Test `successIsOneTransaction` bricht in der Anfrage ab, nicht zwischen Server und Datenbank.
- Der GreenMail-Test vertraut seinem Testserver direkt (Robolectric lädt `TestTls` im eigenen Classloader; das war die Ursache eines einmaligen Fehlers).
- Gmail `UID MOVE` nach „Alle Nachrichten“/Papierkorb ist weiter nur mit echtem Konto prüfbar.

**Nächster Schritt:** Worker 3D, Aufgabe 10. Berichte der Prüfer liegen lokal unter `.superpowers/sdd/etappe-3/` (nicht im Repo).

**22.12.2026, Worker 3D fertig (Aufgaben 10 bis 13), lokal committet, nicht gepusht.** Commits: `041f273` und `39fa6ca` (gemeinsames Aussehen, Fix), `831e8fe` und `c91ea98` (Mailliste, Fix), `fb2b3ca` (Ordner, Tablet, Textansicht), `cfcf9d8` (Wischen, Auswahl, Rückgängig), `4363543` und `68e641f` (Fixes nach der Abschlussprüfung). `./gradlew testDebugUnitTest lintDebug assembleDebug` ist am Ende grün. Je Aufgabe ein Prüfer, dazu Abschlussprüfung und Nachprüfung der Fixes: nichts Kritisches oder Wichtiges offen. **Auf einem Gerät lief noch nichts**, nur Robolectric-Tests und Bilder.

**Festgelegt beim Bauen:**
- **Schrift:** Systemschrift. Die Fontshare-Lizenz (ITF FFL 2.0) verbietet die Weitergabe über Repositories und öffentliche Server; Einbetten in Apps ist erlaubt. Gelesen wurde eine Kopie der Lizenz, die Seite des Herstellers war nicht lesbar. Die Typografie steht zentral in `PrudiiTheme`, ein Tausch ist eine Stelle.
- **`loadOlder`** liefert `OlderResult` (`LOADED`, `NONE_LEFT`, `FAILED`) statt `Boolean`, sonst sähe ein Serverfehler wie das Ende des Postfachs aus. Es lädt jetzt auch in Ordnern, die nur Mails vor den 90 Tagen haben.
- **`InboxHost`** hat zusätzlich `openFolder` und `loadOlder`. Umgesetzt in `app/…/InboxBridge.kt`.
- **`FailedOp`** kennt Konto, geplanten Wert, Quell- und Zielordner (nur Abfrage, Schema bleibt 1).
- **Erster Abruf:** Er läuft in Teilen weiter und gibt die Sperre dazwischen frei, damit andere Konten drankommen. Beim Öffnen der App werden nie abgerufene Posteingänge einmal je Prozess geholt, nicht offline und nicht bei abgelehnter Anmeldung.
- **Status:** „x von y Konten aktuell“ zählt nur Konten, deren Mails die App zeigt (ohne Outlook und POP3).
- **`READ`** entsteht einmal je Öffnen. „Als ungelesen markieren“ in der offenen Mail bleibt.
- Weiße Initialen auf hellen Avatar-Verläufen liegen unter 4,5:1, wie auf dem Desktop; der Name steht daneben.
- Stern in der Listenzeile ist nicht antippbar; es geht über Auswahl, Mail und TalkBack.
- Bilder für den Vergleich: Tests mit `PRUDII_SHOTS` schreiben sie nach `.superpowers/sdd/etappe-3/shots/`.

**In Aufgabe 14 auf dem Gerät prüfen:** Wischgefühl und Haptik, Ränder und Aussparungen, Zurück-Geste mit Vorschau, TalkBack, Lage der Dialoge (im Testbild oben links), Scrollstelle nach Prozessende, erster Abruf über 90 s mit zweitem Konto.

**Offen, nicht behoben:**
- Der Kontobildschirm hat nur das Zurück des Systems, kein sichtbares Zeichen, dass die Liste dahinter liegt (er sollte unverändert bleiben).
- Bricht der erste Abruf mit Zeitlimit ab, steht über schon geladenen Mails „noch nicht abgerufen“.
- Ist der Speicher beim ersten Spiegeln der Konten voll, bleibt der Posteingang leer und ohne Menüknopf (`InboxViewModel.kt:98`).
- Seltenes Zeitfenster: eine Fortsetzung des ersten Abrufs geht bis zum nächsten Abruf verloren (`ProtoSync.kt:482`). Ein Server, der `UIDVALIDITY` bei jeder Verbindung ändert, lässt den Abruf bei offener App immer neu beginnen (`AccountSyncer.kt:200`).
- Die Fortsetzung hält keinen Wakelock; geht der Bildschirm aus, kann ein geplanter Lauf auf die Sperre warten.
- Kommt das Netz bei offener App zurück, startet kein Abruf von selbst.
- „Alle“-Ordner lösen beim Öffnen keinen Abruf aus. Braucht ein Konto eine Anmeldung, meldet „Ältere laden“ dort immer einen Fehlschlag.
- „Keine Mails aus den letzten 90 Tagen“ steht auch da, wenn neuere Mails nur durch wartende Aktionen verdeckt sind.
- Alte Mails mit hoher UID (nachträglich in einen Ordner verschoben) findet „Ältere laden“ nicht.
- Ansicht „Markiert“ bei Gmail: Eine weitere geladene Kopie könnte nach Archivieren oder Löschen sichtbar bleiben (nur aus der Abfrage geschlossen).
- Quer mit 800 dp Höhe ist die Ordnerleiste ab drei Konten unten abgeschnitten, sie lässt sich scrollen.
- Im Filter „Ungelesen“ verschwindet eine geöffnete Mail sofort aus der Liste (Produktfrage).
- Die Übersetzungen (es, fr, pt, ru, zh) hat kein Muttersprachler geprüft.

**Stand Worker 3E (Aufgabe 14, Gerätetest im Emulator):**
- Emulator (Pixel Tablet, Android 36, WHPX) läuft ohne Adminrechte. Schalter `-PprudiiLokal` (Kennung `.debug.lokal`, Name „Prudii Lokal“) und `-PprudiiLokalCa=<pem>` (eigene CA nur in dieser Variante), mit aapt2 geprüft; ohne Schalter bleibt `com.prudii.mail.debug`. Skript `docs/android/messung/testpostfach.py` (nur localhost) füllt Testpostfächer, mit Test. Anleitung in `testapp.md`. Die echte App war nie auf dem Emulator; „alle Konten noch da“ nach Update ließ sich daher nicht prüfen.
- Bestanden mit 3000 Mails in 90 Tagen plus 2000 älteren (Dovecot): erster Abruf ca. 125 s in zwei Läufen, 3001 Mails ohne Doppelte (eine Mail am Tag-90-Rand); Kill mitten im ersten Abruf, danach vollständig ohne Doppelte; Offline lesen, Stern, Archiv, Löschen und danach richtiger Serverstand; Server aus und an; falsches Passwort (Banner, nach Neueingabe läuft es); UIDVALIDITY-Wechsel; Hell/Dunkel, Quer, Handygröße (Bilder). GreenMail ist bei 5000 Mails zu langsam (ca. 1 s je Abruf), dafür Dovecot.
- „Sofort“ kam 12–27 s nach dem Senden. Ein reiner TCP-Push über `adb reverse` braucht im Emulator genauso ca. 27 s: Ursache ist die Testumgebung, nicht die App. Der Server meldet in 0,6 s. Echte Messung am Gerät steht aus.
- Nicht geprüft: geteilter Bildschirm, TalkBack, Haptik, Zurück-Geste, Vergleich mit den Mockups, „Ältere laden“ für die 2000 alten Mails. Bilder lokal unter `.superpowers/sdd/etappe-3/geraet/` (nicht im Repo).
- Keine App-Fehler gefunden, daher keine Korrekturen. `testDebugUnitTest lintDebug assembleDebug` grün.

**Nächster Schritt:** Offene Geräteprüfungen (siehe oben) auf echtem Gerät; Worker 3E, Aufgabe 14 ist abgeschlossen. Berichte und Prüfungen liegen lokal unter `.superpowers/sdd/etappe-3/` (nicht im Repo).
