# Fingerabdrücke der Android-Signaturschlüssel

Fingerabdrücke sind nicht geheim. Schlüsseldatei und Passwort liegen nie im Repo.

## Test-Schlüssel (`prudii-test`)

Signiert die Testversion `com.prudii.mail.debug`. Die Datei liegt unter `~/.prudii/android-test.jks`; Pfad und Passwort stehen in `~/.gradle/gradle.properties` als `prudii.testKeystore` und `prudii.testKeystorePassword`. Fehlen die Einträge, zum Beispiel in der CI, signiert der übliche Debug-Schlüssel.

| Art | Wert |
|---|---|
| SHA-1 | `AC:5E:10:7B:1A:C2:80:BB:6F:71:0D:BC:C2:75:71:C9:7E:99:5A:1D` |
| SHA-256 | `9D:7A:69:79:4A:F0:C8:F4:25:0B:7E:E3:24:F6:DC:5B:7F:E6:23:18:3D:FD:7B:11:6A:61:D8:A1:22:88:0A:7B` |
| Microsoft-Hash (Base64 des SHA-1) | `rF4QexrCgLtvcQ28wnVxyX6ZWh0=` |
