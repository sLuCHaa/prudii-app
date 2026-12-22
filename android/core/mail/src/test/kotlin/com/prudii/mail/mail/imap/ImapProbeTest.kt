package com.prudii.mail.mail.imap

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.SyncResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ImapProbeTest {
    private val config = ImapConfig("localhost", 993, "user", ImapAuth.Password("secret"))
    private var answer: () -> FolderState = { FolderState(1, 10, 5) }
    private val client = object : ImapClient {
        override suspend fun inboxState(config: ImapConfig) = answer()
        override fun idle(config: ImapConfig, refreshMillis: () -> Long, renew: Flow<Unit>) =
            emptyFlow<IdleEvent>()
    }

    // A new store each time stands for a new process.
    private val store get() = PrefsImapStateStore(ApplicationProvider.getApplicationContext<Context>())
    private val probe get() = ImapProbe(client, { if (it == "a") config else null }, store)

    @Test
    fun firstRunOnlyStoresTheState() = runTest {
        assertEquals(SyncResult.Ok(0), probe.sync("a"))
        assertEquals(FolderState(1, 10, 5), store.load("a"))
    }

    @Test
    fun newMailsAreCountedOnce() = runTest {
        probe.sync("a")
        answer = { FolderState(1, 13, 2) }
        assertEquals(SyncResult.Ok(3), probe.sync("a"))
        assertEquals(SyncResult.Ok(0), probe.sync("a"))
    }

    @Test
    fun newUidValidityCountsNothing() = runTest {
        probe.sync("a")
        answer = { FolderState(2, 40, 5) }
        assertEquals(SyncResult.Ok(0), probe.sync("a"))
        assertEquals(FolderState(2, 40, 5), store.load("a"))
    }

    @Test
    fun failuresKeepTheState() = runTest {
        probe.sync("a")
        answer = { throw ImapUnavailableException("offline") }
        assertEquals(SyncResult.Failed, probe.sync("a"))
        answer = { throw ImapLoginException() }
        assertEquals(SyncResult.NeedsLogin, probe.sync("a"))
        assertEquals(FolderState(1, 10, 5), store.load("a"))
        assertEquals(SyncResult.Failed, probe.sync("unknown"))
    }

    @Test
    fun deletedAccountIsForgotten() = runTest {
        probe.sync("a")
        store.forget("a")
        assertNull(store.load("a"))
    }
}
