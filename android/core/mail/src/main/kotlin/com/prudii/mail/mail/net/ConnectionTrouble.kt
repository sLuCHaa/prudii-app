package com.prudii.mail.mail.net

import java.io.IOException
import javax.net.ssl.SSLException
import org.eclipse.angus.mail.iap.ConnectionException

/** Why a server could not be used, in terms the user can act on. */
enum class ConnectionTrouble {
    /** The server refused STARTTLS; nothing secret was sent. */
    NO_ENCRYPTION,

    /** TLS failed: a bad certificate, a wrong host name, or a port without TLS. */
    INSECURE,

    /** No network, unknown host, closed port or no answer. */
    UNREACHABLE,

    /** The server answered, but not in a usable way. */
    SERVER,
}

internal fun Exception.trouble(): ConnectionTrouble = when (this) {
    // Angus wraps a read or write failure in a ConnectionException with a synthetic BYE; a BYE from the server has none.
    is ConnectionException -> response?.takeIf { it.isSynthetic }?.exception?.trouble() ?: ConnectionTrouble.SERVER
    is SSLException -> ConnectionTrouble.INSECURE
    is IOException -> ConnectionTrouble.UNREACHABLE
    else -> ConnectionTrouble.SERVER
}
