package com.prudii.mail.data.backup

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BackupArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(name: String = "b.zip") = File(tmp.root, name)

    private fun kindOf(block: () -> Unit) = assertThrows(BackupException::class.java, block).kind

    @Test fun rejectsParentTraversal() {
        for (bad in listOf("../evil.json", "mail_sources/../../x.eml", "/etc/x.json", "C:\\x", "a\\b.json")) {
            val f = zipOf(file(), mapOf("manifest.json" to GOOD_MANIFEST.b(), bad to "[]".b()))
            assertEquals(bad, BackupException.Kind.UNSAFE, kindOf { BackupArchive.open(f) })
        }
    }

    @Test fun rejectsZipBomb() {
        val f = file()
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("manifest.json")); z.write(GOOD_MANIFEST.b()); z.closeEntry()
            z.putNextEntry(ZipEntry("mails.json"))
            val zeros = ByteArray(1 shl 20)
            repeat(1024) { z.write(zeros) } // 1 GiB of zeros, a few hundred KiB packed
            z.closeEntry()
        }
        assertTrue(f.length() < 5L * 1024 * 1024)
        val before = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        BackupArchive.open(f).use { a ->
            assertEquals(BackupException.Kind.TOO_BIG, kindOf { a.json("mails.json") })
            assertEquals(BackupException.Kind.TOO_BIG, kindOf { a.stream("mails.json").use { it.copyTo(java.io.OutputStream.nullOutputStream()) } })
        }
        val grown = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } - before
        assertTrue("memory grew by $grown", grown < 200L * 1024 * 1024)
    }

    @Test fun rejectsNewerBackup() {
        val f = zipOf(file(), mapOf("manifest.json" to """{"version":2,"schema_version":53}""".b()))
        assertEquals(BackupException.Kind.NEWER, kindOf { BackupArchive.open(f) })
        val g = zipOf(file("g.zip"), mapOf("manifest.json" to """{"version":1,"schema_version":53}""".b()))
        assertEquals(BackupException.Kind.NEWER, kindOf { BackupArchive.open(g) })
    }

    @Test fun rejectsNotABackup() {
        val noManifest = zipOf(file(), mapOf("accounts.json" to "[]".b()))
        assertEquals(BackupException.Kind.NOT_A_BACKUP, kindOf { BackupArchive.open(noManifest) })
        val text = file("t.zip").apply { writeText("this is not a zip") }
        assertEquals(BackupException.Kind.NOT_A_BACKUP, kindOf { BackupArchive.open(text) })
        val brokenManifest = zipOf(file("m.zip"), mapOf("manifest.json" to "nope".b()))
        assertEquals(BackupException.Kind.NOT_A_BACKUP, kindOf { BackupArchive.open(brokenManifest) })
    }

    @Test fun readsOldBackupWithoutOptionalFiles() {
        val f = zipOf(file(), mapOf("manifest.json" to GOOD_MANIFEST.b(), "accounts.json" to "[{\"id\":\"a\"}]".b()))
        BackupArchive.open(f).use { a ->
            assertNull(a.json("signatures.json"))
            assertEquals(1, a.json("accounts.json")!!.length())
            assertEquals(setOf("accounts"), a.manifest.includes)
            assertEquals(52, a.manifest.schemaVersion)
        }
    }

    @Test fun readsDesktopFixture() {
        BackupArchive.open(fixture("desktop-min.zip")).use { a ->
            assertEquals(4, a.json("accounts.json")!!.length())
            assertEquals(listOf("mail_sources/mail-1.eml", "mail_sources/mail-2.eml"), a.entries("mail_sources/"))
            assertTrue(a.stream("mail_sources/mail-1.eml").use { it.readBytes() }.isNotEmpty())
        }
    }

    @Test fun damagedJsonIsReported() {
        val f = zipOf(file(), mapOf("manifest.json" to GOOD_MANIFEST.b(), "accounts.json" to "{{".b()))
        BackupArchive.open(f).use { a ->
            assertEquals(BackupException.Kind.DAMAGED, kindOf { a.json("accounts.json") })
        }
    }

    @Test fun deeplyNestedJsonIsReported() {
        val deep = "[".repeat(2_000_000).b()
        // Unpacked with little gain, so that only the nesting is tested and not the size limit.
        val f = file()
        ZipOutputStream(f.outputStream()).use { z ->
            z.setLevel(0)
            z.putNextEntry(ZipEntry("manifest.json")); z.write(GOOD_MANIFEST.b()); z.closeEntry()
            z.putNextEntry(ZipEntry("accounts.json")); z.write(deep); z.closeEntry()
        }
        BackupArchive.open(f).use { a ->
            assertEquals(BackupException.Kind.DAMAGED, kindOf { a.json("accounts.json") })
        }
    }

    @Test fun damagedEntryIsReported() {
        val f = zipOf(file(), mapOf("manifest.json" to GOOD_MANIFEST.b(), "accounts.json" to ByteArray(5000) { (it * 31 % 127).toByte() }))
        val bytes = f.readBytes()
        val at = String(bytes, Charsets.ISO_8859_1).indexOf("accounts.json") + "accounts.json".length
        for (i in at until at + 40) bytes[i] = -1
        f.writeBytes(bytes)
        BackupArchive.open(f).use { a ->
            assertEquals(BackupException.Kind.DAMAGED, kindOf { a.json("accounts.json") })
        }
    }
}
