package com.prudii.mail

import android.app.Application
import com.prudii.mail.mail.graph.OkHttpGraphClient
import com.prudii.mail.proto.ProtoSync
import com.prudii.mail.sync.SyncCore
import com.prudii.mail.sync.SyncCoreProvider
import kotlinx.coroutines.runBlocking

open class PrudiiApp : Application(), SyncCoreProvider {
    lateinit var sync: ProtoSync
        private set

    override val syncCore: SyncCore get() = sync.core

    protected open fun createSync(): ProtoSync {
        val local = localGraph() ?: return ProtoSync(this)
        return ProtoSync(
            this,
            microsoftApi = local.auth,
            graph = OkHttpGraphClient(System::currentTimeMillis, local.baseUrl),
        )
    }

    override fun onCreate() {
        super.onCreate()
        sync = createSync()
        // Blocks for a few small files: an alarm that started this process fetches right after
        // onCreate, and then the gap would be gone.
        runBlocking { sync.noticePause() }
        sync.reschedule()
    }
}
