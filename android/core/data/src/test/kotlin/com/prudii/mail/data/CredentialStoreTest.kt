package com.prudii.mail.data

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val SECRET = "pässword-Geheim 123"

@RunWith(RobolectricTestRunner::class)
class CredentialStoreTest {
    private class FakeKeys : SecretKeySource {
        var key: SecretKey? = null
        var resets = 0

        /** Thrown one after the other instead of returning the key. */
        val failures = ArrayDeque<Exception>()

        override fun existing(): SecretKey? {
            failures.removeFirstOrNull()?.let { throw it }
            return key
        }

        override fun getOrCreate(): SecretKey = existing() ?: newKey().also { key = it }

        override fun reset() {
            resets++
            key = null
        }

        private fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("credentials", Context.MODE_PRIVATE)
    private val keys = FakeKeys()
    private val store = CredentialStore(context, keys)

    private val temporary = listOf(
        ProviderException("busy $SECRET"),
        InvalidKeyException("busy $SECRET"),
        UnrecoverableKeyException("busy $SECRET"),
        KeyStoreException("busy $SECRET"),
    )

    private fun raw(id: String) = checkNotNull(prefs.getString(id, null))

    @Test
    fun savedSecretsComeBack() {
        store.save("a", SECRET)
        store.save("b", "other")
        assertEquals(SECRET, store.load("a"))
        assertEquals("other", store.load("b"))
        assertEquals(SECRET, CredentialStore(context, keys).load("a"))
        assertNull(store.load("c"))
    }

    @Test
    fun fileDoesNotContainTheSecret() {
        store.save("a", SECRET)
        val files = File(context.applicationInfo.dataDir).walk().filter { it.isFile }.toList()
        assertTrue(files.any { it.name == "credentials.xml" })
        val encoded = Base64.getEncoder().withoutPadding().encodeToString(SECRET.toByteArray())
        for (file in files) {
            // Latin 1 keeps every byte, whatever the file holds.
            val content = file.readText(Charsets.ISO_8859_1)
            val plain = String(SECRET.toByteArray(), Charsets.ISO_8859_1)
            assertFalse(file.name, plain in content || encoded in content)
        }
    }

    @Test
    fun everySaveEncryptsAnew() {
        store.save("a", SECRET)
        val first = raw("a")
        store.save("a", SECRET)
        assertNotEquals(first, raw("a"))
        assertEquals(SECRET, store.load("a"))
    }

    @Test
    fun secretOfAnotherAccountIsNotAccepted() {
        store.save("a", SECRET)
        prefs.edit().putString("b", raw("a")).commit()
        assertNull(store.load("b"))
        assertEquals(SECRET, store.load("a"))
    }

    @Test
    fun damagedEntriesAreUnreadable() {
        store.save("a", SECRET)
        val good = Base64.getDecoder().decode(raw("a"))
        for (index in good.indices) {
            val bad = good.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            prefs.edit().putString("a", Base64.getEncoder().encodeToString(bad)).commit()
            assertNull("byte $index", store.load("a"))
        }
        for (text in listOf("", "AQ==", "not base64!", SECRET)) {
            prefs.edit().putString("a", text).commit()
            assertNull(text, store.load("a"))
        }
        prefs.edit().putInt("a", 1).commit()
        assertNull(store.load("a"))
    }

    @Test
    fun lostKeyMakesEntriesUnreadable() {
        store.save("a", SECRET)
        keys.key = null
        assertNull(store.load("a"))
        assertNull("reading must not create a key", keys.key)
        store.save("b", "new")
        assertNull(store.load("a"))
        assertEquals("new", store.load("b"))
    }

    @Test
    fun invalidatedKeyIsReplacedOnSaveOnly() {
        // Some Android versions wrap it.
        val wrapped = UnrecoverableKeyException("x").apply { initCause(KeyPermanentlyInvalidatedException()) }
        for ((index, gone) in listOf(KeyPermanentlyInvalidatedException(), wrapped).withIndex()) {
            store.save("a", SECRET)
            repeat(2) { keys.failures += gone }
            assertNull(store.load("a"))
            assertEquals(index, keys.resets)

            keys.failures += gone
            store.save("a", "new")
            assertEquals(index + 1, keys.resets)
            assertEquals("new", store.load("a"))
        }
    }

    @Test
    fun temporaryTroubleIsNotALostSecret() {
        store.save("a", SECRET)
        for (trouble in temporary) {
            repeat(2) { keys.failures += trouble }
            val failure = assertThrows(CredentialsUnavailableException::class.java) { store.load("a") }
            assertFalse(SECRET in failure.stackTraceToString())
            assertEquals(SECRET, store.load("a"))
        }
        repeat(2) { keys.failures += temporary.first() }
        assertNull("nothing stored, nothing to wait for", store.load("b"))
    }

    @Test
    fun temporaryTroubleOnSaveKeepsAllSecrets() {
        store.save("a", SECRET)
        store.save("b", "other")
        for (trouble in temporary) {
            repeat(2) { keys.failures += trouble }
            assertThrows(CredentialsNotSavedException::class.java) { store.save("a", "new") }
            assertEquals(0, keys.resets)
            assertEquals(SECRET, store.load("a"))
            assertEquals("other", store.load("b"))
        }
    }

    @Test
    fun passingKeystoreTroubleIsTriedAgain() {
        store.save("a", SECRET)
        keys.failures += ProviderException("busy")
        assertEquals(SECRET, store.load("a"))
        keys.failures += ProviderException("busy")
        store.save("a", "new")
        assertEquals("new", store.load("a"))
        assertEquals(0, keys.resets)
    }

    @Test
    fun failedSaveKeepsNothingInPlainText() {
        repeat(2) { keys.failures += ProviderException("broken $SECRET") }
        val failure =
            assertThrows(CredentialsNotSavedException::class.java) { store.save("a", SECRET) }
        assertFalse(SECRET in failure.stackTraceToString())
        assertFalse(prefs.contains("a"))
    }

    @Test
    fun deletedSecretsAreGone() {
        store.save("a", SECRET)
        store.delete("a")
        assertNull(store.load("a"))
        assertFalse(prefs.contains("a"))
    }
}
