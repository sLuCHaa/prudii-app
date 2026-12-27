package com.prudii.mail.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.app.Notification
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

/** Fixed: the manifest of the latest Android release (decision 6 of the plan). */
const val UPDATE_MANIFEST_URL = "https://github.com/sLuCHaa/prudii-app/releases/download/android-stable/android-latest.json"

private const val PREFS = "prudii_update"
private const val KEY_ENABLED = "check_daily"
private const val KEY_TOLD = "told_version"
private const val KEY_FOUND = "found_manifest"
private const val WORK_NAME = "prudii-update-check"
private const val CHANNEL = "updates"
private const val NOTE_ID = 7001

/** The one switch of the daily check; on from the start. */
class UpdateSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var checkDaily: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    /** The newest version the user was told about; the same one is not announced twice. */
    var toldVersion: Int
        get() = prefs.getInt(KEY_TOLD, 0)
        set(value) = prefs.edit().putInt(KEY_TOLD, value).apply()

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
    private val tell: (UpdateInfo) -> Unit,
) {
    suspend fun run(): UpdateInfo? {
        if (!settings.checkDaily) return null
        val info = when (val result = checker().check()) {
            is CheckResult.Newer -> result.info
            CheckResult.UpToDate -> {
                settings.setFound(null)
                return null
            }
            CheckResult.Unreachable -> return null
        }
        settings.setFound(info)
        if (info.versionCode > settings.toldVersion) {
            tell(info)
            settings.toldVersion = info.versionCode
        }
        return info
    }
}

internal fun currentVersionCode(context: Context): Int =
    @Suppress("DEPRECATION") context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()

internal val sharedClient: OkHttpClient by lazy { OkHttpClient() }

class UpdateWorker(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        DailyCheck(UpdateSettings(context), { UpdateChecker(sharedClient, UPDATE_MANIFEST_URL, currentVersionCode(context)) }) { announce(context, it) }.run()
        return Result.success()
    }

    private fun announce(context: Context, info: UpdateInfo) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.update_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        val tap = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val note = Notification.Builder(context, CHANNEL)
            .setSmallIcon(context.applicationInfo.icon)
            .setContentTitle(context.getString(R.string.update_note_title))
            .setContentText(context.getString(R.string.update_note_text, info.versionName))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTE_ID, note)
    }
}
