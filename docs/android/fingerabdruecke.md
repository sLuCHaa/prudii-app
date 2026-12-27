# Fingerabdrücke der Android-Signaturschlüssel

Fingerabdrücke sind nicht geheim. Schlüsseldatei und Passwort liegen nie im Repo.

## Test-Schlüssel (`prudii-test`)

Signiert die Testversion `com.prudii.mail.debug`. Die Datei liegt unter `~/.prudii/android-test.jks`; Pfad und Passwort stehen in `~/.gradle/gradle.properties` als `prudii.testKeystore` und `prudii.testKeystorePassword`. Fehlen die Einträge, zum Beispiel in der CI, signiert der übliche Debug-Schlüssel.

| Art | Wert |
|---|---|
| SHA-1 | `AC:5E:10:7B:1A:C2:80:BB:6F:71:0D:BC:C2:75:71:C9:7E:99:5A:1D` |
| SHA-256 | `9D:7A:69:79:4A:F0:C8:F4:25:0B:7E:E3:24:F6:DC:5B:7F:E6:23:18:3D:FD:7B:11:6A:61:D8:A1:22:88:0A:7B` |
| Microsoft-Hash (Base64 des SHA-1) | `rF4QexrCgLtvcQ28wnVxyX6ZWh0=` |

## Release-Schlüssel (`com.prudii.mail`)

Signiert die Release-App. Den Schlüssel erzeugt der Besitzer selbst; er liegt nur als Secret in der geschützten GitHub-Umgebung `android-release` und in zwei Sicherungen des Besitzers, nie im Repo.

Der Microsoft-Hash des Release-Schlüssels (Base64 des SHA-1) gehört in `android/gradle.properties` als `prudii.releaseSignatureHash`. Er ist nicht geheim. Daraus entstehen die Adresse `msauth://com.prudii.mail/<hash>` im Manifest und `msal_config.json` der Bauart `release`. Solange der Eintrag leer ist, lässt `scripts/android-verify-apk.sh` keine signierte APK durch. Dasselbe gilt, wenn Paketname oder Hash der APK nicht zum Zertifikat passen. Die Bauart `schnell` und die Testversion behalten die Adresse des Test-Schlüssels.

| Art | Wert |
|---|---|
| SHA-1 | noch nicht erzeugt |
| SHA-256 | noch nicht erzeugt (kommt auch als Variable `ANDROID_CERT_SHA256` in die Umgebung) |
| Microsoft-Hash (Base64 des SHA-1) | noch nicht erzeugt |
