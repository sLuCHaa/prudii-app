package com.prudii.mail.mail.auth

import android.app.Activity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MicrosoftAuthTest {
    private class Silent(val scopes: List<String>, val forceRefresh: Boolean)

    private class SignIn(val scopes: List<String>, val also: List<String>, val hint: String?)

    private class Fake : MicrosoftAuthApi {
        val silentCalls = mutableListOf<Silent>()
        val signInCalls = mutableListOf<SignIn>()
        val removed = mutableListOf<String>()
        val silentFailures = ArrayDeque<MicrosoftTrouble?>()
        val signInFailures = ArrayDeque<MicrosoftTrouble?>()

        override suspend fun silent(loginId: String, scopes: List<String>, forceRefresh: Boolean): String {
            silentCalls += Silent(scopes, forceRefresh)
            silentFailures.removeFirstOrNull()?.let { throw MicrosoftAuthException(it, null) }
            return "tok-${silentCalls.size}"
        }

        override suspend fun signIn(
            activity: Activity,
            scopes: List<String>,
            alsoAuthorize: List<String>,
            loginHint: String?,
        ): MicrosoftLogin {
            signInCalls += SignIn(scopes, alsoAuthorize, loginHint)
            signInFailures.removeFirstOrNull()?.let { throw MicrosoftAuthException(it, "c") }
            return MicrosoftLogin("id", "u@x")
        }

        override suspend fun remove(loginId: String) {
            removed += loginId
        }
    }

    private val activity = Activity()

    @Test
    fun troublesMapToResults(): Unit = runBlocking {
        val expected = mapOf(
            MicrosoftTrouble.NEEDS_LOGIN to TokenResult.NeedsLogin,
            MicrosoftTrouble.DECLINED to TokenResult.NeedsLogin,
            MicrosoftTrouble.TEMPORARY to TokenResult.Offline,
            MicrosoftTrouble.REFUSED to TokenResult.Offline,
            MicrosoftTrouble.CANCELLED to TokenResult.Offline,
        )
        for ((trouble, result) in expected) {
            val api = Fake().apply { silentFailures += trouble }
            assertEquals(trouble.name, result, MicrosoftAuth(api).token("id", TokenUse.GRAPH))
        }
    }

    @Test
    fun aTokenIsOk(): Unit = runBlocking {
        assertEquals(TokenResult.Ok("tok-1"), MicrosoftAuth(Fake()).token("id", TokenUse.GRAPH))
    }

    @Test
    fun eachUseAsksForItsOwnScopes(): Unit = runBlocking {
        val api = Fake()
        val auth = MicrosoftAuth(api)
        auth.token("id", TokenUse.GRAPH)
        auth.token("id", TokenUse.OUTLOOK_IMAP)
        assertEquals(GRAPH_SCOPES, api.silentCalls[0].scopes)
        assertEquals(OUTLOOK_IMAP_SCOPES, api.silentCalls[1].scopes)
    }

    @Test
    fun otherUsesAreNotMicrosoftTokens(): Unit = runBlocking {
        assertEquals(TokenResult.NeedsLogin, MicrosoftAuth(Fake()).token("id", TokenUse.GMAIL_IMAP))
    }

    @Test
    fun refusedForcesExactlyTheNextTokenOfThatUse(): Unit = runBlocking {
        val api = Fake()
        val auth = MicrosoftAuth(api)
        auth.refused("id", TokenUse.GRAPH)
        auth.token("id", TokenUse.OUTLOOK_IMAP)
        auth.token("id", TokenUse.GRAPH)
        auth.token("id", TokenUse.GRAPH)
        assertEquals(listOf(false, true, false), api.silentCalls.map { it.forceRefresh })
    }

    @Test
    fun aFailedRenewalStaysMarked(): Unit = runBlocking {
        val api = Fake().apply { silentFailures += MicrosoftTrouble.TEMPORARY }
        val auth = MicrosoftAuth(api)
        auth.refused("id", TokenUse.GRAPH)
        auth.token("id", TokenUse.GRAPH)
        auth.token("id", TokenUse.GRAPH)
        auth.token("id", TokenUse.GRAPH)
        assertEquals(listOf(true, true, false), api.silentCalls.map { it.forceRefresh })
    }

    @Test
    fun signInAsksForImapAlongside(): Unit = runBlocking {
        val api = Fake()
        val login = MicrosoftAuth(api).signIn(activity, "h@x")
        assertEquals("id", login.loginId)
        assertEquals(1, api.signInCalls.size)
        assertEquals(GRAPH_SCOPES, api.signInCalls[0].scopes)
        assertEquals(OUTLOOK_IMAP_SCOPES, api.signInCalls[0].also)
        assertEquals("h@x", api.signInCalls[0].hint)
    }

    @Test
    fun declinedOrRefusedTriesOnceMoreWithGraphAlone(): Unit = runBlocking {
        for (trouble in listOf(MicrosoftTrouble.DECLINED, MicrosoftTrouble.REFUSED)) {
            val api = Fake().apply { signInFailures += trouble }
            MicrosoftAuth(api).signIn(activity, null)
            assertEquals(2, api.signInCalls.size)
            assertTrue(api.signInCalls[1].also.isEmpty())
        }
    }

    @Test
    fun theSecondFailureIsPassedOn(): Unit = runBlocking {
        val api = Fake().apply { signInFailures += listOf(MicrosoftTrouble.DECLINED, MicrosoftTrouble.REFUSED) }
        try {
            MicrosoftAuth(api).signIn(activity, null)
            fail()
        } catch (e: MicrosoftAuthException) {
            assertEquals(MicrosoftTrouble.REFUSED, e.trouble)
        }
        assertEquals(2, api.signInCalls.size)
    }

    @Test
    fun cancelledAndTemporaryDoNotRetry(): Unit = runBlocking {
        for (trouble in listOf(MicrosoftTrouble.CANCELLED, MicrosoftTrouble.TEMPORARY)) {
            val api = Fake().apply { signInFailures += trouble }
            try {
                MicrosoftAuth(api).signIn(activity, null)
                fail()
            } catch (e: MicrosoftAuthException) {
                assertEquals(trouble, e.trouble)
            }
            assertEquals(1, api.signInCalls.size)
        }
    }

    @Test
    fun askForImapUsesTheImapListAsMainScopes(): Unit = runBlocking {
        val api = Fake()
        MicrosoftAuth(api).askForImap(activity, "h@x")
        assertEquals(OUTLOOK_IMAP_SCOPES, api.signInCalls.single().scopes)
        assertEquals("h@x", api.signInCalls.single().hint)
    }

    @Test
    fun removeIsPassedOn(): Unit = runBlocking {
        val api = Fake()
        MicrosoftAuth(api).remove("id")
        assertEquals(listOf("id"), api.removed)
    }

    @Test
    fun loginsAreRedacted() {
        assertFalse(MicrosoftLogin("secret-id", "me@x").toString().contains("secret"))
        assertFalse(MicrosoftLogin("secret-id", "me@x").toString().contains("me@x"))
    }
}
