package com.prudii.mail.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val TAG = "PrudiiData"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val FORMAT_VERSION: Byte = 1
private const val IV_BYTES = 12
private const val TAG_BITS = 128

/** Has no cause on purpose: its message could hold the secret. */
class CredentialsNotSavedException(reason: String) : Exception(reason)

/**
 * The secrets of the accounts, encrypted with a key that never leaves the Android Keystore.
 * All calls block; keep them off the main thread.
 */
class CredentialStore internal constructor(context: Context, private val keys: SecretKeySource) {
    constructor(context: Context) : this(context, KeystoreKeySource())

    private val prefs = context.getSharedPreferences("credentials", Context.MODE_PRIVATE)

    /** Throws [CredentialsNotSavedException]; an older secret is kept then. */
    @Synchronized
    fun save(accountId: String, secret: String) {
        val entry = try {
            encryptWithRetry(accountId, secret)
        } catch (e: Exception) {
            throw CredentialsNotSavedException(e.javaClass.simpleName)
        }
        if (!edit { putString(accountId, entry) }) throw CredentialsNotSavedException("not written")
    }

    /** Null if there is none or it cannot be read any more: the user must sign in again. */
    @Synchronized
    fun load(accountId: String): String? = try {
        prefs.getString(accountId, null)?.let { entry ->
            try {
                decrypt(accountId, entry)
            } catch (_: Exception) {
                // The Keystore may be busy for a moment.
                decrypt(accountId, entry)
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Credentials not readable: ${e.javaClass.simpleName}")
        null
    }

    /** Throws [CredentialsNotSavedException]. */
    @Synchronized
    fun delete(accountId: String) {
        if (!edit { remove(accountId) }) throw CredentialsNotSavedException("not written")
    }

    private fun encryptWithRetry(accountId: String, secret: String): String {
        try {
            return encrypt(accountId, secret)
        } catch (_: GeneralSecurityException) {
        } catch (_: ProviderException) {
        }
        return try {
            encrypt(accountId, secret)
        } catch (e: GeneralSecurityException) {
            if (e !is InvalidKeyException && e !is UnrecoverableKeyException) throw e
            // The key is lost for good, and with it every older entry.
            keys.reset()
            encrypt(accountId, secret)
        }
    }

    private fun encrypt(accountId: String, secret: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // Without an IV from us, the cipher makes a new random one each time.
        cipher.init(Cipher.ENCRYPT_MODE, keys.getOrCreate())
        cipher.updateAAD(accountId.toByteArray())
        val encrypted = cipher.doFinal(secret.toByteArray())
        check(cipher.iv.size == IV_BYTES)
        return Base64.getEncoder().encodeToString(byteArrayOf(FORMAT_VERSION) + cipher.iv + encrypted)
    }

    private fun decrypt(accountId: String, entry: String): String? {
        val bytes = Base64.getDecoder().decode(entry)
        if (bytes.size <= 1 + IV_BYTES || bytes[0] != FORMAT_VERSION) return null
        val key = keys.existing() ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 1, IV_BYTES))
        // Fails for an entry that was copied from another account.
        cipher.updateAAD(accountId.toByteArray())
        val start = 1 + IV_BYTES
        return String(cipher.doFinal(bytes, start, bytes.size - start))
    }

    // commit, not apply: the caller must know whether the secret is on disk.
    @SuppressLint("ApplySharedPref")
    private fun edit(change: SharedPreferences.Editor.() -> Unit): Boolean =
        prefs.edit().apply(change).commit()
}

/** Where the key comes from. Only tests use anything but [KeystoreKeySource]. */
internal interface SecretKeySource {
    fun existing(): SecretKey?
    fun getOrCreate(): SecretKey

    /** Deletes the key; whatever it encrypted is lost. */
    fun reset()
}
