package com.prudii.mail.update

import org.json.JSONException
import org.json.JSONObject

private const val MAX_NOTES = 4_000
private val SHA256 = Regex("[0-9a-fA-F]{64}")

/** Reads `android-latest.json`; null if it is not complete or not to be trusted. */
internal fun parseManifest(text: String): UpdateInfo? = try {
    val json = JSONObject(text)
    val code = json.get("versionCode") as? Int ?: return null
    val name = json.getString("versionName")
    val apk = json.getString("url")
    val sha = json.getString("sha256")
    if (name.isBlank() || name.length > 64 || !HostPolicy.DEFAULT.allows(apk) || !SHA256.matches(sha)) return null
    UpdateInfo(code, name, apk, sha.lowercase(), json.optString("notes").take(MAX_NOTES))
} catch (_: JSONException) {
    null
}
