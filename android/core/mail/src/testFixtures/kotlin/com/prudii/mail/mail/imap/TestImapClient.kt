package com.prudii.mail.mail.imap

/** The real client, trusting only the certificate of [TestTls]; for tests of other modules that talk to a [ScriptedImapServer]. */
fun scriptedImapClient(): ImapClient = AngusImapClient(TestTls.clientSockets)
