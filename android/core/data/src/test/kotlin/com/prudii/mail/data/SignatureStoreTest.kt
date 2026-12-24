package com.prudii.mail.data

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SignatureStoreTest {
    private lateinit var base: File
    private lateinit var root: File
    private lateinit var store: SignatureStore

    @Before fun setUp() {
        base = File.createTempFile("signatures", "").also { it.delete(); it.mkdirs() }
        root = File(base, "signatures")
        store = SignatureStore(root)
    }

    @After fun tearDown() {
        base.deleteRecursively()
    }

    @Test fun saves_and_reads_back() {
        assertNull(store.html("a1"))
        store.set("a1", "<p>Hello</p>")
        assertEquals("<p>Hello</p>", store.html("a1"))
        assertEquals(listOf("a1.html"), root.list()!!.toList())
    }

    @Test fun null_removes_the_file() {
        store.set("a1", "<p>x</p>")
        store.set("a1", null)
        assertNull(store.html("a1"))
        assertFalse(File(root, "a1.html").exists())
    }

    @Test fun account_id_cannot_leave_folder() {
        store.set("../escape", "<p>x</p>")
        store.set("..\\escape", "<p>x</p>")
        store.set("a/b", "<p>x</p>")
        assertNull(store.html("../escape"))
        assertFalse(File(base, "escape.html").exists())
        assertTrue(root.list().isNullOrEmpty())
        File(base, "secret.html").writeText("<p>secret</p>")
        assertNull(store.html("../secret"))
    }

    @Test fun forget_removes_file() {
        store.set("a1", "<p>x</p>")
        store.forget("a1")
        assertFalse(File(root, "a1.html").exists())
        assertNull(store.html("a1"))
    }
}
