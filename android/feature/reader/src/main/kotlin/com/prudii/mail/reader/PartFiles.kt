package com.prudii.mail.reader

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.icu.text.MeasureFormat
import android.icu.text.NumberFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.media.ExifInterface
import android.os.ParcelFileDescriptor
import com.prudii.mail.data.db.AttachmentInfo
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers

/** Reading a picture takes much memory for a moment: two at a time, however many the mail has. */
internal val PictureReader = Dispatchers.IO.limitedParallelism(2)

// ---- kinds

/** [color] is the ground of the sign in front of the name, the same in light and dark: white letters are readable on all of them. */
internal enum class PartKind(val color: Long) {
    PICTURE(0xFF6B6B76), PDF(0xFFC2342B), TABLE(0xFF1F7A4D), DOCUMENT(0xFF2B5FB8), OTHER(0xFF6B6B76),
}

private val PICTURES = setOf("image/jpeg", "image/jpg", "image/png", "image/gif", "image/webp")
private val KINDS = mapOf(
    PartKind.PICTURE to setOf("jpg", "jpeg", "png", "gif", "webp"),
    PartKind.PDF to setOf("pdf"),
    PartKind.TABLE to setOf("xls", "xlsx", "xlsm", "ods", "csv", "tsv", "numbers"),
    PartKind.DOCUMENT to setOf("doc", "docx", "odt", "rtf", "txt", "md", "pages", "ppt", "pptx", "odp"),
)

internal fun endingOf(name: String): String = name.trim().substringAfterLast('.', "").lowercase(Locale.ROOT)

/** From the type; many senders give none that says anything, then from the ending of the name. */
internal fun kindOf(part: AttachmentInfo): PartKind {
    val mime = part.mime.trim().lowercase(Locale.ROOT)
    fun has(vararg words: String) = words.any { it in mime }
    return when {
        mime in PICTURES -> PartKind.PICTURE
        mime.startsWith("image/") -> PartKind.OTHER
        has("/pdf", "/x-pdf") -> PartKind.PDF
        // Before the documents: the types of all Office files have "document" in them.
        has("spreadsheet", "ms-excel", "/csv", "comma-separated") -> PartKind.TABLE
        has("msword", "ms-word", "wordprocessing", "opendocument.text", "/rtf", "presentation", "powerpoint", "text/plain") -> PartKind.DOCUMENT
        has("zip", "/x-7z", "/x-rar", "/vnd.rar", "/x-tar") -> PartKind.OTHER
        else -> endingOf(part.name).let { ending -> KINDS.entries.firstOrNull { ending in it.value }?.key } ?: PartKind.OTHER
    }
}

/** What stands on the sign: the real ending of the file, whatever type the sender claims. Null: a paper clip. */
internal fun signOf(part: AttachmentInfo): String? =
    endingOf(part.name).takeIf { e -> e.length in 1..4 && e.all { it in 'a'..'z' || it in '0'..'9' } }?.uppercase(Locale.ROOT)
        ?: "PDF".takeIf { kindOf(part) == PartKind.PDF }

// ---- sizes

private fun unitOf(bytes: Long): Pair<MeasureUnit, Double> = when {
    bytes >= 1_000_000_000 -> MeasureUnit.GIGABYTE to 1e9
    bytes >= 1_000_000 -> MeasureUnit.MEGABYTE to 1e6
    else -> MeasureUnit.KILOBYTE to 1e3
}

private fun number(locale: Locale) = NumberFormat.getInstance(locale).apply { maximumFractionDigits = 1 }

/** "4.8 MB" in the words of the language. */
internal fun sizeText(bytes: Long, locale: Locale): String {
    val (unit, one) = unitOf(bytes)
    val value = if (bytes > 0) max(bytes / one, .1) else 0.0
    return MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT, number(locale)).format(Measure(value, unit))
}

/** The number alone, in the unit of [total]: "3.3" of "4.8 MB". */
internal fun sizeWithin(bytes: Long, total: Long, locale: Locale): String =
    number(locale).apply { minimumFractionDigits = 1 }.format(min(bytes, total) / unitOf(total).second)

// ---- pictures

/** Largest side kept in memory: a 12000 × 9000 picture is read in a smaller size. */
private const val MAX_SIDE = 2048
private const val MAX_TILE_PIXELS = 4_000_000L

/** The least power of two that brings the longer side to [max] or less: at most 2048 x 2048 pixels, 16 MB, in memory. */
internal fun sampleSize(width: Int, height: Int, max: Int = MAX_SIDE): Int {
    var sample = 1
    while (width / sample > max || height / sample > max) sample *= 2
    return sample
}

/** The coarsest size that still covers a tile; a very long picture gets coarser than that rather than fill the memory. */
internal fun tileSample(width: Int, height: Int, tileWidth: Int, tileHeight: Int): Int {
    var sample = 1
    while (width / (sample * 2) >= tileWidth && height / (sample * 2) >= tileHeight) sample *= 2
    while ((width / sample).toLong() * (height / sample) > MAX_TILE_PIXELS) sample *= 2
    return sample
}

/** How the camera was held. Null: upright. */
internal fun turnOf(orientation: Int): Matrix? = when (orientation) {
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Matrix().apply { setScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_180 -> Matrix().apply { setRotate(180f) }
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> Matrix().apply { setScale(1f, -1f) }
    ExifInterface.ORIENTATION_TRANSPOSE -> Matrix().apply { setRotate(90f); postScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_90 -> Matrix().apply { setRotate(90f) }
    ExifInterface.ORIENTATION_TRANSVERSE -> Matrix().apply { setRotate(-90f); postScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_270 -> Matrix().apply { setRotate(-90f) }
    else -> null
}

// The library version would be a new dependency; what it does better concerns Android 7 and older.
@SuppressLint("ExifInterface")
private fun orientationOf(file: File): Int = try {
    ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
} catch (_: Exception) {
    ExifInterface.ORIENTATION_NORMAL
}

/** The whole picture, upright. With a [tile] (width, height) only as large as it takes to cover that. Null: not a picture. */
internal fun readPicture(file: File, tile: Pair<Int, Int>? = null): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null
    else {
        val orientation = orientationOf(file)
        val lies = orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270
        val width = if (lies) bounds.outHeight else bounds.outWidth
        val height = if (lies) bounds.outWidth else bounds.outHeight
        val sample = if (tile == null) sampleSize(width, height) else tileSample(width, height, tile.first, tile.second)
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.let { read ->
            val change = turnOf(orientation) ?: Matrix()
            if (tile != null) {
                val scale = max(tile.first * sample / width.toFloat(), tile.second * sample / height.toFloat())
                if (scale < 1f) change.postScale(scale, scale)
            }
            if (change.isIdentity) read
            else Bitmap.createBitmap(read, 0, 0, read.width, read.height, change, true).also { if (it !== read) read.recycle() }
        }
    }
} catch (_: Throwable) {
    null // broken, or too large for the memory
}

// ---- PDF

/** The preview shows the whole first page; one taller than this many times its width (a very long receipt) is cut there. */
internal const val PAGE_MAX_RATIO = 1.5f

/** The height in pixels of the preview of a page of [pageWidth] x [pageHeight], drawn [width] pixels wide. */
internal fun previewHeight(pageWidth: Int, pageHeight: Int, width: Int): Int =
    min(pageHeight * (width / pageWidth.toFloat()), width * PAGE_MAX_RATIO).roundToInt().coerceAtLeast(1)

/** What is left beside a PDF while it is drawn: if it is still there later, drawing it took the app down. */
internal fun renderMark(file: File) = File(file.path + ".rendering")

/**
 * The first page, [width] pixels wide. Null: a password, a broken file, or a file that has already taken the
 * app down once: the page is drawn by the system in this process, and a native crash cannot be caught.
 */
internal fun readPage(file: File, width: Int): Bitmap? {
    val mark = renderMark(file)
    try {
        if (!mark.createNewFile()) return null
    } catch (_: Exception) {
        return null
    }
    val page = try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { pdf ->
                pdf.openPage(0).use { page ->
                    val scale = width / page.width.toFloat()
                    val height = previewHeight(page.width, page.height, width)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }
        }
    } catch (_: Throwable) {
        null
    }
    mark.delete()
    return page
}
