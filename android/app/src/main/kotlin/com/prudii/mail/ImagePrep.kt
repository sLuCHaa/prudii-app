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
private const val CONVERT_EDGE_CAP = 4096

internal data class ImagePlan(val reencode: Boolean, val maxEdge: Int, val outputMime: String, val quality: Int)

internal fun planImage(mime: String, size: Long, width: Int, height: Int, orientation: Int): ImagePlan? {
    val longEdge = max(width, height)
    val tooBig = longEdge > SHRINK_EDGE || size > SHRINK_BYTES
    return when (mime) {
        "image/png" -> {
            val reencode = longEdge > SHRINK_EDGE
            ImagePlan(reencode, if (reencode) TARGET_EDGE else Int.MAX_VALUE, "image/png", FULL_QUALITY)
        }
        "image/jpeg" ->
            if (tooBig) ImagePlan(true, TARGET_EDGE, "image/jpeg", SHRINK_QUALITY)
            else ImagePlan(false, Int.MAX_VALUE, "image/jpeg", FULL_QUALITY)
        "image/webp", "image/heic", "image/heif" ->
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

/** Null: not a picture we can read; it is attached as it is. */
suspend fun prepareImage(source: File, name: String, mime: String, shrink: Boolean, folder: File): PreparedImage? =
    withContext(Dispatchers.IO) {
        try {
            prepare(source, name, normalize(mime), shrink, folder)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

private fun normalize(mime: String): String = mime.lowercase().substringBefore(';').trim().let { if (it == "image/jpg") "image/jpeg" else it }

private fun prepare(source: File, name: String, type: String, shrink: Boolean, folder: File): PreparedImage? {
    if (type !in setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif")) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(source.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val cleanable = type == "image/jpeg" || type == "image/png"
    val orientation = if (type == "image/png") 1 else orientationOf(source)
    var plan = planImage(type, source.length(), bounds.outWidth, bounds.outHeight, orientation) ?: return null
    if (!shrink) {
        // "Send original": the pixels stay; a converted format is read in at most [CONVERT_EDGE_CAP].
        plan = plan.copy(reencode = !cleanable, maxEdge = if (cleanable) Int.MAX_VALUE else CONVERT_EDGE_CAP, quality = FULL_QUALITY)
    }
    folder.mkdirs()
    var located = false
    var sanitized: File? = null
    if (cleanable) {
        val target = File(folder, "${UUID.randomUUID()}.clean")
        val result = if (type == "image/jpeg") sanitizeJpeg(source, target, orientation) else sanitizePng(source, target)
        if (result == null) {
            target.delete()
            return null
        }
        sanitized = target
        located = result.hadLocation
    }
    if (!located) located = hasLocation(source)
    if (!plan.reencode) return PreparedImage(sanitized!!, type, name, located, shrunk = false)

    val out = File(folder, "${UUID.randomUUID()}.out")
    val scaled = try {
        reencode(source, out, plan, bounds.outWidth, bounds.outHeight, orientation)
    } catch (e: OutOfMemoryError) {
        null
    } catch (e: IOException) {
        null
    }
    if (scaled == null) {
        out.delete()
        return sanitized?.let { PreparedImage(it, type, name, located, shrunk = false) }
    }
    if (sanitized != null && out.length() >= sanitized.length()) {
        out.delete()
        return PreparedImage(sanitized, type, name, located, shrunk = false)
    }
    sanitized?.delete()
    val outName = if (type == "image/jpeg" || plan.outputMime != "image/jpeg") name else renamedToJpg(name)
    return PreparedImage(out, plan.outputMime, outName, located, shrunk = scaled)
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
    val sample = if (target == Int.MAX_VALUE) 1 else sampleSizeFor(longEdge, target)
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    var bitmap = BitmapFactory.decodeFile(source.path, options) ?: return null
    val reduced = target != Int.MAX_VALUE && longEdge > target
    if (reduced) {
        val factor = target.toDouble() / longEdge
        val w = max(1, (width * factor).roundToInt())
        val h = max(1, (height * factor).roundToInt())
        if (bitmap.width != w || bitmap.height != h) {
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

/** Null: not a picture whose parts are all known; the caller then attaches the file as it is. */
internal fun sanitizeJpeg(source: File, target: File, orientation: Int): Sanitized? = mapped(source) { b ->
    if (b.limit() < 4 || b.u8(0) != 0xFF || b.u8(1) != SOI) return@mapped null
    var pending: ByteArray? = if (orientation in 2..8) orientationSegment(orientation) else null
    var location = false
    var scans = 0
    var at = 2
    FileChannelOut(target).use { out ->
        out.put(b, 0, 2)
        fun flushOrientation() { pending?.let { out.put(it); pending = null } }
        while (at + 2 <= b.limit()) {
            if (b.u8(at) != 0xFF) return@mapped null
            val marker = b.u8(at + 1)
            if (marker == 0xFF) { at++; continue }
            if (marker == EOI) {
                if (scans == 0) return@mapped null
                flushOrientation()
                out.put(b, at, 2)
                return@mapped Sanitized(location)
            }
            if (at + 4 > b.limit()) return@mapped null
            val end = at + 2 + ((b.u8(at + 2) shl 8) or b.u8(at + 3))
            if (end < at + 4 || end > b.limit()) return@mapped null
            if (marker == SOS) {
                val stop = scanEnd(b, end)
                if (stop < 0) return@mapped null
                flushOrientation()
                out.put(b, at, stop - at)
                scans++
                at = stop
                continue
            }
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
                marker in APP0..APP15 || marker == COM -> {
                    if (marker == APP1 && b.contains(at + 4, end, "GPSLatitude")) location = true
                }
                else -> return@mapped null
            }
            at = end
        }
        null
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
            if (end > b.limit()) return@mapped null
            val type = String(CharArray(4) { b.get(at + 4 + it).toInt().toChar() })
            if (type in PNG_KEPT) out.put(b, at, (end - at).toInt())
            if (type == "IEND") return@mapped Sanitized(false)
            at = end.toInt()
        }
        null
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
