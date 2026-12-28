package com.prudii.mail.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnPicturesTest {
    private fun part(name: String? = null, id: String? = null, loc: String? = null, mime: String? = "image/png") = OwnPart(name, mime, id, loc)

    @Test fun cidByContentId() = assertEquals(1, OwnPictures(listOf(part(id = "<x@y>"), part(id = "<a1>"))).find("cid:a1", null))
    @Test fun cidDoesNotMatchLongerId() = assertNull(OwnPictures(listOf(part(id = "a10"))).find("cid:a1", null))
    @Test fun cidPercentCoded() = assertEquals(0, OwnPictures(listOf(part(id = "img@host"))).find("cid:img%40host", null))
    @Test fun cidWithEntity() = assertEquals(0, OwnPictures(listOf(part(id = "a&b"))).find("cid:a&amp;b", null))
    @Test fun cidByName() = assertEquals(0, OwnPictures(listOf(part(name = "logo.png"))).find("cid:logo.png@01D", null))
    @Test fun cidByAlt() = assertEquals(0, OwnPictures(listOf(part(name = "Foto.jpg", mime = "image/jpeg"))).find("cid:zzz", "foto.jpg"))
    @Test fun gmxHull() {
        val ref = "Attachment/" + java.util.Base64.getEncoder().encodeToString("cid:abc123".toByteArray())
        assertEquals(1, OwnPictures(listOf(part(id = "x"), part(id = "abc123"))).find(ref, null))
    }
    @Test fun blobByAlt() = assertEquals(0, OwnPictures(listOf(part(name = "IMG_0001.jpeg", mime = "image/jpeg"))).find("blob:https://mail.example.test/uuid", "IMG_0001.JPEG"))
    @Test fun nameFromMacIsNormalised() {
        val decomposed = "U\u0308ber.png"
        assertEquals(0, OwnPictures(listOf(part(name = decomposed))).find("blob:x", "\u00DCber.png"))
    }
    @Test fun twoSameNamesGiveNothing() = assertNull(OwnPictures(listOf(part(name = "image001.png"), part(name = "image001.png"))).find("cid:q", "image001.png"))
    @Test fun nameNeedsImage() = assertNull(OwnPictures(listOf(part(name = "a.pdf", mime = "application/pdf"))).find("blob:x", "a.pdf"))
    @Test fun relativeByLocation() = assertEquals(0, OwnPictures(listOf(part(loc = "images/a.png"))).find("images/a.png", null))
    @Test fun relativeByLastSegment() = assertEquals(0, OwnPictures(listOf(part(name = "a.png"))).find("images/a.png?x=1", null))
    @Test fun httpOnlyByExactLocation() {
        val p = OwnPictures(listOf(part(name = "a.png", loc = "https://h.example.test/a.png")))
        assertEquals(0, p.find("https://h.example.test/a.png", "a.png"))
        assertNull(p.find("https://other.example.test/a.png", "a.png"))
    }
    @Test fun refersTo() {
        assertTrue(OwnPictures.refersTo("<img src=\"cid:A%40b\">", "<a@b>", null))
        assertFalse(OwnPictures.refersTo("<img src=\"cid:a10\">", "a1", null))
        assertTrue(OwnPictures.refersTo("<img src='https://h.example.test/a.png'>", null, "https://h.example.test/a.png"))
        assertFalse(OwnPictures.refersTo("<p>x</p>", "a", "b"))
    }
}
