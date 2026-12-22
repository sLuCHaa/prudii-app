# Testapp auf Handy und Tablet

Die Testapp prüft nur, ob der Abruf im Hintergrund zuverlässig läuft. Sie zählt neue Mails, zeigt sie aber nicht an und kann nichts senden. Auf dem Server ändert und löscht sie nichts.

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

Du kannst die Testapp auch gegen einen Mailserver in deinem Netz prüfen. Dafür braucht der Server ein eigenes Test-Zertifikat, das die IP-Adresse deines Rechners als SAN enthält.

1. Erzeuge das Test-Zertifikat mit dieser IP als SAN.
2. Installiere es auf dem Gerät als CA-Zertifikat (Einstellungen, Sicherheit, Zertifikat installieren).
3. Richte in der App ein Konto für den lokalen Server ein.
4. **Entferne das Zertifikat nach dem Test wieder.**

Das ist wichtig: Solange es installiert ist, vertraut der Debug-Build ihm auch bei echten Konten. Der Release-Build vertraut nur den System-Zertifikaten.

## Passwörter

Die App verschlüsselt Passwörter mit einem Schlüssel aus dem Android Keystore, der das Gerät nicht verlässt. Sie stehen nicht im Protokoll und nicht in Backups. Tokens von Google holt Prudii bei Bedarf von den Play-Diensten und hält sie nur im Arbeitsspeicher. Microsofts Bibliothek (MSAL) speichert ihre Tokens selbst, verschlüsselt, in den App-Einstellungen; Prudii schreibt sie nirgends hin, auch nicht ins Protokoll oder ins Backup. Nach einem Gerätewechsel gibst du sie neu ein.
