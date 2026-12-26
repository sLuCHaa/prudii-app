# Android: Abruf und Akku einstellen

> **Zum Bauen:** Lies nur „Regeln“, „Entscheidungen“, „Achtung“, „Stand“ und deinen Etappen-Abschnitt. Arbeite mit `superpowers:subagent-driven-development`. Schritte mit `- [ ]` abhaken, Test zuerst, ein Commit je Aufgabe.

**Ziel:** Der Nutzer stellt selbst ein, wie viel der Abruf holt und wie oft. Ohne Umschalten bleibt das Verhalten wie heute.

**Architektur:** Vier globale Werte liegen in `SyncSettings` (`core/sync`). Der Planer bekommt sie über `DeviceState`. `SyncRunner` entscheidet je Lauf über den Umfang (`FetchScope`) und reicht ihn über `MailSyncer.sync` an die Syncer. CONDSTORE steckt allein in `ImapMailbox`, `ImapSyncer` und `MailStore`.

**Stack:** Kotlin, Compose, Room, WorkManager, Robolectric, Angus Mail 2.0.5. Keine neue Bibliothek. Eine Migration (6 auf 7).

**Vorlage:** Mockup „Abruf und Akku“, außerhalb des Repos, den Pfad nennt der Auftrag. Die nötigen Werte und Texte stehen auch hier.

## Regeln

- Das Repo ist öffentlich: keine echten Namen, Adressen, Mail-Inhalte oder Entwürfe in Code, Tests, Bildern und Commits. Ordnernamen nie loggen.
- **Standard = heute.** Jede Aufgabe hat einen Test, der das mit Standardwerten zeigt. Vorhandene Tests bleiben unverändert grün, außer wo eine Signatur wächst.
- Die Abrufart je Konto (`SyncMode`) bleibt, wie sie ist.
- Neue Texte in en (Standard), de, es, fr, pt, ru, zh. `StringsTest` prüft das je Modul.
- Prüfbefehl je Aufgabe in `android/`: `./gradlew :<modul>:testDebugUnitTest --tests '*<Klasse>'`. Am Ende jeder Etappe: `./gradlew testDebugUnitTest lintDebug assembleDebug`. `JAVA_HOME` (JDK 21) und `ANDROID_HOME` je Shell setzen.
- Ein Branch, ein PR für alles. Gepusht wird erst nach Etappe 4.
- Pfade ab `android/`. Kurz: `sync/` = `core/sync/src/main/kotlin/com/prudii/mail/sync/`, `imap/` = `core/mail/src/main/kotlin/com/prudii/mail/mail/imap/`, `data/` = `core/data/src/main/kotlin/com/prudii/mail/data/`, `settings/` = `feature/settings/src/main/kotlin/com/prudii/mail/settings/`, `app/` = `app/src/main/kotlin/com/prudii/mail/`.

## Entscheidungen

| Wert in `SyncSettings` | Schlüssel | Erlaubt | Standard |
|---|---|---|---|
| `coreFoldersOnly: Boolean` | `coreFoldersOnly` | an, aus | aus |
| `restHours: Int` | `restHours` | 3, 6, 12, 24 | 6 |
| `extraMinutes: Int` | `extraMinutes` | 15, 30, 60 | 15 |
| `returnMinutes: Int` | `returnMinutes` | 0 (immer), 1, 5 | 0 |
| `slowerInPowerSave: Boolean` | `slowerInPowerSave` | an, aus | aus |

Ein unbekannter Wert ergibt den Standard, beim Lesen und beim Schreiben (wie `AppSettings.undoSendSeconds`).

**Umfang (`FetchScope`)**

- `OPEN` und `MANUAL` holen immer alles. `ALARM`, `WATCHDOG` und `SERVICE` (Push, Dienst, WLAN zurück) holen bei `coreFoldersOnly` nur Posteingang und Spam.
- Ist der letzte vollständige Abruf eines Kontos `restHours` her oder unbekannt, holt der nächste Lauf im Hintergrund alles. Es gibt keinen eigenen Wecker. Der volle Abruf kommt also spätestens `restHours` plus ein Takt später, in Doze eventuell noch später.
- „Vollständig“ zählt nur nach `SyncResult.Ok` mit `ALL`. Gemerkt je Konto in `SyncPauseStore`.
- Ein Ordner mit offenem ersten Abruf (`syncedUpTo == null` oder `backfillTo != 0`; Outlook: nach der dortigen Regel für unfertige Ordner) wird auch bei `CORE` geholt. Sonst bliebe der erste Abruf im Hintergrund stehen.
- Die Ordnerliste (`LIST`) kommt weiter jedes Mal: ein Befehl, und neue oder umbenannte Ordner fallen auf.
- POP3 hat nur ein Postfach und beachtet den Umfang nicht. Antippen eines Ordners holt ihn schon heute (`app/MailCore.kt`, `fetchIfOld`, Sperre 1 Minute); daran ändert sich nichts.

**Takte**

- `extraMinutes` ersetzt die 15 nur bei Konten mit IDLE. Der 15-Minuten-Takt ohne Akku-Freigabe bleibt.
- `workerMinutes` ist 15, wenn es einen Wecker gibt (der Job repariert ihn), sonst das Minimum der Takte.
- Energiesparmodus mit Schalter (vom Besitzer freigegeben): Push wird getrennt, es gibt keine IDLE-Verbindung. Alle Konten, auch „Sofort“, werden höchstens alle 30 Minuten abgerufen (Takt mindestens 30; ein Konto mit 60 Minuten bleibt bei 60). Endet der Energiesparmodus, verbindet Push wieder. Schalter aus: alles wie bisher.
- Wird dadurch ein Konto langsamer oder verliert es Push, ist der Grund `SlowReason.POWER_SAVE`; die Seite „Abruf“ des Kontos sagt es.

**Zurückkehren**

- `returnMinutes` 0 behält die Sperre von 3 s gegen den Doppelstart.
- Kaltstart heißt: neuer Prozess, oder `MainActivity.onCreate` ohne `savedInstanceState`. Der zweite Fall ist nötig, weil der Dienst den Prozess am Leben hält. Ein Kaltstart umgeht nur die Sperre von 1 oder 5 Minuten, nicht die 3 s.
- `fetchNew` (nie geholtes Konto) hängt nicht an der Sperre.

**CONDSTORE (ohne Schalter)**

- Nur wenn der Server `CONDSTORE` nennt und beim Öffnen ein `HIGHESTMODSEQ` über 0 liefert. Sonst alles wie heute.
- Gelöschte Mails meldet CONDSTORE nicht. Darum wird gezählt: `entfernt = alteAnzahl + Zahl der UIDs ab altem UIDNEXT - neueAnzahl`. Ist das nicht 0, holt Prudii die UID-Liste des Bereichs und gleicht ab.
- Einmal in 24 Stunden je Ordner bleibt der volle Abgleich als Sicherung.
- Keine wiederverwendete Verbindung bei Push. Das ist ein eigenes Thema.

## Achtung

1. **Energiesparmodus endet:** Nach 30 Minuten Pause darf bei einem 5-Minuten-Konto nicht das Banner „Prudii wurde angehalten“ kommen (`SyncSnapshotReader.pausedSince`, `wasPaused`). Test in 2.2.
2. **Aktion endgültig fehlgeschlagen:** Die Mail zeigt hier „gelesen“, der Server hat nichts geändert und meldet deshalb nichts. Der Ordner braucht dann den vollen Abgleich. Test in 3.3.
3. **`\Deleted` ohne EXPUNGE:** Die Mail muss verschwinden, auch wenn sie nur als geänderte Markierung kommt. Test in 3.2.
4. **Ankunft und Löschung im selben Abstand:** Die Anzahl bleibt gleich, trotzdem muss die gelöschte Mail gehen. Test in 3.3.
5. **Uhr zurückgestellt:** Liegt der letzte volle Abruf in der Zukunft, gilt er als unbekannt. Test in 1.2.

## Stand

| Etappe | Inhalt | Stand |
|---|---|---|
| 1 | Einstellungen speichern, Umfang des Abrufs | fertig, lokal committet, `testDebugUnitTest lintDebug assembleDebug` grün |
| 2 | Takte, Energiesparmodus, Zurückkehren | fertig, lokal committet, `testDebugUnitTest lintDebug assembleDebug` grün |
| 3 | CONDSTORE | fertig, lokal committet, `testDebugUnitTest lintDebug assembleDebug` grün |
| 4 | Einstellungsseite, Texte, Handprüfung | Seite und Abschluss-Prüfungen fertig, lokal committet; Handprüfung, Messung, Push und PR offen |

**Nächster Schritt:** Handprüfung mit der Schnell-APK `prudii-mail-schnell-a910aa8d.apk`, Messung, dann Push und PR. Branch ist `sLuCHaa/akku-sync`, nichts gepusht, main ist nicht weiter (kein Rebase nötig).

**Schon geprüft, nicht neu suchen:**

- Etappe 1 gebaut: `FetchScope` in `data/MailSyncer.kt`, `sync/FetchScopes.kt` (`scopeFor`), `SyncSettings` (Werte, Listen im `companion`), `SyncPauseStore.fullRunAt/markFullRun` (Merker fällt mit `loginChanged`). Die Überspringregel steht in `ImapSyncer.syncAccount` und `GraphSyncer.syncAccount` (Graph zählt auch `reloadSince != null` als unfertig). Der Parameter in `AppSync.fetchSyncer` heißt `scope` und verdeckt das `CoroutineScope` des Feldes: dort `this@AppSync.scope`. Der Graph-Projektname ist der Pfad des Worktrees ohne `\android`.

- Etappe 2 gebaut: `DeviceState(extraMinutes, powerSave)` und `effectivePace(account, device)` in `sync/SyncPlanner.kt`; `currentMinutes(account, device)` nimmt jetzt `DeviceState`. `SlowReason.POWER_SAVE` mit Text `fetch_reason_power_save` und Zweig in `FetchCards.kt`/`FetchChoice.kt`. `SyncSnapshotReader.deviceState` liest `isPowerSaveMode` und merkt `SyncPauseStore.slowUntil` (höchstens eine Schreibung je Minute); `pausedSince` zählt ab dort. `AppSync` meldet im `init` einen Empfänger für `ACTION_POWER_SAVE_MODE_CHANGED` an (ruft `reschedule()`). `EnterSync.entered(now, hasNetwork, chosenLockMillis = 0, coldStart = false)`: Kaltstart hält nur die 3-s-Sperre; `AppSync.enteredApp(coldStart)` zählt auch den ersten Aufruf je Prozess als Kaltstart (`freshProcess`); `MainActivity` setzt `coldStart` in `onCreate` ohne `savedInstanceState` und verbraucht es im ersten `onStart`. `returnMinutes` kommt aus `core.settings`. Die Einstellungsseite (Etappe 4) muss nach Änderung von `extraMinutes`/`slowerInPowerSave` `reschedule()` rufen (über `change {}`).
- Etappe 3 gebaut: `FolderEntity.highestModSeq/flagsFullAt`, `MIGRATION_6_7` (Schema 7.json liegt im Repo), `FolderDao.forgetModSeq` und `updateCursorsWithModSeq`. `updateCursors` lässt beide Spalten unberührt; `MailStore.putPage` schreibt sie aus dem übergebenen Ordner, `startReload` vergisst sie. `FolderState.highestModSeq`; `ImapMailbox.changedFlags/uidsBetween` (Standard: `UnsupportedOperationException`), `open(writable=false)` hängt `(CONDSTORE)` nur bei der Fähigkeit an und nimmt `HIGHESTMODSEQ` nur dann. `MailStore.applyFlags/removeMissing`. Ablauf in `ImapSyncer.syncFolder` (`delta`): voller Abgleich auch, wenn die neue Nummer kleiner ist als die alte; die Nummer wird erst im letzten `save` geschrieben. `PendingOpRunner.fail` vergisst die Nummer bei `READ`/`STAR`. `FakeServer` in `ImapSyncerTest` hat `condstore` (Standard aus). Nicht nötig war ein Eingriff in Pop3/Graph. Der Eintrag „Zahl der UIDs ab altem UIDNEXT“ zählt auch Mails mit `\Deleted`, wie `messages`.
- Etappe 4 gebaut: `BatteryChoices` in `SettingsHost.kt`, `settings/BatterySection.kt`, Einbindung in `NotificationsPage` (nur mit Konten, zwischen Synchronisierung und „Dieses Gerät“). `AppSync.setBattery` schreibt sofort in `core.settings` und ruft `change { }` (reschedule); `SettingsBridge.battery/setBattery`. Tests: `BatterySectionTest`, `SettingsBridgeTest.batteryChoicesAreSavedAndPlanTheFetchesAnew` (Takt 15→60→30 beim Watchdog). Migration 6→7 deckt `MigrationTest.migrate6To7` ab (Ordnerzeilen bleiben). Bilder bei 400/700/1280 dp nicht gerendert. Geprüft: `testDebugUnitTest lintDebug assembleDebug assembleSchnell` grün.
- Zusatzabruf und Takte: `sync/SyncPlanner.kt`, `effectivePace` und `planSync`. Einziger Leser der Akku-Lage: `SyncSnapshotReader.deviceState` in `sync/SyncSnapshot.kt`.
- Alle Läufe gehen durch `SyncRunner.attempt`; dort steht der Auslöser. `MailSyncer` implementieren: `app/account/AccountSyncer.kt` (ruft `syncer.sync` in `imap`, `pop3`, `outlook`), `fetchSyncer` in `app/AppSync.kt`, `ImapSyncer`, `GraphSyncer`, `Pop3Syncer`, dazu je ein `FakeSyncer` in den Tests von `app` und `core/sync`.
- **Genauer als bisher angenommen:** Alle Markierungen holt ein Lauf nur beim Posteingang jedes Mal. Andere Ordner werden nur geöffnet, wenn `STATUS` eine Änderung zeigt oder die letzte Prüfung 6 Stunden her ist (`ImapSyncer.isDue`).
- Angus kennt `MailboxInfo.highestmodseq` und `MODSEQ` in der FETCH-Antwort. Nichts selbst zu parsen.
- Gründe für langsamere Konten zeigen `FetchCards.kt` und `FetchChoice.kt` in `feature/accounts` mit einem `when`, dessen `else` „kein IDLE“ sagt. Ein neuer Grund braucht dort einen eigenen Zweig.
- Mockup aus echten Bausteinen gerendert: Karte passt bei 400 dp, hell und dunkel; bei Schrift 200 % stehen die Auswahlen untereinander.

**Entschieden vom Besitzer:** Mockup freigegeben. Im Energiesparmodus (Schalter an) wird Push getrennt und alle Konten, auch „Sofort“, höchstens alle 30 Minuten abgerufen; danach verbindet Push wieder. Andere Ordner alle 6 Stunden ist die Vorauswahl. Punkt 3 gilt wie vorgeschlagen.

**Frühere Fragen** (beantwortet):

1. Energiesparmodus: Push trennen (entschieden: ja, bei Schalter an).
2. Andere Ordner alle 6 Stunden als Vorauswahl (entschieden: ja).
3. Mit „Posteingang, Spam“ sind Zahlen und neue Mails in anderen Ordnern bis zum nächsten vollen Abruf alt, auch bei Mails, die eine Server-Regel dorthin sortiert. In Ordnung?

---

## Etappe 1: Einstellungen und Umfang

### 1.1 Werte speichern

**Dateien:** `sync/SyncSettings.kt`, neuer Test `core/sync/src/test/.../SyncSettingsTest.kt`.

**Liefert:** die fünf Eigenschaften aus „Entscheidungen“ als `var` und die Listen `REST_HOURS`, `EXTRA_MINUTES`, `RETURN_MINUTES`.

- [ ] Tests: `defaultsAreTheBehaviourOfToday` (aus, 6, 15, 0, aus), `keepsEachAllowedValue`, `anUnknownValueIsTheDefault` (7 in `extraMinutes` ergibt 15).
- [ ] Rot sehen, bauen, grün, Commit `feat(android): settings for how much and how often is fetched`.

### 1.2 Umfang entscheiden

**Dateien:** `data/MailSyncer.kt`, neu `sync/FetchScopes.kt`, `sync/SyncRunner.kt`, `sync/SyncPauseStore.kt`, `sync/SyncCore.kt`, `app/account/AccountSyncer.kt`, `app/AppSync.kt`, beide `FakeSyncer`.

**Liefert:**

```kotlin
enum class FetchScope { ALL, CORE } // data/MailSyncer.kt
interface MailSyncer { suspend fun sync(accountId: String, scope: FetchScope = FetchScope.ALL): SyncResult }
internal fun scopeFor(trigger: String, coreFoldersOnly: Boolean, restHours: Int, lastFullAt: Long?, now: Long): FetchScope
// SyncPauseStore
fun fullRunAt(accountId: String): Long?
fun markFullRun(accountId: String, at: Long)
```

`SyncRunner` bekommt `SyncSettings` im Konstruktor. Gemerkt wird der Beginn des Laufs. Wird ein Konto gelöscht oder sein Postfach gewechselt, geht der Merker mit (dort, wo `SyncPauseStore` schon heute aufräumt).

- [ ] Tests für `scopeFor`: Schalter aus ergibt für jeden Auslöser `ALL`. Schalter an: `OPEN` und `MANUAL` `ALL`; `SERVICE`, `ALARM`, `WATCHDOG` `CORE`, wenn der volle Lauf 1 h her ist; `ALL` bei `null`, bei genau 6 h und bei einem Zeitpunkt in der Zukunft.
- [ ] Tests in `SyncRunnerTest`: Ein voller Lauf mit `Ok` setzt den Merker, `Failed` und ein `CORE`-Lauf nicht.
- [ ] Rot, bauen, grün, Commit `feat(android): decide per run which folders are fetched`.

### 1.3 Umfang in den Syncern

**Dateien:** `imap/ImapSyncer.kt` (`syncAccount`), `core/mail/.../graph/GraphSyncer.kt` (`syncAccount`), `Pop3Syncer.kt` (nur Signatur).

Bei `CORE` werden Ordner übersprungen, deren Rolle weder `INBOX` noch `SPAM` ist und deren erster Abruf fertig ist. Übersprungen heißt: kein `STATUS`, kein `EXAMINE`, kein Delta.

- [ ] Tests in `ImapSyncerTest`: `coreAsksOnlyInboxAndSpam` (im Protokoll des `FakeServer` kein `status` für `Other`, neue Mail dort fehlt noch), `coreGoesOnWithAnUnfinishedFolder`, `allAfterCoreCatchesUp`, `spamIsStillAskedForItsStatusFirst`.
- [ ] Dieselben ersten drei Fälle in den Tests des `GraphSyncer`.
- [ ] Rot, bauen, grün, Commit `feat(android): fetch only inbox and spam in the background if wanted`. Prüfbefehl der Etappe, „Stand“ ergänzen.

---

## Etappe 2: Takte, Energiesparmodus, Zurückkehren

### 2.1 Zusatzabruf wählbar

**Dateien:** `sync/SyncPlanner.kt`, `sync/SyncSnapshot.kt`, `SyncPlannerTest.kt`.

**Liefert:** `DeviceState(now, unrestricted, keepAlive, extraMinutes: Int = 15, powerSave: Boolean = false)` (ohne `powerSave` gilt `extraMinutes` für IDLE-Konten; mit `powerSave` gibt es keinen IDLE-Takt mehr, siehe 2.2). `powerSave` ist nur wahr, wenn Schalter und Modus an sind. `effectivePace(account, device)` nimmt das ganze `DeviceState`, ebenso `currentMinutes(account, device)`; Aufrufer in `app/SettingsBridge.kt` und `app/AccountsBridge.kt` anpassen.

- [ ] Tests: nur IDLE mit 60 ergibt `workerMinutes == 60` und keinen Wecker; IDLE mit 60 und ein 5-Minuten-Konto ergibt 15; IDLE mit 60 und ein 30-Minuten-Konto ergibt 30; ohne Akku-Freigabe bleibt es bei 15; `dueAccounts` nennt das IDLE-Konto nach 54 Minuten nicht, nach 60 schon.
- [ ] Rot, bauen, grün, Commit `feat(android): choose how often instant accounts are checked as well`.

### 2.2 Energiesparmodus

**Dateien:** `sync/SyncPlanner.kt`, `sync/SyncSnapshot.kt`, `sync/SyncPauseStore.kt`, `app/AppSync.kt`, `FetchCards.kt` und `FetchChoice.kt` in `feature/accounts` samt Texten.

- `SyncSnapshotReader.deviceState` liest `PowerManager.isPowerSaveMode`.
- Bei `powerSave` ist `idleAccounts` leer (Push getrennt, kein Dienst nur dafür) und jeder Takt mindestens 30, auch der der IDLE-Konten. Endet der Modus, plant `reschedule()` neu und Push verbindet wieder.
- `AppSync` meldet zur Laufzeit einen Empfänger für `ACTION_POWER_SAVE_MODE_CHANGED` an (im Manifest geht das nicht) und ruft `reschedule()`. Läuft der Prozess nicht, plant der nächste Lauf neu.
- Gegen das falsche Banner: Der Reader merkt in `SyncPauseStore` `slowUntil`, solange `powerSave` gilt; `pausedSince` zählt Zeit davor nicht.
- Text `fetch_reason_power_save`, de: „Der Energiesparmodus ist an. Push ist getrennt, Prudii ruft höchstens alle 30 Minuten ab.“ Gilt auch für IDLE-Konten.

- [ ] Tests im Planer: 5 wird 30, Outlook ohne IDLE (2) wird 30 und braucht keinen Dienst, 60 bleibt 60 ohne Grund, ein IDLE-Konto ist bei `powerSave` nicht in `idleAccounts` und hat Takt 30 mit Grund `POWER_SAVE`, ohne `powerSave` kehrt es zurück, Schalter aus ändert nichts.
- [ ] Test `noPauseIsToldAfterPowerSave` für „Achtung“ 1.
- [ ] Test in `AppSyncTest`: Der Broadcast plant neu.
- [ ] Rot, bauen, grün, Commit `feat(android): fetch less often in power save mode if wanted`.

### 2.3 Zurückkehren

**Dateien:** `app/EnterSync.kt`, `app/AppSync.kt` (`enteredApp`), `app/MainActivity.kt` (`onCreate`, `onStart`), `EnterSyncTest`.

**Liefert:** `EnterSync.entered(now: Long, hasNetwork: Boolean, lockMillis: Long, coldStart: Boolean): Boolean` und `AppSync.enteredApp(coldStart: Boolean = false)`. `MainActivity` merkt sich den Kaltstart in `onCreate` und verbraucht ihn im ersten `onStart`.

- [ ] Tests: bei 5 Minuten nach 4:59 nicht, nach 5:00 ja; Kaltstart nach 1 Minute ja; Kaltstart nach 2 s nein; bei 0 gilt die 3-s-Sperre wie heute; Drehen löst nichts aus; ohne Netz wird die Sperre nicht gesetzt; Uhr zurückgestellt holt ab.
- [ ] Rot, bauen, grün, Commit `feat(android): choose how often coming back to the app fetches`. Prüfbefehl der Etappe, „Stand“ ergänzen.

---

## Etappe 3: CONDSTORE

### 3.1 Datenbank

**Dateien:** `data/db/FolderEntity.kt`, `FolderDao.kt`, `AppDatabase.kt`, `core/data/schemas/.../7.json`, `MigrationTest.kt`.

**Liefert:** `FolderEntity.highestModSeq: Long? = null`, `FolderEntity.flagsFullAt: Long? = null`, `MIGRATION_6_7` (zwei `ALTER TABLE … ADD COLUMN … INTEGER`), `FolderDao.forgetModSeq(id: Long)`. `updateCursors` setzt beide auf `NULL`, wenn der Ordner neu geladen wird (`MailStore.startReload`).

- [ ] Test `migrate6To7`: Ordner bleiben, beide Spalten sind `NULL`. Test: `startReload` leert beide.
- [ ] Rot, bauen, grün, Commit `feat(android): remember the change number of a folder`.

### 3.2 Protokoll

**Dateien:** `imap/ImapMailbox.kt`, `imap/ImapClient.kt` (`FolderState`), `ImapMailboxTest.kt`.

**Liefert:**

```kotlin
data class FolderState(val uidValidity: Long, val uidNext: Long, val messages: Int, val highestModSeq: Long? = null)
/** Null as value: marked \Deleted. Only with a [FolderState.highestModSeq]. */
suspend fun changedFlags(fromUid: Long, toUid: Long, since: Long): Map<Long, MailFlags?>
/** Without the ones marked \Deleted. */
suspend fun uidsBetween(fromUid: Long, toUid: Long): Set<Long>
```

`open` hängt `(CONDSTORE)` an `EXAMINE`, wenn der Server es kann; `SELECT` für Aktionen bleibt. Befehle: `UID FETCH a:b (UID FLAGS) (CHANGEDSINCE n)` und `UID SEARCH UID a:b UNDELETED`.

- [ ] Tests: genaue Befehle; ohne Fähigkeit geht kein `(CONDSTORE)` hinaus und `highestModSeq` ist `null`; `NOMODSEQ` ergibt `null`; `\Deleted` kommt als `null`-Wert; UIDs außerhalb des Bereichs fallen weg.
- [ ] Rot, bauen, grün, Commit `feat(android): ask an IMAP server only for changed marks`.

### 3.3 Abgleich

**Dateien:** `imap/ImapSyncer.kt` (`syncFolder`), `data/MailStore.kt`, `sync/PendingOpRunner.kt` (`fail`), `ImapSyncerTest.kt`, `PendingOpRunnerTest.kt`.

**Liefert in `MailStore`:** `applyFlags(folderId: Long, changed: Map<Long, MailFlags?>)` und `removeMissing(folderId: Long, fromUid: Long, toUid: Long, present: Set<Long>)`. Beide behandeln Mails mit wartenden Aktionen wie `reconcile` (lösen statt löschen).

Ablauf in `syncFolder`:

1. Neue UIDs einmal suchen ab `min(syncedUpTo, serverUidNext - 1)`. Geladen werden die über `syncedUpTo`; gezählt werden die ab altem `serverUidNext`.
2. Voller Abgleich wie heute, wenn `highestModSeq` alt oder neu fehlt, `serverUidNext` oder `serverMessages` fehlt, der erste Abruf offen ist, `flagsFullAt` fehlt, über 24 h alt ist oder in der Zukunft liegt. Danach `flagsFullAt = jetzt`.
3. Sonst: Ist `highestModSeq` gleich, keine Markierungen holen; ist es neu, `changedFlags`. Ist `entfernt != 0`, zusätzlich `uidsBetween` und `removeMissing`.
4. Gespeichert wird das `highestModSeq` vom Öffnen, erst mit dem letzten `save`. So geht keine Änderung verloren, die während des Laufs kommt.

`PendingOpRunner.fail` ruft bei `READ` und `STAR` `forgetModSeq` für den Ordner der Mail.

- [ ] Der `FakeServer` bekommt eine Änderungsnummer je Eintrag und den Schalter `condstore` (Standard aus, damit alte Tests den alten Weg prüfen).
- [ ] Tests: `nothingChangedAsksForNoFlags`, `aChangedMarkArrives`, `aRemovedMailGoes`, `arrivalAndRemovalTogether`, `markedDeletedGoes`, `onceADayEverythingIsCompared`, `abortedRunKeepsTheOldNumber`, `newUidValidityComparesEverything`, `withoutCondstoreAsToday`.
- [ ] Test in `PendingOpRunnerTest`: `aFailedMarkForgetsTheNumber`.
- [ ] Rot, bauen, grün, Commit `feat(android): compare only what changed on servers with CONDSTORE`. Prüfbefehl der Etappe, „Stand“ ergänzen.

---

## Etappe 4: Seite und Abschluss

### 4.1 Karte „Abruf und Akku“

**Dateien:** neu `settings/BatterySection.kt`, `settings/NotificationsPage.kt`, `settings/SettingsHost.kt`, `settings/SettingsViewModel.kt`, `app/SettingsBridge.kt`, `app/AppSync.kt`, `strings.xml` in sieben Sprachen, neuer Test `BatterySectionTest.kt`.

**Liefert:**

```kotlin
data class BatteryChoices(val coreFoldersOnly: Boolean = false, val restHours: Int = 6, val extraMinutes: Int = 15, val returnMinutes: Int = 0, val slowerInPowerSave: Boolean = false)
// SettingsHost
val battery: Flow<BatteryChoices> get() = flowOf(BatteryChoices())
fun setBattery(choices: BatteryChoices) = Unit
// NotificationsPage.kt, zwischen SyncSection und device()
@Composable internal fun ColumnScope.BatterySection(choices: BatteryChoices, onChange: (BatteryChoices) -> Unit)
```

`SettingsNow` bekommt die Werte auch, damit der erste Frame stimmt. `AppSync.setBattery` schreibt in `core.settings` und ruft `reschedule()` über `change { }` wie `setKeepAlive`. Die Karte steht nur da, wenn es Konten gibt.

Bausteine: `SectionLabel`, `RowCard`, `block` mit `Label`, `Segments` und `Hint`, `switchRow` mit `PrudiiIcons.Battery`. Die Stunden stehen in `unfold(open = coreFoldersOnly)`.

| Schlüssel | Deutsch |
|---|---|
| `battery_title` | Abruf und Akku |
| `battery_folders` | Bei Push und im Hintergrund holen |
| `battery_folders_all` / `_core` | Alle Ordner / Posteingang, Spam |
| `battery_folders_all_hint` | Prudii prüft jedes Mal alle Ordner. |
| `battery_folders_core_hint` | Andere Ordner kommen beim Antippen. Beim Öffnen der App prüft Prudii weiter alles. |
| `battery_rest` | Andere Ordner trotzdem holen, alle |
| `battery_hours` | %1$d Std. |
| `battery_rest_hint` | So findet die Suche auf dem Handy auch dort alles. |
| `battery_extra` | Zusätzlich nachsehen bei „Sofort“, alle |
| `battery_minutes` | %1$d Min. |
| `battery_extra_hint` | Neue Mails melden sich von selbst. Das ist nur die Sicherung, falls eine Meldung ausbleibt. |
| `battery_return` | Beim Zurückkehren in die App abrufen |
| `battery_return_always` / `_1` / `_5` | Immer / 1× je Min. / Alle 5 Min. |
| `battery_return_always_hint` | Jedes Mal, wenn du die App nach vorn holst. |
| `battery_return_1_hint` | Höchstens einmal je Minute. Nach einem Neustart der App immer. |
| `battery_return_5_hint` | Höchstens alle 5 Minuten. Nach einem Neustart der App immer. |
| `battery_saver` | Im Energiesparmodus seltener abrufen |
| `battery_saver_text` | Dann höchstens alle 30 Minuten, auch bei „Sofort“. Push ist im Energiesparmodus getrennt und verbindet danach wieder. |

- [ ] Tests: Standard zeigt heute (vier Auswahlen, Schalter aus, keine Stunden); „Posteingang, Spam“ meldet den Wert und zeigt die Stunden; jede Auswahl meldet genau ihren Wert; die Reihenfolge auf der Seite ist Synchronisierung, Karte, „Dieses Gerät“; ohne Konten keine Karte.
- [ ] Test in `app`: `setBattery` speichert und plant neu (`workerMinutes` 60 kommt bei WorkManager an).
- [ ] Rot, bauen, grün, Commit `feat(android): settings page part for fetching and battery`.

### 4.2 Abschluss

- [ ] Bilder mit einem Wegwerf-Test bei 400, 700 und 1280 dp, hell und dunkel, Schrift 1,0 und 2,0, rechts nach links. Mit dem Mockup vergleichen, nicht committen.
- [ ] Prüfbefehl der Etappe grün.
- [ ] Handprüfung auf einem Gerät: Push mit „Posteingang, Spam“, Ordner antippen, Energiesparmodus ein und aus (Takt auf der Seite des Kontos), Zurückkehren nach 1 und nach 6 Minuten, App aus der Übersicht wischen und öffnen.
- [ ] Messung nach `messung.md`: ein Tag Standard, ein Tag sparsam, Zahl der Abrufe und Akku vergleichen. Ergebnis in den „Stand“.
- [ ] Push und PR nach der Vorgabe im Auftrag.
