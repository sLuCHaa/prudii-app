package com.prudii.mail.data

import com.prudii.mail.data.db.FolderRole
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderOrderTest {
    private val S = FolderRole.SENT
    private val D = FolderRole.DRAFTS
    private val A = FolderRole.ARCHIVE
    private val P = FolderRole.SPAM

    @Test fun unknown_and_double_names_are_skipped() {
        val read = readFolderOrder(listOf("TRASH", "NOPE", "TRASH", "", "SENT"))
        assertEquals(listOf(FolderRole.TRASH, S), read.take(2))
        assertEquals(DEFAULT_FOLDER_ORDER.toSet(), read.toSet())
        assertEquals(DEFAULT_FOLDER_ORDER.size, read.size)
    }

    @Test fun missing_roles_come_last() {
        assertEquals(DEFAULT_FOLDER_ORDER, readFolderOrder(emptyList()))
        val read = readFolderOrder(listOf("ALL"))
        assertEquals(FolderRole.ALL, read.first())
        assertEquals(DEFAULT_FOLDER_ORDER.filter { it != FolderRole.ALL }, read.drop(1))
    }

    @Test fun inbox_and_starred_are_never_in_the_order() {
        val read = readFolderOrder(listOf("INBOX", "STARRED", "CUSTOM", "DRAFTS"))
        assertEquals(DEFAULT_FOLDER_ORDER.size, read.size)
        assertEquals(listOf(D), read.take(1))
        assertEquals(false, read.any { it == FolderRole.INBOX || it == FolderRole.STARRED || it == FolderRole.CUSTOM })
    }

    @Test fun hidden_entries_keep_their_place() {
        assertEquals(listOf(P, D, S, A), listOf(S, D, A, P).withShown(listOf(P, S, A)))
    }

    @Test fun new_own_folders_come_last() {
        val folders = listOf("x", "new1", "y", "new2")
        assertEquals(listOf("y", "x", "new1", "new2"), folders.orderedBy(listOf("y", "gone", "x")) { it })
    }
}
