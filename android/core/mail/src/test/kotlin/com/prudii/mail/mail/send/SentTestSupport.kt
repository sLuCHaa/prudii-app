package com.prudii.mail.mail.send

import java.io.File

/** A mail as the queue hands it to a [SentBox]. Only example.test addresses. */
internal fun outgoing(
    source: File,
    messageId: String = "<one@example.test>",
    bcc: List<String> = emptyList(),
    remoteId: String? = null,
    account: String = "a",
) = OutgoingMail(
    accountId = account, messageId = messageId, from = "me@example.test", recipients = listOf("to@example.test") + bcc,
    bcc = bcc, source = source, files = emptyList(), writeSlim = { it.write(source.readBytes()) }, remoteId = remoteId,
    remoteReady = remoteId != null,
)
