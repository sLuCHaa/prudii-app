package com.prudii.mail.data

import android.content.SharedPreferences
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.MailEntity
import com.prudii.mail.rules.HeaderSignals
import com.prudii.mail.rules.LinkCheck
import com.prudii.mail.rules.ScamCheck
import com.prudii.mail.rules.ScamContext
import com.prudii.mail.rules.ScamLevel
import com.prudii.mail.rules.ScamMail
import com.prudii.mail.rules.ScamReason
import com.prudii.mail.rules.domainOf
import com.prudii.mail.rules.registrableDomain
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

private const val ALLOWED_KEY = "scam_allowed"
private const val MIN_ADDRESS_MAILS = 2
private const val MIN_DOMAIN_MAILS = 3
private const val SETTLE_MILLIS = 7L * 24 * 3600 * 1000
private val ADDRESS = Regex("[A-Za-z0-9._%+'-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")

/**
 * Runs the scam check on inbox mails and keeps the result in the mail row (as on the PC). What the check knows about the user
 * (own domains, known senders) comes from the stored mails; the senders the user trusts live in [settings].
 */
class ScamStore internal constructor(
    private val db: AppDatabase,
    private val settings: SharedPreferences,
    private val clock: () -> Long,
    /** Test hook: called before each mail is checked. */
    private val beforeCheck: (Long) -> Unit,
) {
    constructor(db: AppDatabase, settings: SharedPreferences, clock: () -> Long) : this(db, settings, clock, {})

    /** The addresses of the user's accounts; set by the app. Mails in Sent add their senders. */
    var ownAddresses: () -> List<String> = { emptyList() }

    private fun allowed(): Set<String> = settings.getStringSet(ALLOWED_KEY, emptySet()).orEmpty().toSet()

    internal suspend fun context(): ScamContext {
        val dao = db.mailDao()
        val sent = dao.sentMails()
        val ownAddresses = (ownAddresses() + sent.map { it.sender }).map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val own = ownAddresses.mapNotNull { domainOf(it) }.map(::registrableDomain).toSet()
        val correspondents = sent.flatMap { row -> ADDRESS.findAll(row.recipients).map { it.value.lowercase() }.toList() }.toSet()
        val counts = dao.senderCounts(clock() - SETTLE_MILLIS)
        val addresses = counts.filter { it.mails >= MIN_ADDRESS_MAILS }.map { it.address }.toSet()
        val byDomain = HashMap<String, Int>()
        for (c in counts) domainOf(c.address)?.let { byDomain.merge(registrableDomain(it), c.mails, Int::plus) }
        val domains = byDomain.filterValues { it >= MIN_DOMAIN_MAILS }.keys
        val known = correspondents + addresses + ownAddresses
        return ScamContext(own, domains + own + correspondents.mapNotNull { domainOf(it) }.map(::registrableDomain), known, allowed())
    }

    /** Checks up to [limit] inbox mails not yet checked, newest first. Returns how many were checked. A mail that fails stays unchecked. */
    suspend fun checkPending(accountId: String, limit: Int = 500): Int {
        val mails = db.mailDao().unchecked(accountId, limit)
        if (mails.isEmpty()) return 0
        return checkAll(mails)
    }

    private suspend fun checkAll(mails: List<MailEntity>): Int {
        val context = context()
        var done = 0
        for (mail in mails) {
            try {
                beforeCheck(mail.id)
                check(mail, context)
                done++
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Left unchecked; the next fetch tries again.
            }
        }
        return done
    }

    private suspend fun check(mail: MailEntity, context: ScamContext) {
        val dao = db.mailDao()
        val headers = mail.headers
        val result = ScamCheck.check(ScamMail(mail.fromName, mail.fromAddress, mail.replyTo, headers), context)
        var level = result.level
        val reasons = result.reasons.toMutableList()
        val trusted = mail.fromAddress.trim().lowercase() in context.allowed
        if (!trusted) {
            val html = dao.bodyOf(mail.id)?.html
            if (!html.isNullOrBlank()) {
                val found = LinkCheck.mismatches(html, HeaderSignals.parse(headers).isBulk)
                if (found.isNotEmpty()) {
                    reasons += found.filter { it !in reasons }
                    level = ScamLevel.WARNING
                }
            }
        }
        dao.setScam(mail.id, level.name.lowercase(), reasonsJson(reasons))
    }

    /** Checks one inbox mail again, e.g. when it is opened and its HTML has come late. Other folders are left alone. */
    suspend fun recheck(mailId: Long) {
        val dao = db.mailDao()
        val mail = dao.byId(mailId) ?: return
        if (db.folderDao().folder(mail.folderId)?.role != FolderRole.INBOX) return
        try {
            check(mail, context())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The old result stands.
        }
    }

    /** The user trusts this mail's sender: all mails of that sender are checked again, without the link rule. */
    suspend fun allowSender(mailId: Long) {
        val mail = db.mailDao().byId(mailId) ?: return
        val sender = mail.fromAddress.trim().lowercase()
        if (sender.isEmpty()) return
        settings.edit().putStringSet(ALLOWED_KEY, allowed() + sender).commit()
        val dao = db.mailDao()
        dao.resetScam(sender)
        val ids = dao.inboxIdsOf(sender)
        if (ids.isNotEmpty()) checkAll(dao.byIds(ids))
    }

    override fun toString() = "ScamStore(redacted)"

    companion object {
        fun reasonsJson(reasons: List<ScamReason>): String = JSONArray().also { array ->
            for (r in reasons) array.put(JSONObject().put("code", r.code).put("params", JSONObject(r.params as Map<*, *>)))
        }.toString()

        fun reasonsOf(json: String): List<ScamReason> = try {
            val array = JSONArray(json)
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                val p = o.optJSONObject("params")
                ScamReason(o.getString("code"), p?.keys()?.asSequence()?.associateWith { p.optString(it) }.orEmpty())
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
