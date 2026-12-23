package com.prudii.mail.data.backup

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** `test-fixtures/android/backup/`, relative to the module (as `ProviderPresetsTest` does). */
fun fixture(name: String) = File("../../../test-fixtures/android/backup/$name")

const val GOOD_MANIFEST = """{"version":1,"schema_version":52,"created_at":"2026-12-01T10:00:00Z","includes":{"accounts":true,"mails":false}}"""

fun zipOf(target: File, entries: Map<String, ByteArray>): File {
    ZipOutputStream(target.outputStream()).use { z ->
        for ((name, bytes) in entries) {
            z.putNextEntry(ZipEntry(name))
            z.write(bytes)
            z.closeEntry()
        }
    }
    return target
}

fun String.b() = toByteArray()
