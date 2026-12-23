package com.prudii.mail

import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.mail.imap.FolderState
import com.prudii.mail.proto.FAKE_TOKEN
import com.prudii.mail.proto.GMAIL
import com.prudii.mail.proto.IMAP
import com.prudii.mail.proto.PASSWORD
import com.prudii.mail.proto.ProtoTestBase
import com.prudii.mail.account.SaveResult
import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DatabaseSecretsTest : ProtoTestBase() {
    private fun files(): List<File> =
        listOf("prudii.db", "prudii.db-wal", "prudii.db-shm").map { app.getDatabasePath(it) }.filter { it.exists() }

    private fun forms(secret: String): List<ByteArray> = listOf(
        secret.toByteArray(),
        Base64.getEncoder().encode(secret.toByteArray()),
        Base64.getUrlEncoder().withoutPadding().encode(secret.toByteArray()),
        Base64.getEncoder().withoutPadding().encode(secret.toByteArray()),
    )

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    @Test
    fun noSecretInTheDatabase() {
        addAccount("i", IMAP)
        assertEquals(SaveResult.SAVED, runBlocking { sync.saveSignIn("g", GMAIL) })
        app.imap.answer = { FolderState(1, 9, 8) }
        sync.fetch("i")
        sync.fetch("g")
        assertTrue(runBlocking { sync.mail.db.accountDao().mailCount("i") } > 0)
        assertTrue(runBlocking { sync.mail.db.accountDao().mailCount("g") } > 0)

        val found = files()
        assertTrue("the database is on disk", found.any { it.name == "prudii.db" })
        for (file in found) {
            val bytes = file.readBytes()
            for (secret in listOf(PASSWORD, FAKE_TOKEN)) {
                for (form in forms(secret)) {
                    assertTrue("${file.name} holds a secret", !contains(bytes, form))
                }
            }
        }
    }
}
