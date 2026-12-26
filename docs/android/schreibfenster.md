# Android: Schreibfenster und Signatur

> **Zum Bauen:** Lies „Regeln“, „Befund“, „Entscheidungen“, „Achtung“, „Stand“ und deine Etappe. Arbeite mit `superpowers:subagent-driven-development`. Schritte mit `- [ ]` abhaken, Test zuerst, ein Commit je Aufgabe.

**Ziel:** Empfänger, Betreff und Nachricht sind auf einen Blick getrennt. Die Signatur steht wie auf dem PC mit Trennstrich direkt unter dem Text. Die Karte „Abruf und Akku“ sagt, was je Konto gilt.

**Architektur:** Eine Bau-Etappe. Jede Signatur, auch eine reine Textsignatur, läuft über den vorhandenen Signaturblock des Entwurfs (`signature.html` im Entwurfsordner). Der Strich gehört zur Anzeige und zum Versand, nie zur gespeicherten Signatur.

**Stack:** Kotlin, Compose, Robolectric. Keine neue Bibliothek, keine Migration.

**Vorlage:** Mockup „Schreibfenster“, außerhalb des Repos, den Pfad nennt der Auftrag. Die nötigen Werte und Texte stehen auch hier.

## Regeln

- Das Repo ist öffentlich: keine echten Namen, Adressen, Mail-Inhalte oder lokalen Pfade. Beispiele nur mit `example.org` oder `example.test`. Signaturen nie loggen.
- Neue Texte in en (Standard), de, es, fr, pt, ru, zh. `StringsTest` prüft das je Modul.
- Prüfbefehl je Aufgabe in `android/`: `./gradlew :<modul>:testDebugUnitTest --tests '*<Klasse>'`, am Ende `./gradlew testDebugUnitTest lintDebug assembleDebug`. `JAVA_HOME` (JDK 21) und `ANDROID_HOME` je Shell setzen.
- Ein Branch, ein PR. Gepusht wird erst am Ende.
- Pfade ab `android/`. Kurz: `compose/` = `feature/compose/src/main/kotlin/com/prudii/mail/compose/`, `app/` = `app/src/main/kotlin/com/prudii/mail/`, `rules/` = `core/rules/src/main/kotlin/com/prudii/mail/rules/`, `settings/` = `feature/settings/src/main/kotlin/com/prudii/mail/settings/`. Zeilennummern gelten für `d3dcae8b`.

## Befund

**Compose zeigt Signaturen an, im gemeldeten Fall war keine geladen.** Belegt ist das über Code und Bildschirmfoto. Der Speicher des Handys wurde nicht gelesen.

- HTML-Signatur: `ComposeViewModel.loadSignature` (`compose/ComposeViewModel.kt:119`) lädt sie vor dem ersten Bild, `ComposeScreen.kt:233` zeichnet `SignatureBlock` (`:408`). Textsignatur: `app/ComposeBridge.kt:203` und `app/ReplyFactory.kt:80` schreiben sie beim Anlegen in den Text.
- Beim Senden wird nichts nachgeholt: `app/OutboxBridge.kt:63` nimmt nur die Kopie im Entwurf.
- Auf dem Foto ist das Textfeld leer, also keine Textsignatur. Der HTML-Block wäre eine mindestens 64 dp hohe weiße Fläche. Sein Anfang läge knapp über der Tastatur (etwa 13 dp sichtbar), dort ist das Bild durchgehend dunkel.
- Wahrscheinlichste Ursache: Das Konto hat auf dem Handy keine Signatur. Signaturen gleichen sich nicht ab. Ein von Hand angemeldetes Konto beginnt ohne (`SenderSettings`, `app/AppSettings.kt:34`). Der volle Import überspringt vorhandene Konten samt Signatur (`app/ImportBridge.kt`, Filter `!it.alreadyHere`). Erst „Nur Signaturen übernehmen“ (`applySignatures`, seit `23abbf27`) trägt sie dort ein, mit Abgleich über die Adresse.
- Ebenfalls möglich: der Schalter „bei neuen Mails“ ist aus, oder die Signatur wurde in diesem Entwurf weggelassen (Datei leer).
- **Nachsehen auf dem Handy:** Einstellungen → Schreiben und Signaturen. Steht beim Konto „Keine Signatur“, ist die Ursache bestätigt.

**Auch mit Signatur wäre sie schlecht zu sehen.** Das Textfeld ist mindestens 240 dp hoch (`ComposeScreen.kt:231`), der Block liegt damit bei offener Tastatur fast ganz verdeckt. Er ist auch im dunklen Design weiß (`:411`, `:417`) und hat keinen Strich.

**Vergleich mit dem PC**

| | PC | Android heute |
|---|---|---|
| Neue Mail | leere Zeile, dann Signatur (`src/components/compose/ComposeModal.tsx:800`) | 240 dp Textfeld, dann Block |
| Antwort | Text, Signatur, Zitat | gleich, auch beim Senden (`OutboxBridge.kt:78`) |
| Textsignatur | wird Block (`composeBody.ts`, `accountSignatureHtml`) | steht als Text im Feld |
| Strich im Fenster | 48 × 2 px Akzentfarbe, 20 darüber, 14 darunter (`src/index.css:771`) | fehlt |
| Strich in der Mail | Tabelle (`src/lib/outgoingHtml.ts:166`, `addSignatureDivider`) | fehlt |
| Dunkel | umgefärbt | weiße Fläche |

**Nebenbefund:** `backupSignatures` (`app/account/AccountMapper.kt:95`) merkt sich die Adresse, bevor klar ist, ob das Konto eine Signatur hat. Steht dieselbe Adresse zweimal im Backup und das erste Konto hat keine, geht die Signatur des zweiten verloren.

**Felder:** `Field` (`ComposeScreen.kt:270`) macht Grund und Linie durchsichtig; nur unter „Von“ steht eine Linie. Betreff und Nachricht sehen darum gleich aus.

**Abruf:** Das Intervall je Konto (`SyncMode`) gilt weiter. Die Karte ist aber nicht nur für „was“ da: Sie bestimmt auch den Zusatzabruf bei „Sofort“, das Abrufen beim Zurückkehren und den Takt im Energiesparmodus (`core/sync/.../SyncPlanner.kt:58`, `effectivePace`; `FetchScopes.kt`). „Hier legst du fest, was dabei geholt wird“ allein wäre falsch.

## Entscheidungen

**Felder**

- „Von“, „An“, „Cc“, „Bcc“, „Betreff“ liegen zusammen auf `surfaceContainerLow`, die Nachricht auf `background`.
- Je Zeile mindestens 52 dp. Name links in `bodyMedium`, Medium, `onSurfaceVariant`, mindestens 68 dp breit und immer sichtbar. Bei großer Schrift wächst er, der Inhalt bricht um.
- Unter jeder Zeile 1 dp `outlineVariant`, 16 dp eingerückt; unter dem Betreff über die ganze Breite. Das Feld mit dem Fokus: Name und Linie in `primary`, Linie 2 dp.
- Die Nachricht hat keinen schwebenden Namen, nur den Platzhalter `compose_body`, solange sie leer ist. Für TalkBack bleibt der Name als `contentDescription`.

**Signatur**

- Nachricht mindestens 72 dp hoch. Direkt darunter der Strich 48 × 2 dp in `primary`, 20 dp darüber, 14 dp darunter, dann die Signatur, rechts das X. Tippen auf die freie Fläche unter allem setzt den Cursor ans Ende der Nachricht.
- Reihenfolge bleibt: Text, Signatur, Dateien, Verlauf.
- Dunkel: durchsichtiger Grund, Farben über `MailDark` wie in der Leseansicht. Bilder bleiben, wie sie sind.
- Eine Textsignatur wird für den Entwurf zu HTML (maskiert, Zeilenumbruch als `<br>`) und nutzt denselben Block. Folge: Solche Mails gehen mit HTML- und Textteil hinaus, und die Signatur ist in der Mail nicht mehr als Text änderbar. Beides ist auf dem PC auch so.
- Versand: im HTML der Strich als Tabelle wie `addSignatureDivider`, Farbe `#B4522E` (heller Akzent, unabhängig vom Design des Handys); im Textteil eine Zeile `-- ` (mit Leerzeichen) vor der Signatur.
- Ohne Signatur zeigt das Fenster nichts, wie auf dem PC.

**Erklärsatz**, erster Teil in der Karte „Abruf und Akku“, Schlüssel `battery_intro`:

> Wie oft abgerufen wird, stellst du je Konto ein. Hier legst du für alle Konten fest, was im Hintergrund geholt wird und wann Prudii zusätzlich oder seltener abruft.

## Achtung

1. **Alte Entwürfe mit Textsignatur im Text** haben noch keine `signature.html`. Sie dürfen keine zweite Signatur bekommen. Test in 1.
2. **Absender wechseln in so einem alten Entwurf:** Die alte Textsignatur geht aus dem Text, der neue Block kommt. Nicht beides. Test in 1.
3. **Leerer Entwurf:** Nur mit Signaturblock gilt er weiter als leer und wird beim Schließen verworfen. Test in 1.
4. **Weggelassen bleibt weggelassen**, auch nach Absenderwechsel und Neustart. Vorhandene Tests bleiben grün.
5. **Strich doppelt:** Enthält die Signatur schon `data-prudii-divider` (vom PC), kommt weder in der Anzeige noch beim Senden ein zweiter dazu. Tests in 2 und 3.

## Stand

| Etappe | Inhalt | Stand |
|---|---|---|
| Plan | Befund, Mockup | fertig, freigegeben |
| 1 | Schreibfenster, Signatur, Erklärsatz | gebaut, lokal committet (Aufgaben 1 bis 4), nicht gepusht; Handprüfung offen |

**Nächster Schritt:** Handprüfung auf dem Gerät (Liste unter „5. Abschluss“), danach Push und PR.

**Freigaben:** Mockup und Vorschläge sind freigegeben: Textsignatur als fester Block, Strich auch in der gesendeten Mail, Erklärsatz auf der Akku-Seite.

**Befund korrigiert:** Beim Gmail-Konto ist eine Signatur eingestellt, sie wurde im Schreibfenster nur nicht gesehen. Im Code ist kein Weg gefunden, auf dem eine gespeicherte Signatur nicht geladen würde: `ComposeBridge.accountSignatureHtml` liest sie ohne Rücksicht auf die Kontoart, der Test `aGmailAccountWithASignatureGetsItInNewMailAndReply` belegt das für ein Gmail-Konto mit den Standard-Schaltern. Wahrscheinlichste Ursache (nicht auf dem Gerät gesehen): Der Block lag unter dem 240 dp hohen Textfeld und damit hinter der Tastatur. Das ist behoben (Textfeld ab 72 dp, Block direkt darunter). Möglich bleibt, dass der Schalter „bei neuen Mails“ des Kontos aus ist; er wird nur beim vollen Import mitgenommen, nicht bei „Nur Signaturen übernehmen“. Eine Textsignatur kommt jetzt auch als Block, sie steht nicht mehr im Textfeld.

**Gebaut:** `plainSignatureHtml` und `addSignatureDivider` in `rules/SignatureHtml.kt`; `ComposeBridge.accountSignatureHtml` (HTML vor Text); neue Entwürfe und Antworten mit leerem Text; alter Entwurf mit Textsignatur im Text bekommt keinen zweiten Block, ein Absenderwechsel nimmt die alte Textsignatur heraus; Versand mit Strich-Tabelle (`#B4522E`) im HTML und `-- ` im Textteil; `HeaderLine` mit Marke `compose_head`, `signature_divider`, `tap_below`; dunkle Signaturseite über `MailFit` (`signaturePage`); Schlüssel `battery_intro` in sieben Sprachen.

**Nicht gemacht:** die Bilder bei 400, 700 und 1280 dp mit dem Mockup (Aufgabe 5, erster Punkt): Robolectric zeichnet keine WebView, die Tests prüfen Abstände und Marken. Der Nebenbefund `backupSignatures` ist nicht angefasst.

**Fragen:** 1 beantwortet (Signatur ist eingestellt, siehe „Befund korrigiert“), 2 und 3 mit „ja“ freigegeben.

---

## Etappe 1: Schreibfenster, Signatur, Erklärsatz

### 1. Eine Signatur, ein Weg

**Dateien:** `rules/SignatureHtml.kt`, `app/ComposeBridge.kt`, `app/ReplyFactory.kt`, `app/AppSync.kt`, `compose/ComposeViewModel.kt`, `app/account/AccountMapper.kt`; Tests `SignatureHtmlTest`, `ComposeBridgeTest`, `ReplyFactoryTest`, `ComposeViewModelTest`, `AccountMapperTest`.

**Liefert:** `fun plainSignatureHtml(text: String): String` in `SignatureHtml.kt`. `ComposeBridge.accountSignatureHtml` gibt HTML, sonst die umgewandelte Textsignatur, sonst `null`; der Schalter gilt für beides. `newDraft` und `ReplyFactory` legen den Text ohne Signatur an.

`loadSignature`: Ist `own == null` und endet der Text mit der Textsignatur des Kontos, bleibt der Entwurf, wie er ist. `setAccount` entfernt eine alte Textsignatur mit `swapSignature(body, alt, "")`.

- [x] Tests: `plainSignatureIsEscapedAndKeepsItsLines` (`A <b>\nC` ergibt `A &lt;b&gt;<br>C`), `newDraftHasAnEmptyTextAndTheSignatureAsBlock`, `replyHasAnEmptyTextAndTheSignatureAsBlock`, `switchOffGivesNoBlock`, `oldDraftWithTextSignatureGetsNoSecondOne`, `changingTheSenderOfAnOldDraftLeavesOneSignature`, `onlyTheBlockIsAnEmptyDraft`, `secondAccountWithTheSameAddressBringsItsSignature`.
- [x] Vorhandene Tests, die die Textsignatur im Text erwarten, auf den Block umstellen.
- [x] Rot sehen, bauen, grün, Commit `feat(android): plain signatures use the signature block too`.

### 2. Strich beim Senden

**Dateien:** `app/OutboxBridge.kt` (`:66`, `:78`), Test `OutboxBridgeTest`.

- [x] Tests: `signatureHasTheDividerOfTheDesktop` (`data-prudii-divider`, 48 × 2, `#B4522E`, vor der Signatur), `noSecondDivider`, `textPartHasTheDelimiter` (`\r\n\r\n-- \r\n` vor der Signatur), `noSignatureNoDivider`. `signature_stands_above_quote` bleibt grün.
- [x] Rot, bauen, grün, Commit `feat(android): send the signature with its divider`.

### 3. Felder und Block

**Dateien:** `compose/ComposeScreen.kt`, `compose/RecipientField.kt`, `rules/MailFit.kt` oder `rules/SignatureHtml.kt` (öffentlicher Weg zu `MailDark`), Test `ComposeScreenTest`.

**Liefert:** `HeaderLine(label, focused, last, content)` in `ComposeScreen.kt`, auch von `RecipientField` und `FromRow` genutzt. Testmarken `compose_head`, `signature_divider`; vorhandene Marken bleiben.

- [x] Tests: `labelsStayWhenFieldsAreFilled`, `messageHasOnlyAPlaceholder`, `signatureStandsRightBelowTheText` (Abstand Textfeld zu Strich höchstens 24 dp, Textfeld bei leerem Text höchstens 100 dp hoch), `signatureStandsAboveTheQuote`, `noDividerWithoutSignature`, `importedDividerIsNotDoubled`, `tapBelowPutsTheCursorIntoTheMessage`, `darkSignatureHasNoWhiteGround`. Vorhandene Größen- und Schrifttests bleiben grün.
- [x] Rot, bauen, grün, Commit `feat(android): tell the fields of the compose screen apart`.

### 4. Erklärsatz

**Dateien:** `settings/BatterySection.kt`, `strings.xml` in sieben Sprachen, Test `BatterySectionTest`.

- [x] Test `introStandsBeforeTheChoices`. `Hint` in einem eigenen `block` als erster Teil der `RowCard`.
- [x] Rot, bauen, grün, Commit `feat(android): say what is set per account and what for all`.

### 5. Abschluss

- [ ] Bilder mit einem Wegwerf-Test bei 400, 700 und 1280 dp, hell und dunkel, Schrift 1,0 und 2,0, rechts nach links. Mit dem Mockup vergleichen, nicht committen.
- [ ] Ganzer Prüfbefehl grün.
- [ ] Handprüfung auf einem Gerät: „Nur Signaturen übernehmen“, neue Mail mit offener Tastatur, Antwort mit Verlauf, Signatur mit Bild im dunklen Design, X, Absenderwechsel, Testmail an sich selbst auf PC und Handy ansehen.
- [ ] „Stand“ ergänzen, Push und PR nach der Vorgabe im Auftrag.
