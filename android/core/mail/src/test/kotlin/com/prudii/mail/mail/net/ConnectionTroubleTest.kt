package com.prudii.mail.mail.net

import java.net.SocketTimeoutException
import org.eclipse.angus.mail.iap.ConnectionException
import org.eclipse.angus.mail.iap.Response
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionTroubleTest {
    @Test
    fun aDroppedConnectionInsideACommandIsUnreachable() {
        val dropped = ConnectionException(null, Response.byeResponse(SocketTimeoutException()))
        assertEquals(ConnectionTrouble.UNREACHABLE, dropped.trouble())
    }

    @Test
    fun aByeFromTheServerIsAServerTrouble() {
        val bye = ConnectionException(null, Response("* BYE", false))
        assertEquals(ConnectionTrouble.SERVER, bye.trouble())
    }
}
