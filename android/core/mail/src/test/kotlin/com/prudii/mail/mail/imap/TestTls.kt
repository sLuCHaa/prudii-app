package com.prudii.mail.mail.imap

import com.icegreen.greenmail.util.DummySSLServerSocketFactory
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

/** A fresh certificate for "localhost" only, so nothing secret has to lie in the repository. */
internal object TestTls {
    private const val PASSWORD = "test-only"

    private val context: SSLContext

    init {
        val directory = Files.createTempDirectory("prudii-tls").toFile().apply { deleteOnExit() }
        val log = File(directory, "log").apply { deleteOnExit() }
        val file = File(directory, "test.p12").apply { deleteOnExit() }
        val keytool = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/keytool").path,
            "-genkeypair", "-alias", "test", "-keyalg", "RSA", "-keysize", "2048",
            "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-validity", "2",
            "-storetype", "PKCS12", "-keystore", file.path, "-storepass", PASSWORD,
        ).redirectErrorStream(true).redirectOutput(log).start()
        check(keytool.waitFor(60, TimeUnit.SECONDS) && keytool.exitValue() == 0) { "keytool failed" }

        System.setProperty(DummySSLServerSocketFactory.GREENMAIL_KEYSTORE_FILE_PROPERTY, file.path)
        System.setProperty(DummySSLServerSocketFactory.GREENMAIL_KEYSTORE_PASSWORD_PROPERTY, PASSWORD)

        val keys = KeyStore.getInstance("PKCS12")
        file.inputStream().use { keys.load(it, PASSWORD.toCharArray()) }
        val trusted = KeyStore.getInstance("PKCS12")
        trusted.load(null, null)
        trusted.setCertificateEntry("test", keys.getCertificate("test"))
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keyManagers.init(keys, PASSWORD.toCharArray())
        val trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trustManagers.init(trusted)
        context = SSLContext.getInstance("TLS")
        context.init(keyManagers.keyManagers, trustManagers.trustManagers, null)
    }

    val clientSockets: SSLSocketFactory get() = context.socketFactory

    /** The server side of a STARTTLS upgrade. */
    fun upgrade(socket: Socket): SSLSocket =
        (context.socketFactory.createSocket(socket, null, socket.port, true) as SSLSocket)
            .apply { useClientMode = false }

    fun serverSocket(): ServerSocket = context.serverSocketFactory.createServerSocket(0)
}
