# Android-Feinschliff: Leseansicht, Bewegungen, Anhänge

> **Für Worker:** Lies nur deine Etappe, „Regeln“ und „Stand“. Je Etappe ein frischer Worker auf demselben Branch, Test zuerst, eigene Commits je Etappe.

**Ziel:** Mails sind gut lesbar, Bewegungen wirken hochwertig, Anhänge sind auf einen Blick erkennbar.

**Freigabe:** Der Besitzer hat die Vorschau am 25.12.2026 ohne Änderungen freigegeben. Bilder im Anhang laden im WLAN bis 3 MB je Bild von selbst, sonst erst auf Tipp. Vorschau und Bericht liegen außerhalb des Repos; den Pfad nennt der Auftrag.

## Regeln

- Branch `sLuCHaa/android-feinschliff`, nur lokale Commits. Kein Push, kein PR, `main` nicht anfassen, bis der Auftrag etwas anderes sagt.
- Das Repo ist öffentlich: keine echten Namen, Adressen oder Mail-Inhalte in Code, Tests, Bildern oder Commits. Keine Hinweise auf Werkzeuge in Commits und Trailern.
- Neue Texte in en (Standard), de, es, fr, pt, ru, zh. Bildschirme bei 400, 700 und 1280 dp prüfen, hell und dunkel, Schriftgröße 1,0 und 2,0.
- Keine neue Bibliothek. JavaScript in der WebView bleibt aus.
- Keine `connected…AndroidTest`-Aufgaben. Prüfbefehl in `android/`: `./gradlew testDebugUnitTest lintDebug assembleDebug`.
- Bei `LocalReducedMotion` nur Blenden bis 120 ms, keine Wege und keine Größen.
- Zeilennummern gelten für `46a6eac5`. Pfade sind relativ zu `android/`; `reader/` steht für `feature/reader/src/main/kotlin/com/prudii/mail/reader/`.

## Werte

Feder = Steifigkeit/Dämpfung. Die Kurven stehen in `PrudiiMotion` (kommt mit Etappe 2).

| Bewegung | Dauer und Kurve | Weg | Etappe |
|---|---|---|---|
| Mail öffnen, schließen | 380/0,9; zurück 700/0,9, Inhalt aus in 110 ms | Liste 97 %, 12 % dunkler | 2 |
| Text der Mail erscheint | 160 ms `Out` | 6 dp hoch, erst wenn die Seite bereit ist | 2 |
| Kopf aufklappen | 700/0,9 | Höhe und Blende | 3 |
| Betreff in der Leiste | folgt dem Scrollen über 24 dp | 8 dp hoch und einblenden, Linie darunter | 3 |
| Antwortleiste weg und zurück | 700/0,9 | eigene Höhe nach unten | 3 |
| Drücken | 120 ms `Standard` | auf 97 % | 3, 4 |
| Zu den Anhängen springen | 320 ms | | 4 |
| Bild öffnen, schließen | 380/0,9; zurück 700/0,9; Grund 200 ms | aus der Kachel; ab 96 dp nach unten schließt es | 4 |
| Laden | Ring folgt den Bytes, Haken 600/0,6 | Haken bleibt 350 ms | 4 |
| Laden bricht ab | 240 ms `Out` | Ruck 6 dp | 4 |
| Liste, Wischen, Ordnerwechsel, Auswahl, Stern, Schublade | `runde-2.md`, 1B Nr. 1, 4, 6, 7, 9 | | 5 |

---

## Etappe 1: Skalierung

**Ursache:** `reader/MailWeb.kt:167-172` (`PageView.fit`) lädt die ganze Mail verkleinert neu, sobald ein Teil zu breit ist, bis 40 % (`:35`). `core/rules/.../MailFit.kt:39` überspringt Tabellenzellen, `min-width` bleibt dort stehen.

**Bauen**

1. `MailFit.fit()`: In `style` von `td`, `th`, `col`, `colgroup` ein `min-width` über 320 px auf 0 setzen; `width` bleibt ein Wunsch wie bisher (Test `smallWidthsAndLimitsStay` schützt das).
2. `MailFit.fit()`: Jede Tabelle ohne Tabelle darüber in `<div class="prudii-wide">` setzen, vor `MailDark.apply`. Nicht bei `align="left"` oder `"right"`: Solche Tabellen stehen nebeneinander, ein Rahmen bräche das auf. Die Klasse als Konstante neben `GROUND`. Vorhandene Tests, die ganze Tabellen vergleichen, anpassen.
3. `page()` bekommt statt `zoom` eine Stufe:
   - Stufe 0: wie gesendet.
   - Stufe 1: `.prudii-wide{overflow-x:auto}.prudii-wide>table{zoom:z}` mit `z = max(0.8, Breite / nötige Breite)`. Der Text daneben bleibt, wie er ist.
   - Stufe 2: `body{zoom:…}` wie heute. Nur, wenn nach Stufe 1 noch etwas zu breit ist, oder auf Wunsch über „Ganze Breite zeigen“.
4. Die nötige Breite wird in Stufe 0 gemessen und für „Ganze Breite zeigen“ gemerkt.
5. **Falle:** `computeHorizontalScrollRange()` meldet nach dem Neuladen eine Zeit lang noch die alte Breite. Heute fällt das nicht auf, weil nur einmal gemessen wird. Vor der Messung für Stufe 2 `postVisualStateCallback` abwarten und danach etwa 150 ms.
6. `MailWeb` meldet nach außen `onWide` (Stufe 1 war nötig) und `onReady`, und nimmt `whole: Boolean`. `onReady` kommt nach `onPageCommitVisible`, `postVisualStateCallback` und der Messung. Nicht auf `onPageFinished` warten: Das wartet auch auf langsame Bilder.
7. Grundschrift in `BASE_CSS` von 15 px/1,6 auf 16 px/1,55. Die eingestellte Textgröße (`textZoom`) gilt weiter.
8. Chip „Ganze Breite zeigen“ / „Wieder normal lesen“ über der Mail, nur nach `onWide`. Wechsel: aus in 80 ms, ein in 160 ms.

**Tests:** `MailFitTest.cellMinWidthGoes`, `MailFitTest.outerTableGetsAFrame`, `MailFitTest.floatingTableStays`, `MailWebTest.wideBlocksShrinkNotTheText`, `MailWebTest.blocksNeverBelow80Percent`, `MailWebTest.wholeUsesTheBodyZoom`, `ReaderScreenTest.wholeWidthChipOnlyForWideMails`. Gerätetest `MailLookDeviceTest.wideMailIsScaled` anpassen (nur schreiben).

**In Chrome geprüft:** Mit dem CSS der App braucht eine Zelle mit `min-width:600px` 58 %, fünf Symbole nebeneinander 57 %, eine Tabelle mit fünf Spalten 60 %. Mit Stufe 1 bleibt der Text in allen Fällen gleich groß, und die Seite ist nicht zu breit. In einer Android-WebView ist das nicht geprüft.

## Etappe 2: 1B holen

`origin/sLuCHaa/android-runde2-stil` in den Branch mergen. Konflikte gibt es in `MainActivity.kt`, `PrudiiTheme.kt`, `MailRowItem.kt`, `ReaderScreen.kt` und `docs/android/runde-2.md`.

- `ReaderScreen.kt`: die Mailanzeige aus `main` behalten (`darkHtml`, `ground`, `onLink` bei `PlainText`, `heightIn(max = 50_000.dp)`). `PrudiiCard` und `TextCard` um die Mail fallen weg. `mailSender` und `afterMailMotion` übernehmen.
- `PrudiiTheme.kt`: Akzent, `LocalAppearance` und `LocalDarkTheme` aus `main`; Formen und `LocalReducedMotion` aus 1B.
- `MailRowItem.kt`: Zeilenhöhe nach `density` aus `main`; abgerundete Fläche aus 1B.
- `MainActivity.kt`: `ScreenChange` aus 1B; aus `main` die Wartezeit beim Senden (`takeDelay`, `SendNotice.Sending` mit `wait`) und `onOpenSignature`.
- `afterMailMotion()` (`core/ui/.../MailMotion.kt`) blendet erst ein, wenn die Bewegung zu Ende **und** die Seite bereit ist (`onReady` aus Etappe 1), spätestens nach 800 ms. Bis dahin Alpha 0,01 statt 0, weil eine unsichtbare WebView vielleicht nicht zeichnet und dann nie bereit wird. Auch ohne `LocalMailMotion` (Tablet) auf `onReady` warten.
- Commit `05084c4a` prüfen (Vergleich ab `ba1660fb`): Zurück-Geste abgebrochen, Drehen während der Bewegung, Zeile nicht mehr in der Liste, Bedienungshilfen und Fokus der verdeckten Liste, RTL, Tablet. Ergebnis in den „Stand“.

**Tests:** vorhandene aus 1B an `main` anpassen; neu `MailMotionTest.page_waits_until_it_is_ready`, `MailMotionTest.page_shows_after_the_time_limit`.

## Etappe 3: Kopf und Antwortleiste

Heute `reader/ReaderScreen.kt:186-243` (`Bar`, `Shown`) und `:276-295` (`ReplyButtons`).

- **Leiste:** 56 dp; der Betreff blendet dort ein, sobald er oben hinausscrollt. Stern in `LocalMailColors.current.star`, wenn gesetzt (heute ohne Farbe, `:197`).
- **Kopf:** Betreff 22/28 sp. Darunter eine Zeile: Bild 40 dp (`Avatar`, mit `mailPicture` aus 1B, damit es aus der Liste mitwandert), Name, „an mich und 1 weitere“, Uhrzeit rechts. Ein Tipp klappt Adressen und volles Datum auf. Warnungen (`ScamBanner`, `TrackerLine`) bleiben immer sichtbar. Bei einer Betrugswarnung steht die Adresse des Absenders auch zugeklappt da.
- `ReaderMail.recipients` ist ein fertiger Text. Für „an mich“ muss `ReaderBridge` zählen und eigene Adressen kennen (Vorbild `canReplyAll`, `ReaderBridge.kt:56-60`). Ist die eigene Adresse nicht dabei: erster Empfänger statt „mich“.
- **Breite:** Rand 20 dp, keine Karte. Die WebView geht bis zum Bildschirmrand; den Rand macht das CSS (`body{padding:0 20px}`, `.prudii-body` mit `margin:0 -20px;padding:0 20px`), damit farbige Mails und breite Tabellen bis an den Rand reichen. `ground` wird die Farbe des Hintergrunds.
- **Tablet:** Inhalt höchstens 720 dp plus Rand, mittig. Antwortknopf dort 220 dp breit.
- **Antwortleiste:** eine Reihe, 52 dp hoch, Radius 18: „Antworten“ gefüllt und breit, „Allen antworten“ und „Weiterleiten“ als Symbol mit Beschreibung für TalkBack. Sie liegt über dem Text, geht beim Herunterscrollen weg und kommt beim Hochscrollen, ganz oben und ganz unten zurück. Mit TalkBack bleibt sie immer stehen.

**Tests:** `ReaderScreenTest.details_open_on_tap`, `ReaderScreenTest.sender_address_shows_with_a_warning`, `ReaderScreenTest.reply_bar_hides_and_returns`, `ReaderScreenTest.reply_bar_is_one_row`, `ReaderScreenTest.title_appears_after_scrolling`, `ReaderScreenTest.text_is_at_most_720_wide`, `ReaderBridgeTest.counts_recipients_and_knows_own_address`.

## Etappe 4: Anhänge

Heute `reader/Attachments.kt` und `ReaderScreen.kt:258-263`.

- **Hinweis oben:** Chip „7 Anhänge, 31,5 MB“ im Kopf, ein Tipp springt hin.
- **Bilder:** eines groß (16:10), mehrere zu zweit (4:3), ab 700 dp zu dritt. Radius 16, Name und Größe unten auf einem Verlauf. Ohne geladene Datei: Fläche mit Bildsymbol, Name und Größe.
- **Selbst laden:** nur Bilder (`isPicture`) bis 3 MB (3.000.000 Bytes), nur in einem Netz ohne Datenlimit (`NET_CAPABILITY_NOT_METERED`), höchstens zwei zugleich, erst wenn die Mail offen ist. Nicht bei Betrugswarnung. Unbekannte Größe (0) zählt als zu groß. Fehler bleiben still, ein Tipp lädt. Schon geladene Bilder zeigt auch das Mobilnetz: `PartCache` um eine Abfrage ohne Laden ergänzen. `ReaderHost` bekommt dafür `unmetered()` und `cachedPart()`, beide mit Vorgabe, damit `FakeHost` weiterläuft.
- **Falle:** `ReaderViewModel.part()` verbindet Laden und Aktion und ignoriert einen zweiten Tipp. Tippt jemand auf ein Bild, das gerade von selbst lädt, muss es danach aufgehen.
- **Vorschau lesen:** im IO-Verteiler, `sampleSize` auf die Größe der Kachel; EXIF-Drehung beachten (`android.media.ExifInterface`).
- **Dateien:** Zeile mit 68 dp, Symbolfläche 44 dp in der Farbe der Art (PDF `#C2342B`, Tabelle `#1F7A4D`, Dokument `#2B5FB8`, Archiv und Rest `#6B6B76`) mit Kürzel. Art aus MIME, sonst aus der Endung. Name in einer Zeile, `TextOverflow.MiddleEllipsis` (heute nach zwei Zeilen ohne „…“ abgeschnitten, `Attachments.kt:88`).
- **Laden:** Ring um das Symbol, „3,3 von 4,8 MB“, X zum Abbrechen, am Ende Haken. Fehler in der Zeile, ein Tipp lädt neu.
- **PDF:** nach dem Laden die erste Seite über `PdfRenderer`, nie vor einem Tipp. Fehler (Passwort, kaputte Datei) fangen: dann keine Vorschau.
- **„Alle speichern“** ab zwei Anhängen: Ordner einmal über `OpenDocumentTree` wählen, Namen über `shareName` mit den schon vergebenen.
- **Betrachter:** schwarzer Grund (heute keiner, `:143`), wächst aus der Kachel, nach unten ziehen schließt, zwei Finger vergrößern **und** verschieben, Doppeltipp 2,5-fach, Speichern oben. Blättert durch alle Bilder der Mail, nicht nur durch die schon geöffneten (`ReaderScreen.kt:117`). Während des Lesens Ladekreis statt „Dieses Bild kann nicht gezeigt werden“ (`:149`).

**Tests:** `ReaderViewModelTest`: `small_pictures_load_by_themselves_on_wifi`, `nothing_loads_on_a_metered_network`, `large_or_unknown_pictures_wait_for_a_tap`, `nothing_loads_with_a_warning`, `tap_while_loading_opens_afterwards`. `AttachmentsTest`: `kind_from_mime_or_ending`, `long_name_keeps_its_ending`, `failed_row_loads_again_on_tap`, `viewer_pages_through_all_pictures`, `broken_pdf_has_no_preview`.

## Etappe 5: 1B.2 und 1B.3

Nach `runde-2.md`, Etappe 1B und „Festlegungen für 1B.2 und 1B.3“ (steht nach dem Merge aus Etappe 2 dort). Ergänzung aus der Vorschau: Der Stern im Mailkopf hüpft genauso, 600/0,6 ab halber Größe. `SwipeRow.kt:91` tippt schon einmal je Überschreitung; `glide` (`:72`) braucht die neuen Werte.

---

## Stand

- **25.12.2026: Etappe 1 geschrieben, ungebaut und ungelaufen** (lokaler Commit, nichts gepusht). Etappe 2 siehe unten; Etappen 3 bis 5 sind offen.
- **Gebaut (25.12.2026, PC mit JDK 21, SDK):** `./gradlew testDebugUnitTest lintDebug assembleDebug` ist grün (Etappe 1, Etappe 2 und der Zurück-Fix `8e0e478f`, per cherry-pick). Repariert wurden nur drei Testfehler: ungültiger Import `assertDoesNotExist` in `ReaderScreenTest`; `ScreenMotionTest.a_leaving_screen_hears_neither_back_nor_taps` suchte „Notifications“ auf der Einstellungs-Startseite (steht dort nicht mehr, jetzt „Appearance“); `MailWebTest.wideBlocksShrinkNotTheText` nahm Zoom 0,7 unter der Untergrenze 0,8 (jetzt 0,9). Am Code selbst war nichts zu ändern. Am Gerät und in einer echten WebView ist weiterhin nichts geprüft; Signierschlüssel für Test-APKs fehlt.
- **Schon ausgewertet, nicht noch einmal lesen:** der ganze Lesebereich (`reader/`), `MailFit`, `MailTextScreen`, `MailLayout`, `PartCache`, `ReaderBridge`, der 1B-Zweig und die alte Bewegungsvorschau. Die Fundstellen stehen in den Etappen.
- **Ausgeschlossen:** Die Mail ist unten nicht abgeschnitten, dort endet nur der scrollbare Bereich. Die kleine Schrift kommt nicht von der Textgröße in den Einstellungen; die beginnt bei 100 %.
- **Offene Vermutung:** Welcher Teil die gemeldete Mail zu breit macht, ist nicht bekannt.
- **Etappe 1, was gebaut ist** (Pfade ab `android/`):
  - `core/rules/.../MailFit.kt`: `min-width` über 320 px in `style` von `td`, `th`, `col`, `colgroup` wird 0 (`fluid(…, minimumOnly = true)`, `width` bleibt). `frames()` setzt jede äußerste Tabelle in `<div class="prudii-wide">` (`MailFit.WIDE`), nicht bei `align` left/right und nicht bei `float:left|right` im Style (Zusatz zum Plan, gleicher Grund).
  - `reader/MailWeb.kt`: `page(html, ground, fit: Fit, zoom)` mit `Fit.SENT/TABLES/WHOLE`; `tableZoom` (Untergrenze 0,8), `wholeZoom` (Untergrenze 0,4), `nextFit` (Reihenfolge der Stufen, rein, getestet). `PageView` misst nach `onPageCommitVisible` + `postVisualStateCallback` + 150 ms (`SETTLE_MS`), lädt dann Stufe 1, misst noch einmal und geht nur bei Rest zu Stufe 2. Stufe 2 nimmt immer die in Stufe 0 gemessene Breite (`needed`). `onWide(Boolean)` kommt einmal je Mail nach der Messung in Stufe 0, `onReady` am Ende der letzten Stufe. Ersatz für `onPageCommitVisible`, falls es ausbleibt: nach 4 s wird trotzdem gemessen (`COMMIT_LIMIT_MS`). Zwei Finger setzen `touched`; danach lädt nichts mehr um, außer der Chip wird gedrückt.
  - `reader/ReaderScreen.kt`: `WidthToggle` (Chip, Tag `wholeWidth`) über der Mail, nur wenn `wide`; Labelwechsel aus 80 ms, ein 160 ms. Texte `reader_whole_width` und `reader_normal_width` in allen sieben Sprachen. `whole` ist `rememberSaveable(mail.id)`.
  - `BASE_CSS`: 16 px/1,55.
  - Tests: `MailFitTest` (`cellMinWidthGoes`, `outerTableGetsAFrame`, `floatingTableStays`, `smallWidthsAndLimitsStay` angepasst), `MailWebTest` (`wideBlocksShrinkNotTheText`, `blocksNeverBelow80Percent`, `wholeUsesTheBodyZoom`, `stagesFollowTheMeasure`, `readsInSixteenPixels`), `ReaderScreenTest` (`wholeWidthChipOnlyForWideMails`, `noChipForAMailThatFits`), Gerätetest `MailLookDeviceTest.wideMailIsScaled` angepasst und `wideTextIsScaledAsAWhole` neu (nur geschrieben).
- **Für Etappe 2:** `LocalReducedMotion` gibt es noch nicht; der Chip blendet nur (80/160 ms), hat also keine Wege und Größen. Bei Reduced Motion die 160 ms auf höchstens 120 ms kürzen. `onReady` ist schon da, wird aber noch nicht benutzt. `MailWeb` bleibt beim Textzoom ohne neues Messen (Änderung der Textgröße bei offener Mail misst nicht neu).
- **Bekannte Grenzen von Etappe 1:** (a) Geht Stufe 2 von selbst an (Rest ist kein Tabellenteil), zeigt der Chip „Ganze Breite zeigen“, obwohl schon ganz gezeigt wird; ein Tipp ändert dann nichts sichtbar. (b) Gerade bei breiten Mails wird die Mail zweimal geladen, wie vorher auch; erst Etappe 2 versteckt das mit `onReady`. (c) Alles ungebaut: Kotlin-Typen, `AssistChip`/`AnimatedContent`-Importe (aus `foundation`), `WebView.VisualStateCallback` und die Roboelectric-Tests sind nie übersetzt oder gelaufen. In einer Android-WebView ist nichts geprüft, auch nicht, ob `zoom` auf `table` dort wie in Chrome wirkt.
- **Etappe 2 geschrieben, ungebaut und ungelaufen:** `origin/sLuCHaa/android-runde2-stil` ist eingemergt, alle fünf Konflikte wie im Abschnitt gelöst (Pfade ab `android/`).
  - `core/ui/.../MailMotion.kt`: `afterMailMotion(ready)` wartet auf Bewegungsende und `onReady`, höchstens 800 ms ab dem ersten Zeichnen, auch ohne `LocalMailMotion`. Vorher Alpha 0,01 und 6 dp tiefer, dann 160 ms `Out`; bei Reduced Motion 120 ms Blende ohne Weg. `ReaderScreen.kt` setzt es vor `clip` und `background`, damit auch der Grund mitblendet. Reiner Text wartet nicht.
  - `ThemeMotion.kt`: `Look` trägt jetzt `Accent` statt `Palette`, ein neuer Akzent blendet also auch über. `LocalDarkTheme` springt sofort auf das Ziel.
  - `MailRowItem.kt`: Die Mindesthöhe der `density` gilt für die abgerundete Fläche, dazu je 1 dp Abstand oben und unten. `SkeletonRow` hat dieselbe Mindesthöhe. Neues Tag `row-picture`.
  - `MainActivity.kt`: Reihenfolge beim Schließen: `onSent()`, `closeCompose(draftId)`, `takeDelay`, Hinweis nur bei Wartezeit über 0.
  - `WidthToggle`: bei Reduced Motion 120 ms und ohne Größenwechsel.
  - Tests: neu `MailMotionTest.page_waits_until_it_is_ready`, `page_shows_after_the_time_limit` (prüfen den Weg von 6 dp, nicht das Alpha), `ThemeMotionTest.a_new_accent_crosses_over_too`. Angepasst: `MailRowItemTest` (Punkt relativ zum Bild), `MailMotionTest.the_keyboard_does_not_reach_the_covered_list` (feste Tab-Zahl raus), `ScreenMotionTest.a_leaving_screen_hears_neither_back_nor_taps` („Settings“ steht jetzt auch in der Schublade).
- **`05084c4a` durchgesehen, nur am Code gelesen, kein Fehler gefunden** (`feature/inbox/.../MailMotion.kt`, `MailLayout.kt`, `core/ui/.../MailMotion.kt`, `BackPeek.kt`):
  - Geste abgebrochen: `closeMail` wird übersprungen, `peek.release()` läuft im `finally`. Test vorhanden.
  - Drehen: `updateTransition` startet im Zielzustand, die Mail steht sofort. Test vorhanden.
  - Zeile weg: ohne Gegenstück nur Blende und 97 %; geht sie unterwegs, bleibt ihr letzter Platz das Ziel. Test vorhanden für das Öffnen, nicht für „Mail im Leser gelöscht“.
  - Verdeckte Liste: keine Semantik, keine Berührung, kein Fokus. TalkBack am Gerät ungeprüft.
  - RTL: Zuschnitt symmetrisch, Geste folgt dem Finger. Test vorhanden. Tablet: kein `LocalMailMotion`, eigener Übergang je Aufteilung.
- **Offen aus Etappe 2:** (a) Alles ungebaut: beim ersten Bau zuerst die fünf Konfliktdateien und die drei neuen Tests ansehen. (b) Lädt die offene Mail neu (Bilder laden, „Ganze Breite“), blendet nichts; die Seite kann kurz flackern. (c) Ob eine WebView mit Alpha 0,01 zeichnet und `onReady` meldet, ist nur am Gerät zu sehen. (d) Vermutung aus `main`, nicht aus dem Merge: Konten, dann Einstellungen, dann Signatur und zweimal zurück nutzt wieder den Schlüssel `accounts${accountsSession}` und zeigt vielleicht die Signaturseite statt der Kontenliste.
- **Etappe 3 gebaut (25.12.2026):** `./gradlew testDebugUnitTest lintDebug assembleDebug` ist grün, die Gerätetests des Readers übersetzen. Pfade ab `android/`.
  - `reader/MailHead.kt` (neu): Kopf in einer Zeile, Tag `head`; Adressen und volles Datum in `details`. `mailDate` zeigt heute die Uhrzeit, sonst den Tag (eine Uhrzeit allein führt bei alten Mails in die Irre), und folgt der 12/24-Stunden-Einstellung. Die Adresse steht bei `WARNING` und `CAUTION` auch zugeklappt da.
  - `reader/ReplyBar.kt` (neu): `ReplyBar`, `ReplyBarPlace` (wann sie weg ist, rein, getestet), `rememberTouchExploration`, `Modifier.pressed` (Drücken auf 97 %, in Etappe 4 wieder benutzen), `ReaderWidth`/`ReaderEdge`. Bei Reduced Motion blendet die Leiste 120 ms und liegt erst danach außer Reichweite. Bekommt ein Knopf den Fokus der Tastatur, kommt sie zurück.
  - Wie in der Vorschau bleibt die Leiste stehen, wo Platz ist: ab 600 dp Breite und 480 dp Höhe. Ab 600 dp Breite ist „Antworten“ 220 dp breit.
  - `reader/ReaderScreen.kt`: Betreff in der Leiste (Tag `barTitle`, nur für das Auge, nicht für TalkBack), Linie darunter, Stern farbig. Scrollfläche hat das Tag `mailScroll`; Inhalte bekommen `inner` (mit Rand) oder `outer` (nur die WebView). Unten steht ein Abstand in Höhe der Leiste. Etappe 4 setzt Anhänge mit `inner` ein.
  - `reader/MailWeb.kt`: Rand 20 px im CSS (`EDGE`), auch der Rahmen `.prudii-wide` reicht bis an den Bildschirmrand. `needed` enthält jetzt beide Ränder; der Zoom der Tabellen rechnet ohne sie.
  - `ReaderMail.toMe`, `firstRecipient`, `moreRecipients`; gezählt in `ReaderBridge.kt` (`audience`, jede Adresse einmal, eigene Adressen aller Konten sind eine Person).
  - Nebenbei repariert: Die Knöpfe im `ScamBanner` brechen bei Schriftgröße 2,0 um; vorher war „In Spam verschieben“ einen Buchstaben breit.
  - Als Bild angesehen (Robolectric, nur Textmail, Wegwerf-Test): 400 hell, 400 dunkel aufgeklappt, 400 gescrollt, 400 mit Schrift 2,0 und Warnung, 700 dunkel, 1280 gescrollt.
- **Offen aus Etappe 3, nur am Gerät zu sehen:** WebView bis zum Rand (farbige Mails, breite Tabellen, Messung mit den neuen Rändern), Flug von Bild und Name aus der Liste in den neuen Kopf, Gefühl der Leiste beim Wischen über der WebView, TalkBack.
- **Etappe 4 gebaut (25.12.2026):** `./gradlew testDebugUnitTest lintDebug assembleDebug` ist grün. Pfade ab `android/`.
  - `reader/PartFiles.kt` (neu): Art und Kürzel (das Kürzel zeigt immer die echte Endung), Größen in einer Einheit (ICU), Bilder lesen (Kachelgröße, EXIF), erste PDF-Seite. Höchstens zwei Bilder werden zugleich gelesen (`PictureReader`).
  - `reader/Attachments.kt`: Chip (Tag `attachmentsChip`), Kacheln (`picture0` …, langes Drücken öffnet das Menü), Dateizeilen, „Alle speichern“ mit „x von y gespeichert“, `Gallery` (kleine Bilder und Plätze der Kacheln, gemeinsam mit dem Betrachter).
  - `reader/PictureViewer.kt` (neu): Das Bild wird in einem Rechteck zwischen Kachel und Bildschirm gezeichnet, deshalb gehen Zoom, Ziehen und Rückflug ineinander über. Schließen und Zurück laufen über `close()`; `ReaderScreen` setzt `viewer` erst danach auf null. Pfeiltasten und Entf wirken unter dem Betrachter nicht mehr auf die Mail.
  - `ReaderViewModel`: `loadPictures()` (Start aus `Shown`), `need()` (Betrachter), `saveAll()`, `files`; `PartState.Loading.quiet` für Bilder, die von selbst laden. `isPicture` nimmt bei nichtssagendem MIME jetzt auch die Endung.
  - `ReaderBridge`: `cachedPart()`, `unmetered()`; das Laden läuft im IO-Verteiler. `PartCache.cached()`.
  - „Betrugswarnung“ heißt hier `WARNING`, wie bei externen Bildern; bei `CAUTION` laden kleine Bilder. Wechselt das Netz bei offener Mail auf WLAN, startet nichts nach.
  - Als Bild angesehen (Robolectric, Wegwerf-Test): 400 hell, 400 Betrachter, 700 dunkel zu dritt. Nicht angesehen: 1280, Schrift 2,0, PDF-Vorschau.
- **Offen aus Etappe 4, nur am Gerät zu sehen:** Flug aus der Kachel und zurück, zwei Finger und Doppeltipp, Ziehen gegen Blättern, PDF-Vorschau mit echter Datei, Ordnerwahl und Schreiben bei „Alle speichern“, Laden im WLAN und im Mobilnetz, Farbe der Systemsymbole, TalkBack. Auf dem Tablet füllt der Betrachter nur die Lesespalte.
- **Etappe 5, Bausteine (25.12.2026).** `inbox/` steht für `feature/inbox/src/main/kotlin/com/prudii/mail/inbox/`.
  - `core/ui/.../Hop.kt`: `Modifier.hopsWhenSet(on, of)`, Sprung ab halber Größe nur beim Setzen. `PrudiiMotion.bounce(threshold)`.
  - `inbox/ListMotion.kt`: `rememberListEntry` (Bewegung 1), `Gap`/`rememberGap`/`closesUp` (Lücke), `listChange` und `barChange` (7, 9), `lastOf` (was geht, behält seinen Zustand).
  - `inbox/MovingMark.kt`: `rememberMovingMark(chosen)`, `markGround` am Behälter, `markPlace` am Eintrag.
  - `inbox/DrawerMotion.kt`: `rememberEntriesMotion`, `comesInWith`, `makesWayFor` (28 dp, spiegelt RTL selbst), `comeIn()`/`goAway()`, `DRAWER_STAYS`, `DrawerWidth`.
  - `InboxViewModel`: `entered`, `gap`, `makeRoom(back)`, `gapSettled`. `move()` und `undo()` rufen `makeRoom` schon auf; `open()` und `setFilter()` setzen `entered`.
- **Etappe 5, Punkte 1 bis 8 eingebaut (25.12.2026):** `./gradlew testDebugUnitTest lintDebug assembleDebug` ist grün. **Es fehlen die neuen Tests (Punkt 9)**; keine der neuen Bewegungen ist bisher durch einen eigenen Test belegt, nur die alten Tests laufen weiter. Nichts als Bild angesehen, nichts am Gerät.
  - `InboxScreen.kt`: `TitleOrSelection` und `ListOfEach` (je ein `AnimatedContent`), Tags `LEAVING_BAR`, `LEAVING_LIST`. Die gehende Liste behält ihren Zustand (`lastOf`), meldet kein `onAtTop` und nimmt nicht am Öffnen der Mail teil (`MailMotion.unless`), weil dieselbe Mail in beiden Listen stehen kann. `open()` und `setFilter()` löschen `gap`.
  - `SwipeRow.kt`: `side` merkt die gezogene Seite, damit beim Überschwingen der andere Grund nicht erscheint; `onLeave` ruft `makeRoom(false)`; Symbol mit Tag `SWIPE_ICON`.
  - `MailRowItem.kt`: Haken als Schicht (Tag `ROW_CHECK`), der Kontopunkt fehlt bei gewählten Zeilen wie bisher. Die Grundfarbe blendet über einen Anteil, nicht über die Farbe, damit sie nicht gegen den Themenwechsel läuft.
  - Stern hüpft in Zeile, `MailTextScreen.kt` und `ReaderScreen.kt`.
  - `FolderDrawer.kt`, `FolderRail.kt`, `InboxTopBar.kt`: wandernde Markierung; in der Schublade zählt `entry(…)` alle Einträge fortlaufend. Kontokacheln oben haben keine wandernde Markierung.
  - `MailLayout.kt`: `comeIn`/`goAway`, `makesWayFor`, neuer Parameter `barBelow` (Höhe der `SendBar` in Pixeln); der Knopf rückt um Balkenhöhe plus 12 dp hoch, auch bei zwei Spalten.
  - `MailNotice.kt`: `MovingBar` (Tag `LEAVING_NOTICE`) um `NoticeBar` und `SendBar`. Ein neuer Hinweis kommt neu von unten, der alte geht. `SendBar` hat jetzt 16 statt 12 dp Rand, damit beide gleich liegen. `endSendNotice` wirkt nur, wenn der Hinweis noch da war.
  - Angepasst: `SwipeActionsTest.nothingCannotBeSwiped` beginnt das zweite Wischen 60 dp weiter innen, weil die Liste bei offener Schublade 28 dp nach rechts rückt und ihr Rand außerhalb des Fensters liegt.
- **Etappe 5, was fehlt:**
  1. Tests: `SwipeTest.haptic_fires_once_per_crossing`, `InboxScreenTest.entry_animation_runs_once`, `InboxScreenTest.new_mail_does_not_fade_whole_list`, `FolderDrawerTest.entries_are_clickable_while_moving`; dazu Lücke schließt sich, Haken und Stern hüpfen nur beim Setzen, Markierung wandert, Knopf rückt über den Balken, gehender Balken nimmt keinen Tipp, Reduced Motion. Uhr mit `compose.mainClock.autoAdvance = false`. `LayoutTest.show()` zeigt `MailLayout` ohne `onCompose`; für den Knopf siehe `ComposeButtonTest:48`.
  2. Im Test gezielt prüfen (Vermutungen, nicht belegt): die Markierung blitzt beim Wechsel nicht weg (`MovingMark.seen` wird null, wenn vor dem neuen Platz gezeichnet wird); `animateItem` ist beim Archivieren über die Auswahlleiste ein Bild vor dem Entfernen da.
  3. Ansehen als Bild (Robolectric, Wegwerf-Test): 400 hell und dunkel, 700, 1280, Schrift 2,0, dazu RTL. Danach der ganze Prüfbefehl.
- **Offen aus Etappe 5, nur am Gerät zu sehen:** Flüssigkeit beim Ordnerwechsel, Gefühl von Wischen und Haptik, Schließen der Lücke, Schublade unter dem Finger, TalkBack während der Bewegungen.
- **Ausgeschlossen in Etappe 5:** `MotionScheme` ist in Material 1.4.0 intern, die Federn der Schublade lassen sich nicht über das Theme setzen. `animateTo` mit eigener Feder ist öffentlich, aber veraltet. Tipp auf den dunklen Grund und Loslassen nach dem Ziehen behalten Materials Feder.
- **Vermutung:** Verschwindende Zeilen zeichnet `LazyColumn` hinter den anderen; darum gibt `closesUp` den Zeilen einen deckenden Grund. Am laufenden Bild nicht geprüft.
- **Schon ausgewertet für Etappe 5:** Vorschau (Funktionen `paint`, `drop`, `gone`, `undo`, `snack`, `hide`, `select`, `star`), alle Dateien in `inbox/` außer `SearchScreen` und `FolderMenu`, `SwipeTest`, `TestInbox`, `LayoutTest`, `FolderDrawerTest`.
- **Etappe 5, Punkt 9, Tests geschrieben (25.12.2026, lokale Commits, nichts gepusht):** alle Tests unten laufen einzeln und in der Klasse grün; der ganze Prüfbefehl (`testDebugUnitTest lintDebug assembleDebug`) ist danach **noch nicht** gelaufen. Pfade ab `android/feature/inbox/src/test/kotlin/com/prudii/mail/inbox/`.
  - `SwipeTest`: `haptic_fires_once_per_crossing`, `the_icon_hops_once_the_row_is_far_enough`, `a_reduced_row_follows_the_finger_without_a_way_back`.
  - `FolderDrawerTest`: `entries_are_clickable_while_moving`, `a_chosen_entry_is_clickable_in_a_drawer_without_motion`.
  - `InboxScreenTest` (4 Klassen): `entry_animation_runs_once`, `new_mail_does_not_fade_whole_list` (Hilfen `showFrozen`, `waitFor`).
  - `ListMotionTest` (neu): Lücke schließt sich (normal und Reduced), neue Mail macht keine Lücke, Haken hüpft und geht ohne Hüpfen, Stern hüpft nur beim Setzen (`hopsWhenSet`, auch Reduced), Knopf rückt über Balken (`barBelow`, Reduced, echter Hinweis), gehender Balken nimmt keinen Tipp.
  - `MovingMarkTest` (neu): Markierung wandert, wird in keinem Bild ausgelassen (`seen` nie null), setzt unterwegs fort, Reduced springt. Gezeichnet wird mit `decorView.draw(Canvas)` je Bild. **Vermutung 2a ist damit nicht bestätigt**: kein Wegblitzen.
  - Lehre für Tests mit angehaltener Uhr: Datenbank antwortet in Echtzeit, darum `waitUntil` (Bilder + `Thread.sleep(5)`) auf den Hinweistext warten, bevor der Test endet, sonst wirft `@After` „Database is closed“ in den nächsten Test.
  - **Offen:** (a) Test „Archivieren über die Auswahlleiste schließt die Lücke“ (Vermutung 2b) scheiterte beim Warten auf den Hinweis „1 Nachricht archiviert“ (`closingUp(told, take)` in `ListMotionTest` kann das schon; Ursache nicht gefunden, Test wieder entfernt; `label("Archivieren")` nach `hold("Zwei")` klickt die Leiste). (b) Nicht getestet: Reduced Motion beim Ordnerwechsel (`listChange`) und Schublade/`makesWayFor`, RTL der wandernden Markierung. (c) Punkt 3: Bilder ansehen und ganzer Prüfbefehl.
- **Review-Funde und Restpunkte behoben (25.12.2026, lokale Commits, nichts gepusht).** Pfade ab `android/`; Bericht des Reviews: `review-android-feinschliff.md` (Chat-Scratch).
  - **Behoben:**
    - Autoload hielt die Konto-Sperre: `core/data/.../AccountLocks.kt` kennt jetzt `BackgroundWork` (Coroutine-Kontext). Solche Arbeit stellt sich nie in die Schlange, sondern nimmt die Sperre nur, wenn sie frei ist und niemand wartet. `ReaderViewModel.start` setzt es für stille Ladevorgänge, `ask` hebt es auf (Tipp des Nutzers). `PICTURES_AT_ONCE` ist 1. Tests: `AccountLocksTest` (3 neu), `ReaderViewModelTest.a_picture_that_loads_by_itself_gives_way_until_somebody_asks_for_it`.
    - Bildgrenze: `PartFiles.sampleSize` lässt die längere Seite höchstens 2048 px haben (vorher bis 4095, bis 67 MB). Der gedrehte Zwischenstand wird mit `recycle()` freigegeben. Test `pictures_are_read_with_the_longer_side_at_most_2048`.
    - PDF-Vorschau: kein eigener Prozess (siehe unten), aber `readPage` legt `<datei>.rendering` an und löscht es danach; steht es noch da, hat das Zeichnen die App schon einmal beendet, und es gibt keine Vorschau mehr. Ein Absturz kommt so höchstens einmal je Datei. Test `a_pdf_that_took_the_app_down_is_not_drawn_again`.
    - Nebenbei: Viewer lädt erst, wenn er 250 ms auf einem Bild ruht (Fund 4); „Nochmal“ bei unlesbarer Datei löscht sie und lädt neu (`ReaderViewModel.again`, Fund 5); `progress.remove(k, onBytes)` (Fund 6); POP3-Teile laden im Mobilnetz von selbst, `ReaderHost.loadsFree` (Fund 7); `trim` lässt die anderen Dateien der offenen Mail stehen (Fund 9); Tipp auf ein schon geladenes Bild startet keinen Ladevorgang mehr (`useOrStart`, Fund 10); `activityOf` entpackt `ContextWrapper` (Fund 11).
  - **Nicht behoben:** 8 (Schalter „Ganze Breite“ in Mails, die auch mit geschrumpften Tabellen zu breit sind): so entworfen, `MailWebTest.stagesFollowTheMeasure` verlangt es, das Beheben braucht einen Dreizustand (offen, ganz, ausdrücklich normal) und Blick am Gerät, bekannte Grenze (a) von Etappe 1. A (Schubladeneinträge bei Ziehen mit dem Finger erst ab der Hälfte): nach dem Code richtig, aber nur ein Schönheitsfehler und am Gerät zu prüfen. B (`Opening.running`): nicht bestätigt, der neue Test `closing_in_the_middle_of_opening_goes_back_instead_of_jumping` läuft auch mit dem alten Code grün. C, D (Leistung): nicht gemessen. E, F, G: nicht nachgeprüft, nichts zum Prüfen ohne Gerät.
  - **Saubere Lösung für die PDF-Vorschau:** ein `Service` mit `android:isolatedProcess="true"` (ohne Rechte und Dateizugriff), an den die App den `ParcelFileDescriptor` der PDF und die Breite schickt (`Messenger` oder AIDL); der Dienst zeichnet mit `PdfRenderer` und schickt das `Bitmap` (klein, über `Bundle`) zurück. Stürzt er ab, bekommt die App nur eine `DeadObjectException`: keine Vorschau, kein Absturz. Gebaut werden müssten Dienst und Manifest-Eintrag, das Binden mit Zeitgrenze und Neuverbinden, ein Test des Ablaufs (Robolectric bindet keine isolierten Prozesse; nur am Gerät). Darum noch nicht gebaut.
  - **Etappe 5, Restpunkte:** `ListMotionTest.archiving_from_the_bar_closes_the_gap_as_well` (der Hinweis heißt bei einer Mail „Nachricht archiviert“, nicht „1 Nachricht archiviert“; die Leiste wird wieder zur Titelzeile und verschiebt die Liste, darum wird gegen die erste Zeile gemessen), `a_new_filter_comes_in_a_little_smaller_and_the_old_list_goes`, `a_reduced_filter_change_only_fades`, `the_list_steps_aside_for_the_drawer`, `a_reduced_drawer_does_not_move_the_list`, `the_entries_of_the_drawer_come_one_after_the_other_unless_reduced`, `MovingMarkTest` (RTL: drei neue). Vermutung 2b (Zeile ist beim Archivieren über die Leiste ein Bild lang da) ist damit nicht bestätigt.
  - **Prüfbefehl (25.12.2026): NICHT grün.** `./gradlew testDebugUnitTest lintDebug assembleDebug` bricht bei `:feature:inbox:testDebugUnitTest` ab: im Lauf des ganzen Moduls (`./gradlew :feature:inbox:testDebugUnitTest`) scheitern 113 von 584 Tests (222 übersprungen), alle in `PhoneInboxScreenTest`, `SmallTabletInboxScreenTest`, `TabletInboxScreenTest` (je 26), `SwipeTest` (17), `SelectionTest` (12), `SwipeActionsTest` (4), `SearchScreenTest` (2). Häufigste Meldungen: Liste hat `rowCount=0` („Ältere Mails laden“ nicht gefunden), „Failed to inject touch input / Expected exactly 1 node“, „Can't scroll to index 60, out of bounds [0, 0)“, „Mail 0, never came“. Die Zeilen kommen also nicht. Jede Klasse **allein** läuft grün (`--tests '*InboxScreenTest'`, `*ListMotionTest`, `*MailMotionTest`, `*MovingMarkTest`). Das ist also Verschmutzung zwischen Tests im selben Lauf. **Noch nicht geklärt, ob schon vor diesen Commits so** (der ganze Moduslauf war seit Etappe 5 nie gelaufen). Alle anderen Module (core:data, feature:reader, app) liefen grün, lint und assemble sind nicht erreicht worden.
    - **Nächster Schritt:** (1) `git worktree add` oder Checkout von `b8d1c285` und dort `:feature:inbox:testDebugUnitTest` laufen lassen: gleiches Bild? Dann ist es älter (Verdacht: Tests der Etappe 5 mit `Thread.sleep`/echter Datenbank bei angehaltener Uhr wie `ListMotionTest`, `SwipeTest`, `FolderDrawerTest`; dort kann ein Test die Datenbank oder `mainClock` für den nächsten hinterlassen; die „Database is closed“-Lehre steht oben). (2) Sonst die neuen Tests dieses Abschnitts (`ListMotionTest`: `archiving_from_the_bar…`, `a_new_filter…`, `a_reduced_filter_change…`, `the_list_steps_aside…`, `a_reduced_drawer…`, `the_entries_of_the_drawer…`; `MailMotionTest.closing_in_the_middle…`; `MovingMarkTest` RTL) einzeln ausnehmen und den Modulllauf wiederholen. (3) Danach den ganzen Prüfbefehl; ein Fehlerbericht der Tests liegt unter `android/feature/inbox/build/test-results/testDebugUnitTest/`.
  - **Nicht gemacht:** Bilder ansehen (Punkt 3 von Etappe 5), alles am Gerät.
- **Fehlersuche Modullauf rot (25.12.2026, Fix-Worker 1, nur Untersuchung, noch kein Code geändert).** Pfade ab `android/feature/inbox/src/test/kotlin/com/prudii/mail/inbox/`. **Ursache gefunden bis auf den letzten Schritt: Testverschmutzung durch `MovingMarkTest`, kein Fehler im App-Code.**
  - **Warum rot und grün abwechseln:** Gradle zieht beim nächsten Lauf die zuvor roten Klassen vor. Nach einem roten Lauf läuft `PhoneInboxScreenTest` zuerst und alles ist grün; der Lauf danach ist wieder rot (rot, grün, rot, rot im Wechsel mit anderen Läufen dazwischen). Die Reihenfolge sonst ist alphabetisch. Wer messen will, lässt vorher einen grünen Mini-Lauf laufen: `./gradlew :feature:inbox:testDebugUnitTest --rerun --tests '*PluralsTest'`.
  - **Der Fehler ist nicht neu im Sinn von Etappe 5 allein, aber ein Etappe-5-Test löst ihn aus:** `MovingMarkTest` (Commit `b8d1c285`).
  - **Kürzeste Wiederholung (jedes Mal rot, 26 Fehler in `PhoneInboxScreenTest`):** erst den Mini-Lauf oben, dann `./gradlew :feature:inbox:testDebugUnitTest --rerun --tests '*MovingMarkTest.without_a_chosen_entry_nothing_is_drawn' --tests '*MailTextScreenTest' --tests '*PhoneInboxScreenTest'`. Genauso rot mit `*MailRowItemTest` oder `*MessageActionsTest` statt `*MailTextScreenTest` (je 1 Klasse, die von `LayoutTest` erbt, die vor `MovingMarkTest` läuft). Grün: `MovingMarkTest` + `PhoneInboxScreenTest` ohne eine solche Klasse davor; jede der drei `LayoutTest`-Klassen + Phone ohne `MovingMarkTest`; alle drei + Phone ohne `MovingMarkTest`.
  - **Welche Methoden von `MovingMarkTest` verschmutzen (einzeln mit `*MailTextScreenTest` + Phone geprüft):** `without_a_chosen_entry_nothing_is_drawn` (choose(7), nur 5 Bilder) und `a_reduced_mark_lies_on_the_next_entry_at_once` (nur 2 Bilder): ROT. `the_mark_moves_to_the_next_entry_and_does_not_go_out` und `the_mark_lies_where_the_entry_is_in_both_directions` (je 40 Bilder, Animation fertig): GRÜN. Nicht einzeln geprüft: `a_second_choice_on_the_way…`, die zwei RTL-Tests (enden mit 8+40, 40, 2 Bildern). **Schluss: ein Test, der mit `mainClock.autoAdvance = false` endet, solange die Bewegung (`LaunchedEffect(way){ animateTo(1f, tween(290)) }` in `MovingMark.kt` `rememberMovingMark`) noch läuft, hinterlässt etwas Globales.**
  - **Wie es sich zeigt:** Danach lädt jede Compose-Paging-Liste in der Sandbox nie: `collectAsLazyPagingItems().itemCount` bleibt 0, `InboxScreen` zeigt Titel, Chips, Banner, aber keine Zeile (`CollectionInfo rowCount=0`). Betroffen ist jede UI-Klasse danach: `Phone/SmallTablet/TabletInboxScreenTest` (je 26), `SwipeTest` (17), `SelectionTest` (12), `SwipeActionsTest` (4), `SearchScreenTest` (2) = 113.
  - **Ausgeschlossen (alle mit der kürzesten Wiederholung geprüft):** Heap (Testprozess 512 MB, belegt 208 MB, nur 2 Full-GC); App-Code und Datenbank (`PagingSource.load`, `Pager.flow.first()`, `withContext(Dispatchers.IO/Default/Main)` laufen im verschmutzten Prozess; Hintergrundthreads blockieren nicht, Thread-Dump ohne Auffälligkeit); `LaunchedEffect` an sich (`LaunchedEffect` mit `Default`, `Main`, `IO` läuft im verschmutzten Prozess); Einstellung `ANIMATOR_DURATION_SCALE` (Rücksetzen in `@After`: weiter rot); das Zeichnen in `draw()` (`view.draw(Canvas)` entfernt: weiter rot); `autoAdvance = true` in `@After` (weiter rot); Gradle-Cache oder zwei Läufe gleichzeitig; Reihenfolge nach Alphabet allein (die Reihenfolge ist nur wegen „rote zuerst“ gemischt).
  - **Nur im verschmutzten Prozess beobachtet:** Compose-Test mit `collectAsLazyPagingItems()` direkt auf `Pager(…).flow` (ohne ViewModel): `itemCount=0`, auch nach 10 mal `idle()` und `waitForIdle()`. Im sauberen Prozess ist `itemCount` größer 0. `Choreographer` unauffällig (`mFrameScheduled=false`). `Dispatchers.Main` ist `TestMainDispatcher`, Delegate ein `Handler`, `Dispatchers.Main.immediate` läuft.
  - **Offene Vermutung (nicht geprüft):** Der Rest einer ungelaufenen Bewegung und `autoAdvance=false` beim Abbau der Regel lässt einen globalen Zustand von Compose-Test oder Paging stehen, z. B. `PagingDataPresenter` mit altem `Dispatchers.Main`-/Test-Planer oder eine nie fertig gewordene Frame-Uhr. Das letzte Stück (was genau global bleibt) ist nicht gefunden.
  - **Nächster Schritt (billig, zuerst):** (1) In `MovingMarkTest` einen `@After` anlegen, der die Uhr fertig laufen lässt: `compose.mainClock.autoAdvance = true; compose.waitForIdle()` (E3 hat nur `autoAdvance = true` ohne `waitForIdle()` versucht). Hilft das nicht: jede Methode so enden lassen, dass die Bewegung fertig ist (Bilderzahl mindestens 25, 290 ms ≙ 18 Bilder bei 16 ms) oder in `frames()` bis `mark.way.part.value == 1f` laufen. Danach die Wiederholung oben, dann den Modulllauf zweimal hintereinander (wegen der Reihenfolge-Wirkung), dann `./gradlew testDebugUnitTest lintDebug assembleDebug`. (2) Mögliche Gegenprobe: `MovingMarkTest` ganz auf `runComposeUiTest` ohne Regel umstellen. (3) Prüfen, ob die anderen Tests mit `autoAdvance = false` am Ende (`SwipeTest`, `ListMotionTest`, `FolderDrawerTest`, `MailMotionTest`, `ComposeButtonTest`, `InboxScreenTest.showFrozen`) mitten in einer Bewegung enden; sie verschmutzen bisher nicht, weil sie vorher `settle()` rufen.
  - **Archivieren über die Auswahlleiste:** schon geklärt (Zeile 197): `ListMotionTest.archiving_from_the_bar_closes_the_gap_as_well` ist grün, Vermutung 2b nicht bestätigt. Hier nichts zu tun.
  - **Werkzeuge:** `JAVA_HOME=%LOCALAPPDATA%\Programs\Java\jdk-21.0.13.1+2`, `ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk` je Shell setzen. Ein Modullauf dauert 1 bis 2 Minuten; nie `sleep` ab 60 s (Hook), lange Läufe im Hintergrund mit Ausgabe in eine Datei. Die Hilfs-Skripte in `%TEMP%` (`subsets*.ps1`, `diag*.ps1`) sind flüchtig.
- **Modullauf rot behoben, Prüfbefehl grün (25.12.2026, Fix-Worker 2, lokale Commits, nichts gepusht).** `MovingMarkTest` hat jetzt einen `@After` (`finishTheMove`): Uhr angehalten, 30 Bilder weiterlaufen lassen (die Bewegung dauert 290 ms), dann `autoAdvance = true` und `waitForIdle()`. Die kürzeste Wiederholung aus dem Abschnitt davor (Mini-Lauf, dann `MovingMarkTest` + `MailTextScreenTest` + `PhoneInboxScreenTest`) war vorher rot und ist jetzt grün. **`./gradlew testDebugUnitTest lintDebug assembleDebug` ist ganz grün** (BUILD SUCCESSFUL, 1 min 42 s; `feature:inbox`: 584 Tests, 222 übersprungen wie vorher, 0 Fehler). Kein Test gelöscht oder abgeschaltet, am App-Code nichts geändert. Nicht getan: den Modullauf ein zweites Mal hintereinander wiederholt (der volle Prüfbefehl lief direkt nach dem Mini-Lauf, nicht nach einem roten Lauf). Bilder ansehen (Etappe 5, Punkt 3) und alles am Gerät bleiben offen.
