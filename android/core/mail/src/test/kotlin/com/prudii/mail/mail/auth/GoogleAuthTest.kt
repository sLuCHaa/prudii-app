package com.prudii.mail.mail.auth

import android.app.PendingIntent
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GoogleAuthTest {
    private class Fake : GoogleAuthApi {
        var available = true
        var temporary = false
        val grants = mutableMapOf<String, GoogleGrant>()
        val failures = mutableMapOf<String, Int>()
        val authorized = mutableListOf<String>()
        val cleared = mutableListOf<String>()
        var clearGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

        override fun isAvailable() = available

        override fun isTemporarilyUnavailable() = temporary

        override fun chooseAccountIntent() = Intent()

        override suspend fun authorize(email: String): GoogleGrant {
            authorized += email
            failures[email]?.let { throw GoogleAuthException(it) }
            return grants.getValue(email)
        }

        override fun grantFrom(data: Intent?): GoogleGrant = throw UnsupportedOperationException()

        override suspend fun clear(token: String) {
            clearGate?.await()
            cleared += token
        }
    }

    @Test
    fun offline() {
        assertEquals(GoogleTrouble.OFFLINE, GoogleAuthException(7).trouble)
        assertEquals(GoogleTrouble.CANCELLED, GoogleAuthException(16).trouble)
        val other = GoogleAuthException(10)
        assertEquals(GoogleTrouble.OTHER, other.trouble)
        assertEquals(10, other.code)
    }

    @Test
    fun aTokenIsOk(): Unit = runBlocking {
        val api = Fake().apply { grants["a@x"] = GoogleGrant.Token("t") }
        assertEquals(TokenResult.Ok("t"), GoogleAuth(api).token("a@x"))
    }

    @Test
    fun consentNeedsLogin(): Unit = runBlocking {
        val pi = PendingIntent.getActivity(
            ApplicationProvider.getApplicationContext(), 0, Intent(), PendingIntent.FLAG_IMMUTABLE,
        )
        val api = Fake().apply { grants["a@x"] = GoogleGrant.Consent(pi) }
        assertEquals(TokenResult.NeedsLogin, GoogleAuth(api).token("a@x"))
    }

    @Test
    fun codesFourAndFiveNeedLogin(): Unit = runBlocking {
        for (code in listOf(4, 5)) {
            val api = Fake().apply { failures["a@x"] = code }
            assertEquals(TokenResult.NeedsLogin, GoogleAuth(api).token("a@x"))
        }
    }

    @Test
    fun otherCodesAreOffline(): Unit = runBlocking {
        for (code in listOf(7, 8, 10, 15, 0, 13)) {
            val api = Fake().apply { failures["a@x"] = code }
            assertEquals(TokenResult.Offline, GoogleAuth(api).token("a@x"))
        }
    }

    @Test
    fun refusedClearsTheLastToken(): Unit = runBlocking {
        val api = Fake().apply { grants["a@x"] = GoogleGrant.Token("t1") }
        val auth = GoogleAuth(api)
        auth.token("a@x")
        auth.refused("a@x")
        assertEquals(listOf("t1"), api.cleared)
    }

    @Test
    fun refusedWithoutTokenClearsNothing(): Unit = runBlocking {
        val api = Fake()
        GoogleAuth(api).refused("a@x")
        assertEquals(emptyList<String>(), api.cleared)
    }

    @Test
    fun eachAddressHasItsOwnToken(): Unit = runBlocking {
        val api = Fake().apply {
            grants["a@x"] = GoogleGrant.Token("ta")
            grants["b@x"] = GoogleGrant.Token("tb")
        }
        val auth = GoogleAuth(api)
        assertEquals(TokenResult.Ok("ta"), auth.token("a@x"))
        assertEquals(TokenResult.Ok("tb"), auth.token("b@x"))
        auth.refused("a@x")
        assertEquals(listOf("ta"), api.cleared)
        auth.refused("b@x")
        assertEquals(listOf("ta", "tb"), api.cleared)
    }

    @Test
    fun withoutPlayServicesTheLoginSaysSo(): Unit = runBlocking {
        val api = Fake().apply { available = false }
        assertEquals(TokenResult.NeedsLogin, GoogleAuth(api).token("a@x"))
        assertEquals(emptyList<String>(), api.authorized)
    }

    @Test
    fun playServicesBeingUpdatedIsOfflineNotALogin(): Unit = runBlocking {
        val api = Fake().apply {
            available = false
            temporary = true
        }
        assertEquals(TokenResult.Offline, GoogleAuth(api).token("a@x"))
        assertEquals(emptyList<String>(), api.authorized)
    }

    @Test
    fun aTokenWaitsWhileTheRefusedOneIsBeingCleared(): Unit = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val api = Fake().apply { grants["a@x"] = GoogleGrant.Token("t1") }
        val auth = GoogleAuth(api)
        auth.token("a@x")
        api.clearGate = gate
        val refusing = launch { auth.refused("a@x") }
        yield()
        val asking = async { auth.token("a@x") }
        delay(100)
        assertEquals(1, api.authorized.size)
        gate.complete(Unit)
        refusing.join()
        asking.await()
        assertEquals(2, api.authorized.size)
    }

    @Test
    fun theTokenIsRedactedInToString() {
        assertFalse(GoogleGrant.Token("secret-value").toString().contains("secret-value"))
    }
}
