package com.prudii.mail.mail.pop3

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailboxSyncer
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.SyncEvents
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.Pop3MailEntity
import com.prudii.mail.data.db.Pop3State as RowState
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.reportTrouble
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/** The first fetch and every "load older" take this many mails. */
private const val BATCH = 200
private const val MAX_MAIL_BYTES = 100L * 1024 * 1024
private const val INTERVAL_MINUTES = 5
private val HELD = setOf(RowState.STORED, RowState.DELETED, RowState.TOO_LARGE)

/**
 * Fetches a POP3 account into the three folders on the device. Never holds a lock itself. Nothing here deletes on the
 * server. Errors carry no server text and no mail data.
 *
 * Every mail the server lists has a row in `pop3_mails`: OPEN (to fetch), OLDER (known, not asked for yet), then STORED
 * or TOO_LARGE. A run that ends early finds the OPEN rows again.
 */
class Pop3Syncer(
    private val client: Pop3Client,
    private val configs: Pop3ConfigLookup,
    private val states: Pop3StateStore,
    private val pop3: Pop3Store,
    private val db: AppDatabase,
    private val events: SyncEvents,
    private val clock: () -> Long,
    private val onTrouble: (ConnectionTrouble) -> Unit,
) : MailboxSyncer {
    /** [loaded]: how many OLDER mails this run took in. */
    private class Outcome(val result: SyncResult, val loaded: Int = 0)

    override suspend fun sync(accountId: String): SyncResult = run(accountId, false).result

    /** The three folders only exist here: opening one needs no more than a normal run. */
    override suspend fun syncFolder(accountId: String, folderId: Long): SyncResult = sync(accountId)

    override suspend fun loadOlder(accountId: String, folderId: Long): OlderResult {
        val folder = db.folderDao().folder(folderId)?.takeIf { it.accountId == accountId } ?: return OlderResult.FAILED
        if (folder.role != FolderRole.INBOX) return OlderResult.NONE_LEFT
        if (db.pop3MailDao().count(accountId, RowState.OLDER) == 0) return OlderResult.NONE_LEFT
        val outcome = run(accountId, true)
        return when (outcome.result) {
            is SyncResult.Ok -> if (outcome.loaded > 0) OlderResult.LOADED else OlderResult.NONE_LEFT
            SyncResult.NeedsLogin -> OlderResult.NEEDS_LOGIN
            else -> OlderResult.FAILED
        }
    }

    private suspend fun run(accountId: String, older: Boolean): Outcome {
        val config = configs.config(accountId) ?: return Outcome(SyncResult.Failed)
        val state = states.load(accountId)
        val now = clock()
        // Before waitSetAt the clock was moved back, so the wait means nothing any more.
        if (now >= state.waitSetAt && state.notBefore - now in 1..MAX_WAIT_MILLIS) {
            return Outcome(SyncResult.RetryLater(state.notBefore))
        }
        if (older && db.pop3MailDao().count(accountId, RowState.OLDER) == 0) return Outcome(SyncResult.Ok(0))
        // LOGIN-DELAY runs from one login to the next, not from the end of a session.
        val job = Job(accountId, older, state, clock())
        return try {
            when (val done = client.session(config, job::work)) {
                is Pop3Outcome.Done -> done.value
                is Pop3Outcome.Stopped -> when (done.why) {
                    Pop3Listing.NeedsLogin -> Outcome(SyncResult.NeedsLogin)
                    else -> Outcome(backOff(accountId, state))
                }
            }
        } catch (e: Pop3UnavailableException) {
            // A full disk or a broken file reaches here as the failure of the call that was writing.
            if (!job.local) {
                reportTrouble(e.trouble)
                onTrouble(e.trouble)
            }
            Outcome(SyncResult.Failed)
        } catch (_: IOException) {
            // The source file could not be written.
            Outcome(SyncResult.Failed)
        } catch (_: SQLiteException) {
            // A full disk: the rows that wait stay OPEN, the next run fetches them.
            Outcome(SyncResult.Failed)
        }
    }

    private suspend fun backOff(accountId: String, state: Pop3State): SyncResult {
        val failures = state.failures + 1
        val now = clock()
        val notBefore = now + pop3BackoffMinutes(INTERVAL_MINUTES, failures) * 60_000L
        states.save(accountId, state.copy(failures = failures, notBefore = notBefore, waitSetAt = now))
        return SyncResult.RetryLater(notBefore)
    }

    private inner class Job(
        private val accountId: String,
        private val older: Boolean,
        private val state: Pop3State,
        private val startedAt: Long,
    ) {
        /** The failure was on this device, not on the line. */
        var local = false
            private set
        private val dao = db.pop3MailDao()
        private var over = false

        suspend fun work(session: Pop3Session): Outcome {
            saveWait(session.loginDelaySeconds)
            val folders = pop3.folders(accountId)
            val inbox = folders.getValue(FolderRole.INBOX)
            val numbers = session.items.associate { it.uidl to it.number }
            val rows = dao.forAccount(accountId)
            val first = inbox.syncedUpTo == null && rows.isEmpty()

            // What the server no longer lists and was never fetched cannot be fetched any more.
            rows.filter { it.uidl != null && it.uidl !in numbers && it.state in setOf(RowState.OPEN, RowState.OLDER) }
                .forEach { dao.delete(it.id) }
            val known = rows.mapNotNull { row -> row.uidl?.let { it to row } }.toMap().filterKeys { it in numbers }
            val fresh = session.items.filter { it.uidl !in known }

            // Nothing known is left on the server: it was renumbered, or the user changed server.
            val candidates = rows.filter { it.state in HELD && (it.uidl == null || it.uidl !in numbers) }
            val reset = known.isEmpty() && fresh.isNotEmpty() && candidates.isNotEmpty()
            if (reset) events.record(AccountKind.POP3, "uidl-reset")
            val matched = if (reset) rematch(session, fresh, candidates) else emptyMap()
            if (over) return Outcome(SyncResult.Failed)

            register(fresh.filter { it.number !in matched }, matched.keys.maxOrNull(), first || (reset && matched.isEmpty()), reset)
            var loaded = 0
            if (older) {
                val oldest = dao.forAccount(accountId).filter { it.state == RowState.OLDER && it.uidl in numbers }
                    .sortedByDescending { numbers.getValue(it.uidl!!) }.take(BATCH)
                oldest.forEach { dao.update(it.copy(state = RowState.OPEN)) }
                loaded = oldest.size
            }

            val failed = fetchOpen(session, numbers, inbox.id)
            if (failed) return Outcome(SyncResult.Failed)
            val counted = lastCounted
            finish(folders.values.map { it.id }, inbox.id)
            return Outcome(SyncResult.Ok(counted), loaded)
        }

        private var lastCounted = 0

        private suspend fun saveWait(delaySeconds: Int?) {
            val delayMillis = ((delaySeconds ?: 0) * 1_000L).coerceIn(0, MAX_WAIT_MILLIS)
            states.save(
                accountId,
                if (delayMillis > 0) {
                    state.copy(failures = 0, notBefore = startedAt + delayMillis - LOGIN_DELAY_SLACK_MILLIS, waitSetAt = startedAt)
                } else {
                    state.copy(failures = 0, notBefore = 0, waitSetAt = 0)
                },
            )
        }

        /**
         * Gives every stored mail without a UIDL the new one of its twin on the server: by Message-ID and date, and where
         * those do not decide by the sha256 of the source. Returns the mail numbers that were matched.
         */
        private suspend fun rematch(session: Pop3Session, fresh: List<Pop3Item>, rows: List<Pop3MailEntity>): Map<Int, Long> {
            val candidates = rows.map { MatchCandidate(it.id, it.messageId, it.date, it.sha256) }
            val sizes = session.sizes()
            val claimed = HashSet<Long>()
            val matched = HashMap<Int, Long>()
            for (item in fresh.sortedByDescending { it.number }) {
                // Every stored mail has found its twin: the rest is not known here.
                if (claimed.size >= candidates.size) break
                if ((sizes[item.number] ?: 0) > MAX_MAIL_BYTES) continue
                val headers = session.headers(item.number)
                var download: StoredFile? = null
                var parsed = headers?.let(::parseHeaders)
                if (parsed == null) {
                    // No TOP: the whole mail tells.
                    download = download(session, item.number) ?: return matched
                    parsed = parseSource(download)
                }
                var key: Long? = null
                when (val m = matchHeaders(parsed.first, parsed.second, candidates, claimed)) {
                    is HeaderMatch.One -> key = m.key
                    HeaderMatch.NeedsSource -> {
                        download = download ?: download(session, item.number) ?: return matched
                        key = matchSource(download.sha256, candidates, claimed)
                    }
                    HeaderMatch.None -> Unit
                }
                download?.let { pop3.files.delete(accountId, it.name) }
                if (key != null) {
                    claimed += key
                    matched[item.number] = key
                    val row = rows.first { it.id == key }
                    dao.update(row.copy(uidl = item.uidl, matched = true))
                }
            }
            return matched
        }

        /** Rows for what is new; the first fetch, and mails below the matched ones, ask for no notification. */
        private suspend fun register(fresh: List<Pop3Item>, newestMatched: Int?, quietAll: Boolean, reset: Boolean) {
            if (fresh.isEmpty()) return
            val sorted = fresh.sortedByDescending { it.number }
            db.withTransaction {
                sorted.forEachIndexed { index, item ->
                    val open = when {
                        quietAll -> index < BATCH
                        reset -> newestMatched == null || item.number > newestMatched
                        else -> true
                    }
                    val quiet = quietAll || (reset && !open)
                    dao.insert(
                        Pop3MailEntity(
                            accountId = accountId, uidl = item.uidl, mailId = null, messageId = null, date = null, source = null,
                            sha256 = null, state = if (open) RowState.OPEN else RowState.OLDER, quiet = quiet, matched = false,
                            fetchedAt = null,
                        ),
                    )
                }
            }
        }

        /** True if the run must end as failed. */
        private suspend fun fetchOpen(session: Pop3Session, numbers: Map<String, Int>, inboxId: Long): Boolean {
            val open = dao.forAccount(accountId).filter { it.state == RowState.OPEN && it.uidl in numbers }
                .sortedByDescending { numbers.getValue(it.uidl!!) }
            lastCounted = 0
            if (open.isEmpty()) return false
            val sizes = session.sizes()
            for (row in open) {
                val number = numbers.getValue(row.uidl!!)
                val saved = if ((sizes[number] ?: 0) > MAX_MAIL_BYTES) saveTooLarge(session, row, number) else saveMail(session, row, number)
                if (!saved) return true
                if (!row.quiet) lastCounted++
                markProgress(inboxId)
            }
            return false
        }

        private suspend fun saveMail(session: Pop3Session, row: Pop3MailEntity, number: Int): Boolean {
            val stored = try {
                download(session, number)
            } catch (e: Pop3UnavailableException) {
                throw e
            } catch (_: IOException) {
                local = true
                return false
            } ?: return false
            // The row is read again: only an OPEN one is saved, or a source file and a second mail would stay.
            val current = dao.byUidl(accountId, row.uidl!!)?.takeIf { it.state == RowState.OPEN } ?: return true
            val mail = parseRawMail(pop3.files.file(accountId, stored.name), stored.name.removeSuffix(".eml"), clock())
            pop3.save(current, stored, mail)
            return true
        }

        private suspend fun saveTooLarge(session: Pop3Session, row: Pop3MailEntity, number: Int): Boolean {
            val headers = session.headers(number) ?: ByteArray(0)
            val uuid = UUID.randomUUID().toString()
            val stored = try {
                pop3.files.write(accountId, "$uuid.eml") { it.write(headers) }
            } catch (e: Pop3UnavailableException) {
                throw e
            } catch (_: IOException) {
                local = true
                return false
            }
            val current = dao.byUidl(accountId, row.uidl!!)?.takeIf { it.state == RowState.OPEN } ?: return true
            pop3.save(current, stored, parseRawMail(pop3.files.file(accountId, stored.name), uuid, clock()), RowState.TOO_LARGE)
            events.record(AccountKind.POP3, "too-large")
            return true
        }

        /** Writes one mail into a new source file; null if it is larger than allowed (the session is over then). */
        private suspend fun download(session: Pop3Session, number: Int): StoredFile? {
            val name = "${UUID.randomUUID()}.eml"
            var complete = false
            val stored = pop3.files.write(accountId, name) { out ->
                complete = session.retrieve(number, LocalWatch(out), MAX_MAIL_BYTES)
            }
            if (!complete) {
                pop3.files.delete(accountId, name)
                over = true
                return null
            }
            return stored
        }

        /** A write error of the file is not trouble of the server, even if the call reports it as that. */
        private inner class LocalWatch(private val out: OutputStream) : OutputStream() {
            override fun write(b: Int) = guard { out.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) = guard { out.write(b, off, len) }
            override fun flush() = guard { out.flush() }

            private inline fun guard(block: () -> Unit) {
                try {
                    block()
                } catch (e: IOException) {
                    local = true
                    throw e
                }
            }
        }

        /** After the first stored mail the folder is no longer "loading"; the first round is open until the run ends. */
        private suspend fun markProgress(inboxId: Long) {
            val inbox = db.folderDao().folder(inboxId) ?: return
            if (inbox.syncedUpTo != null) return
            db.folderDao().updateCursors(
                inbox.id, inbox.uidValidity, 1, 1, inbox.serverUidNext, inbox.serverMessages, inbox.flagsCheckedAt, inbox.syncedAt,
            )
        }

        private suspend fun finish(folderIds: List<Long>, inboxId: Long) {
            val now = clock()
            val rows = dao.forAccount(accountId)
            val olderLeft = rows.any { it.state == RowState.OLDER }
            for (id in folderIds) {
                val folder = db.folderDao().folder(id) ?: continue
                val messages = if (id == inboxId && olderLeft) Int.MAX_VALUE else 0
                db.folderDao().updateCursors(
                    id, folder.uidValidity, 1, 0, folder.serverUidNext, messages, folder.flagsCheckedAt, now,
                )
            }
            pop3.files.sweep(accountId, rows.mapNotNullTo(HashSet()) { it.source }, now)
        }

        private fun parseHeaders(bytes: ByteArray): Pair<String?, Long> {
            val file = File.createTempFile("pop3-headers", ".eml")
            try {
                file.writeBytes(bytes)
                val mail = parseRawMail(file, "x", clock())
                return mail.messageId to mail.receivedAt
            } finally {
                file.delete()
            }
        }

        private fun parseSource(stored: StoredFile): Pair<String?, Long> {
            val mail = parseRawMail(pop3.files.file(accountId, stored.name), "x", clock())
            return mail.messageId to mail.receivedAt
        }
    }
}
