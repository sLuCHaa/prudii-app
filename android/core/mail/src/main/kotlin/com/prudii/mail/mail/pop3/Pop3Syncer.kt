package com.prudii.mail.mail.pop3

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.FetchScope
import com.prudii.mail.data.MailboxSyncer
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.SyncEvents
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.Pop3MailEntity
import com.prudii.mail.data.db.Pop3State as RowState
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.forFetch
import com.prudii.mail.mail.net.reportTrouble
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.withContext

/** The first fetch and every "load older" take this many mails. */
private const val BATCH = 200
private const val MAX_MAIL_BYTES = 100L * 1024 * 1024

/** From this many mails on both sides, no known UIDL left means a renumbered mailbox. */
private const val UIDL_RESET_MIN_MESSAGES = 5
/** One run spends at most this long on matching stored mails with new UIDLs; the rest goes on in the next run. */
private const val REMATCH_BUDGET_MILLIS = 60_000L
private const val HEAD_BYTES = 256 * 1024

/** A UIDL that left the server: the row keeps its mail but the number no longer counts as known (the server may reuse it). */
private const val GONE_PREFIX = "\u0001gone:"
private val HELD = setOf(RowState.STORED, RowState.DELETED, RowState.TOO_LARGE)

/**
 * Fetches a POP3 account into the three folders on the device. Never holds a lock itself. The server is changed only at the
 * end of a run, in [Job.deleteOnServer]. Errors carry no server text and no mail data.
 *
 * Every mail the server lists has a row in `pop3_mails`: OPEN (to fetch), OLDER (known, not asked for yet), then STORED
 * or TOO_LARGE. A run that ends early finds the OPEN rows again.
 */
class Pop3Syncer(
    private val client: Pop3Client,
    private val configs: Pop3ConfigLookup,
    private val states: Pop3StateStore,
    private val pop3: Pop3Store,
    private val rules: Pop3RuleLookup,
    private val db: AppDatabase,
    private val events: SyncEvents,
    private val clock: () -> Long,
    private val onTrouble: (ConnectionTrouble) -> Unit,
    /** The sync interval of the account in minutes; a failed login backs off from it. */
    private val intervalMinutes: (String) -> Int = { 5 },
) : MailboxSyncer {
    /** [loaded]: how many OLDER mails this run took in. [deleted]: how many mails the server was told to delete. */
    private class Outcome(val result: SyncResult, val loaded: Int = 0, val deleted: List<String> = emptyList())

    override suspend fun sync(accountId: String, scope: FetchScope): SyncResult = run(accountId, false).result

    /** The three folders only exist here: opening one needs no more than a normal run. */
    override suspend fun syncFolder(accountId: String, folderId: Long): SyncResult = sync(accountId, FetchScope.ALL)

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
                is Pop3Outcome.Done -> done.value.let {
                    // Only now the server has QUIT: before, every DELE could still have been dropped.
                    if (it.deleted.isNotEmpty()) {
                        events.record(AccountKind.POP3, "server-delete")
                        forgetDeleted(accountId, it.deleted)
                    }
                    // "Load older" leaves the count for the next normal run; the marks stay until announced.
                    if (it.result is SyncResult.Ok && !older) Outcome(SyncResult.Ok(pop3.unannouncedCount(accountId)), it.loaded, it.deleted) else it
                }
                is Pop3Outcome.Stopped -> when (done.why) {
                    is Pop3Listing.NeedsLogin -> Outcome(SyncResult.NeedsLogin)
                    else -> Outcome(backOff(accountId, state))
                }
            }
        } catch (e: Pop3UnavailableException) {
            // A full disk or a broken file reaches here as the failure of the call that was writing.
            if (!job.local) {
                reportTrouble(e.trouble.forFetch())
                onTrouble(e.trouble.forFetch())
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

    /** The server dropped these mails: a UIDL it sends later is a new mail, whatever the number. */
    private suspend fun forgetDeleted(accountId: String, uidls: List<String>) {
        db.withTransaction {
            for (uidl in uidls) {
                val row = db.pop3MailDao().byUidl(accountId, uidl) ?: continue
                db.pop3MailDao().update(row.copy(uidl = GONE_PREFIX + row.id))
            }
        }
    }

    private suspend fun backOff(accountId: String, state: Pop3State): SyncResult {
        val failures = state.failures + 1
        val now = clock()
        val notBefore = now + pop3BackoffMinutes(intervalMinutes(accountId), failures) * 60_000L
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

        /** Rows saved in this session: their number is the one just fetched. */
        private val fetched = HashSet<Long>()

        suspend fun work(session: Pop3Session): Outcome {
            saveWait(session.loginDelaySeconds)
            val folders = pop3.folders(accountId)
            val inbox = folders.getValue(FolderRole.INBOX)
            // A UIDL twice on the server would break the unique index: the first number wins.
            val items = session.items.distinctBy { it.uidl }
            val numbers = items.associate { it.uidl to it.number }
            // Copies of sent mails have no UIDL and never will: they are no sign of a changed server.
            val rows = dao.forAccount(accountId).filterNot { it.isSentCopy() }
            val first = inbox.syncedUpTo == null && rows.isEmpty()

            // What the server no longer lists and was never fetched cannot be fetched any more.
            rows.filter { it.uidl != null && it.uidl !in numbers && it.state in setOf(RowState.OPEN, RowState.OLDER) }
                .forEach { dao.delete(it.id) }
            val known = rows.mapNotNull { row -> row.uidl?.let { it to row } }.toMap().filterKeys { it in numbers }
            val fresh = items.filter { it.uidl !in known }

            // Nothing known is left on the server: it was renumbered, or the user changed server. Few mails on a side
            // are no proof of that, as in the probe: they were removed elsewhere and new ones arrived.
            val candidates = rows.filter { it.state in HELD && (it.uidl == null || it.uidl !in numbers) }
            // A row without UIDL is the mark of a server or user change: that needs no minimum of mails.
            val explicitReset = rows.any { it.state in HELD && it.uidl == null }
            // A match cut short by its time budget goes on: what it found is already saved, the rest still has the old UIDL.
            val resuming = state.rematchActive
            val newestBefore = state.rematchNewest?.let { numbers[it] }
            val resetPossible = (known.isEmpty() || resuming) && fresh.isNotEmpty() && candidates.isNotEmpty() &&
                (explicitReset || resuming || minOf(rows.size, items.size) >= UIDL_RESET_MIN_MESSAGES)
            val found = if (resetPossible) rematch(session, fresh, candidates, numbers) else RematchFound(emptyMap(), true)
            val matched = found.matched
            if (over) return Outcome(SyncResult.Failed)
            if (!found.complete) {
                markOpen(folders.values.map { it.id })
                return Outcome(SyncResult.Ok(0))
            }
            // Not one stored mail found again: the server was emptied (delete rules) and these are plain new mails.
            val rematching = resetPossible || resuming
            val reset = rematching && (matched.isNotEmpty() || newestBefore != null)
            if (reset) events.record(AccountKind.POP3, "uidl-reset")

            // Matches and the rows of the rest change together: a run that ends before has done nothing of it.
            db.withTransaction {
                for ((uidlOf, key) in matched.values) {
                    val row = candidates.first { it.id == key }
                    dao.update(row.copy(uidl = uidlOf, matched = true))
                }
                register(
                    fresh.filter { it.number !in matched },
                    listOfNotNull(matched.keys.maxOrNull(), newestBefore).maxOrNull(), first || (explicitReset && !reset), reset,
                    capped = rematching && !reset,
                )
                // What the server does not list any more stops counting as known; what was not matched is no mark any more.
                if (items.isNotEmpty()) {
                    val matchedIds = matched.values.mapTo(HashSet()) { it.second }
                    for (row in rows) {
                        val uidl = row.uidl
                        if (row.id in matchedIds || row.state !in HELD) continue
                        if (uidl != null && (uidl in numbers || uidl.startsWith(GONE_PREFIX))) continue
                        dao.update(row.copy(uidl = GONE_PREFIX + row.id))
                    }
                }
            }
            if (resuming) states.load(accountId).let { states.save(accountId, it.copy(rematchActive = false, rematchNewest = null)) }
            var loaded = 0
            if (older) {
                val oldest = dao.forAccount(accountId).filter { it.state == RowState.OLDER && it.uidl in numbers }
                    .sortedByDescending { numbers.getValue(it.uidl!!) }.take(BATCH)
                oldest.forEach { dao.update(it.copy(state = RowState.OPEN)) }
                loaded = oldest.size
            }

            val failed = fetchOpen(session, numbers, inbox.id)
            if (failed) return Outcome(SyncResult.Failed)
            finish(folders.values.map { it.id }, inbox.id)
            val deleted = if (over) emptyList() else deleteOnServer(session)
            return Outcome(SyncResult.Ok(0), loaded, deleted)
        }

        /**
         * The last step of a run, after every mail of the run is saved. Sends DELE only for what [deletable] lists, and
         * for mails matched again after new UIDLs only if the server still sends the very same bytes. Any error leaves
         * this function by exception: the session ends without QUIT and the server drops all DELE. Returns how many.
         */
        private suspend fun deleteOnServer(session: Pop3Session): List<String> {
            val rule = rules.rule(accountId)
            if (rule.keep == Pop3Keep.KEEP && !rule.withLocal) return emptyList()
            val now = clock()
            val rows = dao.forAccount(accountId)
            val items = session.items
            val first = deletable(rule, items, rows, now) { true }
            if (first.isEmpty()) return emptyList()
            val byUidl = rows.filter { it.uidl != null }.associateBy { it.uidl!! }
            // Source file whole and mail row there: only for what could go, a hash of every file would be too much.
            val intact = HashSet<Long>()
            for (item in first) {
                val row = byUidl.getValue(item.uidl)
                if (row.state == RowState.DELETED) {
                    intact += row.id
                } else if (db.mailDao().byId(row.mailId!!) != null &&
                    withContext(pop3.files.io) { pop3.files.complete(accountId, row.source!!, row.sha256!!) }
                ) {
                    intact += row.id
                }
            }
            val second = deletable(rule, items, rows, now) { it.id in intact }
            val go = ArrayList<Pop3Item>()
            for (item in second) {
                val row = byUidl.getValue(item.uidl)
                // Only a mail fetched just now from this very number is known to be the stored one; every other is compared.
                val proven = row.id in fetched && !row.matched
                if (proven || sameBytes(session, item.number, row.sha256!!)) go += item
                // The server cut the session at the limit: nothing of this run's DELE may count.
                if (over) return emptyList()
            }
            if (go.size < first.size) events.record(AccountKind.POP3, "delete-skipped")
            for (item in go) session.delete(item.number)
            return go.map { it.uidl }
        }

        /** True if mail [number] on the server hashes to [sha256]. */
        private suspend fun sameBytes(session: Pop3Session, number: Int, sha256: String): Boolean {
            val digest = MessageDigest.getInstance("SHA-256")
            val sink = object : OutputStream() {
                override fun write(b: Int) = digest.update(b.toByte())
                override fun write(b: ByteArray, off: Int, len: Int) = digest.update(b, off, len)
            }
            if (!session.retrieve(number, sink, MAX_MAIL_BYTES)) {
                over = true
                return false
            }
            return digest.digest().joinToString("") { "%02x".format(it) } == sha256
        }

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
         * Finds for every stored mail without a UIDL the twin on the server: by Message-ID and date, and where those do
         * not decide by the sha256 of the source. Returns number -> (new UIDL, row id) and writes nothing: the caller
         * does that in one transaction, so a run that ends in the middle leaves no half result.
         */
        private suspend fun rematch(
            session: Pop3Session, fresh: List<Pop3Item>, rows: List<Pop3MailEntity>, numbers: Map<String, Int>,
        ): RematchFound {
            val candidates = rows.map { MatchCandidate(it.id, it.messageId, it.date, it.sha256) }
            val sizes = session.sizes()
            val claimed = HashSet<Long>()
            val matched = HashMap<Int, Pair<String, Long>>()
            val startedMatching = clock()
            var looked = 0
            try {
                for (item in fresh.sortedByDescending { it.number }) {
                    // Every stored mail has found its twin: the rest is not known here.
                    if (claimed.size >= candidates.size) break
                    if (looked > 0 && clock() - startedMatching >= REMATCH_BUDGET_MILLIS) {
                        savePartial(matched, rows, numbers)
                        return RematchFound(matched, false)
                    }
                    looked++
                    if ((sizes[item.number] ?: 0) > MAX_MAIL_BYTES) continue
                    val headers = session.headers(item.number)
                    var download: StoredFile? = null
                    var parsed = headers?.let(::parseHeaders)
                    if (parsed == null) {
                        // No TOP: the whole mail tells.
                        val got = download(session, item.number)
                        if (over) return RematchFound(dropped(got), true)
                        download = got
                        parsed = parseSource(got)
                    }
                    var key: Long? = null
                    when (val m = matchHeaders(parsed.first, parsed.second, candidates, claimed)) {
                        is HeaderMatch.One -> key = m.key
                        HeaderMatch.NeedsSource -> {
                            val got = download ?: download(session, item.number)
                            download = got
                            if (over) return RematchFound(dropped(got), true)
                            key = matchSource(got.sha256, candidates, claimed)
                        }
                        HeaderMatch.None -> Unit
                    }
                    download?.let { pop3.files.delete(accountId, it.name) }
                    if (key != null) {
                        claimed += key
                        matched[item.number] = item.uidl to key
                    }
                }
            } catch (e: Pop3UnavailableException) {
                // The line broke: what was found stays, the next run goes on from there.
                if (matched.isNotEmpty() && !local) savePartial(matched, rows, numbers)
                throw e
            }
            return RematchFound(matched, true)
        }

        /** Saves the twins found so far, so that the next run only looks for the others. */
        private suspend fun savePartial(matched: Map<Int, Pair<String, Long>>, rows: List<Pop3MailEntity>, numbers: Map<String, Int>) {
            val byId = rows.associateBy { it.id }
            db.withTransaction {
                for ((uidl, key) in matched.values) dao.update(byId.getValue(key).copy(uidl = uidl, matched = true))
            }
            val newestNow = matched.entries.maxByOrNull { it.key }?.value?.first
            val newest = listOfNotNull(newestNow, state.rematchNewest).maxByOrNull { numbers[it] ?: -1 }
            states.load(accountId).let { states.save(accountId, it.copy(rematchActive = true, rematchNewest = newest)) }
        }

        /** The matching is not finished: the folders stay "loading". */
        private suspend fun markOpen(folderIds: List<Long>) {
            for (id in folderIds) {
                val folder = db.folderDao().folder(id) ?: continue
                db.folderDao().updateCursors(
                    id, folder.uidValidity, 1, 1, folder.serverUidNext, folder.serverMessages, folder.flagsCheckedAt, folder.syncedAt,
                )
            }
        }

        /** The session ended on a mail over the limit: nothing of the matching counts, the next run does it again. */
        private fun dropped(partial: StoredFile): Map<Int, Pair<String, Long>> {
            pop3.files.delete(accountId, partial.name)
            return emptyMap()
        }

        /** Rows for what is new; the first fetch, and mails below the matched ones, ask for no notification. */
        private suspend fun register(
            fresh: List<Pop3Item>, newestMatched: Int?, quietAll: Boolean, reset: Boolean, capped: Boolean = false,
        ) {
            if (fresh.isEmpty()) return
            val sorted = fresh.sortedByDescending { it.number }
            db.withTransaction {
                sorted.forEachIndexed { index, item ->
                    // [capped]: new mails after a UIDL change that found no old mail: counted, but only the newest BATCH.
                    val open = when {
                        quietAll || capped -> index < BATCH
                        reset -> newestMatched == null || item.number > newestMatched
                        else -> true
                    }
                    val quiet = quietAll || (reset && !open) || (capped && !open)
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
            if (open.isEmpty()) return false
            // A mail that failed before waits behind all others (stable sort keeps newest first), so it cannot block older ones.
            val failures = states.load(accountId).fetchFailures.filterKeys { it in numbers }
            val ordered = open.sortedBy { failures[it.uidl] ?: 0 }
            val sizes = session.sizes()
            for (row in ordered) {
                val number = numbers.getValue(row.uidl!!)
                val saved = try {
                    if ((sizes[number] ?: 0) > MAX_MAIL_BYTES) saveTooLarge(session, row, number) else saveMail(session, row, number)
                } catch (e: Pop3UnavailableException) {
                    if (!local) noteFailure(row.uidl!!, numbers.keys)
                    throw e
                }
                if (saved == Saved.FAILED) return true
                if (saved == Saved.YES) {
                    fetched += row.id
                    markProgress(inboxId)
                    if (row.uidl in failures) forgetFailure(row.uidl!!, numbers.keys)
                }
                // The server cut the session at the limit; the mails below wait for the next run.
                if (over) break
            }
            return false
        }

        /** Counts a failed fetch of [uidl]; entries of mails the server no longer lists are dropped. */
        private suspend fun noteFailure(uidl: String, listed: Set<String>) {
            val current = states.load(accountId)
            val next = current.fetchFailures.filterKeys { it in listed } + (uidl to (current.fetchFailures[uidl] ?: 0) + 1)
            states.save(accountId, current.copy(fetchFailures = next))
        }

        private suspend fun forgetFailure(uidl: String, listed: Set<String>) {
            val current = states.load(accountId)
            states.save(accountId, current.copy(fetchFailures = current.fetchFailures.filterKeys { it != uidl && it in listed }))
        }

        private suspend fun saveMail(session: Pop3Session, row: Pop3MailEntity, number: Int): Saved {
            val stored = try {
                download(session, number)
            } catch (e: Pop3UnavailableException) {
                throw e
            } catch (_: IOException) {
                local = true
                return Saved.FAILED
            }
            // The server said less than it sent: the headers are all that is kept, from the part that came.
            if (over) {
                val head = headOf(stored)
                pop3.files.delete(accountId, stored.name)
                return storeTooLarge(row, head)
            }
            // The row is read again: only an OPEN one is saved, or a source file and a second mail would stay.
            val current = dao.byUidl(accountId, row.uidl!!)?.takeIf { it.state == RowState.OPEN }
            if (current == null) {
                pop3.files.delete(accountId, stored.name)
                return Saved.SKIPPED
            }
            val mail = parseRawMail(pop3.files.file(accountId, stored.name), stored.name.removeSuffix(".eml"), clock())
            pop3.save(current, stored, mail, announce = !row.quiet)
            return Saved.YES
        }

        private suspend fun saveTooLarge(session: Pop3Session, row: Pop3MailEntity, number: Int): Saved =
            storeTooLarge(row, session.headers(number) ?: ByteArray(0))

        private suspend fun storeTooLarge(row: Pop3MailEntity, headers: ByteArray): Saved {
            val uuid = UUID.randomUUID().toString()
            val stored = try {
                pop3.files.write(accountId, "$uuid.eml") { it.write(headers) }
            } catch (e: Pop3UnavailableException) {
                throw e
            } catch (_: IOException) {
                local = true
                return Saved.FAILED
            }
            val current = dao.byUidl(accountId, row.uidl!!)?.takeIf { it.state == RowState.OPEN }
            if (current == null) {
                pop3.files.delete(accountId, stored.name)
                return Saved.SKIPPED
            }
            pop3.save(current, stored, parseRawMail(pop3.files.file(accountId, stored.name), uuid, clock()), RowState.TOO_LARGE, announce = !row.quiet)
            events.record(AccountKind.POP3, "too-large")
            return Saved.YES
        }

        /** The header part (up to the first empty line) of a source file that may be cut off. */
        private fun headOf(stored: StoredFile): ByteArray {
            val buffer = ByteArray(HEAD_BYTES)
            var length = 0
            try {
                pop3.files.file(accountId, stored.name).inputStream().use { input ->
                    while (length < buffer.size) {
                        val n = input.read(buffer, length, buffer.size - length)
                        if (n < 0) break
                        length += n
                    }
                }
            } catch (_: IOException) {
                return ByteArray(0)
            }
            val text = String(buffer, 0, length, Charsets.ISO_8859_1)
            val end = text.indexOf("\r\n\r\n").takeIf { it >= 0 }?.plus(4) ?: length
            return buffer.copyOf(end)
        }

        /**
         * Writes one mail into a new source file. If the server sends more than allowed, [over] is set, the session is
         * over, and the file holds the part that came: the caller deletes it.
         */
        private suspend fun download(session: Pop3Session, number: Int): StoredFile {
            val name = "${UUID.randomUUID()}.eml"
            var complete = false
            val stored = pop3.files.write(accountId, name) { out ->
                complete = session.retrieve(number, LocalWatch(out), MAX_MAIL_BYTES)
            }
            if (!complete) over = true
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
            val openLeft = rows.any { it.state == RowState.OPEN }
            for (id in folderIds) {
                val folder = db.folderDao().folder(id) ?: continue
                val messages = if (id == inboxId && olderLeft) Int.MAX_VALUE else 0
                db.folderDao().updateCursors(
                    id, folder.uidValidity, 1, if (openLeft) 1 else 0, folder.serverUidNext, messages, folder.flagsCheckedAt, now,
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

/** [matched]: number -> (new UIDL, row id). [complete]: false if the time budget ended the matching early. */
private class RematchFound(val matched: Map<Int, Pair<String, Long>>, val complete: Boolean)

private enum class Saved { YES, SKIPPED, FAILED }
