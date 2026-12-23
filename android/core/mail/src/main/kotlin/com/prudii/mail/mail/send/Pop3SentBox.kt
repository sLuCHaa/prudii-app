package com.prudii.mail.mail.send

import android.database.sqlite.SQLiteException
import com.prudii.mail.data.AccountLocks
import com.prudii.mail.data.MailFlags
import com.prudii.mail.mail.pop3.Pop3Store
import com.prudii.mail.mail.pop3.SENT_SOURCE_PREFIX
import com.prudii.mail.mail.pop3.parseRawMail
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * POP3 has no Sent folder on the server: the copy lives on the device, as a read mail in "Sent" with its source file.
 * There is nothing to look at, so the app asks the user at once.
 */
class Pop3SentBox(
    private val pop3: Pop3Store,
    private val locks: AccountLocks,
    private val clock: () -> Long = System::currentTimeMillis,
) : SentBox {
    override val canLook = false

    override suspend fun find(mail: OutgoingMail): Lookup = Lookup.UNKNOWN

    override suspend fun file(mail: OutgoingMail): Filed = locks.withAccount(mail.accountId) {
        val account = mail.accountId
        // The same name for the same mail: a second call finds the first one's file and row.
        val name = SENT_SOURCE_PREFIX + UUID.nameUUIDFromBytes(mail.messageId.toByteArray()) + ".eml"
        try {
            if (pop3.hasSource(account, name)) return@withAccount Filed.DONE
            val stored = pop3.files.write(account, name) { writeCopy(mail, it) }
            var saved = false
            try {
                val parsed = parseRawMail(pop3.files.file(account, name), name.removeSuffix(".eml"), clock())
                // Cancelled after the commit, the file would be deleted although a row refers to it.
                withContext(NonCancellable) {
                    pop3.saveSent(account, stored, parsed.copy(flags = MailFlags(read = true, starred = false)))
                    saved = true
                }
                Filed.DONE
            } catch (e: Throwable) {
                // No row refers to the file: it must not stay behind, whatever went wrong.
                // The cancellation can also surface when the committed save resumes: then the row keeps its file.
                if (!saved) pop3.files.delete(account, name)
                throw e
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            Filed.LATER
        } catch (_: SQLiteException) {
            Filed.LATER
        }
    }
}
