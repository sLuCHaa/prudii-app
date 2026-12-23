package com.prudii.mail.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Rebuilds the alarm after events that delete it or make its time wrong. */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        val core = context.syncCore ?: return
        rescheduleAsync(core, reschedule = { core.scheduler.reschedule() })
    }

    private companion object {
        val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )
    }
}
