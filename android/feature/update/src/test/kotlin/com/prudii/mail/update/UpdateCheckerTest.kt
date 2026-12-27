package com.prudii.mail.update

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val SHA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
private const val APK = "https://github.com/sLuCHaa/prudii-app/releases/download/android-v2/prudii.apk"

@RunWith(RobolectricTestRunner::class)
class UpdateCheckerTest {
    private val server = MockWebServer()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun json(code: String = "2", name: String = "\"0.2.0\"", url: String = APK, sha: String = SHA, notes: String = "Fixes") =
        """{"versionCode":$code,"versionName":$name,"url":"$url","sha256":"$sha","notes":"$notes"}"""

    private fun check(body: String, current: Int = 1): CheckResult {
        server.enqueue(MockResponse.Builder().body(body).build())
        val checker = UpdateChecker(OkHttpClient(), server.url("/android-latest.json").toString(), current, HostPolicy(setOf("localhost", "127.0.0.1"), requireHttps = false))
        return runBlocking { checker.check() }
    }

    @Test
    fun newerVersionIsReturned() {
        assertEquals(CheckResult.Newer(UpdateInfo(2, "0.2.0", APK, SHA, "Fixes")), check(json()))
    }

    @Test
    fun sameOrOlderIsNull() {
        assertEquals(CheckResult.UpToDate, check(json(code = "2"), current = 2))
        assertEquals(CheckResult.UpToDate, check(json(code = "1"), current = 2))
    }

    @Test
    fun emptyOrBrokenJsonIsNull() {
        assertEquals(CheckResult.Unreachable, check(""))
        assertEquals(CheckResult.Unreachable, check("{"))
        assertEquals(CheckResult.Unreachable, check("[1,2]"))
        assertEquals(CheckResult.Unreachable, check("null"))
    }

    @Test
    fun missingFieldIsNull() {
        assertEquals(CheckResult.Unreachable, check("""{"versionCode":2,"versionName":"x","url":"$APK"}"""))
        assertEquals(CheckResult.Unreachable, check(json().replace("\"versionName\":\"0.2.0\",", "")))
        assertEquals(CheckResult.Unreachable, check(json(code = "\"two\"")))
    }

    @Test
    fun badShaIsNull() {
        assertEquals(CheckResult.Unreachable, check(json(sha = "abc")))
        assertEquals(CheckResult.Unreachable, check(json(sha = "g".repeat(64))))
        assertEquals(CheckResult.Unreachable, check(json(sha = SHA + "0")))
    }

    @Test
    fun httpUrlIsNull() {
        assertEquals(CheckResult.Unreachable, check(json(url = APK.replace("https", "http"))))
    }

    @Test
    fun foreignHostIsNull() {
        assertEquals(CheckResult.Unreachable, check(json(url = "https://evil.example/prudii.apk")))
        assertEquals(CheckResult.Unreachable, check(json(url = "https://github.com.evil.example/prudii.apk")))
        assertTrue(check(json(url = "https://objects.githubusercontent.com/x/prudii.apk")) is CheckResult.Newer)
    }

    @Test
    fun hugeResponseIsNull() {
        assertEquals(CheckResult.Unreachable, check(json(notes = "a".repeat(70_000))))
    }

    @Test
    fun serverErrorIsNull() {
        server.enqueue(MockResponse.Builder().code(500).body(json()).build())
        val checker = UpdateChecker(OkHttpClient(), server.url("/x").toString(), 1, HostPolicy(setOf("localhost", "127.0.0.1"), false))
        assertEquals(CheckResult.Unreachable, runBlocking { checker.check() })
    }

    @Test
    fun offlineIsNotUpToDate() {
        // Nothing listens on this port.
        val port = server.port
        server.close()
        val checker = UpdateChecker(OkHttpClient(), "http://localhost:$port/x", 1, HostPolicy(setOf("localhost"), requireHttps = false))
        assertEquals(CheckResult.Unreachable, runBlocking { checker.check() })
    }

    @Test
    fun missingManifestIsUnreachable() {
        for (code in listOf(404, 403, 204, 304)) {
            server.enqueue(MockResponse.Builder().code(code).body(json()).build())
            val checker = UpdateChecker(OkHttpClient(), server.url("/x").toString(), 1, HostPolicy(setOf("localhost", "127.0.0.1"), false))
            assertEquals("status $code", CheckResult.Unreachable, runBlocking { checker.check() })
        }
    }

    @Test
    fun brokenJsonIsUnreachable() {
        assertEquals(CheckResult.Unreachable, check("""{"versionCode":2"""))
        assertEquals(CheckResult.Unreachable, check("<html>captive portal</html>"))
    }

    @Test
    fun sendsNoUserData() {
        check(json())
        val request = server.takeRequest()
        val names = request.headers.names().map { it.lowercase() }.toSet()
        assertTrue(names.toString(), names.all { it in setOf("host", "connection", "accept-encoding", "user-agent") })
        assertEquals("Prudii-Android", request.headers["User-Agent"])
        assertNull(request.headers["Authorization"])
        assertNull(request.headers["Cookie"])
        assertEquals("GET", request.method)
    }

    @Test
    fun cancelAbortsAStalledCheck() {
        server.enqueue(MockResponse.Builder().headersDelay(20, TimeUnit.SECONDS).body(json()).build())
        val checker = UpdateChecker(OkHttpClient(), server.url("/x").toString(), 1, HostPolicy(setOf("localhost", "127.0.0.1"), false))
        val t0 = System.nanoTime()
        runBlocking {
            val job = launch(Dispatchers.Default) { checker.check() }
            server.takeRequest(5, TimeUnit.SECONDS)
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
        }
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 8_000)
    }
}

@RunWith(RobolectricTestRunner::class)
class ManifestTest {
    private fun manifest(extra: String = "") =
        """{"versionCode":2,"versionName":"0.2.0","url":"$APK","sha256":"$SHA","notes":"Fixes"$extra}"""

    @Test
    fun oldManifestStillReads() {
        val info = parseManifest(manifest())!!
        assertEquals(UpdateInfo(2, "0.2.0", APK, SHA, "Fixes"), info)
        assertNull(info.size)
        assertEquals(emptyMap<String, String>(), info.notesByLanguage)
        assertEquals("Fixes", info.notesFor("de"))
    }

    @Test
    fun notesFollowTheLanguage() {
        val info = parseManifest(manifest(""","size":11534336,"notesByLanguage":{"de":"Fehler behoben","en":"Fixes","x_y":"no"}"""))!!
        assertEquals(11_534_336L, info.size)
        assertEquals("Fehler behoben", info.notesFor("de"))
        assertEquals("Fehler behoben", info.notesFor("DE"))
        // A language without text falls back to the general one.
        assertEquals("Fixes", info.notesFor("fr"))
        assertEquals(setOf("de", "en"), info.notesByLanguage.keys)
    }

    @Test
    fun badOptionalFieldsAreLeftOutNotFatal() {
        for (extra in listOf(""","size":"big"""", ""","size":-5""", ""","size":0""", ""","size":1.5""", ""","notesByLanguage":[1]""", ""","notesByLanguage":{"de":5}""")) {
            val info = parseManifest(manifest(extra))
            assertNotNull(extra, info)
            assertNull(extra, info!!.size)
            assertEquals(emptyMap<String, String>(), info.notesByLanguage)
        }
    }
}
