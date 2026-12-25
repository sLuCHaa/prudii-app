package com.prudii.mail.data.db

import androidx.room.withTransaction
import com.prudii.mail.data.AccountKind

/** Same palette as the desktop settings, as opaque ARGB. */
val ACCOUNT_COLORS: List<Int> = listOf(
    0xFF3B82F6, 0xFF8B5CF6, 0xFFEC4899, 0xFFEF4444, 0xFFF97316,
    0xFFEAB308, 0xFF22C55E, 0xFF14B8A6, 0xFF06B6D4, 0xFF6B7280,
).map { it.toInt() }

/** [color] null: the mirror keeps the colour it has, or picks the first free one. */
data class AccountInfo(val id: String, val kind: AccountKind, val name: String, val color: Int? = null,
    /** Place in the whole list of the settings, which is the source of the order; the row only mirrors it. */
    val position: Int = 0,
)

class AccountMirror(private val db: AppDatabase) {
    /** Adds and updates, never deletes. */
    suspend fun update(accounts: List<AccountInfo>) {
        db.withTransaction {
            val dao = db.accountDao()
            val known = dao.accounts().associateBy { it.id }.toMutableMap()
            for (info in accounts) {
                val old = known[info.id]
                if (old != null) {
                    val changed = old.copy(kind = info.kind, name = info.name, color = info.color ?: old.color, position = info.position)
                    if (changed != old) dao.updateAccount(changed)
                } else {
                    val used = known.values.map { it.color }.toSet()
                    val color = info.color ?: ACCOUNT_COLORS.firstOrNull { it !in used } ?: ACCOUNT_COLORS[known.size % ACCOUNT_COLORS.size]
                    val created = AccountEntity(info.id, info.kind, info.name, color, info.position)
                    dao.insertAccount(created)
                    known[info.id] = created
                }
            }
        }
    }

    /** Only when the user deletes the account. */
    suspend fun delete(accountId: String) {
        db.accountDao().deleteAccount(accountId)
    }
}
