package com.prudii.mail

import android.content.Context
import android.content.SharedPreferences
import com.prudii.mail.data.DEFAULT_FOLDER_ORDER
import com.prudii.mail.data.MailSort
import com.prudii.mail.data.SidebarOrder
import com.prudii.mail.data.readFolderOrder
import com.prudii.mail.data.withShown
import com.prudii.mail.data.db.FolderRole
import org.json.JSONArray
import org.json.JSONException
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Accent
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.COMPOSE_SIZES
import com.prudii.mail.ui.ComposeFont
import com.prudii.mail.ui.DEFAULT_COMPOSE_SIZE
import com.prudii.mail.ui.DEFAULT_UNDO_SECONDS
import com.prudii.mail.ui.UNDO_SECONDS
import com.prudii.mail.ui.Density
import com.prudii.mail.ui.MailTextSize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What an account writes under a mail: the name in From, the signature, and where the signature is added. Name and signature
 * are the user's own text; this is the one place where such texts are kept in settings, and they are never logged.
 */
data class SenderSettings(
    val name: String = "",
    val signature: String = "",
    val onNew: Boolean = true,
    val onReply: Boolean = true,
) {
    override fun toString() = "SenderSettings(redacted)"
}

/** Longest signature, in characters. */
const val SIGNATURE_MAX = 2000

/** The longest name for sending, in characters. */
const val SENDER_NAME_MAX = 100

/** The signature that goes into a draft of this kind; empty if there is none or the switch is off. */
fun SenderSettings.signatureFor(kind: com.prudii.mail.data.db.DraftKind): String = if (signatureOn(kind)) signature.trim() else ""

/** Whether the switch for new mails (or for replies and forwards) is on; it counts for text and HTML signatures alike. */
fun SenderSettings.signatureOn(kind: com.prudii.mail.data.db.DraftKind): Boolean =
    if (kind == com.prudii.mail.data.db.DraftKind.NEW) onNew else onReply

/** File "app-settings". Unknown values fall back to the default. */
class AppSettings(context: Context) : SharedPreferences.OnSharedPreferenceChangeListener {
    private val prefs: SharedPreferences = (context.applicationContext ?: context)
        .getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private val counter = MutableStateFlow(0)

    /** Counts up whenever anything in the file changes, so that screens follow a setting at once. */
    val changes: StateFlow<Int> = counter.asStateFlow()

    // The preferences hold their listeners only weakly, so the listener is this object, which the app keeps. A lambda in a
    // private field was not enough: R8 deletes a field that is only written, and the lambda was collected after a while,
    // after which no switch showed a change any more.
    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        counter.value++
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(this)
    }

    var darkMode: DarkMode
        get() = enumOf(DARK_MODE, DarkMode.SYSTEM)
        set(value) = prefs.edit().putString(DARK_MODE, value.name).apply()

    /** The accent colour. The old key "palette" held TERRACOTTA or SYSTEM, which are still valid names. */
    var accent: Accent
        get() = enumOf(ACCENT, enumOf(PALETTE, Accent.TERRACOTTA))
        set(value) = prefs.edit().putString(ACCENT, value.name).apply()

    /** Height of the mail rows. */
    var density: Density
        get() = enumOf(DENSITY, Density.MEDIUM)
        set(value) = prefs.edit().putString(DENSITY, value.name).apply()

    /** 12 or 24 hours, or as the device. */
    var clock: ClockMode
        get() = enumOf(CLOCK, ClockMode.SYSTEM)
        set(value) = prefs.edit().putString(CLOCK, value.name).apply()

    /** Size of the text of a mail. */
    var mailTextSize: MailTextSize
        get() = enumOf(MAIL_TEXT_SIZE, MailTextSize.P100)
        set(value) = prefs.edit().putString(MAIL_TEXT_SIZE, value.name).apply()

    /** Seconds a sent mail waits so that it can be taken back; 0: it goes out at once. Not used for moving and deleting. */
    var undoSendSeconds: Int
        get() = try {
            prefs.getInt(UNDO_SEND, DEFAULT_UNDO_SECONDS).takeIf { it in UNDO_SECONDS } ?: DEFAULT_UNDO_SECONDS
        } catch (_: ClassCastException) {
            DEFAULT_UNDO_SECONDS
        }
        set(value) = prefs.edit().putInt(UNDO_SEND, if (value in UNDO_SECONDS) value else DEFAULT_UNDO_SECONDS).apply()

    /** Font of mails that are written. */
    var composeFont: ComposeFont
        get() = enumOf(COMPOSE_FONT, ComposeFont.PRUDII)
        set(value) = prefs.edit().putString(COMPOSE_FONT, value.name).apply()

    /** Size of the font of mails that are written, in pt. */
    var composeSizePt: Int
        get() = try {
            prefs.getInt(COMPOSE_SIZE, DEFAULT_COMPOSE_SIZE).takeIf { it in COMPOSE_SIZES } ?: DEFAULT_COMPOSE_SIZE
        } catch (_: ClassCastException) {
            DEFAULT_COMPOSE_SIZE
        }
        set(value) = prefs.edit().putInt(COMPOSE_SIZE, if (value in COMPOSE_SIZES) value else DEFAULT_COMPOSE_SIZE).apply()

    /** One switch above all accounts; the choice of each account is not touched by it. */
    var allNotificationsOff: Boolean
        get() = bool(ALL_NOTIFY_OFF, false)
        set(value) = prefs.edit().putBoolean(ALL_NOTIFY_OFF, value).apply()

    var swipeRight: SwipeAction
        get() = enumOf(SWIPE_RIGHT, SwipeAction.ARCHIVE)
        set(value) = prefs.edit().putString(SWIPE_RIGHT, value.name).apply()

    var swipeLeft: SwipeAction
        get() = enumOf(SWIPE_LEFT, SwipeAction.DELETE)
        set(value) = prefs.edit().putString(SWIPE_LEFT, value.name).apply()

    /** Whether tracking parameters are cut from links that are opened. There is no switch for the trackers in mails. */
    var stripTracking: Boolean
        get() = bool(STRIP_TRACKING, true)
        set(value) = prefs.edit().putBoolean(STRIP_TRACKING, value).apply()

    /** Whether the inboxes leave starred mails to the starred list. Nothing changes on the server. */
    var hideStarredInInbox: Boolean
        get() = bool(HIDE_STARRED, false)
        set(value) = prefs.edit().putBoolean(HIDE_STARRED, value).apply()

    /** Whether every folder shows its unread mails, not only the inbox. */
    var countAllFolders: Boolean
        get() = bool(COUNT_ALL, false)
        set(value) = prefs.edit().putBoolean(COUNT_ALL, value).apply()

    /** Whether spam and trash show how many mails lie in them. */
    var countCleanup: Boolean
        get() = bool(COUNT_CLEANUP, true)
        set(value) = prefs.edit().putBoolean(COUNT_CLEANUP, value).apply()

    /** Whether the starred mails show how many there are. */
    var countStarred: Boolean
        get() = bool(COUNT_STARRED, false)
        set(value) = prefs.edit().putBoolean(COUNT_STARRED, value).apply()

    /** The order of the mail lists. */
    var mailSort: MailSort
        get() = enumOf(MAIL_SORT, MailSort.DATE_DESC)
        set(value) = prefs.edit().putString(MAIL_SORT, value.name).apply()

    /** The order of the fixed folders in the sidebar, for all accounts. A damaged or missing value is the default order. */
    var folderOrder: List<FolderRole>
        get() = try {
            val saved = prefs.getString(FOLDER_ORDER, null)
            if (saved == null) DEFAULT_FOLDER_ORDER else readFolderOrder(saved.split(','))
        } catch (_: ClassCastException) {
            DEFAULT_FOLDER_ORDER
        }
        set(value) = prefs.edit().putString(FOLDER_ORDER, readFolderOrder(value.map { it.name }).joinToString(",") { it.name }).apply()

    /** The paths of the own folders of an account, in the order the user gave them; empty if there is none. */
    fun ownFolders(accountId: String): List<String> =
        try {
            val json = JSONArray(prefs.getString(ownKey(accountId), null) ?: "[]")
            (0 until json.length()).mapNotNull { json.optString(it, "").takeIf { path -> path.isNotEmpty() } }.distinct()
        } catch (_: ClassCastException) {
            emptyList()
        } catch (_: JSONException) {
            emptyList()
        }

    fun setOwnFolders(accountId: String, paths: List<String>) {
        val edit = prefs.edit()
        val clean = paths.filter { it.isNotEmpty() }.distinct()
        if (clean.isEmpty()) edit.remove(ownKey(accountId)) else edit.putString(ownKey(accountId), JSONArray(clean).toString())
        edit.apply()
    }

    /** The order the user gave to the folders that are shown; a folder that is not there just now keeps its place. */
    fun arrangeOwnFolders(accountId: String, shown: List<String>) {
        val saved = ownFolders(accountId)
        setOwnFolders(accountId, (saved + shown.filterNot { it in saved }).withShown(shown))
    }

    /** The whole sidebar order as it is saved; [accountIds] are the accounts whose own folders are wanted. */
    fun sidebarOrder(accountIds: Collection<String>): SidebarOrder =
        SidebarOrder(folderOrder, accountIds.associateWith { ownFolders(it) }.filterValues { it.isNotEmpty() })

    /** Back to the default order of the folders, fixed and own. The order of the accounts is the store's. */
    fun resetFolderOrder() {
        val edit = prefs.edit().remove(FOLDER_ORDER)
        prefs.all.keys.filter { it.startsWith(OWN_FOLDERS) }.forEach { edit.remove(it) }
        edit.apply()
    }

    /** Pictures from the internet, for each account; off until the user allows them. */
    fun remoteImages(accountId: String): Boolean = bool(imagesKey(accountId), false)

    fun setRemoteImages(accountId: String, on: Boolean) = prefs.edit().putBoolean(imagesKey(accountId), on).apply()

    fun notify(accountId: String): Boolean = bool(notifyKey(accountId), true)

    fun setNotify(accountId: String, on: Boolean) = prefs.edit().putBoolean(notifyKey(accountId), on).apply()

    /** The account a mail was last written from; null: none yet. */
    var lastSender: String?
        get() = try {
            prefs.getString(LAST_SENDER, null)
        } catch (_: ClassCastException) {
            null
        }
        set(value) = prefs.edit().apply { if (value == null) remove(LAST_SENDER) else putString(LAST_SENDER, value) }.apply()

    /** Whether the lock screen may show sender and subject. */
    var lockScreenDetails: Boolean
        get() = bool(LOCK_DETAILS, false)
        set(value) = prefs.edit().putBoolean(LOCK_DETAILS, value).apply()

    /** The last searches, newest first. Not a secret, but never written to the log. */
    var recentSearches: List<String>
        get() = try {
            prefs.getString(RECENT, "").orEmpty().split('\n').filter { it.isNotBlank() }.take(MAX_SEARCHES)
        } catch (_: ClassCastException) {
            emptyList()
        }
        set(value) = prefs.edit().putString(RECENT, value.take(MAX_SEARCHES).joinToString("\n")).apply()

    /** What the outbox notification has told about an account, one entry for each mail and state. Ids only, no content. */
    fun outboxTold(accountId: String): Set<String> =
        try {
            prefs.getStringSet(toldKey(accountId), null).orEmpty().toSet()
        } catch (_: ClassCastException) {
            emptySet()
        }

    fun setOutboxTold(accountId: String, told: Set<String>) {
        val edit = prefs.edit()
        if (told.isEmpty()) edit.remove(toldKey(accountId)) else edit.putStringSet(toldKey(accountId), told)
        edit.apply()
    }

    /** Name, signature and the two switches of an account. A wrongly typed value is the default. */
    fun sender(accountId: String): SenderSettings = SenderSettings(
        name = text(NAME + accountId), signature = text(SIGNATURE + accountId),
        onNew = bool(SIGNATURE_NEW + accountId, true), onReply = bool(SIGNATURE_REPLY + accountId, true),
    )

    fun setSender(accountId: String, settings: SenderSettings) {
        val edit = prefs.edit()
        val name = settings.name.filterNot { it == '\n' || it == '\r' }.take(SENDER_NAME_MAX).trim()
        if (name.isEmpty()) edit.remove(NAME + accountId) else edit.putString(NAME + accountId, name)
        val signature = settings.signature.take(SIGNATURE_MAX)
        if (signature.isBlank()) edit.remove(SIGNATURE + accountId) else edit.putString(SIGNATURE + accountId, signature)
        edit.putBoolean(SIGNATURE_NEW + accountId, settings.onNew).putBoolean(SIGNATURE_REPLY + accountId, settings.onReply)
        edit.apply()
    }

    private fun text(key: String): String =
        try {
            prefs.getString(key, "").orEmpty()
        } catch (_: ClassCastException) {
            ""
        }

    /** The account is gone: so are its settings. */
    fun forget(accountId: String) {
        prefs.edit().remove(notifyKey(accountId)).remove(imagesKey(accountId)).remove(toldKey(accountId)).remove(ownKey(accountId))
            .remove(NAME + accountId).remove(SIGNATURE + accountId).remove(SIGNATURE_NEW + accountId).remove(SIGNATURE_REPLY + accountId)
            .apply()
        if (lastSender == accountId) lastSender = null
    }

    private fun bool(key: String, default: Boolean): Boolean =
        try {
            prefs.getBoolean(key, default)
        } catch (_: ClassCastException) {
            default
        }

    /** An unknown or wrongly typed value is the default. */
    private fun <T : Enum<T>> enumOf(key: String, default: T): T =
        try {
            val name = prefs.getString(key, null)
            default.declaringJavaClass.enumConstants.firstOrNull { it.name == name } ?: default
        } catch (_: ClassCastException) {
            default
        }

    private fun imagesKey(accountId: String) = "images:$accountId"

    private fun notifyKey(accountId: String) = "notify:$accountId"

    private fun ownKey(accountId: String) = OWN_FOLDERS + accountId

    private fun toldKey(accountId: String) = "outbox_told:$accountId"

    private companion object {
        const val FILE = "app-settings"
        const val LOCK_DETAILS = "lock_screen_details"
        const val DARK_MODE = "dark_mode"
        const val PALETTE = "palette"
        const val ACCENT = "accent_color"
        const val DENSITY = "density"
        const val CLOCK = "clock"
        const val MAIL_TEXT_SIZE = "mail_text_size"
        const val UNDO_SEND = "undo_send_delay"
        const val COMPOSE_FONT = "compose_font"
        const val COMPOSE_SIZE = "compose_size_pt"
        const val ALL_NOTIFY_OFF = "all_notifications_off"
        const val SWIPE_RIGHT = "swipe_right"
        const val SWIPE_LEFT = "swipe_left"
        const val STRIP_TRACKING = "strip_tracking"
        const val HIDE_STARRED = "hide_starred_in_inbox"
        const val COUNT_ALL = "count_all_folders"
        const val COUNT_CLEANUP = "count_cleanup_folders"
        const val COUNT_STARRED = "count_starred"
        const val MAIL_SORT = "mail_sort"
        const val FOLDER_ORDER = "folder_order"
        const val OWN_FOLDERS = "own_folders:"
        const val RECENT = "recent_searches"
        const val LAST_SENDER = "last_sender"
        const val MAX_SEARCHES = 10
        const val NAME = "sender_name:"
        const val SIGNATURE = "signature:"
        const val SIGNATURE_NEW = "signature_new:"
        const val SIGNATURE_REPLY = "signature_reply:"
    }
}
