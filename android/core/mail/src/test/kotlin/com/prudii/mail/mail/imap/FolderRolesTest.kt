package com.prudii.mail.mail.imap

import com.prudii.mail.data.db.FolderRole
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderRolesTest {
    @Test
    fun rolesFromAttributes() {
        val expected = mapOf(
            "\\Sent" to FolderRole.SENT,
            "\\Trash" to FolderRole.TRASH,
            "\\Junk" to FolderRole.SPAM,
            "\\Drafts" to FolderRole.DRAFTS,
            "\\Archive" to FolderRole.ARCHIVE,
            "\\All" to FolderRole.ALL,
            "\\Flagged" to FolderRole.STARRED,
            "\\Important" to FolderRole.IMPORTANT,
        )
        for ((attribute, role) in expected) {
            assertEquals(attribute, role, folderRole("Some Name", listOf("\\HasNoChildren", attribute), '/'))
        }
        assertEquals(FolderRole.SENT, folderRole("x", listOf("\\SENT"), '/'))
    }

    @Test
    fun rolesFromNames() {
        val expected = mapOf(
            "INBOX" to FolderRole.INBOX,
            "Sent" to FolderRole.SENT,
            "Sent Items" to FolderRole.SENT,
            "Gesendet" to FolderRole.SENT,
            "Drafts" to FolderRole.DRAFTS,
            "Entw&APw-rfe" to FolderRole.DRAFTS,
            "Papierkorb" to FolderRole.TRASH,
            "Deleted Items" to FolderRole.TRASH,
            "Junk E-Mail" to FolderRole.SPAM,
            "Spam" to FolderRole.SPAM,
            "Archive" to FolderRole.ARCHIVE,
            "[Gmail]/Alle Nachrichten" to FolderRole.ALL,
            "[Gmail]/All Mail" to FolderRole.ALL,
            "Projekte" to FolderRole.CUSTOM,
        )
        for ((path, role) in expected) assertEquals(path, role, folderRole(path, emptyList(), '/'))
        // The last part of the path counts, for either separator.
        assertEquals(FolderRole.SENT, folderRole("INBOX.Sent", emptyList(), '.'))
        assertEquals(FolderRole.CUSTOM, folderRole("Sent.Reports", emptyList(), '.'))
    }

    @Test
    fun attributesBeatNames() {
        assertEquals(FolderRole.TRASH, folderRole("Sent", listOf("\\Trash"), '/'))
        assertEquals(FolderRole.CUSTOM, folderRole("Plain", listOf("\\HasChildren"), '/'))
    }

    @Test
    fun everyRoleIsGivenOnce() {
        val folders = listOf(
            ListedFolder("INBOX", emptyList(), '/'),
            // The name says sent, but the attribute of the other folder wins the role.
            ListedFolder("Sent", emptyList(), '/'),
            ListedFolder("Mine/Out", listOf("\\Sent"), '/'),
            ListedFolder("Trash", emptyList(), '/'),
            ListedFolder("Old/Trash", emptyList(), '/'),
            ListedFolder("Spam1", listOf("\\Junk"), '/'),
            ListedFolder("Spam2", listOf("\\Junk"), '/'),
        )
        assertEquals(
            listOf(
                FolderRole.INBOX, FolderRole.CUSTOM, FolderRole.SENT, FolderRole.TRASH,
                FolderRole.CUSTOM, FolderRole.SPAM, FolderRole.CUSTOM,
            ),
            assignRoles(folders),
        )
    }
}
