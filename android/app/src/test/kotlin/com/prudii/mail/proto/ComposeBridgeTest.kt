package com.prudii.mail.proto

import com.prudii.mail.ComposeBridge
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeBridgeTest : ProtoTestBase() {
    private val bridge get() = ComposeBridge(app, sync)

    private fun senderOf(id: Long) = runBlocking { sync.drafts.draft(id).first()!!.draft.accountId }

    @Test
    fun chosenAccountIsTheSender() {
        addAccount("a")
        addAccount("b", IMAP.copy(user = "b@example.test"))
        assertEquals("b", senderOf(runBlocking { bridge.newDraft("b") }!!))
    }

    @Test
    fun withoutChoiceTheLastUsedOneIsTheSender() = runBlocking {
        addAccount("a")
        addAccount("b", IMAP.copy(user = "b@example.test"))
        val first = bridge.newDraft("b")!!
        val saved = sync.drafts.draft(first).first()!!.draft
        assertTrue(bridge.save(saved))
        assertEquals("b", senderOf(bridge.newDraft(null)!!))
    }

    @Test
    fun withoutChoiceAndHistoryTheFirstIsTheSender() = runBlocking {
        addAccount("a")
        addAccount("b", IMAP.copy(user = "b@example.test"))
        assertEquals("a", senderOf(bridge.newDraft(null)!!))
    }

    @Test
    fun noAccountNoDraft() = runBlocking {
        assertNull(bridge.newDraft(null))
    }

    @Test
    fun anAccountWithoutSmtpCannotSend() = runBlocking {
        addAccount("a")
        val list = bridge.accounts().first()
        assertEquals(1, list.size)
        assertFalse(list.single().canSend)
    }

    @Test
    fun theChosenSenderIsKept() = runBlocking {
        addAccount("a")
        addAccount("b", IMAP.copy(user = "b@example.test"))
        val id = bridge.newDraft("a")!!
        assertTrue(bridge.save(sync.drafts.draft(id).first()!!.draft.copy(accountId = "b")))
        assertEquals("b", senderOf(id))
    }
}
