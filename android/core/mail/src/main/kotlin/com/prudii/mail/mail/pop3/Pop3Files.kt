package com.prudii.mail.mail.pop3

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class StoredFile(val name: String, val bytes: Long, val sha256: String)

private const val TMP = ".tmp"
private const val DAY = 24 * 60 * 60 * 1000L

/** The source files of POP3 mails: one directory per account below [root]. */
class Pop3Files(private val root: File, val io: CoroutineDispatcher = Dispatchers.IO) {
    /** Temp file, fsync, rename, folder fsync. Returns length and sha256. */
    suspend fun write(accountId: String, name: String, fill: suspend (OutputStream) -> Unit): StoredFile =
        withContext(io) {
            val dir = dir(accountId)
            checkName(name)
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("no directory")
            val target = File(dir, name)
            val tmp = File(dir, name + TMP)
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            try {
                FileOutputStream(tmp).use { out ->
                    val counting = object : OutputStream() {
                        private val sink = DigestOutputStream(out, digest)
                        override fun write(b: Int) {
                            sink.write(b)
                            bytes++
                        }

                        override fun write(b: ByteArray, off: Int, len: Int) {
                            sink.write(b, off, len)
                            bytes += len
                        }

                        override fun flush() = sink.flush()
                    }
                    fill(counting)
                    counting.flush()
                    out.fd.sync()
                }
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: Throwable) {
                tmp.delete()
                throw e
            }
            syncDirectory(dir)
            StoredFile(name, bytes, hex(digest.digest()))
        }

    fun complete(accountId: String, name: String, sha256: String): Boolean {
        checkName(name)
        val file = File(dir(accountId), name)
        if (!file.isFile) return false
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            hex(digest.digest()) == sha256
        } catch (_: IOException) {
            false
        }
    }

    fun file(accountId: String, name: String): File {
        checkName(name)
        return File(dir(accountId), name)
    }

    /** A file that no row refers to (yet). */
    fun delete(accountId: String, name: String) {
        file(accountId, name).delete()
    }

    fun deleteAccount(accountId: String) {
        dir(accountId).deleteRecursively()
    }

    /** Files without a row, older than one day. */
    suspend fun sweep(accountId: String, known: Set<String>, now: Long) = withContext(io) {
        for (file in dir(accountId).listFiles().orEmpty()) {
            if (file.isFile && file.name !in known && now - file.lastModified() > DAY) file.delete()
        }
    }

    private fun dir(accountId: String): File {
        checkName(accountId)
        return File(root, accountId)
    }

    private fun checkName(name: String) {
        require(name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\\' !in name) { "bad name" }
    }

    /** Makes the rename durable. Not every file system lets a directory be opened; the rename is done by then. */
    private fun syncDirectory(dir: File) {
        try {
            FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: IOException) {
        }
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
