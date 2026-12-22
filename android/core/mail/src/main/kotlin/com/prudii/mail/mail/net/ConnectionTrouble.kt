package com.prudii.mail.mail.net

import java.io.IOException
import javax.net.ssl.SSLException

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

internal fun Exception.trouble() = when (this) {
    is SSLException -> ConnectionTrouble.INSECURE
    is IOException -> ConnectionTrouble.UNREACHABLE
    else -> ConnectionTrouble.SERVER
}
