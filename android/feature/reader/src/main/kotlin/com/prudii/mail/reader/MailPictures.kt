package com.prudii.mail.reader

import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.rules.OwnPart
import com.prudii.mail.rules.OwnPictures
import com.prudii.mail.rules.PictureSource

/**
 * Gives the pictures of one mail their addresses at [INLINE_HOST]: `<n>` for the n-th of [parts], `r<n>` for the n-th outside
 * address met (see [remoteUrls]). `?b` marks a background; `t=<attempt>` makes a new try a new address, so nothing is taken from a memory.
 */
internal class MailPictures(parts: List<AttachmentInfo>, private val attempt: Int = 0) : PictureSource {
    private val own = OwnPictures(parts.map { OwnPart(it.name, it.mime, it.contentId, it.location) })
    private val outside = ArrayList<String>()

    /** The outside addresses in the order of their numbers. */
    val remoteUrls: List<String> get() = outside

    override fun own(ref: String, alt: String, background: Boolean): String? =
        own.find(ref, alt)?.let { address(it.toString(), background) }

    override fun remote(url: String, background: Boolean): String {
        var n = outside.indexOf(url)
        if (n < 0) {
            outside += url
            n = outside.size - 1
        }
        return address("r$n", background)
    }

    private fun address(id: String, background: Boolean): String {
        val query = listOfNotNull("b".takeIf { background }, "t=$attempt".takeIf { attempt > 0 }).joinToString("&")
        return INLINE_HOST + id + if (query.isEmpty()) "" else "?$query"
    }
}
