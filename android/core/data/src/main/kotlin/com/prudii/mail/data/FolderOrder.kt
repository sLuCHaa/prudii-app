package com.prudii.mail.data

import com.prudii.mail.data.db.FolderRole

/** The order of the fixed folders in the sidebar. The inbox and the starred mails are not in it: they always stand on top. */
val DEFAULT_FOLDER_ORDER: List<FolderRole> = listOf(
    FolderRole.SENT, FolderRole.DRAFTS, FolderRole.ARCHIVE, FolderRole.SPAM, FolderRole.TRASH, FolderRole.IMPORTANT, FolderRole.ALL,
)

/** The saved order of the folders: fixed ones for all accounts, own ones by their path for each account. */
data class SidebarOrder(
    val folders: List<FolderRole> = DEFAULT_FOLDER_ORDER,
    /** Account ID to the paths of its own folders. Folders without a place come last. */
    val own: Map<String, List<String>> = emptyMap(),
)

/** Unknown, double and unsortable names are skipped; roles that are missing come last, in the default order. Never throws. */
fun readFolderOrder(names: List<String>): List<FolderRole> {
    val read = names.mapNotNull { name -> DEFAULT_FOLDER_ORDER.firstOrNull { it.name == name.trim() } }.distinct()
    return read + DEFAULT_FOLDER_ORDER.filterNot { it in read }
}

/** Only the entries in [shown] swap their places, in the order of [shown]; the others keep theirs. */
fun <T> List<T>.withShown(shown: List<T>): List<T> {
    val inList = shown.filter { it in this }
    var next = 0
    return map { if (it in inList) inList[next++] else it }
}

/** Stable: entries named in [saved] come first, in that order; the others follow in their old order. */
fun <T> List<T>.orderedBy(saved: List<String>, key: (T) -> String): List<T> {
    val place = HashMap<String, Int>()
    saved.forEachIndexed { index, name -> place.putIfAbsent(name, index) }
    return sortedBy { place[key(it)] ?: Int.MAX_VALUE }
}
