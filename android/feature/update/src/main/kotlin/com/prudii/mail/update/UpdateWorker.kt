package com.prudii.mail.update

import java.io.File
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.app.Notification
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import okhttp3.OkHttpClient

/** Fixed: the manifest of the latest Android release (decision 6 of the plan). */
const val UPDATE_MANIFEST_URL = "https://github.com/sLuCHaa/prudii-app/releases/download/android-stable/android-latest.json"

private const val PREFS = "prudii_update"
private const val KEY_ENABLED = "check_daily"
private const val KEY_TOLD = "told_version"
private const val KEY_FOUND = "found_manifest"
private const val KEY_LATER = "later_version"
private const val KEY_SEEN = "seen_version"
private const val KEY_CHECKED = "checked_at"
private const val WORK_NAME = "prudii-update-check"
private const val CHANNEL = "updates"
private const val NOTE_ID = 7001
private const val NOTE_UPDATED_ID = 7002

/** Extra of the notification's intent: the page "Updates" is meant. `MainActivity` reads the same word. */
const val EXTRA_OPEN_UPDATES = "openUpdates"

/** The one switch of the daily check; on from the start. */
class UpdateSettings(context: Context, private val clock: () -> Long = System::currentTimeMillis) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var checkDaily: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    /** The newest version the user was told about; the same one is not announced twice. */
    var toldVersion: Int
        get() = prefs.getInt(KEY_TOLD, 0)
        set(value) = prefs.edit().putInt(KEY_TOLD, value).apply()

    /** The version (code) the inbox note was put off for: "Later" holds for this version and every older one. */
    var laterVersion: Int
        get() = prefs.getInt(KEY_LATER, 0)
        set(value) = prefs.edit().putInt(KEY_LATER, value).apply()

    /** The version the app had when it last ran; the note "updated" stands when it is higher now. 0: never recorded. */
    var seenVersion: Int
        get() = prefs.getInt(KEY_SEEN, 0)
        set(value) = prefs.edit().putInt(KEY_SEEN, value).apply()

    /** When a check last got an answer (found something or found nothing); null: never. */
    val lastCheck: Long?
        get() = prefs.getLong(KEY_CHECKED, 0L).takeIf { it > 0 }

    /** A check got an answer now. */
    fun checked() = prefs.edit().putLong(KEY_CHECKED, clock()).apply()

    /** The offer as the inbox shows it: [found], unless the user put this version off with "Later". */
    fun shownOffer(installedVersionCode: Int): UpdateInfo? = found(installedVersionCode)?.takeIf { it.versionCode > laterVersion }

    /** Follows [shownOffer]; emits at once and whenever the check, "Later" or the update changes it. */
    fun offers(installedVersionCode: () -> Int): Flow<UpdateInfo?> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(shownOffer(installedVersionCode())) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(shownOffer(installedVersionCode()))
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    /**
     * The newest offer the last check found, read with the same checks as the manifest. It lapses as soon as its
     * version is no longer above [installedVersionCode], so after the update there is no old offer.
     */
    fun found(installedVersionCode: Int): UpdateInfo? {
        val kept = prefs.getString(KEY_FOUND, null) ?: return null
        val info = parseManifest(kept)
        if (info == null || info.versionCode <= installedVersionCode) {
            setFound(null)
            return null
        }
        return info
    }

    fun setFound(info: UpdateInfo?) {
        prefs.edit().apply { if (info == null) remove(KEY_FOUND) else putString(KEY_FOUND, info.toManifest()) }.apply()
    }
}

object UpdateScheduler {
    /** Plans the daily check, or removes it. Safe to call on every start. */
    fun apply(context: Context, enabled: Boolean) {
        val work = WorkManager.getInstance(context)
        if (!enabled) {
            work.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

/** One run of the daily check: with the switch off nothing is asked, and nothing is ever loaded. */
internal class DailyCheck(
    private val settings: UpdateSettings,
    private val checker: () -> UpdateChecker,
    /** Shows the hint; true only if it really appeared (not when notifications are off). */
    private val tell: (UpdateInfo) -> Boolean,
) {
    suspend fun run(): UpdateInfo? {
        if (!settings.checkDaily) return null
        val info = when (val result = checker().check()) {
            is CheckResult.Newer -> result.info
            CheckResult.UpToDate -> {
                settings.setFound(null)
                settings.checked()
                return null
            }
            CheckResult.Unreachable -> return null
        }
        settings.setFound(info)
        settings.checked()
        // Told only if the note appeared: with notifications off the version stays unannounced for when they are on.
        if (info.versionCode > settings.toldVersion && tell(info)) settings.toldVersion = info.versionCode
        return info
    }
}

fun currentVersionCode(context: Context): Int =
    @Suppress("DEPRECATION") context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()

internal val sharedClient: OkHttpClient by lazy { OkHttpClient() }

class UpdateWorker(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        DailyCheck(UpdateSettings(context), { UpdateChecker(sharedClient, UPDATE_MANIFEST_URL, currentVersionCode(context)) }) { announce(context, it) }.run()
        return Result.success()
    }
}

/** The notification of a find: a tap opens the page "Updates". False: it did not appear. */
internal fun announce(context: Context, info: UpdateInfo): Boolean = note(
    context, NOTE_ID, context.getString(R.string.update_note_title), context.getString(R.string.update_note_text, info.versionName),
    R.drawable.ic_stat_update, opens = openUpdatesIntent(context),
)

internal fun openUpdatesIntent(context: Context): Intent? =
    context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
        putExtra(EXTRA_OPEN_UPDATES, true)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

private fun note(context: Context, id: Int, title: String, text: String, icon: Int, opens: Intent?): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return false
    if (!manager.areNotificationsEnabled()) return false
    manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.update_channel), NotificationManager.IMPORTANCE_LOW))
    val open = opens ?: context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return false
    val tap = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    manager.notify(
        id,
        Notification.Builder(context, CHANNEL).setSmallIcon(icon).setContentTitle(title).setContentText(text).setContentIntent(tap).setAutoCancel(true).build(),
    )
    return true
}

/**
 * After an update: once, the note "Prudii is updated" with the new version. Nothing on the first start ever (nothing was
 * updated) and nothing on a start with the same or an older version. A tap opens the app.
 */
internal class UpdatedNote(
    private val settings: UpdateSettings,
    /** The loaded file is of no use once the new version runs: it is removed. */
    private val cleanUp: () -> Unit = {},
    private val tell: (String) -> Unit,
) {
    fun run(versionCode: Int, versionName: String) {
        val before = settings.seenVersion
        if (versionCode == before) return
        settings.seenVersion = versionCode
        if (versionCode > before) cleanUp()
        if (before in 1 until versionCode) tell(versionName)
    }
}

/** Called at every start of the release app. */
fun announceUpdated(context: Context) {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    UpdatedNote(UpdateSettings(context), { File(File(context.cacheDir, "updates"), APK_NAME).delete() }) { name ->
        note(context, NOTE_UPDATED_ID, context.getString(R.string.update_done_title), context.getString(R.string.update_done_text, name), R.drawable.ic_stat_update, opens = null)
    }.run(currentVersionCode(context), info.versionName.orEmpty())
}
