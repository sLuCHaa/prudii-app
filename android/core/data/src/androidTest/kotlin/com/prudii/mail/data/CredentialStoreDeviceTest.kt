package com.prudii.mail.data

import android.content.Context
import android.security.keystore.KeyInfo
import androidx.test.core.app.ApplicationProvider
import java.security.KeyStore
import javax.crypto.SecretKeyFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Runs against the real Android Keystore of a device. */
class CredentialStoreDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = CredentialStore(context)
    private val prefs = context.getSharedPreferences("credentials", Context.MODE_PRIVATE)

    @After
    fun cleanUp() {
        prefs.edit().clear().commit()
        KeystoreKeySource().reset()
    }

    @Test
    fun savesAndLoads() {
        store.save("a", "secret")
        assertEquals("secret", CredentialStore(context).load("a"))
        assertFalse(prefs.getString("a", "").orEmpty().contains("secret"))
        prefs.edit().putString("b", prefs.getString("a", null)).commit()
        assertNull(store.load("b"))
    }

    @Test
    fun keyCannotBeExportedAndNeedsNoUnlocking() {
        store.save("a", "secret")
        val key = checkNotNull(KeystoreKeySource().existing())
        assertNull(key.encoded)
        val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
            .getKeySpec(key, KeyInfo::class.java) as KeyInfo
        assertEquals(256, info.keySize)
        assertFalse(info.isUserAuthenticationRequired)
    }

    @Test
    fun deletedKeyMeansLoginNeeded() {
        store.save("a", "secret")
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("prudii-credentials")
        assertNull(store.load("a"))
        store.save("a", "new")
        assertEquals("new", store.load("a"))
    }
}
