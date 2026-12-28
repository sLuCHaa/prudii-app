package com.prudii.mail.sync

import android.app.usage.UsageStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.util.Log
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncEvents
import com.prudii.mail.mail.net.cleanCause
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** What started a run. */
object SyncTrigger {
    const val ALARM = "alarm"
    const val WATCHDOG = "watchdog"
    const val SERVICE = "service"
    const val MANUAL = "manual"

    /** The app was opened or came back: fetches at once, but keeps to Wi-Fi only. */
    const val OPEN = "open"

    /** Not a run: an entry made through [SyncEvents]. */
    internal const val EVENT = "event"

    internal val all = setOf(ALARM, WATCHDOG, SERVICE, MANUAL, OPEN, EVENT)
}

/** Every word the result field may hold. Add new events here, or they are logged as "other". */
object SyncWord {
    const val OK = "ok"
    const val RETRY_LATER = "retry-later"
    const val NEEDS_LOGIN = "needs-login"
    const val FAILED = "failed"
    const val TIMEOUT = "timeout"
    const val CANCELLED = "cancelled"

    /** Android did not allow the foreground service. */
    const val REFUSED = "refused"
    const val UIDL_RESET = "uidl-reset"

    /** An IDLE connection that worked was lost. */
    const val IDLE_LOST = "idle-lost"
    const val BELL_OFF = "bell-off"
    const val BELL_RETRY = "bell-retry"

    /** The server accepted IDLE. */
    const val IDLE_READY = "idle-ready"

    /** The server reported a new mail on the IDLE connection. */
    const val IDLE_NEW = "idle-new"

    /** The server reported a message count that is not higher than known. */
    const val IDLE_NOT_NEW = "idle-not-new"

    /** An IDLE connection ended; the time is the time since Ready, 0 if it never was ready. */
    const val IDLE_DOWN = "idle-down"

    /** Fetch requests were given up; the watchdog fetches later. */
    const val FETCH_GIVEN_UP = "fetch-given-up"

    /** A run found no account to fetch. */
    const val NONE_DUE = "none-due"

    /** A Wi-Fi-only account was due on mobile data; it counts as a run and is made up for on Wi-Fi. */
    const val NO_WIFI = "no-wifi"

    /** An action was given up and waits for the user. */
    const val OP_FAILED = "op-failed"

    /** An action no longer has a point: the mail is gone from the server. */
    const val OP_MOOT = "op-moot"

    /** A POP3 mail over the size limit was listed by its headers and stays on the server. */
    const val TOO_LARGE = "too-large"

    /** A POP3 run deleted mails on the server and said QUIT. */
    const val SERVER_DELETE = "server-delete"

    /** A POP3 run left mails on the server that the rule would have deleted: the source or the bytes did not match. */
    const val DELETE_SKIPPED = "delete-skipped"

    /** The scam check after a fetch threw; the fetch itself counts as done. */
    const val SCAM_FAILED = "scam-failed"

    /** A mail went out. */
    const val SENT = "sent"

    /** A mail was handed over and the answer is missing: the user decides. */
    const val SEND_UNCLEAR = "send-unclear"

    /** The server (or the login) refused a mail. */
    const val SEND_REFUSED = "send-refused"

    /** A try to send ended without result; the mail waits for the next one. */
    const val SEND_LATER = "send-later"

    internal const val OTHER = "other"
    internal val all =
        setOf(
            OK, RETRY_LATER, NEEDS_LOGIN, FAILED, TIMEOUT, CANCELLED, REFUSED, UIDL_RESET, IDLE_LOST, BELL_OFF, BELL_RETRY,
            IDLE_READY, IDLE_NEW, IDLE_NOT_NEW, IDLE_DOWN, FETCH_GIVEN_UP, NONE_DUE, NO_WIFI, OP_FAILED, OP_MOOT, TOO_LARGE,
            SERVER_DELETE, DELETE_SKIPPED, SCAM_FAILED, SENT, SEND_UNCLEAR, SEND_REFUSED, SEND_LATER, OTHER,
        )
}

/** Times are epoch millis; [bucket] is the app standby bucket. */
data class SyncLogEntry(
    val kind: AccountKind,
    val plannedAt: Long?,
    val startedAt: Long,
    val endedAt: Long,
    val trigger: String,
    val doze: Boolean,
    val bucket: Int,
    val network: String,
    val result: String,
    /** Mails the run found; null if unknown or the run did not end with ok. */
    val newMails: Int? = null,
    /**
     * Why a run did not end with ok: the first step that went wrong, as a short word (see `cleanCause`). Fixed names,
     * status numbers and error codes only. Null if the run was fine or nothing named a cause.
     */
    val cause: String? = null,
)

internal data class DeviceConditions(val doze: Boolean, val bucket: Int, val network: String)

/** Never throws: some devices refuse these calls, and that must not stop a sync. */
internal fun Context.deviceConditions() = DeviceConditions(
    doze = readOr(false) { getSystemService(PowerManager::class.java).isDeviceIdleMode },
    bucket = readOr(0) { getSystemService(UsageStatsManager::class.java).appStandbyBucket },
    network = readOr("other") { networkWord() },
)

private inline fun <T> readOr(fallback: T, read: () -> T): T = try {
    read()
} catch (e: Exception) {
    Log.w(TAG, "Device state not read: ${e.javaClass.simpleName}")
    fallback
}

private fun Context.networkWord(): String {
    val connectivity = getSystemService(ConnectivityManager::class.java)
    return networkWordOf(connectivity.getNetworkCapabilities(connectivity.activeNetwork))
}

/**
 * A VPN carries the transport of the network below it, so VPN over Wi-Fi is "wifi" and VPN over
 * mobile data is "mobile". Ethernet counts as Wi-Fi: it is not metered.
 */
internal fun networkWordOf(capabilities: NetworkCapabilities?): String {
    return when {
        capabilities == null -> "none"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "wifi"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
        else -> "other"
    }
}

/**
 * The newest [maxEntries] sync attempts, kept in a file. Holds no account names and no
 * content. Use one instance per process. Never throws: logging must not stop a sync.
 */
class SyncLog(
    context: Context,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxEntries: Int = 5_000,
) : SyncEvents {
    private val context = context.applicationContext
    private val file = File(context.noBackupFilesDir, "sync-log.csv")

    /** Lines in the file; null until first counted. */
    private var lineCount: Int? = null

    override fun record(kind: AccountKind, event: String) = record(kind, event, 0L)

    /** The duration shows as the difference between startedAt and endedAt. */
    override fun record(kind: AccountKind, event: String, durationMillis: Long) {
        val now = clock()
        val conditions = context.deviceConditions()
        add(
            SyncLogEntry(
                kind, null, now - durationMillis.coerceAtLeast(0), now, SyncTrigger.EVENT,
                conditions.doze, conditions.bucket, conditions.network, event,
            ),
        )
    }

    @Synchronized
    fun add(entry: SyncLogEntry) {
        try {
            val count = lineCount ?: prepareFile()
            file.appendText(entry.toCsvLine() + "\n")
            lineCount = count + 1
            // Trimming in batches avoids rewriting the file for every entry.
            if (count + 1 > maxEntries + maxEntries / 10) trim()
        } catch (e: IOException) {
            lineCount = null
            Log.w(TAG, "Sync log not written: ${e.javaClass.simpleName}")
        }
    }

    /** Oldest first. */
    @Synchronized
    fun entries(): List<SyncLogEntry> = try {
        if (file.exists()) file.readLines().mapNotNull(::parseLine).takeLast(maxEntries) else emptyList()
    } catch (e: IOException) {
        Log.w(TAG, "Sync log not read: ${e.javaClass.simpleName}")
        emptyList()
    }

    /** All entries with a header line. */
    fun csv(): String = (listOf(CSV_HEADER) + entries().map { it.toCsvLine() }).joinToString("\n", postfix = "\n")

    /** Ends a line cut off by a crash, so that it cannot swallow the next entry. */
    private fun prepareFile(): Int {
        if (!file.exists()) return 0
        val endsCleanly = RandomAccessFile(file, "r").use {
            if (it.length() == 0L) return 0
            it.seek(it.length() - 1)
            it.read() == '\n'.code
        }
        if (!endsCleanly) file.appendText("\n")
        return file.useLines { it.count() }
    }

    private fun trim() {
        val kept = file.readLines().takeLast(maxEntries)
        val fresh = File(file.path + ".new")
        fresh.writeText(kept.joinToString("\n", postfix = "\n"))
        Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        lineCount = kept.size
    }
}

private const val CSV_HEADER = "kind,plannedAt,startedAt,endedAt,trigger,doze,bucket,network,result,newMails,cause"

private fun SyncLogEntry.toCsvLine() = listOf(
    kind.name,
    plannedAt ?: "",
    startedAt,
    endedAt,
    trigger.takeIf { it in SyncTrigger.all } ?: SyncWord.OTHER,
    doze,
    bucket,
    network,
    result.takeIf { it in SyncWord.all } ?: SyncWord.OTHER,
    newMails ?: "",
    cause?.let(::cleanCause) ?: "",
).joinToString(",")

/** Null for a damaged line. */
private fun parseLine(line: String): SyncLogEntry? {
    val fields = line.split(',')
    // Lines of the old formats have no newMails field, or no cause.
    if (fields.size !in 9..11) return null
    return SyncLogEntry(
        kind = AccountKind.entries.find { it.name == fields[0] } ?: return null,
        plannedAt = if (fields[1].isEmpty()) null else fields[1].toLongOrNull() ?: return null,
        startedAt = fields[2].toLongOrNull() ?: return null,
        endedAt = fields[3].toLongOrNull() ?: return null,
        trigger = fields[4],
        doze = fields[5].toBooleanStrictOrNull() ?: return null,
        bucket = fields[6].toIntOrNull() ?: return null,
        network = fields[7],
        result = fields[8].takeIf { it in SyncWord.all } ?: return null,
        newMails = fields.getOrNull(9)?.takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: return null },
        cause = fields.getOrNull(10)?.takeIf { it.isNotEmpty() },
    )
}
