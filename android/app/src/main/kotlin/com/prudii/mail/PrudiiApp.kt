package com.prudii.mail

import com.prudii.mail.proto.*
import android.app.Application
import com.prudii.mail.mail.graph.OkHttpGraphClient
import com.prudii.mail.sync.SyncCore
import com.prudii.mail.sync.SyncCoreProvider
import kotlinx.coroutines.runBlocking

open class PrudiiApp : Application(), SyncCoreProvider {
    lateinit var sync: AppSync
        private set

    override val syncCore: SyncCore get() = sync.core

    protected open fun createSync(): AppSync {
        val local = localGraph() ?: return AppSync(this)
        return AppSync(
            this,
            microsoftApi = local.auth,
            graph = OkHttpGraphClient(System::currentTimeMillis, local.baseUrl),
        )
    }

    override fun onCreate() {
        super.onCreate()
        sync = createSync()
        // Before the first fetch: an adding or deleting that a stop interrupted is finished first.
        runBlocking { sync.finishLeftovers() }
        // Blocks for a few small files: an alarm that started this process fetches right after
        // onCreate, and then the gap would be gone.
        runBlocking { sync.noticePause() }
        sync.reschedule()
    }
}
