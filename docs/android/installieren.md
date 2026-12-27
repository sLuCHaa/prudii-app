# Prudii Mail für Android installieren / Installing Prudii Mail on Android

[Deutsch](#deutsch) · [English](#english)

## Deutsch

Prudii Mail für Android kommt nicht aus dem Play Store, sondern als APK von GitHub. Das Gerät darf Apps von dort nur installieren, wenn du es erlaubst.

### 1. APK laden und prüfen

1. Lade die APK über den festen Link: `https://github.com/sLuCHaa/prudii-app/releases/download/android-stable/prudii-mail-android.apk`. Er zeigt immer auf die neueste Version. Die Prüfsumme liegt unter `…/android-stable/prudii-mail-android.apk.sha256`. (Wer eine bestimmte Version will, nimmt auf der Seite „Releases“ einen Eintrag, dessen Name mit `android-v` beginnt; die mit `v` sind die PC-Version.)
2. Prüfe die Prüfsumme: Am PC `sha256sum -c prudii-mail-android.apk.sha256` (Windows: `certutil -hashfile prudii-mail-android.apk SHA256` und mit dem Wert in der `.sha256`-Datei vergleichen). Stimmt sie nicht, installiere die Datei nicht.

### 2. „Unbekannte Apps installieren“ erlauben

1. Öffne die APK in „Eigene Dateien“ (oder im Browser-Download).
2. Android fragt, ob diese Quelle Apps installieren darf. Tippe auf **Einstellungen** und schalte **Von dieser Quelle zulassen** ein. Der Weg von Hand: **Einstellungen → Apps → Besondere Zugriffsrechte → Unbekannte Apps installieren**.
3. Gehe zurück und tippe auf **Installieren**.

### 3. Samsung Auto Blocker

Der Auto Blocker blockiert Apps von außerhalb der Stores. Auf vielen Samsung-Geräten ist er ab Werk an. Dann bricht die Installation ab.

1. **Einstellungen → Sicherheit und Datenschutz → Auto Blocker.**
2. Schalte **Auto Blocker** aus.
3. Installiere die APK.
4. Schalte den Auto Blocker danach wieder ein.

**Nachteil:** Solange er aus ist, fehlt dieser Schutz für **alle** Apps. **Für jedes Update** musst du ihn wieder kurz ausschalten (Schritte 1 bis 4). Bricht ein Update in der App ab, zeigt sie diesen Weg an.

### 4. Updates in der App

**Einstellungen → Updates.** Die App sucht einmal am Tag nach einer neuen Version (abschaltbar) und beim Tippen auf **Jetzt suchen**. Sie lädt die Datei erst, wenn du auf **Aktualisieren** tippst, prüft die Prüfsumme und installiert dann. Während einer Sendung wartet sie. Samsung: Auto Blocker vorher ausschalten (Abschnitt 3).

### 5. Übernahme vom PC

1. Am PC in Prudii Mail ein Backup **mit Zugangsdaten** erstellen. Wähle dabei ein Passwort (Mindestlänge 8 Zeichen) und merke es dir; ohne es sind die Zugangsdaten nicht lesbar.
2. Kopiere die Backup-Datei (`.zip`) aufs Handy (USB, Cloud oder E-Mail an dich selbst).
3. In der App: **Einstellungen → Vom PC übernehmen**, Datei wählen, Passwort eingeben, Vorschau prüfen, **Übernehmen**.
4. Die App übernimmt Konten, Signaturen und die gespeicherten POP3-Mails.

### 6. Google und Microsoft neu anmelden

Anmeldungen bei Google und Microsoft liegen nicht im Backup. Konten dieser Anbieter werden angehalten und zeigen **Jetzt anmelden**. Tippe darauf und melde dich mit demselben Konto an. Gmail mit App-Passwort läuft als IMAP und braucht keine neue Anmeldung.

### 7. Entwicklerprüfung von Google (ab 2027)

Google will ab der weltweiten Einführung 2027 nur noch Apps von angemeldeten Entwicklern installieren lassen. Ohne Anmeldung geht die Installation dann nur über ADB (am PC) oder einen Weg mit einem Tag Wartezeit; das gilt auch für Updates. Einzelheiten und der Stand: `docs/android/plan.md`, Abschnitt 4.6.

### 8. Was bei Schlüsselverlust passiert

Jede Version wird mit einem Schlüssel des Projekts signiert. Android installiert ein Update nur, wenn der Schlüssel derselbe ist. Geht der Schlüssel verloren, sind keine Updates mehr möglich: Du musst die App löschen und die neue Version frisch installieren (Konten mit Backup vom PC oder neu anlegen). Darum gibt es Sicherungen des Schlüssels außerhalb von GitHub.

### 9. Umzug von der Testapp

Die Testapp (`com.prudii.mail.debug`) und die Release-App (`com.prudii.mail`) sind zwei getrennte Apps mit eigenen Daten und eigenem Schlüssel. Sie laufen nebeneinander; die Release-App ersetzt die Testapp nicht. Konten und Mails kommen mit einer Sicherung vom PC (Abschnitt 5) herüber. Danach kannst du die Testapp selbst deinstallieren.

Weil es eine neue App ist, fragt Android alles noch einmal: „Unbekannte Apps installieren“ für die Quelle der Datei (Abschnitt 2), Benachrichtigungen, Akku-Ausnahme und Anmeldungen bei Google und Microsoft (Abschnitt 6). Prüfe nach dem ersten Start diese Erlaubnisse.

## English

Prudii Mail for Android is not in the Play Store. It comes as an APK from GitHub, and your phone only installs it if you allow that.

### 1. Download and verify the APK

1. Download the APK from the fixed link: `https://github.com/sLuCHaa/prudii-app/releases/download/android-stable/prudii-mail-android.apk`. It always points to the newest version. The checksum is at `…/android-stable/prudii-mail-android.apk.sha256`. (For a specific version, pick an entry on the "Releases" page whose name starts with `android-v`; those starting with `v` are the desktop version.)
2. Check the checksum: on a PC run `sha256sum -c prudii-mail-android.apk.sha256` (Windows: `certutil -hashfile prudii-mail-android.apk SHA256` and compare with the value in the `.sha256` file). If it differs, do not install the file.

### 2. Allow "Install unknown apps"

1. Open the APK in "My Files" (or the browser download).
2. Android asks whether this source may install apps. Tap **Settings** and turn on **Allow from this source**. Manually: **Settings → Apps → Special access → Install unknown apps**.
3. Go back and tap **Install**.

### 3. Samsung Auto Blocker

Auto Blocker blocks apps from outside the stores. On many Samsung devices it is on by default, and the installation fails.

1. **Settings → Security and privacy → Auto Blocker.**
2. Turn **Auto Blocker** off.
3. Install the APK.
4. Turn Auto Blocker back on.

**Downside:** while it is off, this protection is missing for **all** apps. **For every update** you have to switch it off briefly again (steps 1 to 4). If an update in the app fails, it shows this path.

### 4. Updates in the app

**Settings → Updates.** The app looks for a new version once a day (you can turn this off) and when you tap **Check now**. It downloads only after you tap **Update**, verifies the checksum, then installs. It waits while a mail is being sent. Samsung: turn Auto Blocker off first (section 3).

### 5. Taking over from the PC

1. On the PC, create a backup **with credentials** in Prudii Mail. Choose a passphrase (at least 8 characters) and remember it; without it the credentials cannot be read.
2. Copy the backup file (`.zip`) to the phone (USB, cloud, or mail it to yourself).
3. In the app: **Settings → Take over from PC**, choose the file, enter the passphrase, check the preview, **Take over**.
4. The app imports accounts, signatures and the stored POP3 mails.

### 6. Sign in to Google and Microsoft again

Google and Microsoft sign-ins are not part of the backup. Such accounts are paused and show **Sign in now**. Tap it and sign in with the same account. Gmail with an app password runs as IMAP and needs no new sign-in.

### 7. Google developer verification (from 2027)

From the worldwide rollout in 2027, Google only lets apps from registered developers be installed. Without registration, installing works only through ADB (on a PC) or a path with a one-day wait; this applies to updates too. Details and status: `docs/android/plan.md`, section 4.6.

### 8. What happens if the signing key is lost

Every version is signed with the project's key. Android installs an update only if the key is the same. If the key is lost, no more updates are possible: you must uninstall the app and install the new version fresh (restore accounts from a PC backup or add them again). That is why the key is backed up outside GitHub.

### 9. Moving from the test app

The test app (`com.prudii.mail.debug`) and the release app (`com.prudii.mail`) are two separate apps with their own data and key. They run side by side; the release app does not replace the test app. Accounts and mails come over with a backup from the PC (section 5). Afterwards you can uninstall the test app yourself.

Because it is a new app, Android asks for everything again: "Install unknown apps" for the file's source (section 2), notifications, battery exemption, and Google and Microsoft sign-ins (section 6). Check these permissions after the first start.
