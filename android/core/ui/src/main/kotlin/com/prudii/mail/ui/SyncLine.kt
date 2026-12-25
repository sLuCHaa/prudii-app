package com.prudii.mail.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** A fetch nobody asked for shows its line only if it takes longer than this. */
internal const val REVEAL_MILLIS = 400L

/** How long the full line stands after the last account. */
internal const val LINGER_MILLIS = 400L

/** How long "+3" or the tick stands; a time to read. */
internal const val CHIP_MILLIS = 1_900L

enum class SyncEnd { OK, TROUBLE, NOTHING }

/** What the fetches of an account have told since the app was started. */
data class SyncRun(
    val running: Boolean = false,
    /** Somebody asked for it: it is shown at once. */
    val asked: Boolean = false,
    /** Fetches that have ended. */
    val ended: Int = 0,
    /** New mails of all those fetches. */
    val arrived: Int = 0,
    val last: SyncEnd = SyncEnd.NOTHING,
)

enum class SyncPhase { IDLE, RUNNING, DONE, FAILED }

internal data class LineEntry(
    /** The account as it was before this fetch. */
    val before: SyncRun,
    val since: Long,
    val shown: Boolean = false,
    val phase: SyncPhase = SyncPhase.IDLE,
    val endedAt: Long? = null,
    val newMails: Int = 0,
)

data class LineSegment(val id: String, val phase: SyncPhase)

/** The next state of the line. An account seen for the first time only tells what it does from now on. */
internal fun advanceLine(old: Map<String, LineEntry>, runs: Map<String, SyncRun>, now: Long): Map<String, LineEntry> = runs.mapValues { (id, run) ->
    val was = old[id] ?: return@mapValues LineEntry(run, now, shown = run.running && run.asked, phase = if (run.running) SyncPhase.RUNNING else SyncPhase.IDLE)
    val goesOn = was.phase == SyncPhase.RUNNING
    val told = run.ended != was.before.ended
    when {
        run.running -> {
            val since = if (goesOn) was.since else now
            LineEntry(was.before, since, (goesOn && was.shown) || run.asked || now - since >= REVEAL_MILLIS, SyncPhase.RUNNING)
        }
        goesOn || told -> {
            // Given up or not even tried: there is nothing to tell.
            val phase = when (if (told) run.last else SyncEnd.NOTHING) {
                SyncEnd.OK -> SyncPhase.DONE
                SyncEnd.TROUBLE -> SyncPhase.FAILED
                SyncEnd.NOTHING -> SyncPhase.IDLE
            }
            LineEntry(
                run, if (goesOn) was.since else now, (goesOn && was.shown) || phase == SyncPhase.FAILED, phase, now,
                if (phase == SyncPhase.DONE) (run.arrived - was.before.arrived).coerceAtLeast(0) else 0,
            )
        }
        else -> was
    }
}

/** Accounts that are ready stay lit while others of the same run go on. */
internal fun lineSegments(entries: Map<String, LineEntry>, order: Collection<String>, now: Long): List<LineSegment> {
    val seen = order.mapNotNull { id -> entries[id]?.takeIf { it.shown && it.phase != SyncPhase.IDLE }?.let { id to it } }
    val running = seen.filter { it.second.phase == SyncPhase.RUNNING }
    val last = seen.map { it.second }.filter { it.endedAt != null }.maxByOrNull { it.endedAt!! }
    val start = running.minOfOrNull { it.second.since } ?: last?.since ?: return emptyList()
    val lit = running.isNotEmpty() || now - last!!.endedAt!! < LINGER_MILLIS
    return seen.filter { (_, it) -> it.phase == SyncPhase.RUNNING || (lit && it.endedAt!! >= start) }.map { (id, it) -> LineSegment(id, it.phase) }
}

/** The new mails to tell, 0 for the tick; null: nothing to tell. */
internal fun LineEntry.chip(now: Long): Int? =
    newMails.takeIf { phase == SyncPhase.DONE && now - endedAt!! < CHIP_MILLIS && (it > 0 || shown) }

/** Millis until the line changes by itself; null: it rests. */
internal fun nextChange(entries: Collection<LineEntry>, now: Long): Long? = entries.flatMap {
    when {
        it.phase == SyncPhase.RUNNING && !it.shown -> listOf(it.since + REVEAL_MILLIS - now)
        it.endedAt != null -> listOf(it.endedAt + LINGER_MILLIS - now, it.endedAt + CHIP_MILLIS - now)
        else -> emptyList()
    }
}.filter { it > 0 }.minOrNull()

/** What a screen shows of the fetches. Made by [rememberSyncLine]. */
@Stable
class SyncLine internal constructor() {
    internal var entries by mutableStateOf(emptyMap<String, LineEntry>())
        private set
    private var now by mutableLongStateOf(0L)

    /** Counts the fetches that brought new mail. */
    var arrivals by mutableIntStateOf(0)
        private set

    /** The arrows turn. */
    val turns: Boolean get() = entries.values.any { it.shown && it.phase == SyncPhase.RUNNING }

    /** New mails of the accounts that have just ended. */
    val newMails: Int get() = entries.values.sumOf { it.chip(now) ?: 0 }

    fun segments(order: Collection<String>): List<LineSegment> = lineSegments(entries, order, now)
    internal fun phase(id: String): SyncPhase? = segments(entries.keys).find { it.id == id }?.phase
    internal fun chip(id: String): Int? = entries[id]?.chip(now)
    internal fun endOf(id: String): Long? = entries[id]?.endedAt

    internal fun take(runs: Map<String, SyncRun>, at: Long) {
        val next = advanceLine(entries, runs, at)
        if (next.any { (id, it) -> it.newMails > 0 && it.endedAt != entries[id]?.endedAt }) arrivals++
        entries = next
        now = at
    }
}

/** Follows [runs]. Asks for a frame only when something changes, so it costs nothing at rest. */
@Composable
fun rememberSyncLine(runs: Map<String, SyncRun>): SyncLine {
    val line = remember { SyncLine() }
    val latest by rememberUpdatedState(runs)
    LaunchedEffect(line) {
        snapshotFlow { latest }.collectLatest { its ->
            var now = withFrameMillis { at -> at.also { line.take(its, it) } }
            while (true) {
                delay(nextChange(line.entries.values, now) ?: break)
                now = withFrameMillis { at -> at.also { line.take(its, it) } }
            }
        }
    }
    return line
}
