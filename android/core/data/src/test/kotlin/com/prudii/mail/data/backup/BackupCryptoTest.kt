package com.prudii.mail.data.backup

import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BackupCryptoTest {
    private val envelope = fixture("credentials-sample.enc").readText(Charsets.UTF_8)
    private val expected = JSONObject(fixture("credentials-sample.expected.json").readText(Charsets.UTF_8))
    private val pass = expected.getString("passphrase").toCharArray()

    private fun kind(env: String, p: CharArray = pass) =
        assertThrows(BackupException::class.java) { BackupCrypto.decrypt(env, p) }.kind

    private fun changed(f: (JSONObject) -> Unit) = JSONObject(envelope).also(f).toString()

    @Test fun decryptsDesktopEnvelope() {
        val got = BackupCrypto.decrypt(envelope, pass)
        val want: JSONArray = expected.getJSONArray("secrets")
        assertEquals(want.length(), got.size)
        for (i in 0 until want.length()) {
            val w = want.getJSONObject(i)
            assertEquals(w.getString("account_id"), got[i].accountId)
            assertEquals(w.getString("email"), got[i].email)
            assertEquals(w.getString("secret"), String(got[i].secret))
            assertEquals(if (w.has("kind")) w.getString("kind") else null, got[i].kind)
        }
        assertNull(got[0].kind)
    }

    @Test fun nonAsciiPassphraseIsUtf8() {
        val got = BackupCrypto.decrypt(fixture("credentials-umlaut.enc").readText(Charsets.UTF_8), "p\u00e4ssw\u00f6rt-123".toCharArray())
        assertEquals("Geheim-IMAP-\u00e4\u00f6-1", String(got.single().secret))
    }

    @Test fun wrongPassphraseAndTamperLookTheSame() {
        assertEquals(BackupException.Kind.WRONG_PASSPHRASE, kind(envelope, "falsches-passwort".toCharArray()))
        val ct = Base64.getDecoder().decode(JSONObject(envelope).getString("ciphertext"))
        ct[0] = (ct[0].toInt() xor 1).toByte()
        val tampered = changed { it.put("ciphertext", Base64.getEncoder().encodeToString(ct)) }
        assertEquals(BackupException.Kind.WRONG_PASSPHRASE, kind(tampered))
    }

    @Test fun headerIsAuthenticated() {
        assertEquals(BackupException.Kind.WRONG_PASSPHRASE, kind(changed { it.put("iterations", 1001) }))
        val t0 = System.nanoTime()
        assertEquals(BackupException.Kind.DAMAGED, kind(changed { it.put("iterations", 0) }))
        assertEquals(BackupException.Kind.DAMAGED, kind(changed { it.put("iterations", 10_000_001) }))
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 100)
    }

    @Test fun unknownVersionOrKdf() {
        assertEquals(BackupException.Kind.DAMAGED, kind(changed { it.put("v", 2) }))
        assertEquals(BackupException.Kind.DAMAGED, kind(changed { it.put("kdf", "argon2") }))
        assertEquals(BackupException.Kind.DAMAGED, kind("not json"))
        assertEquals(BackupException.Kind.DAMAGED, kind(changed { it.put("salt", "%%%") }))
    }

    @Test fun noSecretInMessage() {
        val secrets = BackupCrypto.decrypt(envelope, pass)
        val secretText = String(secrets[0].secret)
        assertFalse(secrets[0].toString().contains(secretText))
        val e = assertThrows(BackupException::class.java) { BackupCrypto.decrypt(envelope, "falsches-passwort".toCharArray()) }
        val text = e.toString() + e.message
        assertFalse(text.contains("falsches-passwort"))
        assertFalse(text.contains(secretText))
    }

    @Test fun emptySaltIsDamaged() {
        assertEquals(BackupException.Kind.DAMAGED, kind(changed { it.put("salt", "") }))
        assertEquals(BackupException.Kind.DAMAGED, kind(changed { it.remove("salt") }))
    }
}
