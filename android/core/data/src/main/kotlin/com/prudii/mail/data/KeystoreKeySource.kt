package com.prudii.mail.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

private const val PROVIDER = "AndroidKeyStore"
private const val ALIAS = "prudii-credentials"

/**
 * An AES-256 key that cannot be exported. It is not bound to unlocking or to a fingerprint,
 * because mail is fetched while the screen is locked.
 */
internal class KeystoreKeySource : SecretKeySource {
    override fun existing(): SecretKey? = keyStore().getKey(ALIAS, null) as? SecretKey

    override fun getOrCreate(): SecretKey = existing() ?: create()

    override fun reset() = keyStore().deleteEntry(ALIAS)

    private fun keyStore() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun create(): SecretKey {
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        val spec = KeyGenParameterSpec.Builder(ALIAS, purposes)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            .apply { init(spec) }
            .generateKey()
    }
}
