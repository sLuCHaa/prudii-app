# Anleitung: Prudii Mail für Android veröffentlichen

Das machst du selbst, Schritt für Schritt. Verteilt wird nur über GitHub, es gibt keinen Play Store und kein Google-Entwicklerkonto. Hintergrund und Pläne stehen in `release.md`.

**Vorweg, drei Regeln:**

1. **Schlüsseldatei und Passwort gehören nie ins Repo, nie in einen Chat, nie in ein Log.** Nur die Fingerabdrücke (Schritt 2) darfst du weitergeben, sie sind nicht geheim.
2. **Verlierst du den Schlüssel, gibt es nie wieder ein Update** für installierte Apps. Darum Schritt 1.3.
3. **Das Zertifikat steckt in jeder APK und ist für alle lesbar.** Was du beim Erzeugen eingibst, sieht jeder. Gib darum nur den Namen „Prudii“ an: kein Ort, keine Anschrift, keine private Mail, kein echter Name.

## 1. Schlüssel erzeugen und zweimal sichern

Im eigenen Terminal, nicht im Repo-Ordner und nicht in einem Ordner, der mit einer Cloud abgeglichen wird. Wähle einen leeren Ordner, zum Beispiel `schluessel` in deinem Benutzerordner.

1. [ ] Befehl (eine Zeile; `-dname` setzt den Namen, damit keine Fragen nach Ort oder Land kommen):

   ```
   keytool -genkeypair -keystore prudii-release.jks -alias prudii -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Prudii"
   ```

   - `keytool` kommt mit dem JDK. Fehlt der Befehl, starte ihn aus dem `bin`-Ordner des JDK (das, mit dem du Android baust).
   - Er fragt nach einem **Passwort** (zweimal). Wähle ein langes, eigenes, das du nirgends sonst benutzt.
   - Fragt er danach nach einem Schlüsselpasswort, drücke die Eingabetaste: Dann gilt dasselbe Passwort. Notiere dir: Das Passwort für Datei und Schlüssel ist dasselbe.
   - Der Alias ist `prudii`. Auch das ist später ein Secret (Schritt 3).
2. [ ] Prüfen, dass die Datei da ist und sich öffnen lässt: `keytool -list -keystore prudii-release.jks -alias prudii`. Es muss ein Eintrag `prudii` erscheinen, ohne Fehler.
3. [ ] **Zweimal sichern, an zwei getrennten Orten außerhalb von GitHub:**
   - Ort A: Passwort-Manager, Datei als Anhang **und** Passwort.
   - Ort B: ein USB-Stick, der nicht am Rechner steckt (Datei und das Passwort getrennt vom Stick aufbewahrt).
   - Danach: Von Ort B die Datei auf einen anderen Rechner kopieren und dort mit `keytool -list` öffnen. Erst wenn das klappt, gilt die Sicherung.
4. [ ] Die Datei danach nur noch für Schritt 2 und 3 brauchen. Nicht in E-Mails, Messenger oder Foto-Backups legen.

## 2. Fingerabdrücke ablesen und weitergeben

1. [ ] `keytool -list -v -keystore prudii-release.jks -alias prudii`. Notiere **SHA1** und **SHA256** aus der Zeile „Zertifikatsfingerabdruck“ (mit Doppelpunkten, wie angezeigt).
2. [ ] Den **Microsoft-Hash** (Base64 des SHA-1) liefert in Git Bash:

   ```
   keytool -exportcert -alias prudii -keystore prudii-release.jks | openssl sha1 -binary | openssl base64
   ```

   Er endet meist auf `=`. Das ist richtig.
3. [ ] Gib SHA-1, SHA-256 und Microsoft-Hash dem Koordinator. Der trägt sie in `android/gradle.properties` (`prudii.releaseSignatureHash`) und `docs/android/fingerabdruecke.md` ein. **Warte damit nicht auf die Schritte 4 und 5**, aber ohne den Eintrag baut der Probelauf (Schritt 6) keine nutzbare Anmeldung.

## 3. GitHub: Umgebung, vier Secrets, eine Variable

Im Repo `sLuCHaa/prudii-app` auf github.com: „Settings“ → „Environments“.

1. [ ] „New environment“, Name genau **`android-release`**.
2. [ ] „Deployment branches and tags“ → „Selected branches and tags“, dann zwei Regeln hinzufügen: Branch `main` und Tag `android-v*`. Sonst kann kein Tag-Lauf die Secrets lesen.
3. [ ] „Required reviewers“ einschalten und dich selbst eintragen. So wartet jeder Lauf auf deine Freigabe. Falls GitHub verlangt, dass jemand anderes freigibt, „Prevent self-review“ aus lassen.
4. [ ] Unter „Environment secrets“ **vier Secrets** anlegen (nicht unter „Repository secrets“):

   | Name | Inhalt |
   |---|---|
   | `ANDROID_KEYSTORE_BASE64` | die Schlüsseldatei als Base64 (siehe unten) |
   | `ANDROID_KEYSTORE_PASSWORD` | das Passwort aus Schritt 1 |
   | `ANDROID_KEY_ALIAS` | `prudii` |
   | `ANDROID_KEY_PASSWORD` | dasselbe Passwort wie oben |

   Base64 in PowerShell, im Ordner der Datei, direkt in die Zwischenablage (nichts wird angezeigt oder gespeichert):

   ```
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("prudii-release.jks")) | Set-Clipboard
   ```

   Dann in das Feld des Secrets einfügen. Danach die Zwischenablage mit etwas anderem überschreiben.
5. [ ] Unter „Environment variables“ **eine Variable** (die ist öffentlich): `ANDROID_CERT_SHA256` = der SHA-256 aus Schritt 2. Doppelpunkte und Groß- oder Kleinschreibung sind egal.
6. [ ] Prüfen: Alle vier Secrets und die Variable stehen in der Umgebung `android-release`, die Namen stimmen Buchstabe für Buchstabe.
7. [ ] „Settings“ → „General“ → „Releases“: **„Immutable releases“ muss aus sein.** Sonst lässt sich der feste Download-Link (`android-stable`) nicht erneuern.

## 4. Google: Anmeldung für die Release-App

https://console.cloud.google.com, dasselbe Projekt wie für die Desktop-Anmeldung und den Test-Client.

1. [ ] „Google Auth Platform“ → „Clients“ → „Create client“ → Typ „Android“.
2. [ ] Name „Prudii Android“, Paketname **`com.prudii.mail`** (ohne `.debug`), **SHA-1 des Release-Schlüssels** aus Schritt 2. Den Test-Client `com.prudii.mail.debug` nicht ändern.
3. [ ] „Audience“ öffnen und den „Publishing status“ ablesen:
   - **„Testing“:** Die Anmeldung läuft nach 7 Tagen ab, und nur eingetragene Testnutzer (bis zu 100) kommen hinein. Das ist für den Probelauf in Ordnung, für Version 1.0.0 nicht. Sag dem Koordinator, was dort steht.
   - **„In production“:** nichts zu tun.
4. [ ] „Data Access“: `https://mail.google.com/` muss in der Liste stehen.

## 5. Microsoft: Anmeldung für die Release-App

https://entra.microsoft.com, die vorhandene App (dieselbe wie bisher).

1. [ ] „App registrations“ → „All applications“ → die App öffnen.
2. [ ] „Authentication“ → „Add a platform“ → „Android“ (eine zweite Plattform, die vorhandene bleibt).
3. [ ] Paketname **`com.prudii.mail`**, „Signature hash“ = der **Microsoft-Hash** aus Schritt 2. Speichern.
4. [ ] Die Seite zeigt eine Adresse `msauth://com.prudii.mail/…`. Sie muss zum Hash passen; schicke sie dem Koordinator zum Abgleich (sie ist nicht geheim).

## 6. Probelauf ohne Release

Erst, wenn der Koordinator die Änderungen gemergt hat und Schritt 2.3 erledigt ist.

1. [ ] Auf github.com: „Actions“ → „Android Release“ → „Run workflow“, Branch `main`, **„dry_run“ angehakt lassen**, Tag-Feld leer.
2. [ ] Der Lauf wartet auf deine Freigabe („Review deployments“ → `android-release` ankreuzen → „Approve and deploy“).
3. [ ] Erwartet: Der Lauf wird grün, legt aber **keinen Release** an. Die APK hängt als Artefakt `android-build` am Lauf (unten auf der Seite des Laufs). Lade sie und gib sie dem Koordinator zur Prüfung, bevor du weitermachst.

## 7. Probe-Release 0.9.0 und 0.9.1

Alle Android-Releases sind „Pre-release“ und nie „Latest“. Das Schild bleibt, das ist gewollt. Den Tag setzt du erst, wenn der Koordinator sagt, dass die Texte für die Version liegen (`android/release-notes/<version>/en.txt`, ohne sie bricht ein echter Release ab).

1. [ ] Tag `android-v0.9.0` auf `main` setzen und hochladen (oder den Koordinator darum bitten):

   ```
   git checkout main
   git pull
   git tag android-v0.9.0
   git push origin android-v0.9.0
   ```
2. [ ] Lauf unter „Actions“ freigeben (wie in Schritt 6.2). Danach liegen unter „Releases“ der Release `android-v0.9.0` und der feste Release `android-stable` (mit `prudii-mail-android.apk`, `.sha256` und `android-latest.json`).
3. [ ] Auf dem Handy und dem Tablet: **Testapp sichern** (Export in der App), dann die Release-App von GitHub laden und installieren (Android fragt nach der Erlaubnis für „Aus dieser Quelle installieren“). Gmail und Microsoft anmelden, Sicherung übernehmen. In der **Testapp** Benachrichtigungen und Abruf ausschalten, sonst meldet sich jede Mail doppelt. Die Testapp bleibt installiert.
4. [ ] Dasselbe mit `android-v0.9.1` (Tag setzen, pushen, freigeben). Auf dem Gerät mit 0.9.0 in der App unter „Updates“ aktualisieren. Danach müssen Konten, Mails, Entwürfe und Abruf noch da sein. Probiere es dreimal: einmal ohne die Erlaubnis zum Installieren, einmal mit eingeschaltetem Auto Blocker, einmal offline.
5. [ ] Kontrolle, dass der Desktop unberührt ist: Unter „Releases“ ist der mit „Latest“ markierte weiterhin ein `v…`-Release der Desktop-App, **kein** `android-v…`.

Geht ein Schritt schief, melde dem Koordinator genau den Schritt und die Fehlermeldung (ohne Passwörter), nicht den ganzen Log.

## 8. Der erste echte Release

1. [ ] Nur wenn Schritt 7 komplett gut war: Tag `android-v1.0.0` wie in Schritt 7.1, freigeben.
2. [ ] Sag dem Koordinator Bescheid. Der Link für die Website lautet:

   `https://github.com/sLuCHaa/prudii-app/releases/download/android-stable/prudii-mail-android.apk`

   Daneben liegt die Prüfsumme als `prudii-mail-android.apk.sha256`.
3. [ ] Danach die Schritte 1 und 3 nur wiederholen, wenn du den Schlüssel erneuern musst. Eine neue Schlüsseldatei bedeutet eine neue App, die sich nicht über die alte installieren lässt.

## Kurzliste

- [ ] Schlüssel erzeugt, nur Name „Prudii“, zweifach gesichert und Sicherung geprüft
- [ ] Fingerabdrücke dem Koordinator gegeben
- [ ] Umgebung `android-release`, vier Secrets, Variable `ANDROID_CERT_SHA256`, du als Freigeber, „Immutable releases“ aus
- [ ] Google-Client für `com.prudii.mail`, Microsoft-Plattform für `com.prudii.mail`
- [ ] Probelauf ohne Release grün
- [ ] 0.9.0 und 0.9.1 geprüft
- [ ] 1.0.0 veröffentlicht, Link an die Website
