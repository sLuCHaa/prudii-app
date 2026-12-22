# Etappe 2: Gmail, Outlook und Messung – Bauplan

> **Für Worker:** PFLICHT: Skill `superpowers:subagent-driven-development`, eine Aufgabe nach der anderen, je Aufgabe ein frischer Teil-Agent. Haken (`- [ ]`) zeigen den Stand. Lies nur deinen Worker-Abschnitt, die Abschnitte 1 bis 4 und den „Stand“ am Ende.

**Ziel:** Alle vier Kontoarten laufen in der Testapp, und Messwerte auf beiden Samsung-Geräten zeigen, was die App versprechen darf.

**Aufbau:** Google und Microsoft liefern Tokens über ihre eigenen Bibliotheken. Beide stecken hinter kleinen Schnittstellen, damit die ganze Logik ohne echte Konten testbar ist. Gmail läuft über den vorhandenen IMAP-Weg mit OAuth. Outlook fragt Graph ab, IMAP IDLE dient dort nur als Klingel.

**Technik:** Kotlin 2.5.0, `play-services-auth` 22.0.0, MSAL 8.7.1, OkHttp 5.5.1, vorhandenes Angus Mail 2.0.5.

**Grundlage:** `docs/android/plan.md`, Abschnitt „Etappe 2“, Regeln 4.3 und Teil B.

---

## 1. Was der Besitzer liefert

### Was ohne Zugänge geht

| Worker | Aufgaben | Braucht vom Besitzer |
|---|---|---|
| **2A** Grundlagen | 1 bis 6 | nichts |
| **2B** Anmeldung und Oberfläche | 7 bis 9 | nichts zum Bauen und für die Tests |
| **2C** Gerätetest, Teil 1 | 10 | Tablet an PC 1 |
| **2C** Gerätetest, Teil 2 | 11 | G1 bis G4, M1 bis M5, Testkonten, Handy |
| **2D** Messung | 12 | alles aus 2C, beide Geräte über etwa 15 Tage |

Die echte Anmeldung gelingt nur mit einer APK, die mit dem Test-Schlüssel von **PC 1** signiert ist. APKs aus der CI oder von einem anderen Rechner sind anders signiert, und Google wie Microsoft weisen sie ab.

### Genaue Werte

**Google**, Projekt `759670840729`:

| Nr. | Wert | Eintragen oder melden |
|---|---|---|
| G1 | Client vom Typ „Android“, Paket `com.prudii.mail.debug`, SHA-1 `AC:5E:10:7B:1A:C2:80:BB:6F:71:0D:BC:C2:75:71:C9:7E:99:5A:1D` | melden: „angelegt“. Die Client-ID selbst braucht der Code nicht. |
| G2 | „Publishing status“ und „User type“ | melden: „Testing“ oder „In production“ |
| G3 | Data Access enthält `https://mail.google.com/` | melden: ja oder nein |
| G4 | Stand im „Verification Center“ | melden |

**G2 entscheidet über die Messung.** Bei „Testing“ läuft jede Anmeldung 7 Tage nach der Zustimmung ab, und die Test-Adressen müssen eingetragen sein (höchstens 100). Die Messung dauert länger. Dann vor jedem Abschnitt der Messung neu anmelden, siehe Aufgabe 12.

**Microsoft**, App `f36e7ea4-f87e-4e7c-bcc3-7a4764f73f16`:

| Nr. | Wert | Eintragen oder melden |
|---|---|---|
| M1 | „Supported account types“ | melden: Firmenkonten **und** private Konten, ja oder nein |
| M2 | Plattform „Android“, Paket `com.prudii.mail.debug`, Signature hash `rF4QexrCgLtvcQ28wnVxyX6ZWh0=` | die angezeigte Adresse schicken. Erwartet: `msauth://com.prudii.mail.debug/rF4QexrCgLtvcQ28wnVxyX6ZWh0%3D` |
| M3 | Delegiertes Recht `IMAP.AccessAsUser.All` | melden: „hinzugefügt“ |
| M4 | `Mail.ReadWrite`, `Mail.Send`, `offline_access`, `openid`, `email` | melden: „alle da“. Desktop-Einträge nicht ändern. |
| M5 | IMAP im Outlook.com-Testkonto eingeschaltet | melden: „an“ |

**Testkonten und Geräte:**
- Je ein Testkonto für IMAP, Gmail, Outlook.com und POP3, ohne echte Post und ohne Newsletter. Fremde Mails verfälschen die Messung.
- Für den Test „jedes Konto bekommt sein eigenes Token“ zusätzlich ein zweites Gmail- und ein zweites Outlook-Konto. Diese dürfen beliebig sein.
- Ein Postfach mit SMTP-Zugang, das die Testmails verschickt.
- Der Besitzer gibt alle Passwörter selbst ein, am Gerät oder am Sende-Skript. Sie gehen nie an einen Worker.
- Handy: Modell, Android- und One-UI-Version. Das Tablet ist ein SM-X710, seine One-UI-Version fehlt noch.
- Der Auto Blocker bleibt für die Testzeit aus.

---

## 2. Regeln für alle Aufgaben

- Pfade: `MAIL` = `android/core/mail/src/main/kotlin/com/prudii/mail/mail`, `SYNC` = `android/core/sync/src/main/kotlin/com/prudii/mail/sync`, `PROTO` = `android/app/src/main/kotlin/com/prudii/mail/proto`. Tests liegen im selben Paket unter `src/test`.
- Module hängen nur in dieser Richtung ab: `app → core/sync → core/mail → core/data`.
- `minSdk 29`, `targetSdk 36`, `compileSdk 37`, JDK-Ziel 17. Versionen nur in `android/gradle/libs.versions.toml`.
- Zugangsdaten, Betreffs und Mailinhalte stehen nie im Log. Exceptions werden nur mit ihrem Typ oder einer Fehlernummer geloggt, denn ihre Texte können Adressen enthalten.
- Tokens hält die App nur im Speicher. Sie stehen nie in Datenbank, Dateien, Einstellungen, WorkManager-Daten, Logs, Export oder Backup. Jeder Typ, der ein Token trägt, schwärzt sein `toString`.
- Schlüsseldateien und Passwörter kommen nie ins Repo. **Das Repo ist öffentlich.** Auch `messung.md` enthält keine Adressen.
- Kein eigener Server, keine Telemetrie, kein FCM.
- Neue Logwörter in `SyncWord.all` eintragen, sonst erscheinen sie als „other“.
- Texte der Testapp nur deutsch, einfach und kurz.
- Prüfung je Aufgabe in `android/`: der genannte Test, am Ende der Aufgabe `./gradlew testDebugUnitTest lintDebug`. Erwartet: `BUILD SUCCESSFUL`.
- Je Aufgabe mindestens ein lokaler Commit. Kein Push durch die Bau-Worker 2A und 2B, siehe Abschnitt 5.
- Modell: Sonnet mit medium. Opus nur mit `OPUS-GRUND`, etwa wenn die echte Anmeldung in Aufgabe 11 ohne klare Ursache scheitert.

## 3. Was schon geklärt ist

Nicht noch einmal suchen. Nachgesehen in den Quellen und AARs der genannten Versionen sowie in den Hersteller-Seiten.

**Wo die Bibliotheken ihre Tokens ablegen:**
- **Google:** bei den Play-Diensten, außerhalb der App. Die App bekommt nur das Token für eine Stunde und hält es im Speicher.
- **MSAL:** in den `SharedPreferences` der App, verschlüsselt. Der Schlüssel dafür liegt in einer Datei der App und ist mit einem Schlüssel aus dem Android Keystore verpackt. Die App schließt alles vom Backup aus (`ManifestTest`). Die Regel „Schlüssel aus dem Keystore“ ist damit erfüllt, der `CredentialStore` wird hier nicht gebraucht.

**Google:**
- `Identity.getAuthorizationClient(Context)` gibt es, der Abruf im Hintergrund braucht also keine Activity. Wie sich der Aufruf dort und ohne Netz genau verhält, steht nirgends. Das prüft Aufgabe 11.
- Die Antwort nennt die Adresse des Kontos nicht. Darum wählt der Nutzer es vorher über `AccountManager.newChooseAccountIntent` (ohne Berechtigung), und die Anfrage bekommt es über `setAccount`.
- `revokeAccess` **nicht** benutzen: Es entzieht den Zugriff dem ganzen Google-Projekt und könnte auch den Desktop abmelden.
- Gmail beendet eine IMAP-Verbindung mit OAuth nach etwa einer Stunde. Das ist normal und kein Fehler. `IdleConnections` verbindet nach 30 Sekunden neu.

**Microsoft:**
- MSAL braucht `com.microsoft.device.display:display-mask:0.3.0`. Das liegt nicht auf Maven Central, sondern im Feed `https://pkgs.dev.azure.com/MicrosoftDeviceSDK/DuoSDK-Public/_packaging/Duo-SDK-Feed/maven/v1`. Nicht ausschließen: Die Anmelde-Activity erbt von einer Klasse, die es benutzt.
- MSAL verweigert in der Voreinstellung jeden Netzzugriff, wenn das Gerät in Doze ist und die App keine Akku-Freigabe hat. Unser Wecker bekommt aber gerade dann ein kurzes Netzfenster. Darum `power_opt_check_for_network_req_enabled: false`.
- MSAL schreibt in der Voreinstellung ins Logcat. Das wird abgeschaltet.
- `forceRefresh(true)` holt ein Token am Zwischenspeicher vorbei.
- Ein Token gilt für eine Ressource. Graph und IMAP brauchen je ein eigenes.
- Outlook-IMAP: `outlook.office365.com:993`, Recht `https://outlook.office.com/IMAP.AccessAsUser.All`.

**Graph:**
- Delta geht je Ordner. Erlaubt sind unter anderem `changeType=created`, `$select` und `$filter=receivedDateTime ge …`, aber nur in der ersten Anfrage. Danach stecken sie im Link.
- `$deltatoken=latest` ist für Mails nicht dokumentiert, also nicht benutzen.
- Ein verfallener Link kommt als 410 oder als anderer 40x-Fehler mit dem Code `syncStateNotFound`.
- Derselbe Eintrag kann mehrfach kommen. `Retry-After` zählt Sekunden.

## 4. Entscheidungen

Die Schnittstellen aus `plan.md` gelten. Dazu kommt, was dort fehlte:

1. **`TokenProvider.refused(accountId, use)`**: Der Server hat das zuletzt gelieferte Token abgelehnt. Ohne das käme beim zweiten Versuch dasselbe Token aus dem Zwischenspeicher.
2. **Kein Broker** (Microsoft Authenticator). Mit ihm lägen die Tokens in einer anderen App. Folge: Firmen, die den Authenticator als Broker verlangen, gehen in der Testapp nicht.
3. **Die Klingel pausiert das Konto nie.** Fehlt das IMAP-Recht, ist nur „Sofort“ langsamer, denn Graph läuft weiter.
4. **Die Klingel zählt jeden Fehlversuch ohne `Ready`.** Beim dritten in Folge gibt sie auf. Lag es immer nur am Netz, versucht sie es nach 1 Stunde wieder, sonst nach 24 Stunden. `plan.md` nennt nur „am nächsten Tag“, ein Funkloch würde dann aber den ganzen Tag Akku kosten.
5. **Zählen statt laden:** `OutlookProbe` fragt nur IDs ab.
6. **Das Protokoll bekommt die Spalte `newMails`**, sonst lässt sich die Verzögerung nicht messen.

```kotlin
// MAIL/auth/TokenProvider.kt
sealed interface TokenResult { data class Ok(val token: String) : TokenResult; data object NeedsLogin : TokenResult; data object Offline : TokenResult }
enum class TokenUse { GMAIL_IMAP, GRAPH, OUTLOOK_IMAP }
interface TokenProvider {
    suspend fun token(accountId: String, use: TokenUse): TokenResult
    /** The server rejected the last token given out: the next one must be fresh. */
    suspend fun refused(accountId: String, use: TokenUse)
}
```

`Offline` heißt: vorübergehend kein Token, später neu versuchen. Jeder unbekannte Fehler zählt als `Offline`, nie als `NeedsLogin`. So pausiert eine Störung kein Konto.

### Worauf Prüfer besonders achten

1. Der Nutzer meldet sich bei „Neu anmelden“ mit einem **anderen Konto** an → die App sagt es und ändert nichts (Aufgabe 9).
2. Dasselbe Microsoft-Konto ist **zweimal** angelegt und eines wird gelöscht → das andere läuft weiter (Aufgabe 9).
3. **Keine Play-Dienste** auf dem Gerät → Hinweis auf den Weg mit App-Passwort, kein Absturz (Aufgabe 7).
4. Das WLAN zeigt eine **Anmeldeseite**, Graph antwortet mit HTML und Status 200 → `Failed`, der Delta-Link bleibt erhalten (Aufgabe 4).
5. Der Nutzer **bricht die Anmeldung ab** oder dreht dabei das Gerät → das Formular bleibt benutzbar, kein halbes Konto (Aufgabe 9).

## 5. Ablauf, Push und PR

- Alle Worker arbeiten nacheinander auf `sLuCHaa/android-plan`. Die Übergabe läuft über lokale Commits und den „Stand“.
- **2A und 2B** können auf jedem Rechner laufen. **2C und 2D** laufen auf PC 1: Dort hängt das Tablet, und dort liegt der Test-Schlüssel. DESKTOP-187I9HT hat beides nicht. Wechselt der Rechner, muss der Branch vorher gepusht werden. Das gibt der Koordinator frei.
- Vorschlag: ein PR für Etappe 1 und 2 nach Aufgabe 11, wenn die echte Anmeldung klappt. Die Messwerte folgen als kleiner Doku-PR. Danach `gh pr merge --auto --merge` und eine Wache, kein Warten auf die CI.

---

# Worker 2A: Grundlagen, ohne Zugänge

`ART: bau`, Sonnet, medium. Aufgaben 1 bis 6.

### Aufgabe 1: Lokaler Mailserver im Debug-Build, CI aufräumen

**Dateien:**
- Neu: `android/app/src/debug/AndroidManifest.xml`, `android/app/src/debug/res/xml/network_security_config.xml`
- Ändern: `.github/workflows/android.yml`, `docs/android/testapp.md`

- [ ] Overlay anlegen: Das Manifest setzt nur `android:networkSecurityConfig`. Die Datei vertraut in `base-config` den Zertifikaten `system` **und** `user`. Klartext bleibt verboten (`cleartextTrafficPermitted="false"`).
- [ ] Prüfen, dass es nur im Debug-Build steckt: `./gradlew :app:processDebugMainManifest :app:processReleaseMainManifest`, dann in den zusammengeführten Manifesten unter `app/build/intermediates/merged_manifest*` suchen. Erwartet: `networkSecurityConfig` in debug, nicht in release.
- [ ] `testapp.md`, neuer Abschnitt „Mit lokalem Mailserver testen“: eigenes Test-Zertifikat mit der IP des Rechners als SAN, auf dem Gerät als CA-Zertifikat installieren, **nach dem Test wieder entfernen**. Grund nennen: Solange es installiert ist, vertraut der Debug-Build ihm auch bei echten Konten.
- [ ] `android.yml`: `push` nur noch für `main`, damit ein PR nicht doppelt baut. `timeout-minutes: 30`. `concurrency` je Branch mit `cancel-in-progress: true`.
- [ ] Commit: `build(android): trust user certificates in debug builds only`

### Aufgabe 2: Protokoll für die Messung erweitern

**Dateien:** Ändern: `SYNC/SyncLog.kt`, `SYNC/SyncRunner.kt:86-101`, `SYNC/IdleConnections.kt`, `SYNC/InstantSyncService.kt`. Tests: `SyncLogTest`, `SyncRunnerTest`, `IdleConnectionsTest`.

**Liefert:**
- `SyncLogEntry(…, val newMails: Int? = null)`, CSV-Spalte 10 `newMails`, leer ohne Wert
- `SyncWord.IDLE_LOST = "idle-lost"`, `BELL_OFF = "bell-off"`, `BELL_RETRY = "bell-retry"`
- `IdleHost.dropped(accountId: String)`

- [ ] Fehlschlagende Tests schreiben:
  - `newMailsAreLogged`: `SyncResult.Ok(2)` → die Zeile endet auf `,ok,2`. `Failed` → sie endet auf `,failed,`.
  - `linesOfTheOldFormatAreStillRead`: eine Zeile mit 9 Feldern → Eintrag mit `newMails == null`.
  - `aDropAfterReadyIsReportedOnce`: `Ready`, dann `Lost(60_000)` → `dropped` genau einmal. `Lost(0)` ohne `Ready` → nie.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:sync:testDebugUnitTest --tests '*SyncLogTest' --tests '*IdleConnectionsTest' --tests '*SyncRunnerTest'`
- [ ] Umsetzen. Der Dienst schreibt in `dropped` das Ereignis `IDLE_LOST` mit der Art des Kontos. Damit sind auch die stündlichen Abbrüche von Gmail zählbar.
- [ ] Tests grün, Commit: `feat(android): log new mails and dropped connections`

### Aufgabe 3: IMAP holt ein abgelehntes Token einmal frisch

**Dateien:** Neu: `MAIL/auth/TokenProvider.kt` (Abschnitt 4), `MAIL/auth/ImapTokens.kt`. Ändern: `MAIL/imap/ImapClient.kt`, `MAIL/imap/IdleConnection.kt`. Tests: `ImapClientTest`, neu `auth/ImapTokensTest`.

**Liefert:**
```kotlin
// ImapClient.kt
data class OAuth(val accountId: String, val onRefused: suspend () -> Unit = {}, val token: suspend () -> String) : ImapAuth
data class Lost(val afterMillis: Long, val trouble: ConnectionTrouble = ConnectionTrouble.SERVER) : IdleEvent
// ImapTokens.kt
fun TokenProvider.imapAuth(accountId: String, use: TokenUse): ImapAuth.OAuth
```

- [ ] Fehlschlagende Tests schreiben, mit `ScriptedImapServer`:
  - `aRefusedTokenIsRenewedOnce`: Der Server lehnt `old` ab und nimmt `new` an → `inboxState` liefert den Stand, `onRefused` lief einmal, der Server sah zwei Anmeldungen. Derselbe Fall für `idle` → `Ready`, kein `NeedsLogin`.
  - `twoRefusalsNeedTheLogin`: Der Server lehnt immer ab → `ImapLoginException` beziehungsweise `NeedsLogin`, genau zwei Anmeldungen.
  - `aTokenThatNeedsTheUserIsNotAskedTwice`: `token` wirft `ImapLoginException` → `onRefused` lief nie, `token` einmal.
  - `aRefusedPasswordIsNotTriedAgain`: `ImapAuth.Password` → genau eine Anmeldung.
  - `ImapTokensTest`: `Ok("t")` → `"t"`. `NeedsLogin` → `ImapLoginException`. `Offline` → `ImapUnavailableException` mit `trouble == UNREACHABLE`. `onRefused` ruft `refused` mit Konto und Zweck.
  - `aLostConnectionTellsTheTrouble`: Port ohne Server → `Lost(0, UNREACHABLE)`.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*ImapClientTest' --tests '*ImapTokensTest'`
- [ ] Umsetzen. Der zweite Versuch läuft in `AngusImapClient` mit einer neuen `ImapSession`, für beide Wege an einer Stelle.
- [ ] Tests grün, Commit: `feat(android): renew a refused imap token once`

### Aufgabe 4: Graph-Abfrage für Outlook

**Dateien:** Neu: `MAIL/graph/GraphClient.kt`, `MAIL/graph/OutlookProbe.kt`, Tests `graph/GraphClientTest`, `graph/OutlookProbeTest`. Ändern: `libs.versions.toml` (`okhttp` und `mockwebserver3`, beide 5.5.1), `core/mail/build.gradle.kts`.

**Liefert:**
```kotlin
interface GraphClient { suspend fun inboxDelta(token: String, deltaLink: String?): DeltaPage }
data class DeltaPage(val changedIds: List<String>, val removedIds: List<String>, val nextLink: String?, val deltaLink: String?)

sealed class GraphException(message: String) : IOException(message)
class GraphLoginException : GraphException            // 401
class DeltaExpiredException : GraphException          // 410, or 40x with code syncStateNotFound
class GraphBusyException(val retryAfterSeconds: Long?) : GraphException   // 429, 503, 504
class GraphUnavailableException(val trouble: ConnectionTrouble) : GraphException

class OkHttpGraphClient(clock: () -> Long) : GraphClient   // internal constructor with baseUrl for tests

interface GraphStateStore { fun load(accountId: String): String?; fun save(accountId: String, deltaLink: String); fun forget(accountId: String) }
class PrefsGraphStateStore(context: Context) : GraphStateStore   // prefs "graph-state"

class OutlookProbe(
    private val tokens: TokenProvider, private val graph: GraphClient,
    private val states: GraphStateStore, private val clock: () -> Long,
    private val onTrouble: (ConnectionTrouble) -> Unit = {},
) : MailSyncer
```

Erste Anfrage: `GET https://graph.microsoft.com/v1.0/me/mailFolders/inbox/messages/delta?changeType=created&$select=id&$filter=receivedDateTime ge <jetzt, UTC, ISO 8601>`. `inboxDelta` nimmt als `deltaLink` auch einen `nextLink`.

- [ ] Fehlschlagende Tests für `GraphClientTest` schreiben, mit MockWebServer:
  - `theFirstRequestAsksOnlyForNewIds`: Pfad und die drei Parameter wie oben, `Authorization: Bearer t`.
  - `aPageIsRead`: zwei IDs, ein `@removed`, ein `@odata.nextLink` → passende `DeltaPage`.
  - `errorsAreToldApart`: 401, 410, 400 mit `syncStateNotFound`, 429 mit `Retry-After: 10` → 10, 429 ohne Header → `null`, 500 → `GraphUnavailableException(SERVER)`.
  - `aLoginPageOfTheWifiIsNoAnswer`: 200 mit HTML → `GraphUnavailableException`.
  - `theTokenOnlyGoesToGraph`: Link auf einen fremden Host, mit `http` oder eine Weiterleitung dorthin → `GraphUnavailableException`, keine Anfrage dort.
  - `cancellingEndsTheRequest`: Abbruch der Coroutine bricht den OkHttp-`Call` ab.
- [ ] Fehlschlagende Tests für `OutlookProbeTest` schreiben, mit Fakes:
  - Erster Lauf → folgt allen `nextLink`, speichert den Delta-Link, `Ok(0)`.
  - Zweiter Lauf mit den IDs `a`, `b` auf Seite 1 und `b`, `c` auf Seite 2 → `Ok(3)`.
  - Der Link wird erst nach der letzten Seite gespeichert. Fehler auf Seite 2 → alter Link bleibt, `Failed`.
  - 410 → neuer Delta-Link, `Ok(0)`. Scheitert der Neuanfang auch mit 410 → `Failed`, keine Schleife.
  - 401 → `refused(id, GRAPH)`, neues Token, dieselbe Anfrage noch einmal → `Ok`. Zweimal 401 → `NeedsLogin`.
  - `TokenResult.NeedsLogin` → `NeedsLogin`. `Offline` → `Failed`, `onTrouble(UNREACHABLE)`, kein Aufruf bei Graph.
  - 429 mit 120 → `RetryLater(jetzt + 120_000)`. Ohne Header → 60 Sekunden. Höchstens 1 Stunde.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*.graph.*'`
- [ ] Umsetzen. JSON mit `org.json`. OkHttp ohne Weiterleitungen und ohne Logging-Interceptor, Zeitlimits 20 s Verbindung und 30 s Lesen.
- [ ] Tests grün, Commit: `feat(android): outlook probe over graph delta`

### Aufgabe 5: Outlook-Klingel

**Dateien:** Neu: `MAIL/graph/OutlookBell.kt`, Test `graph/OutlookBellTest`. Ändern: `SYNC/InstantSyncService.kt:193-198`, `InstantSyncTest`.

**Braucht:** `ImapAuth.OAuth.accountId` und `IdleEvent.Lost.trouble` aus Aufgabe 3, `BELL_OFF` und `BELL_RETRY` aus Aufgabe 2.

**Liefert:**
```kotlin
const val OUTLOOK_IMAP_HOST = "outlook.office365.com"
/** Rings for new mail only. Never asks for a login, because the account works without it. */
class OutlookBell(private val client: ImapClient, private val state: BellState, private val clock: () -> Long) : ImapClient by client
class BellState(context: Context) {            // prefs "outlook-bell"
    fun retryDue(accountId: String, now: Long): Boolean   // true once, then cleared
    fun forget(accountId: String)
}
```

`OutlookBell` greift nur bei `config.host == OUTLOOK_IMAP_HOST` mit `ImapAuth.OAuth`. Alles andere reicht es unverändert durch.

- [ ] Fehlschlagende Tests für `OutlookBellTest` schreiben:
  - `otherServersAreLeftAlone`: Gmail mit `NeedsLogin` → `NeedsLogin`.
  - `aRefusedLoginNeverPausesTheAccount`: `NeedsLogin` → `Lost(0)`.
  - `theThirdFailureInARowGivesUp`: dreimal `NeedsLogin` oder `Lost(0)` → `Lost`, `Lost`, `NotSupported`.
  - `readyStartsTheCountAgain`: zwei Fehler, `Ready`, `Lost(60_000)`, zwei Fehler → kein `NotSupported`.
  - `accountsAreCountedApart`: zwei Fehler bei A und einer bei B → kein `NotSupported`.
  - `theNextTryComesAfterADay`: nach Ablehnungen `retryDue` bei 23 h 59 min `false`, bei 24 h `true`, danach `false`.
  - `afterNetworkTroubleItComesAfterAnHour`: dreimal `Lost(0, UNREACHABLE)` → `true` nach 1 h.
  - `theWaitSurvivesARestart`: neue `BellState` mit denselben Prefs → dasselbe Ergebnis.
  - `notSupportedByTheServerGivesUpAtOnce`: `NotSupported` → weitergereicht, neuer Versuch nach 24 h.
- [ ] Fehlschlagender Test in `InstantSyncTest`: `aRingAsksGraphOnce`: Outlook-Konto auf „Sofort“, nach dem Abruf zum ersten `Ready` ein `Changed` → genau ein weiterer `MailSyncer.sync`, kein `inboxState`. Dazu `givingUpIsLogged`: `NotSupported` bei einem Outlook-Konto → Ereignis `bell-off`, bei IMAP keines.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*OutlookBellTest' :core:sync:testDebugUnitTest --tests '*InstantSyncTest'`
- [ ] Umsetzen. `NotSupported` führt im vorhandenen Weg zu `setIdle(NO)` und damit zu 2 Minuten (`SyncPlanner`). Die Fehlerzahl bleibt im Speicher, nur die Zeit des nächsten Versuchs wird gespeichert.
- [ ] Tests grün, Commit: `feat(android): outlook bell over imap idle`

### Aufgabe 6: Werkzeuge für die Messung

**Dateien:** Neu: `docs/android/messung/testmails.py`, `docs/android/messung/auswertung.py`, `docs/android/messung/test_auswertung.py`, `docs/android/messung.md` (Vorlage). Ändern: `.gitignore`.

Python 3.11, nur Standardbibliothek.

- [ ] `testmails.py --smtp-host H --smtp-port 465 --user U --to adressen.txt --every 20 --count 24 --out sent.csv`: Das Passwort fragt `getpass` ab. Betreff und Text sind fest („Prudii-Test“ und die Nummer). `sent.csv` enthält nur `number,sentAt` in Epoch-Millisekunden, keine Adressen. Eine gescheiterte Mail beendet den Lauf nicht, sie fehlt in der Liste mit Hinweis auf der Konsole.
- [ ] `adressen.txt`, `sent.csv`, `sync-log*.csv` und `batterystats*.txt` in `docs/android/messung/` kommen in die `.gitignore`.
- [ ] Fehlschlagende Tests in `test_auswertung.py` schreiben (`unittest`) für `intervals(entries, kind) -> list[int]`, `delays(entries, sent, kind) -> tuple[list[int], int]` (Verzögerungen und Zahl der fehlenden Mails) und `summary(values) -> Summary(median, p95, max)`:
  - Abstand = Differenz der `startedAt` zweier Läufe mit Ergebnis `ok`. Zeilen mit Trigger `event` und `manual` zählen nicht. Eine Stunde ohne `ok` ergibt also einen Abstand von einer Stunde.
  - Verzögerung: Ein Lauf mit `newMails = n` holt die ältesten `n` noch offenen Mails ab, die vor seinem `endedAt` verschickt wurden. Mails um 0 und 20 min, ein Lauf um 25 min mit `2` → 25 und 5 min.
  - Eine nie gefundene Mail zählt als fehlend und taucht in keiner Verzögerung auf.
  - `p95` ist der kleinste Wert, den mindestens 95 % der Werte nicht überschreiten: 1 bis 20 → 19.
- [ ] Laufen lassen, erwartet: rot. `python -m unittest discover docs/android/messung`
- [ ] Umsetzen. `auswertung.py sync-log.csv --sent sent.csv --from ISO --to ISO` gibt je Kontoart eine Markdown-Zeile aus: Abstand und Verzögerung (Median, 95 %, Maximum), fehlende Mails, Zahl von `idle-lost`, `bell-off` und Fehlern.
- [ ] `messung.md` als Vorlage: je Gerät Modell, Android, One UI, Auto Blocker, Stufe im Akku-Menü. Je Nacht eine leere Tabelle mit den Spalten der Auswertung und Akku in mAh und Prozent. Dazu die Zielwerte aus Aufgabe 12.
- [ ] Tests grün, Commit: `feat(android): tools for measuring sync delays`
- [ ] Übergabe: „Stand“ ergänzen, Commit, `worker_done`.

---

# Worker 2B: Anmeldung und Oberfläche

`ART: bau`, Sonnet, medium. Aufgaben 7 bis 9. Baut und testet ohne Zugänge, eine echte Anmeldung folgt in Aufgabe 11.

### Aufgabe 7: Google-Anmeldung

**Dateien:** Neu: `MAIL/auth/GoogleAuth.kt`, `MAIL/auth/PlayGoogleAuthApi.kt`, Test `auth/GoogleAuthTest`. Ändern: `libs.versions.toml` (`play-services-auth` 22.0.0), `core/mail/build.gradle.kts`.

**Liefert:**
```kotlin
const val GMAIL_SCOPE = "https://mail.google.com/"
sealed interface GoogleGrant { data class Token(val value: String) : GoogleGrant; data class Consent(val intent: PendingIntent) : GoogleGrant }
class GoogleAuthException(val code: Int) : Exception("google auth $code")

interface GoogleAuthApi {
    fun isAvailable(): Boolean
    fun chooseAccountIntent(): Intent
    /** Throws [GoogleAuthException]. */
    suspend fun authorize(email: String): GoogleGrant
    fun grantFrom(data: Intent?): GoogleGrant
    suspend fun clear(token: String)
}
class PlayGoogleAuthApi(context: Context) : GoogleAuthApi

class GoogleAuth(private val api: GoogleAuthApi) {
    suspend fun token(email: String): TokenResult
    suspend fun refused(email: String)
}
```

- [ ] Fehlschlagende Tests schreiben, mit einem Fake für `GoogleAuthApi`:
  - `Token("t")` → `Ok("t")`. `Consent` → `NeedsLogin`.
  - `GoogleAuthException` mit 4 (Anmeldung nötig) oder 5 (Konto ungültig, etwa vom Gerät entfernt) → `NeedsLogin`. Jede andere Nummer, zum Beispiel 7, 8, 10 und 15 → `Offline`.
  - `refused` → `clear` mit dem zuletzt gelieferten Token dieses Kontos. Ohne früheres Token → kein `clear`.
  - Zwei Adressen → jede bekommt ihr eigenes Token, `refused` für A lässt B in Ruhe.
  - `withoutPlayServicesTheLoginSaysSo`: `isAvailable() == false` → `token` liefert `NeedsLogin`, kein `authorize`.
  - `GoogleGrant.Token.toString()` enthält das Token nicht.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*GoogleAuthTest'`
- [ ] Umsetzen. `PlayGoogleAuthApi` nimmt den Anwendungs-Kontext, setzt `setAccount(Account(email, "com.google"))` und nur `GMAIL_SCOPE`. Kein Client-Schlüssel und keine Web-Client-ID im Code. Tasks über `suspendCancellableCoroutine`. Die Kontowahl filtert auf `com.google` und erlaubt „Konto hinzufügen“.
- [ ] Tests grün, `./gradlew assembleDebug` grün, Commit: `feat(android): google tokens for gmail`

### Aufgabe 8: Microsoft-Anmeldung

**Dateien:** Neu: `MAIL/auth/MicrosoftAuth.kt`, `MAIL/auth/MsalMicrosoftAuthApi.kt`, `MAIL/auth/AccountTokens.kt`, `android/app/src/main/res/raw/msal_config.json`, Tests `auth/MicrosoftAuthTest`, `auth/AccountTokensTest`. Ändern: `android/settings.gradle.kts`, `libs.versions.toml` (`msal` 8.7.1), `core/mail/build.gradle.kts`, `android/app/src/main/AndroidManifest.xml`, `ManifestTest`.

**Liefert:**
```kotlin
val GRAPH_SCOPES = listOf("https://graph.microsoft.com/Mail.ReadWrite", "https://graph.microsoft.com/Mail.Send")
val OUTLOOK_IMAP_SCOPES = listOf("https://outlook.office.com/IMAP.AccessAsUser.All")

enum class MicrosoftTrouble { NEEDS_LOGIN, DECLINED, CANCELLED, TEMPORARY, REFUSED }
class MicrosoftAuthException(val trouble: MicrosoftTrouble, val code: String?) : Exception("microsoft auth $trouble")
data class MicrosoftLogin(val loginId: String, val user: String)      // toString redacted

interface MicrosoftAuthApi {
    /** All throw [MicrosoftAuthException]. */
    suspend fun silent(loginId: String, scopes: List<String>, forceRefresh: Boolean): String
    suspend fun signIn(activity: Activity, scopes: List<String>, alsoAuthorize: List<String>, loginHint: String?): MicrosoftLogin
    suspend fun remove(loginId: String)
}
class MsalMicrosoftAuthApi(context: Context, configResource: Int) : MicrosoftAuthApi

class MicrosoftAuth(private val api: MicrosoftAuthApi) {
    suspend fun token(loginId: String, use: TokenUse): TokenResult
    fun refused(loginId: String, use: TokenUse)
    /** Graph with IMAP; if that is refused or declined, once more with Graph alone. */
    suspend fun signIn(activity: Activity, loginHint: String?): MicrosoftLogin
    suspend fun askForImap(activity: Activity, loginHint: String): MicrosoftLogin
    suspend fun remove(loginId: String)
}

data class TokenAccount(val kind: AccountKind, val user: String, val loginId: String?)   // toString redacted
class AccountTokens(private val find: (String) -> TokenAccount?, private val google: GoogleAuth, private val microsoft: MicrosoftAuth) : TokenProvider
```

`msal_config.json`:
```json
{
  "client_id": "f36e7ea4-f87e-4e7c-bcc3-7a4764f73f16",
  "redirect_uri": "msauth://com.prudii.mail.debug/rF4QexrCgLtvcQ28wnVxyX6ZWh0%3D",
  "broker_redirect_uri_registered": false,
  "account_mode": "MULTIPLE",
  "power_opt_check_for_network_req_enabled": false,
  "authorities": [{ "type": "AAD", "audience": { "type": "AzureADandPersonalMicrosoftAccount" }, "default": true }],
  "logging": { "pii_enabled": false, "log_level": "ERROR", "logcat_enabled": false }
}
```

- [ ] Das Repository aus Abschnitt 3 in `settings.gradle.kts` eintragen, mit `content { includeGroup("com.microsoft.device.display") }`. So kann der Feed nichts anderes liefern.
- [ ] Manifest: `com.microsoft.identity.client.BrowserTabActivity`, `exported="true"`, Intent-Filter `VIEW`, `DEFAULT`, `BROWSABLE` mit Schema `msauth`, Host `com.prudii.mail.debug`, Pfad `/rF4QexrCgLtvcQ28wnVxyX6ZWh0=` (hier **nicht** URL-kodiert).
- [ ] Fehlschlagende Tests schreiben:
  - `ManifestTest.theMicrosoftRedirectComesBackToTheApp`: Die `redirect_uri` aus der Config löst sich über den `PackageManager` zu `BrowserTabActivity` auf.
  - `MicrosoftAuthTest`: `NEEDS_LOGIN` und `DECLINED` → `NeedsLogin`. `TEMPORARY` und `REFUSED` → `Offline`.
  - `GRAPH` und `OUTLOOK_IMAP` fragen je ihre eigene Liste ab, nie beide zusammen.
  - `refused` → der nächste `token` für diesen Zweck hat `forceRefresh = true`, der übernächste nicht mehr. Scheitert das Erneuern mit `TEMPORARY`, bleibt es vorgemerkt.
  - `signIn`: `alsoAuthorize` ist beim ersten Mal die IMAP-Liste. Bei `DECLINED` oder `REFUSED` folgt genau ein zweiter Versuch mit leerer Liste. Bei `CANCELLED` und `TEMPORARY` folgt keiner.
  - `AccountTokensTest`: zwei Google- und zwei Microsoft-Konten → jedes bekommt sein eigenes Token. Unbekanntes Konto, Outlook ohne `loginId` oder ein Zweck, der nicht zur Kontoart passt → `NeedsLogin`.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*.auth.*' :app:testDebugUnitTest --tests '*ManifestTest'`
- [ ] Umsetzen. Fehler zuordnen: `MsalUiRequiredException` → `NEEDS_LOGIN`, `MsalDeclinedScopeException` → `DECLINED`, `MsalUserCancelException` → `CANCELLED`, `MsalServiceException` ab Status 500 oder mit 429 → `TEMPORARY`, sonst `REFUSED`. `MsalClientException` → `TEMPORARY`. Fehlt das Konto in MSAL, gilt `NEEDS_LOGIN`.
- [ ] Ohne `loginHint` mit `Prompt.SELECT_ACCOUNT` anmelden. Sonst nimmt der Browser still das schon angemeldete Konto, und ein zweites ließe sich nicht anlegen.
- [ ] MSAL erst beim ersten Gebrauch anlegen, nicht beim App-Start. Nur die Varianten mit Callback benutzen und in `suspendCancellableCoroutine` packen: Blockierende Aufrufe hielten die Zeitlimits auf.
- [ ] Tests und `./gradlew lintDebug assembleDebug` grün. Neue Berechtigungen im zusammengeführten Manifest prüfen. Erwartet: von MSAL nur `INTERNET` und `ACCESS_NETWORK_STATE`. Alles Weitere, auch von den Play-Diensten, im „Stand“ nennen.
- [ ] Commit: `feat(android): microsoft tokens for graph and imap`

### Aufgabe 9: Alles in der Testapp verbinden

**Dateien:** Ändern: `PROTO/ProtoAccountStore.kt`, `PROTO/AccountLogins.kt`, `PROTO/AccountSyncer.kt`, `PROTO/ProtoSync.kt`, `PROTO/AccountForm.kt`, `PROTO/AccountFormPane.kt`, `PROTO/ProtoScreen.kt`, `android/app/src/main/kotlin/com/prudii/mail/MainActivity.kt`, `docs/android/testapp.md`. Neu: `PROTO/SignIn.kt`. Tests: `ProtoTestBase`, `ProtoSyncTest`, `ProtoAccountStoreTest`, `ProtoScreenTest`, neu `SignInTest`.

**Liefert:**
```kotlin
data class ServerSettings(…, val loginId: String? = null)          // MSAL account id, no secret
suspend fun AccountLogins.saveSignIn(id: String, server: ServerSettings): SaveResult
class ProtoSync(…, googleApi: GoogleAuthApi = PlayGoogleAuthApi(context), microsoftApi: MicrosoftAuthApi = …, graph: GraphClient = …)
```

**Verhalten:**
- Gmail: `imap.gmail.com`, 993, `GMAIL_IMAP`. Outlook: Abruf über `OutlookProbe`. `AccountLogins.imap(id)` liefert für Outlook die Klingel: `OUTLOOK_IMAP_HOST`, 993, `OUTLOOK_IMAP`.
- `InstantSync` bekommt den `OutlookBell` um den IMAP-Client. Vor jedem Outlook-Abruf: `retryDue` → `setIdle(id, UNKNOWN)` und Ereignis `BELL_RETRY`.
- Das Formular zeigt vier Arten. Bei Gmail und Outlook gibt es nur einen Knopf „Mit Google anmelden“ oder „Mit Microsoft anmelden“, keine Felder.
- Bei `NeedsLogin` zeigt die Konto-Karte „Neu anmelden“.
- Outlook mit `idle == NO` auf „Sofort“ zeigt: „Zurzeit alle 2 Minuten. Schneller geht es, wenn IMAP in Outlook eingeschaltet ist.“ Darunter der Knopf „IMAP erlauben“, er ruft `askForImap` auf und setzt danach `idle` auf `UNKNOWN`.
- Wählt der Nutzer „Sofort“ und fehlt das IMAP-Recht, fragt die App es gleich ab. Lehnt er ab, bleibt „Sofort“ gewählt und läuft alle 2 Minuten.
- Fehlertexte der Anmeldung nennen die Nummer, damit der Besitzer sie melden kann: „Google hat die Anmeldung abgelehnt (Fehler 10).“ Nummer 10 heißt: Paketname oder SHA-1 passen nicht zu G1.

- [ ] Fehlschlagende Tests schreiben, mit Fakes für beide Anmeldungen und Graph:
  - `savingAGmailAccountFetchesOverImapWithItsToken` und `savingAnOutlookAccountFetchesOverGraph`.
  - `noTokenLeavesTheMemory`: beide Kontoarten anlegen, abrufen, Protokoll exportieren → das Fake-Token steht in keiner Datei der App, nicht im Export und nicht im Log. Vorlage: `nothingThatNamesAnAccountOrItsPasswordLeaksIntoFiles`.
  - `aDeniedImapRightKeepsTheAccountRunning`: `OUTLOOK_IMAP` → `NeedsLogin`, `GRAPH` → `Ok`: Konto nicht pausiert, nach drei Versuchen Plan alle 2 Minuten.
  - `theBellIsTriedAgainTheNextDay`: 24 h später → `idle == UNKNOWN`.
  - `offlineTokensDoNotPauseTheAccount`: für beide Arten → `Failed(UNREACHABLE)`, `needsLogin == false`.
  - `signingInWithAnotherAccountChangesNothing`: „Neu anmelden“ liefert eine andere Adresse → Hinweis „Das ist ein anderes Konto. Lege es als neues Konto an.“, gespeichertes Konto unverändert. Groß- und Kleinschreibung zählt nicht.
  - `deletingOneOfTwoEqualMicrosoftAccountsKeepsTheOther`: `remove(loginId)` erst, wenn kein Konto mehr diese `loginId` nutzt.
  - `aCancelledSignInLeavesTheFormUsable`: `CANCELLED` → kein Konto gespeichert, Knopf wieder aktiv, kein Fehlertext. `StateRestorationTester` prüft, dass Kontoart und Konto-ID einen Neuaufbau der Activity überstehen.
  - `withoutPlayServicesTheFormExplainsTheAppPassword`: Text „Dieses Gerät hat keine Google-Dienste. Nimm IMAP mit einem App-Passwort.“
  - `accountsOfStageOneAreStillRead`: JSON ohne `loginId` → Konto da, `loginId == null`.
  - `aNewAccountDoesNotUseTheOldGraphState`: anderer Nutzer → `graph-state` und `BellState` vergessen, ebenso beim Löschen.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :app:testDebugUnitTest`
- [ ] Umsetzen. `sameMailboxAs` vergleicht auch `loginId`. Google über `rememberLauncherForActivityResult`: erst Konto wählen, dann bei `Consent` den `PendingIntent` starten. MSAL über die Activity.
- [ ] `testapp.md` anpassen: Anmeldung mit Google und Microsoft, IMAP in Outlook einschalten, „Neu anmelden“, neue Spalte im Protokoll.
- [ ] Alles prüfen: `./gradlew testDebugUnitTest lintDebug assembleDebug --rerun-tasks`. Erwartet: `BUILD SUCCESSFUL`, Lint ohne Fehler.
- [ ] Commit: `feat(android): sign in with google and microsoft`
- [ ] Ganzen Branch seit `3372e7d` von einem frischen Prüfer durchsehen lassen (`superpowers:requesting-code-review`), Funde beheben. „Stand“ ergänzen, Commit, `worker_done`.

---

# Worker 2C: Gerätetest auf PC 1

`ART: bau`, Sonnet, medium. Der Besitzer hilft bei Anmeldungen und Einstellungen. Lange `dumpsys`- und Logcat-Ausgaben liest ein Teil-Agent. Lange Wartezeiten: Test starten, „Stand“ schreiben, `worker_done` melden, ein frischer Worker wertet aus.

### Aufgabe 10: Offene Punkte aus Etappe 1, ohne Zugänge

Der Tablet-Test vom SM-X710 ist ausgewertet, es ist nichts durchgefallen. Offen ist nur Folgendes. Es geht mit lokalem Mailserver (Aufgabe 1) und kann schon laufen, während der Besitzer die Zugänge anlegt.

- [ ] APK auf PC 1 bauen und installieren. Signatur prüfen: `apksigner verify --print-certs`, SHA-1 wie G1.
- [ ] `./gradlew :core:data:connectedDebugAndroidTest` → `CredentialStoreDeviceTest` grün.
- [ ] Eine Stunde mit ausgeschaltetem Bildschirm: IMAP auf „Sofort“, POP3 alle 5 Minuten.
- [ ] Doze-Schnelltest **ohne** Akku-Ausnahme, 15 Minuten eingestellt. Danach derselbe Test mit Ausnahme und 5 Minuten:
  ```bash
  adb shell dumpsys battery unplug
  adb shell dumpsys deviceidle force-idle
  # 30 Minuten warten
  adb shell dumpsys deviceidle unforce
  adb shell dumpsys battery reset
  ```
  Erwartet: Abrufe mit `doze=true` und Ergebnis `ok` im Protokoll.
- [ ] Netzverlust: WLAN 5 Minuten aus, dann an. Erwartet: IDLE verbindet neu und holt eine Mail, die in der Pause kam. Zweite Probe: Der Router trennt das Netz, das WLAN bleibt verbunden.
- [ ] Samsung-Liste: „Liste öffnen“ führt zu „Nie in den Standby“, Prudii lässt sich eintragen.
- [ ] Neustart, App aus der Übersicht wischen, `adb shell am set-standby-bucket com.prudii.mail.debug rare`: Abrufe laufen jeweils weiter.
- [ ] Das Test-Zertifikat vom Gerät entfernen. Ergebnisse in `messung.md`, Commit.
- [ ] Fehler behebt ein frischer Fix-Worker mit `superpowers:systematic-debugging` und einem Test.

### Aufgabe 11: Echte Anmeldung

**Braucht:** G1 bis G4, M1 bis M5, Testkonten. Alles auf Tablet **und** Handy.

- [ ] Die Adresse aus M2 mit `msal_config.json` und dem Manifest vergleichen. Weicht sie ab, zuerst den Signature hash klären, nicht einfach den Code anpassen.
- [ ] Gmail anmelden → erster Abruf „0 neue Mails“, dann eine Testmail → „1 neue Mail“.
- [ ] Outlook.com anmelden. Festhalten: Kam das IMAP-Recht über `withOtherScopesToAuthorize` gleich mit, oder lief der zweite Versuch ohne IMAP?
- [ ] „Sofort“ für beide: Eine Mail löst einen Abruf mit Trigger `service` aus. Outlook: kein `bell-off`.
- [ ] Je ein zweites Google- und Microsoft-Konto: Die Zahlen stimmen je Konto.
- [ ] Still erneuern: App aus der Übersicht wischen, mehr als 60 Minuten warten, Abruf ohne Öffnen → `ok`. Danach das Gerät neu starten, wieder ohne Öffnen → `ok`.
- [ ] Offline: Flugmodus, 10 Minuten, dann an → `failed`, nie `needs-login`. Danach `ok`.
- [ ] Token in Doze ohne Akku-Ausnahme: nach mehr als 60 Minuten `force-idle` → `ok` für Gmail und Outlook. Das prüft, ob das Abschalten der MSAL-Sperre reicht.
- [ ] Zugriff entziehen, in den Konto-Einstellungen bei Google und Microsoft: Die App zeigt „Neu anmelden“ und läuft danach weiter.
- [ ] Das Google-Konto vom Gerät entfernen: Die App zeigt „Neu anmelden“. Kommt eine andere Nummer als 4 oder 5, die Zuordnung in `GoogleAuth` ergänzen.
- [ ] IMAP in Outlook ausschalten → nach drei Versuchen alle 2 Minuten und der Hinweistext. Einschalten, „IMAP erlauben“ → wieder „Sofort“.
- [ ] Nach Tokens suchen, das Ergebnis nur als ja oder nein festhalten: `adb logcat -d` nach `eyJ`, `EwB` und `ya29.`, dazu die Dateien der App über `adb shell run-as com.prudii.mail.debug`. Erwartet: keine Treffer im Klartext.
- [ ] „Stand“ ergänzen, Commit, `worker_done`. Der Koordinator entscheidet über Push und PR (Abschnitt 5).

---

# Worker 2D: Messung

`ART: bau`, Sonnet, medium. Je Abschnitt ein kurzer Worker zum Starten und einer zum Auswerten, kein Worker wartet eine Nacht.

### Aufgabe 12: Messen und auswerten

- [ ] Vorher notieren: Modell, Android- und One-UI-Version, Auto Blocker, Stufe der App im Akku-Menü. Uhren prüfen: Geräte und Sende-Rechner höchstens 2 Sekunden auseinander.
- [ ] Bei „Testing“ (G2): Google vor den Nächten, vor jedem Dauertest und vor dem 24-Stunden-Lauf neu anmelden. Der Ablauf nach 7 Tagen zählt dann nicht als Fehler der App.
- [ ] Nächte ohne Kabel, je 8 Stunden, beide Geräte zugleich. Alle 20 Minuten geht eine Testmail an jedes Konto:

| Nacht | Einstellung | Konten |
|---|---|---|
| 1 | alles aus, Vergleich für den Akku | keine |
| 2 | 15 min, ohne Akku-Freigabe | alle vier |
| 3 | 5 min, mit Freigabe | alle vier |
| 4 | Sofort mit IDLE, mit Freigabe | IMAP, Gmail, Outlook-Klingel |
| 5 | Sofort mit IDLE, **ohne** Freigabe | wie Nacht 4 |
| 6 | Outlook alle 2 min, mit Freigabe | nur Outlook |

  - „Sofort“ ohne Freigabe heißt laut Etappe 1 alle 15 Minuten. Nacht 5 zeigt, ob das stimmt.
  - Für Nacht 6 IMAP im Outlook-Testkonto ausschalten, danach wieder ein.
- [ ] Vor jeder Nacht auf mindestens 80 % laden, `adb shell dumpsys batterystats --reset`, Kabel ab, `testmails.py` starten.
- [ ] Nach jeder Nacht `adb shell dumpsys batterystats com.prudii.mail.debug` sichern, Protokoll teilen, `auswertung.py`, Zeile in `messung.md`.
- [ ] Samsung-Dauertest: App 4 Tage nicht öffnen, mit Akku-Freigabe. Beide Geräte zugleich, eines mit und eines ohne Eintrag bei „Nie in den Standby“. Danach tauschen, noch einmal 4 Tage. Stufe im Akku-Menü und Lücken prüfen.
  - Einstellung: 15 Minuten. Das Protokoll fasst 5.000 Einträge, vier Konten alle 5 Minuten wären in 4 Tagen fast so viele.
- [ ] App von Hand auf „Tiefschlaf“ setzen, 2 Stunden warten, öffnen: Zeigt sie „Dein Gerät hat Prudii angehalten“ (`wasPaused`)?
- [ ] 24 Stunden „Sofort“ mit Gmail und Outlook: Hält die Anmeldung? Wie viele `idle-lost`? Bei Gmail ist etwa einer je Stunde normal.
- [ ] Handy: Wechsel zwischen WLAN und Mobilfunk. Neustart, Wischen und `rare` wie in Aufgabe 10.
- [ ] Abnahme eintragen, mit Akku-Freigabe und Samsung-Eintrag:
  - 5 min: 95 % der Abstände höchstens 7 min, keiner über 15 min, für alle vier Kontoarten.
  - Sofort mit IDLE: 95 % der Mails in 60 s. Outlook alle 2 min: 95 % in 3 min.
  - Akku: höchstens 3 Prozentpunkte mehr je Nacht als „aus“, beim 2-Minuten-Weg höchstens 5.
- [ ] Ein verfehltes Ziel geht mit Zahlen an den Besitzer, bevor Etappe 3 beginnt. Commit: `docs(android): measurements of stage 2`

Die Messung ist knapp: 24 Mails je Nacht und Konto heißt, dass schon zwei späte Mails das 95-%-Ziel reißen. Bei einem knappen Ergebnis die Nacht wiederholen, statt das Ziel zu ändern.

---

## Offene Fragen an den Besitzer

1. **Steht das Google-Projekt auf „Testing“ oder „In production“** (G2)? Davon hängt ab, ob wir während der Messung neu anmelden müssen.
2. **Welches Handy**, mit welcher Android- und One-UI-Version? Ist es für etwa 15 Tage frei? Im Dauertest darf Prudii je 4 Tage nicht geöffnet werden.
3. **Outlook-Firmenkonten ohne Zustimmung des Administrators:** Vorschlag wie in `plan.md`: in Version 1 nicht unterstützen. Damit passt auch der Verzicht auf den Authenticator als Broker.
4. **Wann kommt der PR?** Vorschlag: einer für Etappe 1 und 2 nach Aufgabe 11.

---

## Stand

**22.12.2026, Worker 2B fertig (Aufgaben 7 bis 9), alles lokal committet, nicht gepusht.** Branch `sLuCHaa/android-plan`. 2A: `8722407` bis `c3758c9`. 2B: `f9d043c` (A7 Google), `95e2cec` (A8 Microsoft), `6e0e8ca` (A9 Anmeldung und Verdrahtung), `cbeeec1` (Fixes aus dem Review: Reste in MSAL freigeben, Google-Fehlernummern, Consent-Tests, Doku). Prüfung zuletzt nach `cbeeec1`: `./gradlew testDebugUnitTest lintDebug assembleDebug --rerun-tasks` in `android/` = BUILD SUCCESSFUL. Jede Aufgabe hatte einen Reviewer (A9 mit Opus, zugleich Sicht auf die Verdrahtung); keine offenen wichtigen Befunde.

**Gebaut in 2B:**
- A7: `MAIL/auth/GoogleAuth.kt`, `PlayGoogleAuthApi.kt` (`play-services-auth` 22.0.0). `clear` nutzt `GoogleAuthUtil.clearToken`, nie `revokeAccess`. Fremde Fehler = Code -1 = `Offline`. Keine neuen Berechtigungen, nur Activities/Service der Play-Dienste.
- A8: `MAIL/auth/MicrosoftAuth.kt`, `MsalMicrosoftAuthApi.kt`, `AccountTokens.kt`, `res/raw/msal_config.json`, Feed in `settings.gradle.kts`, `BrowserTabActivity` im Manifest (`tools:ignore="MissingClass"`, weil MSAL nur `implementation` in `core:mail` ist). Sonstige `MsalException` = `REFUSED`; `CANCELLED` beim stillen Token = `Offline`.
- A9: `PROTO/SignIn.kt` (Anmelde-Abschnitt, Google über Launcher, Microsoft über `LocalActivity`), `AccountLogins.saveSignIn/forgetLogin/release`, `AccountSyncer` (Outlook über `OutlookProbe`, `retryDue` -> `setIdle(UNKNOWN)` + `BELL_RETRY`), `ProtoSync` (Glocke um den IMAP-Client, Fakes für die Anmeldungen per Konstruktor), `testapp.md` aktualisiert. `MainActivity.kt` blieb unverändert.

**Neue Berechtigungen im zusammengeführten Debug-Manifest (außer INTERNET, ACCESS_NETWORK_STATE):** `android.permission.NFC` (yubikit über MSAL, plus `uses-feature` usb.host und nfc mit `required=false`), `<pkg>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (androidx-intern), zusätzliche Activities von MSAL/yubikit. Erwartet war nur INTERNET und ACCESS_NETWORK_STATE: Der Besitzer sollte NFC kennen (Datenschutz).

**Nicht erledigt / offen:**
- Gerätepruefungen: nichts auf dem Tablet getestet (Aufgaben 10 und 11, PC 1). Consent-Pfad nur mit Fakes geprüft, nicht gegen echte Play-Dienste.
- Die Tests von A9 wurden nach dem Code geschrieben (nie rot gesehen). Der Reviewer schlug vor, je einmal `OTHER_ACCOUNT`-Prüfung, `usesLogin` und `tryTheBellAgain` kaputt zu machen und zu prüfen, dass Tests rot werden.
- Glocke nicht über den echten `InstantSyncService` getestet (nur Teile); der Gerätetest deckt Konstruktor-Verdrahtung und das Wiederverbinden nach `UNKNOWN` ab.
- Kleine Befunde ohne Änderung: `MicrosoftAuth.refused` kann bei gleichzeitigem `silent` das Merkzeichen verlieren; Abbruch der Coroutine bricht MSAL nicht ab; wird die Activity während der Microsoft-Anmeldung neu gebaut, geht das Ergebnis verloren (Nutzer meldet sich neu an); Offline zeigt „abgelehnt“ als Text; zweites `Consent` still ignoriert; `noTokenLeavesTheMemory` prüft kein Logcat.
- Die Breitprüfung über den ganzen Branch seit `3372e7d` (final-review) steht noch aus: sinnvoll nach Aufgabe 11. Git meldet CRLF->LF-Warnungen.
- Das Skript `task-brief` kennt nur „Task“-Überschriften; Briefs wurden mit sed aus den „Aufgabe“-Abschnitten geschnitten (`.superpowers/`, git-ignoriert).

**23.12.2026, Aufgabe 10 am Tablet geprüft:** Ergebnisse in `messung.md` (Abschnitt „Gerätetest Etappe 1 nachgeholt“). Offen: Prudii erscheint nicht in Samsungs Liste „Nie in den Standby“ (Auswahl); Signatur-SHA-1 weicht ab (Test-Schlüssel fehlt auf PC 1); `idle-lost` ohne Netzänderung einmal beobachtet; Router-Trennung nicht prüfbar. Aufgabe 11 nicht begonnen.

**22.12.2026, Aufgabe 11 am Tablet (kurz, Tablet danach an Komtex):** Gmail (Testkonto) und Outlook (echtes privates Konto) angemeldet, erster Abruf ok/0, dann ok/1. IMAP-Recht kam bei Outlook offenbar gleich mit (kein „IMAP erlauben“, nach „Sofort“ zwei Verbindungen auf Port 993). Keine Tokens im Klartext. **Offen:** Nach „Sofort“ lösten Testmails in 4,5 Minuten keinen `service`-Abruf aus, obwohl der Dienst lief; Ursache ungeklärt. Nicht geprüft: zweite Konten, still erneuern, Neustart, Offline, Doze, Zugriff entziehen, IMAP aus. Einzelheiten in `C:/tmp/android-aufgabe11/bericht.md`.

**Nächster Schritt jetzt:** „Sofort“ mit dem Gmail-Testkonto klären (`IdleConnections.kt`, `InstantSyncService.kt`), danach die langen Punkte von Aufgabe 11 nachholen.

**Nächster Schritt:** Worker 2C (Aufgaben 10 und 11) auf PC 1 mit Tablet. Vorher muss der Koordinator den Branch pushen (Rechnerwechsel, Abschnitt 5). Aufgabe 11 braucht die echten Zugänge des Besitzers.

**Offene Vermutungen, prüft Aufgabe 11:**
- Google liefert im Hintergrund und nach einem Neustart Tokens ohne Activity.
- Private Microsoft-Konten erlauben Graph und IMAP in einer Anmeldung.
- Tokens lassen sich auch in Doze ohne Akku-Ausnahme erneuern.

**Bewusst nicht in dieser Etappe:** die kleinen Punkte aus dem Stand von `plan.md` zu POP3-Codes, `InstantSyncService.kt:223-235` und `IdleConnections.kt:186`. Sie kommen nur dran, wenn der Gerätetest sie zeigt.
