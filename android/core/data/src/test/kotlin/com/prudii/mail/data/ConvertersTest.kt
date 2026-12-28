package com.prudii.mail.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConvertersTest {
    private val converters = Converters()

    @Test fun oldAttachmentJson() {
        val list = converters.toAttachments("""[{"n":"a.pdf","b":3}]""")
        assertEquals(1, list.size)
        assertEquals("a.pdf", list[0].name)
        assertEquals(3L, list[0].bytes)
        assertNull(list[0].part)
        assertEquals(AttachmentInfo("a.pdf", 3), list[0])
    }

    @Test fun attachmentRoundTrip() {
        val list = listOf(
            AttachmentInfo("a.pdf", 3, "1.2", "application/pdf", "c@example.test", "base64"),
            AttachmentInfo("b.txt", 0),
            AttachmentInfo("c.png", 7, part = "4", mime = "image/png"),
            AttachmentInfo("d.png", 7, part = "5", mime = "image/png", location = "https://pics.example.test/d.png"),
        )
        assertEquals(list, converters.toAttachments(converters.fromAttachments(list)))
    }

    @Test fun locationHasItsOwnField() {
        val json = converters.fromAttachments(listOf(AttachmentInfo("d.png", 7, location = "pics/d.png")))
        assertEquals("pics/d.png", org.json.JSONArray(json).getJSONObject(0).getString("l"))
        assertNull(converters.toAttachments("""[{"n":"a.png","b":3,"c":"x"}]""").single().location)
        assertFalse(converters.fromAttachments(listOf(AttachmentInfo("a", 1))).contains("\"l\""))
    }

    @Test fun listAndMapRoundTrip() {
        assertEquals(listOf("a", "b\"c"), converters.toStrings(converters.fromStrings(listOf("a", "b\"c"))))
        assertEquals(mapOf("k" to "v\n"), converters.toMap(converters.fromMap(mapOf("k" to "v\n"))))
    }
}
