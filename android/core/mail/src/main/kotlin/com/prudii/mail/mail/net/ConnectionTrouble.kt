package com.prudii.mail.mail.net

import java.io.IOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import org.eclipse.angus.mail.iap.ConnectionException

/** Why a server could not be used, in terms the user can act on. */
enum class ConnectionTrouble {
    /** The server refused STARTTLS; nothing secret was sent. */
    NO_ENCRYPTION,

    /** TLS failed: a bad certificate, a wrong host name, or a port without TLS. */
    INSECURE,

    /** The server name is unknown: mistyped, or no network name service. */
    HOST_NOT_FOUND,

    /** No network, closed port or no answer. */
    UNREACHABLE,

    /** The server answered, but not in a usable way. */
    SERVER,
}

internal fun Exception.trouble(): ConnectionTrouble = when (this) {
    // Angus wraps a read or write failure in a ConnectionException with a synthetic BYE; a BYE from the server has none.
    is ConnectionException -> response?.takeIf { it.isSynthetic }?.exception?.trouble() ?: ConnectionTrouble.SERVER
    is SSLException -> ConnectionTrouble.INSECURE
    is UnknownHostException -> ConnectionTrouble.HOST_NOT_FOUND
    is IOException -> ConnectionTrouble.UNREACHABLE
    else -> ConnectionTrouble.SERVER
}

/** The regular fetch does not tell an unknown host from an unreachable one; only the check of a new account does. */
fun ConnectionTrouble.forFetch(): ConnectionTrouble =
    if (this == ConnectionTrouble.HOST_NOT_FOUND) ConnectionTrouble.UNREACHABLE else this
