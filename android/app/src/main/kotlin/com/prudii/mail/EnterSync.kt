package com.prudii.mail

/**
 * Decides when opening the app starts a fetch: at the start and when the app comes back from the background,
 * not after a turn of the device or a change of the screen. A short lock stops a double start.
 */
class EnterSync(private val lockMillis: Long = LOCK_MILLIS) {
    private var inForeground = false
    private var last = Long.MIN_VALUE

    /** The app comes on the screen; true if the accounts are to be fetched now. */
    @Synchronized
    fun entered(now: Long, hasNetwork: Boolean): Boolean {
        val fresh = !inForeground
        inForeground = true
        if (!fresh || !hasNetwork) return false
        if (last != Long.MIN_VALUE && now - last in 0 until lockMillis) return false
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
