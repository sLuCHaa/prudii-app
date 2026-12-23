package com.prudii.mail

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ComposeNavigationTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() = Dispatchers.resetMain()

    @Test
    fun encodeDecode() {
        val saved = SavedStateHandle()
        val nav = MailNavigation(saved)
        nav.push(Screen.Drafts)
        nav.push(Screen.Outbox)
        nav.push(Screen.Compose(42))
        val again = MailNavigation(SavedStateHandle(mapOf("screenStack" to saved.get<ArrayList<String>>("screenStack"))))
        assertEquals(listOf(Screen.Inbox, Screen.Drafts, Screen.Outbox, Screen.Compose(42)), again.stack.value)
    }

    @Test
    fun anOldStackIsStillRead() {
        val old = arrayListOf("inbox", "settings:notifications", "accounts:a", "future:thing", "compose:x")
        val nav = MailNavigation(SavedStateHandle(mapOf("screenStack" to old)))
        assertEquals(listOf(Screen.Inbox, Screen.Settings("notifications"), Screen.Accounts("a")), nav.stack.value)
    }

    @Test
    fun ctrlNTwiceFastOpensOne() = runTest(dispatcher) {
        val screens = MainViewModel(SavedStateHandle())
        val gate = CompletableDeferred<Long?>()
        var made = 0
        val create: suspend () -> Long? = { made++; gate.await() }
        screens.openCompose(create)
        screens.openCompose(create)
        runCurrent()
        gate.complete(7)
        runCurrent()
        assertEquals(1, made)
        assertEquals(listOf(Screen.Inbox, Screen.Compose(7)), screens.navigation.stack.value)
        assertEquals(Screen.Compose(7), screens.shown.value)
        // Later, another one may open.
        screens.back()
        screens.openCompose { 8 }
        runCurrent()
        assertEquals(Screen.Compose(8), screens.shown.value)
    }

    @Test
    fun noDraftNoScreen() = runTest(dispatcher) {
        val screens = MainViewModel(SavedStateHandle())
        screens.openCompose { null }
        runCurrent()
        assertEquals(Screen.Inbox, screens.shown.value)
    }

    @Test
    fun aFailingCreateDoesNotBlockTheNext() = runTest(dispatcher) {
        val screens = MainViewModel(SavedStateHandle())
        screens.openCompose { error("disk") }
        runCurrent()
        screens.openCompose { 3 }
        runCurrent()
        assertEquals(Screen.Compose(3), screens.shown.value)
    }
}
