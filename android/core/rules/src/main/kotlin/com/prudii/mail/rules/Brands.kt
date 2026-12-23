package com.prudii.mail.rules

/** Same list as `src-tauri/src/scam/brands.rs`. */
internal val BRANDS: List<Pair<String, List<String>>> = listOf(
    "paypal" to listOf("paypal.com", "paypal.de"),
    "sparkasse" to listOf("sparkasse.de", "s-itt.de"),
    "volksbank" to listOf("volksbank.de", "vr.de"),
    "postbank" to listOf("postbank.de"),
    "ing" to listOf("ing.de", "ing.com"),
    "commerzbank" to listOf("commerzbank.de", "commerzbank.com"),
    "deutsche bank" to listOf("deutsche-bank.de", "db.com"),
    "dhl" to listOf("dhl.de", "dhl.com", "deutschepost.de"),
    "amazon" to listOf("amazon.de", "amazon.com", "amazon.co.uk", "amazon.fr", "amazon.es"),
    "microsoft" to listOf("microsoft.com", "outlook.com", "live.com", "office.com", "microsoftonline.com"),
    "apple" to listOf("apple.com", "icloud.com", "me.com"),
    "google" to listOf("google.com", "googlemail.com", "gmail.com", "youtube.com"),
    "telekom" to listOf("telekom.de", "telekom.com", "t-online.de"),
    "vodafone" to listOf("vodafone.de", "vodafone.com"),
    "1&1" to listOf("1und1.de", "1and1.com", "ionos.de", "ionos.com"),
    "netflix" to listOf("netflix.com"),
    "finanzamt" to listOf("elster.de", "bund.de", "bzst.de"),
)
