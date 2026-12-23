package com.prudii.mail.proto

import com.prudii.mail.account.*
import com.prudii.mail.*
import android.security.keystore.KeyGenParameterSpec
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.ProviderException
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

private const val NAME = "AndroidKeyStore"

/** Stands in for the provider that only exists on a device, so that the real wiring can run. */
object FakeAndroidKeyStore {
    internal val keys = mutableMapOf<String, SecretKey>()

    /** The Keystore answers nothing. */
    var broken = false

    fun install() {
        broken = false
        keys.clear()
        Security.removeProvider(NAME)
        Security.addProvider(FakeProvider())
    }

    fun loseKeys() = keys.clear()
}

private class FakeProvider : Provider(NAME, 1.0, "test") {
    init {
        put("KeyStore.$NAME", FakeKeyStoreSpi::class.java.name)
        put("KeyGenerator.AES", FakeKeyGeneratorSpi::class.java.name)
    }
}

class FakeKeyGeneratorSpi : KeyGeneratorSpi() {
    private lateinit var spec: KeyGenParameterSpec

    override fun engineInit(params: AlgorithmParameterSpec, random: SecureRandom?) {
        spec = params as KeyGenParameterSpec
    }

    override fun engineInit(random: SecureRandom?) = error("not used")
    override fun engineInit(keysize: Int, random: SecureRandom?) = error("not used")

    override fun engineGenerateKey(): SecretKey {
        val bytes = ByteArray(spec.keySize / 8).also { SecureRandom().nextBytes(it) }
        return SecretKeySpec(bytes, "AES").also { FakeAndroidKeyStore.keys[spec.keystoreAlias] = it }
    }
}

class FakeKeyStoreSpi : KeyStoreSpi() {
    private val keys get() = FakeAndroidKeyStore.keys

    override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
    override fun engineGetKey(alias: String, password: CharArray?): Key? {
        if (FakeAndroidKeyStore.broken) throw ProviderException("broken")
        return keys[alias]
    }
    override fun engineContainsAlias(alias: String) = alias in keys
    override fun engineIsKeyEntry(alias: String) = alias in keys
    override fun engineIsCertificateEntry(alias: String) = false
    override fun engineSize() = keys.size
    override fun engineAliases() = Collections.enumeration(keys.keys)
    override fun engineDeleteEntry(alias: String) {
        keys -= alias
    }

    override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
    override fun engineGetCertificate(alias: String): Certificate? = null
    override fun engineGetCreationDate(alias: String): Date? = null
    override fun engineGetCertificateAlias(cert: Certificate): String? = null
    override fun engineStore(stream: OutputStream?, password: CharArray?) = error("not used")
    override fun engineSetKeyEntry(
        alias: String, key: Key, password: CharArray?, chain: Array<out Certificate>?,
    ) = error("not used")
    override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<out Certificate>?) =
        error("not used")
    override fun engineSetCertificateEntry(alias: String, cert: Certificate) = error("not used")
}
