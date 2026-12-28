package com.prudii.mail.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PictureTypeTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun pad(b: ByteArray, to: Int = 32) = b + ByteArray(maxOf(0, to - b.size))
    private fun ftyp(brand: String) = pad(bytes(0, 0, 0, 24) + "ftyp$brand".toByteArray())
    private operator fun ByteArray.plus(o: ByteArray) = this.toMutableList().apply { addAll(o.toList()) }.toByteArray()

    @Test fun png() = assertEquals("png", PictureType.sniff(pad(bytes(0x89, 0x50, 0x4e, 0x47, 0x0d))))
    @Test fun jpeg() = assertEquals("jpeg", PictureType.sniff(bytes(0xff, 0xd8, 0xff, 0xe0)))
    @Test fun gif() = assertEquals("gif", PictureType.sniff("GIF89a".toByteArray()))
    @Test fun webp() = assertEquals("webp", PictureType.sniff("RIFF\u0001\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)))
    @Test fun bmp() = assertEquals("bmp", PictureType.sniff(pad("BM".toByteArray() + bytes(1, 2, 3, 4, 0, 0, 0, 0))))
    @Test fun ico() = assertEquals("ico", PictureType.sniff(pad(bytes(0, 0, 1, 0, 1))))
    @Test fun avif() = assertEquals("avif", PictureType.sniff(ftyp("avif")))
    @Test fun heic() = assertEquals("heic", PictureType.sniff(ftyp("heic")))
    @Test fun tiff() = assertEquals("tiff", PictureType.sniff(bytes(0x49, 0x49, 0x2a, 0)))
    @Test fun svg() = assertEquals("svg", PictureType.sniff("\uFEFF <?xml version=\"1.0\"?><svg xmlns=\"x\"/>".toByteArray()))
    @Test fun html() = assertNull(PictureType.sniff("<html><body><svg/></body></html>".toByteArray()))
    @Test fun text() = assertNull(PictureType.sniff("hello".toByteArray()))
    @Test fun empty() = assertNull(PictureType.sniff(ByteArray(0)))
    @Test fun mimes() {
        assertEquals("image/svg+xml", PictureType.mimeOf("svg"))
        assertNull(PictureType.mimeOf("heic"))
        assertNull(PictureType.mimeOf("tiff"))
    }
}
