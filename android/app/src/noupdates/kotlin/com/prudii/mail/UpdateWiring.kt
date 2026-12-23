package com.prudii.mail

import android.content.Context
import com.prudii.mail.settings.UpdateHost

/** Build without the update module (-PwithoutUpdates): there is no update page and no daily check. */
internal fun updateHost(context: Context, sync: AppSync): UpdateHost? = null

internal fun scheduleUpdateCheck(context: Context) {}
