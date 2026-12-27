package com.prudii.mail.inbox

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.RemoteFolder
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.SidebarOrder
import com.prudii.mail.data.withShown
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpState
import com.prudii.mail.data.db.OpType
import com.prudii.mail.data.db.PendingOpEntity
import com.prudii.mail.sync.MailActions
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Executor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal val ZONE: ZoneId = ZoneId.of("Europe/Berlin")

internal fun at(text: String) = LocalDateTime.parse(text).atZone(ZONE).toInstant().toEpochMilli()

internal val NOW = at("2027-01-15T14:45")
internal val SYNCED = at("2027-01-15T14:32")

/** Queries run on the calling thread, so that a test sees the result of a call when it returns. */
internal fun testDatabase(): AppDatabase =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryCoroutineContext(Executor { it.run() }.asCoroutineDispatcher())
        .build()

internal fun testActions(db: AppDatabase) = MailActions(db, { NOW }, { _, _ -> })

internal class FakeHost : InboxHost {
    override val states = MutableStateFlow(HostState(true, emptySet(), emptyMap(), null))
    val calls = mutableListOf<String>()
    override val firstFetches = MutableStateFlow<List<FirstFetch>>(emptyList())

    override fun fetch(accountId: String) {
        calls += "fetch $accountId"
    }

    /** What [loadOlder] says; not completed means it is still loading. */
    var older = CompletableDeferred(OlderResult.LOADED)
    var opened = CompletableDeferred(Unit)

    fun change(how: (HostState) -> HostState) = states.update(how)

    override fun fetchAll() {
        calls += "fetchAll"
    }

    override fun signInAgain(accountId: String) {
        calls += "signInAgain $accountId"
    }

    override fun fixPause() {
        calls += "fixPause"
    }

    override fun openAccounts() {
        calls += "openAccounts"
    }

    override fun openOutbox() {
        calls += "openOutbox"
    }

    override fun openDrafts() {
        calls += "openDrafts"
    }

    override fun openSettings() {
        calls += "openSettings"
    }

    override fun laterUpdate() {
        calls += "laterUpdate"
        // As the app does: this version is put off, so the state loses it.
        change { it.copy(update = null) }
    }

    override fun openUpdates() {
        calls += "openUpdates"
    }

    /** Whether [states] get the new order; without it the source stays as it was. */
    var keepsOrder = true

    override fun setFolderOrder(shown: List<FolderRole>) {
        calls += "folders ${shown.joinToString()}"
        if (keepsOrder) change { it.copy(order = it.order.copy(folders = it.order.folders.withShown(shown))) }
    }

    override fun setOwnFolders(accountId: String, shown: List<String>) {
        calls += "own $accountId ${shown.joinToString()}"
        if (keepsOrder) change { it.copy(order = it.order.copy(own = it.order.own + (accountId to shown))) }
    }

    override fun setAccountOrder(ids: List<String>) {
        calls += "accounts ${ids.joinToString()}"
    }

    override fun resetOrder() {
        calls += "reset"
        change { it.copy(order = SidebarOrder(), accountsArranged = false) }
    }

    override suspend fun openFolder(folderId: Long) {
        calls += "openFolder $folderId"
        opened.await()
    }

    /** Kept apart from [calls]: every view model of an inbox scope asks for this when it starts. */
    val allOpened = mutableListOf<FolderRole>()
    var openedAll = CompletableDeferred(Unit)

    override suspend fun openAll(role: FolderRole) {
        allOpened += role
        openedAll.await()
    }

    override suspend fun loadOlder(scope: MailScope): OlderResult {
        calls += "loadOlder"
        return older.await()
    }
}

/** Fills the database the way a fetch does. */
internal class TestMailbox(private val db: AppDatabase) {
    private val store = MailStore(db)
    private var uid = 0L

    suspend fun account(id: String, name: String = id, kind: AccountKind = AccountKind.IMAP, color: Long = 0xFF3B82F6) =
        db.accountDao().insertAccount(AccountEntity(id, kind, name, color.toInt(), 0))

    suspend fun folder(
        accountId: String,
        syncedAt: Long? = SYNCED,
        role: FolderRole = FolderRole.INBOX,
        path: String = "INBOX",
        onServer: Int? = null,
    ): FolderEntity {
        val known = db.folderDao().folders(accountId).map { RemoteFolder(it.path, it.name, it.role, it.selectable) }
        store.putFolders(accountId, known + RemoteFolder(path, path, role, true))
        return synced(accountId, syncedAt, path, onServer)
    }

    /** [onServer]: how many mails the server has; null if that is not known. */
    suspend fun synced(accountId: String, syncedAt: Long?, path: String = "INBOX", onServer: Int? = null): FolderEntity {
        val folder = db.folderDao().folders(accountId).first { it.path == path }
        db.folderDao().updateCursors(folder.id, 1, syncedAt, 0, null, onServer, null, syncedAt)
        return folder.copy(syncedAt = syncedAt, serverMessages = onServer)
    }

    suspend fun mail(
        folder: FolderEntity,
        subject: String,
        at: Long = NOW - (uid + 1) * 60_000,
        from: String = "Mara Klein",
        read: Boolean = false,
        starred: Boolean = false,
        attachment: Boolean = false,
        text: String = "Kurz vorab",
        to: String = "me@example.org",
    ): Long {
        uid++
        val attachments = if (attachment) listOf(AttachmentInfo("plan.pdf", 1000)) else emptyList()
        val address = from.lowercase().replace(' ', '.') + "@example.org"
        val mail = NewMail(
            uid.toString(), "m$uid", null, subject, from, address, to, at, MailFlags(read, starred),
            attachments, text, null,
        )
        return store.putPage(folder, listOf(mail)).single()
    }

    suspend fun markRead(mailId: Long) = db.mailDao().setFlags(mailId, true, false)

    /** Deleted on another device. */
    suspend fun remove(mailId: Long) = db.mailDao().delete(mailId)

    suspend fun readOps(mailId: Long): List<PendingOpEntity> = db.pendingOpDao().forMail(mailId).filter { it.type == OpType.READ }

    /** The action is on its way and cannot be taken back. */
    suspend fun sent(mailId: Long) = db.pendingOpDao().run { forMail(mailId).forEach { markStarted(it.id, it.revision) } }

    /** The server has moved the mail: action and row are gone. */
    suspend fun arrived(mailId: Long) {
        db.pendingOpDao().deleteForMail(mailId)
        remove(mailId)
    }

    suspend fun ops(mailId: Long): List<Pair<OpType, Boolean?>> = db.pendingOpDao().forMail(mailId).map { it.type to it.value }

    suspend fun failedOp(
        accountId: String,
        mailId: Long,
        type: OpType = OpType.READ,
        value: Boolean? = if (type == OpType.READ || type == OpType.STAR) true else null,
        target: FolderEntity? = null,
        reason: OpReason = OpReason.REFUSED,
    ) = db.pendingOpDao().insert(
        PendingOpEntity(
            accountId = accountId, mailId = mailId, type = type, value = value, targetFolderId = target?.id, revision = 1,
            started = true, attempts = 1, state = OpState.FAILED, reason = reason, notBefore = 0, createdAt = 0,
        ),
    )
}
