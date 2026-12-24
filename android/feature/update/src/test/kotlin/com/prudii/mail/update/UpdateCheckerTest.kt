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

    private fun check(body: String, current: Int = 1): UpdateInfo? {
        server.enqueue(MockResponse.Builder().body(body).build())
        val checker = UpdateChecker(OkHttpClient(), server.url("/android-latest.json").toString(), current, HostPolicy(setOf("localhost", "127.0.0.1"), requireHttps = false))
        return runBlocking { checker.check() }
    }

    @Test
    fun newerVersionIsReturned() {
        assertEquals(UpdateInfo(2, "0.2.0", APK, SHA, "Fixes"), check(json()))
    }

    @Test
    fun sameOrOlderIsNull() {
        assertNull(check(json(code = "2"), current = 2))
        assertNull(check(json(code = "1"), current = 2))
    }

    @Test
    fun emptyOrBrokenJsonIsNull() {
        assertNull(check(""))
        assertNull(check("{"))
        assertNull(check("[1,2]"))
        assertNull(check("null"))
    }

    @Test
    fun missingFieldIsNull() {
        assertNull(check("""{"versionCode":2,"versionName":"x","url":"$APK"}"""))
        assertNull(check(json().replace("\"versionName\":\"0.2.0\",", "")))
        assertNull(check(json(code = "\"two\"")))
    }

    @Test
    fun badShaIsNull() {
        assertNull(check(json(sha = "abc")))
        assertNull(check(json(sha = "g".repeat(64))))
        assertNull(check(json(sha = SHA + "0")))
    }

    @Test
    fun httpUrlIsNull() {
        assertNull(check(json(url = APK.replace("https", "http"))))
    }

    @Test
    fun foreignHostIsNull() {
        assertNull(check(json(url = "https://evil.example/prudii.apk")))
        assertNull(check(json(url = "https://github.com.evil.example/prudii.apk")))
        assertNotNull(check(json(url = "https://objects.githubusercontent.com/x/prudii.apk")))
    }

    @Test
    fun hugeResponseIsNull() {
        assertNull(check(json(notes = "a".repeat(70_000))))
    }

    @Test
    fun serverErrorIsNull() {
        server.enqueue(MockResponse.Builder().code(500).body(json()).build())
        val checker = UpdateChecker(OkHttpClient(), server.url("/x").toString(), 1, HostPolicy(setOf("localhost", "127.0.0.1"), false))
        assertNull(runBlocking { checker.check() })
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
