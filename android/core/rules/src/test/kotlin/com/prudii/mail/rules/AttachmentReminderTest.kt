package com.prudii.mail.rules

import org.junit.Assert.assertEquals
import org.junit.Test

class AttachmentReminderTest {
    private val mentions = listOf(
        "Im Anhang findest du die Rechnung.",
        "Anbei die Unterlagen.",
        "Ich habe dir die Datei angehängt.",
        "Beigefügt das Angebot.",
        "Die Preisliste sende ich in der Anlage.",
        "Please find attached the report.",
        "See the attachment for details.",
        "I have enclosed the invoice.",
        "Te envío el archivo adjunto.",
        "Segue em anexo o contrato.",
        "Vous trouverez ci-joint le devis.",
        "Le contrat est en pièce jointe.",
        "Документ во вложении.",
        "Прилагаю договор.",
        "请查收附件。",
        "附上报价单。",
    )
    private val quiet = listOf(
        "Bis morgen, danke!",
        "Die Anlage läuft wieder.",
        "Der Anhänger ist kaputt.",
        "Скачайте наше приложение.",
        "Thanks for the update.",
        "",
    )

    @Test
    fun reminderCases() {
        for (text in mentions) assertEquals(text, true, mentionsAttachment(text))
        for (text in quiet) assertEquals(text, false, mentionsAttachment(text))
    }

    @Test
    fun sevenLanguages() {
        // One more phrase per language that the PC list knows, in upper case and inside a longer text.
        val more = listOf(
            "Hallo Mara,\nANBEI der Plan.", "Here is the ATTACHED file.", "Adjunto el contrato.", "Voici la pièce jointe.",
            "Anexo o ficheiro.", "Смотри вложение.", "附檔如下。", "随附清单。", "隨附清單。",
        )
        for (text in more) assertEquals(text, true, mentionsAttachment(text))
    }
}
