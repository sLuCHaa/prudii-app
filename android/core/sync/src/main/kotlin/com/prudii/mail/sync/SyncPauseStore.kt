package com.prudii.mail.sync

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap

/** Accounts that must not be fetched at the moment. Survives the end of the process. */
class SyncPauseStore(
    context: Context,
    private val clock: () -> Long = System::currentTimeMillis,
    /** [needed] is true when the login turned from good to needed, false when it was renewed or the account deleted. */
    private val onLogin: (accountId: String, needed: Boolean) -> Unit = { _, _ -> },
) {
    private val prefs = context.getSharedPreferences("sync-pauses", Context.MODE_PRIVATE)
    private val loginVersions = ConcurrentHashMap<String, Int>()

    fun needsLogin(accountId: String): Boolean = prefs.getBoolean(loginKey(accountId), false)

    /** When the login was refused first; null if it was not, or if that was before Prudii kept the time. */
    fun loginSince(accountId: String): Long? =
        prefs.getLong(loginAtKey(accountId), 0).takeIf { it > 0 }

    /** Call this after new credentials were saved, or when the account was deleted. */
    @Synchronized
    fun loginChanged(accountId: String) {
        loginVersions.merge(accountId, 1, Int::plus)
        save {
            remove(loginKey(accountId))
            remove(loginAtKey(accountId))
            remove(holdKey(accountId))
            remove(heldAtKey(accountId))
            remove(missedKey(accountId))
            remove(fullKey(accountId))
        }
        announce(accountId, false)
    }

    /** Changes with every [loginChanged]: tells results of an old login from those of the new one. */
    fun loginVersion(accountId: String): Int = loginVersions[accountId] ?: 0

    /**
     * The server refused the login. [versionBeforeTheCall] is [loginVersion] as read BEFORE the call that was
     * refused; the pause is ignored if the login changed since, because the result is about the old one: then false.
     */
    fun loginRejected(accountId: String, versionBeforeTheCall: Int): Boolean = pauseForLogin(accountId, versionBeforeTheCall)

    @Synchronized
    internal fun pauseForLogin(accountId: String, version: Int): Boolean {
        if (version != loginVersion(accountId)) return false
        if (needsLogin(accountId)) return true
        save {
            putBoolean(loginKey(accountId), true)
            putLong(loginAtKey(accountId), clock())
        }
        announce(accountId, true)
        return true
    }

    // Called under the lock, so that "needed" and "renewed" reach [onLogin] in the order they happened.
    // The pause is on disk by now; a failing listener must not undo it.
    private fun announce(accountId: String, needed: Boolean) {
        try {
            onLogin(accountId, needed)
        } catch (_: Exception) {
        }
    }

    /** A fetch was dropped because the account was on hold: it is made up for when the break ends. */
    @Synchronized
    fun missed(accountId: String) {
        save { putBoolean(missedKey(accountId), true) }
    }

    fun hasMissed(accountId: String): Boolean = prefs.getBoolean(missedKey(accountId), false)

    /** A Wi-Fi-only account was skipped on mobile data: it is fetched once when Wi-Fi returns. */
    @Synchronized
    fun waitForWifi(accountId: String) {
        save { putBoolean("wifi:$accountId", true) }
    }

    fun waitingForWifi(): Set<String> =
        prefs.all.filter { (key, value) -> key.startsWith("wifi:") && value == true }.keys.map { it.removePrefix("wifi:") }.toSet()

    @Synchronized
    fun gotWifi(accountId: String) {
        if (prefs.contains("wifi:$accountId")) save { remove("wifi:$accountId") }
    }

    /** A fetch took place after the break. */
    @Synchronized
    fun fetched(accountId: String) {
        if (hasMissed(accountId)) save { remove(missedKey(accountId)) }
    }

    /** The server asks for a break until [notBefore]. Ignored if the login changed since [version] was read. */
    @Synchronized
    fun hold(accountId: String, notBefore: Long, now: Long, version: Int) {
        if (version != loginVersion(accountId)) return
        save {
            putLong(holdKey(accountId), notBefore)
            putLong(heldAtKey(accountId), now)
        }
    }

    fun isOnHold(accountId: String, now: Long): Boolean {
        val clockMovedBack = now < prefs.getLong(heldAtKey(accountId), 0)
        return !clockMovedBack && prefs.getLong(holdKey(accountId), 0) > now
    }

    /** End of the last hold, epoch millis; 0 if there was none. */
    internal fun heldUntil(accountId: String): Long = prefs.getLong(holdKey(accountId), 0)

    /** When the last complete fetch of the account began; null if unknown. */
    fun fullRunAt(accountId: String): Long? = prefs.getLong(fullKey(accountId), 0).takeIf { it > 0 }

    @Synchronized
    fun markFullRun(accountId: String, at: Long) {
        save { putLong(fullKey(accountId), at) }
    }

    /** Until when fetching was slowed on purpose by power save; 0 if never. Moves on while the mode lasts. */
    internal fun slowUntil(): Long = prefs.getLong(SLOW_KEY, 0)

    /** Power save is on at [now]. */
    @Synchronized
    internal fun slowUntil(now: Long) {
        // The state is read often; a minute of lag does no harm and saves writes to the disk.
        if (now - slowUntil() >= 60_000L || now < slowUntil()) save { putLong(SLOW_KEY, now) }
    }

    // commit, not apply: a pause must be on disk before the process may end.
    @SuppressLint("ApplySharedPref")
    private fun save(change: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(change).commit()
    }

    private companion object {
        const val SLOW_KEY = "slowUntil"
    }

    private fun loginKey(id: String) = "login:$id"
    private fun loginAtKey(id: String) = "loginAt:$id"
    private fun holdKey(id: String) = "hold:$id"
    private fun heldAtKey(id: String) = "heldAt:$id"
    private fun missedKey(id: String) = "missed:$id"
    private fun fullKey(id: String) = "full:$id"
}
