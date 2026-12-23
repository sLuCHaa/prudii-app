package com.prudii.mail.mail.auth

import android.app.Activity
import android.content.Intent
import com.prudii.mail.data.AccountKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AccountTokensTest {
    private class FakeGoogle : GoogleAuthApi {
        override fun isAvailable() = true

        override fun chooseAccountIntent() = Intent()

        override suspend fun authorize(email: String): GoogleGrant = GoogleGrant.Token("g-$email")

        override fun grantFrom(data: Intent?): GoogleGrant = throw UnsupportedOperationException()

        override suspend fun clear(token: String) = Unit
    }

    private class FakeMicrosoft : MicrosoftAuthApi {
        override suspend fun silent(loginId: String, scopes: List<String>, forceRefresh: Boolean) =
            "m-$loginId-${scopes.first().substringAfterLast('/')}"

        override suspend fun signIn(
            activity: Activity,
            scopes: List<String>,
            alsoAuthorize: List<String>,
            loginHint: String?,
        ): MicrosoftLogin = throw UnsupportedOperationException()

        override suspend fun remove(loginId: String) = Unit
    }

    private val accounts = mapOf(
        "g1" to TokenAccount(AccountKind.GMAIL, "g1@x", null),
        "g2" to TokenAccount(AccountKind.GMAIL, "g2@x", null),
        "m1" to TokenAccount(AccountKind.OUTLOOK, "m1@x", "L1"),
        "m2" to TokenAccount(AccountKind.OUTLOOK, "m2@x", "L2"),
        "m3" to TokenAccount(AccountKind.OUTLOOK, "m3@x", null),
    )
    private val tokens = AccountTokens({ accounts[it] }, GoogleAuth(FakeGoogle()), MicrosoftAuth(FakeMicrosoft()))

    @Test
    fun everyAccountGetsItsOwnToken(): Unit = runBlocking {
        assertEquals(TokenResult.Ok("g-g1@x"), tokens.token("g1", TokenUse.GMAIL_IMAP))
        assertEquals(TokenResult.Ok("g-g2@x"), tokens.token("g2", TokenUse.GMAIL_IMAP))
        assertEquals(TokenResult.Ok("m-L1-Mail.ReadWrite"), tokens.token("m1", TokenUse.GRAPH))
        assertEquals(TokenResult.Ok("m-L2-IMAP.AccessAsUser.All"), tokens.token("m2", TokenUse.OUTLOOK_IMAP))
    }

    @Test
    fun whatDoesNotFitNeedsLogin(): Unit = runBlocking {
        assertEquals(TokenResult.NeedsLogin, tokens.token("nobody", TokenUse.GRAPH))
        assertEquals(TokenResult.NeedsLogin, tokens.token("m3", TokenUse.GRAPH))
        assertEquals(TokenResult.NeedsLogin, tokens.token("g1", TokenUse.GRAPH))
        assertEquals(TokenResult.NeedsLogin, tokens.token("m1", TokenUse.GMAIL_IMAP))
    }

    @Test
    fun refusedForUnknownIsHarmless(): Unit = runBlocking {
        tokens.refused("nobody", TokenUse.GRAPH)
        tokens.refused("m3", TokenUse.GRAPH)
        tokens.refused("g1", TokenUse.GMAIL_IMAP)
    }

    @Test
    fun accountsAreRedacted() {
        assertFalse(TokenAccount(AccountKind.OUTLOOK, "me@x", "secret").toString().contains("me@x"))
        assertFalse(TokenAccount(AccountKind.OUTLOOK, "me@x", "secret").toString().contains("secret"))
    }
}
