package com.prudii.mail

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class)
class ImagePrepTest {
    @get:Rule val tmp = TemporaryFolder()

    private val red = Color.rgb(230, 20, 20)
    private val green = Color.rgb(20, 200, 20)
    private val blue = Color.rgb(20, 20, 230)
    private val yellow = Color.rgb(240, 230, 20)

    private fun folder() = tmp.newFolder()

    /** Four coloured quarters: stored top left red, top right green, bottom left blue, bottom right yellow. */
    private fun quarters(w: Int, h: Int): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        val canvas = android.graphics.Canvas(b)
        val paint = android.graphics.Paint()
        for ((i, c) in listOf(red, green, blue, yellow).withIndex()) {
            paint.color = c
            canvas.drawRect((i % 2) * w / 2f, (i / 2) * h / 2f, (i % 2 + 1) * w / 2f, (i / 2 + 1) * h / 2f, paint)
        }
    }

    private fun noise(w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        var seed = 12345
        for (y in 0 until h) {
            for (x in 0 until w) {
                seed = seed * 1103515245 + 12345
                row[x] = Color.rgb((seed shr 16) and 255, (seed shr 8) and 255, seed and 255)
            }
            b.setPixels(row, 0, w, 0, y, w, 1)
        }
        return b
    }

    private fun jpeg(bitmap: Bitmap, quality: Int = 90, orientation: Int = 1, gps: Boolean = false, xmp: Boolean = false): File {
        val file = tmp.newFile()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        if (orientation != 1 || gps) {
            val exif = ExifInterface(file.path)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            if (gps) exif.setLatLong(48.137, 11.575)
            exif.saveAttributes()
        }
        if (xmp) {
            val b = file.readBytes()
            val payload = ("http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta><exif:GPSLatitude>48,8N</exif:GPSLatitude></x:xmpmeta>").toByteArray()
            val len = payload.size + 2
            file.writeBytes(b.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (len shr 8).toByte(), len.toByte()) + payload + b.copyOfRange(2, b.size))
        }
        return file
    }

    private fun prepare(file: File, mime: String = "image/jpeg", shrink: Boolean = true, name: String = "pic.jpg") =
        runBlocking { prepareImage(file, name, mime, shrink, folder()) }

    private fun noLocation(file: File) {
        val bytes = file.readBytes()
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("ns.adobe.com/xap"))
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("GPSLatitude"))
        val exif = ExifInterface(file.path)
        assertNull(exif.latLong)
        assertFalse(exif.hasAttribute(ExifInterface.TAG_GPS_LATITUDE))
    }

    private fun near(expected: Int, actual: Int) =
        abs(Color.red(expected) - Color.red(actual)) < 60 && abs(Color.green(expected) - Color.green(actual)) < 60 && abs(Color.blue(expected) - Color.blue(actual)) < 60

    private fun corners(file: File): List<Int> {
        val b = BitmapFactory.decodeFile(file.path)
        val w = b.width
        val h = b.height
        return listOf(b.getPixel(w / 4, h / 4), b.getPixel(3 * w / 4, h / 4), b.getPixel(w / 4, 3 * h / 4), b.getPixel(3 * w / 4, 3 * h / 4))
    }

    @Test fun aPictureKindThatIsNotKnownIsNeverAttachedRaw() {
        for (mime in listOf("image/x-canon-cr3", "image/x-olympus-orf", "image/jxl", "image/jp2", "image/x-fuji-raf")) {
            assertThrows(mime, UncleanImage::class.java) { prepare(tmp.newFile().also { it.writeBytes(ByteArray(40) { 1 }) }, mime) }
        }
        for (mime in listOf("image/gif", "image/svg+xml", "image/bmp", "image/x-icon", "application/pdf")) {
            assertEquals(mime, null, prepare(tmp.newFile().also { it.writeBytes(ByteArray(40) { 1 }) }, mime))
        }
    }

    @Test fun shrinks() {
        val source = jpeg(noise(4000, 3000), quality = 95, gps = true, xmp = true)
        val out = prepare(source)!!
        assertTrue(out.shrunk)
        assertTrue(out.locationRemoved)
        assertEquals("image/jpeg", out.mime)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(out.file.path, o)
        assertEquals(2048, maxOf(o.outWidth, o.outHeight))
        assertEquals(1536, minOf(o.outWidth, o.outHeight))
        noLocation(out.file)
        assertTrue(out.file.length() < source.length())
    }

    @Test fun shrinksAndTurnsAtAllEightOrientations() {
        // stored order red green / blue yellow; what the picture shows after the turn, top left, top right, bottom left, bottom right
        val shown = mapOf(
            1 to listOf(red, green, blue, yellow), 2 to listOf(green, red, yellow, blue), 3 to listOf(yellow, blue, green, red),
            4 to listOf(blue, yellow, red, green), 5 to listOf(red, blue, green, yellow), 6 to listOf(blue, red, yellow, green),
            7 to listOf(yellow, green, blue, red), 8 to listOf(green, yellow, red, blue),
        )
        val bitmap = quarters(2800, 2100)
        for ((orientation, expected) in shown) {
            val out = prepare(jpeg(bitmap, orientation = orientation, gps = true))!!
            assertTrue("shrunk $orientation", out.shrunk)
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(out.file.path, o)
            assertEquals(2048, maxOf(o.outWidth, o.outHeight))
            assertEquals("portrait $orientation", orientation >= 5, o.outHeight > o.outWidth)
            val got = corners(out.file)
            for (i in 0 until 4) assertTrue("orientation $orientation corner $i", near(expected[i], got[i]))
            noLocation(out.file)
        }
    }

    @Test fun originalWithoutLocation() {
        val bitmap = quarters(2800, 2100)
        val source = jpeg(bitmap, orientation = 6, gps = true, xmp = true)
        val out = prepare(source, shrink = false)!!
        assertFalse(out.shrunk)
        assertTrue(out.locationRemoved)
        noLocation(out.file)
        // the same pixels: the data of the picture are not touched, and the turn is still stated
        assertEquals(6, ExifInterface(out.file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1))
        val a = BitmapFactory.decodeFile(source.path)
        val b = BitmapFactory.decodeFile(out.file.path)
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        val pa = IntArray(a.width * a.height).also { a.getPixels(it, 0, a.width, 0, 0, a.width, a.height) }
        val pb = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        assertArrayEquals(pa, pb)
        val clean = prepare(jpeg(bitmap), shrink = false)!!
        assertFalse(clean.locationRemoved)
        assertFalse(prepare(jpeg(Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)))!!.locationRemoved)
    }

    @Test fun smallPictureOnlyLosesItsLocation() {
        val source = jpeg(quarters(800, 600), gps = true)
        val out = prepare(source)!!
        assertFalse(out.shrunk)
        assertTrue(out.locationRemoved)
        noLocation(out.file)
        val a = BitmapFactory.decodeFile(source.path)
        val b = BitmapFactory.decodeFile(out.file.path)
        assertTrue(a.sameAs(b))
    }

    @Test fun brokenPicture() {
        val full = jpeg(noise(1200, 900), gps = true, xmp = true).readBytes()
        // Cut off: the header is still stripped, so the location does not go with it.
        val cut = tmp.newFile().also { it.writeBytes(full.copyOf(full.size / 2)) }
        val out = prepare(cut)!!
        noLocation(out.file)
        assertTrue(out.locationRemoved)
        // Cut off inside the header: nothing left but the start, still no location.
        val head = tmp.newFile().also { it.writeBytes(full.copyOf(200)) }
        noLocation(prepare(head)!!.file)
        // Not a picture at all, but said to be one: it is not attached.
        val bad = tmp.newFile().also { it.writeBytes(ByteArray(500) { 7 }) }
        assertThrows(UncleanImage::class.java) { prepare(bad) }
        assertThrows(UncleanImage::class.java) { prepare(tmp.newFile(), "image/png") }
    }

    @Test fun typeComesFromTheBytesToo() {
        val source = jpeg(noise(1200, 900), gps = true, xmp = true)
        val out = prepare(source, "application/octet-stream")!!
        assertEquals("image/jpeg", out.mime)
        noLocation(out.file)
        val wrong = prepare(source, "image/png")!!
        noLocation(wrong.file)
    }

    @Test fun unknownMarkersAreDroppedNotFatal() {
        val bytes = jpeg(noise(600, 400), gps = true, xmp = true).readBytes()
        // An unknown marker (0xF0) with a payload right after the start.
        val odd = bytes.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte(), 0xF0.toByte(), 0, 6, 1, 2, 3, 4) + bytes.copyOfRange(2, bytes.size)
        val out = prepare(tmp.newFile().also { it.writeBytes(odd) })!!
        noLocation(out.file)
        assertNotNull(BitmapFactory.decodeFile(out.file.path))
    }

    @Test fun convertedPictureThatCannotBeConvertedIsNotAttached() {
        val riff = "RIFF".toByteArray() + byteArrayOf(40, 0, 0, 0) + "WEBPVP8 ".toByteArray() + ByteArray(40) { 3 }
        assertThrows(UncleanImage::class.java) { prepare(tmp.newFile().also { it.writeBytes(riff) }, "image/webp") }
        val heic = byteArrayOf(0, 0, 0, 24) + "ftypheic".toByteArray() + ByteArray(40) { 3 }
        assertThrows(UncleanImage::class.java) { prepare(tmp.newFile().also { it.writeBytes(heic) }, "application/octet-stream") }
    }

    @Test fun avifAndTiffAreNeverAttachedRaw() {
        for (brand in listOf("avif", "avis", "mif1", "msf1")) {
            val avif = byteArrayOf(0, 0, 0, 24) + "ftyp$brand".toByteArray() + ByteArray(40) { 3 }
            assertThrows(brand, UncleanImage::class.java) { prepare(tmp.newFile().also { it.writeBytes(avif) }, "application/octet-stream") }
        }
        val le = byteArrayOf(0x49, 0x49, 0x2A, 0) + ByteArray(40) { 3 }
        val be = byteArrayOf(0x4D, 0x4D, 0, 0x2A) + ByteArray(40) { 3 }
        assertThrows(UncleanImage::class.java) { prepare(tmp.newFile().also { it.writeBytes(le) }, "application/octet-stream") }
        assertThrows(UncleanImage::class.java) { prepare(tmp.newFile().also { it.writeBytes(be) }, "image/tiff") }
        // A video is not touched.
        val mp4 = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + ByteArray(40) { 3 }
        assertNull(prepare(tmp.newFile().also { it.writeBytes(mp4) }, "video/mp4"))
    }

    @Test fun originalOfAConvertedPictureIsReadInReduced() {
        val webp = tmp.newFile()
        webp.outputStream().use { noise(5000, 3500).compress(Bitmap.CompressFormat.WEBP_LOSSY, 60, it) }
        val out = prepare(webp, "image/webp", shrink = false, name = "a.webp")!!
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(out.file.path, o)
        assertTrue("${o.outWidth}", o.outWidth.toLong() * o.outHeight <= 16_000_000L)
        assertTrue(maxOf(o.outWidth, o.outHeight) <= 3072)
    }

    @Test fun thresholdsIncludeTheLimit() {
        assertTrue(planImage("image/jpeg", 1000, 2560, 100, 1)!!.reencode)
        assertTrue(!planImage("image/jpeg", 1000, 2559, 100, 1)!!.reencode)
        assertTrue(planImage("image/jpeg", 1_572_864, 100, 100, 1)!!.reencode)
        assertTrue(planImage("image/png", 1000, 2560, 100, 1)!!.reencode)
    }

    @Test fun reencodedJpegStaysShrunkSoTheOriginalStaysOnOffer() {
        val big = jpeg(noise(1600, 1200), quality = 100, gps = true)
        assertTrue(big.length() > 1_572_864)
        assertTrue(prepare(big)!!.shrunk)
    }

    @Test fun hugePicture() {
        val source = tmp.newFile()
        writeBlackPng(source, 12000, 9000)
        val out = prepare(source, "image/png", name = "big.png")!!
        assertEquals("image/png", out.mime)
        assertTrue(out.shrunk)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(out.file.path, o)
        assertEquals(2048, o.outWidth)
        assertEquals(1536, o.outHeight)
    }

    @Test fun sampleSizeNeverReadsFullSize() {
        assertEquals(4, sampleSizeFor(12000, 2048))
        assertEquals(1, sampleSizeFor(2600, 2048))
        assertEquals(1, sampleSizeFor(4000, 2048))
        assertEquals(2, sampleSizeFor(8000, 2048))
        assertEquals(32, sampleSizeFor(100000, 2048))
    }

    @Test fun pngStaysPng() {
        val bitmap = quarters(800, 600)
        val png = tmp.newFile().also { f -> f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val out = prepare(png, "image/png", name = "a.png")!!
        assertEquals("image/png", out.mime)
        assertEquals("a.png", out.name)
        assertFalse(out.shrunk)
        assertTrue(bitmap.sameAs(BitmapFactory.decodeFile(out.file.path)))
    }

    @Test fun webpBecomesJpeg() {
        val webp = tmp.newFile().also { f -> f.outputStream().use { quarters(800, 600).compress(Bitmap.CompressFormat.WEBP_LOSSY, 90, it) } }
        val out = prepare(webp, "image/webp", name = "a.webp")!!
        assertEquals("image/jpeg", out.mime)
        assertEquals("a.jpg", out.name)
        assertEquals(0xFF.toByte(), out.file.readBytes()[0])
    }

    @Test fun gifAndVideoAreLeftAlone() {
        val f = tmp.newFile().also { it.writeBytes("GIF89a".toByteArray() + ByteArray(40)) }
        assertNull(prepare(f, "image/gif"))
        assertNull(prepare(f, "video/mp4"))
        assertNull(prepare(f, "application/pdf"))
    }

    @Test fun shrunkButLargerUsesTheUnshrunk() {
        // a rough, low quality picture: the shrunk one at quality 85 would be larger
        val source = jpeg(noise(2700, 120), quality = 5)
        val out = prepare(source)!!
        assertFalse(out.shrunk)
        assertTrue(out.file.length() <= source.length())
    }

    private fun writeBlackPng(file: File, w: Int, h: Int) {
        fun chunk(out: DataOutputStream, type: String, data: ByteArray) {
            out.writeInt(data.size)
            val body = type.toByteArray() + data
            out.write(body)
            out.writeInt(CRC32().also { it.update(body) }.value.toInt())
        }
        val idat = ByteArrayOutputStream()
        DeflaterOutputStream(idat, Deflater(1)).use { z -> val row = ByteArray(1 + 3 * w); repeat(h) { z.write(row) } }
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
            val ihdr = ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(w); writeInt(h); write(byteArrayOf(8, 2, 0, 0, 0)) } }
            chunk(out, "IHDR", ihdr.toByteArray())
            chunk(out, "IDAT", idat.toByteArray())
            chunk(out, "IEND", ByteArray(0))
        }
    }
}
