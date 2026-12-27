package com.prudii.mail

import android.content.Context
import com.prudii.mail.inbox.UpdateOffer
import com.prudii.mail.settings.UpdateHost
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Build without the update module (-PwithoutUpdates): there is no update page and no daily check. */
internal fun updateHost(context: Context, sync: AppSync): UpdateHost? = null

internal fun scheduleUpdateCheck(context: Context) {}

internal fun updateOffers(context: Context): Flow<UpdateOffer?> = flowOf(null)

internal fun laterUpdate(context: Context) {}

internal fun noteUpdated(context: Context) {}
