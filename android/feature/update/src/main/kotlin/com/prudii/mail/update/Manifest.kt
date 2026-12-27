package com.prudii.mail.update

import org.json.JSONException
import org.json.JSONObject

private const val MAX_NOTES = 4_000
private const val MAX_LANGUAGES = 32
private val LANGUAGE = Regex("[a-z]{2,3}")
private val SHA256 = Regex("[0-9a-fA-F]{64}")

/** Reads `android-latest.json`; null if it is not complete or not to be trusted. */
internal fun parseManifest(text: String): UpdateInfo? = try {
    val json = JSONObject(text)
    val code = json.get("versionCode") as? Int ?: return null
    val name = json.getString("versionName")
    val apk = json.getString("url")
    val sha = json.getString("sha256")
    if (name.isBlank() || name.length > 64 || !HostPolicy.DEFAULT.allows(apk) || !SHA256.matches(sha)) return null
    UpdateInfo(code, name, apk, sha.lowercase(), json.optString("notes").take(MAX_NOTES), sizeOf(json), notesByLanguage(json))
} catch (_: JSONException) {
    null
}

/** Both optional: anything that is not a positive whole number is left out. */
private fun sizeOf(json: JSONObject): Long? = when (val size = json.opt("size")) {
    is Int -> size.toLong()
    is Long -> size
    else -> null
}?.takeIf { it > 0 }

private fun notesByLanguage(json: JSONObject): Map<String, String> {
    val all = json.optJSONObject("notesByLanguage") ?: return emptyMap()
    val result = LinkedHashMap<String, String>()
    for (key in all.keys()) {
        if (result.size >= MAX_LANGUAGES) break
        val text = all.opt(key) as? String ?: continue
        if (LANGUAGE.matches(key)) result[key] = text.take(MAX_NOTES)
    }
    return result
}

/** The manifest form of [UpdateInfo], for the one kept in the settings; [parseManifest] reads it back with the same checks. */
internal fun UpdateInfo.toManifest(): String = JSONObject().apply {
    put("versionCode", versionCode)
    put("versionName", versionName)
    put("url", url)
    put("sha256", sha256)
    put("notes", notes)
    size?.let { put("size", it) }
    if (notesByLanguage.isNotEmpty()) put("notesByLanguage", JSONObject(notesByLanguage))
}.toString()
