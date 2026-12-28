package com.prudii.mail.sync

import com.prudii.mail.data.AccountKind
import java.io.File
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncLogTest : SyncTestBase() {
    private val file get() = File(app.noBackupFilesDir, "sync-log.csv")

    private fun entry(startedAt: Long, plannedAt: Long? = null) = SyncLogEntry(
        AccountKind.POP3, plannedAt, startedAt, startedAt + 5, SyncTrigger.ALARM, true, 10, "wifi", SyncWord.OK,
    )

    @Test
    fun entriesSurviveANewInstance() {
        val entries = listOf(entry(1), entry(2, plannedAt = 3))
        SyncLog(app).also { log -> entries.forEach(log::add) }
        assertEquals(entries, SyncLog(app).entries())
    }

    @Test
    fun oldEntriesAreDropped() {
        val log = SyncLog(app, maxEntries = 20)
        for (i in 1L..100L) log.add(entry(i))
        assertEquals((81L..100L).toList(), log.entries().map { it.startedAt })
        assertTrue(file.readLines().size <= 22)
    }

    @Test
    fun csvHasHeaderAndRows() {
        val log = SyncLog(app)
        log.add(entry(7))
        assertEquals(
            "kind,plannedAt,startedAt,endedAt,trigger,doze,bucket,network,result,newMails,cause\n" +
                "POP3,,7,12,alarm,true,10,wifi,ok,,\n",
            log.csv(),
        )
    }

    @Test
    fun linesOfTheOldFormatAreStillRead() {
        file.writeText("POP3,,7,12,alarm,true,10,wifi,ok\n")
        val read = SyncLog(app).entries()
        assertEquals(1, read.size)
        assertEquals(null, read[0].newMails)
    }

    @Test
    fun newMailCountSurvivesAndNewWordsAreKept() {
        val log = SyncLog(app)
        log.add(entry(1).copy(newMails = 3))
        log.record(AccountKind.GMAIL, SyncWord.IDLE_LOST)
        log.record(AccountKind.GMAIL, SyncWord.BELL_OFF)
        log.record(AccountKind.GMAIL, SyncWord.BELL_RETRY)
        assertEquals(3, log.entries()[0].newMails)
        assertEquals(listOf("ok", "idle-lost", "bell-off", "bell-retry"), log.entries().map { it.result })
    }

    @Test
    fun onlyFixedWordsAreStored() {
        val log = SyncLog(app)
        log.record(AccountKind.POP3, SyncWord.UIDL_RESET)
        log.record(AccountKind.POP3, "someone@example.com")
        assertEquals(listOf("uidl-reset", "other"), log.entries().map { it.result })
        assertFalse(file.readText().contains("example"))
    }

    @Test
    fun cutOffLineIsSkipped() {
        SyncLog(app).add(entry(1))
        file.appendText("POP3,,2,")
        val log = SyncLog(app)
        log.add(entry(3))
        assertEquals(listOf(1L, 3L), log.entries().map { it.startedAt })
    }

    @Test
    fun parallelWritersLoseNothing() {
        val log = SyncLog(app)
        (0 until 4).map { t -> thread { repeat(50) { log.add(entry(t * 100L + it)) } } }.forEach { it.join() }
        assertEquals(200, log.entries().map { it.startedAt }.toSet().size)
    }

    @Test
    fun causeSurvivesAndOldLinesStillRead() {
        file.writeText("POP3,,7,12,alarm,true,10,wifi,ok,3\nPOP3,,8,12,alarm,true,10,wifi,failed,\n")
        val log = SyncLog(app)
        log.add(entry(9).copy(result = SyncWord.FAILED, cause = "inbox-graph-refused-403"))
        assertEquals(listOf(null, null, "inbox-graph-refused-403"), log.entries().map { it.cause })
        assertEquals(3, log.entries()[0].newMails)
        assertTrue(log.csv().trimEnd().endsWith(",failed,,inbox-graph-refused-403"))
    }

    @Test
    fun aCauseCannotCarryAnythingButHarmlessCharacters() {
        val log = SyncLog(app)
        log.add(entry(1).copy(result = SyncWord.FAILED, cause = "me@example.test, https://x/y?z=1"))
        val line = file.readLines().single()
        assertEquals(11, line.split(',').size)
        assertFalse(line, "@" in line || "/" in line || "?" in line || ":" in line)
        assertEquals("me-example.test--https---x-y-z-1", log.entries().single().cause)
    }
}
