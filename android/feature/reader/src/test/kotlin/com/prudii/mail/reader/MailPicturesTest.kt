package com.prudii.mail.reader

import com.prudii.mail.data.db.AttachmentInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MailPicturesTest {
    private fun part(name: String, contentId: String? = null, location: String? = null) =
        AttachmentInfo(name, 10, "2", "image/png", contentId, "base64", location)

    @Test fun ownPictureByContentId() {
        val pictures = MailPictures(listOf(part("a.png", "<a@x>"), part("b.png", "<b@x>")))
        assertEquals(inlineUrl(1), pictures.own("cid:b@x", "", false))
        assertEquals(inlineUrl(1) + "?b", pictures.own("cid:b@x", "", true))
        assertNull(pictures.own("cid:nope@x", "", false))
    }

    @Test fun outsideAddressesCountUp() {
        val pictures = MailPictures(emptyList())
        assertEquals(remoteUrl(0), pictures.remote("https://a.example.test/1.png", false))
        assertEquals(remoteUrl(1) + "?b", pictures.remote("https://a.example.test/2.png", true))
        // The same address keeps its number.
        assertEquals(remoteUrl(0) + "?b", pictures.remote("https://a.example.test/1.png", true))
        assertEquals(listOf("https://a.example.test/1.png", "https://a.example.test/2.png"), pictures.remoteUrls)
    }

    @Test fun aNewTryIsANewAddress() {
        val pictures = MailPictures(listOf(part("a.png", "<a@x>")), attempt = 2)
        assertEquals(inlineUrl(0) + "?t=2", pictures.own("cid:a@x", "", false))
        assertEquals(remoteUrl(0) + "?b&t=2", pictures.remote("https://a.example.test/1.png", true))
    }
}
