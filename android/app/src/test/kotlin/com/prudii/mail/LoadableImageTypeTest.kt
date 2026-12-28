package com.prudii.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadableImageTypeTest {
    @Test
    fun aVectorBadgeLoads() {
        assertTrue(loadableImageType("image/svg+xml"))
        assertTrue(loadableImageType("image/png"))
    }

    @Test
    fun otherThingsDoNot() {
        assertFalse(loadableImageType("text/html"))
        assertFalse(loadableImageType("application/pdf"))
        assertFalse(loadableImageType("text/plain"))
    }

    @Test
    fun aServerThatDoesNotKnowItsPicturesIsHeard() {
        // The bytes decide later; only what is surely no picture is turned away before.
        assertTrue(loadableImageType("application/octet-stream"))
        assertTrue(loadableImageType("binary/octet-stream"))
        assertTrue(loadableImageType(""))
    }

    @Test
    fun aRedirectToHttpGoesToHttps() {
        assertEquals("https://b.example.test/x.png", redirectTarget("https://a.example.test/p", "http://b.example.test/x.png"))
        assertEquals("https://a.example.test/x.png", redirectTarget("https://a.example.test/p/q", "/x.png"))
        assertEquals("https://a.example.test/p/x.png", redirectTarget("https://a.example.test/p/q", "x.png"))
        assertEquals("https://b.example.test/x.png", redirectTarget("https://a.example.test/p", "//b.example.test/x.png"))
    }

    @Test
    fun otherSchemesAreNotFollowed() {
        assertNull(redirectTarget("https://a.example.test/p", "ftp://b.example.test/x.png"))
        assertNull(redirectTarget("https://a.example.test/p", "file:///etc/hosts"))
        assertNull(redirectTarget("https://a.example.test/p", "data:image/png;base64,AA=="))
        assertNull(redirectTarget("https://a.example.test/p", ""))
    }

    @Test
    fun theTypeOfThePictureComesFromItsBytes() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0)
        assertEquals("image/png", pictureMime(png))
        assertEquals("image/svg+xml", pictureMime("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray()))
        assertEquals("image/heic", pictureMime(byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'h'.code.toByte(), 'e'.code.toByte(), 'i'.code.toByte(), 'c'.code.toByte())))
        assertEquals("image/tiff", pictureMime(byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 0, 0x2a)))
        assertNull(pictureMime("<html><body>Login</body></html>".toByteArray()))
        assertNull(pictureMime(ByteArray(0)))
    }
}
