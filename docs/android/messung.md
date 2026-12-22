# Messung Etappe 2 (Vorlage)

Hier stehen nur Zahlen und Gerätedaten, keine Adressen und keine Passwörter. `adressen.txt`, `sent.csv`, Protokolle und `batterystats` bleiben lokal (siehe `.gitignore`).

Ablauf: Vor jeder Nacht auf mindestens 80 % laden, `adb shell dumpsys batterystats --reset`, Kabel ab, `testmails.py` starten. Danach `adb shell dumpsys batterystats com.prudii.mail.debug` sichern, Protokoll teilen und auswerten:

```
python docs/android/messung/auswertung.py sync-log.csv --sent sent.csv --from ISO --to ISO
```

## Geräte

Uhren prüfen: Geräte und Sende-Rechner höchstens 2 Sekunden auseinander.

| | Gerät 1 | Gerät 2 |
|---|---|---|
| Modell | | |
| Android | | |
| One UI | | |
| Auto Blocker | | |
| Stufe im Akku-Menü | | |

## Nächte

Je Nacht 8 Stunden, ohne Kabel, beide Geräte zugleich, alle 20 Minuten eine Testmail an jedes Konto.

| Nacht | Einstellung | Konten |
|---|---|---|
| 1 | alles aus, Vergleich für den Akku | keine |
| 2 | 15 min, ohne Akku-Freigabe | alle vier |
| 3 | 5 min, mit Freigabe | alle vier |
| 4 | Sofort mit IDLE, mit Freigabe | IMAP, Gmail, Outlook-Klingel |
| 5 | Sofort mit IDLE, ohne Freigabe | wie Nacht 4 |
| 6 | Outlook alle 2 min, mit Freigabe | nur Outlook |

Für jede Nacht (und je Gerät) eine Tabelle:

### Nacht N, Gerät G

| Kontoart | Abstand min (Median / 95 % / Max) | Verzögerung min (Median / 95 % / Max) | fehlende Mails | idle-lost | bell-off | Fehler |
|---|---|---|---|---|---|---|
| | | | | | | |

| Akku vorher in % | Akku nachher in % | Verbrauch in Prozentpunkten | Verbrauch der App in mAh | Verbrauch der App in % |
|---|---|---|---|---|
| | | | | |

## Zielwerte (Aufgabe 12)

Mit Akku-Freigabe und Samsung-Eintrag:

- 5 min: 95 % der Abstände höchstens 7 min, keiner über 15 min, für alle vier Kontoarten.
- Sofort mit IDLE: 95 % der Mails in 60 s. Outlook alle 2 min: 95 % in 3 min.
- Akku: höchstens 3 Prozentpunkte mehr je Nacht als „aus“, beim 2-Minuten-Weg höchstens 5.

Ein knappes Ergebnis: die Nacht wiederholen, das Ziel nicht ändern.
