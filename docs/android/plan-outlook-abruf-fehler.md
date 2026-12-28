# Plan: Outlook-Abruf-Fehler vom 28.12.2026 (Branch sLuCHaa/stonefish, nur lokal, nicht pushen, kein PR)

Auftrag (Spec, ART: fix): Wege finden, auf denen der Outlook-Abruf (Android, Ordner android/) in einen Fehler gerät, der erst durch Neustart verschwindet. Nur beheben, was ein Test belegt. Fehlt der Fehlertext, ergänzen (ohne Konto- und Serverdaten). Prüfen: `testDebugUnitTest lintDebug assembleDebug`. Lokal committen, kein Trailer, kein Hinweis auf Claude. Keine connected-Tests, kein adb uninstall, keine App-Daten löschen, nie Schlüssel/Token/gradle.properties ausgeben. Ein anderer Worker ändert parallel AppSync (Abruf beim Öffnen und per Hand, Vordergrunddienst): dort nichts ändern.

Bericht an den Koordinator (worker_done) muss enthalten: wahrscheinlichste Ursachen mit Datei:Zeile (getrennt: belegt / Vermutung), was geändert ist, wo der Besitzer Fehlertext und Abruf-Protokoll findet, und ob es Erneut-anmelden / Wiederholen gibt.

## Stand (29.12.2026, Worker 1, bei ~200k Kontext übergeben)

### Gelesen und ausgewertet (nicht noch einmal lesen)
GraphClient.kt (Fehlerabbildung `failure` 683-692, `send` 636-672), GraphCalls.kt, GraphSyncer.kt, OutlookBell.kt, MicrosoftAuth.kt, MsalMicrosoftAuthApi.kt, AccountTokens.kt, TokenProvider.kt, SyncRunner.kt, SyncLog.kt, SyncPauseStore.kt, SyncPlanner.kt (Outlook-Takt 2 min ohne IDLE, Zeile 40), FetchQueue.kt, LimitedRun.kt, AccountLocks.kt, AccountSyncer.kt, AppSync.kt (nur lesen: 560-700, 1000-1090), AccountPage.kt 128-140, InboxBridge.kt 86/105.

### Befunde (alle bisher nur Vermutung, kein Test belegt einen Dauerfehler)
1. Anzeige „Letzter Abruf fehlgeschlagen" ist nur im Speicher: `AccountSyncer.kt:103-107` (`state`, „Of this process only"). Sie wird nur durch einen fertigen Lauf ersetzt (`report`, Zeile 109 und 172-179). Ein abgebrochener Lauf (outcome null) lässt den alten Fehler stehen. Neustart leert sie. Das passt zur Meldung „nach ein paar Neustarts weg". Wahrscheinlichste Ursache, aber Vermutung.
2. Jeder fehlgeschlagene Lauf zählt als Lauf (`SyncRunner.kt:180 markRun`), nächster Versuch nach Takt (Outlook ohne IDLE 2 min).
3. `MicrosoftAuth.kt:49-54`: TEMPORARY, REFUSED, OFFLINE, CANCELLED werden alle zu `TokenResult.Offline`, dann `GraphCalls.kt:31` `GraphUnavailableException(UNREACHABLE)`. Ein MSAL-Fehler sieht so aus wie „kein Netz". Vorher war er im Protokoll nicht zu unterscheiden.
4. `GraphCalls.token()` hat keine eigene Zeitgrenze (IMAP hat sie: `ImapSession.kt:85`). Hängt MSAL, hält der Lauf `SyncRunner.lock` und die Kontosperre bis zur 90-s-Grenze (`LimitedRun.kt`); danach bleibt die hängende Coroutine ohne Neustart. Vermutung, nicht belegt.
5. `MsalMicrosoftAuthApi.kt:31-36`: Client wird einmal gemerkt und nie neu erzeugt. Wird die Erzeugung abgebrochen, wird er nicht gespeichert. Vermutung.
6. Gespeicherte Delta-Links: `GraphClient.kt:686-690` kennt nur 410 und `syncStateNotFound` als „abgelaufen"; jedes andere 4xx (z. B. 400 mit anderem Code) wird `GraphRefusedException` und der Posteingang bleibt dauerhaft „failed", auch nach Neustart (Link steht in der DB). Vermutung, ob Graph so antwortet, ist ungeprüft. Nicht beheben ohne Beleg.
7. 401 nach erneuertem Token → `NeedsLogin` → Pause auf Platte (`SyncPauseStore.kt:49-58`), bleibt bis neue Anmeldung. Neustart hilft nicht. Anzeige „Erneut anmelden": `AccountPage.kt:128-132` (`SignInAgainPage`). Gewollt.
8. Bell (OutlookBell) betrifft nur Push, nie die Anzeige „Abruf fehlgeschlagen". Kein Befund.
9. Wiederholen gibt es: Kontoseite „Jetzt versuchen" (`AccountPage.kt:134-139`, `model.fetchNow()`), „Jetzt abrufen". Erneut anmelden gibt es nur bei `needsLogin`. Die Fehleranzeige selbst nennt KEINE Ursache (`isTrouble` ist nur Boolean, `InboxBridge.kt:105`).
10. Wo der Besitzer das Protokoll findet: `DiagnosticsPane.kt:41-57` (Knopf „Protokoll teilen", `MainActivity.kt:168/594` → `AppSync.exportLog()` `AppSync.kt:1074` → Datei `prudii-abrufe.csv`). Einstieg in der App noch nachsehen (wo `diagnosticsFooter` eingebunden ist, `MainActivity.kt:168`) und im Bericht nennen.

### Schon geändert (lokal, ungetestet, noch nicht kompiliert)
- `core/mail/.../net/TroubleSink.kt`: neues `cause` (erste Ursache gewinnt), `reportCause(word)`, `cleanCause(word)` (nur a-z 0-9 . _ -, max 48).
- `core/mail/.../auth/MicrosoftAuth.kt`: `token()` meldet `ms-<TROUBLE>[-<MSAL-Code>]`.
- `core/mail/.../graph/GraphSyncer.kt`: `guarded` und Ordnerschleife melden Ursache (`inbox-`/`folder-` Präfix; `graph-login|busy|refused-<code>|<trouble>[-reached]|gone|delta-expired|status-<code>`; `db-<Klasse>`); Funktion `GraphException.causeWord()` am Dateiende.
- `core/sync/.../SyncLog.kt`: `SyncLogEntry.cause`, 11. CSV-Spalte `cause`, Lesen von 9 bis 11 Feldern.
- `core/sync/.../SyncRunner.kt`: `attempt` legt ein `TroubleSink` an (`withContext(trouble)`), schreibt `cause` (nicht bei ok); Ausnahme aus dem Syncer → `error-<klasse>`.
- `app/.../account/AccountSyncer.kt:144`: nimmt das Sink aus dem Kontext, wenn da (sonst neues). Das ist die einzige Änderung am App-Modul; AppSync.kt ist unberührt.
- Tests neu: GraphSyncerTest (causeOf, 4 Tests am Ende), MicrosoftAuthTest (`aFailedTokenNamesWhatMsalSaid`), SyncLogTest (Kopfzeile + 2 Tests), SyncRunnerTest (`theLogNamesWhyARunFailed`, zwei `endsWith` angepasst).

### Offen (Etappe 2, frischer Worker, Sonnet medium genügt)
1. Kompilieren und Tests laufen lassen, Fehler beheben: `cd android; ./gradlew :core:mail:testDebugUnitTest :core:sync:testDebugUnitTest` (gezielt mit `--tests`), danach `testDebugUnitTest lintDebug assembleDebug` ganz. Lange Ausgaben durch einen Teil-Agenten lesen lassen. Mögliche Stolpersteine: `runBlocking(sink)` im GraphSyncerTest, `coroutineContext`-Import im MicrosoftAuthTest, `thrown`/`trouble` im `attempt`, erwartete Cause-Wörter (Kleinschreibung, `graph-unreachable`, `ms-temporary-…`), CRLF-Dateien (mit Python `newline=''` bearbeitet).
2. `docs/android/messung/auswertung.py` Zeile 39-47: `parse_log` akzeptiert nur 9 oder 10 Felder, sonst werden neue Zeilen übersprungen. Auf `(9, 10, 11)` ändern, `new` aus Feld 9 nur bei `len >= 10`; dazu `test_auswertung.py` (Kopfzeile Zeile 90) anpassen und `python -m pytest docs/android/messung/test_auswertung.py` (oder `python -I`) laufen lassen.
3. Anzeige: Ursache für den Besitzer sichtbar machen, klein halten. Vorschlag: `FetchOutcome.Failed` trägt zusätzlich `cause: String?` (aus `trouble.cause`, `AccountSyncer.kt:155`), `AccountState`/`AccountUi` (`AccountsBridge.kt:163`, `AccountsHost.kt:96`) reichen es durch, `AccountPage.kt:134-139` zeigt unter „Letzter Abruf fehlgeschlagen" eine Zeile „Code: …" (neuer String in allen `values*/strings.xml` der Accounts-Feature, Muster `problem_number`). Nur machen, wenn der Aufwand klein bleibt; sonst im Bericht als Vorschlag nennen. AppSync.kt nicht anfassen (anderer Worker).
4. Optional mit Test, nur wenn belegbar: `GraphCalls.token()` mit Zeitgrenze (Befund 4). Ohne Beleg nicht ändern.
5. Lokal committen (Deutsch oder Englisch wie die letzten Commits, englisch, `fix(android): …`, KEIN Trailer, kein Claude-Hinweis), nicht pushen, kein PR.
6. `worker_done` mit dem Bericht (siehe oben). Wichtig im Bericht: kein Test belegt einen Dauerfehler; wahrscheinlichste Ursache ist die nur im Speicher stehende Fehleranzeige nach einem kurzen Token- oder Netzfehler (Vermutung); neu ist die Ursachenspalte `cause` im Protokoll.
