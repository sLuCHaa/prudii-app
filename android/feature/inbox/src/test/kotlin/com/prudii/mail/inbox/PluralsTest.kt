package com.prudii.mail.inbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class PluralsTest {
    private val resources get() = ApplicationProvider.getApplicationContext<Context>().resources

    private fun partly(ok: Int, all: Int) = resources.getQuantityString(R.plurals.sync_partly, all, ok, all, "14:32")
    private fun failed(count: Int) = resources.getQuantityString(R.plurals.actions_failed, count, count)

    @Test
    @Config(qualifiers = "ru")
    fun russianVerbs() = assertEquals(
        listOf("1 действие не удалось", "3 действия не удалось", "5 действий не удалось", "21 действие не удалось"),
        listOf(1, 3, 5, 21).map(::failed),
    )

    @Test
    @Config(qualifiers = "fr")
    fun frenchNounFollowsTheTotal() = assertEquals(
        listOf("À jour\u00A0: 1 sur 3 comptes · 14:32", "À jour\u00A0: 0 sur 1 compte · 14:32"),
        listOf(partly(1, 3), partly(0, 1)),
    )
}
