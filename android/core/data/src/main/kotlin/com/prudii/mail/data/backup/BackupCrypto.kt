package com.prudii.mail.data.backup

import java.util.Arrays
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val ENVELOPE_VERSION = 1
private const val KDF_NAME = "pbkdf2-sha256"
private const val MIN_ITERATIONS = 1
private const val MAX_ITERATIONS = 10_000_000
private const val KEY_BITS = 256
private const val TAG_BITS = 128
private const val NONCE_BYTES = 12

/** One password from `credentials.enc`. Never printed. */
class StoredSecret(val accountId: String, val email: String, val secret: CharArray, val kind: String?) {
    override fun toString() = "StoredSecret(redacted)"

    fun wipe() = Arrays.fill(secret, '\u0000')
}

/** Reads the desktop's `credentials.enc` (`crypto.rs`), only in memory. */
object BackupCrypto {
    /**
     * @throws BackupException WRONG_PASSPHRASE for a wrong passphrase or changed ciphertext (the same on purpose),
     *   DAMAGED for a file that cannot be an envelope at all.
     */
    fun decrypt(envelope: String, passphrase: CharArray): List<StoredSecret> {
        val header = try {
            JSONObject(envelope)
        } catch (_: JSONException) {
            throw BackupException(BackupException.Kind.DAMAGED, "credentials are not readable")
        } catch (_: StackOverflowError) {
            throw BackupException(BackupException.Kind.DAMAGED, "credentials are not readable")
        }
        val version = header.optInt("v", -1)
        val kdf = header.optString("kdf")
        val iterations = header.optInt("iterations", -1)
        if (version != ENVELOPE_VERSION || kdf != KDF_NAME || iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
            throw BackupException(BackupException.Kind.DAMAGED, "credentials are not readable")
        }
        val saltB64 = header.optString("salt")
        val salt: ByteArray
        val nonce: ByteArray
        val ciphertext: ByteArray
        try {
            salt = Base64.getDecoder().decode(saltB64)
            nonce = Base64.getDecoder().decode(header.optString("nonce"))
            ciphertext = Base64.getDecoder().decode(header.optString("ciphertext"))
        } catch (_: IllegalArgumentException) {
            throw BackupException(BackupException.Kind.DAMAGED, "credentials are not readable")
        }
        if (salt.isEmpty() || nonce.size != NONCE_BYTES || ciphertext.size < TAG_BITS / 8) {
            throw BackupException(BackupException.Kind.DAMAGED, "credentials are not readable")
        }

        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BITS)
        var keyBytes: ByteArray? = null
        var plain: ByteArray? = null
        try {
            keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD("$version|$kdf|$iterations|$saltB64".toByteArray(Charsets.UTF_8))
            plain = try {
                cipher.doFinal(ciphertext)
            } catch (_: AEADBadTagException) {
                throw BackupException(BackupException.Kind.WRONG_PASSPHRASE, "wrong passphrase or damaged credentials")
            }
            return parse(plain)
        } catch (e: BackupException) {
            throw e
        } catch (_: java.security.GeneralSecurityException) {
            throw BackupException(BackupException.Kind.WRONG_PASSPHRASE, "wrong passphrase or damaged credentials")
        } finally {
            spec.clearPassword()
            keyBytes?.let { Arrays.fill(it, 0) }
            plain?.let { Arrays.fill(it, 0) }
        }
    }

    private fun parse(plain: ByteArray): List<StoredSecret> {
        try {
            val list = JSONArray(String(plain, Charsets.UTF_8))
            return List(list.length()) { i ->
                val o = list.getJSONObject(i)
                StoredSecret(
                    accountId = o.getString("account_id"),
                    email = o.optString("email"),
                    secret = o.getString("secret").toCharArray(),
                    kind = if (o.isNull("kind")) null else o.optString("kind").ifEmpty { null },
                )
            }
        } catch (_: JSONException) {
            throw BackupException(BackupException.Kind.DAMAGED, "credentials are not readable")
        }
    }
}
