package com.prudii.mail

/**
 * Decides when opening the app starts a fetch: at the start and when the app comes back from the background,
 * not after a turn of the device or a change of the screen. A lock stops a double start: at least [lockMillis]
 * (3 seconds), longer if the user chose so.
 */
class EnterSync(private val lockMillis: Long = LOCK_MILLIS) {
    private var inForeground = false
    private var last = Long.MIN_VALUE

    /**
     * The app comes on the screen; true if the accounts are to be fetched now. [chosenLockMillis] is the lock the
     * user chose (0: only the short one). A [coldStart] ignores the chosen lock, but not the short one.
     */
    @Synchronized
    fun entered(now: Long, hasNetwork: Boolean, chosenLockMillis: Long = 0, coldStart: Boolean = false): Boolean {
        val fresh = !inForeground
        inForeground = true
        if (!fresh || !hasNetwork) return false
        val lock = if (coldStart) lockMillis else maxOf(lockMillis, chosenLockMillis)
        if (last != Long.MIN_VALUE && now - last in 0 until lock) return false
        last = now
        return true
    }

    /** The last screen was stopped; [changingConfiguration] is a turn of the device, which keeps the app in front. */
    @Synchronized
    fun stopped(changingConfiguration: Boolean) {
        if (!changingConfiguration) inForeground = false
    }

    companion object {
        const val LOCK_MILLIS = 3_000L
    }
}
