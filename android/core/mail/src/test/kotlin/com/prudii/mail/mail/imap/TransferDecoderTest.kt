package com.prudii.mail.mail.imap

import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferDecoderTest {
    private fun decode(encoding: String?, data: ByteArray, step: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val decoder = TransferDecoder(out, encoding)
        var i = 0
        while (i < data.size) {
            val n = minOf(step, data.size - i)
            decoder.write(data, i, n)
            i += n
        }
        decoder.finish()
        return out.toByteArray()
    }

    @Test fun base64InAnyChunking() {
        val original = Random(7).nextBytes(100_003)
        val encoded = Base64.getMimeEncoder(76, "\r\n".toByteArray()).encode(original)
        for (step in listOf(1, 3, 5, 77, 4096, encoded.size)) assertArrayEquals("step $step", original, decode("BASE64", encoded, step))
    }

    @Test fun base64Padding() {
        for (len in 0..6) {
            val original = ByteArray(len) { (it + 65).toByte() }
            val encoded = Base64.getEncoder().encode(original)
            assertArrayEquals("len $len", original, decode("base64", encoded, 1))
        }
    }

    @Test fun quotedPrintableAcrossChunks() {
        val text = "caf=C3=A9 =\r\nsoft line\r\nx=3Dy =ZZ"
        val expected = "café soft line\r\nx=y =ZZ".toByteArray()
        for (step in listOf(1, 2, 3, 100)) assertArrayEquals("step $step", expected, decode("quoted-printable", text.toByteArray(), step))
    }

    @Test fun otherEncodingsPassThrough() {
        val data = Random(1).nextBytes(1000)
        assertArrayEquals(data, decode("7BIT", data, 10))
        assertArrayEquals(data, decode(null, data, 10))
        assertEquals(0, decode("base64", ByteArray(0), 1).size)
    }
}
