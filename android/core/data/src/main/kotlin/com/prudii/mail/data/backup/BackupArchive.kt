package com.prudii.mail.data.backup

import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Highest desktop `SCHEMA_VERSION` (`db/mod.rs`) this app reads; newer backups are refused. */
const val SUPPORTED_BACKUP_SCHEMA = 52

/** One entry may be at most this big unpacked, as large as one POP3 message (`pop3::MAX_MESSAGE_BYTES`). */
const val MAX_ENTRY = 100L * 1024 * 1024
const val MAX_JSON_TOTAL = 64L * 1024 * 1024
const val MAX_JSON_FILE = 32L * 1024 * 1024
const val MAX_ENTRIES = 100_000
const val MAX_RATIO = 200L

private const val MIN_ALLOWED = 64L * 1024
private val SAFE_NAME = Regex("[A-Za-z0-9_./-]+")

/** The messages never carry file contents or secrets. */
class BackupException(val kind: Kind, message: String? = null) : Exception(message ?: kind.name) {
    enum class Kind { NOT_A_BACKUP, NEWER, TOO_BIG, UNSAFE, WRONG_PASSPHRASE, DAMAGED }
}

data class BackupManifest(
    val version: Int,
    val schemaVersion: Int,
    val createdAt: String,
    val includes: Set<String>,
)

/** A desktop backup ZIP. Everything is checked while reading, never from the sizes the ZIP states. */
class BackupArchive private constructor(
    private val zip: ZipFile,
    private val names: Map<String, java.util.zip.ZipEntry>,
) : Closeable {
    private var jsonBytes = 0L

    lateinit var manifest: BackupManifest
        private set

    /** The parsed JSON array of [name], or null when the file is not in the backup. */
    fun json(name: String): JSONArray? {
        val entry = names[name] ?: return null
        val budget = MAX_JSON_TOTAL - jsonBytes
        val bytes = try {
            bounded(entry, minOf(MAX_JSON_FILE, budget)).use { it.readBytes() }
        } catch (_: IOException) {
            throw BackupException(BackupException.Kind.DAMAGED, "$name cannot be unpacked")
        }
        jsonBytes += bytes.size
        return try {
            JSONArray(String(bytes, Charsets.UTF_8))
        } catch (_: JSONException) {
            throw BackupException(BackupException.Kind.DAMAGED, "$name is not valid JSON")
        } catch (_: StackOverflowError) {
            throw BackupException(BackupException.Kind.DAMAGED, "$name is nested too deeply")
        }
    }

    /** Safe entry names that start with [prefix], e.g. `mail_sources/`. */
    fun entries(prefix: String): List<String> = names.keys.filter { it.startsWith(prefix) }.sorted()

    /** The unpacked content of [name], cut off at [MAX_ENTRY] bytes and at the packed size times [MAX_RATIO]. */
    fun stream(name: String): InputStream {
        val entry = names[name] ?: throw BackupException(BackupException.Kind.DAMAGED, "$name is missing")
        return bounded(entry, MAX_ENTRY)
    }

    private fun bounded(entry: java.util.zip.ZipEntry, limit: Long): InputStream {
        val ratio = maxOf(MIN_ALLOWED, maxOf(entry.compressedSize, 0L) * MAX_RATIO)
        return LimitedStream(zip.getInputStream(entry), minOf(limit, ratio))
    }

    override fun close() = zip.close()

    private class LimitedStream(source: InputStream, private val limit: Long) : FilterInputStream(source) {
        private var count = 0L

        private fun add(n: Int) {
            if (n > 0) count += n
            if (count > limit) throw BackupException(BackupException.Kind.TOO_BIG, "entry is too big")
        }

        override fun read(): Int = super.read().also { if (it >= 0) add(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { add(it) }

        override fun skip(n: Long): Long = 0 // no skipping around the count

        override fun markSupported() = false

        // The ZIP stream reports the whole unpacked size here, which readBytes() would allocate up front.
        override fun available(): Int = 0
    }

    companion object {
        /** @throws BackupException when this is not a backup this app may read. */
        fun open(file: File): BackupArchive {
            val zip = try {
                ZipFile(file)
            } catch (e: ZipException) {
                // Android refuses `..` names itself.
                val unsafe = e.message?.contains("Invalid zip entry path") == true
                throw BackupException(if (unsafe) BackupException.Kind.UNSAFE else BackupException.Kind.NOT_A_BACKUP)
            } catch (_: IOException) {
                throw BackupException(BackupException.Kind.NOT_A_BACKUP)
            }
            try {
                val names = LinkedHashMap<String, java.util.zip.ZipEntry>()
                val all = zip.entries()
                var count = 0
                while (all.hasMoreElements()) {
                    val entry = all.nextElement()
                    if (++count > MAX_ENTRIES) throw BackupException(BackupException.Kind.TOO_BIG, "too many entries")
                    if (entry.isDirectory) continue
                    if (!isSafe(entry.name)) throw BackupException(BackupException.Kind.UNSAFE, "unsafe entry name")
                    names[entry.name] = entry
                }
                val archive = BackupArchive(zip, names)
                archive.manifest = archive.readManifest()
                return archive
            } catch (e: Throwable) {
                zip.close()
                throw if (e is IOException) BackupException(BackupException.Kind.DAMAGED) else e
            }
        }

        private fun isSafe(name: String): Boolean =
            SAFE_NAME.matches(name) && !name.startsWith("/") && name.split('/').none { it == ".." || it == "." }
    }

    private fun readManifest(): BackupManifest {
        val entry = names["manifest.json"] ?: throw BackupException(BackupException.Kind.NOT_A_BACKUP)
        val text = bounded(entry, MIN_ALLOWED).use { String(it.readBytes(), Charsets.UTF_8) }
        val obj = try {
            JSONObject(text)
        } catch (_: JSONException) {
            throw BackupException(BackupException.Kind.NOT_A_BACKUP)
        } catch (_: StackOverflowError) {
            throw BackupException(BackupException.Kind.NOT_A_BACKUP)
        }
        val version = obj.optInt("version", -1)
        val schema = obj.optInt("schema_version", -1)
        if (version < 0 || schema < 0) throw BackupException(BackupException.Kind.NOT_A_BACKUP)
        if (version != 1 || schema > SUPPORTED_BACKUP_SCHEMA) throw BackupException(BackupException.Kind.NEWER)
        val includes = obj.optJSONObject("includes")?.let { inc ->
            inc.keys().asSequence().filter { inc.optBoolean(it, false) }.toSet()
        }.orEmpty()
        return BackupManifest(version, schema, obj.optString("created_at", ""), includes)
    }
}
