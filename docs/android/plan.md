# Prudii Mail für Android: Plan

> **Für Worker:** Pflicht-Skill `superpowers:subagent-driven-development`. Lies nur „Regeln für alle Etappen“ (4.3), deine Etappe und den „Stand“. Etappe 1 nennt dazu einzelne Absätze aus Abschnitt 3. Schritte haben Kästchen (`- [ ]`) zum Abhaken.

**Ziel:** Eine native Android-App in Kotlin für Handy und Tablet, die Mails aller vier Kontoarten (IMAP, Gmail, Outlook, POP3) direkt beim Anbieter holt und neue Mails meldet, ohne eigenen Server.

**Architektur:** Kotlin und Compose im Ordner `android/` dieses Repos. Das Gerät spricht direkt mit IMAP, SMTP, POP3 und Microsoft Graph. Ein zentraler Planer entscheidet je Konto zwischen Dauerverbindung, Wecker und WorkManager.

**Technik:** Kotlin, Jetpack Compose, Room, Hilt, WorkManager, Angus Mail, OkHttp, MSAL, jsoup. Versionen stehen in Abschnitt 4.

**Auftrag:** Bestandsaufnahme und Plan für die Android-App; die Abrufzeit soll einstellbar sein (etwa 5, 15 und 30 Minuten). Diese Datei ist Auftrag und Plan zugleich. Stand der Recherche: 22.12.2026, App-Version 1.9.8.

**Abkürzung:** `st/` steht für `src-tauri/src/`.

---

## Das Wichtigste zuerst

- **Kein eigener Server.** Echtes Push über Google (FCM) bräuchte einen, der die Zugangsdaten der Nutzer kennt. Das bräche das README-Versprechen „No server ever sees them“ (`README.md:40`).
- **Entschieden (Besitzer, 22.12.2026):**
  - Bei „Sofort“ gibt es eine dauerhafte Benachrichtigung, und die App bittet um die Akku-Freigabe.
  - Verteilt wird vorerst als APK.
  - IMAP, Gmail, Outlook und POP3 sind alle dabei. Ohne eine davon erscheint keine Version.
  - Getestet wird auf einem Samsung-Handy und einem Samsung-Tablet.
  - Bei Google und Microsoft kann nur der Besitzer etwas anlegen. Die Schritte stehen in Abschnitt 5.
- **So schnell kommt neue Post je Kontoart:**

| Kontoart | Schnellste Einstellung | Technik |
|---|---|---|
| IMAP | Sofort, meist Sekunden | offene Verbindung (IDLE) |
| Gmail | Sofort, meist Sekunden | offene Verbindung (IDLE) |
| Outlook | Sofort: Sekunden, sonst etwa 2 Minuten | IDLE nur als Klingel, sonst Nachfragen bei Graph alle 2 Minuten |
| POP3 | alle 5 Minuten, kein „Sofort“ | das Protokoll kann neue Mails nicht von sich aus melden |

- **Zuerst wird gemessen.** Etappe 1 baut den Abruf für IMAP und POP3, Etappe 2 ergänzt Gmail und Outlook und misst alles auf beiden Samsung-Geräten.
- **Frist für die APK:** Google verlangt weltweit geprüfte Entwickler, auch für Apps außerhalb des Play Stores. Der Start ist im Januar 2027, bis März 2027 soll es überall gelten [Q15]. Der Besitzer muss Prudii vorher anmelden (Abschnitt 5, Teil C).

---

## 1. Was Prudii Mail heute kann

### 1.1 Aufbau

Prudii ist eine Tauri-2-App: Kern in Rust, Oberfläche in React, Daten in SQLite. Einen Android-Teil gibt es nicht.

### 1.2 Konten und Anmeldung

| Thema | Stand | Fundstelle |
|---|---|---|
| Anbieter-Vorlagen | Google, Microsoft, Apple, Fastmail, Proton (über Bridge), WEB.DE, GMX, eigener Server | `src/lib/providers.ts:21-135` |
| Automatische Server-Suche | nicht vorhanden | Suche nach `autoconfig`/`autodiscover` ohne Treffer |
| Google | OAuth mit PKCE, danach Gmail-REST; Rechte `https://mail.google.com/`, `openid`, `email` | `st/oauth.rs:28-31,60,141` |
| Microsoft | OAuth, danach Graph; `Mail.ReadWrite`, `Mail.Send`, `offline_access`, `openid`, `email` | `st/oauth.rs:42-47` |
| Rücksprung nach der Anmeldung | lokaler Port am PC | `st/oauth.rs:157,193` |
| Token erneuern | vorhanden | `st/oauth.rs:313`, `st/credentials.rs:312` |

Android braucht bei Google einen **eigenen OAuth-Client**, weil Google den Rücksprung über einen lokalen Port auf Android nicht mehr vorsieht [Q12]. Bei Microsoft genügt die vorhandene App-Registrierung, ergänzt um die Plattform Android (Abschnitt 5, Teil B).

### 1.3 Protokolle und Abruf

| Thema | Stand | Fundstelle |
|---|---|---|
| Takt | je Konto 0, 1, 5, 15, 30 oder 60 Minuten; Standard 5; 0 = von Hand | `src/components/settings/SettingsPanel.tsx:68-75`, `st/db/mod.rs:80` |
| Wer den Takt gibt | die React-Oberfläche: erste Prüfung nach 5 s, dann alle 30 s | `src/hooks/useAutoSync.ts:84-93` |
| IMAP IDLE | nur INBOX, eigene Verbindung, alle 25 min erneuert, nach Fehlern längere Pausen bis 300 s | `st/idle.rs:66,148` |
| IDLE bei Google/Microsoft mit OAuth | nein, dort nur Takt | `st/commands/sync.rs`, um Zeile 946 |
| IMAP: Änderung erkennen | `STATUS (UIDNEXT UIDVALIDITY MESSAGES)`, neue Mails über `UID SEARCH`, Flags über den ganzen Ordner | `st/imap/mod.rs:431-453,660-666,788-792` |
| Neue `UIDVALIDITY` | Ordner wird verworfen und neu geladen | `st/imap/mod.rs:707` |
| Erster Abruf | alle Kopfzeilen, keine Grenze, je 500 | `st/imap/mod.rs:806,834` |
| Gmail | `historyId`, bei Ablauf voller Abgleich | `st/gmail/api.rs:368`, `st/gmail/sync.rs:672` |
| Outlook | Delta-Link je Ordner, bei Fehler 410 neu | `st/outlook/api.rs:533` |
| POP3 | Vergleich über UIDL; behalten, nach Abruf oder nach Tagen löschen | `st/pop3/sync.rs:50-90,494-501` |
| POP3: Löschen auf dem Server | nur wenn die Mail lokal gesichert ist; dazu ein sichtbarer Warnhinweis | `st/pop3/sync.rs:147`, `st/pop3/store.rs:70` |
| Verschlüsselte Leitung | IMAP nur mit direktem TLS; SMTP mit SSL oder STARTTLS; POP3 auch mit STLS | `st/imap/client.rs:91-103`, `st/smtp/mod.rs:247-260`, `st/pop3/client.rs:197` |

**Offline-Aktionen:** Gelesen, Stern, Archiv, Papierkorb und Löschen landen in `pending_ops` (`st/db/schema.sql:154-164`). Nach 10 Fehlversuchen gehen sie aber verloren:
- Outlook löscht sie (`st/commands/sync.rs:216-227`).
- IMAP lässt sie liegen und versucht sie nie wieder (`st/commands/sync.rs:333-338`).

**Senden:** Es gibt keinen echten Postausgang (`st/commands/send.rs:175`). „Rückgängig“ ist eine Pause von 5 s in der Oberfläche. Geplantes Senden geht nur, solange die App läuft (`st/lib.rs:777-785`). Eine Sperre gegen doppeltes Senden wurde nicht gefunden.

### 1.4 Daten und Verschlüsselung

- Datenbank `prudii.db`, Schema-Version 52, Volltextsuche mit FTS5, **nicht verschlüsselt** (`st/db/mod.rs:9,21,27-34`, `st/db/schema.sql:104`).
- PGP und S/MIME gibt es nicht. `src-tauri/tauri.conf.json:37` nennt „end-to-end encryption“, dazu wurde im Code nichts gefunden.
- Das Backup ist ein ZIP mit lesbarem JSON. **Zugangsdaten können auf Wunsch hinein**, dann verschlüsselt (PBKDF2-SHA256 mit 600.000 Runden, AES-256-GCM), mit einem Passwort ab 8 Zeichen (`st/commands/backup.rs:150-155,341-345,1970-2000`, `st/crypto.rs:11-92`).

### 1.5 Backend

Für Mails gibt es **kein Backend**. `api.prudii.com` dient nur Anmeldung, Lizenz, Team und Schaltern (`st/commands/license.rs:16`, `st/commands/team.rs:60-122`, `st/commands/app_config.rs:35-57`). Bezahlt ist nur „Team“ mit gemeinsamem Postfach und Zuweisungen. Die Lizenz ist an ein Gerät gebunden und läuft ohne Netz 14 Tage weiter (`st/license/token.rs:44-90`, `st/license/mod.rs:14`).

### 1.6 Weitere Funktionen

- **Lesen:** gemeinsamer Posteingang (`src/components/layout/Sidebar.tsx:1035`), Unterhaltungen, Suche, Anhänge, Schutz vor Trackern, Betrugswarnung (`st/scam/`).
- **Ordnen:** Regeln, Kategorien, Zurückstellen, Anheften, Abmelden von Newslettern.
- **Schreiben:** Signaturen, Vorlagen, Abwesenheit über ManageSieve, geplantes Senden.
- **Daneben:** Aufgaben, lokaler Kalender mit ICS-Abo, Kontakte, Export. Die Befehle stehen in `st/lib.rs:1124-1284`.
- **KI:** nur lokal über Ollama (`st/commands/ai.rs:75-82`).
- **Sprachen:** en, de, es, fr, pt, ru, zh (`src/lib/i18n.ts:3-20`).

**Wichtig für den Nutzer:** Zwischen Geräten gleichen sich nur Dinge ab, die auf dem Mail-Server liegen: gelesen, Stern, Ordner, Abwesenheit. Regeln, Aufgaben, Kalender, Signaturen, Vorlagen, Zurückgestelltes und Einstellungen bleiben auf dem Gerät.

---


## 2. Was in die Android-App gehört

| Version 1 | Später | Nicht |
|---|---|---|
| **Alle vier Kontoarten:** IMAP, Gmail, Outlook, POP3 | Zurückstellen, Vorlagen, geplantes Senden | KI über Ollama (läuft am PC) |
| Gemeinsamer Posteingang, Ordner, Unterhaltungen | Kategorien, Abmelden, Regeln, Abwesenheit | Proton Bridge (läuft am PC) |
| Lesen, Suchen, Anhänge | Aufgaben und Kalender | Export |
| Schreiben, Antworten, Weiterleiten, Signatur | Team und Lizenz | eigener Mail-Server oder Push-Dienst |
| Gelesen, Stern, Archiv, Verschieben, Löschen, auch offline | Play Store | |
| Benachrichtigung mit Knöpfen, Abrufzeit je Konto | | |
| Tracker-Schutz, Betrugswarnung, hell/dunkel, 7 Sprachen | | |
| Eigene Ansicht für Tablets | | |
| Update-Hinweis in der App, Übernahme aus dem PC-Backup | | |

Anders als am Desktop:
- **Bilder aus dem Netz** sind zuerst blockiert. Am Desktop lädt die App sie standardmäßig (`st/db/mod.rs:87`).
- **Erster Abruf** nur die letzten 90 Tage; ältere Mails kommen auf Wunsch nach. POP3 kennt kein Datum in der Liste: Dort lädt die App zuerst die neuesten 200 Mails.
- **Offline-Aktionen** gehen nie still verloren. Was nicht klappt, zeigt die App.
- **Senden** bekommt einen echten Postausgang.
- **POP3 lässt Mails auf dem Server liegen.** Löscht ein Gerät sie dort, fehlen sie auf Handy, Tablet und PC, sofern diese sie noch nicht geholt haben. Gelesen und Ordner gleicht POP3 zwischen Geräten nicht ab. Beides sagt die App beim Einrichten.

---

## 3. Abruf ohne Push-Server

### 3.1 Die Android-Regeln

- **Doze (Tiefschlaf):** Liegt das Gerät still, sperrt Android Netz, Wecker und Jobs und öffnet nur kurze Fenster [Q1].
- **WorkManager:** wiederholt frühestens alle 15 Minuten und wartet im Doze auf ein Fenster [Q2].
- **App Standby:** Selten genutzte Apps dürfen weniger. In der Stufe „selten“ gibt es 1 Wecker je Stunde und kein Netz, in „eingeschränkt“ 1 Wecker am Tag [Q3][Q4].
- **Wecker im Doze:** ohne Sonderrecht höchstens 7 je Stunde [Q3]. Die Doku nennt an anderen Stellen Abstände von 9 bis 15 Minuten [Q1][Q5]. Darauf lassen sich 5 Minuten nicht bauen.
- **Akku „Uneingeschränkt“:** Der Nutzer nimmt die App von der Akku-Optimierung aus. Danach gilt:
  - Netz und Wakelocks sind auch im Doze erlaubt [Q1].
  - Für Wecker gibt es laut Doku keine Grenze [Q3].
  - Genaue Wecker gehen ohne die Extra-Berechtigung [Q5].
  - Dienste dürfen aus dem Hintergrund starten [Q6].
- **Vordergrunddienst:**
  - `dataSync` endet nach 6 Stunden am Tag und ist für Dauerbetrieb ungeeignet [Q7].
  - `specialUse` hat keine solche Grenze. Google prüft den Grund nur im Play Store [Q8].
  - `shortService` darf etwa 3 Minuten laufen und braucht keine Extra-Berechtigung [Q8].
- **Dialog für die Akku-Freigabe:** Die APK nutzt den direkten Dialog (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`), ein Tipp genügt. Die Einschränkung dafür ist eine Play-Regel [Q1]. Kommt die App später in den Play Store, muss dieser Punkt neu geprüft werden.
- **`USE_EXACT_ALARM`** ist nur für Wecker- und Kalender-Apps gedacht [Q9]. Wir nutzen es nicht.

### 3.2 Die Wege im Vergleich

„Weckungen“ sind gerechnet, nicht gemessen. „Wachzeit“ nimmt 10 Sekunden je Weckung an.

| Weg | Neue Mail kommt nach | Weckungen/Tag | Wachzeit/Tag | Dauerhafte Benachrichtigung |
|---|---|---|---|---|
| **Sofort mit IDLE** (IMAP, Gmail, Outlook-Klingel) | meist Sekunden | etwa 58, dazu eine je Mail | etwa 10 min | **ja** |
| **Sofort ohne IDLE** (Outlook, Graph alle 2 min) | bis etwa 2 min | 720 | etwa 120 min | **ja** |
| **5 min** (genauer Wecker) | bis etwa 5 min | 288 | etwa 48 min | **nein**, höchstens kurz beim Abruf |
| **15 min** (WorkManager) | wach bis etwa 15 min, im Doze deutlich später | bis 96 | bis 16 min | nein |
| **30 min** (WorkManager) | wach bis etwa 30 min, im Doze später | bis 48 | bis 8 min | nein |

**Zum Akku:** Eine Prozentzahl wäre heute geraten. „Sofort“ mit IDLE weckt das Gerät seltener als der 5-Minuten-Takt. Der 2-Minuten-Weg für Outlook ist rechnerisch der teuerste, darum ist er nur der Ersatz. Thunderbird berichtet aus einem einzelnen privaten Test, dass zwischen 15-Minuten-Abruf und IDLE kein Unterschied zu merken war [Q10]. Etappe 2 misst es für Prudii.

### 3.3 Abruf je Kontoart

| | IMAP | Gmail | Outlook | POP3 |
|---|---|---|---|---|
| **Mails holen** | IMAP | IMAP mit Google-Anmeldung | Graph mit Delta-Link | POP3 |
| **Neues erkennen** | `UIDNEXT`, `UIDVALIDITY` | wie IMAP | Delta-Link je Ordner | Vergleich der UIDL-Liste |
| **„Sofort“** | IDLE | IDLE | IDLE als Klingel, sonst Graph alle 2 min | nicht wählbar |
| **Ersatz, wenn IDLE fehlt** | alle 5 min | alle 5 min | Graph alle 2 min | entfällt |
| **5, 15, 30, 60 min, von Hand** | ja | ja | ja | ja |
| **Vorschlag beim Einrichten** | Sofort | Sofort | Sofort | 5 min |
| **Senden** | SMTP | SMTP mit Google-Anmeldung | Graph | SMTP |

**Ohne Akku-Freigabe** holt jedes Konto, das alle 2 oder 5 Minuten laufen soll, nur alle 15 Minuten. Die App zeigt das am Konto an.

### 3.4 So geht „alle 5 Minuten“ zuverlässig, auch im Doze

1. Der Nutzer wählt 5 Minuten. Die App erklärt den Grund und öffnet den Akku-Dialog. Danach prüft sie `isIgnoringBatteryOptimizations`.
2. Die App stellt **einen** Wecker mit `setExactAndAllowWhileIdle` für das nächste fällige Konto. Alle fälligen Konten laufen zusammen.
3. Klingelt er, stellt die App **zuerst den nächsten Wecker** und startet dann den Abruf. So reißt die Kette auch bei einem Absturz nicht.
4. Der Abruf läuft als `shortService` mit eigener Grenze von 90 Sekunden. Android zeigt solche Benachrichtigungen meist erst nach 10 Sekunden [Q11]. Bei kurzen Abrufen sieht der Nutzer darum meist nichts.
5. Nach Neustart, App-Update und Änderung der Uhrzeit baut die App die Kette neu auf.
6. Ein WorkManager-Job alle 15 Minuten prüft, ob die Kette noch lebt, und repariert sie.
7. **Ohne Akku-Freigabe** verspricht die App keine 5 Minuten. Sie zeigt: „Zurzeit alle 15 Minuten. Für 5 Minuten Akku freigeben.“
8. **Reservelösung:** Schalter „Dauerhaft aktiv halten“. Dann läuft der Dienst durch, mit dauerhafter Benachrichtigung. Er ersetzt die Akku-Freigabe nicht.

Läuft wegen eines anderen Kontos schon „Sofort“, holt derselbe Dienst auch die Takt-Konten ab. **Der Wecker bleibt trotzdem gestellt**, denn ein Dienst allein weckt den schlafenden Prozessor nicht.

### 3.5 So geht „Sofort“

**Für jede IDLE-Verbindung (IMAP, Gmail, Outlook-Klingel):**
- Eine Verbindung je Konto, nur für INBOX. Andere Ordner kommen alle 15 Minuten.
- Erneuern spätestens nach 25 Minuten, gemeinsam für alle Konten mit einem Wecker.
- Viele Netze trennen stille Verbindungen früher. Bricht eine Verbindung zweimal vor dem Erneuern ab, wird der Abstand halbiert, mindestens aber 5 Minuten.
- Nach Netzwechsel sofort neu verbinden. Nach Fehlern warten: 30 s, 60 s, 120 s, höchstens 300 s.
- Wakelock nur beim Arbeiten, nicht beim Warten.

**IMAP:** Kann der Server kein IDLE, läuft das Konto alle 5 Minuten und die App sagt das.

**Gmail:** Gleicher Weg, Anmeldung mit XOAUTH2. Vor jedem Verbinden holt die App ein gültiges Token. Trennt Google die Verbindung nach Ablauf des Tokens, ist das ein normales Neuverbinden, kein Fehler.

**Outlook, zwei Stufen:**
1. **Klingel:** Die App hält eine IMAP-Verbindung zu `outlook.office365.com:993` mit dem Recht `https://outlook.office.com/IMAP.AccessAsUser.All` [Q16]. Meldet sie etwas, holt die App die Mail über Graph. So gibt es nur einen Datenbestand und keine doppelten Mails.
2. **Nachfragen:** Klappt die Klingel nicht, fragt der Dienst alle 2 Minuten den Delta-Link des Posteingangs ab. Graph erlaubt 10.000 Anfragen in 10 Minuten je Postfach und höchstens 4 gleichzeitig [Q17]. Das reicht weit.

Die Klingel kann aus drei Gründen fehlen:
- Bei Outlook.com ist IMAP ab Werk aus. Der Nutzer schaltet es unter „E-Mail“ → „Weiterleitung und IMAP“ ein [Q18].
- Microsoft beschreibt dort selbst Verbindungsfehler, wenn mehrere Programme dasselbe Konto über IMAP nutzen [Q18].
- Firmen können IMAP sperren.

Nach drei Fehlern hintereinander schaltet die App auf Stufe 2 und versucht die Klingel einmal am Tag wieder. Sie zeigt: „Zurzeit alle 2 Minuten. Schneller geht es, wenn IMAP in Outlook eingeschaltet ist.“ Graph-Rechte und IMAP-Recht brauchen getrennte Tokens. Lehnt jemand nur das IMAP-Recht ab, läuft das Konto trotzdem.

**POP3:** „Sofort“ steht nicht zur Wahl, mit dem Satz: „POP3 kann neue Mails nicht sofort melden. Schneller geht es, wenn du das Konto als IMAP einrichtest.“ Außerdem gilt:
- Jeder Abruf ist eine neue Sitzung: anmelden, UIDL-Liste holen, neue Mails laden, abmelden. Der Server sperrt das Postfach in dieser Zeit [Q19]. Darum nie zwei Sitzungen zugleich.
- Meldet der Server „Postfach gesperrt“ oder „zu oft angemeldet“, wartet die App bis zum nächsten Takt und verdoppelt dann den Abstand bis höchstens 60 Minuten. Handy, Tablet und PC können sich hier in die Quere kommen.
- Die `LIST`-Größen und Mails lädt die App nur, wenn die UIDL-Liste Neues zeigt.

### 3.6 Samsung: Akkuregeln

**Was Samsung zusätzlich tut** (Seite für Entwickler [Q13] und Hilfeseite [Q20]):

| Stufe | Wann | Folge |
|---|---|---|
| Standby-Apps („Sleeping apps“) | etwa 3 Tage nicht benutzt und auffälliger Verbrauch | Jobs, Wecker und Vordergrunddienste werden eingeschränkt |
| Tiefschlaf-Apps („Deep sleeping apps“) | lange nicht benutzt, derzeit 16 Tage | läuft nur noch, wenn man sie öffnet; **keine Benachrichtigungen** |
| Nie in den Standby („Never sleeping apps“) | der Nutzer trägt die App ein | wird nicht automatisch schlafen gelegt |

Samsung sagt zu: Seit One UI 6 laufen Vordergrunddienste von Apps mit Ziel Android 14 wie vorgesehen, wenn sie Androids Regeln einhalten [Q13]. **Wie diese Zusage zu den Standby-Regeln passt, sagt Samsung nicht.** Gefährdet sind vor allem Nutzer, die nur Benachrichtigungen lesen und die App tagelang nicht öffnen, und das selten benutzte Tablet.

**Was die App darum auf Samsung-Geräten tut:**
1. Nach der Akku-Freigabe kommt ein zweiter Schritt: „Trage Prudii bei ‚Nie in den Standby‘ ein.“ Der Knopf öffnet die Liste direkt. Samsung nennt dafür die Aktion `com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY`, das Paket `com.samsung.android.lool` und `activity_type = 2` [Q13]. Öffnet sie sich nicht, zeigt die App ihre System-Infoseite und den Weg in Worten: Einstellungen → Akku → Limits für Nutzung im Hintergrund.
2. Die App kann diese Liste nicht auslesen. Sie fragt deshalb nur „Erledigt?“ und behauptet nichts.
3. Sie erkennt Lücken: War der letzte Abruf viel länger her als eingestellt, zeigt sie beim Öffnen „Dein Gerät hat Prudii angehalten“ mit demselben Knopf.
4. Handy und Tablet müssen getrennt eingerichtet werden.

### 3.7 Was offen ist, bis gemessen wurde

- Die Android-Doku ist sich uneinig, ob ein Vordergrunddienst **ohne** Akku-Freigabe im Doze Netz hat [Q1][Q3].
- Ob die Akku-Freigabe allein auf Samsung reicht oder „Nie in den Standby“ zusätzlich nötig ist.
- Wie lange Gmail eine IDLE-Verbindung mit OAuth hält. Vermutung: etwa eine Stunde, dann neu anmelden.
- Wie zuverlässig die Outlook-Klingel ist, bei Outlook.com und bei Firmenkonten.
- Was der 2-Minuten-Weg für Outlook an Akku kostet.
- Wie oft Anbieter eine POP3-Anmeldung erlauben.

---

## 4. Architektur, Bibliotheken und Etappen

### 4.1 Entscheidungen

| Frage | Entscheidung | Grund |
|---|---|---|
| Ort | Ordner `android/` in diesem Repo | gemeinsame Testdaten mit dem Rust-Kern |
| Rust-Kern mitnutzen | nein | gewünscht ist Kotlin; der Abruf hängt am Desktop-Rahmen (`st/commands/*`, `st/idle.rs`) |
| Regeln aus Rust | nach Kotlin übertragen, gegen dieselben JSON-Testfälle geprüft | gilt für `st/scam/`, später `st/categorize/`, `st/sieve/` |
| Gmail | IMAP mit XOAUTH2 statt REST | eine Maschine für alle IMAP-Konten, IDLE inklusive |
| Google-Anmeldung | `AuthorizationClient` der Play-Dienste; ohne Play-Dienste App-Passwort | von Google für Android vorgesehen [Q12] |
| Outlook | Graph für alle Daten und das Senden, IMAP nur als Klingel | gleiche Logik wie am Desktop, ein Datenbestand |
| Microsoft-Anmeldung | MSAL mit der **vorhandenen** App-Registrierung (`st/oauth.rs`, `microsoft_config`), ergänzt um die Plattform Android | keine zweite Registrierung, keine zweite Prüfung |
| POP3 | eigener Abgleich nach dem Vorbild `st/pop3/sync.rs`, Löschen auf dem Server ab Werk aus | mehrere Geräte teilen sich ein Postfach |
| Zugangsdaten | AES-GCM mit Schlüssel aus dem Android Keystore, nie im Klartext | `security-crypto` ist veraltet |
| Datenbank | Room, nicht extra verschlüsselt, `allowBackup=false` | liegt im geschützten App-Bereich |
| Suche | FTS4 | von Room direkt unterstützt |
| HTML-Mails | jsoup-Filter, dann WebView ohne JavaScript und ohne Netz | Vorbild `src/lib/sanitize.ts:168-285` |
| Tablet | eine App, Liste und Mail nebeneinander über `ListDetailSceneStrategy` | siehe 4.5 |
| Verteilung | signierte APK über GitHub Releases, eigener Update-Hinweis | siehe 4.6 |

**Bibliotheken (Maven, 22.12.2026):** Kotlin 2.5.0, AGP 9.5.3, Compose BOM 2026.09.00 (neuere brauchen mehr als `compileSdk 37.0`), Material 3 Adaptive 1.3.0 (`adaptive`, `adaptive-layout`, `adaptive-navigation3`), Room 2.8.5, WorkManager 2.12.0, Navigation3 1.2.2, Paging 3.5.3, WebKit 1.18.0, DataStore 1.3.0, Hilt 2.61, OkHttp 5.5.1, jsoup 1.24.1, Angus Mail 2.0.5 (EPL-2.0), play-services-auth 22.0.0, MSAL 8.7.1. Tests: GreenMail 2.1.18, Turbine 1.2.1, Robolectric 4.18.1, `work-testing` 2.12.0.

### 4.2 Module

| Modul | Aufgabe |
|---|---|
| `android/app` | Start, Navigation, Hilt, Manifest |
| `android/core/sync` | Planer, Wecker, Dienste, Wächter, Samsung-Hilfe |
| `android/core/mail` | IMAP, SMTP, POP3, Graph, Anmeldung |
| `android/core/data` | Room, Zugangsdaten, Repositories |
| `android/core/rules` | reine Kotlin-Regeln: Betrug, HTML-Filter, Tracker |
| `android/feature/*` | Bildschirme: `inbox`, `reader`, `compose`, `accounts`, `settings` |
| `android/feature/update` | Update-Hinweis der APK; eigenes Modul, damit es für den Play Store wegfallen kann |

**Abhängigkeiten, nur in diese Richtung:** `app` → `feature/*` → `core/sync` → `core/mail` → `core/data`. Gemeinsame Typen (`AccountKind`, `SyncMode`, `IdleSupport`, `AccountSchedule`, `AccountStore`, `SyncResult`, `MailSyncer`) liegen in `core/data`, Paket `com.prudii.mail.data`. So kann `core/mail` sie umsetzen, ohne `core/sync` zu kennen.

### 4.3 Regeln für alle Etappen

- App-ID `com.prudii.mail`, Testversion `com.prudii.mail.debug`. `minSdk 29`, `targetSdk 36`, `compileSdk 37`.
- Kein eigener Server, keine Telemetrie, kein FCM.
- Zugangsdaten, Betreffs und Mailinhalte stehen nie im Log.
- **Geheimnisse nur mit Schlüssel aus dem Android Keystore:** Passwörter, OAuth-Tokens und geheime Abo-Links liegen nie im Klartext in Datenbank, Dateien, Einstellungen oder WorkManager-Daten. Sie stehen auch nicht in Logs, Exporten oder Backups. Vom Desktop wird keine andere Art der Ablage übernommen. Jede Etappe, die ein neues Geheimnis einführt, testet das.
- TLS ist Pflicht, Zertifikatsfehler lassen sich nicht wegklicken.
- Wartende Aktionen und Entwürfe werden nie still gelöscht.
- POP3 löscht auf dem Server nur, wenn die Quelle lokal gesichert ist. Der Warnhinweis ist sichtbar.
- **Alle vier Kontoarten:** Jede Funktion ab Etappe 3 wird für IMAP, Gmail, Outlook und POP3 getestet. Geht etwas bei einer Art nicht, sagt die App es.
- **Handy und Tablet:** Jeder Bildschirm wird bei 400, 700 und 1280 dp Breite getestet.
- Schlüsseldateien und Passwörter kommen nie ins Repo. **Das Repo ist öffentlich.**
- Alle Texte in den 7 Sprachen en, de, es, fr, pt, ru, zh. Ausnahme: Der Testbildschirm der Etappen 1 und 2 ist nur deutsch.
- Test zuerst, dann Code. Ein Commit je Aufgabe. Push erst am Ende der Etappe.
- **Etappen 2 bis 8:** Vor dem Bauen schreibt ein Plan-Worker `docs/android/etappe-N.md` mit Einzelschritten. Ziel, Schnittstellen, Tests und Abnahme von hier gelten dabei fest. So fließen die Messwerte aus Etappe 2 ein. Ausnahme: Die Baupläne für Etappe 5 bis 7 stehen in dieser Datei, Abschnitte 7 bis 9.

### 4.4 Worauf Prüfer besonders achten

1. Der Nutzer nimmt die Akku-Freigabe später zurück → App wechselt sichtbar auf 15 Minuten (Etappe 1, Aufgaben 2 und 6).
2. Die Uhr wird verstellt → kein Abruf-Sturm und keine tote Kette (Etappe 1, Aufgaben 2 und 3).
3. Die Verbindung bricht nach dem Senden, vor der Antwort → keine zweite Mail (Etappe 7).
4. Passwort geändert oder Zugriff entzogen → eine klare Meldung, keine endlosen Anmeldeversuche (Etappe 1, Aufgaben 4 und 5; Etappe 5).
5. Der Server vergibt neue `UIDVALIDITY` oder alle UIDL ändern sich → Ordner neu laden, wartende Aktionen behalten, keine Flut alter Meldungen (Etappen 3 und 4).

### 4.5 Tablet

- **Breite entscheidet, nicht das Gerät.** Das gilt auch für geteilten Bildschirm und Samsung DeX.

| Breite des Fensters | Ansicht |
|---|---|
| unter 600 dp | eine Spalte, Navigation unten |
| 600 bis 839 dp | eine Spalte, Navigation als schmale Leiste links |
| 840 bis 1199 dp | Liste und Mail nebeneinander, Leiste links |
| ab 1200 dp | Ordner, Liste und Mail nebeneinander |

- Mit `targetSdk 36` ignoriert Android 16 ab 600 dp gesperrte Ausrichtungen [Q21]. Jeder Bildschirm muss also in Hoch- und Querformat gehen.
- Drehen oder Größe ändern behält gewählte Mail, Scrollstelle und angefangenen Text.
- Beim Schreiben ist der Text höchstens 840 dp breit.
- Tastatur: Pfeile wechseln die Mail, Entf löscht, Strg+N schreibt neu, Strg+Eingabe sendet, Strg+F sucht.
- Handy und Tablet melden beide. Wird eine Mail auf einem Gerät gelesen, verschwindet die Meldung auf dem anderen beim nächsten Abgleich. Bei POP3 geht das nicht.

### 4.6 Verteilung als APK

> Die Umsetzung der Release-Version samt Update-Funktion steht in `docs/android/release.md`; die Schritte für den Besitzer in `docs/android/anleitung-release.md`.

**Ablauf:**
- Tag `android-vX.Y.Z` startet `.github/workflows/android-release.yml`. Der Desktop-Ablauf reagiert nur auf `v*` (`.github/workflows/release.yml:16-18`) und bleibt unberührt.
- **Ein Android-Release darf nie „Latest“ sein.** Der Desktop-Updater liest `releases/latest/download/latest.json` (`src-tauri/tauri.conf.json:63-66`). Wäre ein Android-Release „Latest“, fände kein Desktop mehr Updates. Darum immer `gh release create … --latest=false`, und der Ablauf prüft danach, dass „Latest“ noch ein `v*`-Tag ist.
- Ein fester Release mit dem Tag `android-stable` enthält nur `android-latest.json` mit `versionCode`, `versionName`, `url`, `sha256` und `notes`.

**Updates in der App:**
- Die App liest `android-latest.json` einmal am Tag und beim Tippen auf „Nach Updates suchen“. Sie schickt dabei nichts über den Nutzer mit. Die Prüfung lässt sich abschalten.
- Sie lädt die APK erst nach einem Tipp auf „Aktualisieren“ und prüft dann `sha256`, App-ID und höheren `versionCode`. Android prüft zusätzlich, dass die Signatur gleich ist.
- Installiert wird mit `PackageInstaller`. Beim ersten Mal fragt Android, ob Prudii Apps installieren darf. Spätere Updates können ohne Nachfrage laufen, müssen es aber nicht [Q22]. Die App muss beide Fälle können.
- Nie installieren, während eine Mail gesendet wird. Nach dem Update baut die App den Abruf neu auf.

**Hürden, die der Nutzer sieht:**
- **Samsung Auto Blocker** blockiert Apps von außerhalb der Stores und Befehle über USB. Auf vielen Geräten ist er ab Werk an [Q23]. Zum Installieren und für **jedes Update** muss er aus sein: Einstellungen → Sicherheit und Datenschutz → Auto Blocker. Die Anleitung nennt auch den Nachteil: Danach fehlt dieser Schutz für alle Apps. Bricht ein Update ab, zeigt die App diesen Hinweis.
- **Entwickler-Prüfung von Google:** Ohne Anmeldung von App-ID und Schlüssel lässt sich die APK ab der weltweiten Einführung 2027 nur noch über ADB oder einen umständlichen Weg mit einem Tag Wartezeit installieren. Das gilt auch für Updates [Q15].

**Schlüssel:** Der Veröffentlichungs-Schlüssel gehört dem Besitzer. Geht er verloren, sind keine Updates mehr möglich, und die Nutzer müssen neu installieren. Der Ablauf bekommt ihn als GitHub-Secret; dazu kommen zwei Sicherungen außerhalb von GitHub.

---

### Übersicht der Etappen

| Etappe | Ergebnis | Vorher vom Besitzer nötig |
|---|---|---|
| 1 | Testapp: Abruf für IMAP und POP3, Samsung-Hilfe | Zustimmung zu den Android-SDK-Lizenzen (5, Teil A) |
| 2 | Testapp mit allen vier Kontoarten, Messung auf Handy und Tablet | Google und Microsoft (5, Teil B), Testgeräte |
| 3 | Datenbank, Abgleich IMAP und Gmail | Entscheidung nach der Messung |
| 4 | Abgleich Outlook und POP3 | – |
| 5 | Konten einrichten, alle vier Arten | – |
| 6 | Lesen und Benachrichtigungen, Handy und Tablet | – |
| 7 | Schreiben und Postausgang | – |
| 8 | Übernahme vom PC, APK, Updates | Schlüssel und Google-Entwicklerkonto (5, Teil C) |

---

### Etappe 1: Abruf-Kern für IMAP und POP3

**Ergebnis:** Eine schlichte Testapp als APK. Sie holt IMAP- und POP3-Konten in allen Abruf-Arten, führt durch die Samsung-Einstellungen und schreibt ein Messprotokoll. Gmail lässt sich schon mit einem App-Passwort testen.

**Nicht in dieser Etappe:** Google- und Microsoft-Anmeldung, Mails speichern oder anzeigen, Senden. Die Testapp zählt nur neue Mails.

**Vorher lesen:** 3.4, 3.5 (nur „Für jede IDLE-Verbindung“, „IMAP“ und „POP3“), 3.6, 4.2 und 4.3. Der Desktop-Code muss nicht gelesen werden.

**Grundpaket:** `com.prudii.mail`. Kurzformen für Pfade:
- `SYNC` = `android/core/sync/src/main/kotlin/com/prudii/mail/sync`
- `MAIL` = `android/core/mail/src/main/kotlin/com/prudii/mail/mail`
- `DATA` = `android/core/data/src/main/kotlin/com/prudii/mail/data`
- `APP` = `android/app/src/main/kotlin/com/prudii/mail`

Tests liegen im selben Paket unter `src/test`.

#### Aufgabe 1: Werkzeuge und Projekt anlegen

**Dateien:** neu `android/settings.gradle.kts`, `android/build.gradle.kts`, `android/gradle.properties`, `android/gradle/libs.versions.toml`, Gradle-Wrapper, `android/.gitignore`, `android/app/build.gradle.kts`, `android/app/src/main/AndroidManifest.xml`, `android/core/{sync,mail,data}/build.gradle.kts`, `.github/workflows/android.yml` (nur bei Änderungen in `android/**`), `docs/android/fingerabdruecke.md`.

Auf PC 1 fehlen Java, Android-SDK und `adb` (geprüft am 22.12.2026).

- [x] Java: `winget install --id EclipseAdoptium.Temurin.21.JDK`. Prüfen: `java -version` nennt 21.
- [x] Android „Command line tools“ für Windows von https://developer.android.com/studio nach `%LOCALAPPDATA%\Android\Sdk\cmdline-tools\latest` entpacken und `ANDROID_HOME` setzen. **Den Lizenzen stimmt der Besitzer zu.** Liegt die Zustimmung nicht vor, über den Koordinator fragen.
- [x] `sdkmanager "platform-tools" "platforms;android-37.0" "build-tools;37.0.0"`. Prüfen: `adb version`.
- [x] Projekt mit den Versionen aus 4.1 anlegen, `allowBackup="false"`, Berechtigungen `INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`, `WAKE_LOCK`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.
- [x] Fester Test-Schlüssel außerhalb des Repos: `keytool -genkeypair -keystore %USERPROFILE%\.prudii\android-test.jks -alias prudii-test -keyalg RSA -keysize 4096 -validity 10000`. Pfad und Passwort stehen in `%USERPROFILE%\.gradle\gradle.properties` als `prudii.testKeystore` und `prudii.testKeystorePassword`. Fehlen sie, zum Beispiel in der CI, nimmt der Debug-Build den üblichen Debug-Schlüssel. Ein bereits vorhandener Test-Schlüssel wird nie überschrieben.
- [x] `./gradlew :app:signingReport` ausführen. SHA-1, SHA-256 und den Microsoft-Hash des Test-Schlüssels in `docs/android/fingerabdruecke.md` eintragen. Fingerabdrücke sind nicht geheim. Den Microsoft-Hash liefert in Git Bash: `keytool -exportcert -alias prudii-test -keystore ~/.prudii/android-test.jks | openssl sha1 -binary | openssl base64`.
- [x] Test `ManifestTest.backupIsDisabled`: `assertEquals(0, applicationInfo.flags and FLAG_ALLOW_BACKUP)`.
- [x] `./gradlew testDebugUnitTest lintDebug assembleDebug` in `android/` → `BUILD SUCCESSFUL`.
- [x] `git status` zeigt keine `.jks`-Datei und keine `local.properties`. Commit `feat(android): project skeleton`.

#### Aufgabe 2: Planer als reine Funktion

**Dateien:** neu `DATA/AccountSchedule.kt` (die drei Aufzählungen `AccountKind`, `SyncMode`, `IdleSupport` und `AccountSchedule`), `SYNC/SyncPlanner.kt` (der Rest); Test `SyncPlannerTest.kt`.

**Liefert** (Outlook ist schon enthalten, damit Etappe 2 den Planer nicht umbauen muss):

```kotlin
enum class AccountKind { IMAP, GMAIL, OUTLOOK, POP3 }
enum class SyncMode { INSTANT, EVERY_5, EVERY_15, EVERY_30, EVERY_60, MANUAL }
enum class IdleSupport { UNKNOWN, YES, NO }        // UNKNOWN wird wie YES versucht
enum class SlowReason { NEEDS_BATTERY_ACCESS, NO_IDLE, POP3_HAS_NO_INSTANT }
data class AccountSchedule(
    val id: String, val kind: AccountKind, val mode: SyncMode,
    val idle: IdleSupport, val lastRunAt: Long?,
)
data class DeviceState(val now: Long, val unrestricted: Boolean, val keepAlive: Boolean)
data class SyncPlan(
    val idleAccounts: Set<String>,
    val runService: Boolean,
    val nextAlarmAt: Long?,              // Epoch-Millis; auch bei laufendem Dienst gesetzt
    val workerMinutes: Int?,             // 15, 30, 60 oder null
    val slower: Map<String, SlowReason>, // Konten, die langsamer laufen als gewählt
)
fun planSync(accounts: List<AccountSchedule>, device: DeviceState): SyncPlan
fun dueAccounts(accounts: List<AccountSchedule>, device: DeviceState): Set<String>
```

**Regeln:**
- `INSTANT` mit `YES` oder `UNKNOWN` → `idleAccounts`, außer bei POP3. Der WorkManager holt diese Konten zusätzlich alle 15 Minuten ab.
- `INSTANT` mit `NO` → Outlook alle 2 Minuten, IMAP und Gmail alle 5, Grund `NO_IDLE`. POP3 mit `INSTANT` → alle 5, Grund `POP3_HAS_NO_INSTANT`.
- Alles unter 15 Minuten ohne Akku-Freigabe → 15 Minuten, Grund `NEEDS_BATTERY_ACCESS`. Dieser Grund geht den anderen vor.
- `nextAlarmAt` ist der früheste Termin aller Konten unter 15 Minuten. Nie gelaufen oder überfällig → `now + 1_000`. `lastRunAt` in der Zukunft → `now + Abstand`.
- `runService`, wenn es ein IDLE-Konto gibt, ein Konto alle 2 Minuten läuft oder `keepAlive` an ist und `nextAlarmAt` nicht `null` ist.
- `workerMinutes`: 15, sobald ein IDLE-Konto oder ein Wecker existiert; sonst der kleinste Abstand; `null`, wenn alles von Hand läuft.
- `dueAccounts`: fällig ist ein Konto, das nie lief, dessen `lastRunAt` in der Zukunft liegt oder dessen Abstand bis auf 30 Sekunden um ist. `MANUAL` ist nie fällig.

- [x] Tests schreiben (`now = 1_000_000_000L`, `M = 60_000L`, Konto `"a"`, IMAP, mit Freigabe, wenn nicht anders genannt):
  - `fiveMinutes`: letzter Lauf vor 2 min → `nextAlarmAt == now + 3*M`, `runService == false`, `workerMinutes == 15`, `slower` leer.
  - `fiveMinutesRestricted`: ohne Freigabe → `nextAlarmAt == null`, `workerMinutes == 15`, `slower == mapOf("a" to NEEDS_BATTERY_ACCESS)`.
  - `fiveMinutesKeepAlive`: letzter Lauf vor 2 min → `runService == true`, `nextAlarmAt == now + 3*M`.
  - `instant`: `idleAccounts == setOf("a")`, `runService == true`, `nextAlarmAt == null`, `workerMinutes == 15`; ebenso für `GMAIL` und `OUTLOOK`.
  - `instantWithoutIdle`: `idle = NO`, eben gelaufen → `nextAlarmAt == now + 5*M`, Grund `NO_IDLE`, `runService == false`.
  - `outlookWithoutIdle`: `idle = NO`, eben gelaufen → `nextAlarmAt == now + 2*M`, `runService == true`, Grund `NO_IDLE`.
  - `outlookWithoutIdleRestricted`: → kein Wecker, kein Dienst, `workerMinutes == 15`, Grund `NEEDS_BATTERY_ACCESS`.
  - `pop3Instant`: `idleAccounts` leer, eben gelaufen → `nextAlarmAt == now + 5*M`, Grund `POP3_HAS_NO_INSTANT`.
  - `instantPlusPop3`: IMAP sofort und POP3 alle 5, eben gelaufen → `runService == true` **und** `nextAlarmAt == now + 5*M`.
  - `overdue`: letzter Lauf vor 20 min bei 5 min → `nextAlarmAt == now + 1_000`.
  - `clockMovedBack`: `lastRunAt = now + 60*M` → `nextAlarmAt == now + 5*M` und `dueAccounts == setOf("a")`.
  - `onlyThirty`: `workerMinutes == 30`, kein Wecker, kein Dienst.
  - `manualOnly`: alles leer, `false` oder `null`; `dueAccounts` leer.
- [x] Test starten → schlägt fehl, `planSync` fehlt. Umsetzen. `./gradlew :core:sync:testDebugUnitTest` → grün.
- [x] Commit `feat(android): sync planner`.

#### Aufgabe 3: Wecker, kurzer Dienst und Wächter

**Dateien:** neu `DATA/{AccountStore,MailSyncer}.kt` (dort auch `SyncResult`) und in `SYNC`: `SyncScheduler.kt`, `SyncRunner.kt`, `SyncAlarmReceiver.kt`, `RescheduleReceiver.kt`, `SyncBurstService.kt`, `WatchdogWorker.kt`, `SyncLog.kt`; Tests mit Robolectric.

**Nutzt:** `planSync`, `dueAccounts`. **Liefert:**

```kotlin
interface AccountStore {
    suspend fun schedules(): List<AccountSchedule>
    suspend fun markRun(id: String, at: Long)
    suspend fun setIdle(id: String, idle: IdleSupport)
}
sealed interface SyncResult {
    data class Ok(val newMails: Int) : SyncResult
    data class RetryLater(val notBeforeMillis: Long) : SyncResult
    data object NeedsLogin : SyncResult
    data object Failed : SyncResult
}
interface MailSyncer { suspend fun sync(accountId: String): SyncResult }
class SyncRunner { suspend fun runDue(trigger: String): Map<String, SyncResult> }  // nie zwei Läufe zugleich
class SyncScheduler { fun apply(plan: SyncPlan); suspend fun reschedule() }
data class SyncLogEntry(val kind: AccountKind, val plannedAt: Long?, val startedAt: Long, val endedAt: Long,
    val trigger: String, val doze: Boolean, val bucket: Int, val network: String, val result: String)
```

- [x] Tests:
  - `receiverArmsNextAlarmBeforeSync`: `MailSyncer` wirft einen Fehler → in `ShadowAlarmManager` steht trotzdem genau ein neuer Wecker.
  - `rescheduleOnBoot`, `rescheduleOnPackageReplaced`, `rescheduleOnTimeSet` → genau ein Wecker.
  - `burstStopsAfter90Seconds`: hängender `MailSyncer` → Dienst beendet, Protokoll `timeout`.
  - `watchdogRepairsMissingAlarm`: kein Wecker gestellt, 5 min gewählt → danach genau einer.
  - `parallelTriggersRunOnce`: zwei Auslöser zugleich → `sync("a")` läuft einmal.
  - `oneBrokenAccountDoesNotStopOthers`: `"a"` wirft einen Fehler → `"b"` wird trotzdem geholt.
  - `needsLoginPausesAccount`: Ergebnis `NeedsLogin` → weitere Auslöser rufen `sync` für dieses Konto nicht mehr auf, bis neue Zugangsdaten gespeichert sind.
  - `retryLaterIsRespected`: `RetryLater(now + 10*M)` → vorher kein weiterer Aufruf.
- [x] Umsetzen mit `setExactAndAllowWhileIdle(RTC_WAKEUP, …)`, Diensttyp `shortService` ab API 34, `onTimeout` ruft `stopSelf()`. `SyncLog` schreibt keine Kontonamen und keine Inhalte.
- [x] Tests grün. Commit `feat(android): reliable alarm chain`.

#### Aufgabe 4: IMAP und „Sofort“

**Dateien:** neu `MAIL/imap/{ImapClient,IdleConnection,ImapProbe}.kt`, `SYNC/InstantSyncService.kt`; Tests mit GreenMail.

**Liefert:**

```kotlin
data class ImapConfig(val host: String, val port: Int, val user: String, val auth: ImapAuth)
sealed interface ImapAuth {
    data class Password(val value: String) : ImapAuth
    data class OAuth(val token: suspend () -> String) : ImapAuth   // vor jedem Verbinden neu gefragt
}
data class FolderState(val uidValidity: Long, val uidNext: Long, val messages: Int)
interface ImapClient {
    suspend fun inboxState(config: ImapConfig): FolderState
    fun idle(config: ImapConfig, refreshMillis: () -> Long): Flow<IdleEvent>
}
sealed interface IdleEvent {
    data object Ready : IdleEvent
    data object Changed : IdleEvent
    data object NotSupported : IdleEvent
    data object NeedsLogin : IdleEvent
    data class Lost(val afterMillis: Long) : IdleEvent
}
class ImapProbe : MailSyncer            // zählt neue Mails über uidNext
fun nextRefresh(currentMinutes: Int, earlyDrops: Int): Int
fun backoffSeconds(attempt: Int): Int
```

- [x] Tests:
  - `newMailEmitsChanged`: Mail an GreenMail → `Changed` in 5 s.
  - `serverCloseEmitsLost`.
  - `noIdleCapability` → `NotSupported`, danach `AccountStore.setIdle(id, NO)`.
  - `wrongPasswordTriesOnce` → `NeedsLogin`, genau eine Anmeldung am Server.
  - `oauthTokenIsFetchedPerConnect`: zweimal verbinden → `token` zweimal aufgerufen.
  - `newUidValidityCountsNothing`: neue `uidValidity` → `Ok(0)`, neuer Stand gespeichert.
  - `nextRefresh(25, 1) == 25`, `nextRefresh(25, 2) == 12`, `nextRefresh(6, 2) == 5`.
  - `backoffSeconds(1..5) == 30, 60, 120, 300, 300`.
- [x] Umsetzen. Zeitlimits: Verbinden 20 s, Lesen 30 s, beim IDLE Lesen = Erneuerung + 60 s. Dienst mit `specialUse` samt Begründung im Manifest, Benachrichtigung „Prudii wartet auf neue Mails“ mit niedriger Wichtigkeit.
- [x] Tests grün. Commit `feat(android): imap instant sync`.

#### Aufgabe 5: POP3-Abruf

**Dateien:** neu `MAIL/pop3/{Pop3Client,Pop3Probe}.kt`; Tests mit GreenMail und einem kleinen Testserver für Fehlerantworten.

**Liefert:**

```kotlin
enum class Pop3Security { TLS, STARTTLS }
data class Pop3Config(val host: String, val port: Int, val security: Pop3Security, val user: String, val password: String)
sealed interface Pop3Listing {
    data class Uidls(val values: List<String>, val loginDelaySeconds: Int?) : Pop3Listing
    data object InUse : Pop3Listing            // Antwort [IN-USE]
    data object TooSoon : Pop3Listing          // Antwort [LOGIN-DELAY]
    data object NeedsLogin : Pop3Listing
}
interface Pop3Client { suspend fun list(config: Pop3Config): Pop3Listing }
fun newUidls(known: Set<String>?, server: List<String>): Set<String>   // known == null: erster Abruf
fun pop3BackoffMinutes(intervalMinutes: Int, failures: Int): Int
class Pop3Probe : MailSyncer
```

- [x] Tests:
  - `firstRunReportsNothing`: `newUidls(null, listOf("1","2"))` ist leer.
  - `findsOnlyNew`: `newUidls(setOf("1"), listOf("1","2","2")) == setOf("2")`.
  - `allUidlsChanged`: 50 bekannte, 50 ganz andere → Protokoll `uidl-reset`, `Ok(0)`, neue Liste gespeichert.
  - `neverDeletes`: Testserver schreibt die Befehle mit → kein `DELE`, am Ende `QUIT`.
  - `inUseWaits`: `-ERR [IN-USE]` → `RetryLater`, kein `NeedsLogin`.
  - `loginDelayWaits`: `CAPA` meldet `LOGIN-DELAY 900` → nächster Abruf frühestens nach 15 min.
  - `starttlsIsRequired`: Server ohne `STLS` → Fehler, Passwort wurde nicht gesendet.
  - `pop3BackoffMinutes(5, 1) == 10`, `(5, 2) == 20`, `(5, 4) == 60`.
- [x] Umsetzen. `[IN-USE]` und `[LOGIN-DELAY]` stehen in RFC 2449 [Q19]. Ein `-ERR` bei der Anmeldung ohne Code gilt als `NeedsLogin`.
- [x] Tests grün. Commit `feat(android): pop3 polling`.

#### Aufgabe 6: Testbildschirm und Samsung-Hilfe

**Dateien:** neu `APP/proto/{ProtoScreen,ProtoAccountStore}.kt`, `SYNC/SamsungBattery.kt`, `DATA/CredentialStore.kt`; Tests `ProtoScreenTest.kt`, `SamsungBatteryTest.kt`, `CredentialStoreTest.kt`.

**Liefert:**

```kotlin
object SamsungBattery {
    fun isSamsung(manufacturer: String = Build.MANUFACTURER): Boolean
    fun neverSleepingIntent(): Intent
    fun fallbackIntent(packageName: String): Intent      // ACTION_APPLICATION_DETAILS_SETTINGS
}
fun wasPaused(lastRunAt: Long, now: Long, intervalMinutes: Int): Boolean  // Lücke über 3 Abstände und über 60 min
class CredentialStore { fun save(accountId: String, secret: String); fun load(accountId: String): String?; fun delete(accountId: String) }
```

- [x] Tests:
  - 5 min ohne Freigabe → „Zurzeit alle 15 Minuten. Für 5 Minuten Akku freigeben.“ und ein Knopf mit `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` für das eigene Paket. Bei Rückkehr in die App wird neu geplant.
  - Freigabe zurückgenommen → derselbe Text erscheint wieder.
  - `neverSleepingIntent()` hat Aktion, Paket und `activity_type = 2` wie in 3.6. Ist sie nicht startbar, öffnet sich `fallbackIntent`.
  - Hersteller „Google“ → kein Samsung-Schritt.
  - POP3 → „Sofort“ ist nicht wählbar, der Satz aus 3.5 steht dort.
  - `wasPaused`: 5 min gewählt, Lücke 61 min → `true`; Lücke 59 min → `false`; 60 min gewählt, Lücke 150 min → `false`.
  - Die Datei des `CredentialStore` enthält das Passwort nicht als Text. Den echten Android Keystore prüft ein Test auf dem Gerät.
- [x] Umsetzen: mehrere Konten (IMAP oder POP3), Abruf-Art je Konto, Schalter „Dauerhaft aktiv halten“, Knopf „Jetzt abrufen“, Benachrichtigungs-Erlaubnis, Protokoll als CSV teilen. Der Bildschirm lässt sich drehen und bei 1280 dp Breite bedienen.
- [x] Tests grün. Commit `feat(android): sync test screen`.

#### Aufgabe 7: Abnahme und Übergabe

- [x] `./gradlew testDebugUnitTest lintDebug assembleDebug` → `BUILD SUCCESSFUL`. APK: `android/app/build/outputs/apk/debug/app-debug.apk`.
- [x] `docs/android/testapp.md` für den Besitzer schreiben: APK installieren (Auto Blocker aus, siehe 4.6), Konto anlegen, zwei Akku-Schritte, Protokoll teilen.
- [ ] Ist ein Testgerät angeschlossen: installieren, je ein IMAP- und POP3-Konto 1 Stunde laufen lassen, dazu der Doze-Schnelltest aus Etappe 2. Ist keins da, das im „Stand“ als offen vermerken.
- [x] „Stand“ in dieser Datei ergänzen und committen.

**Abnahme:** Alle Tests grün, APK gebaut, Fingerabdrücke für den Besitzer eingetragen. **Kein Schritt braucht Zugang zu Google oder Microsoft.**

---

### Etappe 2: Gmail, Outlook und Messung

**Ziel:** Alle vier Kontoarten laufen in der Testapp, und Messwerte auf beiden Samsung-Geräten zeigen, was die App versprechen darf.

**Voraussetzung vom Besitzer:** Abschnitt 5, Teil B, mit den Fingerabdrücken des Test-Schlüssels. Der Code lässt sich vorher bauen, die Messung nicht.

**Dateien:** `MAIL/auth/{TokenProvider,GoogleAuth,MicrosoftAuth}.kt`, `MAIL/graph/{GraphClient,OutlookProbe,OutlookBell}.kt`, `docs/android/messung.md`.

**Schnittstellen:**

```kotlin
sealed interface TokenResult { data class Ok(val token: String) : TokenResult; data object NeedsLogin : TokenResult; data object Offline : TokenResult }
enum class TokenUse { GMAIL_IMAP, GRAPH, OUTLOOK_IMAP }
interface TokenProvider { suspend fun token(accountId: String, use: TokenUse): TokenResult }
interface GraphClient { suspend fun inboxDelta(token: String, deltaLink: String?): DeltaPage }
data class DeltaPage(val changedIds: List<String>, val removedIds: List<String>, val nextLink: String?, val deltaLink: String?)
class OutlookProbe : MailSyncer
```

**Vorgaben:** Die Client-ID für Microsoft steht in `st/oauth.rs` und ist nicht geheim. Google erkennt die App an App-ID und Fingerabdruck. Die Anmeldung fragt zuerst nur die Graph-Rechte ab (`Mail.ReadWrite`, `Mail.Send`) und das IMAP-Recht gleich mit über `withOtherScopesToAuthorize`. Klappt das bei privaten Konten nicht, fragt die App das IMAP-Recht erst, wenn „Sofort“ gewählt wird.

**Tests:**
- Tokens der Play-Dienste und von MSAL: Legt die App selbst eines ab, dann nur über den `CredentialStore`. Prüfen, wo die Bibliotheken ihre Tokens ablegen, und das Ergebnis im Etappenplan festhalten. Kein Token in Log, Export oder Backup.
- Nach einer Ablehnung wird das Token einmal frisch geholt, erst dann gilt `NeedsLogin`.
- Token abgelaufen → einmal still erneuert, dann derselbe Befehl. Offline → kein `NeedsLogin`.
- Klingel meldet sich → genau eine Delta-Abfrage, keine Mail über IMAP geladen.
- Klingel scheitert 3-mal hintereinander → `setIdle(id, NO)`, ab da alle 2 Minuten; am nächsten Tag ein neuer Versuch.
- IMAP-Recht abgelehnt → Konto läuft weiter, alle 2 Minuten.
- Graph 410 → neuer Delta-Link, `Ok(0)`. Graph 429 → `RetryLater` laut `Retry-After`.
- Zwei Google- und zwei Microsoft-Konten → jedes bekommt sein eigenes Token.

**Messung auf Samsung-Handy und Samsung-Tablet:**
- [ ] Vorher notieren: Modell, Android- und One-UI-Version, Auto Blocker, Stufe der App im Akku-Menü. Für `adb` muss der Auto Blocker aus sein, denn er sperrt Befehle über USB.
- [ ] Doze-Schnelltest: `adb shell dumpsys battery unplug`, `adb shell dumpsys deviceidle force-idle`, 30 min warten, dann `adb shell dumpsys deviceidle unforce` und `adb shell dumpsys battery reset`.
- [ ] Nächte ohne Kabel, je 8 Stunden, beide Geräte zugleich. Alle 20 min geht an jedes Konto eine Testmail:

| Nacht | Einstellung | Konten |
|---|---|---|
| 1 | alles aus, Vergleich für den Akku | keine |
| 2 | 15 min, ohne Akku-Freigabe | alle vier |
| 3 | 5 min, mit Freigabe | alle vier |
| 4 | Sofort mit IDLE, mit Freigabe | IMAP, Gmail, Outlook-Klingel |
| 5 | Sofort mit IDLE, **ohne** Freigabe | wie Nacht 4 |
| 6 | Outlook alle 2 min, mit Freigabe | nur Outlook |

- [ ] Vorher `adb shell dumpsys batterystats --reset`, danach `adb shell dumpsys batterystats com.prudii.mail.debug` sichern.
- [ ] Samsung-Dauertest: Die App 4 Tage nicht öffnen, einmal mit und einmal ohne Eintrag bei „Nie in den Standby“, jeweils mit Akku-Freigabe. Danach die Stufe im Akku-Menü und die Lücken im Protokoll prüfen. Zusätzlich die App von Hand auf „Tiefschlaf“ setzen und prüfen, ob `wasPaused` anspringt.
- [ ] 24 Stunden „Sofort“ mit Gmail und Outlook: Hält die Anmeldung? Wie oft bricht die Verbindung ab?
- [ ] Je Gerät: Neustart, Wechsel WLAN/Mobilfunk (Tablet: WLAN aus und an), App aus der Übersicht wischen, `adb shell am set-standby-bucket com.prudii.mail.debug rare`.
- [ ] In `docs/android/messung.md` eintragen: Abstand und Verzögerung je Kontoart (Median, 95 %, Maximum), Akku in mAh und Prozent, Abbrüche.

**Abnahme (Zielwerte, Vorschlag), mit Akku-Freigabe und Samsung-Eintrag:**
- 5 min: 95 % der Abstände höchstens 7 min, keiner über 15 min, für alle vier Kontoarten.
- Sofort mit IDLE: 95 % der Mails in 60 s. Outlook alle 2 min: 95 % in 3 min.
- Akku: höchstens 3 Prozentpunkte mehr je Nacht als „aus“, beim 2-Minuten-Weg höchstens 5.
- Wird ein Ziel verfehlt, geht das mit Zahlen zurück an den Besitzer, bevor Etappe 3 beginnt.

---

### Etappe 3: Daten, Abgleich für IMAP und Gmail

**Ziel:** Mails liegen sicher und vollständig lokal; Aktionen gehen auch offline.

**Dateien:** `android/core/data/.../db/` (`AppDatabase`, `AccountEntity`, `FolderEntity`, `MailEntity`, `MailFts`, `PendingOpEntity`), `MAIL/imap/ImapSyncer.kt`, `android/core/sync/.../PendingOpRunner.kt`.

**Schnittstellen:** `ImapSyncer : MailSyncer`; `PendingOpRunner.run(accountId): PendingResult`; `PendingOp.state: WAITING | FAILED`; `RemoteActions` mit `markRead`, `star`, `move`, `delete`, je Kontoart eine Umsetzung. Das Datenmodell trägt von Anfang an alle vier Arten: `remoteId` ist UID, Graph-ID oder UIDL.

**Tests:**
- Die Datenbankdatei enthält nach dem Anlegen eines Kontos kein Passwort und kein Token.
- Neue `UIDVALIDITY` → Ordner neu geladen, wartende Aktionen noch da (Zuordnung über Message-ID), 0 Meldungen für alte Mails.
- Aktion scheitert 10-mal → Zustand `FAILED`, Zeile bleibt, App zeigt sie mit „Nochmal“ und „Verwerfen“.
- Offline gelesen, danach Abgleich → bleibt gelesen.
- 100.000 Mails auf dem Server → erster Abruf lädt nur 90 Tage.
- Gmail: Mail mit zwei Labels → in „Alle Nachrichten“ keine zweite Meldung.
- Abbruch mitten im Abruf → nächster Lauf ohne Lücke und ohne Doppel.

**Abnahme:** Tests gegen GreenMail grün; Probelauf mit je einem Konto bei Gmail, GMX, WEB.DE und einem eigenen Server.

### Etappe 4: Abgleich für Outlook und POP3

**Ziel:** Die beiden anderen Kontoarten können dasselbe, soweit ihr Protokoll es erlaubt.

**Dateien:** `MAIL/graph/{GraphSyncer,GraphActions}.kt`, `MAIL/pop3/{Pop3Syncer,Pop3Store}.kt`. Vorbild am Desktop: `st/outlook/sync.rs:331`, `st/pop3/sync.rs:45-147`, `st/pop3/store.rs:70`.

**Schnittstellen:** `GraphSyncer : MailSyncer`, `Pop3Syncer : MailSyncer`, beide mit `RemoteActions`. Bei POP3 wirken alle Aktionen nur auf dem Gerät, außer dem Löschen auf dem Server.

**Tests:**
- Graph 410 → Ordner neu, wartende Aktionen bleiben, 0 Meldungen für alte Mails. Graph 429 → wartet laut `Retry-After`.
- Outlook: Mail wandert am PC in einen Ordner → auf dem Gerät genau einmal da.
- POP3: Quelle nicht gespeichert → kein `DELE`. Speichern scheitert bei vollem Speicher → kein `DELE`.
- POP3: Löschen auf dem Server ist aus; beim Einschalten erscheint ein sichtbarer Warnkasten, der auch die anderen Geräte nennt.
- POP3: Mail auf dem Server gelöscht → bleibt lokal erhalten.
- POP3: 5.000 Mails auf dem Server → erster Abruf lädt die neuesten 200, der Rest kommt auf Wunsch.
- POP3: alle UIDL neu vergeben → Zuordnung über Message-ID, keine doppelten Mails.

**Abnahme:** Outlook.com, ein Microsoft-365-Konto (falls vorhanden) und ein POP3-Konto laufen je 24 h auf Handy **und** Tablet zugleich, ohne Verlust und ohne Doppel.

### Etappe 5: Konten einrichten

**Bauplan mit Einzelschritten: Abschnitt 7.**

**Ziel:** Ein Konto jeder Art ist in wenigen Schritten eingerichtet, samt Akku-Freigabe und Samsung-Eintrag.

**Dateien:** `android/feature/accounts/`, `android/core/data/.../ProviderPresets.kt` (Werte aus `src/lib/providers.ts:21-135`).

**Tests:**
- Passwörter liegen nur im `CredentialStore`, auch die für SMTP. Antwortet der Keystore kurz nicht, geht kein gespeichertes Passwort verloren (auch auf einem Gerät mit API 29 oder 30 prüfen).
- Falsches Passwort → genau ein Versuch, Konto auf „Anmeldung nötig“, Abruf pausiert, eine Benachrichtigung.
- Vorlagen stimmen mit der Desktop-Liste überein; Proton Bridge fehlt absichtlich. GMX und WEB.DE bieten IMAP und POP3, IMAP ist vorgewählt.
- Die Abruf-Auswahl zeigt je Kontoart nur, was geht, und die Folge in einem Satz.
- Outlook ohne IMAP-Recht → Hinweis mit Weg zum Einschalten, Konto läuft trotzdem.
- Firmenkonto, das eine Freigabe durch den Administrator braucht → verständlicher Text statt Fehlernummer.
- Gerät ohne Play-Dienste → Gmail über App-Passwort.

**Abnahme:** Alle vier Kontoarten auf Handy und Tablet eingerichtet; „Sofort“ läuft bei Gmail und Outlook 24 h ohne neue Anmeldung.

### Etappe 6: Lesen und Benachrichtigungen

**Bauplan mit Einzelschritten: Abschnitt 8.**

**Ziel:** Die App ist als Leser im Alltag nutzbar, auf Handy und Tablet.

**Dateien:** `android/feature/{inbox,reader,settings}/`, `android/app/.../MailNavigation.kt`, `android/core/rules/.../{HtmlSanitizer,ScamCheck,TrackerFilter}.kt`, `android/app/.../MailNotifier.kt`, gemeinsame Testfälle in `test-fixtures/`.

**Schnittstellen:** `HtmlSanitizer.clean(html, allowRemoteImages): String`; `ScamCheck.check(mail): ScamResult`; `MailNotifier.show(accountId, mails)` und `cancel(mailIds)`.

**Tests:**
- `<script>`, `onerror=`, `javascript:` und `<form>` sind nach dem Filter weg.
- Blockierte Bilder: Der Test-Webserver bekommt 0 Anfragen.
- Betrugsprüfung in Kotlin und Rust liefert für jede Datei in `test-fixtures/scam/` dasselbe.
- 3 neue Mails → eine Gruppe mit 3 Einträgen; dieselbe Mail nie zweimal.
- Knöpfe „Gelesen“, „Archiv“, „Löschen“ wirken auch offline und bei allen vier Kontoarten. POP3 hat kein Archiv auf dem Server, dort bleibt es lokal.
- Mail auf dem Tablet gelesen → Meldung auf dem Handy verschwindet beim nächsten Abgleich.
- Benachrichtigung auf dem Sperrbildschirm ohne Inhalt, wenn der Nutzer das so einstellt.
- Ansichten nach der Tabelle in 4.5 bei 400, 700, 1000 und 1280 dp. Drehen und geteilter Bildschirm behalten Mail und Scrollstelle.
- Zurück-Taste: bei einer Spalte von der Mail zur Liste, bei zwei Spalten aus der App.

**Abnahme:** 50.000 Mails scrollen flüssig auf beiden Geräten, TalkBack und Tastatur bedienen Liste und Leser, alle 7 Sprachen sind vollständig.

### Etappe 7: Schreiben und Postausgang

**Bauplan mit Einzelschritten: Abschnitt 9.**

**Ziel:** Mails gehen genau einmal hinaus, auch bei schlechtem Netz.

**Dateien:** `android/feature/compose/`, `android/core/data/.../OutboxEntity.kt`, `MAIL/send/{SmtpSender,GraphSender}.kt`, `android/core/sync/.../OutboxWorker.kt`.

**Schnittstellen:** `MailSender.send(mime, messageId): SendResult`, umgesetzt von `SmtpSender` (IMAP, Gmail, POP3) und `GraphSender` (Outlook); `OutboxState { QUEUED, SENDING, SENT, UNCERTAIN, FAILED }`. Die Message-ID entsteht beim Einreihen und bleibt fest.

**Tests:**
- Verbindung bricht nach `DATA` oder nach der Graph-Anfrage, vor der Antwort → `UNCERTAIN`. Liegt die Message-ID in „Gesendet“, wird daraus `SENT`. Sonst fragt die App, statt von selbst neu zu senden.
- POP3 hat kein „Gesendet“ auf dem Server → bei `UNCERTAIN` fragt die App immer.
- Outlook: Die Message-ID bleibt beim Senden über Graph erhalten. Falls nicht, sucht die App über ein eigenes Kopfzeilenfeld.
- Zwei Worker zugleich → eine Mail.
- App nach dem Schreiben beendet oder Tablet gedreht → Entwurf ist noch da.
- „Rückgängig“ in 5 s → nichts gesendet.
- Gmail und Outlook legen gesendete Mails selbst ab → keine zweite Kopie. IMAP → eine Kopie in „Gesendet“. POP3 → Kopie nur auf dem Gerät.

**Abnahme:** Je Kontoart 20 Mails im Flugmodus schreiben, Netz an → genau 20 kommen an.

### Etappe 8: Übernahme vom PC, APK und Updates

**Ziel:** Umstieg leicht machen und die App ausliefern.

**Voraussetzung vom Besitzer:** Abschnitt 5, Teil C.

**Dateien:** `android/core/data/.../BackupImporter.kt`, `android/feature/settings/ImportScreen.kt`, `android/feature/update/{UpdateChecker,ApkInstaller,UpdateScreen}.kt`, `.github/workflows/android-release.yml`, `docs/android/installieren.md`.

**Schnittstellen:** `BackupImporter.read(uri, passphrase?): ImportPreview` und `apply(preview, selection)`; `UpdateChecker.check(): UpdateInfo?`; `ApkInstaller.install(file, info): InstallResult` mit `Done | NeedsUserAction | Blocked | Invalid`.

**Tests:**
- Zugangsdaten aus `credentials.enc` gehen direkt in den `CredentialStore`. Entschlüsselte Zwischenstände landen nie in einer Datei.
- Backup vom Desktop mit und ohne `credentials.enc`; falsches Passwort → klare Meldung, nichts übernommen.
- Neuere Backup-Version → abgelehnt, nichts verändert.
- Google- und Microsoft-Konten → „Bitte neu anmelden“. Tokens vom PC werden nicht genutzt.
- POP3-Konto aus dem Backup → „Auf dem Server löschen“ ist auf Android aus, auch wenn es am PC an war.
- ZIP mit `../` im Pfad oder riesigem Inhalt → abgelehnt.
- Update: falsche `sha256`, fremde App-ID oder kleinerer `versionCode` → `Invalid`, Datei gelöscht.
- Update während `SENDING` → wartet. Installation abgebrochen → Hinweis auf den Auto Blocker.
- Release-Ablauf in einem Test-Repo: „Latest“ bleibt der Desktop-Release.

**Abnahme:** Neuinstallation und ein Update auf Handy und Tablet nach `docs/android/installieren.md`; Konten, Entwürfe und Abruf überstehen das Update; App-ID und Schlüssel sind bei Google angemeldet; der Schlüssel ist zweifach gesichert. Danach läuft der Desktop-Updater nachweislich weiter.

---

## 5. Was der Besitzer selbst anlegen muss

Diese Schritte kann kein Worker übernehmen. Passwörter und Schlüsseldateien nie in den Chat oder ins Repo legen. Fingerabdrücke, App-IDs und Client-IDs sind nicht geheim. Die Menüs können etwas anders heißen.

### Teil A: Vor Etappe 1

1. [x] Den Lizenzen des Android-SDK zustimmen: https://developer.android.com/studio/terms. Eine kurze Antwort „ja“ an den Koordinator genügt.

### Teil B: Vor der Messung in Etappe 2

Die Werte dafür stehen nach Etappe 1 in `docs/android/fingerabdruecke.md`.

**Google** (https://console.cloud.google.com, das Projekt mit der Nummer 759670840729, zu dem die Desktop-Anmeldung gehört):

1. [ ] „Google Auth Platform“ → „Clients“ → „Create client“ → Typ „Android“ [Q12].
2. [ ] Name „Prudii Android Test“, Paketname `com.prudii.mail.debug`, SHA-1 des Test-Schlüssels.
3. [ ] „Audience“ öffnen und den „Publishing status“ ablesen:
   - **„Testing“:** Die Anmeldung läuft nach 7 Tagen ab, und nur bis zu 100 eingetragene Testnutzer dürfen hinein [Q24]. Die Test-Adressen dort eintragen.
   - **„In production“:** nichts zu tun.
4. [ ] „Data Access“ öffnen: `https://mail.google.com/` muss in der Liste stehen.
5. [ ] „Verification Center“ öffnen und dem Koordinator schreiben, ob die Prüfung für dieses Recht fertig ist. Ohne sie sehen Nutzer eine Warnung. Eine teure Sicherheitsprüfung verlangt Google nur, wenn Daten über einen Server laufen [Q25]. Das tut Prudii nicht. Ob das neue Android-Programm eine neue Prüfung auslöst, sagt Google dort.

**Microsoft** (https://entra.microsoft.com, vorhandene App mit der ID `f36e7ea4-f87e-4e7c-bcc3-7a4764f73f16`):

1. [ ] „App registrations“ → „All applications“ → diese App öffnen.
2. [ ] „Overview“: Bei „Supported account types“ müssen Firmenkonten **und** private Microsoft-Konten stehen.
3. [ ] „Authentication“ → „Add a platform“ → „Android“ [Q26]. Paketname `com.prudii.mail.debug`, „Signature hash“ = Microsoft-Hash des Test-Schlüssels. Die Seite zeigt danach eine Adresse mit `msauth://`. Diese dem Koordinator schicken.
4. [ ] „API permissions“ → „Add a permission“ → „Microsoft Graph“ → „Delegated permissions“: `IMAP.AccessAsUser.All` hinzufügen. `Mail.ReadWrite`, `Mail.Send`, `offline_access`, `openid` und `email` müssen schon da sein. Die vorhandenen Einträge für den Desktop nicht ändern.
5. [ ] „Branding & properties“: Steht dort ein geprüfter Herausgeber? Ohne ihn können viele Firmenkonten nicht selbst zustimmen, ihr Administrator muss es tun. Private Konten betrifft das nicht. Die Prüfung ist kostenlos, braucht aber ein geprüftes Partner-Konto einer Firma [Q27]. **Sie ist für Version 1 nicht nötig.**
6. [ ] Im Outlook.com-Testkonto IMAP einschalten: „Einstellungen“ → „E-Mail“ → „Weiterleitung und IMAP“ [Q18].

**Testkonten und Geräte:**

1. [ ] Je ein Konto bei IMAP, Gmail, Outlook.com und POP3 nur für Tests, möglichst ohne echte Post. Die Zugangsdaten gibt der Besitzer selbst am Gerät ein.
2. [ ] Auf Handy und Tablet Modell, Android- und One-UI-Version ablesen: „Einstellungen“ → „Telefoninfo“ beziehungsweise „Tablet-Info“ → „Softwareinformationen“.
3. [ ] Den Auto Blocker für die Testzeit ausschalten und danach wieder einschalten: „Einstellungen“ → „Sicherheit und Datenschutz“ → „Auto Blocker“.

### Teil C: Vor der ersten veröffentlichten APK, am besten vor März 2027

> Geändert durch `docs/android/release.md` (Entscheidungen): kein Google-Entwicklerkonto jetzt; Schritt für Schritt in `docs/android/anleitung-release.md`.

1. [ ] **Schlüssel erzeugen**, im eigenen Terminal, mit eigenem Passwort: `keytool -genkeypair -keystore prudii-release.jks -alias prudii -keyalg RSA -keysize 4096 -validity 10000`. Datei und Passwort an zwei getrennten Orten sichern, zum Beispiel Passwort-Manager und USB-Stick im Schrank. **Ohne sie gibt es nie wieder ein Update.**
2. [ ] Fingerabdrücke ablesen: `keytool -list -v -keystore prudii-release.jks -alias prudii`. Den Microsoft-Hash liefert der Befehl aus Etappe 1, Aufgabe 1, mit dieser Datei.
3. [ ] **Google-Anmeldung:** einen zweiten Android-Client anlegen wie in Teil B, aber mit `com.prudii.mail` und dem SHA-1 dieses Schlüssels.
4. [ ] **Microsoft:** eine zweite Android-Plattform mit `com.prudii.mail` und dem Hash dieses Schlüssels hinzufügen.
5. [ ] **Google-Entwicklerkonto** in der „Android Developer Console“ anlegen [Q15]:

| | Eingeschränkte Verteilung | Volle Verteilung |
|---|---|---|
| Kosten | kostenlos | 25 US-Dollar |
| Ausweis | nicht nötig | nötig |
| Geräte | höchstens 50, jedes einzeln freigegeben | keine solche Grenze |
| Gedacht für | Hobby und Familie, ohne Gewinnabsicht | öffentliche Apps |
| Wechsel | später zu „voll“ möglich | nicht zurück |

   **Empfehlung: volle Verteilung**, weil Prudii öffentlich ist und „Team“ Geld kostet. Ein vorhandenes Play-Console-Konto kann dafür genügen.
6. [ ] Dort unter „Packages“ `com.prudii.mail` mit dem SHA-256 des Schlüssels eintragen. Verlangt Google einen Nachweis, baut ein Worker die Test-APK, und der Besitzer signiert sie. `com.prudii.mail.debug` auch eintragen, wenn die Testversion nicht über USB installiert wird.
7. [ ] In GitHub unter „Settings“ → „Secrets and variables“ → „Actions“ vier Secrets anlegen: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`.

---

## 6. Offene Fragen an den Besitzer

**Beantwortet am 22.12.2026:** Dauer-Anzeige ja, Akku-Freigabe ja, vorerst APK, alle vier Kontoarten, Samsung-Handy und Samsung-Tablet, Zugang zu Google und Microsoft nur beim Besitzer.

**Noch offen:**
1. **Entwicklerkonto:** Volle Verteilung für 25 US-Dollar mit Ausweis, oder erst eingeschränkt für bis zu 50 Geräte? *Vorschlag: volle Verteilung.*
2. **Schlüssel bei GitHub:** Darf der Veröffentlichungs-Schlüssel als GitHub-Secret liegen, damit der Release von selbst läuft? Sonst signiert der Besitzer jede Version von Hand. *Vorschlag: ja.*
3. **Geräte:** Welche Modelle und welche One-UI-Version sind es, und hat das Tablet Mobilfunk?
4. **Google-Prüfung:** Ist das Projekt „In production“ und die Prüfung für Gmail fertig? (Teil B, Google, Schritte 3 und 5.)
5. **Outlook in Firmen:** Müssen Microsoft-365-Firmenkonten von Anfang an ohne Administrator gehen? Dann braucht es die Herausgeber-Prüfung. *Vorschlag: nein, zuerst private Konten.*
6. **Daten vom PC:** Reicht eine einmalige Übernahme aus dem Backup? Ein laufender Abgleich von Regeln, Aufgaben und Kalender bräuchte einen Server. *Vorschlag: einmalige Übernahme.*
7. **Team und Lizenz:** Soll „Team“ in die Android-App, und zählt das Handy als eigenes Gerät? *Vorschlag: Version 1 ohne Team und kostenlos.*

Keine dieser Fragen hält Etappe 1 auf. Dafür fehlt nur die Zustimmung aus Teil A.

---

## 7. Bauplan Etappe 5: Konten einrichten

> **Für Worker:** PFLICHT: Skill `superpowers:subagent-driven-development`, eine Aufgabe nach der anderen, je Aufgabe ein frischer Teil-Agent. Haken (`- [ ]`) zeigen den Stand. Lies nur 7.1 bis 7.5, deinen Worker-Abschnitt und den „Stand Etappe 5“ (7.7). Der Rest dieser Datei ist nicht nötig.

**Ziel:** Ein Konto jeder Art ist in wenigen Schritten eingerichtet, samt Akku-Freigabe und Samsung-Eintrag. Jedes Konto hat danach eine eigene Seite, auf der alles zu ändern ist.

**Aufbau:** Ein neues Modul `feature/accounts` zeigt die Bildschirme und spricht nur mit der Schnittstelle `AccountsHost`. Die App setzt sie um. Vor dem Speichern prüft `AccountCheck` (in `core/mail`) die Anmeldung am Server genau einmal. Konten und Passwörter bleiben, wo sie heute liegen; die Kontodaten bekommen neue Felder.

**Technik:** wie Etappe 4, keine neue Abhängigkeit in der App.

**Grundlage:** „Etappe 5“ in Abschnitt 4, die Regeln in 4.3 und `docs/android/mockups.html`: Einrichtung Zeile 275-303, Kontoseiten 404-440, Tablet 441-473.

### 7.1 Was der Besitzer liefert

**Zum Bauen und Prüfen nichts.** Niemand muss ein bestehendes Konto neu anmelden.

| Worker | Aufgaben | Braucht vom Besitzer |
|---|---|---|
| **5A** Grundlage | 1 bis 4 | nichts |
| **5B** Prüfung und Anmeldung | 5 bis 8 | nichts |
| **5C** Einrichtung | 9 bis 12 | nichts |
| **5D** Abruf, Gerät, Kontoseite | 13 bis 16 | nichts (Vorgaben: siehe 7.6) |
| **5E** Gerätetest | 17 und 18 | nichts, läuft im Emulator |

**Später, für die Abnahme:** Der Besitzer richtet auf Handy und Tablet je ein Konto jeder Art ein. „Sofort“ läuft bei Gmail und Outlook 24 h. Dafür müssen die Schritte aus Abschnitt 5, Teil B erledigt sein. Die APK muss mit dem Test-Schlüssel signiert sein, der bei Google und Microsoft eingetragen ist (`docs/android/fingerabdruecke.md`), sonst lehnen beide die Anmeldung ab.

### 7.2 Regeln für alle Aufgaben

- Pfade: `DATA` = `android/core/data/src/main/kotlin/com/prudii/mail/data`, `MAIL` = `android/core/mail/src/main/kotlin/com/prudii/mail/mail`, `SYNC` = `android/core/sync/src/main/kotlin/com/prudii/mail/sync`, `APP` = `android/app/src/main/kotlin/com/prudii/mail`, `PROTO` = `APP/proto`, `KONTO` = `APP/account` (neu), `ACC` = `android/feature/accounts/src/main/kotlin/com/prudii/mail/accounts` (neu). Tests liegen im gleichen Paket unter `src/test`.
- **Vorhandene Konten werden nie gelöscht.** App-ID, Signatur, Keystore-Schlüssel und die Namen aller Einstellungsdateien bleiben, auch `proto-accounts` und `proto-settings`. Nie `adb uninstall`, `pm clear` oder „Daten löschen“ bei `com.prudii.mail.debug`. Nur `com.prudii.mail.debug.lokal` darf entfernt werden.
- Datenbank: Schema 3 bleibt. Braucht eine Aufgabe doch eine Änderung, dann mit Migration und Test, nie mit `fallbackToDestructiveMigration`.
- **Passwörter** liegen nur im `CredentialStore`. Sie stehen nie in `SavedStateHandle`, `rememberSaveable`, Einstellungen, Intents, Logs oder Ausnahmen.
- Adressen, Server, Namen und Serverantworten stehen nie in Logs oder Ausnahmetexten. `toString()` neuer Klassen mit solchen Werten gibt `…(redacted)` zurück. Neue Log-Wörter kommen in `SyncWord.all`.
- Das Repo ist öffentlich: keine Adressen, keine Kontodaten, keine Beschreibung von Sicherheitsschwächen, auch nicht in Commits oder im „Stand“. Solche Befunde gehen nur an den Koordinator. In Tests nur `example.test`.
- Texte in 7 Sprachen (`values` = en, `values-de/-es/-fr/-pt/-ru/-zh`). Deutsche Texte stehen in den Mockups. Begriffe aus `src/locales/*.json` übernehmen, vor allem `welcome`, `wizard` und `pop3`.
- Jeder Bildschirm wird bei 400, 700 und 1280 dp getestet, außerdem mit Schriftgröße 200 %.
- Versionen nur in `android/gradle/libs.versions.toml`.
- Test zuerst. Jeder neue Test war einmal rot. **Prüfung** am Ende jeder Aufgabe, in `android/`: `./gradlew testDebugUnitTest lintDebug`, erwartet `BUILD SUCCESSFUL`.
- Mindestens ein lokaler Commit je Aufgabe. **Kein Push.**
- Modell: Sonnet, medium, für alle Aufgaben.

### 7.3 Was schon geklärt ist

Stand `c20bef9`. Nicht noch einmal suchen.

- **Kontodaten:** `PROTO/ProtoAccountStore.kt` speichert eine JSON-Liste in `proto-accounts`, Schlüssel `accounts`. Es fehlen Adresse, Name, Farbe, Anbieter und Postausgang. Fehlt ein Feld in alten Daten, gilt der Standardwert.
- **Speichern:** `PROTO/AccountLogins.kt` hält Server, Passwort und Pausen zusammen. `ProtoSync.save` speichert zuerst und ruft dann ab. Eine Prüfung **vor** dem Speichern gibt es nicht.
- **Farbe und Name in der Mailliste** kommen aus der Tabelle `accounts`, gefüllt von `DATA/db/AccountMirror.kt`. Die Farbe wird dort automatisch vergeben, der Name ist heute der Benutzername.
- **Anmeldeprobe:** `ImapClient.inboxState(config)` und `Pop3Client.list(config)` melden sich an und ändern nichts. Bei einem Passwort gibt es genau einen Versuch.
- **Fehlerarten:** `MAIL/net/ConnectionTrouble` kennt `NO_ENCRYPTION`, `INSECURE`, `UNREACHABLE`, `SERVER`. Ein unbekannter Servername landet heute in `UNREACHABLE`. Die Serverantwort wird bewusst verworfen.
- **Verbindung:** `MAIL/net/CancellableSocket` kann TLS, `startTls` und Abbruch. Der Postausgang kann sie mitbenutzen.
- **Gmail:** `AccountLogins.imap` nimmt für `GMAIL` immer ein Token. Archiv und erster Abruf hängen an der Art `GMAIL` (`SYNC/MailActions.kt:107`, `PROTO/AccountSyncer.kt:214`).
- **Microsoft:** `MicrosoftAuth.signIn` fragt nach Graph und IMAP. Lehnt der Anbieter ab, fragt es noch einmal nur nach Graph. `askForImap` und `hasImapRight` gibt es.
- **„Anmeldung nötig“:** `SYNC/SyncPauseStore.pauseForLogin` ist die einzige Stelle, die ein Konto so markiert. `loginRejected` liefert auch dann `true`, wenn es schon markiert war. Eine Benachrichtigung gibt es nicht.
- **Passwort für den Versand:** Der Desktop kennt nur ein Passwort je Konto, für Eingang und Ausgang.
- **Test-App:** `ProtoScreen` ist nur deutsch. Akku, Samsung, Benachrichtigung, Dauer-Anzeige und Messprotokoll stecken in `SetupPane`, die Aufrufe dazu in `PROTO/DeviceActions.kt`.
- **Vorlage für das neue Modul:** `android/feature/inbox` (`build.gradle.kts`, `InboxHost`, `InboxViewModel`, Tests).

### 7.4 Entscheidungen

1. **Erst prüfen, dann speichern.** Bis zum Erfolg steht nichts auf dem Gerät. Ein Abbruch oder ein Absturz hinterlässt kein halbes Konto.
2. **Genau ein Versuch je Tippen.** Zuerst der Posteingang, danach mit demselben Passwort der Postausgang. Scheitert der Eingang, wird der Ausgang nicht versucht.
3. **Postausgang:** Seine Daten werden schon jetzt abgefragt, geprüft und gespeichert, gesendet wird erst in Etappe 7. Scheitert nur er, zeigt die App den Fehler und bietet „Trotzdem einrichten“ an.
4. **Ein Passwort je Konto**, wie am PC. `SmtpSettings` hat kein Passwortfeld. Outlook braucht keinen Postausgang, Gmail nimmt den aus der Vorlage.
5. **Passwort nur an den Server, für den es eingegeben wurde:** Ändert sich der Servername von Eingang oder Ausgang, muss es neu eingegeben werden.
6. **Gmail mit App-Passwort** bleibt die Art `GMAIL`, mit `appPassword = true`. So funktionieren Archiv und erster Abruf unverändert. Der Weg steht immer unter „Stattdessen App-Passwort verwenden“. Ohne Play-Dienste ist er der einzige.
7. **Eine Adresse, ein Konto.** Groß- und Kleinschreibung zählt nicht. Bestehende doppelte Konten laufen weiter.
8. **„Anzeigename“** ist der Name des Kontos in der App („Privat“, „Arbeit“). Leer heißt: die Adresse. Ein Absendername kommt in Etappe 7.
9. **Kontofarbe:** eine der 10 aus `ACCOUNT_COLORS`. Vorgeschlagen wird die erste freie. Die Farben der Anbieter stehen in den Vorlagen, werden aber nicht vorgeschlagen, damit sich zwei Konten beim selben Anbieter unterscheiden.
10. **Abruf:** Das Konto wird gleich mit dem Vorschlag gespeichert: „Sofort“ für IMAP, Gmail und Outlook, 5 Minuten für POP3. Die Seite danach ändert ihn. Bestehende Konten behalten ihre Einstellung.
11. **POP3:** Die Regel für den Server wird **vor** dem Verbinden gewählt, denn der erste Abruf wendet sie an. Vorgabe ist „Auf dem Server lassen“.
12. **Benutzername:** Steht im manuellen Formular unter den Servern und folgt der Adresse, bis man ihn ändert. Manche Anbieter verlangen einen anderen. Das Mockup zeigt das Feld nicht.
13. **Kontoart und Adresse** lassen sich nach dem Einrichten nicht ändern. Dafür legt man ein neues Konto an.
14. **Serverantwort** im Wortlaut nur auf dem Bildschirm, höchstens 200 Zeichen, nie im Log.
15. **Nicht hier:** „Nur im WLAN“, Benachrichtigungen je Konto und externe Bilder (Etappe 6), Signatur und Senden (7), Übernahme vom PC (8).

#### Worauf Prüfer besonders achten

1. **Update der App:** Alle Konten der Test-App laufen ohne neue Anmeldung weiter, auch solche ohne die neuen Felder (Aufgabe 2).
2. **App wird mitten im Einrichten beendet oder gedreht:** kein halbes und kein doppeltes Konto, die Eingaben sind noch da, nur das Passwort fehlt (Aufgaben 4 und 10).
3. **Kein Netz:** Die App sagt „Keine Internetverbindung“ und nicht „Server nicht gefunden“ oder „abgelehnt“ (Aufgaben 7 und 9).
4. **Passwort aus der Zwischenablage:** Zeilenumbruch am Ende, Leerzeichen im App-Passwort, Umlaute (Aufgaben 6 und 10).
5. **Microsoft-Anmeldung im Browser abgebrochen, falsches Konto gewählt oder Konto ohne Postfach:** verständlicher Text, nichts gespeichert, keine übrige Anmeldung (Aufgaben 7, 9 und 12).

### 7.5 Ablauf, Push und PR

- Die Worker 5A bis 5E arbeiten nacheinander auf `sLuCHaa/android-etappe5-plan`. Ein Branch, ein PR. Die Übergabe läuft über lokale Commits und 7.7.
- Jeder Worker lässt am Ende seinen Teil von einem frischen Teil-Agenten prüfen.
- Jeder Zwischenstand ist lauffähig. Bis Aufgabe 12 bleibt der alte Kontobildschirm, bis Aufgabe 16 die alte Kontoliste.
- 5A bis 5D laufen auf jedem Rechner, 5E auf dem mit dem Emulator. Bei einem Rechnerwechsel gibt der Koordinator vorher einen Push frei.
- Push erst nach 5E. Danach `gh pr merge --auto --merge` und eine Wache, kein Warten auf die CI.

---

### Worker 5A: Grundlage

`ART: bau`, Sonnet, medium. Aufgaben 1 bis 4.

#### Aufgabe 1: Aus `proto` herausziehen

**Dateien:** Verschieben mit `git mv`, samt Tests:
- `PROTO/ProtoAccountStore.kt` → `KONTO/MailAccountStore.kt` (`ProtoAccountStore` → `MailAccountStore`, `ProtoAccount` → `MailAccount`)
- `PROTO/AccountLogins.kt` → `KONTO/AccountLogins.kt`, `PROTO/AccountSyncer.kt` → `KONTO/AccountSyncer.kt`
- `PROTO/ProtoSync.kt` → `APP/AppSync.kt` (`ProtoSync` → `AppSync`, `ProtoState` → `AppState`)
- `PROTO/DeviceActions.kt` → `APP/DeviceActions.kt`

Nur Pakete und Namen ändern sich, kein Verhalten. In `PROTO` bleiben `ProtoScreen`, `AccountForm`, `AccountFormPane`, `Pop3RulePane` und `SignIn`.

- [ ] Vor dem Verschieben einen Test ergänzen, `namesOnDiskStay` in `ProtoAccountStoreTest`: Die Dateien heißen weiter `proto-accounts`, `proto-settings` und `credentials`, der Schlüssel `accounts`. Er ist vorher und nachher grün.
- [ ] Verschieben, umbenennen. `ProtoAccountStoreTest` und `ProtoSyncTest` heißen danach `MailAccountStoreTest` und `AppSyncTest`. Alle vorhandenen Tests bleiben inhaltlich gleich und sind grün. Prüfung grün. Commit: `refactor(android): move account code out of proto`

#### Aufgabe 2: Neue Kontodaten

**Dateien:** Neu: `DATA/MailSecurity.kt`. Ändern: `KONTO/{MailAccountStore,AccountLogins}.kt`, `DATA/db/AccountMirror.kt`, `APP/AppSync.kt`, alle Stellen mit `Pop3Security`. Test: `MailAccountStoreTest`, `AccountMirrorTest`, `AccountLoginsTest`.

**Liefert:**
```kotlin
/** Replaces Pop3Security; the names stay because they are on disk. */
enum class MailSecurity { TLS, STARTTLS }

data class SmtpSettings(val host: String, val port: Int, val security: MailSecurity)

data class MailAccount(
    val id: String, val server: ServerSettings,
    val address: String, val displayName: String = "",
    /** Null: the mirror picks one. */
    val color: Int? = null,
    val presetId: String = CUSTOM_PRESET,
    val smtp: SmtpSettings? = null,
    val mode: SyncMode = SyncMode.EVERY_15, val idle: IdleSupport = IdleSupport.UNKNOWN, val lastRunAt: Long? = null,
) { val title: String get() = displayName.ifBlank { address.ifBlank { server.user } } }

// ServerSettings gets: val appPassword: Boolean = false   (GMAIL only)
// MailAccountStore gets:
fun setLook(id: String, displayName: String, color: Int?)
fun setSmtp(id: String, smtp: SmtpSettings?)
// AccountInfo gets: val color: Int? = null
```
`CUSTOM_PRESET = "custom"` steht in `DATA`. Beim Lesen alter Daten ist `address` der Benutzername, falls er ein `@` enthält, sonst leer. Geschrieben wird erst bei der nächsten Änderung.

- [ ] Fehlschlagende Tests schreiben:
  - `oldDataReads`: JSON aus Etappe 4 mit je einem Konto aller vier Arten → vier Konten, gleiche IDs, Server, Regel, Abruf und `lastRunAt`; neue Felder mit Standardwerten.
  - `newFieldsSurvive`: speichern, neu öffnen → alle Felder gleich.
  - `unknownValues`: unbekannter `presetId` oder unbekannte SMTP-Sicherheit → Konto bleibt, das Feld fällt auf `custom` beziehungsweise `null`.
  - `lookKeepsTheRest`: `setLook` während eines Abrufs → `lastRunAt`, `idle` und Server unverändert, keine Pause aufgehoben.
  - `mirrorColor`: `color = null` → vorhandene Farbe bleibt; gesetzt → wird übernommen; Name ist `title`.
  - `noSecretOnDisk`: Konto mit Postausgang und Passwort `geheim-äß` → keine Datei unter `shared_prefs` und `databases` enthält es, auch nicht in Base64.
  - `gmailAppPassword`: `GMAIL` mit `appPassword` → `AccountLogins.imap` liefert `ImapAuth.Password`, ohne nach einem Token zu fragen. Danach Google-Anmeldung für dieselbe Adresse → `OAuth`, `appPassword = false`, gespeichertes Passwort gelöscht.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :app:testDebugUnitTest --tests '*MailAccountStoreTest' --tests '*AccountLoginsTest' :core:data:testDebugUnitTest --tests '*AccountMirrorTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): account name, colour and outgoing server`

#### Aufgabe 3: Vorlagen der Anbieter

**Dateien:** Neu: `DATA/ProviderPresets.kt`, Test `ProviderPresetsTest`. Ändern: `KONTO/MailAccountStore.kt`.

**Liefert:**
```kotlin
enum class SignInWay { GOOGLE, MICROSOFT, PASSWORD }
data class ServerPreset(val host: String, val port: Int, val security: MailSecurity)
data class ProviderPreset(
    val id: String, val name: String, val color: Int, val signIn: SignInWay,
    val imap: ServerPreset, val smtp: ServerPreset, val pop3: ServerPreset?,
    /** The provider takes no normal password (Apple, Fastmail, Google). */
    val appPasswordOnly: Boolean,
    val appPasswordUrl: String?, val pop3AppPasswordUrl: String?, val pop3EnableUrl: String?,
)
object ProviderPresets {
    /** In the order of the screen: google, microsoft, apple, gmx, webde, fastmail. */
    val all: List<ProviderPreset>
    fun byId(id: String): ProviderPreset?
    fun byHost(host: String): ProviderPreset?   // IMAP or POP3 host
}
```

- [ ] Fehlschlagende Tests schreiben:
  - `sameAsDesktop`: liest `../../../src/lib/providers.ts` und vergleicht je `id` Name, Hosts, Ports, SMTP-Sicherheit, Farbe, `authMethod` und Links. Findet der Test weniger als 8 Blöcke, scheitert er.
  - `protonIsMissing`: Die Unterschiede zur Desktop-Liste sind genau `protonmail` und `custom`.
  - `whoOffersPop3`: Google, GMX, WEB.DE und Fastmail ja; Apple und Microsoft nein.
  - `oldAccountsGetTheirPreset` (in `MailAccountStoreTest`): altes Konto mit Host `imap.gmx.net` → `presetId = "gmx"`, `smtp` aus der Vorlage; unbekannter Host → `custom`, `smtp = null`; Outlook → `microsoft`, `smtp = null`.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:data:testDebugUnitTest --tests '*ProviderPresetsTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): provider presets`

#### Aufgabe 4: Anlegen und Löschen ohne Reste

**Dateien:** Ändern: `KONTO/{MailAccountStore,AccountLogins}.kt`, `APP/{AppSync,PrudiiApp}.kt`, `DATA/MailStore.kt` (`resetAccount`). Test: `AccountLoginsTest`, `AppSyncTest`.

**Liefert:**
```kotlin
// MailAccountStore: ids whose adding or deleting has begun but not ended, with the MSAL login if there is one
val unfinished: Map<String, String?>
// AccountLogins: password null for a sign-in with Google or Microsoft
suspend fun add(account: MailAccount, password: String?): SaveResult
// AppSync: at the start of the process, before the first fetch
suspend fun finishLeftovers()
```
- **Anlegen:** ID in `unfinished` → Passwort speichern → Konto schreiben und ID streichen, beides in **einem** Schreibvorgang.
- **Löschen:** Konto entfernen und ID eintragen, in **einem** Schreibvorgang → Passwort, Anmeldung, Pausen, Dateien, Zeilen → ID streichen.
- `finishLeftovers` räumt nur IDs aus `unfinished` auf. Es schließt **nie** aus einem fehlenden Konto, dass etwas weg kann: Eine unlesbare Kontoliste darf keine Mails kosten.

- [ ] Fehlschlagende Tests schreiben:
  - `crashWhileAdding`: Abbruch nach jedem Schritt → nach dem Neustart entweder ein ganzes Konto mit Passwort oder gar keins, kein übriges Passwort.
  - `crashWhileDeleting`: Abbruch nach jedem Schritt → nach dem Neustart Konto, Passwort, Zeilen und POP3-Dateien weg.
  - `addTwice`: `add` zweimal mit derselben ID → ein Konto.
  - `keystoreBusy`: `CredentialsUnavailableException` beim Anlegen → `FAILED`, kein Konto. Beim Ändern → altes Passwort danach noch lesbar.
  - `damagedList`: `accounts` ist kein gültiges JSON → `finishLeftovers` löscht keine Zeile, keine Datei und kein Passwort.
  - `resetClearsPop3Rows`: `resetAccount` entfernt auch die Zeilen in `pop3_mails`, aber nur die des Kontos.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :app:testDebugUnitTest --tests '*AccountLoginsTest' --tests '*AppSyncTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): add and delete accounts without leftovers`. Teil 5A prüfen lassen, „Stand“ schreiben.

---

### Worker 5B: Prüfung und Anmeldung

`ART: bau`, Sonnet, medium. Aufgaben 5 bis 8.

#### Aufgabe 5: Posteingang prüfen

**Dateien:** Neu: `MAIL/check/{AccountCheck,ServerReply}.kt`, Test `AccountCheckTest` (mit `ScriptedImapServer`, `ScriptedPop3Server`, `TestTls`). Ändern: `MAIL/net/ConnectionTrouble.kt`, `MAIL/imap/{ImapClient,ImapSession}.kt`, `MAIL/pop3/Pop3Client.kt`, Textstellen mit `when (trouble)`.

**Liefert:**
```kotlin
/** What a server said to a refused login. Only for the screen: never logged, never stored. */
class ServerReply private constructor(val text: String) {
    override fun toString() = "ServerReply(redacted)"
    companion object { fun of(raw: String?): ServerReply? }   // no control characters, 200 characters at most; null if empty
}
sealed interface CheckResult {
    data object Ok : CheckResult
    data class LoginRefused(val reply: ServerReply?) : CheckResult
    data object Locked : CheckResult       // POP3: another program uses the mailbox
    data object TryLater : CheckResult     // the server asks for a break
    data object NoUidl : CheckResult
    data class Failed(val trouble: ConnectionTrouble) : CheckResult
}
class AccountCheck(private val imap: ImapClient, private val pop3: Pop3Client) {   // task 6 adds smtp: SmtpClient
    suspend fun incoming(config: ImapConfig): CheckResult
    suspend fun incoming(config: Pop3Config): CheckResult
}
```
`ConnectionTrouble` bekommt `HOST_NOT_FOUND` (aus `UnknownHostException`). `ImapLoginException` und `Pop3Listing.NeedsLogin` bekommen ein Feld `reply: ServerReply?`; der Ausnahmetext bleibt fest. `Pop3UnavailableException` bekommt für „kein UIDL“ ein eigenes Kennzeichen statt eines Textvergleichs.

- [ ] Fehlschlagende Tests schreiben:
  - `goodLogin`: IMAP, POP3 mit TLS und POP3 mit STARTTLS → `Ok`; der Server hat nur Anmeldung, Statusabfragen und Abmeldung gesehen, kein `DELE`, `STORE` oder `RETR`.
  - `wrongPassword`: → `LoginRefused("Authentication failed")`, genau **ein** Anmeldeversuch auf dem Server, bei IMAP und POP3.
  - `replyIsCleaned`: 500 Zeichen mit Steuerzeichen → 200 Zeichen ohne; `toString()` von Antwort, Ergebnis und Ausnahme enthält den Text nicht.
  - `hostNotFound` → `Failed(HOST_NOT_FOUND)`; geschlossener Port → `Failed(UNREACHABLE)`; falsches Zertifikat → `Failed(INSECURE)`; Server ohne STARTTLS → `Failed(NO_ENCRYPTION)`, und das Passwort wurde nicht gesendet.
  - `pop3Special`: `[IN-USE]` → `Locked`; `[LOGIN-DELAY]` → `TryLater`; `UIDL` abgelehnt → `NoUidl`.
  - `cancel`: Abbruch während der Server schweigt → Verbindung nach höchstens 1 s zu.
  - `fetchKeepsItsMeaning`: Im normalen Abruf führt `HOST_NOT_FOUND` zum selben Ergebnis wie vorher `UNREACHABLE`.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*AccountCheckTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): check a login before saving`

#### Aufgabe 6: Postausgang prüfen

**Dateien:** Neu: `MAIL/smtp/SmtpClient.kt`, Tests `SmtpClientTest`, `ScriptedSmtpServer`. Ändern: `MAIL/check/AccountCheck.kt`.

**Liefert:**
```kotlin
class SmtpConfig(val host: String, val port: Int, val security: MailSecurity, val user: String, val auth: SmtpAuth)
sealed interface SmtpAuth { class Password(val value: String) : SmtpAuth; class OAuth(val token: String) : SmtpAuth }
interface SmtpClient { /** Signs in and leaves; sends nothing. */ suspend fun check(config: SmtpConfig): CheckResult }
class SocketSmtpClient : SmtpClient   // on CancellableSocket; stage 7 adds sending
// AccountCheck gets smtp: SmtpClient and:
suspend fun outgoing(config: SmtpConfig): CheckResult
```
Ablauf: Begrüßung, `EHLO [127.0.0.1]` (nie der Gerätename), bei STARTTLS danach noch einmal `EHLO`, `AUTH PLAIN`, sonst `AUTH LOGIN`, für Tokens `AUTH XOAUTH2`, `QUIT`. Kein `MAIL FROM`. Wartezeiten wie IMAP.

- [ ] Fehlschlagende Tests schreiben:
  - `tls465` und `startTls587` → `Ok`; im zweiten Fall geht vor TLS nur `EHLO` und `STARTTLS` hinaus.
  - `noStartTls` → `Failed(NO_ENCRYPTION)`, keine Anmeldung gesendet. Text, den der Server vor TLS hinter `STARTTLS` herschickt, wird verworfen oder bricht ab.
  - `refused`: 535 und 534 → `LoginRefused` mit Antwort, ein Versuch, auch wenn der Server `PLAIN` und `LOGIN` anbietet; 421 und 454 → `TryLater`.
  - `oauthRefused`: 334 mit Fehlertext, dann 535 → `LoginRefused`, kein Hängen.
  - `noAuthOffered` → `Failed(SERVER)`.
  - `umlauts`: Passwort `pä ß€ 1` kommt als UTF-8 an, mit Leerzeichen.
  - `manyLines`: mehrzeilige Antworten; endlose Antwort → `Failed(SERVER)` statt vollem Speicher.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*SmtpClientTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): check the outgoing server`

#### Aufgabe 7: Fehler bei Google und Microsoft verstehen

**Dateien:** Ändern: `MAIL/auth/{MicrosoftAuth,MsalMicrosoftAuthApi,GoogleAuth}.kt`. Neu: `MAIL/check/MailboxCheck.kt`. Test: `MicrosoftAuthTest`, `GoogleAuthTest`, `MailboxCheckTest`.

**Liefert:**
```kotlin
// MicrosoftTrouble gets: ADMIN_CONSENT, OFFLINE
enum class GoogleTrouble { CANCELLED, OFFLINE, NOT_ALLOWED, OTHER }   // GoogleAuthException.trouble, next to code
/** For a fresh sign-in, before anything is saved. */
class MailboxCheck(private val graph: GraphMailClient, private val check: AccountCheck) {
    suspend fun outlook(token: String): MailboxResult
    suspend fun gmail(email: String, token: String): MailboxResult
}
sealed interface MailboxResult { data object Ok : MailboxResult; data object NoMailbox : MailboxResult; data class Failed(val result: CheckResult) : MailboxResult }
```
- `ADMIN_CONSENT`: Der Fehlertext von MSAL enthält `AADSTS90094`, `AADSTS90095` oder `AADSTS65001`. Vor dem Bauen gegen Microsofts Liste der Fehlercodes prüfen. Nur die Nummer wird weitergereicht, nie der Text.
- **Annahme, auf einem Gerät nicht geprüft:** Oft zeigt Microsoft „Genehmigung erforderlich“ nur im Browser, und die App erfährt bloß „abgebrochen“. Darum bekommt auch der Abbruch einen Hinweis (Aufgabe 12).
- `outlook` ruft `wellKnown(token, listOf("inbox"))` auf. Eine leere Antwort (so meldet die Funktion 404) oder eine Ablehnung (`GraphRefusedException`) heißt `NoMailbox`.
- `gmail` nutzt `ImapAuth.OAuth` mit dem Token aus `GoogleGrant.Token`.

- [ ] Fehlschlagende Tests schreiben:
  - `adminConsent`: je Code einmal → `ADMIN_CONSENT`; die Ausnahme enthält weder Adresse noch Fehlertext.
  - `graphOnlyFirst`: Freigabe fehlt nur für IMAP → zweite Frage nur nach Graph gelingt → Anmeldung ohne IMAP-Recht, kein Fehler. Scheitert auch sie → `ADMIN_CONSENT`.
  - `offline`: MSAL-Fehler `device_network_not_available` und `io_error` → `OFFLINE`; Google-Code 7 → `OFFLINE`; 16 → `CANCELLED`; 10 → `OTHER` mit Nummer.
  - `noMailbox`: Graph lehnt ab oder meldet 404 → `NoMailbox`; 503 → `Failed`, nicht `NoMailbox`.
  - `gmailRefused`: IMAP lehnt das frische Token ab → `Failed(LoginRefused)`.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:mail:testDebugUnitTest --tests '*AuthTest' --tests '*MailboxCheckTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): tell sign-in problems apart`

#### Aufgabe 8: Eine Benachrichtigung bei „Anmeldung nötig“

**Dateien:** Neu: `SYNC/LoginNotifier.kt`, Test `LoginNotifierTest`. Ändern: `SYNC/{SyncPauseStore,SyncNotifications}.kt`, `APP/{AppSync,MainActivity,MainViewModel}.kt`, Texte in `core/sync` (7 Sprachen). Test: `SyncPauseStoreTest`, `AppSyncTest`.

**Liefert:**
```kotlin
class SyncPauseStore(context, clock, private val onLogin: (accountId: String, needed: Boolean) -> Unit = { _, _ -> })
class LoginNotifier(context: Context, private val title: (accountId: String) -> String?, private val open: (accountId: String) -> PendingIntent) {
    fun show(accountId: String); fun cancel(accountId: String)
}
const val EXTRA_OPEN_ACCOUNT = "openAccount"   // MainActivity, holds the account id only
```
`AppSync` und `SyncCore` legen heute je einen eigenen `SyncPauseStore` an. Beide müssen denselben bekommen, sonst meldet nur einer. Der Wechsel wird unter einer Sperre festgestellt.

`onLogin(id, true)` läuft nur beim Wechsel von „gut“ zu „nötig“, `onLogin(id, false)` bei `loginChanged`. Eigener Kanal „Anmeldung“, normale Wichtigkeit, Kennzeichen `login:<id>`. Auf dem Sperrbildschirm steht nur „Prudii: Anmeldung nötig“, ohne Kontonamen.

- [ ] Fehlschlagende Tests schreiben:
  - `onlyOnce`: Abruf, „Sofort“ und Aktionen melden die Ablehnung zugleich → eine Benachrichtigung; nach Neustart der App und erneutem Aufruf keine zweite.
  - `oneAttempt`: falsches Passwort im laufenden Betrieb → ein Versuch am Server, danach keine Verbindung mehr, bis neu angemeldet ist.
  - `goesAway`: neu angemeldet oder Konto gelöscht → Benachrichtigung weg. Danach erneut abgelehnt → wieder genau eine.
  - `twoAccounts` → zwei Benachrichtigungen.
  - `notAllowed`: keine Erlaubnis für Benachrichtigungen → kein Absturz, das Band in der Mailliste bleibt.
  - `tapOpensAccount`: Tippen öffnet die Konten, bei laufender und bei beendeter App; unbekannte ID → Kontoliste.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :core:sync:testDebugUnitTest --tests '*LoginNotifierTest' --tests '*SyncPauseStoreTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): notify once when a login is needed`. Teil 5B prüfen lassen, „Stand“ schreiben.

---

### Worker 5C: Einrichtung

`ART: bau`, Sonnet, medium. Aufgaben 9 bis 12.

#### Aufgabe 9: Modul und Schnittstelle zur App

**Dateien:** Neu: `android/feature/accounts/build.gradle.kts` (Vorlage `feature/inbox`, Namensraum `com.prudii.mail.accounts`, ohne Paging), `ACC/AccountsHost.kt`, `KONTO/AccountSetup.kt`, `APP/AccountsBridge.kt`. Ändern: `android/settings.gradle.kts`, `android/app/build.gradle.kts`, `APP/AppSync.kt`. Test: `AccountSetupTest`.

**Liefert:**
```kotlin
data class ServerDraft(val host: String, val port: Int, val security: MailSecurity)
data class AccountDraft(
    /** Made once per setup, so that saving twice cannot make two accounts. */
    val id: String, val presetId: String, val kind: AccountKind, val address: String, val user: String,
    val displayName: String, val color: Int?, val incoming: ServerDraft, val smtp: ServerDraft?,
    val pop3Rule: Pop3Rule = Pop3Rule(), val appPassword: Boolean = false, val loginId: String? = null,
)
enum class ServerPart { INCOMING, OUTGOING }
enum class SetupStep { FIND_SERVER, SIGN_IN, SAVE, FETCH }
sealed interface SetupResult {
    data object Done : SetupResult
    data object Offline : SetupResult
    data class Refused(val part: ServerPart, val reply: ServerReply?) : SetupResult
    data class Trouble(val part: ServerPart, val result: CheckResult) : SetupResult
    data class AlreadyThere(val kind: AccountKind) : SetupResult
    data object NoMailbox : SetupResult
    data object OtherAccount : SetupResult     // signed in again with another mailbox
    data object NotSaved : SetupResult
}
interface AccountsHost {
    val accounts: Flow<List<AccountUi>>        // task 14
    val device: Flow<DeviceUi>                 // task 13
    fun googleAvailable(): Boolean
    fun nextColor(): Int
    /** Checks, then saves, then starts the first fetch. [smtpAnyway]: a failing outgoing server does not stop it. */
    suspend fun add(draft: AccountDraft, password: String, smtpAnyway: Boolean, onStep: (SetupStep) -> Unit): SetupResult
    suspend fun addGoogle(draft: AccountDraft, token: String, onStep: (SetupStep) -> Unit): SetupResult
    suspend fun addMicrosoft(draft: AccountDraft, login: MicrosoftLogin, onStep: (SetupStep) -> Unit): SetupResult
    fun googleChooser(): Intent
    suspend fun googleAuthorize(email: String): GoogleGrant
    fun googleGrant(data: Intent?): GoogleGrant
    suspend fun microsoftSignIn(activity: Activity, loginHint: String?): MicrosoftLogin
    suspend fun exists(id: String): Boolean
}
```
`AccountSetup` enthält den Ablauf ohne Android-Oberfläche: Netz da? → Adresse schon da? → Eingang prüfen → Ausgang prüfen → `AccountLogins.add` → Abruf starten. Ab dem Speichern läuft es zu Ende, auch wenn der Aufrufer abbricht. `AccountsBridge` reicht nur weiter. `AccountDraft.toString()` ist `redacted`.

- [ ] Fehlschlagende Tests schreiben:
  - `allFourKinds`: je Art ein Konto → `Done`, gespeichert mit Name, Farbe, Vorlage, Postausgang und dem Abruf aus Entscheidung 10; der erste Abruf startet genau einmal.
  - `nothingBeforeSuccess`: jede Fehlerart → kein Konto, kein Passwort, `unfinished` leer, keine Pause.
  - `offlineFirst`: kein Netz → `Offline`, keine Verbindung versucht. Netz da und Name unbekannt → `Trouble(INCOMING, HOST_NOT_FOUND)`.
  - `smtpFails`: Ausgang abgelehnt → `Refused(OUTGOING, …)`, nicht gespeichert. Noch einmal mit `smtpAnyway` → `Done`, die Daten des Ausgangs sind gespeichert.
  - `incomingFails`: Eingang abgelehnt → der Ausgang sieht keine Verbindung.
  - `sameAddress`: `Alex@Example.test`, wenn `alex@example.test` als POP3 da ist → `AlreadyThere(POP3)`, keine Verbindung. Bei Microsoft wird die neue Anmeldung wieder vergessen, die des vorhandenen Kontos nicht.
  - `cancelled`: Abbruch in der Prüfung → nichts gespeichert; Abbruch während des Speicherns → ganzes Konto.
  - `outlookWithoutMailbox` → `NoMailbox`, Anmeldung vergessen.
  - `keystoreBusy` → `NotSaved`, ein neuer Versuch gelingt.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :app:testDebugUnitTest --tests '*AccountSetupTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): account setup flow`

#### Aufgabe 10: Zustand der Einrichtung

**Dateien:** Neu: `ACC/{SetupForm,SetupViewModel}.kt`, Tests `SetupFormTest`, `SetupViewModelTest`, `FakeAccountsHost`.

**Liefert:**
```kotlin
enum class SetupPage { WELCOME, PROVIDER, SIGN_IN, SERVERS, POP3_RULE, BROWSER, CHECK, FETCH, NOTIFICATIONS, BATTERY, SAMSUNG }
class SetupViewModel(private val host: AccountsHost, private val saved: SavedStateHandle) : ViewModel() {
    val state: StateFlow<SetupState>
    fun back(): Boolean                    // false: leave the setup
    fun connect(); fun cancel(); fun connectAnyway()
    fun signInWithMicrosoft(activity: Activity)
    fun onGoogleAccount(email: String?); fun onGoogleConsent(data: Intent?)
}
```
`SetupForm` übernimmt Prüfungen, Port-Folge und `cleanHost` aus `PROTO/AccountForm.kt` und bekommt Adresse, Benutzername, Name, Farbe und die Felder des Postausgangs (465 bei TLS, 587 bei STARTTLS). Das Passwort liegt nur im Speicher des ViewModels und wird nach Erfolg geleert. Prüfung und Microsoft-Anmeldung laufen im ViewModel, damit sie eine Drehung überstehen.

Reihenfolge der Seiten:

| Weg | Seiten |
|---|---|
| Vorlage mit Passwort | PROVIDER → SIGN_IN → CHECK → FETCH |
| Vorlage, POP3 gewählt | PROVIDER → SIGN_IN → POP3_RULE → CHECK → FETCH |
| Manuell, IMAP | PROVIDER → SIGN_IN → SERVERS → CHECK → FETCH |
| Manuell, POP3 | PROVIDER → SIGN_IN → SERVERS → POP3_RULE → CHECK → FETCH |
| Google, Microsoft | PROVIDER → BROWSER → CHECK → FETCH |

WELCOME nur, wenn es kein Konto gibt. Nach FETCH folgen NOTIFICATIONS, BATTERY und SAMSUNG, soweit nötig (Aufgabe 13).

- [ ] Fehlschlagende Tests schreiben:
  - `pagesPerWay`: jede Zeile der Tabelle; „Zurück“ geht denselben Weg, aus CHECK zu den ausgefüllten Feldern, nach FETCH nicht mehr zurück ins Formular.
  - `presetWithBoth`: GMX und WEB.DE → IMAP vorgewählt, Wechsel auf POP3 nimmt Host und Port aus der Vorlage. Apple → keine Auswahl.
  - `portFollows`: Sicherheit wechseln ändert den üblichen Port, ein eigener bleibt; bei POP3 und Postausgang.
  - `userFollowsAddress`: folgt, bis er von Hand geändert ist.
  - `cleanInput`: Adresse mit Leerzeichen am Rand; Passwort mit Zeilenumbruch am Ende → Umbruch weg, Leerzeichen innen bleiben; Google-App-Passwort `abcd efgh ijkl mnop` → ohne Leerzeichen; Host `mail.example.test.` → ohne Punkt; ungültige Adresse → Feld markiert, keine Verbindung.
  - `errorsKeepInput`: nach jedem Fehler sind alle Felder da, auch das Passwort. Welches Feld markiert ist: abgelehnt → Adresse und Passwort; Name unbekannt → Host des betroffenen Servers; Postfach gesperrt → keins.
  - `rotation`: neue Activity mitten in der Prüfung und mitten in der Microsoft-Anmeldung → das Ergebnis kommt an, genau eine Anmeldung.
  - `processDeath`: Neustart aus `SavedStateHandle` in SIGN_IN oder CHECK → Felder da, Passwort leer mit Hinweis; ist das Konto (`draft.id`) schon gespeichert → weiter bei FETCH. In BROWSER → Anbieterwahl mit Hinweis. Der `SavedStateHandle` enthält das Passwort nie.
  - `googleTwice`: Nach der Zustimmung verlangt Google noch eine → sie wird geöffnet; nach der zweiten eine Meldung statt Stille.
  - `doubleTap`: zweimal „Verbinden“ → eine Prüfung.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :feature:accounts:testDebugUnitTest`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): setup state`

#### Aufgabe 11: Formulare

**Dateien:** Neu: `ACC/{SetupScaffold,WelcomePage,ProviderPage,SignInPage,ServersPage,Pop3RulePage,AccountFields}.kt`, Texte in 7 Sprachen. `PROTO/Pop3RulePane.kt` samt Test hierher verschieben. Test: `SetupPagesTest`, `StringsTest`.

Aussehen und Wortlaut aus den Mockups. Zusätzlich:
- „Schritt 1 von 3“: PROVIDER ist 1, alle Formulare und die Prüfung sind 2, FETCH ist 3.
- Ab 840 dp Breite steht die manuelle Einrichtung auf einer Seite: Zugang links, Server rechts. Darunter eine Spalte, höchstens 560 dp breit.
- Vorlagen mit App-Passwort zeigen den Hinweis und einen Link zur Seite des Anbieters, bei POP3 auch den Link zum Einschalten.
- Passwortfeld mit Auge zum Anzeigen, ohne Vorschläge der Tastatur, mit Ausfüllhilfe für Passwort-Manager.
- Anbieter bekommen einen Kreis mit Anfangsbuchstaben in der Farbe der Vorlage, keine Marken-Logos.

- [ ] Fehlschlagende Tests schreiben:
  - `welcomeOnlyWithoutAccounts`; `sixProvidersAndManual` in der Reihenfolge der Vorlagen, Proton fehlt.
  - `googleWithoutPlay`: → gleich das Formular für das App-Passwort mit Erklärung; mit Play-Diensten der Knopf und darunter der Weg zum App-Passwort.
  - `manualImap` und `manualPop3`: Felder, Hinweise und Knopf („Verbinden“ beziehungsweise „Weiter“) wie im Mockup.
  - `pop3WarningVisible`: bei Löschen nach dem Abruf und nach N Tagen steht der Warnkasten sichtbar darunter, auch bei 400 dp und Schrift 200 %.
  - `errorAtField`: Meldung über den Feldern, markiertes Feld, Text für TalkBack.
  - `widths`: 400, 700, 1280 dp → alle Knöpfe erreichbar, auch bei offener Tastatur; 1280 → Zugang und Server nebeneinander.
  - `StringsTest`: alle 7 Sprachen haben dieselben Schlüssel und dieselben Platzhalter.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :feature:accounts:testDebugUnitTest --tests '*SetupPagesTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): setup forms`

#### Aufgabe 12: Prüfung, Browser und Einhängen in die App

**Dateien:** Neu: `ACC/{CheckPage,BrowserPage,SetupRoute,ProblemText}.kt`. Ändern: `APP/{MainActivity,MainViewModel}.kt`, `PROTO/ProtoScreen.kt`. Löschen: `PROTO/{AccountForm,AccountFormPane,SignIn}.kt` samt Tests, sobald deren Fälle in Aufgabe 10 und 11 abgedeckt sind. Test (neu): `ProblemTextTest`, `SetupRouteTest`, `MainActivityTest`.

**Liefert:** `@Composable fun SetupRoute(viewModel: SetupViewModel, onClose: () -> Unit)`; `fun SetupResult.problem(preset: ProviderPreset?, kind: AccountKind): Problem?` mit Titel, Text, Serverantwort, markiertem Feld und Link.

Die App zeigt die Einrichtung beim Start ohne Konto und über „Konto hinzufügen“. Bestehende Konten bearbeitet bis Aufgabe 16 niemand neu; ihr Knopf „Bearbeiten“ entfällt so lange, „Neu anmelden“ für Passwort-Konten bleibt über ein einfaches Passwortfeld möglich.

- [ ] Fehlschlagende Tests schreiben:
  - `everyProblemHasAText`: jede Art von `SetupResult`, `ConnectionTrouble`, `MicrosoftTrouble` und `GoogleTrouble` hat einen eigenen verständlichen Text. Eine Nummer steht nur bei `OTHER` und `REFUSED`, klein darunter.
  - `replyVerbatim`: „Antwort des Servers: Authentication failed“, als reiner Text, Links darin sind nicht antippbar.
  - `hintsPerProvider`: abgelehnt bei Fastmail und Apple → App-Passwort; bei GMX und WEB.DE mit POP3 → erst einschalten, mit Link.
  - `adminConsent`: → „Dein Unternehmen muss Prudii erst freigeben. Bitte wende dich an den Administrator.“
  - `browserCancelled`: Rückkehr ohne Anmeldung → „Anmeldung nicht abgeschlossen“, „Browser erneut öffnen“ und der Hinweis auf die Freigabe durch den Administrator; keine Fehlernummer. Erneutes Öffnen beendet zuerst den alten Versuch.
  - `checkSteps`: vier Zeilen wie im Mockup; „Abbrechen“ geht nur bis zum Speichern; der Bildschirmleser bekommt jeden Schritt angesagt.
  - `smtpAnyway`: Fehler am Ausgang → „Trotzdem einrichten“ und „Erneut versuchen“.
  - `firstStart`: ohne Konto → Willkommen; „Zurück“ dort beendet die App. Mit Konto → Mailliste.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :feature:accounts:testDebugUnitTest --tests '*ProblemTextTest' --tests '*SetupRouteTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): set up accounts in the app`. Teil 5C prüfen lassen, „Stand“ schreiben.

---

### Worker 5D: Abruf, Gerät, Kontoseite

`ART: bau`, Sonnet, medium. Aufgaben 13 bis 16.

#### Aufgabe 13: Abruf, Akku, Samsung

**Dateien:** Neu: `ACC/{FetchChoice,DevicePages}.kt`, Tests `FetchChoiceTest`, `DevicePagesTest`. Ändern: `SYNC/SyncPlanner.kt`, `ACC/{AccountsHost,SetupViewModel}.kt`, `APP/{AccountsBridge,DeviceActions}.kt`.

**Liefert:**
```kotlin
/** How often the account is really fetched now; null: at once (IDLE) or by hand. On top of effectivePace. */
fun currentMinutes(account: AccountSchedule, unrestricted: Boolean): Int?     // SyncPlanner, public
data class DeviceUi(val online: Boolean, val notificationsAllowed: Boolean, val unrestricted: Boolean,
    val samsung: Boolean, val samsungDone: Boolean, val keepAlive: Boolean, val pause: LongRange?)
@Composable fun FetchChoice(kind: AccountKind, mode: SyncMode, minutesNow: Int?, slower: SlowReason?, onMode: (SyncMode) -> Unit)
// AccountsHost gets: setMode(id, mode), setKeepAlive(on), samsungStepDone(), refreshDevice(),
//                    suspend fun askForImap(id: String, activity: Activity): Boolean
```
- NOTIFICATIONS erscheint nur ohne Erlaubnis, BATTERY nur ohne Freigabe und nicht bei „Von Hand“, SAMSUNG nur auf Samsung und nur, wenn noch nicht erledigt. Alles lässt sich überspringen und wird bei weiteren Konten nicht noch einmal gefragt, solange es erledigt ist.
- Samsung zeigt Prudii nicht immer in seiner Liste. Darum steht dort auch: „Fehlt Prudii in der Liste, tippe auf Später. Die Akku-Freigabe wirkt trotzdem.“

- [ ] Fehlschlagende Tests schreiben:
  - `choicesPerKind`: IMAP, Gmail, Outlook → Sofort, Abstände, Von Hand; POP3 → ohne „Sofort“, mit dem Satz, dass IMAP schneller ist. Jede Wahl hat ihre Folge in einem Satz.
  - `suggestion`: „Vorschlag für dieses Konto“ an Sofort beziehungsweise 5 Minuten.
  - `realPace`: ohne Akku-Freigabe „Zurzeit alle 15 Minuten“, Server ohne IDLE „Zurzeit alle 5 Minuten“, Outlook ohne IMAP „Zurzeit alle 2 Minuten“ mit „So geht es“. `currentMinutes` und der Planer liefern für jede Kombination dasselbe.
  - `outlookWithoutImap`: Hinweis mit Weg („Einstellungen → E-Mail → Weiterleitung und IMAP“) und Knopf, der nach dem Recht fragt; „Weiter“ geht immer; danach läuft das Konto über Graph.
  - `pagesOnlyIfNeeded`: alle Kombinationen aus Erlaubnis, Freigabe, Samsung und „Von Hand“.
  - `backFromSettings`: Freigabe erteilt → nächste Seite von selbst; abgelehnt → Seite bleibt, „Nicht jetzt“ geht weiter. Lässt sich die Einstellungsseite nicht öffnen → Meldung mit dem Weg in Worten.
  - `notificationsDeniedTwice`: Android fragt nicht mehr → der Knopf öffnet die Einstellungen.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :feature:accounts:testDebugUnitTest --tests '*FetchChoiceTest' --tests '*DevicePagesTest' :core:sync:testDebugUnitTest --tests '*SyncPlannerTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): fetch choice and device steps`

#### Aufgabe 14: Kontoliste und Kontoseite

**Dateien:** Neu: `ACC/{AccountsPage,AccountPage,AccountsViewModel}.kt`, Tests `AccountsPageTest`, `AccountsViewModelTest`. Ändern: `ACC/AccountsHost.kt`, `APP/AccountsBridge.kt`.

**Liefert:**
```kotlin
data class AccountUi(
    val id: String, val title: String, val address: String, val kind: AccountKind, val presetId: String, val color: Int,
    val user: String, val incoming: ServerDraft, val smtp: ServerDraft?, val pop3Rule: Pop3Rule, val appPassword: Boolean,
    val mode: SyncMode, val minutesNow: Int?, val slower: SlowReason?,
    val needsLogin: Boolean, val loginSince: Long?, val fetching: Boolean, val failing: Boolean,
)
// AccountsHost gets: setLook(id, displayName, color), setPop3Rule(id, rule), fetch(id), remove(id),
//                    suspend fun waitingActions(id: String): Int
```
Unter 840 dp eine Seite nach der anderen, darüber Liste links und Konto rechts. Unter der Liste stehen „Konto hinzufügen“ und der Bereich „Dieses Gerät“ mit Benachrichtigungen, Akku, Samsung und Dauer-Anzeige; was erledigt ist, bekommt einen Haken. Zeilen für spätere Etappen fehlen, statt ausgegraut zu sein.

- [ ] Fehlschlagende Tests schreiben:
  - `rowsPerKind`: Kontoseite für alle vier Arten; „Mails auf dem Server“ nur bei POP3, „Server-Einstellungen“ nicht bei Anmeldung über Google oder Microsoft.
  - `nameAndColor`: ändern → Mailliste zeigt beides sofort; Name leer → Adresse; 60 Zeichen und zwei gleiche Namen brechen nichts.
  - `removeAsks`: Nachfrage mit Kontonamen; bei POP3 der Text aus dem Mockup; bei 3 wartenden Aktionen steht dabei, dass sie verloren gehen. Danach ist das Konto weg, die anderen sind unverändert.
  - `removeLast`: letztes Konto entfernt → Willkommen.
  - `removeWhileFetching`: Abruf läuft → er endet, keine Mail taucht danach wieder auf.
  - `ruleSharper`: POP3-Regel auf Löschen gestellt → Warnung, dass sie auch für schon geholte Mails gilt, vor dem Speichern.
  - `accountVanishes`: Das offene Konto verschwindet → zurück zur Liste, kein Absturz.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :feature:accounts:testDebugUnitTest --tests '*Accounts*Test'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): account pages`

#### Aufgabe 15: Neu anmelden und Server ändern

**Dateien:** Neu: `ACC/{SignInAgainPage,ServerSettingsPage}.kt`, Test `SignInAgainTest`. Ändern: `KONTO/AccountSetup.kt`, `ACC/{AccountsHost,AccountsViewModel}.kt`, `APP/AccountsBridge.kt`. Test: `AccountSetupTest`.

**Liefert:**
```kotlin
// AccountsHost gets:
suspend fun signInAgain(id: String, password: String): SetupResult
suspend fun googleAgain(id: String, email: String, token: String): SetupResult
suspend fun microsoftAgain(id: String, login: MicrosoftLogin): SetupResult
/** An empty [password] keeps the stored one; refused if a host changed. */
suspend fun changeServers(id: String, user: String, incoming: ServerDraft, smtp: ServerDraft?, password: String, smtpAnyway: Boolean): SetupResult
```
Auch hier gilt: erst prüfen, dann speichern. Ein Fehler lässt das alte Konto unverändert.

- [ ] Fehlschlagende Tests schreiben:
  - `again`: richtiges Passwort → Pause und Benachrichtigung weg, Abruf startet, Mails und wartende Aktionen noch da. Falsches → ein Versuch, Konto bleibt auf „Anmeldung nötig“, keine zweite Benachrichtigung.
  - `againOtherAccount`: andere Adresse bei Google oder Microsoft gewählt → `OtherAccount`, nichts geändert, die fremde Anmeldung vergessen.
  - `againWhileFetching`: läuft gerade ein Abruf mit dem alten Passwort, zählt dessen Ablehnung nicht mehr.
  - `hostNeedsPassword`: Host von Eingang oder Ausgang geändert, Passwort leer → Feld markiert, keine Verbindung. Nur Port oder Sicherheit geändert → gespeichertes Passwort genügt.
  - `newMailbox`: IMAP-Host oder Benutzername geändert → Hinweis, dass die Mails neu geladen werden; mit wartenden Aktionen eine Nachfrage mit Anzahl. POP3 → Mails bleiben, Hinweis auf doppelte.
  - `onlySmtp`: nur der Ausgang geändert → kein neuer Abruf, `lastRunAt` und Mails unverändert.
  - `oldAccountWithoutSmtp`: Konto aus der Test-App ohne Ausgang → Zeile „Postausgang fehlt“, lässt sich nachtragen, der Abruf läuft auch ohne.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :app:testDebugUnitTest --tests '*AccountSetupTest' :feature:accounts:testDebugUnitTest --tests '*SignInAgainTest'`
- [ ] Umsetzen. Tests grün, Prüfung grün. Commit: `feat(android): sign in again and change servers`

#### Aufgabe 16: Alten Bildschirm ablösen

**Dateien:** Neu: `ACC/AccountsRoute.kt`, `PROTO/DiagnosticsPane.kt`. Ändern: `APP/{MainActivity,MainViewModel,InboxBridge}.kt`, `android/app/src/main/res/values/strings.xml`. Löschen: `PROTO/ProtoScreen.kt` samt Test und unbenutzten Texten. Test: `InboxBridgeTest`, `MainActivityTest`.

- `InboxBridge.signInAgain(id)` öffnet direkt „Neu anmelden“ für dieses Konto, `fixPause()` den Bereich „Dieses Gerät“, `openAccounts()` die Liste. Dasselbe Ziel nutzt das Tippen auf die Benachrichtigung.
- `DiagnosticsPane` (Messprotokoll teilen) gibt es nur im Debug-Build und nur auf Deutsch. Die Abnahme über 24 h braucht sie.

- [ ] Fehlschlagende Tests schreiben:
  - `threeWaysIn`: Band, Seitenleiste und Benachrichtigung führen zum richtigen Ziel; „Zurück“ geht zur Mailliste an derselben Stelle.
  - `rotationKeepsPage`: offene Kontoseite übersteht Drehung und Neustart des Prozesses.
  - `diagnosticsOnlyInDebug`: im Release-Build nicht erreichbar.
  - `noGermanLeft`: `app/src/main/res/values/strings.xml` enthält nur noch den App-Namen und die Texte der Diagnose.
- [ ] Laufen lassen, erwartet: rot. `./gradlew :app:testDebugUnitTest --tests '*InboxBridgeTest' --tests '*MainActivityTest'`
- [ ] Umsetzen. Tests grün, Prüfung und `./gradlew assembleDebug` grün. Commit: `feat(android): replace the test screen`. Teil 5D prüfen lassen, „Stand“ schreiben.

---

### Worker 5E: Gerätetest ohne echte Konten

`ART: bau`, Sonnet, medium. Aufgaben 17 und 18. Läuft auf dem Rechner mit dem Emulator. Der Emulator ist nur mit `-no-window -gpu swiftshader_indirect` stabil.

#### Aufgabe 17: Test-Postausgang

**Dateien:** Neu: `docs/android/messung/{testsmtp,test_testsmtp}.py`. Ändern: `android/app/src/lokal/kotlin/com/prudii/mail/LocalGraph.kt`, `docs/android/testapp.md`.

**Liefert:** `testsmtp.py` nach dem Muster von `testpop3.py`: nur Standardbibliothek, nur `127.0.0.1`, vorhandenes Test-Zertifikat, `--port`, `--certfile`, `--keyfile`, `--starttls`, `--refuse`. Es nimmt nur Anmeldungen an, keine Mails, und schreibt nie ein Passwort. Die erfundene Microsoft-Anmeldung kann auf Wunsch „abgebrochen“, „Freigabe nötig“ und „kein IMAP-Recht“ liefern, gesteuert über den eingegebenen Kontohinweis oder einen Build-Schalter.

- [ ] Fehlschlagende Tests schreiben: Anmeldung über TLS und STARTTLS, Ablehnung mit 535, `MAIL FROM` wird abgelehnt, jede andere Lauschadresse wird abgelehnt.
- [ ] Laufen lassen, erwartet: rot. `python docs/android/messung/test_testsmtp.py`
- [ ] Umsetzen, Tests grün. Der normale Build enthält die erfundene Anmeldung weiter nicht (Prüfung wie in `etappe-4.md`, Aufgabe 14). Commit: `test(android): local smtp server`

#### Aufgabe 18: Gerätetest

**Dateien:** Ändern: `docs/android/{testapp,plan}.md`. Bilder nach `.superpowers/sdd/etappe-5/geraet/` (nicht im Repo).

Nur `com.prudii.mail.debug.lokal`, alle Server nur über `adb reverse`.

- [x] **Update:** Lokal-App vom Stand `c20bef9` mit je einem IMAP-, POP3- und Outlook-Konto, Mails und einer wartenden Aktion. Neue APK mit `adb install -r` darüber → alles noch da, kein Konto verlangt eine Anmeldung. **Erledigt auf dem Emulator.**
- [ ] **Einrichten:** IMAP, POP3 und Outlook von der Willkommen-Seite bis zur Mailliste. Gmail geht ohne Google-Konto nicht: Hier nur den Weg ohne Play-Dienste auf einem Abbild ohne Google prüfen, bis zur Prüfung am Server.
- [ ] **Fehler:** falsches Passwort (am Server genau ein Versuch), falscher Host, Flugmodus, falsches Zertifikat, POP3-Postfach gesperrt, Postausgang abgelehnt, Microsoft abgebrochen und Freigabe nötig.
- [ ] **Unterbrechen:** drehen, App wechseln und Prozess beenden (`adb shell am kill`) auf jeder Seite, auch während der Prüfung → kein halbes und kein doppeltes Konto.
- [ ] **Passwort am Server ändern** → eine Benachrichtigung, danach keine Verbindung mehr; Tippen → neu anmelden → läuft weiter.
- [ ] **Keystore auf API 29 und 30:** `./gradlew :core:data:connectedDebugAndroidTest` auf je einem Emulator mit API 29 und 30.
- [ ] **Löschen:** Konto während des Abrufs entfernen → keine Reste in Datenbank und Dateien.
- [ ] **Ansichten:** alle Seiten hell und dunkel, bei 400, 700 und 1280 dp, quer, mit Schrift 200 % und in Deutsch, Englisch und Russisch. Bilder ablegen und ansehen.
- [ ] App-Fehler: erst ein roter Test, dann die Korrektur, eigener Commit `fix(android): …`.
- [ ] Zum Schluss `adb uninstall com.prudii.mail.debug.lokal`. Prüfung und `./gradlew assembleDebug` grün. In `testapp.md` steht die Anleitung für die Abnahme mit echten Konten. Commit: `test(android): stage 5 on a device`. „Stand“ schreiben.

**Abnahme der Etappe:** alle Tests grün, Aufgabe 18 ohne offenen Fehler. Die Einrichtung mit echten Konten und die 24 h „Sofort“ bleiben als offen vermerkt, bis der Besitzer sie gemacht hat.

---

### 7.6 Offene Fragen an den Besitzer

Keine hält den Bau auf. Ohne Antwort gilt die Vorgabe.

1. **Postausgang:** Soll ein Konto auch dann eingerichtet werden, wenn nur der Postausgang nicht antwortet? Vorgabe: ja, mit deutlicher Meldung und eigenem Knopf.
2. **Farben:** Sollen neue Konten eine freie Farbe bekommen oder die Farbe des Anbieters wie am PC? Vorgabe: eine freie Farbe.
3. **„Nur im WLAN“:** Das Mockup zeigt diesen Schalter beim Abruf. Vorgabe: Er kommt mit den Einstellungen in Etappe 6.
4. **Google-Projekt:** Steht es auf „In production“? Bei „Testing“ läuft die Anmeldung nach 7 Tagen ab. Der Lauf über 24 h geht trotzdem. Vorgabe: weiterbauen, vor der Abnahme klären.
5. **Firmenkonten bei Microsoft:** Vorgabe wie in Abschnitt 6: nicht nötig. Die App erklärt nur, dass eine Freigabe fehlt.

### 7.7 Stand Etappe 5

**23.12.2026, geplant.** Grundlage ist `c20bef9` (Etappen 1 bis 4 auf `main`). Gebaut ist nichts, der nächste Schritt ist Worker 5A, Aufgabe 1.

**Worker 5A fertig (Aufgaben 1 bis 4), nur lokal, nicht gepusht.** Commits: `395f600` und `55c71a4` (1), `518b88b` (2), `2339576` (3), `fafa500` (4), `a7b3ae2` (Fixes aus der Prüfung). `./gradlew testDebugUnitTest lintDebug` ist grün. Unabhängige Prüfung ohne wichtige Funde; die zwei kleinen sind behoben. 

**Worker 5B fertig (Aufgaben 5 bis 8), nur lokal, nicht gepusht.** Commits: `28f1c38` (5), `3bd75ca` (6), `7fb0a94` (7), `918cc7c` (8), `6ac50c6` (Test `oneAttempt`, aus der Prüfung). `./gradlew testDebugUnitTest lintDebug` ist grün. Unabhängige Prüfung: der einzige wichtige Fund (fehlender `oneAttempt`) ist behoben. 
**Worker 5C fertig (Aufgaben 9 bis 12), nur lokal, nicht gepusht.** Commits: `bff7883` (9), `ac5782f` (10), `c9db6b2` (11), `9022cbd` (12), `d3f3600` (Fixes aus der Prüfung: Microsoft-Abbruch beim Speichern, `FLAG_SECURE` auf Passwort-Seiten, Offline während der Prüfung). `./gradlew testDebugUnitTest lintDebug` (und `assembleDebug` bei 12) grün. **Nächster Schritt: Worker 5D, Aufgabe 13.**

**Worker 5D fertig (Aufgaben 13 bis 16), nur lokal, nicht gepusht.** Commits: `e21a622` und `e0ad4e9` (13), `d7e795d` (14), `8ffec04` (15), `61f624a` (16). `./gradlew testDebugUnitTest lintDebug assembleDebug` grün. Unabhängige Prüfung (nur Lesen): keine wichtigen Funde. **Nächster Schritt: Worker 5E, Aufgabe 17.**

**Worker 5E fertig (Aufgaben 17 und 18), Gerätetest nur zum Teil.** Commits: `73db033` (17, `testsmtp.py`; die Microsoft-Fehlerfälle in `LocalGraph.kt` fehlen), `bb2c6e9` (Fix: schwarze Texte im dunklen Design auf den Einrichtungs- und Kontoseiten, Test `DarkTextTest`), dazu der Commit mit diesem Stand. Lokale Prüfung grün. Auf dem Emulator (Tablet, API 36) geprüft: Outlook und POP3 bis zur Mailliste, Fehlerfälle (Passwort, Port, Flugmodus, Zertifikat, POP3 gesperrt, Postausgang abgelehnt), Drehen und `am kill`, Löschen während des Abrufs ohne Reste, `install -r` über die laufende App, Stichproben dunkel/200 %/de-en-ru/quer. **Offen:** IMAP (kein Server da), Update ab `c20bef9`, Gmail, Keystore API 29/30 (Images fehlen), Passwortwechsel-Benachrichtigung, „genau ein Versuch“, Outlook „abgebrochen“/„Freigabe nötig“, alle Seiten bei 400/700/1280 dp. **Beobachtet, nicht behoben:** Kontoseite zeigt in Englisch noch deutsche Texte („Protokoll teilen“); Home und Neustart während der Prüfung beendet die Einrichtung ohne Konto, Formularinhalt weg. Protokoll: `.superpowers/sdd/etappe-5/geraet/ergebnis.md` (lokal). Die Abnahme mit echten Konten und die 24 h „Sofort“ bleiben beim Besitzer.

Hinweise für 5E und später:
- `AccountsRoute` liegt in `ACC/AccountsPage.kt:60` (kein eigenes File), hat den Parameter `footer` für die Diagnose. `PROTO/DiagnosticsPane.kt` (`diagnosticsFooter`) nur bei `BuildConfig.DIAGNOSTICS` (Debug an). Gelöscht: `ProtoScreen`, `ReloginPane`, `SignIn` samt Tests.
- `fixPause()` öffnet die Kontoliste, „Dieses Gerät“ liegt unten darauf (keine eigene Seite). `signInAgain(id)` und die Benachrichtigung öffnen „Neu anmelden“ direkt, unbekannte ID landet in der Liste.
- Die Tests der Aufgaben 13 bis 16 waren meist nur als Kompilierfehler rot. Die Dialoge von Android (Benachrichtigung, Akku) sind nur über Fakes geprüft, nicht auf einem Gerät (Aufgabe 18). Benachrichtigungsseite nur bei Standard-Schriftgröße getestet.
- `SetupRoute` schließt erst bei `finished`. `signInAgain` prüft nur den Eingang.
- Kleine Punkte aus der Prüfung: `changeServers` verlangt auch bei geändertem Benutzernamen ein Passwort (strenger als Entscheidung 5, bei IMAP gewollt); `AccountsBridge.accounts` kann `minutesNow` nach reiner Änderung der Akku-Freigabe bis `refreshDevice()` veraltet zeigen (nicht verifiziert); `changeServers` ohne Postausgang bei vorhandenem altem zeigt ein Fehlerfeld ohne Test (`AccountsViewModel.kt:447`).
- Die Zuordnung der Google-Codes und Samsungs Liste (Prudii fehlt) bleiben für den Gerätetest offen.

Hinweise für 5D und später:
- Typen (`AccountDraft`, `SetupResult`, `AccountsHost`, `AccountUi`, `DeviceUi`) liegen in `feature/accounts`; `AccountSetup` (`KONTO`) und `AccountsBridge` in der App. `AccountUi.minutesNow` ist in der Bridge noch `null`, `color` fällt auf die erste Farbe (Aufgabe 13/14). `AppSync` hat den neuen Parameter `smtpClient`.
- `SetupRoute` schließt sich auf der Seite FETCH selbst, bis Aufgabe 13 FETCH, NOTIFICATIONS, BATTERY, SAMSUNG baut. `SetupViewModel.next(wide)` und `switchToAppPassword()` gibt es.
- Der alte Konto-Bildschirm (`PROTO/ProtoScreen`, `SignIn.kt`, `ReloginPane.kt`) bleibt bis Aufgabe 16. `ReloginPane` speichert ohne vorherige Prüfung und hat keinen Test (Aufgabe 15 ersetzt es).
- `addGoogle` prüft den Postausgang nicht. `nextColor()` kennt nur gespeicherte Farben. IMAP mit STARTTLS folgt Port 143.
- Offen/klein: Test für „Passwort wird bei neuem Servernamen geleert“ fehlt; `SERVERS` ohne eigenen `FLAG_SECURE`-Test; Rückweg nach Prozess-Tod ohne WELCOME; Übersetzungen es/fr/pt/ru/zh nicht von Muttersprachlern geprüft; ob `AccountLogins.undoAdd` die Microsoft-Anmeldung vergisst, ist nicht geprüft.
- Die Tests der Aufgaben 9 bis 12 waren nur als Kompilierfehler rot (Aufgabe 9 gar nicht).

Hinweise für 5C und später:
- `AccountCheck(imap, pop3, smtp)` mit `incoming(ImapConfig|Pop3Config)` und `outgoing(SmtpConfig)`, Ergebnis `CheckResult` (`Ok`, `LoginRefused(reply)`, `Locked`, `TryLater`, `NoUidl`, `Failed(trouble)`). `MailboxCheck.outlook/gmail` liefert `MailboxResult`. Alle in `MAIL/check`, `SocketSmtpClient` in `MAIL/smtp`.
- `ConnectionTrouble.HOST_NOT_FOUND` ist neu. `forFetch()` bildet es im normalen Abruf auf `UNREACHABLE` ab. Die Bildschirme der Einrichtung (Aufgabe 9 ff.) sollen es getrennt zeigen, und „Keine Internetverbindung“ von „Server nicht gefunden“ unterscheiden.
- `MicrosoftTrouble.ADMIN_CONSENT/OFFLINE`, `GoogleTrouble {CANCELLED, OFFLINE, NOT_ALLOWED, OTHER}` (`GoogleAuthException.trouble`). Die Zuordnung der Google-Codes ist eine Annahme (16 und 12501 → CANCELLED, 7 und 15 → OFFLINE, 3 → NOT_ALLOWED): bei Gelegenheit gegen ein Gerät prüfen.
- Microsoft-Codes: `AADSTS65001` und `AADSTS90094` sind in Microsofts Doku belegt. `AADSTS90095` nur aus einer Drittquelle. `MicrosoftAuth.token()` liefert bei `ADMIN_CONSENT` `NeedsLogin`.
- Login-Benachrichtigung: `LoginNotifier` steht in `SYNC/SyncNotifications.kt`, `SyncPauseStore(context, clock, onLogin)`, ein gemeinsamer Store in `AppSync` und `SyncCore`. `EXTRA_OPEN_ACCOUNT` in `MainActivity` öffnet bisher die Kontoliste (`screens.openAccounts()`); wenn Aufgabe 14 die Kontoseite bringt, soll es dorthin springen.
- Tests mit `ScriptedImapServer`/`ScriptedPop3Server`/`ScriptedSmtpServer` brauchen `@RunWith(RobolectricTestRunner)`, sonst werden andere GreenMail-Tests rot (zwei Kopien von `TestTls`). `ScriptedImapServer` und `TestTls` liegen jetzt zusätzlich als `testFixtures` in `core/mail`.
- Bekannte kleine Punkte: SMTP 530/538 gelten als `LoginRefused`, auch wenn nur Verschlüsselung fehlt. Der Test `cancel` deckt SMTP nicht ab. `hostNotFound` löst `unknown.example.test` auf und wäre bei einem umleitenden DNS rot.

Hinweise für 5B und später:
- `MailAccountStore.KNOWN_PRESETS` enthält die echten IDs aus `ProviderPresets` plus `custom`. `putServer` hat optional `address` und `presetId`.
- `AccountLogins.add(account, password)` hat noch keinen Aufrufer (kommt mit Aufgabe 9 bis 12). Dazu `dropSecrets`, `finished`, `MailAccountStore.readable`, `AppSync.deleteNow`, `Pop3MailDao.deleteAll`. `PrudiiApp.onCreate` ruft `AppSync.finishLeftovers` per `runBlocking`.
- Es stehen noch Platzhalter-Importe (`com.prudii.mail.account.*`, `com.prudii.mail.proto.*`) in `AppSync`, `AccountForm`, `SignIn` und einigen Tests. Bei Gelegenheit durch einzelne Importe ersetzen.
- Bekannte Grenze: Ändern sich die Markierungen `unfinished`, ersetzt das eine beschädigte Liste. Scheitert `secrets.delete` nach `putServer` bei Gmail-Anmeldung, bleibt ein altes Passwort als Rest.
- Beim Anlegen/Löschen sind die Absturz-Tests nur als Kompilierfehler „rot“ gewesen, nicht als Verhaltensfehler.

**Aus Etappe 4 hier aufgenommen:** Kontobildschirm nur auf Deutsch (Aufgaben 11 und 16); Reste nach einem Absturz beim Löschen und Zeilen in `pop3_mails` nach `resetAccount` (4); Microsoft-Ergebnis geht beim Neuaufbau der Activity verloren und zweite Google-Zustimmung wird still übergangen (10); ohne Netz steht dort „abgelehnt“ (7 und 9); Freigabe durch den Administrator (7 und 12); Prudii fehlt in Samsungs Liste (13); Keystore auf API 29 und 30 (18).

**Nicht geprüft, beim Bauen klären:**
- Welche Fehlernummern Microsoft bei fehlender Freigabe wirklich an die App gibt (Aufgabe 7).
- Wie Graph auf ein Microsoft-Konto ohne Postfach antwortet (Aufgabe 7). Bis dahin gelten Ablehnung und 404 als „kein Postfach“.
- Warum Samsung Prudii nicht immer auflistet (Aufgabe 13).

---

## 8. Bauplan Etappe 6: Lesen und Benachrichtigungen

> **Für Worker:** PFLICHT: Skill `superpowers:subagent-driven-development`, eine Aufgabe nach der anderen, je Aufgabe ein frischer Teil-Agent. Haken (`- [ ]`) zeigen den Stand. Lies nur 8.1 bis 8.5, deinen Worker-Abschnitt und den „Stand Etappe 6“ (8.7). Der Rest dieser Datei ist nicht nötig.

**Ziel:** Mails aller vier Kontoarten lassen sich auf Handy und Tablet richtig lesen, finden und aus der Benachrichtigung heraus erledigen.

**Aufbau:** Die Datenbank bekommt die Angaben, die heute beim Abruf wegfallen (Schema 4). Ein neues Modul `core/rules` enthält reine Regeln ohne Android: HTML säubern, Tracker, Betrug, Links. `feature/reader` zeigt die Mail, `feature/settings` die Einstellungen. `MailNotifier` meldet neue Mails aus dem normalen Abruf heraus.

**Sync ohne Push:** Es kommt kein Push-Dienst dazu. Neue Mails erfährt die App nur über „Sofort“ (IMAP IDLE), den Abruf in Abständen oder von Hand, so wie seit Etappe 1 und 2.

**Technik:** Neu ist nur jsoup 1.24.1, sonst wie Etappe 5.

**Grundlage:** „Etappe 6“ in Abschnitt 4, die Regeln in 4.3, das Tablet in 4.5 und `docs/android/mockups.html`: Mail lesen Zeile 339-355, Suche 372-377, Einstellungen 404-412, Konto 413-440 (Benachrichtigungen, Wischen, Privatsphäre, Meldung in der Leiste, Sperrbildschirm), Tablet 441-473.

### 8.1 Was der Besitzer liefert

**Zum Bauen und Prüfen nichts.** Die Fragen in 8.6 haben Vorgaben.

| Worker | Aufgaben | Ergebnis |
|---|---|---|
| **6A** Daten | 1 bis 4 | Schema 4, alle vier Kontoarten liefern die fehlenden Angaben |
| **6B** Regeln | 5 bis 7 | `core/rules`, gleich geprüft wie am PC |
| **6C** Inhalte und Leser | 8 bis 12 | HTML-Mails, Bilder, Anhänge, Unterhaltungen |
| **6D** Benachrichtigungen | 13 bis 15 | Meldungen mit Knöpfen, je Konto |
| **6E** Suche und Einstellungen | 16 bis 19 | Suche, „Nur im WLAN“, Darstellung, Wischen |
| **6F** Gerätetest | 20 und 21 | Lauf im Emulator, 50.000 Mails |

**Für die Abnahme:** Der Besitzer nutzt die App einige Tage mit je einem echten Konto jeder Art auf Handy und Tablet.

### 8.2 Regeln für alle Aufgaben

- Pfade: `DATA` = `android/core/data/src/main/kotlin/com/prudii/mail/data`, `MAIL` = `android/core/mail/src/main/kotlin/com/prudii/mail/mail`, `SYNC` = `android/core/sync/src/main/kotlin/com/prudii/mail/sync`, `APP` = `android/app/src/main/kotlin/com/prudii/mail`, `INBOX` = `android/feature/inbox/src/main/kotlin/com/prudii/mail/inbox`, `ACC` = `android/feature/accounts/src/main/kotlin/com/prudii/mail/accounts`. Neu: `RULES` = `android/core/rules/src/main/kotlin/com/prudii/mail/rules`, `READ` = `android/feature/reader/src/main/kotlin/com/prudii/mail/reader`, `SET` = `android/feature/settings/src/main/kotlin/com/prudii/mail/settings`. Tests liegen im gleichen Paket unter `src/test`.
- **Vorhandene Konten und Mails werden nie gelöscht.** App-ID, Signatur, Keystore-Schlüssel und die Namen aller Einstellungsdateien bleiben. Nie `adb uninstall`, `pm clear` oder „Daten löschen“ bei `com.prudii.mail.debug`. Nur `com.prudii.mail.debug.lokal` darf entfernt werden.
- Datenbank: Schema 4 entsteht **einmal**, in Aufgabe 1. Nie `fallbackToDestructiveMigration`. Bei POP3 kann eine Mail nur auf diesem Gerät liegen.
- Zugangsdaten, Adressen, Betreffs, Dateinamen, Links, Suchwörter und Mailinhalte stehen nie in Logs, Ausnahmetexten oder Einstellungen (Ausnahme: letzte Suchen, Aufgabe 16). `toString()` neuer Klassen mit solchen Werten gibt `…(redacted)` zurück. Neue Log-Wörter kommen in `SyncWord.all`.
- Eine Mail ist fremder Inhalt: Kein Skript läuft, und ohne Erlaubnis geht keine Anfrage an fremde Server.
- Das Repo ist öffentlich: keine Adressen, keine Kontodaten, keine Beschreibung von Sicherheitsschwächen, auch nicht in Commits oder im „Stand“. Solche Befunde gehen nur an den Koordinator. In Tests nur `example.test` (in `test-fixtures/scam/` zusätzlich die Markennamen aus `brands.rs`).
- Texte in 7 Sprachen (`values` = en, `values-de/-es/-fr/-pt/-ru/-zh`). Deutsche Texte stehen in den Mockups, Begriffe in `src/locales/*.json`.
- Jeder neue Bildschirm wird bei 400, 700, 1000 und 1280 dp, mit Schriftgröße 200 % und im dunklen Design getestet (Vorlagen: `LayoutTest`, `StringsTest`, `DarkTextTest`). Jede Fläche zum Tippen hat einen Namen für TalkBack.
- Versionen nur in `android/gradle/libs.versions.toml`. Neue Module nach dem Muster `android/feature/inbox/build.gradle.kts`.
- Tests mit `ScriptedImapServer` oder `ScriptedPop3Server` brauchen `@RunWith(RobolectricTestRunner::class)`.
- Test zuerst. Jeder neue Test war einmal rot, möglichst als falsches Verhalten und nicht nur als Kompilierfehler. **Prüfung** am Ende jeder Aufgabe, in `android/`: `./gradlew testDebugUnitTest lintDebug`, erwartet `BUILD SUCCESSFUL`.
- Mindestens ein lokaler Commit je Aufgabe. **Kein Push.**
- Modell: Sonnet, medium, für alle Aufgaben. Bleibt Aufgabe 9 (WebView) stecken, darf der Koordinator dafür Opus nehmen (`OPUS-GRUND: schwierige Fehlersuche`).

### 8.3 Was schon geklärt ist

Stand `bd857db`. Nicht noch einmal suchen.

- **Module heute:** `app`, `core/{sync,mail,data,ui}`, `feature/{inbox,accounts}`. Hilt, Navigation3, DataStore, WebKit und jsoup sind nicht eingebunden.
- **HTML ist da, wird aber nicht gezeigt:** `mail_bodies.html` ist bei allen Arten gefüllt (je Teil höchstens 512 KB). `MailTextScreen` in `INBOX/MailLayout.kt` zeigt nur Text.
- **Es fehlen je Mail:** Bezug auf andere Mails, Antwortadresse, Kopfzeilen für die Betrugsprüfung und die Fundstelle der Anhänge. `AttachmentInfo` kennt nur Name und Größe (JSON `n`, `b`).
- **Zerlegen:** IMAP `MAIL/imap/MailParts.kt` (`layoutOf`) und `ImapMailbox.kt:201` (`fetchHeads`), POP3 `MAIL/pop3/RawMail.kt` (`parseRawMail`, `walk`), Outlook `MAIL/graph/GraphClient.kt:268` (`parseMail`) und `:313` (`attachments`, nur Name und Größe). Der PC fragt `conversationId` und `internetMessageHeaders` bei Graph in derselben Liste ab (`src-tauri/src/outlook/sync.rs:278`).
- **POP3-Quelle:** Die ganze Mail liegt als Datei auf dem Gerät (`Pop3Files.file(accountId, name)`, Name in `pop3_mails.source`).
- **Neue Mails sind heute nur eine Zahl.** Outlook und POP3 markieren sie in der Datenbank (`unannounced`), `MailStore.takeUnannounced` zählt und löscht die Marke. IMAP und Gmail zählen nur im Speicher (`ImapSyncer.kt:137`), nach einem Abbruch ist die Zahl weg.
- **Aktionen:** `SYNC/MailActions.kt` reiht alles in `pending_ops` ein, das wirkt offline und bei allen Arten. `move` geht nur nach Rolle, nicht zu einem bestimmten Ordner. Bei POP3 bleiben Verschieben und Archiv auf dem Gerät.
- **Anzeige mit wartenden Aktionen:** Die SQL-Bausteine `READ_M`, `STAR_M` und `VISIBLE_M` in `MailDao` rechnen sie ein. Jede neue Abfrage benutzt sie.
- **Volltext:** `mail_fts` (FTS4, `unicode61`) hat `subject`, `sender`, `text` und hängt an `mail_bodies`. Abgefragt wird sie noch nirgends.
- **Muster für Meldungen:** `LoginNotifier` in `SYNC/SyncNotifications.kt`. IDs 1 bis 3 und die Kanäle `sync`, `instant`, `login` sind vergeben.
- **Mail öffnen:** `InboxViewModel.openMail(id)` gibt es und übersteht einen Neustart. `MainActivity` kennt bisher nur `EXTRA_OPEN_ACCOUNT`.
- **Ansichten:** `MailLayout.kt` hat Zwei-Spalten-Ansicht ab 800 dp, Leiste ab 1000 dp quer und die Zurück-Taste. Das bleibt so.
- **Datei teilen:** `FileProvider` mit der Kennung `${applicationId}.export` und `@xml/export_paths`.
- **Vorlagen am PC:** Säubern `src/lib/sanitize.ts`, Tracker `src/lib/trackerScan.ts` und `trackerDomains.json`, Links `src/lib/{linkChecker,linkMismatch,trackingParams}.ts`, Betrug `src-tauri/src/scam/` und `src-tauri/src/categorize/signals.rs`.

### 8.4 Entscheidungen

1. **Kein Hilt und kein Navigation3.** Die Verdrahtung in `AppSync` und der Bildschirmwechsel in `MainActivity` funktionieren und überstehen einen Neustart. Ein Umbau brächte dem Nutzer nichts. `APP/MailNavigation.kt` ersetzt nur die einzelnen Schalter durch einen gespeicherten Stapel. Das ersetzt die Angabe in 4.1.
2. **Einstellungen** liegen weiter in `SharedPreferences`, neu ist nur `app-settings`. Kein DataStore.
3. **Die Liste zeigt einzelne Mails.** Unterhaltungen gibt es im Leser: ältere Mails zugeklappt, die geöffnete offen (Mockup Zeile 346). Zusammengefasste Zeilen in der Liste würden das Blättern bei 50.000 Mails bremsen.
4. **Unterhaltung** gilt je Konto. Schlüssel: Kennung des Servers (Outlook `conversationId`, Gmail `X-GM-THRID`), sonst der Bezug aus `References` und `In-Reply-To`. Der Betreff zählt nie.
5. **HTML-Mails** laufen in einer WebView ohne JavaScript. Das Netz ist gesperrt, die App beantwortet jede Anfrage selbst.
6. **Externe Bilder** sind aus, je Mail („Externe Bilder laden“) oder je Konto einschaltbar. Die App lädt sie dann selbst: nur HTTPS, ohne Cookies und Absenderangabe. **Tracker bleiben immer blockiert.**
7. **HTML-Mails haben immer hellen Grund**, auch im dunklen Design. Sonst sind Farben des Absenders oft nicht lesbar. Reine Textmails folgen dem Design.
8. **Betrugsprüfung** läuft nach dem Abruf für den Posteingang und wird gespeichert, wie am PC. Der Test vergleicht Kotlin und Rust mit denselben Dateien.
9. **Anhänge** lädt die App erst beim Antippen. Sie liegen im Zwischenspeicher (höchstens 200 MB, die ältesten gehen zuerst).
10. **Benachrichtigung:** erst zeigen, dann die Marke löschen. Nach einem Absturz dazwischen ersetzt die zweite Meldung die erste, statt doppelt zu stehen. Jede Meldung trägt die Mail-ID als Kennung.
11. **Der erste Abruf und nachgeladene ältere Mails melden nichts.** Ist die App offen, meldet sie ebenfalls nichts.
12. **Ein Kanal je Konto.** Ton und Vibration regelt Android dort, den Schalter an/aus hat die App.
13. **Sperrbildschirm:** Vorgabe ist nur „Neue Mail“.
14. **„Nur im WLAN“** gilt je Konto für den Abruf von selbst. WLAN heißt WLAN oder Kabel. „Jetzt abrufen“ und eigene Aktionen gehen immer.
15. **Suche** durchsucht, was auf dem Gerät liegt, und sagt das dazu.
16. **Nicht hier:** Suche auf dem Server, neuer Ordner, Papierkorb leeren (siehe 8.6), Schreiben, Antworten und Signatur (7), Übernahme vom PC (8). Knöpfe für Antworten erscheinen erst in Etappe 7.

#### Worauf Prüfer besonders achten

1. **Update der App mit vielen Mails:** Alte Mails bleiben vollständig, auch POP3. Fehlende Angaben holt die App beim Öffnen nach (Aufgaben 1 und 8).
2. **Kaputte oder riesige HTML-Mail, fehlende oder abgestürzte WebView:** Der Text ist lesbar, die App läuft weiter (Aufgaben 6 und 9).
3. **Abruf bricht mitten drin ab:** Neue Mails werden später genau einmal gemeldet (Aufgaben 4 und 13).
4. **Meldung angetippt, die Mail ist inzwischen verschoben oder gelöscht, oder das Konto ist weg:** Der Posteingang öffnet sich, kein leerer Leser, kein Absturz (Aufgabe 14).
5. **Suche mit Sonderzeichen** (`"`, `*`, `-`, `OR`, Umlaute, chinesische Zeichen): kein Absturz, sinnvolle Treffer (Aufgabe 16).

### 8.5 Ablauf, Push und PR

- Die Worker 6A bis 6F arbeiten **nacheinander** auf `sLuCHaa/android-etappe6`. Ein Branch, ein PR. Die Übergabe läuft über lokale Commits und 8.7. Je Worker ist es ein frischer Worker mit `ART: bau` und `PLAN: docs/android/plan.md`.
- Jeder Worker lässt am Ende seinen Teil von einem frischen Teil-Agenten prüfen und trägt Commits, Abweichungen und offene Punkte in 8.7 ein. Danach `worker_done`.
- Jeder Zwischenstand ist lauffähig. Bis Aufgabe 9 bleibt der alte Text-Leser.
- 6A bis 6E laufen auf jedem Rechner, 6F auf dem mit dem Emulator. Aufgabe 5 braucht dazu Rust. Bei einem Rechnerwechsel gibt der Koordinator vorher einen Push frei.
- Push erst nach 6F, wenn die lokalen Prüfungen grün sind, auch `cargo test` in `src-tauri/`. Danach `gh pr merge --auto --merge` und eine Wache, kein Warten auf die CI.

---

### Worker 6A: Daten

`ART: bau`, Sonnet, medium. Aufgaben 1 bis 4.

#### Aufgabe 1: Schema 4

**Dateien:** Ändern: `DATA/db/{MailEntity,MailDao,AppDatabase}.kt`, der JSON-Umwandler für `AttachmentInfo`, `DATA/MailStore.kt`. Neu: `DATA/ThreadKey.kt`, `android/core/data/schemas/…/4.json` (entsteht beim Bauen). Test: der vorhandene Migrationstest, `MailStoreTest`, `ThreadKeyTest`.

**Liefert:**
```kotlin
data class AttachmentInfo(
    val name: String, val bytes: Long,
    /** IMAP: section. Outlook: attachment id. POP3: index of the leaf part. Null: stored before schema 4. */
    val part: String? = null,
    val mime: String = "application/octet-stream",
    val contentId: String? = null,
    /** IMAP transfer encoding; the other kinds deliver decoded bytes. */
    val encoding: String? = null,
)

// NewMail gets:
val inReplyTo: String? = null, val references: List<String> = emptyList(),
val serverThreadId: String? = null, val replyTo: List<String> = emptyList(),
/** Lower-case names, only those in MAIL_HEADERS, topmost value. */
val headers: Map<String, String> = emptyMap(),
/** Pictures the HTML shows by cid:. Never part of [attachments]. */
val inlineParts: List<AttachmentInfo> = emptyList(),

// MailEntity gets:
val threadKey: String?, val replyTo: List<String>, val headers: Map<String, String>,
val inlineParts: List<AttachmentInfo>,
val complete: Boolean,        // false for rows from before schema 4
val scamLevel: String?,       // null = not checked, else none, caution, warning
val scamReasons: String,      // JSON, "[]"

// DATA/ThreadKey.kt
val MAIL_HEADERS: List<String>
fun threadKey(serverThreadId: String?, references: List<String>, inReplyTo: String?, messageId: String?, known: (String) -> String?): String?
```
`MAIL_HEADERS` sind die Namen aus `SIGNAL_HEADERS` in `signals.rs`, dazu `list-unsubscribe` und `authentication-results`. Werte werden auf 200 Zeichen gekürzt, `authentication-results` auf 4000. Reihenfolge in `threadKey`: Server-Kennung → Schlüssel einer schon gespeicherten Bezugs-Mail (`known`, von der jüngsten zur ältesten) → erster Eintrag aus `references` → `inReplyTo` → `messageId` → `null`. Neuer Index auf (`accountId`, `threadKey`). Die Migration setzt `threadKey = messageId`, `complete = 0`, sonst leere Werte.

- [ ] Fehlschlagende Tests schreiben:
  - `migrate3To4`: Schema 3 mit je einer Mail aller vier Arten, Text, HTML, Anhang, wartender Aktion und `pop3_mails` → alles unverändert, neue Felder wie oben, Volltext findet die Mails noch. Auch der Weg 1 → 4 läuft.
  - `oldAttachmentJson`: `[{"n":"a.pdf","b":3}]` → `part = null`, Name und Größe gleich. Hin und zurück mit allen Feldern → gleich.
  - `threadByReferences`: Antwort kommt vor dem Original → beide mit gleichem Schlüssel. Antwort auf eine alte Mail ohne `references` → Schlüssel der alten Mail.
  - `threadNeverBySubject`: zwei Mails „Re: Termin“ ohne Bezug → verschiedene Schlüssel.
  - `threadPerAccount`: gleiche Message-ID in zwei Konten → `known` liefert nur Treffer desselben Kontos.
  - `partialKeepsDetails`: ein `partial`-Eintrag von Outlook ändert keines der neuen Felder.
- [ ] Rot sehen, umsetzen (`putPage`, `putAccountPage` und der Weg über `Pop3Store` schreiben alle Felder), Prüfung grün. Commit: `feat(android): store threads, headers and parts`

#### Aufgabe 2: IMAP und Gmail liefern die Angaben

**Dateien:** Ändern: `MAIL/imap/{MailParts,ImapMailbox,ImapSession}.kt`. Test: `MailPartsTest`, `ImapMailboxTest`.

**Liefert:** `NewMail` mit allen Feldern aus Aufgabe 1. `layoutOf` trennt `attachments` und `inlineParts`: Ein Bild mit `Content-ID` ohne `disposition=attachment`, auf das das HTML mit `cid:` zeigt, ist eingebettet. Zeigt das HTML nicht darauf, bleibt es ein Anhang.

- [ ] Fehlschlagende Tests schreiben:
  - `headersInOneFetch`: 50 Mails → die Kopfzeilen kommen im selben `UID FETCH` wie Umschlag und Aufbau (`BODY.PEEK[HEADER.FIELDS (…)]`). Keine zusätzliche Anfrage je Mail, keine Mail wird als gelesen markiert.
  - `foldedHeaders`: `References` über drei Zeilen mit Tabulator → drei IDs in richtiger Reihenfolge. Zwei `Authentication-Results` → die oberste.
  - `gmailThread`: `X-GM-EXT-1` → `serverThreadId` aus `X-GM-THRID`. Ohne die Fähigkeit wird das Feld nicht angefragt.
  - `sections`: Mail aus Text, HTML, eingebettetem Bild und PDF → `part` ist `1.2` beziehungsweise `2`, wie der Server sie zählt; das Bild steht nur in `inlineParts`.
  - `brokenHeaders`: unlesbare Kopfzeile → Mail wird gespeichert, das Feld bleibt leer.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): imap threads, headers and parts`

#### Aufgabe 3: Outlook und POP3 liefern die Angaben

**Dateien:** Ändern: `MAIL/graph/GraphClient.kt`, `MAIL/pop3/RawMail.kt`. Test: `GraphClientTest`, `RawMailTest`.

**Liefert:** dasselbe wie Aufgabe 2. Outlook: `MAIL_SELECT` bekommt `conversationId`, `replyTo`, `internetMessageHeaders`; `serverThreadId = conversationId`. Die Anhänge-Abfrage liefert zusätzlich `id`, `contentType`, `isInline` und die Content-ID und läuft auch dann, wenn `hasAttachments` falsch ist, das HTML aber `cid:` enthält. POP3: `part` ist die laufende Nummer des Blattes in `walk`.

- [ ] Fehlschlagende Tests schreiben:
  - `graphHeaders`: Antwort mit `internetMessageHeaders` → `headers`, `references`, `inReplyTo` gefüllt, Namen klein. Feld fehlt → leere Werte, Mail wird gespeichert.
  - `graphInline`: `hasAttachments=false` und `<img src="cid:x">` → ein Eintrag in `inlineParts`, keiner in `attachments`.
  - `graphItemAttachment`: angehängte Mail (`itemAttachment`) → Anhang mit Name, ohne Absturz.
  - `pop3Parts`: dieselbe Beispielmail wie `sections` → gleiche Trennung; der Anhang lässt sich über `part` wiederfinden.
  - `pop3Threads`: `References`, `Reply-To` und `Authentication-Results` gefüllt.
  - `sameMailFourWays`: eine Beispielmail über IMAP, Gmail, Graph und POP3 → gleiche `headers`, `replyTo` und Namen der Anhänge.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): outlook and pop3 threads, headers and parts`

#### Aufgabe 4: Neue Mails einheitlich merken, Verschieben in einen Ordner

**Dateien:** Ändern: `DATA/MailStore.kt`, `DATA/db/MailDao.kt`, `MAIL/imap/ImapSyncer.kt`, `MAIL/graph/GraphSyncer.kt`, `MAIL/pop3/{Pop3Syncer,Pop3Store}.kt`, `SYNC/MailActions.kt`. Test: `ImapSyncerTest`, `GraphSyncerTest`, `Pop3SyncerTest`, `MailActionsTest`.

**Liefert:**
```kotlin
// MailStore; takeUnannounced goes away
suspend fun putPage(folder: FolderEntity, mails: List<NewMail>, announce: Boolean = false): List<Long>
/** Marked, still unread and still in an inbox (waiting actions count), newest first. */
suspend fun unannounced(accountId: String): List<Long>
suspend fun announced(mailIds: List<Long>)

// MailActions
/** Only within one account. */
suspend fun moveTo(mailIds: Set<Long>, folderId: Long): QueueResult
// QueueResult gets: data object OtherAccount
```
`SyncResult.Ok(newMails)` bleibt und ist jetzt bei allen Arten `unannounced(accountId).size`. Die Marke setzt derselbe Schreibvorgang, der die Mail anlegt. Gelöscht wird sie nur über `announced`. Bis Aufgabe 13 ruft `AccountSyncer` das nach jedem gelungenen Abruf auf.

- [ ] Fehlschlagende Tests schreiben:
  - `markedForAllKinds`: je Art zwei neue ungelesene Mails und eine gelesene im Posteingang → `unannounced` hat zwei IDs.
  - `abortKeepsMarks`: IMAP-Abruf bricht nach der ersten Seite ab, der nächste findet nichts Neues → die Mails der ersten Seite sind weiter markiert.
  - `firstFetchIsSilent`, `olderIsSilent`, `reloadIsSilent`: erster Abruf, `loadOlder` und neue `uidValidity` → keine Marke, bei allen Arten, die das kennen.
  - `readElsewhere`: markiert, dann auf dem Server gelesen → nicht mehr in `unannounced`.
  - `moveToFolder`: eigener Ordner bei allen vier Arten → richtiges Ziel in `pending_ops`; bei POP3 bleibt es auf dem Gerät. Zwei Konten → `OtherAccount`, nichts eingereiht. Ziel ist der jetzige Ordner → nichts eingereiht.
- [ ] Rot sehen, umsetzen, Prüfung grün. Unabhängige Prüfung von 6A, 8.7 ergänzen. Commit: `feat(android): remember new mails for all kinds`

---

### Worker 6B: Regeln

`ART: bau`, Sonnet, medium. Aufgaben 5 bis 7. `core/rules` ist reines Kotlin ohne Android.

#### Aufgabe 5: Betrugsprüfung, gemeinsam mit Rust

**Dateien:** Neu: `android/core/rules/build.gradle.kts`, `RULES/{ScamCheck,HeaderSignals,AuthResults,Domains,Brands}.kt`, `test-fixtures/scam/*.json`, `src-tauri/tests/scam_fixtures.rs`. Ändern: `android/settings.gradle.kts`, `.github/workflows/android.yml` (beide `paths`: `test-fixtures/**` und `src/lib/trackerDomains.json`). Test: `ScamFixturesTest`.

**Liefert:**
```kotlin
enum class ScamLevel { NONE, CAUTION, WARNING }
data class ScamReason(val code: String, val params: Map<String, String>)
data class ScamResult(val level: ScamLevel, val reasons: List<ScamReason>)
data class ScamMail(val fromName: String, val fromAddress: String, val replyTo: List<String>, val headers: Map<String, String>)
data class ScamContext(val ownDomains: Set<String>, val knownDomains: Set<String>, val knownAddresses: Set<String>, val allowed: Set<String>)
object ScamCheck { fun check(mail: ScamMail, context: ScamContext): ScamResult }
class HeaderSignals { val isBulk: Boolean; companion object { fun parse(headers: Map<String, String>): HeaderSignals } }
fun domainOf(address: String): String?
fun registrableDomain(host: String): String
```
Eine Datei je Fall, die Felder wie `ScamInput`:
```json
{ "from_name": "PayPal", "from_email": "x@mailer.example.test", "reply_to": [], "headers": {},
  "own_domains": [], "known_domains": [], "known_addresses": [], "allowed": false,
  "expect": { "level": "caution", "reasons": [{ "code": "name_brand_mismatch", "params": { "brand": "paypal", "domain": "mailer.example.test" } }] } }
```
Der Rust-Test baut die Signale mit `signal_headers_json` und `HeaderSignals::parse` und ruft `scam::rules::assess` auf. Die Regeln in Rust ändern sich nicht. Weichen beide ab, gilt Rust.

- [ ] Mindestens 25 Fälle anlegen: jeder Grund aus `rules.rs` einmal mit und einmal knapp ohne Treffer, dazu Newsletter, erlaubter Absender, eigene Domain ohne bestandene Prüfung, `ing`/`ING`, Umlaute im Namen, leere Adresse, `xn--`. `scam_fixtures.rs` prüft alle und scheitert bei leerem Ordner. In `src-tauri/`: `cargo test --test scam_fixtures` → grün. Einen Erwartungswert absichtlich falsch setzen, rot sehen, zurücksetzen.
- [ ] `ScamFixturesTest` schreiben (gleiche Dateien, vergleicht Stufe, Gründe, Werte und Reihenfolge; scheitert bei leerem Ordner). Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): scam check shared with the desktop`

#### Aufgabe 6: HTML säubern und Tracker

**Dateien:** Neu: `RULES/{HtmlSanitizer,TrackerFilter}.kt`. Ändern: `libs.versions.toml` (jsoup 1.24.1), `android/core/rules/build.gradle.kts` (kopiert `src/lib/trackerDomains.json` beim Bauen in die Ressourcen, keine zweite Liste im Repo). Test: `HtmlSanitizerTest`, `TrackerFilterTest`.

**Liefert:**
```kotlin
enum class TrackerType { PIXEL, TRACKING_DOMAIN, HIDDEN }
data class BlockedTracker(val type: TrackerType, val domain: String, val company: String?)
data class CleanMail(
    val html: String, val trackers: List<BlockedTracker>,
    /** Remote pictures that are no trackers and were held back. */
    val heldBack: Int,
    /** The only remote addresses the reader may load. Empty if [allowRemoteImages] was false. */
    val remoteImages: Set<String>,
)
object HtmlSanitizer {
    fun scan(html: String, allowRemoteImages: Boolean): CleanMail
    fun clean(html: String, allowRemoteImages: Boolean): String
}
object TrackerFilter { fun companyOf(host: String): String?; fun isTracker(url: String): Boolean }
```
Erlaubte Elemente und Attribute kommen aus `sanitizeEmailHtml` (`src/lib/sanitize.ts`). `cid:`-Bilder bleiben. `http:`-Bilder werden zu `https:`. Links behalten nur `http`, `https`, `mailto` und `tel`.

- [ ] Fehlschlagende Tests schreiben:
  - `noCode`: `<script>`, `onerror=`, `javascript:` (auch mit Tabulator und als `&#106;avascript:`), `<form>`, `<iframe>`, `<object>`, `<svg>` mit Skript, `<meta http-equiv=refresh>`, `<base>`, `<link>` → alles weg, der sichtbare Text bleibt.
  - `noRequests`: Bilder in `src`, `srcset`, `background`, `style="…url(…)"`, `<style>@import`, `<video poster>` → bei `false` steht keine fremde Adresse mehr im Ergebnis außer in `href`; `heldBack` zählt echte Bilder.
  - `trackersAlways`: Bild 1×1, verstecktes Bild und Bild von einer Adresse aus der Liste → auch bei `true` weg, mit Art und Firma.
  - `desktopCases`: Die Beispiele aus `sanitize.test.ts` und `trackerScan.test.ts`, die für die App zutreffen → gleiche Zahl und Art der Tracker.
  - `huge`: 512 KB, 5.000 Ebenen tief verschachtelt, am Ende abgeschnitten → Ergebnis in höchstens 5 s, keine Ausnahme.
  - `layoutStays`: Newsletter aus Tabellen mit Breiten, Farben und `<style>` → Tabellen, Farben und Klassen sind noch da.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): clean html mails and block trackers`

#### Aufgabe 7: Links prüfen und Ergebnis speichern

**Dateien:** Neu: `RULES/LinkCheck.kt`, `DATA/ScamStore.kt`. Ändern: `DATA/db/MailDao.kt`, `android/core/data/build.gradle.kts` (hängt an `core/rules`), `APP/account/AccountSyncer.kt`. Test: `LinkCheckTest`, `ScamStoreTest`.

**Liefert:**
```kotlin
enum class LinkWarning { IP_ADDRESS, PUNYCODE, TYPOSQUATTING, EXCESSIVE_SUBDOMAINS, SUSPICIOUS_TLD, URL_SHORTENER, REDIRECT_PARAM, DATA_EXFIL, NOT_ENCRYPTED, OTHER_TEXT }
data class LinkResult(val host: String, val warnings: List<LinkWarning>) { val safe: Boolean }
object LinkCheck {
    fun check(href: String, shownText: String?): LinkResult
    fun stripTracking(url: String): String
    /** At most three, each with code link_mismatch and the params shown and real. */
    fun mismatches(html: String, bulk: Boolean): List<ScamReason>
}
class ScamStore(db: AppDatabase, settings: SharedPreferences, clock: () -> Long) {
    /** Newest first; for inbox mails that were not checked. Returns how many. */
    suspend fun checkPending(accountId: String, limit: Int = 500): Int
    suspend fun allowSender(mailId: Long)
}
```
Wie am PC (`load_context`, `linkMismatch.ts`, `linkChecker.ts`): Eigene Domains kommen aus den Kontoadressen, bekannte aus den Empfängern in „Gesendet“ und aus Absendern, deren Mails älter als 7 Tage und nicht auffällig sind (Adresse ab 2, Domain ab 3 Mails; ohne Spam und Papierkorb). `URL_SHORTENER` und `NOT_ENCRYPTED` allein lassen `safe = true`. Ein `link_mismatch` hebt die Stufe auf mindestens `CAUTION` und senkt sie nie. Erlaubte Absender liegen in `app-settings`.

- [ ] Fehlschlagende Tests schreiben:
  - `desktopLinks`: Beispiele aus `linkMismatch.test.ts` → gleiches Ergebnis. Je Warnung ein Fall mit und einer ohne Treffer.
  - `stripTracking`: `utm_source`, `fbclid` weg, der Rest der Adresse Zeichen für Zeichen gleich; ohne Tracking kommt derselbe Text zurück.
  - `contextFromMails`: bekannte Domain wird erkannt; dieselben Mails als auffällig markiert → nicht bekannt.
  - `checksOnlyInbox`, `onlyOnce`; `allowSender` setzt alle Mails dieses Absenders neu, Schreibweise egal.
  - `oldMailWithoutHeaders`: Mail aus Schema 3 → kein `auth_fail`, keine Ausnahme.
  - `failureIsQuiet`: Prüfung wirft → der Abruf gilt trotzdem als gelungen.
- [ ] Rot sehen, umsetzen, Prüfung grün. Unabhängige Prüfung von 6B, 8.7 ergänzen. Commit: `feat(android): check links and remember scam results`

---

### Worker 6C: Inhalte und Leser

`ART: bau`, Sonnet, medium. Aufgaben 8 bis 12.

#### Aufgabe 8: Anhänge und fehlende Angaben laden

**Dateien:** Neu: `MAIL/MailContentLoader.kt`, `APP/PartCache.kt`. Ändern: `MAIL/imap/ImapMailbox.kt`, `MAIL/graph/{GraphModels,GraphClient}.kt`, `MAIL/pop3/RawMail.kt`, `APP/MailCore.kt`, `DATA/MailStore.kt`, `@xml/export_paths`. Test: `MailContentLoaderTest`, `PartCacheTest`.

**Liefert:**
```kotlin
sealed interface PartResult {
    data class Ready(val file: File) : PartResult
    data object Offline : PartResult
    data object Gone : PartResult          // mail or part is no longer on the server
    data object NoSpace : PartResult
    data object NeedsLogin : PartResult
    data object Failed : PartResult
}
interface MailContentLoader {
    /** Writes the decoded bytes to [target]. */
    suspend fun part(mailId: Long, part: AttachmentInfo, target: File, onBytes: (Long) -> Unit): PartResult
    /** For rows with complete = false: fetches text, HTML and details again. */
    suspend fun complete(mailId: Long): Boolean
}
class PartCache(root: File, limitBytes: Long = 200L shl 20) {
    suspend fun get(mailId: Long, part: AttachmentInfo): PartResult
    fun size(): Long
    fun clear()
}
```
IMAP lädt in Stücken von 512 KB (`BODY.PEEK[part]<start.length>`), Outlook über `/attachments/{id}/$value`, POP3 aus der gespeicherten Quelle, ohne Netz. Alles läuft unter `AccountLocks`. Der Dateiname auf dem Gerät ist fest (`<mailId>/<nummer>`), der Name aus der Mail dient nur zur Anzeige und zum Teilen.

- [ ] Fehlschlagende Tests schreiben:
  - `allFourKinds`: 3 MB PDF je Art → Bytes gleich dem Original, keine Mail als gelesen markiert, das Laden hält nicht den ganzen Anhang im Speicher.
  - `cancelLeavesNothing`: Abbruch nach der Hälfte → keine halbe Datei, ein neuer Versuch gelingt.
  - `pop3Offline`: Flugmodus → `Ready`. IMAP offline → `Offline`.
  - `oldRow`: Mail aus Schema 3 mit `part = null` → `complete` holt die Angaben, danach lädt der Anhang; `read`, `starred` und wartende Aktionen bleiben gleich. Auf dem Server weg → Mail bleibt, `Gone`.
  - `badNames`: Anhang `../../x`, 300 Zeichen lang, leer oder doppelt → liegt nur unter `root`, geteilt wird ein sauberer Name mit Endung.
  - `limit`: 200 MB überschritten → die am längsten nicht benutzten Dateien gehen, die eben geöffnete nie. Konto gelöscht → seine Dateien gehen mit.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): load attachments for all kinds`

#### Aufgabe 9: Leser mit HTML

**Dateien:** Neu: Modul `android/feature/reader` mit `READ/{ReaderScreen,ReaderViewModel,ReaderHost,MailWeb,PlainText}.kt`; `APP/ReaderBridge.kt`. Ändern: `android/settings.gradle.kts`, `INBOX/MailLayout.kt` (nimmt den Leser als Inhalt entgegen, `MailTextScreen` geht weg), `APP/MainActivity.kt`, `DATA/{MailRepository,db/MailDao}.kt`. Test: `ReaderViewModelTest`, `MailWebTest`, `MailLayoutTest`.

**Liefert:**
```kotlin
data class ReaderMail(
    val id: Long, val accountId: String, val subject: String, val fromName: String, val fromAddress: String, val recipients: String,
    val receivedAt: Long, val read: Boolean, val starred: Boolean, val folderRole: FolderRole,
    val text: String, val html: String?, val attachments: List<AttachmentInfo>, val inlineParts: List<AttachmentInfo>,
    val scamLevel: ScamLevel, val scamReasons: List<ScamReason>, val complete: Boolean,
)
interface ReaderHost {
    fun mail(id: Long): Flow<ReaderMail?>
    /** Older and newer mails of the same thread and account, oldest first, without the mail itself. */
    fun thread(id: Long): Flow<List<MailRow>>
    fun remoteImagesAllowed(accountId: String): Flow<Boolean>
    suspend fun complete(mailId: Long): Boolean
    suspend fun part(mailId: Long, part: AttachmentInfo): PartResult
    suspend fun remoteImage(url: String): RemoteImage?      // null: refused or failed
    suspend fun allowSender(mailId: Long)
    fun folders(accountId: String): Flow<List<FolderEntity>>
    fun openLink(url: String)
    fun share(file: File, name: String, mime: String)
    fun open(file: File, name: String, mime: String): Boolean   // false: no app for it
}
class RemoteImage(val mime: String, val bytes: ByteArray)
@Composable fun MailWeb(html: String, inline: (String) -> InputStream?, remote: suspend (String) -> RemoteImage?, onLink: (href: String, text: String?) -> Unit, onBroken: () -> Unit)
```
`MailWeb`: JavaScript, Datei- und Inhaltszugriff, DOM-Speicher, Cookies und Formulardaten aus. `shouldInterceptRequest` beantwortet **jede** Anfrage selbst: eingebettete Bilder unter `https://inline.prudii.invalid/<nr>`, erlaubte externe über `remote`, sonst leer. Dazu eine CSP im Dokument (`default-src 'none'; img-src https:; style-src 'unsafe-inline'`). Breite Mails werden eingepasst, Vergrößern mit zwei Fingern geht. `remoteImage` lädt nur Adressen aus `CleanMail.remoteImages`, prüft jede Weiterleitung mit `TrackerFilter`, höchstens 10 MB je Bild.

- [ ] Fehlschlagende Tests schreiben:
  - `noRequestsWhenBlocked`: HTML mit Bildern, Schrift und CSS von einem `MockWebServer` → 0 Anfragen. Derselbe Test läuft in Aufgabe 21 auf dem Gerät, weil Robolectric keine echte WebView hat.
  - `settingsLocked`: alle oben genannten Schalter sind aus.
  - `redirectToTracker`: erlaubtes Bild leitet auf einen Tracker um → `null`, der Tracker bekommt 0 Anfragen. Kein `Cookie` und kein `Referer` in den Anfragen.
  - `brokenWeb`: keine WebView vorhanden oder `onRenderProcessGone` → der Text der Mail erscheint, `onBroken` einmal, kein Absturz.
  - `openMarksRead`: öffnen → gelesen, genau eine Aktion. Umschalten auf ungelesen bleibt, solange die Mail offen ist.
  - `mailDisappears`: offene Mail wird anderswo gelöscht → zurück zur Liste (eine Spalte) oder „Nichts gewählt“ (zwei).
  - `incomplete`: `complete = false` → Text sofort sichtbar, Nachladen im Hintergrund; offline der Hinweis aus Zeile 352.
  - `rotate`: Drehen und 400 ↔ 1280 dp → gleiche Mail, gleiche Scrollstelle.
- [ ] Rot sehen, umsetzen (Mockup Zeile 340, 352, Tablet 441-473), Prüfung grün. Commit: `feat(android): read html mails`

#### Aufgabe 10: Tracker, Betrugswarnung und Links

**Dateien:** Neu: `READ/{TrackerLine,ScamBanner,LinkSheet}.kt`. Ändern: `READ/{ReaderScreen,ReaderViewModel}.kt`. Test: `ReaderWarningsTest`, `ReaderLayoutTest`, `ReaderStringsTest`.

**Liefert:** grüne Zeile mit der Zahl der Tracker, Blatt mit Firmen und „Externe Bilder laden“ (Zeile 341), Warnung in zwei Stufen mit Gründen (343, 344), Blatt für verdächtige Links (354). Die Texte der Gründe kommen aus `src/lib/scam.ts` und `src/locales/*.json`.

- [ ] Fehlschlagende Tests schreiben:
  - `counts`: 2 Tracker, 3 Bilder → „2 Tracker blockiert“; nach „Externe Bilder laden“ sind die 3 Bilder da, die Tracker nicht. Gilt nur für diese Mail.
  - `noLine`: weder Tracker noch Bilder → keine Zeile.
  - `warningHidesPictures`: Stufe `WARNING` → externe Bilder bleiben aus, auch wenn das Konto sie erlaubt.
  - `everyReason`: Zu jedem Grund aus `rules.rs` und `link_mismatch` gibt es in allen 7 Sprachen einen Text; ein unbekannter Grund zeigt einen allgemeinen Satz.
  - `linkSafe`: sicherer Link → öffnet sofort, ohne Tracking-Teile. `linkBad`: das Blatt nennt das echte Ziel groß, „Abbrechen“ ist der auffällige Knopf; Doppeltippen öffnet nur einmal.
  - `mailto`: öffnet die App für Mails; gibt es keine, kommt ein Hinweis.
  - `trustSender`: Warnung verschwindet, auch bei den anderen Mails des Absenders.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): show trackers, scam warnings and bad links`

#### Aufgabe 11: Anhänge und Bilder ansehen

**Dateien:** Neu: `READ/{AttachmentRow,ImageViewer}.kt`. Test: `AttachmentsTest`.

**Liefert:** Zeile je Anhang mit Name, Größe, Fortschritt und Abbruch; Antippen öffnet, Menü bietet „Teilen“ und „Speichern unter“ (`ACTION_CREATE_DOCUMENT`). Bilder (JPEG, PNG, GIF, WebP) öffnen in der App, Wischen blättert (Zeile 350).

- [ ] Fehlschlagende Tests schreiben:
  - `states`: für jeden `PartResult` der passende Text und „Erneut versuchen“, wo es hilft.
  - `noApp`: keine App für den Typ → Hinweis mit „Speichern unter“.
  - `apkIsNotOpened`: `.apk` lässt sich nur speichern oder teilen, nicht direkt öffnen.
  - `bigPicture`: Bild 12000 × 9000 → verkleinert geladen, kein Speicherfehler. Kaputtes Bild → Hinweis statt Absturz.
  - `rotateWhileLoading`: Drehen bricht das Laden nicht ab; Verlassen der Mail schon.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): open, share and save attachments`

#### Aufgabe 12: Unterhaltung, Verschieben, Menü und Tastatur

**Dateien:** Neu: `READ/{ThreadList,MoveSheet,ReaderMenu}.kt`. Ändern: `INBOX/{MailLayout,InboxViewModel}.kt`, `DATA/db/MailDao.kt`. Test: `ThreadTest`, `MoveTest`, `ReaderKeysTest`.

**Liefert:** `InboxViewModel.moveTo(mailIds: Set<Long>, folderId: Long)` und `InboxViewModel.step(by: Int)` (nächste oder vorige Mail der Liste), Ordnerblatt (Zeile 348), auch für die Mehrfachauswahl, Menü „Mehr“ (342): Als ungelesen markieren, Stern, Verschieben, Spam. POP3-Bestätigung für endgültiges Löschen wie Zeile 345.

- [ ] Fehlschlagende Tests schreiben:
  - `threadOrder`: 5 Mails, davon eine in „Gesendet“ und eine im Papierkorb → 4 Einträge, älteste zuerst, die geöffnete offen, der Papierkorb fehlt. Gmail: dieselbe Mail in zwei Ordnern (`gmailId`) erscheint einmal.
  - `longThread`: 300 Mails → die ältesten sind hinter „Weitere anzeigen“, HTML wird nur für aufgeklappte geladen.
  - `moveOnlySameAccount`: nur Ordner desselben Kontos, der jetzige fehlt. Auswahl aus zwei Konten → der Knopf ist aus und sagt warum. Danach „Rückgängig“.
  - `keys`: Pfeil hoch/runter wechselt die Mail, Entf löscht mit „Rückgängig“, im Eingabefeld wirken beide nicht auf Mails. Strg+F öffnet ab Aufgabe 16 die Suche.
  - `back`: eine Spalte → Mail zur Liste, zwei Spalten → aus der App; ein offenes Blatt schließt zuerst.
  - `talkBack`: Reihenfolge Betreff, Absender, Warnung, Text, Anhänge, Aktionen; alle Knöpfe haben Namen.
- [ ] Rot sehen, umsetzen, Prüfung grün. Unabhängige Prüfung von 6C, 8.7 ergänzen. Commit: `feat(android): threads, move and keyboard in the reader`

---

### Worker 6D: Benachrichtigungen

`ART: bau`, Sonnet, medium. Aufgaben 13 bis 15.

#### Aufgabe 13: `MailNotifier`

**Dateien:** Neu: `APP/{MailNotifier,AppSettings}.kt`. Ändern: `APP/account/AccountSyncer.kt`, `APP/{AppSync,PrudiiApp}.kt`. Test: `MailNotifierTest`, `AccountSyncerTest`.

**Liefert:**
```kotlin
/** File "app-settings". Unknown values fall back to the default. */
class AppSettings(context: Context) {
    fun notify(accountId: String): Boolean          // default true
    fun setNotify(accountId: String, on: Boolean)
    var lockScreenDetails: Boolean                  // default false
    fun forget(accountId: String)
}
data class NewMailNote(val id: Long, val fromName: String, val fromAddress: String, val subject: String, val preview: String, val receivedAt: Long)
class MailNotifier(context: Context, settings: AppSettings) {
    fun show(accountId: String, accountTitle: String, color: Int, mails: List<NewMailNote>)
    fun cancel(mailIds: Collection<Long>)
    /** Ids of the notes that are on screen now, by account. */
    fun shown(): Map<String, Set<Long>>
    fun forget(accountId: String)
}
```
Kanal `mail:<accountId>` in der Kanalgruppe `mail`, Meldung mit Tag `mail:<mailId>`, Zusammenfassung mit Tag `mails:<accountId>`. Je Konto höchstens 10 Einzelmeldungen, die Zusammenfassung nennt die wahre Zahl. Nach **jedem** Abruf, auch nach einem gescheiterten oder abgebrochenen, läuft in `AccountSyncer` (unter `NonCancellable`): `unannounced` → `show` → `announced`, danach verschwinden Meldungen, deren Mail gelesen, verschoben oder weg ist. Bei ausgeschaltetem Konto, offener App oder fehlender Erlaubnis wird nur `announced` gerufen.

- [ ] Fehlschlagende Tests schreiben:
  - `groupOfThree`: 3 neue Mails → 3 Meldungen und eine Zusammenfassung, eine Gruppe. Eine Mail → nur sie mit Knöpfen, ohne „1 neue Mails“.
  - `neverTwice`: zweiter Abruf ohne Neues → kein weiterer Ton (`setOnlyAlertOnce`), dieselben Meldungen. Absturz zwischen `show` und `announced` → danach weiter genau eine Meldung je Mail.
  - `allKinds`: der Ablauf mit je einem Konto aller vier Arten.
  - `readOnTablet`: Mail auf dem Server gelesen → Meldung nach dem nächsten Abruf weg, die der anderen bleiben; bei der letzten geht auch die Zusammenfassung. Bei POP3 geht sie nur, wenn sie auf diesem Gerät gelesen wird.
  - `lockScreen`: Vorgabe → `VISIBILITY_PRIVATE`, die öffentliche Fassung enthält weder Absender noch Betreff noch Kontoadresse, auch nicht im Ticker und in der Zusammenfassung. Eingeschaltet → sichtbar.
  - `manyMails`: 200 neue → 10 Meldungen, „200 neue Mails“.
  - `noPermission`, `accountOff`, `appOpen` → keine Meldung, keine Ausnahme, Marken gelöscht. Danach einschalten → alte Mails werden nicht nachgemeldet.
  - `accountDeleted`: Meldungen, Kanal und Einstellungen des Kontos sind weg.
  - `emptyFields`: Mail ohne Absendernamen oder Betreff → Adresse beziehungsweise „(Kein Betreff)“.
- [ ] Rot sehen, umsetzen (Mockup „Neue Mails in der Leiste“), Prüfung grün. Commit: `feat(android): notify about new mails`

#### Aufgabe 14: Knöpfe und Öffnen

**Dateien:** Neu: `APP/{MailNotificationReceiver,MailNavigation}.kt`. Ändern: `APP/{MailNotifier,MainActivity}.kt`, `AndroidManifest.xml` (Empfänger, `exported="false"`). Test: `MailNotificationReceiverTest`, `MailNavigationTest`.

**Liefert:** Knöpfe „Gelesen“, „Archivieren“, „Löschen“ über `MailActions`; `EXTRA_OPEN_MAIL` (Long) in `MainActivity`; `MailNavigation` mit `sealed interface Screen { Inbox; Search; Settings(page: String?); Accounts(id: String?); Setup }` und gespeichertem Stapel. `PendingIntent`s sind `FLAG_IMMUTABLE`, nennen die Klasse direkt und unterscheiden sich je Mail durch `data`.

- [ ] Fehlschlagende Tests schreiben:
  - `buttonsOffline`: je Art ohne Netz → Aktion in `pending_ops`, Meldung sofort weg, beim nächsten Abruf gesendet. POP3 archiviert nur auf dem Gerät. Prozess war beendet → wirkt trotzdem.
  - `noArchive`: Konto ohne Archivordner → der Knopf fehlt.
  - `doubleTap`: zweimal „Löschen“ → eine Aktion.
  - `rightMail`: zwei Meldungen, die zweite angetippt → die zweite Mail öffnet sich.
  - `openGone`: Mail weg, verschoben oder Konto gelöscht → Posteingang mit kurzem Hinweis. Verschoben, aber vorhanden → die Mail öffnet sich.
  - `openWhileElsewhere`: App steht in den Einstellungen oder in der Einrichtung mit Eingaben → Mail öffnet sich, Zurück führt dorthin, Eingaben sind noch da.
  - `openedOnce`: Drehen nach dem Öffnen öffnet die Mail nicht noch einmal. Tippen auf die Zusammenfassung → Posteingang des Kontos.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): act on mails from the notification`

#### Aufgabe 15: Seite „Benachrichtigungen“

**Dateien:** Neu: Modul `android/feature/settings` mit `SET/{SettingsHost,SettingsViewModel,NotificationsPage}.kt`; `APP/SettingsBridge.kt`. Ändern: `ACC/AccountPage.kt` (Eintrag „Benachrichtigungen“), `APP/MainActivity.kt`. Test: `NotificationsPageTest`.

**Liefert:** Schalter je Konto, Wahl für den Sperrbildschirm, Weg zu den Kanälen in Android (`ACTION_CHANNEL_NOTIFICATION_SETTINGS`), Hinweis mit Knopf, wenn die Erlaubnis fehlt.
```kotlin
data class SettingsAccount(val id: String, val title: String, val address: String, val color: Int, val kind: AccountKind, val notify: Boolean, val channelBlocked: Boolean, val remoteImages: Boolean, val wifiOnly: Boolean)
// SettingsHost, extended in tasks 17 to 19
val accounts: Flow<List<SettingsAccount>>
val notificationsAllowed: Flow<Boolean>
val lockScreenDetails: Flow<Boolean>
fun setNotify(accountId: String, on: Boolean)
fun setLockScreenDetails(on: Boolean)
fun openChannel(accountId: String)
fun askForNotifications()
```

- [ ] Fehlschlagende Tests schreiben: `switchPerAccount` (nur dieses Konto ändert sich, laufende Meldungen verschwinden beim Ausschalten), `blockedInAndroid` (Kanal dort ausgeschaltet → die Seite sagt es und führt hin), `permissionMissing`, `lockScreenChoice`, dazu Größen, Sprachen und dunkles Design.
- [ ] Rot sehen, umsetzen, Prüfung grün. Unabhängige Prüfung von 6D, 8.7 ergänzen. Commit: `feat(android): notification settings`

---

### Worker 6E: Suche und Einstellungen

`ART: bau`, Sonnet, medium. Aufgaben 16 bis 19.

#### Aufgabe 16: Suche

**Dateien:** Neu: `DATA/SearchQuery.kt`, `INBOX/{SearchScreen,SearchViewModel}.kt`. Ändern: `DATA/{MailRepository,db/MailDao}.kt`, `INBOX/MailLayout.kt`, `APP/MainActivity.kt`. Test: `SearchQueryTest`, `MailDaoSearchTest`, `SearchViewModelTest`, `LongListTest`.

**Liefert:**
```kotlin
data class SearchFilter(val accountId: String? = null, val since: Long? = null, val unread: Boolean = false, val withFiles: Boolean = false)
/** Null: nothing to search for. */
fun ftsQuery(input: String): String?
fun MailRepository.search(input: String, filter: SearchFilter): Flow<PagingData<MailRow>>
```
Jedes Wort wird in Anführungszeichen gesetzt und als Wortanfang gesucht (`"mess*"`), alle Wörter müssen vorkommen. Sortiert wird nach Datum. Spam und Papierkorb fehlen, außer man sucht von dort aus. Gmail-Kopien (`gmailId`) erscheinen einmal. Chinesische Zeichen trennt `unicode61` nicht: Enthält die Eingabe welche, sucht die App mit `LIKE` in Betreff, Absender und Vorschau. Die letzten 10 Suchen liegen in `app-settings`, sind löschbar und stehen nie im Log.

- [ ] Fehlschlagende Tests schreiben:
  - `specialCharacters`: `"`, `*`, `-messe`, `OR`, `NEAR`, `a:b`, `(`, Emoji, nur Leerzeichen, 5.000 Zeichen → keine Ausnahme, Steuerzeichen gelten als Text.
  - `finds`: „mess“ findet „Messe“; „MÜLLER“ findet „Müller“; zwei Wörter in verschiedenen Feldern; „合同“ findet einen chinesischen Betreff.
  - `pendingCount`: eben gelöschte oder gelesene Mail verhält sich wie in der Liste.
  - `filters`: jeder Filter allein und alle zusammen.
  - `fast`: 50.000 Mails → erste Seite unter 500 ms im Test, der Abfrageplan nutzt `mail_fts`.
  - `typing`: Suche startet 250 ms nach dem letzten Buchstaben; das Ergebnis einer alten Eingabe überschreibt nie ein neueres.
  - `screens`: letzte Suchen, Treffer, keine Treffer mit „Filter entfernen“; immer sichtbar: „Durchsucht werden die Mails auf diesem Gerät.“ Zwei Spalten: Der Begriff bleibt beim Lesen stehen (Mockup „Suche, quer“). Strg+F öffnet die Suche.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): search mails on the device`

#### Aufgabe 17: „Nur im WLAN“ und Übersicht der Synchronisierung

**Dateien:** Neu: `SET/{SettingsPage,SyncPage}.kt`. Ändern: `APP/account/MailAccountStore.kt` (`wifiOnly: Boolean = false`), `SYNC/{SyncRunner,SyncPlanner,SyncSnapshot,InstantSync}.kt`, `SyncWord`, `ACC/FetchChoice.kt`. Test: `SyncRunnerTest`, `SyncPlannerTest`, `InstantSyncTest`, `MailAccountStoreTest`, `SyncPageTest`.

**Liefert:** `MailAccount.wifiOnly`, `SyncWord.NO_WIFI`, Schalter auf der Abruf-Seite des Kontos und die Übersicht (Mockup Zeile 404 bis 412 und „Synchronisierung, quer“): letzter und nächster Abruf, „Jetzt abrufen“, Stand je Konto. Ein übersprungener Abruf zählt als Lauf, der nächste folgt im normalen Abstand. Kommt WLAN zurück, wird einmal nachgeholt.

- [ ] Fehlschlagende Tests schreiben:
  - `mobileSkips`: Mobilfunk → das Konto wird nicht abgerufen, Log `NO_WIFI`, die anderen schon. Kein Wecker in Dauerschleife.
  - `userAlwaysWins`: „Jetzt abrufen“, das Öffnen eines Ordners und wartende Aktionen gehen auch im Mobilfunk.
  - `instantFollows`: „Sofort“ trennt beim Wechsel auf Mobilfunk und verbindet im WLAN neu, ohne die Akku-Regeln aus Etappe 1 zu ändern.
  - `vpn`: VPN über WLAN gilt als WLAN, VPN über Mobilfunk nicht. Kabel gilt als WLAN.
  - `oldAccounts`: gespeicherte Konten ohne das Feld → `false`, keine neue Anmeldung.
  - `honestTexts`: Im Mobilfunk steht „Wartet auf WLAN“ statt einer falschen Uhrzeit.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): fetch on wifi only`

#### Aufgabe 18: Darstellung, Wischen, Privatsphäre, Speicher

**Dateien:** Neu: `SET/{DisplayPage,SwipePage,PrivacyPage,StoragePage}.kt`. Ändern: `APP/{AppSettings,MainActivity,ReaderBridge}.kt`, das Design in `core/ui`, `INBOX/SwipeRow.kt`. Test: `AppSettingsTest`, `SettingsPagesTest`, `SwipeRowTest`.

**Liefert:**
```kotlin
enum class DarkMode { SYSTEM, LIGHT, DARK }
enum class Palette { TERRACOTTA, SYSTEM }          // SYSTEM needs API 31
enum class SwipeAction { ARCHIVE, DELETE, MARK_READ, NOTHING }
// AppSettings gets
var darkMode: DarkMode; var palette: Palette
var swipeRight: SwipeAction                        // default ARCHIVE
var swipeLeft: SwipeAction                         // default DELETE
var stripTracking: Boolean                         // default true
fun remoteImages(accountId: String): Boolean       // default false
fun setRemoteImages(accountId: String, on: Boolean)
```

- [ ] Fehlschlagende Tests schreiben: `defaults` und `unknownValue` → Vorgabe; `themeAtOnce` (Wechsel ohne Neustart, die offene Mail bleibt); `greenStaysGreen` (Sicherheitsgrün folgt nie der Akzentfarbe); `noDynamicBelow31` (Auswahl fehlt); `swipeActions` (jede Aktion in beide Richtungen, „Nichts“ lässt sich nicht wischen, TalkBack-Aktionen passen dazu); `privacy` (kein Schalter für Tracker, externe Bilder je Konto); `storage` (Größe von Datenbank, Quellen und Anhängen; „Geladene Anhänge entfernen“ löscht keine Mail und keine POP3-Quelle).
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): display, swipe, privacy and storage settings`

#### Aufgabe 19: Reste aus Etappe 5 und Vollständigkeit

**Dateien:** `ACC/`, `APP/proto/DiagnosticsPane.kt`, `android/app/src/lokal/…/LocalGraph.kt`, alle `strings.xml`. Test: `StringsTest` in jedem Modul, `SetupViewModelTest`.

- [ ] Fehlschlagende Tests schreiben: `noGermanInEnglish` (keine festen Texte in Kotlin-Dateien der App-Module; behebt „Protokoll teilen“); `allLanguages` für `feature/reader` und `feature/settings` (gleiche Schlüssel, gleiche Platzhalter, Mehrzahlformen für ru); `homeDuringCheck` (Home und Neustart während der Kontoprüfung → Formular ohne Passwort ist noch da).
- [ ] Rot sehen, beheben. Platzhalter-Importe `com.prudii.mail.proto.*` durch einzelne ersetzen. In `LocalGraph.kt` ergänzen: Anhang, eingebettetes Bild, Unterhaltung, Anmeldung abgebrochen, Freigabe nötig.
- [ ] Prüfung grün. Unabhängige Prüfung von 6E, 8.7 ergänzen. Commit: `fix(android): texts and setup leftovers`

---

### Worker 6F: Gerätetest

`ART: bau`, Sonnet, medium. Aufgaben 20 und 21. Der Emulator läuft nur mit `-no-window -gpu swiftshader_indirect` stabil. Es wird nur `com.prudii.mail.debug.lokal` benutzt.

#### Aufgabe 20: Testpostfächer

**Dateien:** Neu: `docs/android/messung/{testimap,testweb}.py`, `docs/android/messung/beispielmails/*.eml`. Ändern: `docs/android/messung/testpop3.py`. Test: ein Start je Skript mit einem Abruf.

- [ ] `testimap.py`: örtlicher IMAP-Server mit TLS, IDLE, `BODYSTRUCTURE`, Teilabruf, Verschieben und wahlweise 50.000 erzeugten Mails. Vorher prüfen, ob GreenMail aus den Tests als eigener Server reicht; dann entfällt das Skript. `testweb.py` protokolliert jede Anfrage.
- [ ] Mindestens 12 Beispielmails: Newsletter, Bilder eingebettet und extern, Tracker, Unterhaltung mit 5 Mails, PDF, großes Bild, Betrug in beiden Stufen, verdächtiger Link, kaputtes HTML, chinesisch, leer. Nur `example.test`. Commit: `test(android): local mailboxes for stage 6`

#### Aufgabe 21: Lauf auf dem Gerät

Protokoll nach `.superpowers/sdd/etappe-6/geraet/ergebnis.md` (lokal). Lange Ausgaben liest ein Teil-Agent.

- [ ] **Update:** APK von `bd857db` mit Konten und Mails, dann `adb install -r` der neuen → Konten, Mails, POP3-Quellen und wartende Aktionen da, keine neue Anmeldung.
- [ ] **Lesen** mit IMAP, Outlook (`LocalGraph`) und POP3: alle Beispielmails hell und dunkel, bei 400, 700, 1000 und 1280 dp, geteilter Bildschirm. `testweb.py` meldet **0 Anfragen**, bevor Bilder erlaubt sind, und danach keine an Tracker.
- [ ] **Benachrichtigungen:** jede Kontoart, App offen, im Hintergrund und nach `am kill`; Knöpfe im Flugmodus; Sperrbildschirm; auf einem zweiten Gerät gelesen → nach dem nächsten Abruf weg.
- [ ] **50.000 Mails:** Liste, Suche und Wechsel zwischen Mails. `adb shell dumpsys gfxinfo com.prudii.mail.debug.lokal` nach 60 s Scrollen: unter 5 % ruckelnde Bilder auf einem echten Gerät. Im Emulator zählt nur, dass nichts hängt oder abstürzt.
- [ ] **TalkBack und Tastatur:** Liste, Leser, Suche und Einstellungen ohne Berühren bedienen.
- [ ] **Aus Etappe 5 offen:** IMAP-Einrichtung, „genau ein Versuch“, Passwortwechsel-Meldung, Outlook „abgebrochen“ und „Freigabe nötig“, Kontoseiten bei 400, 700 und 1280 dp.
- [ ] Gefundene Fehler mit Test beheben. Lokal grün: `./gradlew testDebugUnitTest lintDebug assembleDebug` in `android/` und `cargo test` in `src-tauri/`. Was nicht ging, steht ehrlich in 8.7: Gmail braucht ein echtes Konto, die Scroll-Messung ein echtes Gerät. Commit: `test(android): stage 6 on a device`
- [ ] Danach den Branch pushen, PR öffnen, `gh pr merge --auto --merge`, Wache einrichten lassen, `worker_done`.

---

### 8.6 Offene Fragen an den Besitzer

Keine hält den Bau auf. Ohne Antwort gilt die Vorgabe.

1. **Suche auf dem Server:** Das Mockup zeigt Treffer vom Mailserver. Einzelne alte Mails von dort würden heute das Nachladen älterer Mails stören, das braucht einen eigenen Umbau. Vorgabe: Etappe 6 sucht nur auf dem Gerät, die Server-Suche kommt danach.
2. **Unterhaltungen in der Liste:** Soll auch die Liste zusammenfassen? Vorgabe: nein, nur der Leser.
3. **HTML-Mails im dunklen Design:** Vorgabe: heller Grund, damit alles lesbar bleibt.
4. **„Neuer Ordner“ und „Papierkorb leeren“** stehen in den Mockups, aber nicht im Umfang von Etappe 6. Vorgabe: später.
5. **„IMPORT“:** Im Auftrag für diesen Plan stand „IMPORT“ neben den vier Kontoarten. Vorgabe: Gemeint ist IMAP. Die Übernahme vom PC bleibt in Etappe 8.

### 8.7 Stand Etappe 6

**23.12.2026, Worker 6A fertig (Aufgaben 1 bis 4), nur lokal.** Grundlage ist `bd857db`. Commits: `e262ac9` (Schema 4), `08ba1cf` (IMAP/Gmail), `c609478` (Outlook/POP3), `0fab9e3` (Marken, `moveTo`), dazu ein Nachbesserungs-Commit nach der Prüfung. `./gradlew testDebugUnitTest lintDebug` war nach jeder Aufgabe grün. Nicht gepusht. Der nächste Schritt ist Worker 6B, Aufgabe 5.

**Abweichungen und Hinweise von 6A:**
- `MailEntity` und `NewMail` haben für alle neuen Felder Vorgaben (sonst kompilieren Aufrufer nicht). `complete` wird nur beim Neuanlegen `true`; für alte Zeilen setzt es Aufgabe 8 (`MailContentLoader.complete`). `scamLevel` und `scamReasons` füllt erst Aufgabe 7.
- `ImapMailboxTest` läuft ohne Robolectric (GreenMail scheitert mit der Annotation am TLS); `SameMailFourWaysTest` ist eine eigene Robolectric-Klasse.
- POP3 `part` zählt die Blätter ab 0 (nicht die IMAP-Abschnitte). Graph `isInline`-Bilder, auf die das HTML nicht zeigt, erscheinen weder als Anhang noch als `inlineParts` (altes Verhalten).
- Delta-Links aus älteren Runden tragen das alte `$select`: die neuen Graph-Felder bleiben dort leer, die Mail wird gespeichert. `internetMessageHeaders` im Delta-`$select` nur mit MockWebServer geprüft, nicht gegen einen echten Server.
- `ImapSyncer.syncFolder(accountId, folderId)` meldet `Ok(0)` und lässt Marken stehen. `moveTo` mit unbekanntem Ziel gibt `NoFolder(CUSTOM)`, mit dem jetzigen Ordner `Queued` ohne Aktion.
- Randfall für Aufgabe 13: Eine Marke bleibt, bis `announced` sie löscht; wird eine markierte, später gelesene Mail wieder ungelesen, würde sie gemeldet.
- Unabhängige Prüfung von 6A: keine wichtigen Funde. Behoben: `putAccountPage` markiert gelesene Mails nicht mehr. Offen, klein: Nicht-Text-Teile nur mit `Content-ID` und ohne Namen werden Anhänge mit leerem Namen (IMAP und POP3).

**23.12.2026, Worker 6B fertig (Aufgaben 5 bis 7), nur lokal.** Commits: `da11665` (Betrugsprüfung), `0653dca` (HTML säubern, Tracker), dazu ein Commit für Links und Ergebnis speichern (Aufgabe 7) und einer für den Anhang ohne Namen. `./gradlew testDebugUnitTest lintDebug` war am Ende grün. Nicht gepusht. Der nächste Schritt ist Worker 6C, Aufgabe 8.

**Hinweise von 6B (für 6C und für den Push):**
- **Rust nicht geprüft:** Auf diesem Rechner gibt es kein `cargo`. `src-tauri/tests/scam_fixtures.rs` und die Fixtures in `test-fixtures/scam/` (42 Fälle, Soll-Werte aus den Rust-Regeln von Hand abgeleitet) sind ungelaufen. Vor dem Push auf einem Rechner mit Rust `cargo test --test scam_fixtures` laufen lassen; ein Fehler dort heißt: die Fixture oder der Kotlin-Port weicht ab, die Rust-Regeln gelten.
- Fixtures mit verschiedenen Domänen nutzen die TLD `.example` statt `example.test`, weil die registrierbare Domain von `x.example.test` sonst `example.test` wäre. Markennamen aus `brands.rs` kommen vor.
- `android/core/rules` ist ein reines Kotlin-JVM-Modul (`org.jetbrains.kotlin.jvm`), `core/data` hängt per `api` daran. jsoup 1.24.1; org.json nur für Tests. Der CI-Pfadfilter enthält `test-fixtures/**` und `src/lib/trackerDomains.json`.
- `ScamContext.allowed` ist eine Menge kleingeschriebener Absender; `HeaderSignals.isBulk` zählt auch ESP-Absender. Rohe Kopfnamen sind egal (Groß/Klein).
- `HtmlSanitizer`: `srcset` und `sizes` fallen immer weg; Bilder von Tracker-Hosts (auch Präfix-Hosts wie `img.`, `t.`) werden auch bei erlaubten Bildern gesperrt und gezählt; Eingabe wird bei 512 K Zeichen abgeschnitten. `CleanMail.remoteImages` ist die Erlaubnisliste für die WebView (6C).
- `ScamStore`: Kontext aus den gespeicherten Mails (eigene Domänen = Absender im Ordner Gesendet; bekannt = Empfänger im Gesendet plus Absender, älter als 7 Tage, nicht markiert, nicht Spam/Papierkorb, Adresse ≥ 2, Domain ≥ 3 Mails). Vertraute Absender in `app-settings` (`scam_allowed`). Wie am PC hebt `link_mismatch` die Stufe auf Warnung (der Plan sagte „mindestens Vorsicht“). Eine Mail, deren Prüfung wirft, bleibt ungeprüft; wirft die Prüfung ganz, gilt der Abruf trotzdem als gelungen (Wort `scam-failed` im Log). `allowSender` prüft nur Posteingangs-Mails dieses Absenders neu.
- Anhang nur mit Content-ID: heißt jetzt `attachment` (Bilder `attachment.png`), IMAP und POP3 (offener Punkt von 6A erledigt).
- Unabhängige Prüfung von 6B (frischer Teil-Agent): behoben sind eine Lücke beim Entschlüsseln von CSS-Zeichen in `<style>`, die Link-Prüfung hielt Hosts mit Präfix (`click.` …) für Tracker (jetzt nur die Firmenliste), und eigene Adressen der Konten zählen als eigene und bekannte Adressen (`ScamStore.ownAddresses`, von `AppSync` gesetzt). Offen: Fehlt der HTML-Text einer Mail beim Abruf (nur Kopfdaten, zum Beispiel Outlook-Delta), läuft die Link-Regel nicht, und die Mail wird nicht neu geprüft; 6C soll die Prüfung beim Öffnen nachholen. Ein Testlauf von `testDebugUnitTest` schlug einmal fehl (Klasse nicht festgehalten), zwei Wiederholungen samt `--rerun-tasks` waren grün: bei Auffälligkeit auf einen flackernden Test achten.
- Noch nicht verdrahtet: `LinkCheck.check`/`stripTracking` für die Anzeige (6C), und `add_reasons` beim Öffnen einer Mail (6C ruft `LinkCheck.mismatches` im Leser nicht auf, die Prüfung läuft nach dem Abruf).

**23.12.2026, Worker 6C teilweise fertig (nur Aufgabe 8), nur lokal.** Commit `8699e9f` (`feat(android): load attachments for all kinds`); `./gradlew testDebugUnitTest lintDebug` grün. **Offen für den nächsten 6C-Worker: Aufgaben 9 bis 12** (Leser mit HTML, Tracker/Betrug/Link-Blatt, Anhang-Zeile/Bildansicht, Faden/Verschieben/Menü/Tastatur) samt unabhängiger Prüfung von 6C. Die Haken in den Aufgaben wurden nicht gesetzt; maßgeblich ist dieser Absatz.

**Hinweise von 6C (Aufgabe 8):**
- `MailContentLoader` (core/mail): `part(mailId, part, target, onBytes)` gibt `PartResult` (`Ready/Offline/Gone/NoSpace/NeedsLogin/Failed`) und schreibt in `<target>.part`, dann atomar umbenennen; `complete(mailId)` holt eine alte Zeile (`complete = 0`) neu und ruft `MailStore.completeMail` (Marken, Gelesen, Sterne bleiben). Läuft unter `AccountLocks.withAccount`. `DefaultMailContentLoader` ist in `AppSync.contentLoader` verdrahtet, `AppSync.parts` ist der `PartCache` (`cacheDir/parts`, 200 MB, LRU nach `lastModified`, die eben geöffnete Datei bleibt). `removeRest` löscht die Dateien der Mails eines Kontos (`MailDao.idsOfAccount`).
- IMAP lädt in 512-KB-Stücken (`ImapMailbox.part`, `BODY.PEEK`, `TransferDecoder` für base64/quoted-printable im Strom); Outlook streamt `/messages/{id}/attachments/{aid}/$value` (`GraphMailClient.attachment`), `GraphMailClient.message` holt eine einzelne Mail; POP3 liest aus der gespeicherten Quelle (`extractRawPart`, gleiche Blattzählung wie `parseRawMail`). Alle neuen Schnittstellenmethoden haben Vorgaben, die werfen, damit alte Fälschungen weiter kompilieren.
- `shareName(name, mime, taken)` (PartCache.kt) macht sichere Namen für Teilen/Speichern; `export_paths.xml` teilt jetzt `parts/` (ManifestTest angepasst). Noch **nicht** gebaut: `FileProvider`-URI-Erzeugung, Fortschritt in der Zeile (`PartCache.onProgress` ist da).
- Nicht getestet (Lücke, klein): IMAP-`part` gegen `ScriptedImapServer` in 512-KB-Stücken und Graph-`attachment` gegen MockWebServer (3 MB, Weiterleitung nicht gefolgt) haben noch keinen eigenen Test; `MailContentLoaderTest` deckt POP3 (3 MB, nicht gelesen markiert), Abbruch, fehlende Quelle, IMAP ohne Anmeldung/offline und die alte Zeile ab.
- Unter Windows hält `parseRawMail` die `.eml`-Datei offen (`SharedFileInputStream`-Kinder), sie lässt sich danach nicht löschen; der Test ersetzt das Löschen durch eine andere `source`. Unter Android kein Problem, aber ein Hinweis für Löschpfade (`Pop3Files.delete`).
- **Aus 6B noch zu tun (Aufgabe 9/10):** Fehlt beim Abruf der HTML-Text (nur Köpfe, z. B. Outlook-Delta), muss der Leser beim Öffnen `MailContentLoader.complete` aufrufen und danach `LinkCheck.mismatches`/`add_reasons` und `LinkCheck.check/stripTracking` laufen lassen.
- **Rust-Test ungelaufen:** Auf diesem Rechner gibt es weiterhin kein `cargo` (`which cargo`, `~/.cargo/bin`, `where rustc` leer). Vor dem Push auf einem Rechner mit Rust `cargo test --test scam_fixtures` in `src-tauri` ausführen (42 Fälle in `test-fixtures/scam/`).

**23.12.2026, Worker 6C2 fertig (Aufgaben 9 bis 12), nur lokal.** Commits auf `5aad7cb`: `ef305b5` (Tracker, Betrugswarnung, Link-Blatt), `4500268` (Anhänge öffnen, teilen, speichern), `175b1e0` (Faden, Verschieben, Tastatur), `88d1143` (HTML-Mails), dazu ein Test-Commit für die Link-Nachprüfung. **Die Commits sind nach Thema geschnitten, nur der letzte baut vollständig.** `./gradlew testDebugUnitTest lintDebug` war vor den Commits grün. Nicht gepusht. Der nächste Schritt ist Worker 6D, Aufgabe 13.

**Hinweise von 6C2:**
- Neues Modul `feature/reader` (unabhängig von `feature/inbox`; die App verdrahtet beide in `MainActivity`/`ReaderBridge`). WebView ohne JavaScript, `shouldInterceptRequest` beantwortet jede Anfrage selbst (`WebPolicy`), Inline-Bilder unter `https://inline.prudii.invalid/<nr>`, CSP-Meta, heller Hintergrund.
- Abweichungen: `MailTextScreen` bleibt Vorgabe, der Leser kommt über den Slot `MailLayout(detail = …)`. `ReaderHost` weicht vom Plan ab (`part(mailId, part, onBytes)`, `recheck`, `folders` mit `FolderRow`, `openLink`, `shareName`). Fremdbilder sind nie erlaubt (`remoteImagesAllowed = flowOf(false)`), bis es die Einstellung gibt. Spam = `moveTo` in den SPAM-Ordner des Kontos. `step` nutzt eine DAO-Nachbarabfrage im Ordner (`olderThan/newerThan`). Der Faden kommt aus `MailDao.thread` (ohne Papierkorb, Gmail-Kopien entdoppelt). Neue Meldung `Went.FOLDER`. `typing` ist bis Ctrl+F (Aufgabe 16) eine Konstante `false`.
- Link-Nachprüfung aus 6B: `ScamStore.recheck(mailId)` prüft eine Posteingangs-Mail neu (mit `LinkCheck.mismatches`, sobald HTML da ist); Test `htmlArrivingLateIsCheckedOnRecheck`.
- Unabhängige Prüfung von 6C (frischer Teil-Agent): behoben sind die Stufe `scamLevel` (Groß/Klein, `ReaderBridge`), die veraltete `WebPolicy` nach „Bilder laden“, fehlendes `WebView.destroy()` und die leere Ordnerliste bei „Spam“. **Offen, klein:** Verschieben-Blatt blendet den eigenen Ordner nicht aus (`currentFolder = null`); `viewed`/`saving` überstehen keine Drehung; Pfeiltasten im Leser fangen den Fokus ab; `heightIn(4000.dp)` der WebView; Fortschritt eines Teils, der auch Inline-Bild ist; erlaubte Bild-URLs werden als genauer Text verglichen; ein ViewModel je geöffneter Mail bleibt bis zum Ende der Activity (`images=true` hält dort); Fremdbilder ohne Sperre für lokale Adressen (nur nach Erlaubnis); `#`-Links lösen gegen den Inline-Host auf.
- Offen: `cargo test --test scam_fixtures` vor dem Push. IMAP-`part` (512 KB) und Graph-`attachment` ohne eigenen Test. `parseRawMail` hält unter Windows weiter die `.eml` offen (Kinder des `SharedFileInputStream` lassen sich nicht schließen; nicht behoben, unter Android kein Problem). Kopien in `cacheDir/export/<uuid>/` räumt nur das System auf. Die Tests von `ReaderViewModel` entstanden nach dem Code, nicht rot zuerst. Handprüfung des Lesers auf dem Gerät und der TalkBack-Reihenfolge fehlt.

**23.12.2026, Worker 6D, Aufgabe 13 fertig (Aufgaben 14 und 15 offen), nur lokal.** Commit `feat(android): notify about new mails`; `./gradlew testDebugUnitTest lintDebug` grün. Nicht gepusht. Der nächste Schritt ist Aufgabe 14 (Knöpfe und Öffnen), danach 15 und die unabhängige Prüfung von 6D.

**Hinweise von 6D (Aufgabe 13):**
- Neu: `APP/AppSettings.kt` (Datei `app-settings`, Schlüssel `notify:<id>`, `lock_screen_details`; falscher Typ → Vorgabe), `APP/MailNotifier.kt`, Symbol `ic_notify_mail`, Texte in `app/res/values*/notifications.xml` (7 Sprachen). `AppSync.settings` und `AppSync.notifier` sind öffentlich. Die Meldungen tragen `prudii.account` in den Extras; `shown()` liest daraus das Konto. Gruppe je Konto `mails:<id>` (`GROUP_ALERT_SUMMARY`), Zusammenfassung erst ab 2 Mails, Zahl in `prudii.count`.
- `AccountSyncer.sync` ruft in `finally` (`NonCancellable`) `announceNew`: `unannounced` → `show` (nur wenn Konto an, App nicht offen = `!visible`, `areNotificationsEnabled`) → `announced` → Meldungen entfernen, deren Mail nicht mehr ungelesen im Posteingang ist (neue DAO-Abfrage `MailDao.unreadInboxAmong`). Die alte Zeile „announced nach Ok“ ist ersetzt. Fehler dort werden verschluckt.
- Testhilfe: `FakeImap.readUids`/`setFlag(SEEN)` hält Gelesen-Marken auf dem „Server“ (sonst setzt der Abgleich sie zurück). `app/res/values/strings.xml` hat `tools:ignore="MissingTranslation"` für die deutschen Debug-Texte, bis Aufgabe 19 sie behebt.
- Lücken: `allKinds` prüft nur IMAP und POP3 (Outlook/Gmail laufen durch denselben Pfad, haben aber keinen eigenen Test); `neverTwice` mit Absturz zwischen `show` und `announced` ist nur auf `MailNotifier`-Ebene geprüft (zweimal `show` mit denselben Mails). Beim Umschalten von `lockScreenDetails` bleiben schon sichtbare Meldungen in ihrer alten Fassung, bis sie neu gesendet werden (Aufgabe 15 kann sie über `forget`/neues `show` erneuern). Die Knöpfe fehlen noch (Aufgabe 14): die Einzelmeldung hat keinen `contentIntent`.

**23.12.2026, Worker 6D2, Aufgaben 14 und 15 fertig, 6D damit abgeschlossen, nur lokal.** Commits `feat(android): act on mails from the notification` und `feat(android): notification settings` plus ein Fix-Commit nach der Prüfung. Nicht gepusht. `./gradlew :app:testDebugUnitTest :feature:settings:testDebugUnitTest :feature:accounts:testDebugUnitTest :app:lintDebug` grün.

**Hinweise von 6D2:**
- Aufgabe 14: `MailNavigation.kt` (Stapel in `SavedStateHandle`, Schlüssel `screenStack`), `MainViewModel` darauf umgebaut; `MailNotificationReceiver` (`READ/ARCHIVE/DELETE`, `goAsync`, Meldung zuerst weg, dann Aktion in `pending_ops`); Meldung öffnet ihre Mail (`prudii://mail/<id>`), Sammelmeldung den Posteingang des Kontos; fehlende Mail → Hinweis `mail_gone`. Der Archiv-Knopf fehlt, wenn das Konto keinen Archivordner hat (`canArchive`). `MailNotifier.refreshLockScreen()` schließt die Lücke aus Aufgabe 13 (Umschalten erneuert sichtbare Meldungen).
- Aufgabe 15: neues Modul `feature/settings` (`SettingsHost`, `SettingsViewModel`, `NotificationsPage`), `AccountPage` hat die Zeile „Benachrichtigungen“, `app/SettingsBridge.kt` verbindet mit `AppSync` (Kanal gesperrt = `IMPORTANCE_NONE`; Ausschalten nimmt laufende Meldungen weg, `MailNotifier.cancelAccount`; Seite lädt bei `onResume` neu über `sync.refresh()`). `remoteImages`/`wifiOnly` sind noch `false` bis Aufgaben 17 bis 19.
- `allKinds`-Lücke aus 13 geschlossen: `gmailAndOutlookAnnounceToo` (Outlook läuft über Graph, `app.graph.add`).
- Tests für Aufgabe 14 wurden nach dem Code geschrieben, nicht rot zuerst. Nicht einzeln getestet: Knöpfe offline je Kontoart (READ geht im Fake sofort raus, DELETE bleibt mit Verzögerung in der Warteschlange), „Prozess war tot“, POP3-„nur auf dem Gerät“.
- Unabhängige Prüfung (frischer Teil-Agent): behoben: lose Einzelmeldung bekam `GROUP_ALERT_SUMMARY` und wäre stumm geblieben (jetzt `GROUP_ALERT_ALL` ohne Sammelmeldung); Ausnahme in der Aktion des Empfängers konnte den Prozess beenden (jetzt gefangen); Seite zeigte nach Rückkehr aus Android-Einstellungen alten Stand (`onResume` → `refresh`). Offen, bewusst nicht behoben: `show` nach Absturz zwischen `show` und `announced` zählt Mails über dem Limit von 10 Meldungen erneut in die Sammelzahl; `MainActivity` ist exportiert, die Extras `openMail`/`openInboxOf` kann jede App senden (nur Öffnen, keine Daten); `mail_new_count` ohne `many` in es/fr/pt (Lint grün); Öffnen-Auftrag geht bei Neustart der Activity mitten im Laden verloren; Prozess-Tod-Test für Eingaben im Setup.
- Offen für den Push: `cargo test --test scam_fixtures` (kein cargo auf diesem Rechner).

**23.12.2026, Worker 6E (Teil 1), Aufgabe 16 fertig, Aufgabe 17 zur Hälfte, 18 und 19 offen, nur lokal.** Commits `87a7e5b feat(android): search mails on the device` und `b40e4b2 feat(android): fetch on wifi only (core, no UI yet)`. Nicht gepusht. Lokal grün: `:core:sync`, `:core:data`, `:feature:inbox`, `:app` (Tests, `:feature:inbox:lintDebug`). `cargo test --test scam_fixtures` bleibt Vermerk für den Push.

**Hinweise von 6E (Teil 1):**
- Aufgabe 16: `core/data/SearchQuery.kt` (`SearchFilter`, `searchWords`, `ftsQuery`, `likePatterns`), `MailDao` `searchFts`/`searchLike` (FTS4 `mail_fts`, CJK über LIKE), `MailRepository.search`, `feature/inbox/SearchViewModel.kt` + `SearchScreen.kt`, `app/SearchBridge.kt` (Verlauf in `AppSettings.recentSearches`, max. 10), Strg+F und Suchknopf in `MailLayout`/`InboxTopBar`. Abweichung: `SearchFilter.from: FolderRole?` (gezielte Suche in Spam/Papierkorb) ist neu. **Lücken:** kein UI für Konto-Filter (`SearchFilter.accountId` nur in der Datenschicht), kein UI für „Suche in Spam/Papierkorb“, `LongListTest` nicht um Suche erweitert.
- Aufgabe 17, fertig: `AccountSchedule.wifiOnly` → `DueAccount.wifiOnly`, `MailAccount.wifiOnly` (JSON `optBoolean`, alte Konten false), `MailAccountStore.setWifiOnly`, `SyncWord.NO_WIFI`, `networkWordOf` (VPN über WLAN = wifi, VPN über Mobil = mobile, Ethernet = wifi). `SyncRunner.attempt` überspringt bei `wifiOnly && trigger != MANUAL && network == "mobile"`: `markRun`, Log `no-wifi`, `SyncPauseStore.waitForWifi`, kein Ergebnis in der Map. `AppSync` hat einen Default-Netzwerk-Callback, der bei WLAN/Ethernet die wartenden Konten einmal mit `SyncTrigger.SERVICE` abholt. Tests: `WifiOnlyTest` (`mobileSkips`, `userAlwaysWins`, `vpn`, `wifiFetchesAndForgets`), `MailAccountStoreTest.oldAccounts`.
- Aufgabe 17, **offen:** (a) Schalter „Nur im WLAN“ auf der Abrufseite (`FetchChoice`/`AccountPage`, `AccountsHost.setWifiOnly` → `AppSync.setWifiOnly` → `MailAccountStore.setWifiOnly`, danach `core` neu planen wie bei `setMode`); (b) `feature/settings` `SettingsPage` + `SyncPage` (Übersicht: letzter/nächster Abruf, „Jetzt abrufen“, Zustand je Konto, Text „Wartet auf WLAN“ statt falscher Uhrzeit wenn `pauses.waitingForWifi()` den Konto enthält und Netz mobil); (c) `instantFollows` (Instant trennt auf Mobil, verbindet auf WLAN, `InstantSyncService.kt:105-135`, Etappe-1-Akkuregeln unverändert) und `honestTexts`; Tests `SyncPageTest`, `InstantSyncTest`, `SyncPlannerTest`.
- Aufgaben 18 und 19 sind in 6E2 fertig (siehe unten).

**23.12.2026, Worker 6E2 (Teil 2): Aufgaben 17 bis 19 fertig, nur lokal, nicht gepusht.** Commits: `10a7c12` (WLAN-Schalter und Abrufseite), `fbf5ec4 feat(android): display, swipe, privacy and storage settings`, `1619aea fix(android): texts and setup leftovers`, dazu der Commit mit diesem Stand. Lokal grün: `testDebugUnitTest` und `lintDebug` für alle Module; `testgraph.py` 18 Tests grün.

**Hinweise von 6E2:**
- Aufgabe 17: Schalter „Nur im WLAN“ in `FetchChoice` (nur wenn der Takt nicht „von Hand“ ist), Abrufseite `feature/settings/SyncPage.kt` (letzter/nächster Abruf, „Jetzt abrufen“, Zeile „Wartet auf WLAN“ ohne erfundene nächste Zeit). `InstantSyncService.idleFor` lässt WLAN-only-Konten im Mobilnetz aus dem IDLE und nimmt sie beim Netzwechsel wieder auf.
- Aufgabe 18: `AppSettings` (Dateiname `app-settings`) hat jetzt `changes` (zählt bei jeder Änderung hoch), `darkMode`, `palette`, `swipeRight/Left`, `stripTracking`, `remoteImages(accountId)`. `MainActivity` baut das Design bei jeder Änderung neu (kein Neustart, offene Mail bleibt). `PrudiiTheme(darkMode, palette)`: „Vom Hintergrundbild“ nur ab API 31; `MailColors.signal` (Grün) folgt der Palette nie. Wischen: `SwipeAction {ARCHIVE, DELETE, MARK_READ, NOTHING}` je Seite, `MARK_READ` kommt sofort zurück, TalkBack-Aktionen folgen den Wischen. Privatsphäre: kein Tracker-Schalter (Tracker sind immer blockiert), Bilder je Konto, „Tracking aus Links entfernen“ (`ReaderHost.stripTracking`). Speicher: Datenbank, POP3-Quellen, geladene Anhänge; „Geladene Anhänge entfernen“ löscht nur `cacheDir/parts` (Test `removingAttachmentsLeavesMailsAndSources`).
- Aufgabe 19: App-Texte (`log_*`, `open_failed`) jetzt Englisch als Standard plus 6 Sprachen, `tools:ignore="MissingTranslation"` entfernt. `StringsTest` in settings (neu), inbox, accounts; `noGermanInEnglish` auch im Reader; `russianPluralsHaveAllForms`. `homeDuringCheck` in `SetupViewModelTest`. Platzhalter-Import `com.prudii.mail.proto.*` aus allen Hauptquelltexten entfernt; in den Tests bleibt er, weil dort `ProtoTestBase` und die Fakes gemeint sind. `LocalGraph.kt`: Konto-Hinweis „abgebrochen“, „freigabe“ oder „offline“ liefert `CANCELLED`, `ADMIN_CONSENT`, `OFFLINE`. `testgraph.py` liefert jetzt `conversationId` (je 3 Mails eine Unterhaltung); Anhang und eingebettetes Bild hatte es schon. Kompiliert mit `-PprudiiLokal -PprudiiLokalGraph=https://localhost:8443`, auf einem Gerät nicht gelaufen.
- Prüfung von 6E (selbst gelesen, kein Teil-Agent, wie in der Aufgabe verlangt): keine Befunde, die eine Änderung brauchten. Beobachtet: `AppSettings.changes` zählt bei jeder Einstellung (auch bei `notify`), `InboxBridge.states` rechnet dann neu, ist aber durch `distinctUntilChanged` gedeckt.
- **Offen für den Push:** `cargo test --test scam_fixtures` in `src-tauri` (kein cargo hier). **Lücken:** keine Oberfläche für den Kontofilter der Suche und für die Suche in Spam und Papierkorb; `LongListTest` nicht um die Suche erweitert; `LocalGraph`/`testgraph.py` auf keinem Gerät probiert; Seiten Darstellung, Wischen, Privatsphäre, Speicher bei 400/700/1280 dp und in Dunkel nicht im Emulator angesehen.

**Schon ausgewertet, nicht noch einmal lesen:** Etappe 5 samt 7.7, die Mockups (Zeilen in 8 und in den Aufgaben), der Android-Code (8.3), die PC-Vorlagen für Betrug und Links.

**Nicht geprüft, beim Bauen klären:**
- Ob Graph `internetMessageHeaders` in der Delta-Abfrage mit der Seitengröße der App zuverlässig liefert (Aufgabe 3). Sonst je Seite über `$batch` nachholen.
- Wie Graph die Content-ID in der Anhänge-Liste liefert; sie gehört zu `fileAttachment`, nicht zum Grundtyp (Aufgabe 3).
- Ob `shouldInterceptRequest` auch bei `blockNetworkLoads = true` gerufen wird (Aufgabe 9). Wenn nicht, bleibt der Schalter aus, und die App beantwortet weiter jede Anfrage selbst.
- Ob eine sehr lange HTML-Mail in einer WebView mit voller Höhe ruckelt (Aufgaben 9 und 21). Sonst scrollt die WebView selbst, und der Kopf der Mail liegt darüber.
- Ob es auf dem Rechner mit dem Emulator auch Rust gibt (Aufgabe 21).

---

## 9. Bauplan Etappe 7: Schreiben und Postausgang

> **Für Worker:** PFLICHT: Skill `superpowers:subagent-driven-development`, eine Aufgabe nach der anderen, je Aufgabe ein frischer Teil-Agent. Haken (`- [ ]`) zeigen den Stand. Lies nur 9.1 bis 9.5, deinen Worker-Abschnitt und den „Stand Etappe 7“ (9.7). Der Rest dieser Datei ist nicht nötig.

**Ziel:** Mails lassen sich auf Handy und Tablet schreiben, beantworten und weiterleiten. Jede geht genau einmal hinaus, auch bei schlechtem Netz.

**Aufbau:** Der Entwurf liegt vom ersten Buchstaben an in der Datenbank. „Senden“ schreibt die fertige Mail als Datei und legt eine Zeile in den Postausgang (`outbox`). Ab da ändert sich weder ihr Inhalt noch ihre Message-ID. Nur `OutboxWorker` sendet. Er vermerkt in der Datenbank den Moment, ab dem die Mail beim Server sein kann. Geht danach die Antwort verloren, sucht die App in „Gesendet“ und fragt sonst den Nutzer.

**Technik:** Neu ist nur `androidx.exifinterface`, sonst wie Etappe 6. Senden läuft über den vorhandenen `CancellableSocket` (SMTP) und OkHttp (Graph).

**Grundlage:** „Etappe 7“ in Abschnitt 4, die Regeln in 4.3, das Tablet in 4.5 und `docs/android/mockups.html`: Antwort-Knöpfe Zeile 339-342, Offline-Hinweis 317-322, Verfassen 356-369, Postausgang 370-371, Signatur 415 und 424-425, Tablet 443-449, Weiterleiten mit Anhängen im Abschnitt „Tablet“.

### 9.1 Was der Besitzer liefert

**Zum Bauen und Prüfen nichts.** Die Fragen in 9.6 haben Vorgaben. Google- und Microsoft-Konten müssen sich nicht neu anmelden, die Freigaben zum Senden sind schon dabei.

| Worker | Aufgaben | Ergebnis |
|---|---|---|
| **7A** Daten | 1 bis 4 | Schema 5, Entwürfe, fertige Mail als Datei, Zustände des Postausgangs |
| **7B** Versandwege | 5 bis 7 | SMTP, Graph, Suche und Kopie in „Gesendet“ |
| **7C** Postausgang | 8 bis 10 | Versand im Hintergrund, Meldungen, Konto löschen |
| **7D** Verfassen | 11 bis 14 | Schreiben, Empfänger, Anhänge, Senden mit „Rückgängig“ |
| **7E** Antworten und Listen | 15 bis 18 | Antworten, Signatur, Postausgang, Öffnen aus anderen Apps |
| **7F** Gerätetest | 19 und 20 | Lauf im Emulator, 20 Mails je Kontoart |

**Für die Abnahme:** Der Besitzer schreibt mit je einem echten Konto jeder Art 20 Mails im Flugmodus an ein eigenes Postfach und schaltet das Netz ein. Genau 20 kommen an.

### 9.2 Regeln für alle Aufgaben

- Pfade: `DATA` = `android/core/data/src/main/kotlin/com/prudii/mail/data`, `MAIL` = `android/core/mail/src/main/kotlin/com/prudii/mail/mail`, `SYNC` = `android/core/sync/src/main/kotlin/com/prudii/mail/sync`, `RULES` = `android/core/rules/src/main/kotlin/com/prudii/mail/rules`, `APP` = `android/app/src/main/kotlin/com/prudii/mail`, `INBOX` = `android/feature/inbox/src/main/kotlin/com/prudii/mail/inbox`, `READ` = `android/feature/reader/src/main/kotlin/com/prudii/mail/reader`, `SET` = `android/feature/settings/src/main/kotlin/com/prudii/mail/settings`, `ACC` = `android/feature/accounts/src/main/kotlin/com/prudii/mail/accounts`. Neu: `COMP` = `android/feature/compose/src/main/kotlin/com/prudii/mail/compose`.
- **Im Zweifel nicht senden.** Eine Mail in `SENDING` mit `handedOver = true` geht nie von selbst zurück nach `QUEUED`. Ausnahme: Der Server hat sie ausdrücklich abgelehnt. Sonst darf nur der Nutzer sie erneut senden.
- **Kein stiller Verlust.** Entwürfe und Mails im Postausgang verschwinden nur, wenn der Nutzer sie verwirft, sein Konto löscht oder der Versand samt Kopie fertig ist. Leere Entwürfe zählen nicht.
- **Vorhandene Konten und Mails werden nie gelöscht.** App-ID, Signatur, Keystore-Schlüssel und die Namen aller Einstellungsdateien bleiben. Nie `adb uninstall`, `pm clear` oder „Daten löschen“ bei `com.prudii.mail.debug`. Nur `com.prudii.mail.debug.lokal` darf entfernt werden.
- Datenbank: Schema 5 entsteht **einmal**, in Aufgabe 1. Nie `fallbackToDestructiveMigration`.
- Zugangsdaten, Adressen, Betreffs, Dateinamen, Links und Mailinhalte stehen nie in Logs, Ausnahmetexten, Meldungen in der Leiste oder Einstellungen (Ausnahme: Signatur und Absendername, Aufgabe 16). Das gilt auch für Serverantworten beim Senden. `toString()` neuer Klassen mit solchen Werten gibt `…(redacted)` zurück. Neue Log-Wörter kommen in `SyncWord.all`.
- Das Repo ist öffentlich: keine Adressen, keine Kontodaten, keine Beschreibung von Sicherheitsschwächen, auch nicht in Commits oder im „Stand“. Solche Befunde gehen nur an den Koordinator. In Tests nur `example.test`.
- **Bauen und Testen schickt nie eine echte Mail.** Nur `ScriptedSmtpServer`, MockWebServer, GreenMail und die Testserver auf 127.0.0.1.
- Texte in 7 Sprachen (`values` = en, `values-de/-es/-fr/-pt/-ru/-zh`). Deutsche Texte stehen in den Mockups, Begriffe in `src/locales/*.json`.
- Jeder neue Bildschirm wird bei 400, 700, 1000 und 1280 dp, mit Schriftgröße 200 % und im dunklen Design getestet (Vorlagen: `LayoutTest`, `StringsTest`, `DarkTextTest`). Jede Fläche zum Tippen hat einen Namen für TalkBack.
- Versionen nur in `android/gradle/libs.versions.toml`. Neues Modul nach dem Muster `android/feature/reader/build.gradle.kts`.
- Tests mit `ScriptedImapServer` oder `ScriptedPop3Server` brauchen `@RunWith(RobolectricTestRunner::class)`.
- Test zuerst. Jeder neue Test war einmal rot, möglichst als falsches Verhalten und nicht nur als Kompilierfehler. **Prüfung** am Ende jeder Aufgabe, in `android/`: `./gradlew testDebugUnitTest lintDebug`, erwartet `BUILD SUCCESSFUL`.
- Mindestens ein lokaler Commit je Aufgabe. **Kein Push.**
- Modell: Sonnet, medium. Für die unabhängige Prüfung von 7B und 7C darf der Koordinator Opus nehmen (`OPUS-GRUND: genau-einmal-Versand`).

### 9.3 Was schon geklärt ist

Stand `8d79368`. Nicht noch einmal suchen.

- **SMTP:** `MAIL/smtp/SmtpClient.kt` kann verbinden, STARTTLS und sich anmelden (`SocketSmtpClient.check`), aber nicht senden. `ehlo()` merkt sich nur die Namen der Fähigkeiten, der Wert von `SIZE` fällt weg. Testhilfe: `ScriptedSmtpServer` (Tests von `core/mail`).
- **Zugang:** `AccountLogins` hat `imap(id)`, `pop3(id)` und `password(id)`, aber kein `smtp(id)`. Wie `SmtpConfig` aus dem Konto entsteht, zeigt `APP/account/AccountSetup.kt:239`. `MailAccount.smtp` ist bei Outlook `null`, sonst meist gesetzt.
- **Freigaben:** Microsoft hat `Mail.ReadWrite` und `Mail.Send` (`MicrosoftAuth.kt:6`), Google `https://mail.google.com/`.
- **IMAP:** `ImapMailbox.uidsByMessageId(messageId)` sucht im geöffneten Ordner. `APPEND` fehlt. `ImapActions.move` zeigt das Muster „erst im Ziel nach der Message-ID suchen“.
- **Graph:** `GraphCalls.call` erneuert das Token einmal nach 401. Jede Anfrage verlangt schon unveränderliche IDs (`Prefer: IdType="ImmutableId"`). Der private Aufruf `send(…)` kann nur JSON. OkHttp wiederholt Anfragen nach manchen Verbindungsfehlern von selbst (`retryOnConnectionFailure`), das ist nicht abgeschaltet.
- **Microsoft-Doku, geprüft:** Ein Entwurf entsteht aus MIME mit `POST /me/messages`, `Content-Type: text/plain`, Inhalt in Base64, höchstens 4 MB. `POST /me/messages/{id}/send` hat keinen Inhalt und antwortet mit 202 („angenommen“, nicht „zugestellt“). Mit unveränderlicher ID ist die Mail in „Gesendet“ unter **derselben ID** zu finden, manchmal erst nach einer Weile.
- **Je Mail gespeichert:** `messageId`, `replyTo`, `headers` und `threadKey` (Schema 4). `NewMail.inReplyTo` und `references` kommen an, werden aber nicht gespeichert. `recipients` ist ein Text aus An und Cc zusammen, mit `, ` getrennt und ohne Namen.
- **POP3:** `LOCAL_FOLDERS` in `Pop3Store.kt` kennt Posteingang, Archiv und Papierkorb. `Pop3Files.sweep` löscht Quellen ohne Zeile in `pop3_mails`. `uidl` darf dort `null` sein.
- **Anhänge laden:** `APP/PartCache.kt` `get(mailId, part)` liefert Teile einer Mail bei allen Kontoarten, `shareName` macht Namen sicher.
- **Muster für Warteschlangen:** `SYNC/PendingOpRunner.kt` (`markStarted` vor der Anfrage, `UNDO_MILLIS = 5_000`, `MAX_ATTEMPTS = 10`), `WatchdogWorker`, `INBOX/MailNotice.kt` (Leiste mit „Rückgängig“).
- **Belegt:** Meldungs-IDs 1 bis 3, Kanäle `sync`, `instant`, `login`, `mail:<id>`.
- **Bildschirme:** `APP/MailNavigation.kt` (`sealed interface Screen`, gespeicherter Stapel). Einen Knopf zum Verfassen gibt es noch nirgends. Tasten fängt `MailLayout` ab (`onPreviewKeyEvent`, dort liegt Strg+F).
- **`MailAccount.displayName` ist der Titel des Kontos in den Listen**, nicht der Name, den Empfänger sehen. Signatur und Absendername gibt es nicht. `AppSettings.forget(accountId)` räumt beim Löschen eines Kontos auf.
- **Konto löschen:** `AppSync.deleteNow` und `removeRest`; `waitingActions(id)` zählt, was vorher noch wartet.
- **Vorlagen am PC:** Aufbau der Mail `src-tauri/src/smtp/mod.rs`, Bilder `src/lib/imagePrep.ts` und `imageMetadata.ts`, Bezug `src/components/compose/threading.ts`, fehlender Anhang `attachmentReminder.ts`, Adressen `sendChecks.ts`, Fehlertexte `sendError.ts`, `mailto:` in `src/lib`. **Nicht übernehmen:** Der PC wiederholt Graph- und Gmail-Anfragen beim Senden von selbst (`outlook/api.rs:719`, `gmail/api.rs:632`).
- **Aus Etappe 6:** Der Gerätetest 6F (Aufgaben 20 und 21) steht nicht als erledigt in 8.7, `testimap.py` und die Beispielmails fehlen. Der Rust-Job der CI von PR #62 war grün.

### 9.4 Entscheidungen

1. **Zwei Tabellen:** `drafts` hält den Inhalt, `outbox` nur den Versand. Eine Mail im Postausgang ist ein Entwurf mit einer Zeile in `outbox`. „Rückgängig“ und „Bearbeiten“ löschen diese Zeile, der Entwurf ist wieder da.
2. **Die fertige Mail entsteht beim Einreihen** als Datei `filesDir/outbox/<uuid>.eml`. Alle Versuche senden dieselben Bytes. Datum und Message-ID (`<uuid@domain-des-absenders>`) stehen damit fest.
3. **`handedOver` trennt sicher von unsicher.** Die Marke steht in der Datenbank, bevor der letzte Schritt beginnt: bei SMTP vor dem abschließenden Punkt, bei Graph vor `/send`. Ein Abbruch ohne Marke heißt „nicht gesendet“, die Mail wartet weiter. Ein Abbruch mit Marke heißt `UNCERTAIN`.
4. **Senden bei Outlook in zwei Schritten:** Entwurf anlegen, ID speichern, dann `/send` genau einmal. Ist die Mail als MIME größer als 3 MB, kommen die Anhänge einzeln an den Entwurf. `sendMail` wird nicht benutzt, weil danach keine ID bekannt wäre.
5. **`UNCERTAIN` klärt die App selbst nur in eine Richtung:** In „Gesendet“ gefunden → `SENT`. Nicht gefunden beweist nichts, dann fragt sie nach drei Blicken (10 s, 1 min, 5 min). POP3 fragt sofort. Auch ein Outlook-Entwurf, der noch als Entwurf dasteht, gilt nicht als Beweis.
6. **„Erneut senden“** schaut zuerst noch einmal in „Gesendet“ und behält Message-ID und Outlook-Entwurf.
7. **Nur `OutboxWorker` sendet**, nie der Bildschirm. Der Auslöser „jetzt“ wird nie ersetzt, denn das bräche einen laufenden Versand ab. Der Auslöser „später“ sendet nicht selbst, er stößt nur „jetzt“ an.
8. **Beanspruchen in der Datenbank:** `UPDATE … WHERE id = ? AND state = 'QUEUED'` ist die Sicherung gegen zwei Worker. Je Konto läuft ein Versand nach dem anderen, Konten laufen nebeneinander. Das Senden hält die Sperre des Abrufs (`AccountLocks`) nicht, sonst stünde der Abruf bei großen Anhängen minutenlang.
9. **Kopie in „Gesendet“** ist ein eigener Schritt nach `SENT`. Scheitert er, wird nur er wiederholt. IMAP: suchen, dann `APPEND`. Gmail und Outlook: nichts. POP3: Ordner „Gesendet“ auf dem Gerät.
10. **Anmeldung abgelehnt:** ein Versuch, dann stehen alle wartenden Mails des Kontos auf `FAILED` mit dem Grund `LOGIN`. So sperrt kein Anbieter das Konto wegen vieler Fehlversuche. Den Abruf hält das nicht an.
11. **Lehnt der Server einen Empfänger ab, geht die Mail an niemanden.** Sonst wüsste der Nutzer nicht, wer sie hat.
12. **Geschrieben wird reiner Text.** Neue Mails gehen als `text/plain` hinaus. Antworten und Weiterleitungen mit HTML-Original gehen als Text und HTML hinaus, mit gesäubertem Zitat und ohne Bilder von fremden Servern.
13. **Entwürfe bleiben auf dem Gerät** (siehe 9.6). Angehängte Dateien kopiert die App sofort zu sich, weil fremde Freigaben verfallen.
14. **Bilder wie am PC:** Verkleinert wird ab 2560 Pixeln langer Kante oder 1,5 MB, auf 2048 Pixel, JPEG-Qualität 85. Der Aufnahmeort wird immer entfernt, auch bei „Original senden“. Steht „Standort entfernt“ da, war einer drin und ist weg. Videos bleiben unverändert und tragen den Hinweis „Kann den Aufnahmeort enthalten“.
15. **Grenze 25 MB** für alle Dateien zusammen. Nennt der SMTP-Server eine kleinere Grenze, gilt sie beim Senden.
16. **„Nur im WLAN“ bremst das Senden nicht.** Es ist eine eigene Aktion (8.4, Punkt 14).
17. **Nicht hier:** formatierter Text, Bilder im Text, Entwürfe auf dem Server, vorhandene Server-Entwürfe bearbeiten, Vorlagen, später senden, Lesebestätigung, KI-Hilfen, Adressbuch des Geräts.

#### Worauf Prüfer besonders achten

1. **Doppeltes Tippen auf „Senden“, oder Strg+Eingabe und Tippen zugleich:** eine Mail (Aufgaben 4 und 14).
2. **Uhr des Geräts wird umgestellt, während Mails warten:** Sie gehen trotzdem hinaus, spätestens beim nächsten Lauf (Aufgabe 4).
3. **Mail an die eigene Adresse, vor allem bei POP3:** Sie kommt im Posteingang an, die Kopie in „Gesendet“ bleibt daneben stehen (Aufgabe 7).
4. **Speicher voll beim Anhängen oder Einreihen:** klare Meldung, der Entwurf bleibt, keine halbe Datei wird gesendet (Aufgaben 2 und 4).
5. **Antwort auf eine sehr lange Mail:** Der Entwurf lässt sich öffnen, das Schreiben bleibt flüssig, zu lange Zitate werden gekürzt (Aufgabe 15).

### 9.5 Ablauf, Push und PR

- Die Worker 7A bis 7F arbeiten **nacheinander** auf `sLuCHaa/android-etappe7`, frisch von `origin/main`. Ein Branch, ein PR. Die Übergabe läuft über lokale Commits und 9.7. Je Worker ist es ein frischer Worker mit `ART: bau` und `PLAN: docs/android/plan.md`.
- Jeder Worker lässt am Ende seinen Teil von einem frischen Teil-Agenten prüfen und trägt Commits, Abweichungen und offene Punkte in 9.7 ein. Danach `worker_done`.
- Jeder Zwischenstand ist lauffähig. Bis Aufgabe 14 kann niemand eine Mail einreihen, der Postausgang ist also bis dahin leer.
- 7A bis 7E laufen auf jedem Rechner, 7F auf dem mit dem Emulator. Bei einem Rechnerwechsel gibt der Koordinator vorher einen Push frei.
- Push erst nach 7F, wenn die lokalen Prüfungen grün sind. Danach `gh pr merge --auto --merge` und eine Wache, kein Warten auf die CI.

---

### Worker 7A: Daten

`ART: bau`, Sonnet, medium. Aufgaben 1 bis 4.

#### Aufgabe 1: Schema 5

**Dateien:** Neu: `RULES/Recipients.kt`, `DATA/db/{DraftEntity,DraftDao,OutboxEntity,OutboxDao}.kt`, `android/core/data/schemas/…/5.json` (entsteht beim Bauen). Ändern: `DATA/db/{AppDatabase,MailEntity}.kt`, `Converters`, `DATA/MailStore.kt`. Test: der vorhandene Migrationstest, `MailStoreTest`.

**Liefert:**
```kotlin
// RULES/Recipients.kt, used by all modules
data class Recipient(val address: String, val name: String = "")

// DATA/db
enum class DraftKind { NEW, REPLY, REPLY_ALL, FORWARD }

data class DraftEntity(                       // table drafts
    val id: Long = 0, val accountId: String,  // FK accounts, CASCADE
    val kind: DraftKind, val originalId: Long?,   // no FK: the original may go
    val inReplyTo: String?, val references: List<String>,
    val to: List<Recipient>, val cc: List<Recipient>, val bcc: List<Recipient>,
    val subject: String, val text: String,
    val quoteText: String?, val quoteHtml: String?,
    val createdAt: Long, val updatedAt: Long,
)

enum class FileState { LOADING, READY, FAILED }
data class DraftFileEntity(                   // table draft_files, FK drafts, CASCADE
    val id: Long = 0, val draftId: Long, val name: String, val mime: String,
    val bytes: Long, val file: String?,       // name below filesDir/drafts/<draftId>/
    val originalFile: String?, val originalBytes: Long?, val useOriginal: Boolean,
    val locationRemoved: Boolean, val contentId: String?,
    val state: FileState, val source: AttachmentInfo?,   // still to be loaded from originalId
)

enum class OutboxState { QUEUED, SENDING, SENT, UNCERTAIN, FAILED }
enum class OutboxReason { LOGIN, NO_SERVER, RECIPIENT, TOO_LARGE, REJECTED, TOO_SLOW, NO_ANSWER, COPY }
data class OutboxEntity(                      // table outbox
    val id: Long = 0, val accountId: String,  // FK accounts, CASCADE
    val draftId: Long,                        // unique, FK drafts, NO_ACTION
    val messageId: String,                    // unique
    val source: String,                       // name below filesDir/outbox/
    val state: OutboxState, val owner: String?, val handedOver: Boolean,
    val attempts: Int, val checks: Int, val notBefore: Long, val reason: OutboxReason?,
    val remoteId: String?, val remoteReady: Boolean,   // Outlook draft
    val filed: Boolean, val queuedAt: Long, val changedAt: Long,
)
/** Outlook drafts that are no longer needed. */
data class OutboxCleanupEntity(val accountId: String, val remoteId: String)   // table outbox_cleanup, both are the key

// MailEntity gets:
val inReplyTo: String?, val references: List<String>
```
Spaltennamen, die in SQL reserviert sind (`to`, `references`), bekommen ein `@ColumnInfo`. `NO_ACTION` ist Absicht: Ein Entwurf mit einer Zeile im Postausgang lässt sich nicht löschen, beim Löschen des Kontos gehen beide im selben Vorgang.

- [x] Fehlschlagende Tests schreiben:
  - `migrate4To5`: Schema 4 mit je einer Mail aller vier Arten, HTML, Anhang, wartender Aktion und `pop3_mails` → alles unverändert, `inReplyTo = null`, `references` leer, die drei Entwurfs- und Postausgangs-Tabellen und `outbox_cleanup` leer, Volltext findet die Mails noch. Auch der Weg 1 → 5 läuft.
  - `referencesStored`: Mail mit `In-Reply-To` und drei `References` über `putPage` → beide Felder gleich und in Reihenfolge. Ein `partial`-Eintrag von Outlook ändert sie nicht.
  - `queuedDraftStays`: Entwurf mit Zeile in `outbox` löschen → Fehler, beide noch da. Konto löschen → Entwurf, Dateien-Zeilen, Postausgang und `outbox_cleanup` weg.
  - `redacted`: `toString()` von Entwurf, Datei, Empfänger und Postausgang enthält keinen der Werte.
- [x] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): store drafts and the outbox`

#### Aufgabe 2: Entwürfe speichern

**Dateien:** Neu: `DATA/DraftStore.kt`. Test: `DraftStoreTest`.

**Liefert:**
```kotlin
class DraftStore(db: AppDatabase, root: File /* filesDir/drafts */, clock: () -> Long) {
    suspend fun create(draft: DraftEntity): Long
    fun draft(id: Long): Flow<DraftWithFiles?>
    /** Without those in the outbox, newest first. */
    fun openDrafts(): Flow<List<DraftWithFiles>>
    /** False: it is in the outbox or gone; nothing was changed. */
    suspend fun save(draft: DraftEntity): Boolean
    suspend fun addFile(draftId: Long, name: String, mime: String, original: File? = null, fill: suspend (OutputStream) -> Unit): AddResult
    /** Rows in LOADING, for files that come from the original mail. */
    suspend fun addPending(draftId: Long, files: List<DraftFileEntity>): List<Long>
    /** READY afterwards, FAILED if it did not work. */
    suspend fun fillFile(fileId: Long, fill: suspend (OutputStream) -> Unit): AddResult
    /** Changes the details of a file, not its content. */
    suspend fun setFile(file: DraftFileEntity): Boolean
    suspend fun removeFile(fileId: Long)
    suspend fun discard(draftId: Long): Boolean
    /** Files without a row, older than one hour. */
    suspend fun sweep()
}
data class DraftWithFiles(val draft: DraftEntity, val files: List<DraftFileEntity>)
sealed interface AddResult {
    data class Added(val fileId: Long) : AddResult
    data object TooLarge : AddResult
    data object NoSpace : AddResult
    data object Unreadable : AddResult
}
const val MAX_FILES_BYTES = 25L * 1024 * 1024
```
`addFile` schreibt in `<uuid>.part`, benennt um und legt erst dann die Zeile an. Es bricht ab, sobald die Summe des Entwurfs über `MAX_FILES_BYTES` steigt. Dateinamen auf dem Gerät sind immer eine UUID, der Name der Datei steht nur in der Datenbank. `original` ist das unverkleinerte Bild, es wandert mit in den Ordner. Gezählt wird immer die Datei, die hinausgeht. `save` kürzt den Text nicht.

- [x] Fehlschlagende Tests schreiben:
  - `survivesRestart`: speichern, Datenbank schließen und neu öffnen → Text, Empfänger mit Namen, Betreff und Datei gleich.
  - `limit`: 24 MB liegen an, 2 MB kommen dazu → `TooLarge`, keine Zeile, keine Datei. Eine Quelle ohne bekannte Größe, die nie endet → bricht nach der Grenze ab.
  - `diskFull`: `fill` wirft mitten drin `IOException` wegen vollem Speicher → `NoSpace`, keine `.part`-Datei bleibt, der Entwurf ist unverändert.
  - `queuedIsReadOnly`: Entwurf im Postausgang → `save`, `removeFile` und `discard` ändern nichts.
  - `discardCleans`: verwerfen → Zeilen und Ordner weg, die Dateien anderer Entwürfe bleiben.
  - `pendingFiles`: `addPending`, Datenbank neu öffnen → `LOADING` steht noch da. `fillFile` klappt → `READY`, wirft → `FAILED`, der Entwurf bleibt.
  - `strangeName`: Name `../../a/b.pdf` → Datei liegt im Ordner des Entwurfs.
- [x] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): keep drafts on the device`

#### Aufgabe 3: Die fertige Mail bauen

**Dateien:** Neu: `MAIL/send/MimeBuilder.kt`. Ändern: `RULES/Recipients.kt`. `core/rules` bleibt ohne Android. Test: `MimeBuilderTest`, `RecipientsTest`.

**Liefert:**
```kotlin
// RULES/Recipients.kt
/** Splits at commas, semicolons and line breaks outside quotes and angle brackets. */
fun parseAddresses(input: String): List<Recipient>
/** Address with an ASCII domain, or null if nobody could get mail there. */
fun usableAddress(address: String): String?

// MAIL/send/MimeBuilder.kt
data class ComposedMail(
    val messageId: String, val date: Long, val from: Recipient,
    val to: List<Recipient>, val cc: List<Recipient>, val bcc: List<Recipient>,
    val subject: String, val inReplyTo: String?, val references: List<String>,
    val text: String, val html: String?, val files: List<ComposedFile>,
)
data class ComposedFile(val file: File, val name: String, val mime: String, val contentId: String?)
fun newMessageId(fromAddress: String): String          // "<uuid@domain>"
object MimeBuilder {
    /** [withBcc] only for Outlook, which reads the recipients from the mail itself. */
    fun write(mail: ComposedMail, withBcc: Boolean, withFiles: Boolean, out: OutputStream)
}
```
Aufbau wie `src-tauri/src/smtp/mod.rs`: `mixed` → `alternative`(Text, `related`(HTML, Bilder mit `contentId`)) → Anhänge. Unnötige Ebenen fallen weg. Texte sind `quoted-printable` oder `base64`, die ganze Mail ist ASCII mit CRLF. `X-Prudii-Id` trägt die UUID der Message-ID, nur bei `withBcc = true`. Keine Angabe zu Gerät, App-Version oder Rechnername. Die Dateien werden beim Schreiben gelesen, nie ganz in den Speicher.

`usableAddress` prüft mit `^[^\s@]+@[^\s@]+\.[^\s@]+$` wie der PC, wandelt die Domain mit `java.net.IDN` um und lehnt Zeichen außerhalb von ASCII vor dem `@` ab.

- [x] Fehlschlagende Tests schreiben:
  - `sameBytesParsedBack`: Mail mit Umlauten, Emoji, chinesischem Betreff, zwei Anhängen (Name `Übersicht – März.pdf`) und Cc → `parseRawMail` liefert Betreff, Text, Namen und Größen gleich.
  - `noHiddenRecipients`: `withBcc = false` → die Adresse steht nirgends in den Bytes. `withBcc = true` → genau einmal in `Bcc`.
  - `headerInjection`: Betreff, Name des Empfängers und Dateiname mit `\r\nBcc: x@example.test` → keine neue Kopfzeile.
  - `threading`: `In-Reply-To` und 40 `References` → gefaltet, keine Zeile über 998 Zeichen, Reihenfolge gleich.
  - `noDeviceTraces`: Kopfzeilen sind genau `Message-ID`, `Date`, `From`, `To`, `Cc`, `Subject`, `In-Reply-To`, `References`, `MIME-Version` und die des Aufbaus. Rechts vom `@` der Message-ID steht die Domain des Absenders.
  - `plainOnly`: ohne HTML und ohne Dateien → eine einzige Ebene `text/plain; charset=utf-8`.
  - `bigFile`: 20 MB Anhang bei 64 MB Heap → läuft durch.
  - `parse`: `"Klein, Mara" <mara@example.test>; b@example.test` + Zeilenumbruch + `c@example.test` → drei Adressen, erster Name `Klein, Mara`. `müller@example.test`, `a@b`, `a b@example.test` → `usableAddress` ist `null`. `a@münchen.example.test` → Domain in ASCII.
- [x] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): build outgoing mails`

#### Aufgabe 4: Zustände des Postausgangs

**Dateien:** Neu: `DATA/OutboxStore.kt`. Ändern: `DATA/db/OutboxDao.kt`. Test: `OutboxStoreTest`.

**Liefert:**
```kotlin
class OutboxStore(db: AppDatabase, root: File /* filesDir/outbox */, drafts: File, clock: () -> Long, val owner: String /* new for every process */) {
    /** [write] fills the mail file. The row exists only after the file is complete. */
    suspend fun queue(draftId: Long, messageId: String, delayMillis: Long, write: suspend (File) -> Unit): QueueMail
    /** Undo and edit. Only QUEUED with handedOver = false, or FAILED. True: it is a draft again. */
    suspend fun backToDraft(id: Long): Boolean
    /** QUEUED, FAILED or UNCERTAIN, never while SENDING. Deletes mail, draft and files. */
    suspend fun discard(id: Long): Boolean
    suspend fun claimNext(accountId: String): OutboxEntity?
    suspend fun setRemote(id: Long, remoteId: String?, ready: Boolean)
    /** Throws if the row is not ours any more. */
    suspend fun handOver(id: Long)
    suspend fun sent(id: Long, filed: Boolean)
    /** [canLook] false: checks = MAX_CHECKS, the user is asked at once. */
    suspend fun unclear(id: Long, canLook: Boolean)
    /** SENDING -> QUEUED, handedOver = false: the server certainly did not take it. */
    suspend fun later(id: Long, notBefore: Long, reason: OutboxReason?, countAttempt: Boolean)
    suspend fun failed(id: Long, reason: OutboxReason)
    /** All waiting mails of the account and the one we hold: FAILED with LOGIN. QUEUED with handedOver: UNCERTAIN. */
    suspend fun loginRefused(accountId: String)
    /** Signed in again: FAILED with LOGIN goes back to QUEUED. */
    suspend fun loginBack(accountId: String)
    /** The user wants it sent again: QUEUED; after UNCERTAIN handedOver stays true, so the run looks first. */
    suspend fun resend(id: Long): Boolean
    /** After resend: looked again, it is not in Sent. Only while SENDING and ours. */
    suspend fun clearHandOver(id: Long)
    /** The user says it has arrived: SENT, the copy is still to be filed. */
    suspend fun arrived(id: Long): Boolean
    /** Looked for it. [count] false: could not look. */
    suspend fun checked(id: Long, notBefore: Long, count: Boolean)
    suspend fun copyLater(id: Long, notBefore: Long)
    suspend fun copyFailed(id: Long)     // stays SENT, reason COPY
    suspend fun retryCopy(id: Long)
    suspend fun filed(id: Long)          // removes row, mail file, draft and its files
    /** SENDING of another owner: handedOver ? UNCERTAIN : QUEUED. */
    suspend fun recover()
    fun all(): Flow<List<OutboxItem>>
    /** Everything the runner has to do next, and when. Null: nothing. */
    suspend fun nextWork(): Long?
    suspend fun isSending(): Boolean     // for the updater in stage 8
    suspend fun sweep()                  // files without a row, older than one hour
}
data class OutboxItem(val mail: OutboxEntity, val recipients: List<Recipient>, val subject: String, val bytes: Long)
/** UNCERTAIN, and checks == MAX_CHECKS or unclear for 15 minutes. */
fun OutboxItem.asks(now: Long): Boolean
const val MAX_CHECKS = 3
sealed interface QueueMail { data class Queued(val id: Long) : QueueMail; data object AlreadyQueued : QueueMail; data object NoSpace : QueueMail; data object DraftGone : QueueMail }
const val MAX_WAIT_MILLIS = 60 * 60 * 1000L
```
`claimNext` nimmt die älteste fällige Zeile: `notBefore <= now` **oder** `notBefore > now + MAX_WAIT_MILLIS` (die Uhr wurde zurückgestellt). Jede Änderung prüft in ihrem `WHERE` den erwarteten Zustand und bei `SENDING` auch `owner`. `backToDraft` und `discard` legen eine vorhandene `remoteId` in `outbox_cleanup`. `sent`, `arrived` und `resend` setzen `attempts` auf 0. `nextWork` übergeht Mails, die nur noch auf den Nutzer warten.

- [x] Fehlschlagende Tests schreiben:
  - `claimedOnce`: 20 gleichzeitige `claimNext` für eine Zeile, auch über zwei `OutboxStore` mit verschiedenem `owner` → genau einer bekommt sie.
  - `queuedOnce`: zweimal `queue` für denselben Entwurf zugleich → eine Zeile, eine Datei, einmal `AlreadyQueued`.
  - `undoOrSend`: `backToDraft` und `claimNext` zugleich, 200 Durchläufe → nie beides erfolgreich.
  - `crashBefore`, `crashAfter`: `SENDING` ohne und mit `handedOver`, neuer `owner`, `recover` → `QUEUED` beziehungsweise `UNCERTAIN`. Zeilen des eigenen `owner` bleiben.
  - `neverBackByItself`: für jeden Zustand mit `handedOver = true` jede Methode außer `resend` und `later` aufrufen → nie `QUEUED`. `later` wirkt nur bei `SENDING` mit eigenem `owner`.
  - `loginBothWays`: je eine Zeile `QUEUED`, eigene `SENDING`, `QUEUED` mit `handedOver`, dazu ein zweites Konto → `loginRefused` ergibt `FAILED(LOGIN)`, `FAILED(LOGIN)`, `UNCERTAIN`, unverändert. `loginBack` → nur die beiden ersten wieder `QUEUED`.
  - `clockSetBack`: `notBefore` liegt 3 Stunden voraus → fällig. 30 Minuten voraus → nicht fällig.
  - `halfFile`: `write` wirft wegen vollem Speicher → `NoSpace`, keine Zeile, keine Datei, der Entwurf lässt sich weiter bearbeiten.
  - `filedCleans`: → Zeile, `.eml`, Entwurf und Dateien weg.
  - `outlookDraftRemembered`: Zeile mit `remoteId`, `backToDraft` → Eintrag in `outbox_cleanup`.
- [x] Rot sehen, umsetzen, Prüfung grün. Unabhängige Prüfung von 7A, 9.7 ergänzen. Commit: `feat(android): outbox states`

---

### Worker 7B: Versandwege

`ART: bau`, Sonnet, medium. Aufgaben 5 bis 7. Nichts davon ist schon mit der App verdrahtet.

#### Aufgabe 5: SMTP

**Dateien:** Neu: `MAIL/send/{MailSender,SmtpSender}.kt`. Ändern: `MAIL/smtp/SmtpClient.kt` (Verbindung und Anmeldung gemeinsam nutzen, `SIZE` merken). Test: `SmtpSenderTest`, `ScriptedSmtpServer` (kann an jeder Stelle abbrechen, schweigen oder ablehnen und merkt sich angenommene Mails).

**Liefert:**
```kotlin
class OutgoingMail(
    val accountId: String, val messageId: String, val from: String,
    val recipients: List<String>,        // envelope: to, cc and bcc, each once
    val bcc: List<String>,
    val source: File, val files: List<ComposedFile>,
    /** Writes the mail without files, for large Outlook mails. */
    val writeSlim: (OutputStream) -> Unit,
    val remoteId: String?, val remoteReady: Boolean,
)
interface SendSteps {
    suspend fun remote(id: String?, ready: Boolean)
    /** Must return before the mail can reach the server. */
    suspend fun handOver()
}
sealed interface SendResult {
    data object Sent : SendResult
    /** Handed over, but no answer. */
    data object Unclear : SendResult
    /** Certainly not sent; another try may work. Offline does not count as an attempt. */
    data class Later(val offline: Boolean, val notBefore: Long? = null) : SendResult
    data class Refused(val reason: OutboxReason) : SendResult
    data object NeedsLogin : SendResult
}
interface MailSender { suspend fun send(mail: OutgoingMail, messageId: String, steps: SendSteps): SendResult }
class SmtpSender(login: suspend (accountId: String) -> SmtpConfig?, …) : MailSender
```
`steps` ergänzt die Schnittstelle aus Abschnitt 4, weil sonst niemand den Moment der Übergabe speichern könnte.

| Moment | Ergebnis |
|---|---|
| Kein `SmtpConfig` | `Refused(NO_SERVER)` |
| Keine Verbindung, TLS-Fehler, Abbruch oder Fehler von `handOver()` vor dem abschließenden Punkt | `Later`, Verbindung schließen, Punkt nie senden |
| Anmeldung 5xx | `NeedsLogin`, genau ein Versuch (bei OAuth nach einmal erneuertem Token) |
| Größe über `SIZE` | `Refused(TOO_LARGE)`, ohne `MAIL FROM` |
| `RCPT` 5xx bei einem Empfänger | `RSET`, `Refused(RECIPIENT)`, kein `DATA` |
| Antwort nach dem Punkt: 250 / 4xx / 5xx | `Sent` / `Later` / `Refused`: 552 und 523 → `TOO_LARGE`, 550, 553 → `RECIPIENT`, sonst `REJECTED` |
| 4xx an anderer Stelle | `Later` |
| Nach dem Punkt: Abbruch, Zeitlimit, unlesbare Antwort, Abbruch der Coroutine | `Unclear` |

Zeilen, die mit einem Punkt beginnen, bekommen einen zweiten. Auf die Antwort nach dem Punkt wartet die App 5 Minuten, sonst gelten die Zeiten von `SocketSmtpClient`. Ein Fehler bei `QUIT` ändert nichts.

- [x] Fehlschlagende Tests schreiben:
  - `cutEverywhere`: Der Server bricht nacheinander nach jedem Befehl, mitten in `DATA` und nach dem Punkt ab → bis vor den Punkt `Later` und der Server hat nichts angenommen, danach `Unclear`.
  - `markBeforeDot`: In dem Moment, in dem `handOver` läuft, hat der Server den abschließenden Punkt noch nicht gesehen. Wirft `handOver`, sieht er ihn nie.
  - `cancelled`: Coroutine vor dem Punkt abgebrochen → `CancellationException`, nichts angenommen. Nach dem Punkt → `Unclear` kommt trotz Abbruch beim Aufrufer an.
  - `answers`: jede Zeile der Tabelle.
  - `oneBadRecipient`: drei Empfänger, der zweite 550 → `Refused(RECIPIENT)`, kein `DATA`.
  - `dots`: Text mit Zeilen `.` und `..x` → kommt gleich an.
  - `envelope`: Bcc steht in `RCPT TO`, nicht in den Daten. Dieselbe Adresse in An und Cc → ein `RCPT`.
  - `noSecretsInErrors`: Serverantwort mit einer Adresse → steht in keinem Ergebnis und keiner Ausnahme.
- [x] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): send over smtp`

#### Aufgabe 6: Outlook über Graph

**Dateien:** Neu: `MAIL/send/GraphSender.kt`. Ändern: `MAIL/graph/{GraphModels,GraphClient}.kt`, `android/core/mail/src/testFixtures/…/graph/FakeGraphMailbox.kt`. Test: `GraphSenderTest`, `GraphClientTest`.

**Liefert:**
```kotlin
// GraphMailClient gets:
suspend fun createDraft(token: String, mime: File): String            // immutable id
suspend fun addFile(token: String, draftId: String, file: ComposedFile)
/** Exactly one request, never repeated by OkHttp. */
suspend fun sendDraft(token: String, draftId: String)
/** Null: gone. */
suspend fun draftState(token: String, id: String): DraftState?        // DraftState(isDraft: Boolean, folderId: String)
suspend fun idsByMessageId(token: String, messageId: String): List<Pair<String, DraftState>>
suspend fun idsByOwnHeader(token: String, value: String): List<String>    // last 50 in Sent Items
class GraphSender(calls: GraphCalls, …) : MailSender
const val MIME_LIMIT = 3_000_000L
```
Ablauf von `GraphSender.send`:
1. `remoteReady` → `draftState`: noch Entwurf → weiter bei 4; kein Entwurf mehr → `Sent`; weg → `remote(null, false)` und weiter bei 3. Eine `remoteId` ohne `remoteReady` → diesen Entwurf löschen, `remote(null, false)`.
2. Beim zweiten Versuch ohne `remoteId`: über `idsByMessageId` liegen gebliebene Entwürfe suchen und löschen (nur mit `isDraft = true`).
3. Entwurf anlegen. `source` bis `MIME_LIMIT` als Ganzes, sonst `writeSlim` und jede Datei einzeln: unter 3 MB direkt, größere über eine Upload-Sitzung. Erst nach der letzten Datei `remote(id, true)`.
4. `handOver()`, dann `sendDraft`.

Alles vor Schritt 4 ergibt bei Netzfehlern und 5xx `Later`, bei 400 `Refused(REJECTED)`, bei 413 `Refused(TOO_LARGE)`, bei endgültigem 401 `NeedsLogin`, bei 429 `Later` mit der Zeit aus `Retry-After`. In Schritt 4: 202 → `Sent`; 429 → `Later`; 400, 403, 413 → `Refused`; **alles andere, auch 404, 5xx und der Abbruch der Coroutine, → `Unclear`**. Nach 401 erneuert `GraphCalls` das Token und fragt einmal neu, das ist sicher, weil 401 nichts gesendet hat.

Die Adresse der Upload-Sitzung bekommt kein `Authorization`, muss HTTPS sein und steht nie in Logs. `Later` und `Refused` nach gesetztem `handOver` heben die Marke im `OutboxStore` wieder auf (`later`, `failed`), weil der Server die Mail ausdrücklich nicht genommen hat.

- [x] Fehlschlagende Tests schreiben:
  - `lostAnswer`: MockWebServer nimmt `/send` an und trennt → `Unclear`, genau **eine** Anfrage. Dasselbe mit Trennen vor dem Lesen der Anfrage.
  - `idBeforeSend`: Reihenfolge `createDraft`, `remote(id, true)`, `handOver`, `/send`.
  - `smallAndLarge`: 2 MB → eine MIME-Anfrage in Base64. 10 MB in drei Dateien, eine davon 6 MB → MIME ohne Dateien, zwei direkte Anhänge, eine Upload-Sitzung mit richtigen Bereichen. Bcc ist in beiden Fällen dabei.
  - `draftDeletedElsewhere`: `remoteReady`, der Entwurf ist am Server weg → neuer Entwurf, eine Mail. Er ist schon gesendet → `Sent` ohne `/send`.
  - `appDiedWhileUploading`: `remoteId` ohne `remoteReady` → alter Entwurf gelöscht, neuer angelegt, eine Mail.
  - `lostDraftAnswer`: Antwort auf `createDraft` verloren, zweiter Versuch → der erste Entwurf wird gefunden und gelöscht.
  - `answers`: jede Antwort aus dem Absatz oben.
  - `uploadWithoutToken`: Anfrage an die Sitzungs-Adresse ohne `Authorization`; Adresse mit `http://` → `Refused(REJECTED)`.
- [x] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): send outlook mails`

#### Aufgabe 7: „Gesendet“: suchen und ablegen

**Dateien:** Neu: `MAIL/send/{SentBox,ImapSentBox,GraphSentBox,Pop3SentBox}.kt`. Ändern: `MAIL/imap/{ImapMailbox,ImapSession}.kt` (`APPEND`), `MAIL/pop3/{Pop3Store,Pop3Syncer}.kt`. Test: `ImapSentBoxTest`, `GraphSentBoxTest`, `Pop3SentBoxTest`, `ImapMailboxTest`.

**Liefert:**
```kotlin
enum class Lookup { FOUND, MISSING, UNKNOWN }          // UNKNOWN: offline or no login. No Sent folder: MISSING
enum class Filed { DONE, LATER, NO_FOLDER }
interface SentBox {
    /** False: the kind has nothing to look at, so the app asks at once (POP3). */
    val canLook: Boolean
    suspend fun find(mail: OutgoingMail): Lookup
    suspend fun file(mail: OutgoingMail): Filed
}
// ImapMailbox gets:
suspend fun append(path: String, flags: Set<String>, receivedAt: Long, bytes: Long, write: (OutputStream) -> Unit)
```

| Art | `find` | `file` |
|---|---|---|
| IMAP | `uidsByMessageId` im Ordner mit der Rolle `SENT` | erst `find`; `FOUND` → `DONE`, sonst `APPEND` mit `\Seen` |
| Gmail | wie IMAP | immer `DONE` |
| Outlook | 1. `draftState(remoteId)`: `isDraft = false` → `FOUND`. 2. `idsByMessageId`, nur `isDraft = false`. 3. `idsByOwnHeader`. Noch Entwurf oder nichts → `MISSING` | immer `DONE` |
| POP3 | – (`canLook = false`) | Quelle in `Pop3Files`, Mail im Ordner „Gesendet“ (gelesen), Zeile in `pop3_mails` mit `uidl = null`, `quiet = true` |

`LOCAL_FOLDERS` bekommt `SENT`, vorhandene POP3-Konten erhalten den Ordner beim nächsten Abruf oder Ablegen. `Pop3SentBox.file` läuft unter `AccountLocks`, IMAP und Graph brauchen das nicht. Die abgelegte Kopie beginnt mit einer Zeile `Bcc`, wenn es verdeckte Empfänger gab: Der Absender soll sie später noch sehen. Die gesendete Datei bleibt dabei unverändert.

- [x] Fehlschlagende Tests schreiben:
  - `oneCopy`: IMAP zweimal `file` → eine Mail in „Gesendet“, gelesen. Verbindung bricht nach `APPEND` vor der Antwort ab, danach wieder `file` → eine.
  - `serverWasFaster`: Server hat die Mail schon abgelegt → kein `APPEND`.
  - `gmailAndOutlookNoCopy`: keine schreibende Anfrage.
  - `appendExactBytes`: Umlaute und 5 MB → der Server hat dieselben Bytes; Bcc steht nur in der Kopie.
  - `sentFolderByRole`: Ordner heißt „Gesendete Objekte“ mit der Marke `\Sent` → gefunden. Kein solcher Ordner → `MISSING` beziehungsweise `NO_FOLDER`, sonst käme „Erneut senden“ nie weiter.
  - `outlookFound`: gleiche ID, `isDraft = false` → `FOUND`. Message-ID geändert und ID weg, eigenes Kopfzeilenfeld da → `FOUND`. Noch Entwurf → `MISSING`.
  - `pop3Copy`: Kopie im Ordner „Gesendet“, überlebt `Pop3Files.sweep` und drei Abrufe, Anhänge lassen sich öffnen.
  - `pop3ToMyself`: Mail an die eigene Adresse → eine im Posteingang, eine in „Gesendet“. Auch wenn der Server danach neue UIDLs vergibt, verbindet die App die beiden nicht.
- [x] Rot sehen, umsetzen, Prüfung grün. Unabhängige Prüfung von 7B, 9.7 ergänzen. Commit: `feat(android): find and file sent mails`

---

### Worker 7C: Postausgang

`ART: bau`, Sonnet, medium. Aufgaben 8 bis 10.

#### Aufgabe 8: Der Versandlauf

**Dateien:** Neu: `SYNC/OutboxRunner.kt`. Test: `OutboxRunnerTest`.

**Liefert:**
```kotlin
class OutboxRunner(
    store: OutboxStore,
    sender: (accountId: String) -> MailSender?, sentBox: (accountId: String) -> SentBox?,
    mail: suspend (OutboxEntity) -> OutgoingMail?, cleanup: suspend () -> Unit,
    needsLogin: (accountId: String) -> Boolean, clock: () -> Long,
) {
    /** Until nothing is due. Returns when to run again, null: never. */
    suspend fun run(): Long?
}
val RETRY_STEPS = listOf(1, 5, 15, 30, 60)      // minutes, then always 60
val CHECK_STEPS = listOf(10, 60, 300)           // seconds
const val MAX_SEND_ATTEMPTS = 10
const val MAX_SLOW_ATTEMPTS = 3
const val ATTEMPT_LIMIT_MILLIS = 8 * 60_000L     // until handOver
```
Ein Lauf:
1. Einmal je Prozess `recover()`, vor dem ersten `claimNext`.
2. Je Konto nacheinander, Konten nebeneinander: `claimNext`. Konten mit `needsLogin`: `loginRefused` ohne Versuch.
3. Trägt die Zeile noch `handedOver` (nach „Erneut senden“), zuerst `find`: `FOUND` → `sent(filed = true)`, `UNKNOWN` → `unclear`, `MISSING` → `clearHandOver` und senden. Bei `canLook = false` gleich `clearHandOver` und senden.
4. Senden mit `ATTEMPT_LIMIT_MILLIS`. `Sent` → `sent`, `Unclear` → `unclear`, `Refused` → `failed`, `NeedsLogin` → `loginRefused`. `Later` → `later`: offline ohne Zählung, sonst nach `RETRY_STEPS`, nach `MAX_SEND_ATTEMPTS` `failed(NO_ANSWER)`. Das Zeitlimit gilt nur bis `handOver` und ergibt `later` mit dem Grund `TOO_SLOW`; ist `attempts` dann `MAX_SLOW_ATTEMPTS` oder mehr, `failed(TOO_SLOW)`.
5. `UNCERTAIN` mit weniger als `MAX_CHECKS` Blicken: `find` nach `CHECK_STEPS`. `UNKNOWN` zählt nicht als Blick. `FOUND` → `sent(filed = true)`. Bei `canLook = false` stattdessen `unclear(canLook = false)`.
6. `SENT` ohne `filed`: `file`. `DONE` → `filed`. `LATER` → `copyLater` nach `RETRY_STEPS`, nach 10 Versuchen oder bei `NO_FOLDER` `copyFailed`.
7. `cleanup` löscht die Entwürfe aus `outbox_cleanup` am Server, aber nur solche mit `isDraft = true`. 404 gilt als erledigt.

Ergebnisse von `Sent` und `Unclear` werden mit `NonCancellable` gespeichert. Wann die App den Nutzer fragt, sagt `asks` (Aufgabe 4).

- [ ] Fehlschlagende Tests schreiben:
  - `twoWorkers`: zwei `run()` zugleich, 20 Mails → der Server hat 20, jede Message-ID einmal.
  - `killedAnywhere`: Prozess nach jedem Schritt aus Punkt 4 „beendet“ (neuer Runner, neuer `owner`) → der Server hat höchstens eine Mail; ist sie nicht dort, wartet sie oder die App fragt.
  - `unclearThenFound`: Antwort verloren, der Server hat abgelegt → `SENT` beim ersten Blick, keine zweite Mail. Für IMAP, Gmail und Outlook.
  - `unclearNotFound`: drei Blicke ohne Treffer → `asks`, danach 100 Läufe → keine weitere Mail.
  - `pop3AsksAtOnce`: ohne Blick `asks`.
  - `resendLooksFirst`: „Erneut senden“, die Mail liegt inzwischen in „Gesendet“ → keine zweite. Liegt sie nicht da → genau eine weitere mit derselben Message-ID. Ebenso bei POP3 und bei einem IMAP-Konto ohne Ordner „Gesendet“.
  - `offline`: 50 Läufe ohne Netz → `attempts = 0`, `QUEUED`.
  - `loginOnce`: 5 wartende Mails, Anmeldung abgelehnt → eine Anmeldung am Server, 5-mal `FAILED(LOGIN)`. Mails anderer Konten gehen hinaus.
  - `slow`: Hochladen dauert länger als das Limit → dreimal, dann `FAILED(TOO_SLOW)`.
  - `copyFails`: `file` schlägt dreimal fehl, dann klappt es → eine Mail am Server, eine Kopie.
  - `keepsOrder`: drei Mails eines Kontos → Ankunft in der Reihenfolge des Einreihens.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): run the outbox`

#### Aufgabe 9: Worker und Verdrahtung

**Dateien:** Neu: `SYNC/OutboxWorker.kt`, `APP/OutboxBridge.kt`. Ändern: `SYNC/{SyncCore,SyncLog}.kt`, `APP/AppSync.kt`, `APP/account/AccountLogins.kt`, `APP/account/AccountSetup.kt`. Test: `OutboxWorkerTest`, `AccountLoginsTest`, `AppSyncTest`.

**Liefert:**
```kotlin
class OutboxScheduler(context: Context) {
    /** Unique work "outbox-now", APPEND_OR_REPLACE, needs a network. Never REPLACE. */
    fun now(delayMillis: Long = 0)
    /** Unique work "outbox-later", REPLACE. It sends nothing, it only calls now(). */
    fun later(delayMillis: Long)
}
class OutboxWorker : CoroutineWorker        // runs OutboxRunner, then later(next - now)
// AccountLogins
suspend fun smtp(accountId: String): SmtpConfig?
// OutboxBridge, in AppSync.outbox
suspend fun queue(draftId: Long): QueueMail      // builds the mail, delay UNDO_MILLIS
fun items(): Flow<List<OutboxItem>>
suspend fun undo(id: Long): Boolean
suspend fun resend(id: Long); suspend fun retryCopy(id: Long); suspend fun hide(id: Long); suspend fun arrived(id: Long); suspend fun discard(id: Long); suspend fun edit(id: Long): Long?
suspend fun isSending(): Boolean
```
`smtp` und `AccountSetup` bauen `SmtpConfig` an derselben Stelle. `OutboxScheduler.now()` rufen auf: Einreihen, „Erneut senden“, App-Start, Netz wieder da (der vorhandene Netz-Rückruf in `AppSync`), nach neuer Anmeldung (vorher `loginBack`) und nach jedem Abruf, aber nur, wenn `nextWork()` etwas fällig meldet. Nach `SENT` holt die App bei IMAP, Gmail und Outlook den Ordner „Gesendet“ (`syncFolder`), damit die Mail dort erscheint. Neue Log-Wörter: `sent`, `send-unclear`, `send-refused`, `send-later`.

- [ ] Fehlschlagende Tests schreiben:
  - `neverCancelsItself`: während ein Versand läuft, `now()` und `later()` aufrufen → er läuft zu Ende.
  - `laterDoesNotBlock`: eine Mail wartet 60 Minuten, eine neue kommt dazu → die neue geht gleich hinaus.
  - `flightMode`: 20 Mails je Kontoart ohne Netz einreihen, Prozess beenden, neu starten, Netz an → der Server hat genau 20 je Art, der Postausgang ist leer.
  - `undoInTime`: `queue`, nach 4 s `undo` → nichts gesendet, der Entwurf ist da. Nach dem Senden → `false`.
  - `smtpLogin`: Passwort-Konto, App-Passwort bei Gmail, OAuth bei Gmail, Outlook → passender `SmtpConfig` beziehungsweise `null`. Gleiche Werte wie bei der Prüfung in der Einrichtung.
  - `signedInAgain`: zwei Mails auf `FAILED(LOGIN)`, neu anmelden → beide gehen einmal hinaus.
  - `wifiOnlyStillSends`: Konto mit „Nur im WLAN“ im Mobilnetz → gesendet.
  - `logHasNoContent`: Protokoll nach Erfolg, Ablehnung und unklarem Ausgang → nur Wörter aus `SyncWord.all`.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): send in the background`

#### Aufgabe 10: Meldung und Konto löschen

**Dateien:** Neu: `APP/OutboxNotifier.kt`. Ändern: `APP/{AppSync,AppSettings}.kt`, die Lösch-Nachfrage in `ACC`. Test: `OutboxNotifierTest`, `AppSyncTest`.

**Liefert:** Kanal `outbox`, Meldungs-ID 4 mit der Kennung `outbox:<accountId>`. Texte: „1 Mail wurde nicht gesendet“ und „Bei 1 Mail ist unklar, ob sie angekommen ist“, dazu der Name des Kontos, nie Empfänger oder Betreff. Sie erscheint, wenn die App nicht offen ist, einmal je Mail und Zustand, und öffnet den Postausgang. Ist nichts mehr offen, verschwindet sie.

Konto löschen: Die Nachfrage nennt wartende Mails und Entwürfe zusammen mit den wartenden Aktionen. Das Löschen wartet einen laufenden Versand ab (höchstens 30 s, danach bricht es ihn ab; ob die Mail noch hinausging, ist dann offen) und entfernt dann Zeilen, `.eml`, Entwurfsordner und Meldung.

- [ ] Fehlschlagende Tests schreiben:
  - `onceEach`: `FAILED` und `asks` → je eine Meldung, der nächste Lauf meldet nicht noch einmal. Erledigt → weg.
  - `noDetails`: Meldung enthält weder Adresse noch Betreff.
  - `deleteAccount`: zwei Mails im Postausgang, ein Entwurf mit Datei → die Nachfrage nennt 3; danach sind Zeilen und Dateien weg, die eines zweiten Kontos bleiben.
  - `deleteWhileSending`: Löschen während des Hochladens → kein Absturz, keine Zeile bleibt, es wird nichts neu eingereiht.
- [ ] Rot sehen, umsetzen, Prüfung grün. Unabhängige Prüfung von 7C, 9.7 ergänzen. Commit: `feat(android): tell about unsent mails`

---

### Worker 7D: Verfassen

`ART: bau`, Sonnet, medium. Aufgaben 11 bis 14.

#### Aufgabe 11: Schreiben und Entwurf

**Dateien:** Neu: `android/feature/compose/build.gradle.kts`, `COMP/{ComposeModels,ComposeViewModel,ComposeScreen}.kt`, `APP/ComposeBridge.kt`, `res/values*/strings.xml`. Ändern: `android/settings.gradle.kts`, `android/app/build.gradle.kts`, `APP/{MailNavigation,MainActivity}.kt`, `INBOX/{MailLayout,FolderRail}.kt`. Test: `ComposeViewModelTest`, `ComposeScreenTest`, `MailNavigationTest`, dazu `LayoutTest`, `StringsTest`, `DarkTextTest` im neuen Modul.

**Liefert:**
```kotlin
interface ComposeHost {
    fun draft(id: Long): Flow<DraftWithFiles?>
    fun accounts(): Flow<List<SenderAccount>>          // id, address, title, color, canSend
    suspend fun save(draft: DraftEntity): Boolean
    suspend fun discard(draftId: Long)
    suspend fun suggestions(typed: String): List<Recipient>
    suspend fun addFile(draftId: Long, uri: Uri): AddResult
    suspend fun removeFile(fileId: Long)
    suspend fun useOriginal(fileId: Long, on: Boolean)
    suspend fun send(draftId: Long): QueueMail
}
// MailNavigation
data class Compose(val draftId: Long) : Screen
data object Outbox : Screen
data object Drafts : Screen
```
Der Bildschirm nach Mockup Zeile 356-357: Von (mit Farbe, wählbar), An, „Cc Bcc“, Betreff, Text; oben [Schließen], [Datei anhängen], [Senden] und der Stand „Gespeichert 14:35“. „Senden“ ist bis Aufgabe 14 ausgeschaltet. Textbreite höchstens 840 dp.

Gespeichert wird 500 ms nach der letzten Änderung, sofort bei `onStop` und beim Schließen. `SavedStateHandle` enthält nur die Entwurfs-ID. Schließen mit Inhalt behält den Entwurf und zeigt „Entwurf gespeichert“. Ein leerer Entwurf (kein Empfänger, kein Betreff, keine Datei, Text leer oder nur Signatur) wird entfernt. „Entwurf verwerfen“ steht im Menü und fragt nach.

Neu verfassen: runder Knopf im Posteingang, Knopf in der Leiste (Mockup Zeile 443), Strg+N. Absender ist das gerade gewählte Konto, bei „Alle“ das zuletzt benutzte, sonst das erste.

- [ ] Fehlschlagende Tests schreiben:
  - `killedAfterTyping`: tippen, 600 ms warten, Prozess neu → alles da. Tippen, sofort `onStop` → alles da.
  - `rotation`: drehen mitten im Wort → Text, Cursor und Fokus gleich, kein zweiter Entwurf.
  - `emptyIsRemoved`, `closedIsKept`: wie oben beschrieben.
  - `saveFails`: `save` wirft → Hinweis „Entwurf konnte nicht gespeichert werden“, der Text bleibt stehen, der nächste Versuch läuft.
  - `accountGone`: Konto wird gelöscht, während der Entwurf offen ist → der Bildschirm schließt sich mit Hinweis, kein Absturz.
  - `encodeDecode`: neue Bildschirme überstehen einen Neustart; ein alter gespeicherter Stapel wird weiter gelesen.
  - `ctrlN`: öffnet einen Entwurf, auch zweimal schnell hintereinander nur einen.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): write drafts`

#### Aufgabe 12: Empfänger

**Dateien:** Neu: `COMP/RecipientField.kt`, `DATA/RecipientSuggestions.kt`. Ändern: `DATA/db/MailDao.kt`. Test: `RecipientFieldTest`, `RecipientSuggestionsTest`.

**Liefert:** `suspend fun suggest(typed: String, limit: Int = 8): List<Recipient>` aus den Mails aller Konten: Empfänger aus „Gesendet“ und Absender außerhalb von Spam, Papierkorb, Gesendet und Entwürfe, ohne eigene Adressen und ohne als Betrug markierte Mails. Reihenfolge: schon angeschrieben zuerst, dann Häufigkeit, dann zuletzt. Gesucht wird im Anfang jedes Namensteils und der Adresse. Der Treffer ist hervorgehoben (Mockup Zeile 364-365).

Eine Adresse wird zum Chip bei Komma, Semikolon, Leerzeichen nach einer vollständigen Adresse, Eingabe, Wechsel des Felds und Einfügen (`parseAddresses`). Ungültige Chips sind rot und nennen den Grund. Rücktaste im leeren Feld markiert den letzten Chip, die zweite löscht ihn. Tippen auf einen Chip macht ihn wieder bearbeitbar.

- [ ] Fehlschlagende Tests schreiben:
  - `pasteList`: 30 Adressen aus einer Tabelle eingefügt → 30 Chips, Doppelte einmal.
  - `half`: „mara“ getippt und Feld gewechselt → roter Chip, der Text geht nicht verloren.
  - `ranking`: wie beschrieben; `%` und `_` in der Eingabe sind normale Zeichen.
  - `fast`: 50.000 Mails → Vorschlag in unter 100 ms auf dem Testrechner, ohne den Hauptthread zu blockieren.
  - `talkBack`: Chip nennt Name, Adresse, „ungültig“ und die Aktion „Entfernen“.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): recipients with suggestions`

#### Aufgabe 13: Anhänge und Bilder

**Dateien:** Neu: `COMP/{AttachSheet,FileRow}.kt`, `APP/ImagePrep.kt`. Ändern: `android/gradle/libs.versions.toml` (`androidx.exifinterface`, neueste stabile Version), `APP/ComposeBridge.kt`. Test: `ImagePrepTest`, `ComposeViewModelTest`.

**Liefert:**
```kotlin
data class PreparedImage(val file: File, val mime: String, val name: String, val locationRemoved: Boolean, val shrunk: Boolean)
/** Null: not a picture we can read; it is attached as it is. */
suspend fun prepareImage(source: File, name: String, mime: String, shrink: Boolean, folder: File): PreparedImage?
```
Werte aus 9.4, Punkt 14, sonst die Regeln aus `planImage` in `src/lib/imagePrep.ts`: PNG bleibt PNG, WebP und HEIC werden JPEG. GIF bleibt unverändert. Bilder werden verkleinert eingelesen (`inSampleSize`), nie in voller Größe. Unverkleinerte JPEG verlieren nur ihre Angaben zum Ort (`GPS…`, XMP), das Bild selbst wird nicht neu gerechnet. Ist das verkleinerte Bild größer als vorher, gilt das unverkleinerte.

Die App kopiert die Auswahl zuerst nach `cacheDir/compose` (höchstens 100 MB je Datei), bereitet Bilder vor und ruft dann `addFile`. Bei verkleinerten Bildern geht das bereinigte Original als `original` mit. Reste im Cache entfernt der nächste Start.

Auswahl nach Mockup Zeile 362-363: „Foto oder Video“ (Photo Picker) und „Datei“ (`OpenMultipleDocuments`). Keine neue Berechtigung. Zeile je Datei nach 360-361: „verkleinert · 6,8 MB → 1,2 MB“, „Original senden“, „Standort entfernt“, „Wird geladen …“, „Datei ist zu groß (max. 25 MB)“, „Gesamt: 1,4 MB“.

- [ ] Fehlschlagende Tests schreiben:
  - `shrinks`: JPEG 4000 × 3000 mit 6 MB → lange Kante 2048, richtige Drehung bei allen 8 Ausrichtungen, keine Angaben zum Ort.
  - `originalWithoutLocation`: „Original senden“ → gleiche Pixel, kein Ort, `locationRemoved = true`. Bild ohne Ort → `false`.
  - `brokenPicture`: Datei endet mitten im Bild → als normale Datei angehängt, kein Absturz.
  - `hugePicture`: 12000 × 9000 → kein `OutOfMemoryError`.
  - `videoHint`: Video → unverändert, Hinweis sichtbar, nie „Standort entfernt“.
  - `pickerSurvivesRotation`: Auswahl offen, drehen, Datei wählen → sie hängt am richtigen Entwurf.
  - `sourceGone`: Cloud-Datei lässt sich nicht lesen → Zeile „Konnte nicht geladen werden“ mit [Entfernen] und [Erneut versuchen].
  - `totalLimit`: Grenze gilt nach dem Verkleinern.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): attach files and pictures`

#### Aufgabe 14: Senden und Rückgängig

**Dateien:** Neu: `RULES/AttachmentReminder.kt`, `COMP/SendChecks.kt`. Ändern: `COMP/{ComposeViewModel,ComposeScreen}.kt`, `APP/{ComposeBridge,OutboxBridge,MainActivity}.kt`, `INBOX/MailNotice.kt`. Test: `AttachmentReminderTest`, `ComposeViewModelTest`, `SendFlowTest` (App).

**Liefert:**
```kotlin
/** [text] without quote and signature. */
fun mentionsAttachment(text: String): Boolean
sealed interface SendBlocker { NoRecipient; BadRecipient(address); FileLoading; FileFailed; TooLarge; NoServer }   // as data classes and objects
fun sendBlocker(draft: DraftWithFiles, account: SenderAccount): SendBlocker?
```
`mentionsAttachment` übernimmt Wortliste und Testfälle aus `attachmentReminder.ts` und `attachmentReminder.test.ts`. Trifft es zu und hängt keine Datei an, fragt die App „Anhang vergessen?“ (Mockup Zeile 366-367). Ein leerer Betreff hält nicht auf.

Ablauf: Knopf sofort sperren → Entwurf speichern → `queue` mit 5 s Verzögerung → Bildschirm schließen → Leiste „Nachricht wird gesendet …“ mit „Rückgängig“ für 5 s. „Rückgängig“ öffnet den Entwurf wieder. Ohne Netz folgt „1 Mail im Postausgang. Sie geht raus, sobald du online bist.“ (Zeile 317-322). Strg+Eingabe sendet. Fehlt der Postausgangsserver, führt der Hinweis zur Kontoseite.

- [ ] Fehlschlagende Tests schreiben:
  - `doubleTap`: zweimal tippen, oder Strg+Eingabe und Tippen im selben Moment → eine Zeile im Postausgang.
  - `undoBringsItBack`: → Entwurf offen mit Empfängern, Text und Dateien, der Server hat nichts.
  - `undoTooLate`: Versand hat begonnen → Hinweis „Wird schon gesendet“, kein Entwurf doppelt.
  - `latestTextIsSent`: tippen und sofort senden → das letzte Zeichen ist dabei.
  - `blockers`: jeder Fall hält auf und nennt den Grund; der Entwurf bleibt offen.
  - `noSpace`: `queue` gibt `NoSpace` → Meldung, der Entwurf bleibt offen, der Knopf geht wieder.
  - `reminderCases`: die Fälle vom PC in 7 Sprachen; das Wort nur im Zitat oder in der Signatur → keine Frage.
  - `leaveAppAfterSend`: Senden, App sofort schließen → nach 5 s gesendet.
- [ ] Rot sehen, umsetzen, Prüfung grün. Unabhängige Prüfung von 7D, 9.7 ergänzen. Commit: `feat(android): send with undo`

---

### Worker 7E: Antworten und Listen

`ART: bau`, Sonnet, medium. Aufgaben 15 bis 18.

#### Aufgabe 15: Antworten und Weiterleiten

**Dateien:** Neu: `RULES/ReplyRules.kt`, `APP/ReplyFactory.kt`. Ändern: `READ/{ReaderModels,ReaderScreen}.kt` samt Menü, `APP/{MainActivity,ComposeBridge}.kt`, `COMP/ComposeScreen.kt`. Test: `ReplyRulesTest`, `ReplyFactoryTest`, `ReaderScreenTest`, `ComposeScreenTest`.

**Liefert:**
```kotlin
// RULES/ReplyRules.kt
fun replySubject(subject: String): String        // never "Re: Re:", also after AW:, SV:, RE:
fun forwardSubject(subject: String): String
fun replyReferences(references: List<String>, inReplyTo: String?, messageId: String?): List<String>
data class ReplyRecipients(val to: List<Recipient>, val cc: List<Recipient>)
fun replyRecipients(all: Boolean, from: Recipient, replyTo: List<String>, recipients: List<String>, own: Set<String>): ReplyRecipients
// APP/ReplyFactory.kt
suspend fun create(mailId: Long, kind: DraftKind): Long?     // draft id; null: the mail is gone
const val MAX_QUOTE_CHARS = 200_000
```
- **Empfänger:** An ist `replyTo`, sonst der Absender. „Allen antworten“ setzt alle übrigen Empfänger ins Cc, ohne eigene Adressen und ohne Doppelte. Bei einer eigenen gesendeten Mail sind es ihre Empfänger. „Allen antworten“ erscheint nur, wenn es mehr als einen anderen Beteiligten gibt.
- **Absender** ist das Konto der Mail.
- **Bezug** wie `threading.ts`. Alte Mails ohne gespeicherte `references` nehmen nur ihre Message-ID. Weiterleitungen tragen keinen Bezug.
- **Zitat:** „Mara Klein schrieb um 14:28:“, bei älteren Mails mit Datum; beim Weiterleiten stehen Von, Datum, Betreff und An darüber. HTML kommt aus `HtmlSanitizer.clean(html, allowRemoteImages = false)`. Über `MAX_QUOTE_CHARS` wird nur der Text zitiert und gekürzt, mit dem Vermerk „Gekürzt“. Im Bildschirm ist das Zitat zugeklappt („Verlauf anzeigen“).
- **Weiterleiten** nimmt Anhänge und eingebettete Bilder über `PartCache` mit, jede Datei einzeln entfernbar. Sie stehen über `addPending` sofort im Entwurf und laden mit `fillFile`, auch nach einem Neustart weiter. Beim Antworten bleiben Anhänge und Bilder weg.
- **Knöpfe** nach Mockup Zeile 339-342, unten und im Menü. Tasten im Leser: R, A, F.
- **Tablet:** quer ab 1000 dp bleibt die Mail links stehen, der Entwurf ist rechts. Sonst volle Breite, Zitat unten (Zeile 446-449).

Beim Lesen einer alten Zeile (`complete = 0`) holt `MailContentLoader.complete` sie vorher; ohne Netz antwortet die App mit dem, was da ist.

- [ ] Fehlschlagende Tests schreiben:
  - `replyAll`: Absender, zwei An, zwei Cc, eigene Adresse in anderer Schreibweise → An 1, Cc 4 ohne die eigene. `Reply-To` gesetzt → ersetzt den Absender.
  - `replyToOwn`: eigene Mail aus „Gesendet“ → An sind ihre Empfänger, nicht ich.
  - `threads`: Antwort hat `In-Reply-To` und `References` in richtiger Reihenfolge; die gesendete Mail erscheint in derselben Unterhaltung.
  - `subjects`: „AW: Termin“ → „Re: Termin“, „Termin“ → „Re: Termin“, „Fwd: X“ weiterleiten → „Fwd: X“.
  - `hugeOriginal`: HTML mit 3 MB → Entwurf speichert, öffnet nach Neustart, Zitat gekürzt.
  - `quoteIsClean`: Original mit Skript, Formular und externem Bild → nichts davon in der gesendeten Mail.
  - `forwardFiles`: 2 Anhänge und ein eingebettetes Bild → alle drei kommen an, das Bild steht im Text. Offline → Zeile „Konnte nicht geladen werden“, Senden hält auf.
  - `originalDeleted`: Original wird während des Schreibens gelöscht → Entwurf und Zitat bleiben, links steht ein Hinweis.
  - `twoPanes`: 1280 × 800 → Mail links, Entwurf rechts; auf 800 × 1280 drehen → Text und Cursor bleiben.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): reply and forward`

#### Aufgabe 16: Signatur und Absendername

**Dateien:** Neu: `ACC/SignaturePage.kt`. Ändern: `APP/{AppSettings,AccountsBridge,ReplyFactory,ComposeBridge}.kt`, `ACC/{AccountPage,AccountsHost}.kt`. Test: `AppSettingsTest`, `SignaturePageTest`, `ComposeViewModelTest`.

**Liefert:**
```kotlin
data class SenderSettings(val name: String = "", val signature: String = "", val onNew: Boolean = true, val onReply: Boolean = true)
fun AppSettings.sender(accountId: String): SenderSettings        // keys sender_name:, signature:, signature_new:, signature_reply: + id
fun AppSettings.setSender(accountId: String, settings: SenderSettings)
```
Seite nach Mockup Zeile 424-425, reiner Text bis 2000 Zeichen, dazu das Feld „Name beim Senden“. Es ist anfangs leer, dann steht nur die Adresse im Absender. Die Signatur steht nach einer Leerzeile unter dem Text und vor dem Zitat und lässt sich im Entwurf ändern. Wechselt der Absender, tauscht die App sie nur aus, wenn sie noch unverändert am Ende steht. `forget` löscht alle vier Werte.

- [ ] Fehlschlagende Tests schreiben:
  - `placement`: neue Mail, Antwort und Weiterleitung → Text, Signatur, Zitat in dieser Reihenfolge. Schalter aus → keine Signatur.
  - `switchSender`: unveränderte Signatur → ausgetauscht; geänderte → bleibt; selbst geschriebener Text ändert sich nie.
  - `onlySignatureIsEmpty`: Entwurf nur mit Signatur → gilt als leer.
  - `senderName`: `Übung, Alex` → richtig in `From`, leer → nur die Adresse.
  - `forgotten`: Konto gelöscht → alle vier Schlüssel weg.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): signature and sender name`

#### Aufgabe 17: Postausgang und Entwürfe

**Dateien:** Neu: `COMP/{OutboxScreen,DraftsScreen}.kt`. Ändern: `INBOX/{FolderMenu,FolderDrawer,FolderRail,InboxState}.kt`, `APP/{InboxBridge,OutboxBridge,MainActivity}.kt`. Test: `OutboxScreenTest`, `DraftsScreenTest`, `FolderMenuTest`.

**Liefert:** „Postausgang (3)“ und „Entwürfe auf diesem Gerät (2)“ im Ordnermenü und in der Leiste, nur wenn etwas darin liegt. Beide gelten für alle Konten, jede Zeile zeigt die Farbe des Kontos.

| Zustand | Text (Mockup 370-371) | Knöpfe |
|---|---|---|
| `QUEUED` (mit `handedOver` ohne „Bearbeiten“) | „Wartet auf eine Verbindung“, bei `attempts > 0` „Nächster Versuch 14:50“ | Bearbeiten, Löschen |
| `SENDING` | „Wird gesendet …“ | – |
| `UNCERTAIN`, noch kein `asks` | „Wird geprüft …“ | – |
| `UNCERTAIN` mit `asks` | „Unklar, ob sie angekommen ist. Die Verbindung brach beim Senden ab.“ | Ist angekommen, Erneut senden, Löschen |
| `FAILED` | „Senden fehlgeschlagen.“ und der Grund in einem Satz | Löschen, Bearbeiten; bei `LOGIN`, `NO_SERVER`, `TOO_SLOW`, `NO_ANSWER` auch Erneut senden, bei `LOGIN` und `NO_SERVER` auch Konto öffnen |
| `SENT` mit `COPY` | „Gesendet. Die Kopie in „Gesendet“ fehlt.“ | Erneut ablegen, Ausblenden |

„Erneut senden“ bei `UNCERTAIN` sagt vorher: „Kommt die Mail doppelt an, war sie schon angekommen.“ „Löschen“ fragt nach. „Ausblenden“ entfernt nur den Eintrag im Postausgang samt Entwurf. „Erneut ablegen“ ruft `retryCopy`, „Ausblenden“ `filed`. Im Posteingang erscheint ein Hinweis (`Banner`), solange eine Mail `FAILED` ist oder fragt.

- [ ] Fehlschlagende Tests schreiben:
  - `everyState`: jede Zeile der Tabelle mit Text und genau diesen Knöpfen, alle 8 Gründe haben einen eigenen Satz.
  - `editFailed`: „Bearbeiten“ → Entwurf offen, Zeile weg; danach senden → neue Message-ID.
  - `raceWithWorker`: „Bearbeiten“, während der Worker die Mail beansprucht → Hinweis „Wird schon gesendet“, kein Entwurf doppelt.
  - `drafts`: Entwürfe neueste zuerst, Tippen öffnet, Löschen fragt nach; Mails im Postausgang fehlen hier.
  - `hiddenWhenEmpty`: beide Einträge verschwinden mit der letzten Mail, ein offener Bildschirm zeigt dann einen ruhigen Hinweis.
- [ ] Rot sehen, umsetzen, Prüfung grün. Commit: `feat(android): outbox and drafts pages`

#### Aufgabe 18: Aus anderen Apps schreiben

**Dateien:** Neu: `RULES/Mailto.kt`, `APP/ComposeIntents.kt`. Ändern: `android/app/src/main/AndroidManifest.xml`, `APP/MainActivity.kt`, der Weg für `mailto:` im Link-Blatt des Lesers. Test: `MailtoTest`, `ComposeIntentsTest`, `ManifestTest`.

**Liefert:** `fun parseMailto(uri: String): MailtoParts?` mit `to`, `cc`, `bcc`, `subject`, `body`; andere Felder werden übergangen. Intent-Filter für `SENDTO` und `VIEW` mit `mailto:` sowie `SEND` und `SEND_MULTIPLE` mit `*/*`. Jeder Aufruf legt genau einen Entwurf an und öffnet ihn. Gesendet wird nie von selbst. Dateien nimmt die App nur als `content://` anderer Apps an. Ohne Konto öffnet sich die Einrichtung. Ein `mailto:` in einer Mail öffnet den eigenen Entwurf.

- [ ] Fehlschlagende Tests schreiben:
  - `mailto`: `mailto:a@example.test,b@example.test?subject=Gr%C3%BC%C3%9Fe&body=1%0A2&cc=c@example.test` → alle Teile richtig; `+` bleibt ein Plus; `attach=/data/x` wird übergangen; kaputte Prozentzeichen → kein Absturz.
  - `once`: drehen oder aus „Letzte Apps“ zurückkehren → kein zweiter Entwurf.
  - `sharedFiles`: drei Bilder → drei Anhänge, vorbereitet wie in Aufgabe 13. `file://` und Adressen des eigenen `FileProvider` → nicht angehängt, mit Hinweis.
  - `sharedText`: `EXTRA_SUBJECT` und `EXTRA_TEXT` → Betreff und Text; Text über 200.000 Zeichen → gekürzt mit Hinweis.
  - `noAccount`: → Einrichtung, kein Absturz.
- [ ] Rot sehen, umsetzen, Prüfung grün. Unabhängige Prüfung von 7E, 9.7 ergänzen. Commit: `feat(android): write from other apps`

---

### Worker 7F: Gerätetest

`ART: bau`, Sonnet, medium. Aufgaben 19 und 20, auf dem Rechner mit dem Emulator. Nur `com.prudii.mail.debug.lokal` und Testserver auf 127.0.0.1.

#### Aufgabe 19: Testserver, die annehmen und abbrechen

**Dateien:** Ändern: `docs/android/messung/{testsmtp,testgraph,testpop3}.py` und ihre Tests. Neu, falls es das aus Etappe 6 noch nicht gibt: `docs/android/messung/testimap.py`.

- [x] `testsmtp.py`: `--accept <ordner>` legt angenommene Mails als Dateien ab (Vorgabe bleibt: nichts annehmen), `--cut before-dot|after-dot`, `--cut-every <n>`, `--refuse-rcpt <adresse>`, `--size <bytes>`. `testgraph.py`: Entwurf anlegen, Anhänge samt Upload-Sitzung, `/send`, dazu Abbruch vor oder nach dem Annehmen. `testpop3.py` und `testimap.py` können Mails aus dem Ordner von `--accept` ausliefern.
- [x] `testimap.py`: TLS, `APPEND`, `UID SEARCH HEADER`, Ordner mit `\Sent`. Vorher prüfen, ob GreenMail aus den Tests als eigener Server reicht; dann entfällt das Skript. **Erledigt: entfällt.** GreenMail reicht als IMAP-Server (Starter `docs/android/messung/GreenMailServer.java`).
- [x] `zaehlen.py <ordner>`: Zahl der Mails, Zahl verschiedener Message-IDs, Liste der doppelten. Ausgabe ohne Adressen und Betreffs.
- [x] Je Skript ein Test. Commit: `test(android): local servers for sending`

#### Aufgabe 20: Lauf auf dem Gerät

Protokoll nach `.superpowers/sdd/etappe-7/geraet/ergebnis.md` (lokal). Lange Ausgaben liest ein Teil-Agent.

- [ ] **Update:** APK von `8d79368` mit Konten und Mails, dann `adb install -r` der neuen → Konten, Mails, POP3-Quellen und wartende Aktionen da, keine neue Anmeldung.
- [x] **Abnahme im Kleinen:** je Kontoart (IMAP, POP3, Outlook über `LocalGraph`) 20 Mails im Flugmodus schreiben, `am kill`, Netz an → `zaehlen.py` meldet 20 Mails und 20 Message-IDs. Gmail läuft über denselben Weg wie IMAP und braucht für den echten Lauf ein echtes Konto. **Erledigt auf dem Emulator** (IMAP, POP3, Outlook).
- [x] **Abbrüche:** 20 Mails mit `--cut-every 3`, erst `before-dot`, dann `after-dot`; dasselbe bei Graph; dazu `am force-stop` und Flugmodus mitten im Hochladen von 20 MB → **nie eine doppelte Message-ID**, ohne dass jemand „Erneut senden“ getippt hat. Jede fehlende Mail steht im Postausgang. **Teilweise:** `before-dot`, `after-dot`, `before-send`, `after-send` geprüft; `am force-stop` und 20-MB-Hochladen offen (siehe 9.7).
- [x] **Schreiben:** drehen, geteilter Bildschirm, App beenden, Akku-Sparmodus, 400, 700, 1000 und 1280 dp, hell und dunkel, Schrift 200 %. **Teilweise** (siehe 9.7).
- [ ] **Anhänge:** Foto mit Ort aus der Galerie, Datei aus einer Cloud-App, 25 MB gesamt, Speicher fast voll. Das angekommene Foto enthält keinen Ort.
- [ ] **TalkBack und Tastatur:** eine Mail schreiben, beantworten und senden ohne Berühren. Strg+N, Strg+Eingabe, R, A, F.
- [ ] **Aus Etappe 6 offen:** die Punkte aus Aufgabe 21 (8.5), falls 8.7 sie bis dahin nicht als erledigt nennt. Was nicht in den Lauf passt, kommt in 9.7.
- [ ] Gefundene Fehler mit Test beheben. Lokal grün: `./gradlew testDebugUnitTest lintDebug assembleDebug` in `android/`. Was nicht ging, steht ehrlich in 9.7. Commit: `test(android): stage 7 on a device`
- [ ] Danach den Branch pushen, PR öffnen, `gh pr merge --auto --merge`, Wache einrichten lassen, `worker_done`.

---

### 9.6 Offene Fragen an den Besitzer

Keine hält den Bau auf. Ohne Antwort gilt die Vorgabe.

1. **Entwürfe auch auf dem Server?** Dann wären sie am PC zu sehen, ein angefangener Text läge aber bei jedem Speichern beim Anbieter, und zwei Geräte könnten sich überschreiben. Vorgabe: nur auf dem Gerät.
2. **Name beim Senden:** Vorgabe ist ein eigenes, anfangs leeres Feld je Konto. Der Titel des Kontos („Arbeit“) wird nicht benutzt, sonst sähen ihn die Empfänger.
3. **Videos mit Aufnahmeort:** Vorgabe: unverändert senden und darauf hinweisen. Entfernen bräuchte einen eigenen Umbau der Datei.
4. **Ein Empfänger wird abgelehnt, die anderen nicht:** Vorgabe: Die Mail geht an niemanden, der Nutzer berichtigt sie.
5. **Formatierter Text** (fett, Listen) wie am PC? Vorgabe: später.

### 9.7 Stand Etappe 7

**24.12.2026, Nacharbeit (Branch `sLuCHaa/android-etappe7-nacharbeit`, lokal):** Ohne Gerät gelöst, je mit Test:
- „Nächster Versuch“ im Postausgang zeigt keine vergangene Zeit mehr; ist die Zeit um, steht „Warten auf Verbindung“ (`OutboxScreen.statusText`, `OutboxScreenTest.everyState`). „fragt“ wird weiter nur alle 60 s neu berechnet (offen, nur Kosmetik).
- `tellAboutOutbox` liest den Stand jetzt unter der Sperre (`tellAboutOutboxFresh`), ein älterer Blick überholt keinen neueren mehr.
- Schlägt `deleteNow` fehl, weckt `resume` den Postausgang sofort (`wakeOutboxIfDue`, Test `deleteThatFailsKeepsSending`). Wird `deleteNow` beim Warten abgebrochen, ist das Konto nicht mehr gestoppt (Test `deleteCancelledWhileWaitingSendsAgain`).
- **POP3-Wiederholabstand von etwa 5 Minuten (aus 7F): so gewollt, kein Fehler.** Er ist die zweite Stufe von `RETRY_STEPS` (1, 5, 15, 30, 60 Minuten) in `OutboxRunner`, je Mail nach ihren Versuchen; die Versetzung um etwa 10 s kommt von den einzelnen Versuchen. Wer nicht warten will, nutzt „Erneut senden“. Nicht geändert.
- Ladezeile geteilter Dateien nach Prozessabbruch: beim Start setzt `DraftStore.failOrphans` alle `LOADING`-Zeilen ohne `source` auf `FAILED` (die Zeile „Konnte nicht geladen werden“, der Nutzer kann sie entfernen); verdrahtet in `AppSync.init`, Test `DraftStoreTest.orphanedLoadingRowsFailAtStart`. Die übrigen Hinweiszeilen (zu groß usw.) leben weiter nur im ViewModel.
- Weiterleitungsentwurf ohne Anhänge: `DraftStore.createWithPending` legt Entwurf und Ladezeilen in einer Transaktion an, `ReplyFactory` nutzt es (Test `draftAndItsLoadingRowsComeTogether`).
- `OutboxNotifierTest` (`onceEach`, `onlyWhenTheAppIsNotOpen`) lief auf `TestPrudiiApp`, deren eigener `AppSync` im Hintergrund alle `outbox:`-Meldungen ohne offene Mails abräumt (Wettlauf). Der Test nutzt jetzt eine schlichte `Application`. 8 Läufe in Folge grün; `testDebugUnitTest lintDebug assembleDebug` grün.
- Weiter offen (ohne Gerät nicht oder nur mit Aufwand lösbar): Hinweiszeilen (zu groß, Fehler) nach Prozessabbruch, eigene Symbole, zweite `MainActivity` bei fremden Aufrufen, `mailto:` im Leser mit zuletzt benutztem Absender, `DarkTextTest` für Postausgang und Entwürfe, Muttersprachen-Prüfung, die übrigen Minor-Punkte aus 7A bis 7D, alles aus „Nur auf dem Gerät prüfbar“.

**23.12.2026: Worker 7A bis 7E (Aufgaben 1 bis 18) fertig, lokal auf `sLuCHaa/android-etappe7`, nicht gepusht.** Der nächste Schritt ist Worker 7F (Gerätetest, Aufgaben 19 und 20).

**Commits 7E:** `871c064a` + `4fc4e1e5` Antworten und Weiterleiten (Fix: reine HTML-Mail über 200k bekommt gekürztes Textzitat, Zeitgrenze 15 s für das Nachladen, eigene Adresse immer in `own`, linker Leser ist bei offenem Entwurf schreibgeschützt, R/A/F nur ohne Strg/Alt/Meta, Tests an der gebauten Mail) · `3632bea8` + `99d11c12` Signatur und Absendername (Fix: Signatur auch beim Wechsel von einem Konto ohne Signatur, wenn der Text leer ist; Namenslimit 100 in `setSender`) · `4d878cf3` Postausgang und Entwürfe · `e23f727b` + `9670f9ae` Aus anderen Apps schreiben (Fix aus der unabhängigen Prüfung (Opus): Grenzen für Empfänger und Größe, Extras abgesichert, Entwurf öffnet sofort und Dateien laden danach mit Ladezeile (120 s je Datei), Aufrufe warten statt verloren zu gehen). `testDebugUnitTest lintDebug` grün.

**Hinweise für 7F (aus 7E):**
- Nur auf dem Gerät prüfbar: Zwei-Spalten-Ansicht in `MainActivity` (ab 1000 dp quer) und `EXTRA_OPEN_OUTBOX` haben keinen Activity-Test; Drehen und „Letzte Apps“ bei `SEND`/`mailto:` (genau ein Entwurf) sind nur über `ComposeIntents.handle` getestet; Banner und Leiste des Postausgangs ohne Render-Test.
- Weiterleitungen nutzen den Signatur-Schalter „Antworten“. Ob Graph den Namen im `From` behält, ist ungeprüft. Der Name geht aus der MIME-Quelle mit.
- Offen (Minor): Bricht der Prozess beim Anhängen geteilter Dateien ab, bleibt die Ladezeile stehen, bis der Nutzer sie entfernt. Ein Weiterleitungsentwurf kann ohne Anhänge zurückbleiben, wenn der Prozess zwischen `create` und `addPending` endet. „Nächster Versuch“ im Postausgang zeigt eine vergangene Zeit weiter an; „fragt“ wird nur alle 60 s neu berechnet. Eigene Symbole für Postausgang und Entwürfe fehlen. Fremde Aufrufe können eine zweite `MainActivity` starten. Ein `mailto:` im Leser nutzt den zuletzt benutzten Absender. Kein `StringsTest`/`DarkTextTest` für die neuen Bildschirme. Übersetzungen ru/es/fr/pt/zh nicht von Muttersprachlern geprüft. Einige Fix-Commits (15, 16, 18) nur durch Tests belegt.


**Commits 7D:** `d526ac1` + `fe37627` Schreiben und Entwurf (Fix: leere Kontenliste schließt den Bildschirm nicht, Von-Zeile nennt das Konto, eigener Hinweis beim Verwerfen) · `36183bb` + `9239e1f` + `cca6c44` Empfänger (Fix: „schon angeschrieben“ gilt für beliebig viele Treffer, Zeitgrenze im Test) · `a37df8a` + `97f8041` + `4ef27af` Anhänge und Bilder (Fix: der Aufnahmeort bleibt auf keinem Weg erhalten; JPEG-Reiniger arbeitet so weit wie möglich, Typ aus den ersten Bytes, AVIF und TIFF nie roh) · `42cebb4` + `bacb7cb` + `1f720e4` Senden und Rückgängig. Unabhängige Prüfung von 7D (Opus) fand einen toten Bildschirm nach „Rückgängig“ und vier weitere Punkte, alle behoben; `testDebugUnitTest lintDebug` grün.

**Hinweise für 7E bis 7F (aus 7D):**
- `ComposeHost` und `ComposeBridge` (`APP`) tragen alles: `save` speichert auch `accountId`; `discard` liefert `Boolean`; `isQueued` zeigt, ob der Entwurf schon im Postausgang liegt. Der Bildschirm für „Rückgängig“ holt sein ViewModel über `MainViewModel.composeKey` (Zähler `composeSession` wird nur in `undoSend` erhöht). Hinweise nach dem Senden liegen in einer Warteschlange (`SendNoticeTest`).
- Die Signatur ist noch ein Parameter des Compose-ViewModels (Aufgabe 16), `suggestions` gibt es, Postausgang und Entwürfe sind Platzhalter (Aufgabe 17). Aufgabe 15 legt Entwürfe über `ReplyFactory` an und nutzt `addPending`/`fillFile` des `DraftStore` für Anhänge beim Weiterleiten. Der Bildschirm blendet Senden aus, solange `sendStarted` gilt; Strg+Eingabe und Tippen laufen über denselben Schutz.
- Bilder: `ImagePrep` wirft `UncleanImage`, wenn ein Bild nicht gereinigt werden kann (Zeile „Konnte nicht geladen werden“); `image/*` ausser gif, svg, bmp, ico gilt dabei als unrein. XMP entfernt eine eigene Allowlist (wie `imageMetadata.ts`), nicht `ExifInterface`. Das Verkleinern beginnt ab 2560 px oder 1,5 MB (einschließlich). Videos tragen nur den Hinweis.
- Offen (Minor): Hinweis-Zeilen für Dateien (lädt, Fehler, zu groß) leben nur im ViewModel und fehlen nach Prozesstod. Ein Bild mit nicht gelistetem HEIC-Typ und falschem `image/gif`-Typ vom Anbieter würde roh durchgehen. Alte Compose-ViewModels bleiben bis zum Ende der Activity im Speicher. `leaveAppAfterSend` ist nur auf der Ebene der Planung geprüft (WorkManager läuft nicht unter Robolectric), echter Lauf in 7F. Nur An/Cc/Bcc zusammen müssen gefüllt sein (PC verlangt An). Übersetzungen ru/es/fr/pt/zh nicht von Muttersprachlern geprüft. `RecipientSuggestionsTest.fast` erlaubt 300 ms (Bestwert aus drei Läufen). `ComposeBridge`-Abbruch bei der Bildvorbereitung nur über den Gate-Lauf getestet. Einige Fix-Commits wurden nur durch Tests belegt, nicht erneut geprüft.

**Commits 7A:** `412cbcf` Schema 5 · `c96f78c` + `b721150` Entwürfe (Fix: `fillFile` prüft Grenze und Postausgang in der Transaktion) · `726a62d` + `dbbc354` fertige Mail (Fix: neutrale Grenze, Ende immer mit CRLF, Domain als Punycode) · `3511dde` + `eb05700` Postausgang (Fix: Abbruch von `queue` und `claimNext`, Wege aus `UNCERTAIN`).

**Commits 7B:** `cd2ee48` + `831fed8` SMTP (Fix: `QUIT` ändert das Ergebnis nach dem Punkt nie, `RCPT` 5xx immer `RECIPIENT`, `NO_SERVER` vor Adressprüfung) · `d3a2678` + `c862cc6` Graph (Fix: `/send` wirklich nur eine Anfrage, auch bei 503 mit `Retry-After: 0`, 408, 307/308; `isDraft` wird streng gelesen, fehlt es, gibt es `Later`) · `8545428` Gesendet suchen und ablegen.

**Unabhängige Prüfung von 7B (Opus, 23.12.2026) fertig:** `89e30e0` Versandwege, `dbdfef7` `InboxBridgeTest`. Alle neuen Tests im Versand waren mit dem alten Code rot; `testDebugUnitTest lintDebug` ist grün.

**Commits 7C:** `22ebb87` + `fe4d9d7` Versandlauf (Fix: Abbruch nach dem Beanspruchen, eine Sperre je Konto im Prozess, `notBefore` höchstens 60 min, bekanntes `Sent` übersteht einen Abbruch, erster Blick erst nach 10 s) · `7785fc8` + `eae0484` Worker und Verdrahtung (Fix: neue Anmeldung gibt Mails frei, `now()` beim Start immer, HTML-Zitat, nur Adresse im From, `withContext`) · `7347632` + `3d07d48` Meldung und Konto löschen (Fix: `stop` verpasst keinen startenden Versand, gestopptes Konto lässt den Worker nicht kreisen, keine Adresse in der Meldung). Unabhängige Prüfung von 7C (Opus) fand keinen Weg zu doppeltem Versand, zu `handedOver` zurück nach `QUEUED` oder zu stillem Verlust; `testDebugUnitTest lintDebug` grün.

**Hinweise für 7D bis 7F (aus 7C):**
- `OutboxBridge.queue` baut die Mail; wirft nicht mehr, sondern liefert `QueueMail.DraftGone`/`NoSpace`/`AlreadyQueued`. Antworten mit HTML-Original gehen als Text und HTML (`quoteHtml`). Von ist nur die Adresse, bis Aufgabe 16 „Name beim Senden“ liefert (dort `OutboxBridge` anpassen). Ist eine Anhangsdatei nicht `READY`, bricht `queue` ab: Aufgabe 14 muss das Senden vorher sperren.
- Die Meldung öffnet `MainActivity` mit dem Extra `EXTRA_OPEN_OUTBOX` (Wert: Konto-ID). `MainActivity.showOutboxIfAsked` zeigt nur die Liste; Aufgabe 17 muss dort den Postausgang öffnen. Die Meldung nennt den Namen nur, wenn der Nutzer einen gesetzt hat (nicht leer, ohne `@`), sonst steht der Kanalname.
- Der Graph-Löschlauf (`cleanup`) löscht nur Entwürfe mit `isDraft = true`, 404 gilt als erledigt. `nextWork()` kennt `outbox_cleanup` nicht: offene Löschungen laufen mit Start, Netz und nach dem Abruf.
- Die Tests im Versand nutzen Fakes (`FakeMailServer` in App-Tests, `senders`/`sentBoxes` als Testparameter von `AppSync`); echte SMTP-, Graph- und IMAP-Wege prüft erst 7F.
- Offen (Minor): `claimNext` mit Abbruch genau an der Grenze lässt die Zeile bis zum Neustart in `SENDING`; ein Fehler in `settle` ebenso. Eine „vergiftete“ Zeile in `looks()`/`copies()` bricht die übrigen Blicke des Kontos je Lauf ab. `resend`/`retryCopy`/`hide`/`arrived` laufen nicht in `withContext`. `tellAboutOutbox` liest den Stand vor der Sperre (`AppSync.kt`, `tellAboutOutboxNow`). Wird `deleteNow` beim Warten abgebrochen, bleibt `stopped` gesetzt, bis der Prozess endet. `resume` weckt den Postausgang nicht. Ohne Test: Ablegen nach `SENT`, `smtp refused`, `cleanupDrafts`, Netz-Rückruf. Übersetzungen ru/es/fr/pt/zh von 7C sind nicht von Muttersprachlern geprüft. HTML-Teil lässt Leerzeichenfolgen zusammenfallen.

**Hinweise für 7C (aus der Prüfung):**
- `SmtpSender` hat einen neuen letzten Parameter `refused(accountId)`. Beim Verdrahten mit dem Token-Anbieter verbinden (`tokens.refused(…)`), sonst kommt beim zweiten Versuch dasselbe Token aus dem Speicher.
- `login` darf werfen: `ImapLoginException` wird `NeedsLogin`, `ImapUnavailableException` wird `Later`. `null` heißt weiter `NO_SERVER`.
- `Later(offline = true)` gibt es nur noch, wenn gar keine Verbindung zustande kam (auch bei Zeitüberschreitung beim Verbinden). Ein Abbruch mittendrin zählt als Versuch.
- SMTP: Jedes 5xx auf `AUTH` ist `NeedsLogin`. Ein 5xx auf `RCPT`/`DATA` bleibt `Refused`, auch wenn der Server danach auflegt. Das Warten nach dem Punkt endet insgesamt nach `finalMillis` + 1 s mit `Unclear`, `QUIT` dauert höchstens 3 s.
- Graph: 408, 409, 412, 416, 423 und 425 vor der Übergabe sind `Later`. Entwurf und Anhänge werden nie von selbst wiederholt.
- Ablegen: Gmail ist `DONE`, sobald die Verbindung steht, auch ohne sichtbaren Ordner; ohne Verbindung `LATER`. Ein Abbruch beim Ablegen einer POP3-Kopie lässt Zeile und Datei zusammen.

**Hinweise für 7C bis 7E (aus 7B):**
- Nichts in `SmtpSender`/`GraphSender` hebt die Marke `handedOver` bei `Later`/`Refused` nach `handOver` auf (`SendSteps` hat keine solche Methode): Der `OutboxWorker` (Aufgabe 8) muss bei `Later`/`Refused` `OutboxStore.later`/`failed` aufrufen, diese heben die Marke auf. `OutgoingMail.files`, `writeSlim`, `bcc` und `steps.remote` nutzt SMTP nicht (nur Graph).
- `GraphSender` sucht beim Senden immer zuerst über die Message-ID nach liegen gebliebenen Entwürfen. Findet es eine Mail, die kein Entwurf mehr ist, gibt es `Sent` ohne `/send` (Abweichung, sicher: geht nur Richtung „nicht doppelt“). Ein 401 nach dem erneuerten Token beim `/send` ergibt `Unclear`, davor `NeedsLogin`. Chunks der Upload-Sitzung: 12 × 320 KiB, Antworten 200/201.
- `Filed` kennt keine endgültige Ablehnung (zum Beispiel Speicher voll): wird `LATER`. Das Datum der IMAP-Kopie ist die Uhr beim Ablegen.
- POP3-Kopien erkennt der Syncer am Dateinamen `sent-…` und blendet sie aus; `Pop3Actions.delete` entfernt sie ohne `DELETED`-Marker. `idsByOwnHeader` vergleicht nur den Wert (Teil der Message-ID vor `@`). Ob Graph `X-Prudii-Id` zurückgibt, ist weiter ungeprüft.
- `ScriptedImapServer` liest jetzt Latin-1 und hat `readLiteral`; `FakeGraphMailbox.Msg` hat `ownId`.
- Prüfung: je Aufgabe ein Teil-Agent (Sonnet). Die Fix-Commits wurden nur durch rote und grüne Tests belegt, nicht erneut geprüft. Die unabhängige Prüfung ist inzwischen erledigt (siehe oben). Offen (Minor): Bcc-Zeile der Kopie entfernt Nicht-ASCII-Zeichen und faltet nicht; ein spätes `file` kann eine vom Nutzer gelöschte POP3-Kopie zurückbringen. `InboxBridgeTest.theNetworkIsFollowed` nahm manchmal den Netz-Rückruf von `AppSync` statt des eigenen; behoben in `dbdfef7`.

**Abweichungen und Hinweise für 7B bis 7E:**
- `MimeBuilder` wirft `IllegalArgumentException("unusable address")` bei unbrauchbarer Adresse (auch Absender), ohne die Adresse zu nennen. Aufrufer filtern vorher mit `usableAddress` oder fangen und behandeln die Mail als nicht gesendet (Aufgabe 14).
- Eine Mail mit einer Ebene endet immer mit CRLF; der SMTP-Teil hängt `.` + CRLF an.
- Ungequotete Namen mit Komma (`Klein, Mara <a@x>`) teilt `parseAddresses` am Komma (so verlangt es der Plan); die Oberfläche in Aufgabe 12 muss das Bruchstück ohne `@` als unbrauchbar zeigen.
- `loginRefused`: Die eigene gehaltene Zeile mit `handedOver = true` wird `UNCERTAIN`, nicht `FAILED(LOGIN)`, sonst käme sie mit `loginBack` zurück nach `QUEUED`.
- Neu gegenüber der Vorgabe in `OutboxStore`: `sentFromUncertain(id, filed)`; `unclear(canLook = false)` wirkt auch auf `UNCERTAIN`; `claimNext` setzt bei Abbruch des Aufrufers die Zeile zurück (`release`, `handedOver` bleibt). `copyLater` zählt `attempts`, `retryCopy` setzt sie auf 0 (Aufgabe 8, Schritt 6: 10 Versuche).
- `QueueMail.NoSpace` steht für jede `IOException` beim Schreiben der Datei. `queue` meldet `AlreadyQueued` bei jedem Constraint-Fehler. `unclear` setzt keinen Grund (`NO_ANSWER`/`TOO_SLOW` setzt 7C über `failed`).
- `DraftStore.addFile`/`fillFile` auf einen eingereihten oder weggefallenen Entwurf liefern `Unreadable`; `setFile` gibt `false`, wenn „Original“ die 25 MB sprengt. Die Kopie von `original` wird beim Anlegen nicht gezählt, erst in `setFile`.
- Flackernd, ohne Bezug zu 7A: `InboxBridgeTest.theNetworkIsFollowed` fiel in drei Läufen je einmal und bestand beim zweiten Lauf.
- Prüfung: je Aufgabe ein Teil-Agent (Aufgabe 4 unabhängig mit Opus). Die kleinen Fix-Commits wurden nicht noch einmal geprüft, nur durch rote und grüne Tests belegt. Offen (Minor): Ein Entwurf, der während `queue` noch gespeichert wird, kommt mit altem Inhalt in den Postausgang (Vergleich von `updatedAt` fehlt; Aufgabe 14 sperrt das Feld beim Senden).

**Schon ausgewertet, nicht noch einmal lesen:** Etappe 6 samt 8.7, die Mockups (Zeilen in 9 und in den Aufgaben), der Android-Code (9.3), die PC-Vorlagen zum Schreiben und Senden, die Microsoft-Doku zu Entwürfen, Senden und unveränderlichen IDs.

**Nicht geprüft, beim Bauen klären:**
- Ob Graph die eigene Message-ID aus dem MIME beim Senden behält, auch bei privaten Outlook-Konten (Aufgabe 6). Die ID des Entwurfs und `X-Prudii-Id` sind die Absicherung. Sicher ist das erst mit einem echten Konto.
- Ob `X-Prudii-Id` in `internetMessageHeaders` der gesendeten Mail zurückkommt (Aufgabe 7).
- Wie die Upload-Sitzung für Anhänge genau aussieht: Größe der Stücke, `isInline`, Content-ID (Aufgabe 6). Vor dem Bauen die Seite „Attach large files to Outlook messages“ bei Microsoft lesen.
- Ob der Photo Picker den Aufnahmeort selbst schon entfernt (Aufgabe 13). Dann war für die App keiner drin, und „Standort entfernt“ bleibt weg.
- Ob `ExifInterface` XMP in JPEG vollständig entfernt (Aufgabe 13). Sonst gilt das Verfahren aus `src/lib/imageMetadata.ts`.
- Wie schnell WorkManager nach dem Flugmodus anläuft (Aufgabe 20). Dauert es im offenen Zustand über 30 s, stößt der Netz-Rückruf in `AppSync` den Worker an.

---

## Quellen

- [Q1] Doze und Akku-Ausnahme: https://developer.android.com/training/monitoring-device-state/doze-standby
- [Q2] WorkManager: https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work
- [Q3] Grenzwerte: https://developer.android.com/topic/performance/power/power-details
- [Q4] App Standby: https://developer.android.com/topic/performance/appstandby
- [Q5] Genaue Wecker: https://developer.android.com/develop/background-work/services/alarms und https://developer.android.com/reference/android/app/AlarmManager
- [Q6] Dienste aus dem Hintergrund: https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start
- [Q7] Zeitgrenze `dataSync`: https://developer.android.com/develop/background-work/services/fgs/timeout
- [Q8] Diensttypen: https://developer.android.com/develop/background-work/services/fgs/service-types
- [Q9] Play-Regel `USE_EXACT_ALARM`: https://support.google.com/googleplay/android-developer/answer/16558241
- [Q10] Thunderbird für Android, RFC 0005: https://github.com/thunderbird/thunderbird-android
- [Q11] Verzögerte Dienst-Benachrichtigung: https://developer.android.com/about/versions/12/behavior-changes-all
- [Q12] Google OAuth für Apps: https://developers.google.com/identity/protocols/oauth2/native-app
- [Q13] Samsung, App-Verwaltung für Entwickler: https://developer.samsung.com/mobile/app-management.html
- [Q14] Play-Zielversion, erst für den Play Store wichtig: https://developer.android.com/google/play/requirements/target-sdk
- [Q15] Entwickler-Prüfung: Zeitplan https://developer.android.com/developer-verification/guides/distributor-resources, eingeschränktes Konto https://developer.android.com/developer-verification/guides/limited-distribution, Fragen und Antworten https://developer.android.com/developer-verification/guides/faq, Anmeldung https://developer.android.com/developer-verification/guides/android-developer-console
- [Q16] Microsoft, IMAP mit OAuth: https://learn.microsoft.com/en-us/exchange/client-developer/legacy-protocols/how-to-authenticate-an-imap-pop-smtp-application-by-using-oauth
- [Q17] Microsoft Graph, Grenzwerte: https://learn.microsoft.com/en-us/graph/throttling-limits
- [Q18] Outlook.com, IMAP und POP: https://support.microsoft.com/en-us/outlook/pop-imap-and-smtp-settings-for-outlook-com
- [Q19] POP3: https://www.rfc-editor.org/rfc/rfc1939 (Sperre des Postfachs) und https://www.rfc-editor.org/rfc/rfc2449 (`LOGIN-DELAY`, `IN-USE`)
- [Q20] Samsung, Apps im Standby: https://www.samsung.com/us/support/answer/ANS10003442/
- [Q21] Android 16 auf großen Bildschirmen: https://developer.android.com/about/versions/16/behavior-changes-16
- [Q22] Updates ohne Nachfrage: https://developer.android.com/reference/android/content/pm/PackageInstaller.SessionParams
- [Q23] Samsung Auto Blocker: https://www.samsung.com/us/support/answer/ANS10003636/
- [Q24] Google, Testnutzer und Ablauf: https://support.google.com/cloud/answer/15549945
- [Q25] Google, Prüfung für eingeschränkte Rechte: https://developers.google.com/identity/protocols/oauth2/production-readiness/restricted-scope-verification
- [Q26] Microsoft-Anmeldung in Android: https://learn.microsoft.com/en-us/entra/identity-platform/tutorial-mobile-app-android-prepare-app
- [Q27] Microsoft, geprüfter Herausgeber: https://learn.microsoft.com/en-us/entra/identity-platform/publisher-verification-overview

---

## Stand

**23.12.2026, Etappe 8 geplant:** Der Bauplan steht in `docs/android/etappe-8.md` (Workers 8A bis 8E), sein Stand am Ende der Datei. Etappe 7 ist auf `main` (PR 64). Teil C (Schlüssel, Google-Konto) ist noch offen.

**23.12.2026, Etappe 7, Worker 7B fertig:** Aufgaben 5 bis 7 (SMTP, Graph, Gesendet) lokal committet bis `8545428`, unabhängig geprüft und korrigiert in `89e30e0`, nicht gepusht. Details in 9.7. Als Nächstes Worker 7C.

**23.12.2026, Etappe 7 geplant:** Der Bauplan steht in Abschnitt 9, sein Stand in 9.7. Etappe 6 ist auf `main` (PR #62), ihr Gerätetest 6F steht noch aus.

**23.12.2026, Etappe 6 geplant:** Der Bauplan steht in Abschnitt 8, sein Stand in 8.7. Etappe 5 ist auf `main` (PR #61).

**23.12.2026, Etappe 5 geplant:** Der Bauplan steht in Abschnitt 7, sein Stand in 7.7. Die Etappen 1 bis 4 sind auf `main` (PR #60).

**22.12.2026, Etappe 4 geplant:** Der Bauplan steht in `docs/android/etappe-4.md`. Etappe 3 ist gebaut und im Emulator geprüft, nicht gepusht; Stand und offene Punkte stehen in `docs/android/etappe-3.md`.

**22.12.2026, Etappe 2 geplant:** Der Bauplan steht in `docs/android/etappe-2.md`. Etappe 1 ist inzwischen gepusht (`3372e7d`, kein PR). Der Test auf dem Tablet SM-X710 ist ausgewertet, nichts ist durchgefallen. Was dort offen blieb, steht in `etappe-2.md`, Aufgabe 10.

**22.12.2026, Etappe 1 gebaut (Commits `2f5061b` bis `0166318`, nur lokal, nicht gepusht).** Die Aufgaben 1 bis 7 sind fertig, bis auf den Lauf auf einem Gerät.

**Prüfungen:** `./gradlew testDebugUnitTest lintDebug assembleDebug --rerun-tasks` → `BUILD SUCCESSFUL`. 295 Tests, 0 Fehler, 1 auf Windows übersprungen (CSV teilen über den `FileProvider`). Lint: 0 Fehler, 3 Warnungen. Jede Aufgabe und der ganze Branch wurden unabhängig geprüft, alle wichtigen Funde sind behoben.

**APK:** `android/app/build/outputs/apk/debug/app-debug.apk`, signiert mit dem Test-Schlüssel aus `docs/android/fingerabdruecke.md`. Anleitung: `docs/android/testapp.md`.

**Werkzeuge auf PC 1:** Temurin 21, Android-SDK unter `%LOCALAPPDATA%\Android\Sdk`, Test-Schlüssel unter `%USERPROFILE%\.prudii`. Der Test-Schlüssel braucht eine Sicherung: Ohne ihn lässt sich die Testapp nicht mehr aktualisieren. `sdkmanager` hat zusätzlich Googles „Android CLI“ nach `~/.android` geladen; sie sammelt Nutzungsdaten, wenn man sie ohne `--no-metrics` aufruft.

**Wichtige Stellen:**
- `core/sync`: `SyncPlanner.kt` (Regeln), `SyncScheduler.kt` (Wecker), `SyncRunner.kt` (ein Lauf zur Zeit), `SyncPauseStore.kt` (Anmeldung nötig, Wartezeit), `InstantSync*.kt`, `IdleConnections.kt` und `FetchQueue.kt` („Sofort“).
- `core/mail`: `imap/ImapSession.kt`, `pop3/Pop3Client.kt`. `core/data`: `CredentialStore.kt`.
- `app/proto`: `AccountLogins.kt` und `AccountSyncer.kt`. Beide vor der echten App aus `proto` herausziehen.

**Entscheidungen beim Bauen, wo der Plan Lücken hatte:**
- Beim Klingeln plant die App fällige Konten so, als wären sie eben gelaufen. Sonst käme der nächste Wecker nach einer Sekunde. Jeder Versuch zählt als Lauf, auch ein gescheiterter.
- „Sofort“ ohne Akku-Freigabe heißt alle 15 Minuten.
- Der Wächter holt Konten bis zu 5 Minuten zu früh ab, höchstens aber ein Drittel ihres Abstands. Denn WorkManager läuft nicht pünktlich.
- POP3: Sagt ein Server ohne Code nur in Worten „Postfach gesperrt“ oder „zu viele Anmeldungen“, wartet die App. Alles andere ohne Code gilt als falsche Anmeldung.
- POP3: `uidl-reset` greift erst ab 5 Nachrichten.
- `CredentialStore.load` liefert `null`, wenn das Passwort endgültig weg ist. Bei kurzen Störungen wirft es `CredentialsUnavailableException`, und das Konto wird nicht pausiert.

**Offen, braucht ein Gerät (`adb devices` war leer):** eine Stunde IMAP und POP3, Doze-Schnelltest, Netzwechsel, Samsung-Liste, Akku-Dialog, `CredentialStoreDeviceTest` (`./gradlew :core:data:connectedDebugAndroidTest`).

**Offen, klein:**
- `.github/workflows/android.yml` ist noch nie gelaufen. Es baut bei einem PR doppelt und hat kein Zeitlimit.
- POP3 ohne Code: „too many connections“ und „unavailable“ pausieren das Konto noch. `SYS/PERM` wird in jedem Takt neu versucht.
- `InstantSyncService.kt:223-235`: Schaltet der Plan den Dienst sehr schnell an und wieder aus, kann seine Benachrichtigung bis zum nächsten Plan stehen bleiben.
- `IdleConnections.kt:186`: Das Zeitlimit greift nicht, wenn der Keystore selbst hängt.
- Eine Lücke („angehalten“) erkennt die App nur beim Öffnen. Eine neue Abruf-Art setzt „Letzter Abruf“ zurück.
- `Pop3Probe.kt` wiederholt die Abstände des Planers.
- Die Texte der App sind nur deutsch, die Benachrichtigungen haben alle 7 Sprachen.

**Nächster Schritt:** Der Besitzer installiert die Testapp nach `docs/android/testapp.md`. Teil B (Abschnitt 5) kann beginnen, die Fingerabdrücke sind da. Danach schreibt ein Plan-Worker `docs/android/etappe-2.md`.

### Aus der Planung

**22.12.2026, zweite Fassung:** Plan an die Antworten des Besitzers angepasst. Es wurde kein Code geändert, gebaut oder gemessen.

**Schon ausgewertet, nicht noch einmal suchen:** alle Fundstellen in Abschnitt 1, die Quellen Q1 bis Q27.

**Geprüft:**
- Das Repo ist öffentlich. Der Desktop-Updater hängt an `releases/latest` (4.6).
- `withOtherScopesToAuthorize` gibt es in MSAL für Android, GreenMail kennt IDLE (beides im Quellcode nachgesehen).
- Google nennt für das eingeschränkte Konto höchstens 50 Geräte. Ältere Beiträge mit 20 sind überholt.
- `pending_ops` am Desktop werden verworfen (Outlook) oder bleiben liegen (IMAP), siehe 1.3.
- Backups können Zugangsdaten enthalten, verschlüsselt und auf Wunsch, siehe 1.4.

**Gegenüber der ersten Fassung berichtigt:** Der Wecker bleibt auch bei laufendem Dienst gestellt, denn ohne ihn schläft der Prozessor (3.4).

**Ausgeschlossen:**
- FCM und eigener Server; Gmail-Push über Pub/Sub und Graph-Webhooks, denn beide brauchen einen Server.
- `dataSync` als Dauerdienst; `USE_EXACT_ALARM`; WorkManager für 5 Minuten; Rust-Kern über UniFFI.
- Outlook ganz über IMAP: Fällt IMAP aus, wäre das Konto tot. „Sofort“ für POP3: Das Protokoll kann es nicht.

**Offene Vermutungen:** siehe 3.7. Alle werden in Etappe 2 gemessen.

**Später beachten:**
- Ab `targetSdk 37` braucht Zugriff auf Geräte im Heimnetz eine eigene Erlaubnis (`ACCESS_LOCAL_NETWORK`). Das betrifft Mail-Server im Heimnetz.
- Für den Play Store: Update-Modul entfernen, Akku-Dialog und `specialUse` neu begründen, Zielversion prüfen [Q14].

### Stand: offene Geräteprüfungen aus Etappe 3 (Aufgabe 14)
- Emulatortest ohne App-Fehler abgeschlossen (Einzelheiten in `etappe-3.md`, „Stand Worker 3E“).
- Offen, nur auf echtem Gerät oder mit mehr Aufwand: „Sofort“-Verzögerung messen (im Emulator verfälscht `adb reverse` die Zeit um ca. 27 s), geteilter Bildschirm, TalkBack, Haptik und Zurück-Geste, Vergleich mit den Mockups, „Ältere laden“ bei 2000 alten Mails, Update-Prüfung „alle Konten noch da“.

**23.12.2026, Worker 7F (Gerätetest auf dem Emulator, `prudii_tab`, Konto-Variante `lokal`, lokale Testserver):**

- **Aufgabe 19 fertig.** `testsmtp.py` (`--accept`, `--cut before-dot|after-dot`, `--cut-every`, `--refuse-rcpt`, `--size`), `testgraph.py` (Entwurf, Anhänge, Upload-Sitzung, `/send`, `--cut before-send|after-send`), `testpop3.py --deliver-from`, `zaehlen.py` samt Tests. `testimap.py` **entfällt**: GreenMail reicht, Starter `docs/android/messung/GreenMailServer.java` (Hinweise in `docs/android/testapp.md`).
- **Update** (APK von `8d79368`, dann `adb install -r`): Schema 4 auf 5, 3 Konten, 78 Mails, 20 POP3-Einträge und die wartende Aktion (Stern) blieben, die Aktion lief danach durch, keine neue Anmeldung.
- **Abnahme im Kleinen:** je 20 Mails über `mailto:` geschrieben. IMAP: 20 Mails, 20 Message-IDs, keine doppelte (Server aus, `am kill`, Server an). Outlook (`LocalGraph`) mit Abbrüchen: siehe unten. POP3: Mails gehen mit Wartezeit durch (der Wiederholabstand nach verweigerter Verbindung liegt bei etwa 5 Minuten, je Mail um etwa 10 s versetzt); beim Schreiben dieses Stands waren 10 von 20 angekommen, der Rest wartete im Postausgang auf den Wiederholabstand, keine doppelte Message-ID.
- **Abbrüche, IMAP/SMTP:** `--cut before-dot --cut-every 3`: 14 Mails angekommen, 6 im Postausgang als „unsicher“, keine doppelte ID. `after-dot`: 20 angekommen, keine doppelte ID, die 6 abgebrochenen stehen als „unsicher“ im Postausgang (nur „Erneut senden“ von Hand kann sie doppeln).
- **Abbrüche, Graph:** `before-send --cut-every 3`: 14 angekommen, 7 unsicher im Postausgang, keine doppelte. `after-send --cut-every 3`: 20 angekommen, keine doppelte, die App fand die gesendeten Mails über die Suche nach der Message-ID und schickte nichts zweimal.
- **Schreiben:** Drehen, `am force-stop` und Neustart (Entwurf blieb), Schrift 200 %, dunkles Thema: kein Absturz, Felder blieben. Schreiben aus einer anderen App (`mailto:`), Absenderwahl und Senden per Tippen liefen.
- **Befund:** Der Emulator-Flugmodus sperrt `adb reverse` nicht. „Offline“ wurde darum mit abgeschalteten Testservern gemessen. Ein Fehler in der App wurde nicht gefunden, also keine Änderung am App-Code.
- **Nicht geprüft (offen, braucht ein echtes Gerät oder mehr Zeit):** Strg+Eingabe (Tastenkürzel kamen im Emulator ohne Fokus nicht an, Senden per Tippen ging), TalkBack, geteilter Bildschirm und Akku-Sparmodus, 400/700/1000/1280 dp einzeln, zwei Spalten auf dem Tablet, Foto mit Ort und Datei aus Cloud-App (der angekommene Anhang ohne Ort ist nur durch Einheitstests belegt), 25 MB gesamt, Speicher fast voll, `am force-stop` und Flugmodus mitten im 20-MB-Hochladen, ob Graph den Namen im `From` behält, `X-Prudii-Id` bei echtem Outlook, echte Konten, Gmail, Aufgabe 21 aus Etappe 6.
