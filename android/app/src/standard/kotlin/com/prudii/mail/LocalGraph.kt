package com.prudii.mail

import com.prudii.mail.mail.auth.MicrosoftAuthApi

/** A Graph server and a sign-in that need no Microsoft page; only the local test variant has one. */
class LocalGraph(val baseUrl: String, val auth: MicrosoftAuthApi)

fun localGraph(): LocalGraph? = null
