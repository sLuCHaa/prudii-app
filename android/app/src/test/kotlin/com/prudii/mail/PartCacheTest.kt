package com.prudii.mail

import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.mail.MailContentLoader
import com.prudii.mail.mail.PartResult
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PartCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private var loads = 0
    private var now = 1_000L

    private val loader = object : MailContentLoader {
        override suspend fun part(mailId: Long, part: AttachmentInfo, target: File, onBytes: (Long) -> Unit): PartResult {
            loads++
            target.parentFile?.mkdirs()
            target.writeBytes(ByteArray(part.bytes.toInt()))
            return PartResult.Ready(target)
        }

        override suspend fun complete(mailId: Long) = true
    }

    private fun cache(limit: Long) = PartCache(File(tmp.root, "parts"), loader, limit) { now++ }
    private fun part(n: Int, bytes: Long) = AttachmentInfo("f$n.bin", bytes, part = "$n", mime = "application/octet-stream")

    @Test fun secondOpenUsesTheFile() = runBlocking {
        val cache = cache(1000)
        cache.get(1, part(1, 10))
        cache.get(1, part(1, 10))
        assertEquals(1, loads)
    }

    @Test fun cachedAsksWithoutLoading() = runBlocking {
        val cache = cache(1000)
        assertEquals(null, cache.cached(1, part(1, 10)))
        assertEquals(0, loads)
        val file = (cache.get(1, part(1, 10)) as PartResult.Ready).file
        assertEquals(file, cache.cached(1, part(1, 10)))
        assertEquals(1, loads)
    }

    @Test fun limitDropsTheLeastRecentlyUsedAndKeepsTheOpenedOne() = runBlocking {
        val cache = cache(250)
        val a = (cache.get(1, part(1, 100)) as PartResult.Ready).file
        val b = (cache.get(1, part(2, 100)) as PartResult.Ready).file
        cache.get(1, part(1, 100)) // a is newer than b now
        val c = (cache.get(2, part(3, 100)) as PartResult.Ready).file
        assertFalse(b.exists())
        assertTrue(a.exists())
        assertTrue(c.exists())
        assertTrue(cache.size() <= 250)
        // A single file above the limit is still kept while it is the one in use.
        val big = (cache.get(3, part(4, 400)) as PartResult.Ready).file
        assertTrue(big.exists())
    }

    @Test fun theOtherFilesOfTheOpenedMailStay() = runBlocking {
        val cache = cache(250)
        val old = (cache.get(1, part(1, 100)) as PartResult.Ready).file
        val other = (cache.get(2, part(2, 100)) as PartResult.Ready).file
        val first = (cache.get(2, part(3, 100)) as PartResult.Ready).file
        // The viewer of mail 2 may show any of its pictures next; mail 1 goes first.
        assertFalse(old.exists())
        assertTrue(other.exists())
        assertTrue(first.exists())
    }

    @Test fun droppedMailsLeaveNothing() = runBlocking {
        val cache = cache(1000)
        cache.get(1, part(1, 10))
        cache.get(2, part(1, 10))
        cache.drop(listOf(1))
        assertEquals(10L, cache.size())
        cache.clear()
        assertEquals(0L, cache.size())
    }

    @Test fun badNames() {
        assertEquals("x.pdf", shareName("../../x.pdf", "application/pdf"))
        assertEquals("x.pdf", shareName("C:\\dir\\x.pdf", "application/pdf"))
        assertEquals("attachment.pdf", shareName("  ..  ", "application/pdf"))
        assertEquals("ab.png", shareName("a\u0000b", "image/png"))
        assertEquals("a (2).pdf", shareName("a.pdf", "application/pdf", setOf("a.pdf")))
        assertEquals("a (3).pdf", shareName("a.pdf", "application/pdf", setOf("a.pdf", "a (2).pdf")))
        val long = shareName("n".repeat(300) + ".pdf", "application/pdf")
        assertTrue(long.length <= 100 && long.endsWith(".pdf"))
    }

    @Test fun theMarkOfARefetchedMailStaysAndIsNotTrimmed() = runBlocking {
        val cache = cache(150)
        assertFalse(cache.refetched(1))
        cache.markRefetched(1)
        assertTrue(cache.refetched(1))
        // Loading more than the limit takes parts away, not the mark; and the mark counts for no size.
        cache.get(1, part(1, 100))
        cache.get(2, part(2, 100))
        assertTrue(cache.refetched(1))
        assertTrue(cache.size() <= 150)
        // A mail that is gone takes its mark along.
        cache.drop(listOf(1L))
        assertFalse(cache.refetched(1))
    }

    @Test fun anOpenedAttachmentIsNotFetchedAgain() = runBlocking {
        val cache = cache(1000)
        val pdf = AttachmentInfo("a.pdf", 10, part = "2", mime = "application/pdf")
        cache.get(5, pdf)
        // Every later opening of the mail finds it on the device.
        repeat(3) { assertTrue(cache.cached(5, pdf) != null); cache.get(5, pdf) }
        assertEquals(1, loads)
    }
}
