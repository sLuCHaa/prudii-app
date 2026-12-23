package com.prudii.mail.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Log
import java.util.Base64
import javax.crypto.AEADBadTagException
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

/** The Keystore does not work at the moment; the secret is still there. Has no cause either. */
class CredentialsUnavailableException(reason: String) : Exception(reason)

/** Ready to be stored with [CredentialStore.save]. */
class EncryptedSecret internal constructor(internal val accountId: String, internal val entry: String)

/**
 * The secrets of the accounts, encrypted with a key that never leaves the Android Keystore.
 * All calls block; keep them off the main thread.
 */
class CredentialStore internal constructor(context: Context, private val keys: SecretKeySource) {
    constructor(context: Context) : this(context, KeystoreKeySource())

    private val prefs = context.getSharedPreferences("credentials", Context.MODE_PRIVATE)

    /** Throws [CredentialsNotSavedException]; an older secret is kept then. */
    fun save(accountId: String, secret: String) = save(encrypt(accountId, secret))

    /**
     * The part of saving that needs the Keystore. Changes no stored secret. Throws
     * [CredentialsNotSavedException].
     */
    @Synchronized
    fun encrypt(accountId: String, secret: String): EncryptedSecret = try {
        val entry = twice {
            try {
                encryptEntry(accountId, secret)
            } catch (e: Exception) {
                if (!e.meansKeyIsGone()) throw e
                // Every older entry is lost already.
                keys.reset()
                encryptEntry(accountId, secret)
            }
        }
        EncryptedSecret(accountId, entry)
    } catch (e: Exception) {
        throw CredentialsNotSavedException(e.javaClass.simpleName)
    }

    /** Throws [CredentialsNotSavedException]; an older secret is kept then. */
    @Synchronized
    fun save(secret: EncryptedSecret) {
        if (!edit { putString(secret.accountId, secret.entry) }) {
            throw CredentialsNotSavedException("not written")
        }
    }

    /**
     * Null if there is no usable secret: the user must sign in again. Throws
     * [CredentialsUnavailableException] if it may work later.
     */
    @Synchronized
    fun load(accountId: String): String? {
        val entry = storedEntry(accountId) ?: return null
        return try {
            twice { decrypt(accountId, entry) }
        } catch (e: Exception) {
            val reason = e.javaClass.simpleName
            if (e !is AEADBadTagException && !e.meansKeyIsGone()) {
                throw CredentialsUnavailableException(reason)
            }
            Log.w(TAG, "Credentials not readable: $reason")
            null
        }
    }

    /** Null if there is none or it is damaged. */
    private fun storedEntry(accountId: String): ByteArray? = try {
        prefs.getString(accountId, null)?.let { Base64.getDecoder().decode(it) }
            ?.takeIf { it.size >= 1 + IV_BYTES + TAG_BITS / 8 && it[0] == FORMAT_VERSION }
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: ClassCastException) {
        null
    }

    /** Throws [CredentialsNotSavedException]. */
    @Synchronized
    fun delete(accountId: String) {
        if (!edit { remove(accountId) }) throw CredentialsNotSavedException("not written")
    }

    /** The Keystore may be busy for a moment. */
    private fun <T> twice(action: () -> T): T = try {
        action()
    } catch (_: Exception) {
        action()
    }

    /** Only this type is certain; its parents also stand for passing trouble. */
    private fun Exception.meansKeyIsGone() =
        generateSequence<Throwable>(this) { it.cause }.take(10)
            .any { it is KeyPermanentlyInvalidatedException }

    private fun encryptEntry(accountId: String, secret: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // Without an IV from us, the cipher makes a new random one each time.
        cipher.init(Cipher.ENCRYPT_MODE, keys.getOrCreate())
        cipher.updateAAD(accountId.toByteArray())
        val encrypted = cipher.doFinal(secret.toByteArray())
        check(cipher.iv.size == IV_BYTES)
        return Base64.getEncoder().encodeToString(byteArrayOf(FORMAT_VERSION) + cipher.iv + encrypted)
    }

    /** Null without a key. */
    private fun decrypt(accountId: String, entry: ByteArray): String? {
        val key = keys.existing() ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, entry, 1, IV_BYTES))
        // Fails for an entry that was copied from another account.
        cipher.updateAAD(accountId.toByteArray())
        val start = 1 + IV_BYTES
        return String(cipher.doFinal(entry, start, entry.size - start))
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
