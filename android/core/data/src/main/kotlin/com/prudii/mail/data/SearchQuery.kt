package com.prudii.mail.data

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import com.prudii.mail.data.db.FolderRole
import kotlinx.coroutines.flow.Flow

/** Narrows a search. [from] names a kind of folder that is searched although it is normally left out (spam, trash). */
data class SearchFilter(
    val accountId: String? = null, val since: Long? = null, val unread: Boolean = false, val withFiles: Boolean = false,
    val from: FolderRole? = null,
)

private const val MAX_WORDS = 8
private const val MAX_WORD = 64
private const val MAX_INPUT = 1_000
private val SEPARATORS = Regex("[\\s\\p{Cntrl}]+")
private val CJK = setOf(
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL,
)

/** What the search looks at: the words of the input, cut to a size the database takes. Empty if there is nothing to search for. */
fun searchWords(input: String): List<String> =
    input.take(MAX_INPUT).split(SEPARATORS).filter { word -> word.any { it.isLetterOrDigit() } }.take(MAX_WORDS).map { it.take(MAX_WORD) }

/** True if the input holds characters that the word splitter of the index does not separate. */
fun needsLike(input: String): Boolean = input.take(MAX_INPUT).any { Character.UnicodeScript.of(it.code) in CJK }

/** An FTS4 MATCH expression: every word is quoted and searched as a word beginning, all must occur. Null: nothing to search for. */
fun ftsQuery(input: String): String? {
    val words = searchWords(input)
    if (words.isEmpty()) return null
    return words.joinToString(" ") { "\"" + it.replace("\"", "\"\"") + "*\"" }
}

/** LIKE patterns (escape character `\`), one per word, for input the index cannot split. Three are always given; spare ones match everything. */
internal fun likePatterns(input: String): List<String> {
    val words = searchWords(input).take(3)
    return List(3) { i -> words.getOrNull(i)?.let { "%" + it.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%" } ?: "%" }
}

private const val PAGE = 50

/** The mails on this device that match [input]. Newest first; spam and trash only if [SearchFilter.from] asks. */
fun MailRepository.search(input: String, filter: SearchFilter): Flow<PagingData<MailRow>> =
    Pager(PagingConfig(PAGE, enablePlaceholders = false)) { searchSource(input, filter) }.flow
