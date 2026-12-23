# Testapp auf Handy und Tablet

Die Testapp ruft Mails aus IMAP- und Gmail-Konten ab, speichert sie auf dem Gerät und zeigt sie in einer Mailliste. Sie ändert auf dem Server **Gelesen, Stern und Ordner**: Wer eine Mail liest, mit Stern markiert, archiviert oder löscht (Papierkorb), ändert das auch auf dem Server; das geht auch offline und wird später nachgeholt. Senden kann sie nichts. Outlook (Microsoft Graph) und POP3 zeigen ihre Mails ebenfalls und gleichen sie ab; POP3 kennt keine Ordner, Gelesen und Sterne, die App führt sie nur auf dem Gerät.

APK: `android/app/build/outputs/apk/debug/app-debug.apk`

Handy und Tablet richtest du getrennt ein.

## 1. Installieren

1. Kopiere die APK auf das Gerät.
2. Samsung: Schalte den Auto Blocker aus unter **Einstellungen → Sicherheit und Datenschutz → Auto Blocker**. Solange er aus ist, fehlt dieser Schutz für alle Apps. Schalte ihn nach dem Installieren wieder ein. Für jedes Update muss er kurz aus sein.
3. Öffne die APK in „Eigene Dateien“ und erlaube die Installation, wenn Android fragt.

Die App heißt „Prudii“.

## 2. Konto anlegen

1. Tippe auf **Konto hinzufügen** und wähle Gmail, Outlook, IMAP oder POP3.
2. Gmail und Outlook: Tippe auf **Mit Google anmelden** oder **Mit Microsoft anmelden** und melde dich im Fenster an. Es gibt keine Felder und kein Passwort in der App.
3. IMAP und POP3: Trage Server, Port, Benutzername und Passwort ein. IMAP nutzt meist Port 993. POP3 nutzt 995 mit TLS oder 110 mit STARTTLS. Tippe dann auf **Speichern**.
4. Die App ruft sofort ab und zeigt das Ergebnis.

- **Gmail:** Die App holt über IMAP, mit einem Token von Google. Das Token bleibt nur im Arbeitsspeicher. Hat das Gerät keine Google-Dienste, nimm IMAP mit Server `imap.gmail.com` und einem App-Passwort aus deinem Google-Konto. Dein normales Passwort funktioniert nicht.
- **Outlook:** Die App holt über Microsoft Graph. Für „Sofort“ braucht sie zusätzlich IMAP. Schalte dafür **IMAP** in Outlook ein, und erlaube es in der App mit **IMAP erlauben**, wenn bei „Sofort“ steht „Zurzeit alle 2 Minuten“. Ohne IMAP läuft das Konto trotzdem, nur alle 2 Minuten. Die App prüft später still noch einmal, ob IMAP jetzt geht (nach 1 Stunde bei Netzproblemen, sonst nach 24 Stunden). Du musst dafür nichts tun.
- **Neu anmelden:** Meldet die Karte „Neu anmelden“, tippe darauf und melde dich mit demselben Konto an. Mit einem anderen Konto ändert sich nichts. Lege es dann als neues Konto an.
- **Fehler bei der Anmeldung:** Der Text nennt eine Nummer, zum Beispiel „Fehler 10“. Schreib sie mit auf. Bei Google heißt 10: Paketname oder SHA-1 passen nicht.
- **Erster Abruf:** meldet immer null neue Mails, denn die App merkt sich dabei nur den Stand.

Unter **Neue Mails holen** wählst du je Konto „Sofort“, einen Abstand in Minuten oder „Nur von Hand“. POP3 kann kein „Sofort“.

## 3. Zwei Akku-Schritte

1. **Akku freigeben:** Ohne Freigabe ruft die App nur alle 15 Minuten ab. Wähle „Sofort“ oder 5 Minuten, tippe auf **Akku freigeben** und bestätige.
2. **Nur Samsung:** Tippe auf **Liste öffnen** und trage Prudii bei „Nie in den Standby“ ein. Von Hand findest du die Liste unter **Einstellungen → Akku → Limits für Nutzung im Hintergrund**.

„Dauerhaft aktiv halten“ lässt du zuerst aus. Der Schalter ist nur für Geräte gedacht, auf denen Abrufe ausbleiben.

## 4. Laufen lassen

Lass das Gerät eine Stunde mit ausgeschaltetem Bildschirm liegen und schick dir zwischendurch ein paar Mails. Am besten läuft dabei ein IMAP- oder Gmail-Konto auf „Sofort“ und ein POP3-Konto alle 5 Minuten.

Steht beim nächsten Öffnen „Dein Gerät hat Prudii angehalten“, notiere das mit Uhrzeit. Genau solche Lücken suchen wir.

## 5. Protokoll teilen

Tippe auf **Protokoll teilen**. Die Datei enthält Zeiten, Kontoart, Netz, Ergebnis und die Zahl neuer Mails (Spalte `newMails`) der Abrufe, aber keine Adressen, Passwörter und Mails. Schreib Gerät, Android-Version und One-UI-Version dazu.

## Mit lokalem Mailserver testen

Du kannst die Testapp gegen einen Mailserver auf deinem Rechner prüfen, ohne ein echtes Konto und ohne ein Zertifikat auf dem Gerät zu installieren. Dazu baust du eine **zweite App** neben der vorhandenen: `com.prudii.mail.debug.lokal`, Name „Prudii Lokal“. Die vorhandene App und ihre Konten bleiben unberührt.

1. Erzeuge ein Test-Zertifikat für `localhost` (zum Beispiel mit `keytool` oder `openssl`) und starte den Mailserver damit (GreenMail oder Dovecot), IMAP mit TLS auf einem freien Port.
2. Baue die Variante: `./gradlew assembleDebug -PprudiiLokal -PprudiiLokalCa=<zertifikat.pem>` in `android/`. Nur diese Variante vertraut dem Zertifikat. Es kommt nie ins Repo. Ohne `-PprudiiLokal` ändert sich am Build nichts.
3. Installiere sie mit `adb install -r` und verbinde den Server: `adb reverse tcp:<Port> tcp:<Port>`.
4. Lege in der App ein IMAP-Konto an: Server `localhost`, dein Port, erfundener Benutzer und Passwort.
5. Mails zum Füllen: `python docs/android/messung/testpostfach.py --port <Port> --user U --password P --count 3000 --days 90 --cafile <zertifikat.pem>`. Das Skript verweigert jeden anderen Server als `localhost`.
6. Zum Schluss: `adb uninstall com.prudii.mail.debug.lokal`. Das ist die einzige App, die du so entfernst.

Installiere das Zertifikat **nicht** als CA auf dem Gerät: Ihm würde auch die vorhandene Debug-App bei echten Konten vertrauen.

Hinweis zu GreenMail: Es ignoriert das `INTERNALDATE` beim Anhängen (es nimmt die Ankunftszeit) und antwortet bei einigen tausend Mails auf jeden einzelnen `UID FETCH` erst nach etwa einer Sekunde. Der erste Abruf von 3.000 Mails bricht dort immer wieder mit „timeout“ ab. Für Mengentests ist Dovecot der bessere Server.

### Senden prüfen (Etappe 7)

- **IMAP-Server:** `java -cp <GreenMail-Klassenpfad> docs/android/messung/GreenMailServer.java <port> <keystore.p12> <passwort> <benutzer> <kennwort>` startet GreenMail (IMAPS auf 127.0.0.1). Der Anmeldename ist der Benutzer ohne `@example.test`. `testimap.py` gibt es nicht.
- **SMTP:** `testsmtp.py --accept <ordner> --user U --password P` nimmt Mails an und legt sie als `.eml` ab. Mit `--cut before-dot|after-dot --cut-every 3` bricht jede dritte ab, mit `--refuse-rcpt` und `--size` lehnt er ab. In der App die Sicherheit des Ausgangsservers auf SSL/TLS stellen.
- **Graph:** `testgraph.py --accept <ordner>` nimmt Entwürfe, Anhänge und `/send` an; `--cut before-send|after-send --cut-every 3` bricht ab.
- **POP3:** `testpop3.py --deliver-from <ordner>` liefert abgelegte Mails beim nächsten Abruf aus.
- **Zählen:** `python docs/android/messung/zaehlen.py <ordner>` meldet Mails, Message-IDs und doppelte, ohne Adressen.
- Der Flugmodus des Emulators sperrt `adb reverse` nicht. Für „ohne Netz“ den Testserver anhalten.

### Outlook und POP3 in der Lokal-Variante

Outlook läuft ohne echtes Konto gegen einen Test-Graph-Server, POP3 gegen einen lokalen POP3-Server (zum Beispiel Dovecot). Beide nur über `adb reverse`; erfundene Inhalte, nie ein echtes Konto.

1. **Outlook:** Starte `python docs/android/messung/testgraph.py --port <Port> --certfile <zertifikat.pem> --keyfile <schluessel.pem> --count 3000 --days 90`. Das Skript lauscht nur auf `127.0.0.1` und verweigert jede andere Adresse. Das Zertifikat gilt für `localhost` und dient auch als `-PprudiiLokalCa`.
2. Baue: `./gradlew assembleDebug -PprudiiLokal -PprudiiLokalCa=<zertifikat.pem> -PprudiiLokalGraph=https://localhost:<Port>` in `android/`. `-PprudiiLokalGraph` gibt es nur mit `-PprudiiLokal`, die Adresse muss `https` und `localhost` sein; mit `-PprudiiLokal` gibt es keine Release-Variante. In dieser Variante liefert **Mit Microsoft anmelden** ohne Microsoft-Seite ein erfundenes Testkonto. In der normalen App ist davon nichts enthalten.
3. Installiere mit `adb install -r` und leite den Port weiter: `adb reverse tcp:<Port> tcp:<Port>`.
4. Lege ein Outlook-Konto an. Der Server hat die Steuerbefehle `/_control/…` (zustellen, verschieben, gelesen, löschen, nächste Antwort 410, 429 mit `Retry-After`, Verbindung trennen, Stand), zu erreichen nur vom Rechner (`curl -k -X POST https://127.0.0.1:<Port>/_control/gone`).
5. **POP3:** Ohne `dovecot-pop3d` startest du `python docs/android/messung/testpop3.py --port <Port> --control-port <Steuerport> --certfile <zertifikat.pem> --keyfile <schluessel.pem> --count 5000 --days 90` (nur Standardbibliothek, lauscht nur auf `127.0.0.1`, erfundene Mails; Steuerbefehle `deliver`, `uidl-reset`, `fail-retr`, `drop-next`, `stat` am Steuerport). Alternativ Dovecot mit TLS auf einem freien Port, `adb reverse tcp:<Port> tcp:<Port>`, Konto in der App mit Server `localhost`, POP3 und erfundenen Zugangsdaten. Füllen mit `docs/android/messung/testpostfach.py` über IMAP in dasselbe Postfach. „Alle UIDL neu“ prüfst du mit `pop3_uidl_format` in Dovecot.
6. **Postausgang (SMTP):** `python docs/android/messung/testsmtp.py --port <Port> --certfile <zertifikat.pem> --keyfile <schluessel.pem>` (nur Standardbibliothek, lauscht nur auf `127.0.0.1`). Es nimmt nur Anmeldungen an (`AUTH PLAIN` und `AUTH LOGIN`, Standard `test`/`test`, änderbar mit `--user` und `--password`), antwortet bei falschem Passwort mit 535, lehnt `MAIL FROM` immer ab, nimmt also nie eine Mail an, und schreibt nie ein Passwort. `--starttls` startet im Klartext und bietet erst dann TLS an (sonst TLS von Anfang an); `--refuse` antwortet auf jede Anmeldung mit 535. Dazu `adb reverse tcp:<Port> tcp:<Port>` und ein Konto mit Server `localhost`. Die Microsoft-Fehler „abgebrochen“, „Freigabe nötig“ und „kein IMAP-Recht“ liefert die erfundene Anmeldung in `LocalGraph.kt` bisher nicht; sie ist nicht über den Kontohinweis oder einen Build-Schalter steuerbar.

## Passwörter

Die App verschlüsselt Passwörter mit einem Schlüssel aus dem Android Keystore, der das Gerät nicht verlässt. Sie stehen nicht im Protokoll und nicht in Backups. Tokens von Google holt Prudii bei Bedarf von den Play-Diensten und hält sie nur im Arbeitsspeicher. Microsofts Bibliothek (MSAL) speichert ihre Tokens selbst, verschlüsselt, in den App-Einstellungen; Prudii schreibt sie nirgends hin, auch nicht ins Protokoll oder ins Backup. Nach einem Gerätewechsel gibst du sie neu ein.
