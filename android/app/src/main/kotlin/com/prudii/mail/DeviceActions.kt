package com.prudii.mail

import com.prudii.mail.account.*
import com.prudii.mail.proto.*
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.prudii.mail.sync.SamsungBattery
import java.io.File

/** Each opens something outside Prudii and returns false if nothing on the device can. */

// Fetching mail on time without a push service is what this permission is for.
@SuppressLint("BatteryLife")
internal fun Context.askForBattery(): Boolean =
    open(
        Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.fromParts("package", packageName, null),
        ),
    ) || open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

internal fun Context.openSleepSettings(): Boolean =
    (SamsungBattery.isSamsung() && open(SamsungBattery.neverSleepingIntent())) ||
        open(SamsungBattery.fallbackIntent(packageName))

internal fun Context.openNotificationSettings(): Boolean = open(
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
)

/** What the setup pages open, for the screens that cannot reach the app's functions. */
internal class AppDeviceSettings(private val context: Context) : com.prudii.mail.accounts.DeviceSettings {
    override fun askForBattery() = context.askForBattery()

    override fun openSleepSettings() = context.openSleepSettings()

    override fun openNotificationSettings() = context.openNotificationSettings()
}

internal fun Context.shareCsv(file: File): Boolean {
    val uri = FileProvider.getUriForFile(this, "$packageName.export", file)
    return open(Intent.createChooser(csvIntent(uri), null))
}

/** Only the app the user picks may read the file, and only this one. */
internal fun csvIntent(uri: Uri): Intent = Intent(Intent.ACTION_SEND)
    .setType("text/csv")
    .putExtra(Intent.EXTRA_STREAM, uri)
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    .apply { clipData = ClipData.newRawUri(null, uri) }

private fun Context.open(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
