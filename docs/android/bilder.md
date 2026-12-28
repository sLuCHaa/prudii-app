# Bilder im Mail-Leser (Android): Plan und Stand

Ziel: Kein Bild einer Mail endet als kaputtes Symbol. Es wird angezeigt, oder es steht ein sauberer Platzhalter da, wenn möglich mit erneutem Versuch. Der Tracker- und Skript-Schutz bleibt, wie er ist.

Pfade ohne Angabe liegen unter `android/`. Kürzel: `VM` = `feature/reader/…/ReaderViewModel.kt`, `Web` = `feature/reader/…/MailWeb.kt`, `San` = `core/rules/…/HtmlSanitizer.kt`.

## Stand

- Analyse und Entwurf sind fertig. **Etappe 1 ist gebaut und lokal committet** (`core/rules`: `PictureType`, `PictureUrl`, `OwnPictures`, `PictureSource`, `HtmlSanitizer.scan(html, allowRemote, pictures)`, `CleanMail.missing`, `HtmlSanitizer.NOPIC_CLASS`; Tests `PictureTypeTest`, `PictureUrlTest`, `OwnPicturesTest`, `HtmlSanitizerPicturesTest`). `testDebugUnitTest lintDebug assembleDebug assembleSchnell` grün.
- Noch nicht in Etappe 1: Anruf von `scan` mit `pictures` (kommt in Etappe 3), Anbindung der Aufrufer, CSS für `.prudii-nopic`.
- **Etappe 2 ist gebaut und lokal committet.** Geändert (unter `android/core/`):
  - `data`: `AttachmentInfo.location` (JSON-Feld `l` in `Converters`, keine Migration).
  - `mail/imap/MailParts.kt`: `layoutOf(root, html, locations)` vergleicht cid und Content-Location über `OwnPictures.refersTo`; `type == "image"` ist immer ein Teil; `MailLayout.locationProbes` (Bildteile ohne `attachment`, deren Content-ID nicht im HTML steht, höchstens 20); `contentLocationOf`, `shownIn`.
  - `mail/imap/ImapMailbox.kt`: `locations()` holt die Köpfe in einem Befehl `UID FETCH n (BODY.PEEK[2.MIME] …)`; Fehler führen zu keinem Ergebnis, die Bilder bleiben Anhänge.
  - `mail/pop3/RawMail.kt`: Content-Location aus dem Teilkopf, gleiche Regeln.
  - `mail/graph/GraphClient.kt`: Teile mit `isInline` kommen immer in `inlineParts`; der Parameter `htmls` von `attachments` entfällt.
  - `mail/MailContentLoader.kt`: `refresh(mailId)` (Vorgabe `false` im Interface; `DefaultMailContentLoader` teilt sich den Code mit `complete`, schreibt nichts, wenn die Antwort kein HTML hat).
  - Tests: `ConvertersTest`, `RawMailTest`, `ImapMailboxTest` (Fake mit `mimes`, `refuseMime`), `GraphClientTest`, `MailContentLoaderTest`.
- Abweichungen: Outlook fragt die Anhänge nun auch ab, wenn der Text ein `<img` enthält (vorher nur bei `hasAttachments` oder `cid:`), weil `hasAttachments` Inline-Bilder nicht zählt. `GraphClient.attachments` nutzt `OwnPictures` nicht mehr, weil `isInline` allein genügt (kein Vergleich der cid nötig). Ein `attachment`-Teil mit cid-Verweis bleibt nur in `attachments`, nicht zusätzlich in `inlineParts`.
- **Etappe 3a ist gebaut und lokal committet** (Leser, ohne ViewModel-Speicher und Anzeige). Geändert (unter `android/`):
  - `feature/reader/.../MailPictures.kt` (neu): `PictureSource` des Lesers. `<n>` = n-tes Teil von `inlineParts + attachments`, `r<n>` = n-te Adresse von außen (`remoteUrls`), `?b` Hintergrund, `t=<attempt>` für den erneuten Versuch (Parameter `attempt`, Vorgabe 0).
  - `ReaderViewModel.build` ruft `HtmlSanitizer.scan(html, allowRemote, pictures)`; `withInline` entfällt; `Body.Html.remote` ist nun `List<String>` (Nummern), `Body.Html.inline` = `inlineParts + attachments`; `remoteUrl(n)` neben `inlineUrl(n)`; `fetchRemote` liefert `RemoteLoad`.
  - `ReaderModels.kt`: `RemoteLoad` (`Loaded`, `Blocked`, `Failed`); `ReaderHost.remoteImage` liefert es.
  - `MailWeb.kt`: CSP `img-src https://inline.prudii.invalid data:`; `WebPolicy(inline: (Int), remote: suspend (Int) -> RemoteLoad, heic)`; Typ aus `PictureType.sniff`; Fehler = Status 200 mit SVG-Platzhalter, Hintergrund und `Blocked` = leer 403; `data:image/` außerhalb des Hauptrahmens null, anderes `data:` 403; jede andere Adresse 403, ohne die Brücke zu fragen; HEIC über `heicToJpeg` (BitmapFactory, längste Seite höchstens 2048), TIFF und Unlesbares = Platzhalter; CSS `.prudii-nopic` in `END_CSS`.
  - `app/.../ReaderBridge.kt`: `remoteImage` liefert `RemoteLoad`; nur https, 5 Umleitungen, `redirectTarget` hebt http auf https, Tracker bei jedem Schritt = `Blocked`; Kopf `text/html`/PDF wird vor dem Lesen abgelehnt (`loadableImageType` lässt nun auch leeren Typ und `octet-stream` zu), der Typ kommt aus den Bytes (`pictureMime`); 10-MB-Grenze der Brücke unverändert.
  - Tests: `MailWebTest`, `MailPicturesTest` (neu), `ReaderViewModelTest`, `LoadableImageTypeTest`, `FakeHost`; androidTest `MailWebDeviceTest`, `MailLookDeviceTest` nur angepasst, nicht ausgeführt.
- Abweichungen 3a: Die 512-KB-Grenze und der Tracker-Schutz sind unverändert. Das Bild von außen wird nur über seine Nummer angefragt; die Prüfung `url in body.remote` entfällt, weil `r<n>` nur Adressen aus dieser Liste kennt.
- **Etappe 3b ist gebaut und lokal committet; damit ist Etappe 3 fertig.** Geändert (unter `android/`):
  - `feature/reader/.../ReaderViewModel.kt`: Speicher für geladene Bilder von außen (`remoteMemory`, höchstens `REMOTE_CACHE_LIMIT` = 16 MB, älteste fliegen zuerst raus, ein einzelnes Bild über der Grenze wird nicht gemerkt; Konstruktorparameter `remoteLimit` für Tests); `fetchRemote` fragt erst den Speicher; gemerkte Fehler (`failedRemote` je Adresse, `failedOwn` je Teil über `inlineStream`) als `failed: StateFlow<Int>`; `retry()` leert die Fehler, löscht die Dateien der fehlgeschlagenen eigenen Bilder aus `stored` und erhöht `attempt` (geht in `MailPictures(parts, tries)`); `refresh` einmal je Öffnen, wenn `scan.missing` nicht leer ist, danach neuer Aufbau (`refetched`); `ReaderUi.Shown.missing` (Vorgabe 0, bis der Abruf fertig ist 0).
  - `ReaderModels.kt`: `ReaderHost.refresh(mailId)` (Vorgabe `false`); `app/.../ReaderBridge.kt` ruft `contentLoader.refresh`.
  - `Warnings.kt` `TrackerLine` (neue Parameter `failed`, `onRetry`, `missing` mit Vorgaben), `ReaderScreen.kt` verdrahtet; Strings `reader_images_failed`, `reader_retry_images`, `reader_images_missing` in allen 7 Sprachen.
  - `app/.../ReplyFactory.kt`: Weiterleiten läuft über `HtmlSanitizer.scan` mit eigener `PictureSource` (`CidSource`): eigene Bilder werden auf die `cid:` ihrer Datei abgebildet; Teile ohne Content-ID, auf die der Text zeigt, bekommen `forward-<n>@prudii.invalid` (nur diese, übrige Anhänge bleiben Anhänge); `<img>` ohne `src` (kaputtes `blob:`) wird zu seinem alt-Text (Antwort und Weiterleitung, Lücke 21).
  - Tests: `ReaderViewModelTest` (Speicher, Grenze, Fehlerzählung, `retry`, `refresh` einmal, fehlend bleibt fehlend), `FakeHost`, `ReaderStringsTest`, `ReplyFactoryTest` (cid für Teile ohne Content-ID, vorhandene Content-ID bleibt, `blob:` ohne `src`).
- Abweichungen 3b: Die Texte folgen der vorhandenen Form ohne Mehrzahlformen (wie `reader_images_held`), also auch bei 1 Bild „1 Bilder“. „Unlesbare Datei im Cache löschen“ trifft nur Dateien, die in `stored` stehen und deren Bild fehlschlug; ein Bild, das als Datei da ist, aber der WebView nicht dekodiert, wird nicht erkannt. Antworten (nicht Weiterleiten) lassen eigene Bilder wie bisher weg. Die Zeile „nicht enthalten“ erscheint erst, wenn der Abruf fertig ist.
- **Schalter für Bilder von Tracker-ähnlichen Adressen ist gebaut:** je Mail, aus bei jedem Öffnen (wie am Desktop, dort kein dauerhafter Wert). Die Zeile unter dem Kopf (`TrackerLine`) zeigt „Einige Bilder sind ausgeblendet, weil ihre Adresse nach Tracking aussieht“ mit „Trotzdem anzeigen“, nur wenn Bilder der Mail erlaubt sind und die Mail keine Betrugswarnung hat. `HtmlSanitizer.scan(..., showTracked)` lässt dann nur sichtbare Bilder dieser Art durch; Zählpixel und versteckte Bilder bleiben immer draußen. `ReaderHost.remoteImage(url, showTracked)` überspringt dafür nur die Tracker-Prüfung der Brücke. Gemerkt im `SavedStateHandle` (`tracked`). Texte in 7 Sprachen, Tests in `HtmlSanitizerTest`, `ReaderViewModelTest`, `ReaderStringsTest`.
- Etappe 4 noch zu prüfen: echter WebView (Wiederaufbau ohne neuen Abruf, Platzhalter und „Erneut versuchen“ auf Gerät), echte Mail mit `blob:` und mit Content-Location, Weiterleiten einer Mail mit Bildern ohne Content-ID (kommt `cid:` beim Empfänger an?), Farben und Abstand der neuen Zeile, `MailWebDeviceTest`/`MailLookDeviceTest` auf Gerät.
- Prüfung 3b: `testDebugUnitTest lintDebug assembleDebug assembleSchnell` grün. Schnell-APK: `android/app/build/outputs/apk/schnell/app-schnell.apk` (im Worktree `C:\Users\Admin\orca\workspaces\prudii-app\seabass`).
- Nächster Schritt: Etappe 4.
- Alle unten genannten Dateien sind ausgewertet und müssen nicht noch einmal ganz gelesen werden.
- Graph-Projekt: `C-Users-Admin-orca-workspaces-prudii-app-seabass` (Wurzel des Worktrees, neu indexiert).

### Gefundene Lücken

Verweise auf eigene Bilder:

1. `blob:` (Apple), `Attachment/<base64 von cid:…>` (GMX, WEB.DE) und relative oder `file:`-Verweise werden nie aufgelöst.
2. `cid:` und Content-ID werden als roher Text verglichen: `MailParts.kt:44`, `RawMail.kt:114`, `GraphClient.kt:393`, `withInline` in `VM:459`. Es scheitert bei `%40`, bei `&amp;` und anderen Entitäten; `cid:a1` trifft auch `cid:a10`.
3. Ein Teil mit `Content-Disposition: attachment` wird nie im Text gezeigt, auch wenn `cid:` auf ihn zeigt (IMAP `MailParts.kt:44`, POP3 `RawMail.kt:161`). Bei Outlook ebenso, wenn `isInline` falsch ist.
4. Outlook verwirft Teile mit `isInline`, auf die kein `cid:` zeigt (siehe oben).
5. Ein Bildteil ohne Namen und ohne Content-ID verschwindet ganz (`MailParts.kt:37`, `RawMail.kt:156`).
6. Content-Location wird nirgends gelesen (auch nicht am Desktop). `BODYSTRUCTURE` von Angus hat kein Feld dafür.
7. Schon gespeicherte Mails behalten die alten Angaben (`complete` ist wahr).

Bilder von außen:

8. `San:142` (`squeeze`) entfernt Leerzeichen mitten in der Adresse, statt `%20` zu schreiben: falsche Adresse, 404.
9. `ReaderScreen.kt:389` vergleicht die Adresse des WebViews mit der aus der Mail als Text. Der WebView normalisiert (Umlaute, Host in Kleinbuchstaben, fehlender Schrägstrich): das Bild wird verweigert.
10. `ReaderBridge.remoteImage` verwirft falsche oder fehlende Content-Types (`application/octet-stream`).
11. Eine Umleitung auf `http://` wird verworfen statt auf https gehoben; höchstens 3 Umleitungen.
12. `srcset` ohne `src` und `<picture><source>` werden gelöscht, ohne einen Kandidaten zu übernehmen. `image-set()` in CSS wird zu `none`.
13. Zurückgehaltene Bilder mit `alt` verlieren nur `src` und zeigen darum auch das kaputte Symbol.

Anzeige:

14. Jeder Fehler (offline, Login, weg, zu groß, 404) endet mit 403 und damit als kaputtes Symbol, ohne erneuten Versuch.
15. `guessContentTypeFromStream` kennt weder SVG noch WebP; ein eingebettetes SVG bekommt den falschen Typ.
16. HEIC und TIFF (Apple) kann der WebView nicht zeigen.
17. `data:image/svg+xml` und `data:` ohne oder mit falschem Typ werden gelöscht (`San:63`). Der Desktop lässt `data:` auf `<img>` zu.
18. `WebPolicy.intercept` verweigert `data:`-Bilder, falls der WebView danach fragt.
19. Beim Neuladen der Seite (Tabellen verkleinern, `PageView.open`) werden alle Bilder von außen noch einmal geholt.
20. HTML über 512 KB wird abgeschnitten (`MAX_PART_BYTES`, `San.MAX_CHARS`), auch mitten in einem großen `data:`-Bild.
21. Antworten und Weiterleiten (`ReplyFactory.quote`) nehmen kaputte `blob:`-Bilder ohne `src` mit.

### Offene Abwägungen für den Besitzer (nicht selbst entscheiden)

- Server, die Bilder nur über http liefern: Ein Rückfall auf http wäre unverschlüsselt. Bleibt aus, es gibt einen Platzhalter.
- Entschieden (Besitzer): Sichtbare Bilder auf Hosts mit `img.`, `t.`, `e.` und so weiter bekommen einen Schalter wie am Desktop (`showTrackedImages`), siehe Stand.
- 512-KB-Grenze: Anheben stößt an die 2-MB-Grenze einer Zeile in SQLite unter Android. Bleibt; ein angeschnittenes Bild wird zum Platzhalter.
- Am Rand gesehen: Von mehreren `text/html`-Teilen (Apple Mail mit Bildern zwischen dem Text) wird nur der erste gezeigt. Eigenes Thema.

## Etappe 1: Regeln und Zuordnung (`core/rules`, reines Kotlin, Tests zuerst)

- `PictureType.sniff(bytes): String?`: png, jpeg, gif, webp, bmp, ico, avif, heic, tiff, svg (Text, der mit `<` beginnt, `<svg` enthält und kein `<html`). Sonst null.
- `OwnPictures(parts: List<OwnPart(name, mime, contentId, location)>)` mit `find(ref, alt): Int?`:
  - Normalisieren: Entitäten, Prozent-Kodierung, spitze Klammern, Kleinschreibung, NFC (Namen vom Mac).
  - `cid:` und GMX-Hülle: erst Content-ID, dann Dateiname aus der cid (vor `@`), dann `alt`.
  - `blob:`, `file:`, relativ: erst Content-Location, dann `alt`, dann letzter Pfadteil.
  - `http(s):` nur bei genau gleicher Content-Location.
  - Über den Namen nur Bilder (Typ `image/` oder Endung) und nur, wenn genau eines passt. Mehrere `image001.png`: null, also Platzhalter statt falschem Logo.
  - Dazu `refersTo(html, contentId, location)` für das Einsortieren beim Abruf.
- `San.scan(html, allowRemote, pictures: PictureSource? = null)`:
  - `PictureSource.own(ref, alt, background): String?` und `remote(url, background): String`.
  - `srcset` und `source` nur, wenn `src` fehlt; der Kandidat läuft durch dieselbe Tracker-Prüfung. `image-set()` wird zu seiner ersten Adresse.
  - Adresse: Tab und Zeilenumbruch weg, Leerzeichen innen zu `%20`.
  - `data:` auf `<img>`: SVG erlaubt; falscher Typ wird über `sniff` berichtigt; unbrauchbar heißt Platzhalter.
  - Nicht auflösbar: `<span class="prudii-nopic">Name</span>` und Eintrag in `CleanMail.missing`. Zurückgehalten: mit `alt` derselbe Platzhalter, ohne `alt` nichts. Winzige und versteckte Bilder ohne Platzhalter entfernen.
  - Endet das HTML in einem offenen `<img`, Platzhalter anhängen.
  - Mit `pictures` bekommt jedes `<img>` am Ende `alt=""` und den alten Text als `aria-label`. Chromium zeigt bei leerem `alt` nie das kaputte Symbol: Netz für alles Übersehene. `LinkCheck` nutzt `alt` nicht (geprüft).
  - Ohne `pictures` (Signatur, Antwort): `cid:` bleibt wie bisher, ein `<img>` ohne `src` wird zu seinem alt-Text.
- Adresse nach ASCII bringen (IDN-Host, Umlaute im Pfad) als reine Funktion.
- Bestehende Tests, die bleiben müssen: `HtmlSanitizerTest` (vor allem `noRequests`, `trackersAlways`, `noCode`).

## Etappe 2: Abruf (`core/data`, `core/mail`)

- `AttachmentInfo.location: String? = null` ans Ende; im JSON der `Converters` (`AppDatabase.kt:36`) als `l`. Keine Migration nötig.
- `MailParts.layoutOf`, `RawMail.shows`, `GraphClient.attachments` nutzen `OwnPictures`. `core/mail` sieht `core/rules` schon (über `core/data`, `api`).
- `type == "image"` ist immer ein Teil, auch ohne Namen und Content-ID.
- `attachment` mit `cid:`-Verweis bleibt in der Anhangliste; gezeigt wird es, weil der Leser alle Teile durchsucht.
- Outlook: Teile mit `isInline` ohne Verweis kommen in `inlineParts` statt weg. `attachmentNamesComeByBatch` bleibt damit grün.
- Content-Location: POP3 aus dem Kopf des Teils. IMAP: nur für Bildteile ohne `attachment`, deren Content-ID nicht im HTML steht, höchstens 20, in einem Befehl `UID FETCH n (BODY.PEEK[2.MIME] …)`; Fehler übergehen. Outlook liefert es nicht.
- `MailContentLoader.refresh(mailId)`: wie `complete`, aber auch bei `complete = 1`; ohne HTML in der Antwort nichts überschreiben. Im Interface mit Vorgabe `false`, damit die Test-Fakes übersetzen.

## Etappe 3: Leser (`feature/reader`, `ReaderBridge`)

- `Body.Html.inline` = `inlineParts + attachments` (Reihenfolge so, dass die Nummern der `inlineParts` bleiben).
- Alle Bilder laufen über `INLINE_HOST`: `<n>` eigenes Bild, `r<n>` von außen, dazu `?b` für Hintergründe und eine Zählnummer für den erneuten Versuch. Damit entfällt der Adressvergleich. CSP `img-src` auf `https://inline.prudii.invalid data:` verengen; jede andere Adresse wird verweigert.
- `WebPolicy` antwortet: Bild; bei Fehler Status 200 mit einem neutralen SVG-Platzhalter; bei Hintergrund oder Tracker leer. `data:image/…` außerhalb des Hauptrahmens durchlassen (null), anderes `data:` weiter 403.
- `remoteImage` liefert geladen, blockiert (Tracker nach Umleitung) oder fehlgeschlagen. Typ über `sniff`; `text/html` und PDF weiter vorher ablehnen (`LoadableImageTypeTest`). http-Umleitung auf https heben, 5 Umleitungen, Tracker-Prüfung bei jedem Schritt.
- HEIC mit `BitmapFactory` verkleinert zu JPEG. TIFF: Platzhalter.
- VM: Speicher für geladene Bilder von außen (höchstens 16 MB), gemerkte Fehler je Zählnummer, `retry()`: Fehler leeren, unlesbare Datei im Cache löschen, Zählnummer erhöhen.
- VM: Fehlt nach dem ersten Aufbau ein eigenes Bild, einmal je Öffnen `host.refresh(mailId)`. Heilt alte Zeilen.
- Zeile unter `TrackerLine`: „n Bilder konnten nicht geladen werden“ mit „Erneut versuchen“ und „n Bilder sind in dieser Mail nicht enthalten“. Texte in 7 Sprachen (`ReaderStringsTest`).
- CSS für `.prudii-nopic` in `END_CSS`, Farben über `currentColor`.
- `ReplyFactory.quote`: eigene Bilder auf ihre `cid:` abbilden; Teile ohne Content-ID bekommen beim Weiterleiten eine.
- Anpassen: `MailWebTest`, `MailWebDeviceTest`, `MailLookDeviceTest`, `FakeHost`, `ReaderViewModelTest.inlineAddress`.

## Etappe 4: Prüfen

- `testDebugUnitTest lintDebug assembleDebug assembleSchnell`, Tests je Fall der Liste oben.
- Lokal committen, nicht pushen, kein PR, kein Hinweis auf Werkzeuge in Commits. Keine `connected`-Aufgaben.
- Bericht: Lücken, Änderungen, Ungeprüftes (echter WebView, echte Mail), Pfad der schnell-APK.
