package com.prudii.mail.mail.send

import com.prudii.mail.rules.Recipient
import java.io.File
import java.io.OutputStream

/** Runs in a child JVM with a small heap: the attachment must be streamed. */
fun main(args: Array<String>) {
    var count = 0L
    val sink = object : OutputStream() {
        override fun write(b: Int) { count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { count += len }
    }
    val mail = ComposedMail(
        "<a@example.test>", 0, Recipient("me@example.test"), listOf(Recipient("to@example.test")), emptyList(), emptyList(), "s", null, emptyList(),
        "t", null, listOf(ComposedFile(File(args[0]), "big.bin", "application/octet-stream", null)),
    )
    MimeBuilder.write(mail, false, true, sink)
    println(count)
}
