package com.prudii.mail

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext

/** A picture ready to attach. [shrunk]: the pixels were reduced; then the sanitized original may go along. */
data class PreparedImage(val file: File, val mime: String, val name: String, val locationRemoved: Boolean, val shrunk: Boolean) {
    override fun toString() = "PreparedImage(redacted)"
}

/** Same rules as `planImage` on the PC (`src/lib/imagePrep.ts`). */
internal const val SHRINK_EDGE = 2560
internal const val SHRINK_BYTES = (1.5 * 1024 * 1024).toLong()
internal const val TARGET_EDGE = 2048
private const val SHRINK_QUALITY = 85
private const val FULL_QUALITY = 92

/** A converted picture (WebP, HEIC) that is not shrunk is still read in no more than this on its long edge. */
private const val CONVERT_EDGE_CAP = 3072

/** No read of a picture decodes more pixels than this (64 MB at 4 bytes), whatever the plan says. */
private const val MAX_DECODE_PIXELS = 16_000_000L

internal data class ImagePlan(val reencode: Boolean, val maxEdge: Int, val outputMime: String, val quality: Int)

internal fun planImage(mime: String, size: Long, width: Int, height: Int, orientation: Int): ImagePlan? {
    val longEdge = max(width, height)
    val tooBig = longEdge >= SHRINK_EDGE || size >= SHRINK_BYTES
    return when (mime) {
        "image/png" -> {
            val reencode = longEdge >= SHRINK_EDGE
            ImagePlan(reencode, if (reencode) TARGET_EDGE else Int.MAX_VALUE, "image/png", FULL_QUALITY)
        }
        "image/jpeg" ->
            if (tooBig) ImagePlan(true, TARGET_EDGE, "image/jpeg", SHRINK_QUALITY)
            else ImagePlan(false, Int.MAX_VALUE, "image/jpeg", FULL_QUALITY)
        "image/webp", "image/heic", "image/heif", "image/avif" ->
            ImagePlan(true, if (tooBig) TARGET_EDGE else Int.MAX_VALUE, "image/jpeg", if (tooBig) SHRINK_QUALITY else FULL_QUALITY)
        else -> null
    }
}

/** The largest power of two that still leaves at least [target] pixels on the long edge. */
internal fun sampleSizeFor(longEdge: Int, target: Int): Int {
    var s = 1
    while (longEdge / (s * 2) >= target) s *= 2
    return s
}

/** A picture that is of a known kind but cannot be cleaned of its location. It is never attached as it is. */
class UncleanImage : Exception()

private val HANDLED = setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "image/avif", "image/tiff")
private val HEIC_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs", "mif1", "msf1", "avif", "avis")

/** The kind by the first bytes, so that a wrong or missing type of the provider does not let a picture through. */
private fun sniff(file: File): String? {
    val head = ByteArray(16)
    val n = try {
        file.inputStream().use { it.read(head) }
    } catch (e: IOException) {
        return null
    }
    fun at(i: Int, s: String) = n >= i + s.length && s.indices.all { head[i + it].toInt() == s[it].code }
    return when {
        n >= 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte() -> "image/jpeg"
        n >= 8 && PNG_SIGNATURE.indices.all { head[it] == PNG_SIGNATURE[it] } -> "image/png"
        at(0, "RIFF") && at(8, "WEBP") -> "image/webp"
        at(4, "ftyp") && n >= 12 && String(head, 8, 4, Charsets.ISO_8859_1) in HEIC_BRANDS -> "image/heic"
        at(0, "GIF8") -> "image/gif"
        n >= 4 && ((head[0] == 0x49.toByte() && head[1] == 0x49.toByte() && head[2] == 0x2A.toByte() && head[3] == 0.toByte()) ||
            (head[0] == 0x4D.toByte() && head[1] == 0x4D.toByte() && head[2] == 0.toByte() && head[3] == 0x2A.toByte())) -> "image/tiff"
        else -> null
    }
}

/** Picture kinds that carry no location and are attached as they are. */
private val HARMLESS = setOf("image/gif", "image/svg+xml", "image/bmp", "image/x-icon", "image/vnd.microsoft.icon")

/** Null: attached as it is. A picture kind that is not known to be free of a location fails closed. */
private fun typeOf(source: File, mime: String): String? {
    val type = sniff(source) ?: mime
    if (type in HANDLED) return type
    if (type.startsWith("image/") && type !in HARMLESS) throw UncleanImage()
    return null
}

/**
 * Null: not a picture of a kind that can hold a location (or a GIF); it is attached as it is.
 * Throws [UncleanImage]: a picture that could not be cleaned or read; it must not be attached.
 */
suspend fun prepareImage(source: File, name: String, mime: String, shrink: Boolean, folder: File): PreparedImage? =
    withContext(Dispatchers.IO) {
        val type = typeOf(source, normalize(mime)) ?: return@withContext null
        try {
            prepare(source, name, type, shrink, folder).also { done ->
                // Cancelled while the picture was made: the result is thrown away, so its file must not stay behind.
                try {
                    coroutineContext.ensureActive()
                } catch (e: CancellationException) {
                    if (done.file != source) done.file.delete()
                    throw e
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UncleanImage) {
            throw e
        } catch (e: Exception) {
            throw UncleanImage()
        } catch (e: OutOfMemoryError) {
            throw UncleanImage()
        }
    }

private fun normalize(mime: String): String = mime.lowercase().substringBefore(';').trim().let { if (it == "image/jpg") "image/jpeg" else it }

private fun prepare(source: File, name: String, type: String, shrink: Boolean, folder: File): PreparedImage {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(source.path, bounds)
    val readable = bounds.outWidth > 0 && bounds.outHeight > 0
    val cleanable = type == "image/jpeg" || type == "image/png"
    // A cleanable picture whose pixels cannot be read (cut off) is still stripped of its metadata, but not re-encoded.
    if (!readable && !cleanable) throw UncleanImage()
    val orientation = if (type == "image/png") 1 else orientationOf(source)
    var plan = if (readable) planImage(type, source.length(), bounds.outWidth, bounds.outHeight, orientation) ?: throw UncleanImage()
    else ImagePlan(false, Int.MAX_VALUE, type, FULL_QUALITY)
    if (!shrink && readable) {
        // "Send original": the pixels stay; a converted format is read in reduced, see [CONVERT_EDGE_CAP].
        plan = plan.copy(reencode = !cleanable, maxEdge = if (cleanable) Int.MAX_VALUE else CONVERT_EDGE_CAP, quality = FULL_QUALITY)
    }
    folder.mkdirs()
    var sanitized: File? = null
    var out: File? = null
    try {
        var located = false
        if (cleanable) {
            val target = File(folder, "${UUID.randomUUID()}.clean")
            sanitized = target
            val result = (if (type == "image/jpeg") sanitizeJpeg(source, target, orientation) else sanitizePng(source, target)) ?: throw UncleanImage()
            located = result.hadLocation
        }
        if (!located) located = hasLocation(source)
        if (!plan.reencode) return PreparedImage(sanitized!!, type, name, located, shrunk = false)

        val converted = File(folder, "${UUID.randomUUID()}.out")
        out = converted
        val scaled = try {
            reencode(source, converted, plan, bounds.outWidth, bounds.outHeight, orientation)
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: IOException) {
            null
        }
        if (scaled == null) {
            // Converted formats carry their metadata inside; without the conversion they cannot go out.
            return PreparedImage(sanitized ?: throw UncleanImage(), type, name, located, shrunk = false).also { out = null; converted.delete() }
        }
        if (sanitized != null && converted.length() >= sanitized.length()) {
            val keep = sanitized
            converted.delete(); out = null
            return PreparedImage(keep, type, name, located, shrunk = false)
        }
        sanitized?.delete(); sanitized = null
        val outName = if (type == "image/jpeg" || plan.outputMime != "image/jpeg") name else renamedToJpg(name)
        out = null
        // Re-encoded at a lower quality counts as shrunk, so that the original stays on offer.
        return PreparedImage(converted, plan.outputMime, outName, located, shrunk = scaled || (cleanable && shrink))
    } catch (t: Throwable) {
        sanitized?.delete()
        out?.delete()
        throw t
    }
}

private fun renamedToJpg(name: String): String {
    val dot = name.lastIndexOf('.')
    return "${if (dot > 0) name.substring(0, dot) else name}.jpg"
}

private fun orientationOf(file: File): Int = try {
    ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1).takeIf { it in 1..8 } ?: 1
} catch (e: Exception) {
    1
}

private val LOCATION_TAGS = listOf(
    ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_TIMESTAMP,
    ExifInterface.TAG_GPS_DATESTAMP, ExifInterface.TAG_GPS_PROCESSING_METHOD, ExifInterface.TAG_GPS_AREA_INFORMATION,
    ExifInterface.TAG_GPS_DEST_LATITUDE, ExifInterface.TAG_GPS_DEST_LONGITUDE, ExifInterface.TAG_GPS_IMG_DIRECTION,
)

private fun hasLocation(file: File): Boolean = try {
    val exif = ExifInterface(file.path)
    LOCATION_TAGS.any { exif.hasAttribute(it) }
} catch (e: Exception) {
    false
}

/**
 * Reads the picture in reduced (never at full size), reduces it to the plan's edge, turns it upright and writes it.
 * Returns whether the pixels were reduced, null if it could not be read.
 */
private fun reencode(source: File, out: File, plan: ImagePlan, width: Int, height: Int, orientation: Int): Boolean? {
    val longEdge = max(width, height)
    val target = plan.maxEdge
    var sample = if (target == Int.MAX_VALUE) 1 else sampleSizeFor(longEdge, target)
    while (width.toLong() / sample * (height.toLong() / sample) > MAX_DECODE_PIXELS) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    var bitmap = BitmapFactory.decodeFile(source.path, options) ?: return null
    val reduced = target != Int.MAX_VALUE && longEdge > target
    if (reduced) {
        val factor = target.toDouble() / longEdge
        val w = max(1, (width * factor).roundToInt())
        val h = max(1, (height * factor).roundToInt())
        // After a pixel-limited read the picture may already be smaller than the target; it is not enlarged.
        if (bitmap.width > w || bitmap.height > h) {
            val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
            if (scaled !== bitmap) bitmap.recycle()
            bitmap = scaled
        }
    }
    bitmap = turned(bitmap, orientation)
    val jpeg = plan.outputMime == "image/jpeg"
    if (jpeg && bitmap.hasAlpha()) {
        val flat = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(bitmap, 0f, 0f, null) }
        bitmap.recycle()
        bitmap = flat
    }
    out.outputStream().buffered().use { stream ->
        val ok = bitmap.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, if (jpeg) plan.quality else 100, stream)
        if (!ok) throw IOException()
    }
    bitmap.recycle()
    return reduced
}

/** The matrices of EXIF orientation 1 to 8. */
private fun turned(bitmap: Bitmap, orientation: Int): Bitmap {
    val m = Matrix()
    when (orientation) {
        2 -> m.setScale(-1f, 1f)
        3 -> m.setRotate(180f)
        4 -> m.setScale(1f, -1f)
        5 -> { m.setRotate(90f); m.postScale(-1f, 1f) }
        6 -> m.setRotate(90f)
        7 -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
        8 -> m.setRotate(-90f)
        else -> return bitmap
    }
    val result = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
    if (result !== bitmap) bitmap.recycle()
    return result
}

internal class Sanitized(val hadLocation: Boolean)

// Allowlists, as on the PC (`src/lib/imageMetadata.ts`): what a format adds later, or hides after the picture, never slips through.
private const val SOI = 0xD8
private const val SOS = 0xDA
private const val EOI = 0xD9
private const val APP0 = 0xE0
private const val APP1 = 0xE1
private const val APP2 = 0xE2
private const val APP14 = 0xEE
private const val APP15 = 0xEF
private const val COM = 0xFE
private val RENDER_MARKERS = setOf(
    0xC0, 0xC1, 0xC2, 0xC3, 0xC4, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCC, 0xCD, 0xCE, 0xCF, 0xDB, 0xDC, 0xDD,
)
private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
private val PNG_KEPT = setOf(
    "IHDR", "PLTE", "IDAT", "IEND", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT", "bKGD", "pHYs", "acTL", "fcTL", "fdAT", "cICP", "mDCv", "cLLi",
)

private fun ByteBuffer.u8(i: Int) = get(i).toInt() and 0xFF
private fun ByteBuffer.startsWith(at: Int, s: String): Boolean {
    if (at + s.length > limit()) return false
    for (i in s.indices) if (get(at + i).toInt() != s[i].code) return false
    return true
}

private fun ByteBuffer.contains(from: Int, to: Int, s: String): Boolean {
    for (i in from..to - s.length) if (startsWith(i, s)) return true
    return false
}

/** An EXIF segment that only says how the picture is to be turned, so that the pixels need no turning. */
private fun orientationSegment(orientation: Int): ByteArray = byteArrayOf(
    0xFF.toByte(), APP1.toByte(), 0, 34, 'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0,
    'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8,
    0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0,
    0, 0, 0, 0,
)

/**
 * Keeps what renders the picture and drops everything else, so that a location can never slip through.
 * Best effort: a cut-off file, an unknown marker or a wrong length does not stop it; what cannot be understood is left out.
 * Null only if the file is not a JPEG at all.
 */
internal fun sanitizeJpeg(source: File, target: File, orientation: Int): Sanitized? = mapped(source) { b ->
    if (b.limit() < 4 || b.u8(0) != 0xFF || b.u8(1) != SOI) return@mapped null
    var pending: ByteArray? = if (orientation in 2..8) orientationSegment(orientation) else null
    var location = false
    var at = 2
    FileChannelOut(target).use { out ->
        out.put(b, 0, 2)
        fun flushOrientation() { pending?.let { out.put(it); pending = null } }
        while (at + 2 <= b.limit()) {
            if (b.u8(at) != 0xFF) break
            val marker = b.u8(at + 1)
            if (marker == 0xFF) { at++; continue }
            if (marker == EOI) break
            // Markers without a length: padding, TEM, restart markers and a second start.
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD8) { at += 2; continue }
            if (at + 4 > b.limit()) break
            val end = at + 2 + ((b.u8(at + 2) shl 8) or b.u8(at + 3))
            if (end < at + 4) break
            val whole = end <= b.limit()
            if (marker == APP1 && b.contains(at + 4, minOf(end, b.limit()), "GPSLatitude")) location = true
            if (marker == SOS) {
                if (!whole) break
                val stop = scanEnd(b, end)
                flushOrientation()
                out.put(b, at, (if (stop < 0) b.limit() else stop) - at)
                if (stop < 0) { at = b.limit(); break }
                at = stop
                continue
            }
            if (!whole) break
            when {
                marker in RENDER_MARKERS -> { flushOrientation(); out.put(b, at, end - at) }
                marker == APP0 ->
                    if (end - at >= 18 && b.startsWith(at + 4, "JFIF\u0000")) {
                        val head = ByteArray(18) { b.get(at + it) }
                        head[2] = 0; head[3] = 16; head[16] = 0; head[17] = 0
                        out.put(head)
                    }
                marker == APP2 -> if (b.startsWith(at + 4, "ICC_PROFILE\u0000")) { flushOrientation(); out.put(b, at, end - at) }
                marker == APP14 -> if (b.startsWith(at + 4, "Adobe")) { flushOrientation(); out.put(b, at, end - at) }
                else -> Unit
            }
            at = end
        }
        flushOrientation()
        out.put(byteArrayOf(0xFF.toByte(), EOI.toByte()))
        Sanitized(location)
    }
}

// The data of a scan run until a marker that is neither a stuffed 0xFF00 nor a restart marker.
private fun scanEnd(b: ByteBuffer, from: Int): Int {
    var i = from
    while (i + 1 < b.limit()) {
        if (b.u8(i) != 0xFF) { i++; continue }
        val next = b.u8(i + 1)
        if (next != 0x00 && (next < 0xD0 || next > 0xD7)) return i
        i += 2
    }
    return -1
}

internal fun sanitizePng(source: File, target: File): Sanitized? = mapped(source) { b ->
    if (b.limit() < 8 || PNG_SIGNATURE.indices.any { b.get(it) != PNG_SIGNATURE[it] }) return@mapped null
    var at = 8
    FileChannelOut(target).use { out ->
        out.put(b, 0, 8)
        while (at + 12 <= b.limit()) {
            val length = b.getInt(at).toLong() and 0xFFFFFFFFL
            val end = at + 12L + length
            if (end > b.limit()) break
            val type = String(CharArray(4) { b.get(at + 4 + it).toInt().toChar() })
            if (type in PNG_KEPT) out.put(b, at, (end - at).toInt())
            if (type == "IEND") return@mapped Sanitized(false)
            at = end.toInt()
        }
        Sanitized(false)
    }
}

private inline fun mapped(source: File, block: (ByteBuffer) -> Sanitized?): Sanitized? {
    RandomAccessFile(source, "r").use { raf ->
        val map = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
        return block(map)
    }
}

private class FileChannelOut(private val file: File) : AutoCloseable {
    private val raf = RandomAccessFile(file, "rw").also { it.setLength(0) }
    private val channel = raf.channel

    fun put(b: ByteBuffer, from: Int, length: Int) {
        val slice = b.duplicate()
        slice.limit(from + length).position(from)
        while (slice.hasRemaining()) channel.write(slice)
    }

    fun put(bytes: ByteArray) {
        val buf = ByteBuffer.wrap(bytes)
        while (buf.hasRemaining()) channel.write(buf)
    }

    override fun close() {
        raf.close()
    }
}
