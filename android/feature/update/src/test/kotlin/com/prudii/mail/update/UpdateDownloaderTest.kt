package com.prudii.mail.update

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private val LENIENT = HostPolicy(setOf("localhost"), requireHttps = false)

@RunWith(RobolectricTestRunner::class)
class UpdateDownloaderTest {
    @get:Rule
    val temp = TemporaryFolder()
    private val server = MockWebServer()
    private val payload = ByteArray(300_000) { (it % 251).toByte() }

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun sha(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun info(path: String = "/a.apk", sha: String = sha(payload)) = UpdateInfo(2, "0.2.0", server.url(path).toString(), sha, "")

    private fun dir() = File(temp.root, "updates")

    private fun downloader(open: (File) -> OutputStream = { it.outputStream() }) = UpdateDownloader(OkHttpClient(), dir(), LENIENT, open)

    private fun serve(bytes: ByteArray = payload) = server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build())

    private fun kindOf(block: () -> Unit): UpdateException.Kind? = try {
        block()
        null
    } catch (e: UpdateException) {
        e.kind
    }

    @Test
    fun loadsAndReportsProgress() {
        serve()
        var last = 0L
        val file = runBlocking { downloader().download(info()) { done, _ -> last = done } }
        assertEquals(payload.size.toLong(), last)
        assertTrue(file.readBytes().contentEquals(payload))
        assertEquals("prudii-update.apk", file.name)
    }

    @Test
    fun oldFilesAreRemovedFirst() {
        dir().mkdirs()
        File(dir(), "old.apk").writeText("x")
        serve()
        runBlocking { downloader().download(info()) { _, _ -> } }
        assertEquals(listOf("prudii-update.apk"), dir().list()!!.toList())
    }

    @Test
    fun wrongShaIsInvalidAndDeleted() {
        serve()
        assertEquals(UpdateException.Kind.BAD_HASH, kindOf { runBlocking { downloader().download(info(sha = "0".repeat(64))) { _, _ -> } } })
        assertFalse(File(dir(), "prudii-update.apk").exists())
    }

    @Test
    fun truncatedFileIsDeleted() {
        server.enqueue(MockResponse.Builder().body(Buffer().write(payload)).onResponseBody(SocketEffect.CloseSocket()).build())
        assertEquals(UpdateException.Kind.NETWORK, kindOf { runBlocking { downloader().download(info()) { _, _ -> } } })
        assertFalse(File(dir(), "prudii-update.apk").exists())
    }

    @Test
    fun cancelDeletesPartialFile() {
        serve()
        runBlocking {
            val job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
                downloader().download(info()) { _, _ -> }
            }
            val running = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
                val self = coroutineContext[kotlinx.coroutines.Job]!!
                downloader().download(info()) { done, _ -> if (done > 0) self.cancel() }
            }
            job.cancelAndJoin()
            running.start()
            running.join()
            assertTrue(running.isCancelled)
        }
        assertFalse(File(dir(), "prudii-update.apk").exists())
    }

    @Test
    fun outOfSpaceIsReported() {
        serve()
        val full = { _: File -> object : OutputStream() {
            override fun write(b: Int) = throw IOException("No space left on device")
            override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("No space left on device")
        } }
        assertEquals(UpdateException.Kind.OUT_OF_SPACE, kindOf { runBlocking { downloader(full).download(info()) { _, _ -> } } })
        assertFalse(File(dir(), "prudii-update.apk").exists())
    }

    @Test
    fun redirectStaysOnAllowedHosts() {
        // Allowed: another path on the same host.
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", server.url("/b.apk").toString()).build())
        serve()
        runBlocking { downloader().download(info()) { _, _ -> } }

        // Not allowed: the same server under another name (127.0.0.1 is not on the list).
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://127.0.0.1:${server.port}/b.apk").build())
        serve()
        assertEquals(UpdateException.Kind.NETWORK, kindOf { runBlocking { downloader().download(info()) { _, _ -> } } })
        assertFalse(File(dir(), "prudii-update.apk").exists())
    }

    @Test
    fun defaultPolicyOnlyKnowsGitHub() {
        val p = HostPolicy.DEFAULT
        assertTrue(p.allows("https://github.com/a/b"))
        assertTrue(p.allows("https://objects.githubusercontent.com/x"))
        // Where GitHub sends the downloads of a release today.
        assertTrue(p.allows("https://release-assets.githubusercontent.com/x"))
        assertFalse(p.allows("https://raw.githubusercontent.com/x"))
        assertFalse(p.allows("http://github.com/a"))
        assertFalse(p.allows("https://evil.example/a"))
        assertFalse(p.allows("not a url"))
    }

    @Test
    fun verifier() {
        val file = temp.newFile("a.apk").apply { writeBytes(payload) }
        val good = info()
        fun verifier(pkg: String = "com.prudii.mail", code: Long = 5) = ApkVerifier("com.prudii.mail") { ArchiveInfo(pkg, code) }
        assertTrue(verifier().verify(file, good, installedVersionCode = 4))
        assertFalse("foreignAppIdIsInvalid", verifier(pkg = "com.evil").verify(file, good, 4))
        assertFalse("lowerVersionCodeIsInvalid", verifier(code = 4).verify(file, good, 4))
        assertFalse(verifier().verify(file, info(sha = "0".repeat(64)), 4))
        assertFalse(ApkVerifier("com.prudii.mail") { null }.verify(file, good, 4))
    }

    @Test
    fun otherCertificateIsInvalid() {
        val file = temp.newFile("c.apk").apply { writeBytes(payload) }
        fun verifier(file: Set<String>?, installed: Set<String>?) =
            ApkVerifier("com.prudii.mail", { installed }) { ArchiveInfo("com.prudii.mail", 5, file) }
        assertEquals(Verdict.OK, verifier(setOf("aa"), setOf("aa")).verdict(file, info(), 4))
        // A key rotation: the file also carries the old certificate.
        assertEquals(Verdict.OK, verifier(setOf("bb", "aa"), setOf("aa")).verdict(file, info(), 4))
        assertEquals(Verdict.OTHER_CERTIFICATE, verifier(setOf("bb"), setOf("aa")).verdict(file, info(), 4))
        assertEquals(Verdict.OTHER_CERTIFICATE, verifier(emptySet(), setOf("aa")).verdict(file, info(), 4))
        assertEquals(Verdict.OTHER_CERTIFICATE, verifier(null, setOf("aa")).verdict(file, info(), 4))
        assertFalse(verifier(setOf("bb"), setOf("aa")).verify(file, info(), 4))
        // The installed certificate cannot be read: not compared.
        assertEquals(Verdict.OK, verifier(setOf("bb"), null).verdict(file, info(), 4))
        // The other checks come first.
        assertEquals(Verdict.INVALID, verifier(setOf("bb"), setOf("aa")).verdict(file, info(sha = "0".repeat(64)), 4))
    }

    @Test
    fun cancelAbortsAStalledDownload() {
        server.enqueue(MockResponse.Builder().headersDelay(20, TimeUnit.SECONDS).body(Buffer().write(payload)).build())
        val t0 = System.nanoTime()
        runBlocking {
            val job = launch(Dispatchers.Default) { downloader().download(info()) { _, _ -> } }
            server.takeRequest(5, TimeUnit.SECONDS)
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
        }
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 8_000)
        assertFalse(File(dir(), "prudii-update.apk").exists())
    }
}
