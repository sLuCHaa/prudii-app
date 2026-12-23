package com.prudii.mail.mail.net

import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/** Outlives its caller, so that a blocked call never holds up a cancelled coroutine. */
private val blockingCalls = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** One TCP connection, optionally with TLS on top. Cancelling [blocking] closes it at once. */
internal class CancellableSocket(
    private val tls: SSLSocketFactory,
    private val connectMillis: Int,
    private val readMillis: Int,
) : AutoCloseable {
    private val lock = Any()

    // Both guarded by lock.
    private var closed = false
    private var tcpSocket: Socket? = null

    fun connect(host: String, port: Int): Socket {
        val socket = Socket()
        synchronized(lock) {
            if (closed) throw SocketException("closed")
            tcpSocket = socket
        }
        try {
            socket.connect(InetSocketAddress(host, port), connectMillis)
        } catch (_: SocketTimeoutException) {
            // Not to be mistaken for a server that was reached and then fell silent.
            throw ConnectException("connect timed out")
        }
        socket.soTimeout = readMillis
        return socket
    }

    /** TLS over the connected socket; fails unless the certificate is valid for [host]. */
    fun startTls(host: String, port: Int): SSLSocket {
        val socket = synchronized(lock) { tcpSocket }
        val secured = tls.createSocket(socket, host, port, true) as SSLSocket
        // Without this, Java accepts a valid certificate of any other host.
        secured.sslParameters =
            secured.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        secured.soTimeout = readMillis
        secured.startHandshake()
        return secured
    }

    /** The TCP socket, not the TLS one: closing that could wait for a blocked read or write. */
    override fun close() {
        val socket = synchronized(lock) {
            closed = true
            tcpSocket
        }
        try {
            socket?.close()
        } catch (_: IOException) {
        }
    }

    suspend fun <T> blocking(call: () -> T): T {
        val result = blockingCalls.async { call() }
        try {
            return result.await()
        } catch (e: CancellationException) {
            close()
            throw e
        }
    }
}
