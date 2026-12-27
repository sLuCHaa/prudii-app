package com.prudii.mail

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.content.res.XmlResourceParser
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.proto.TestPrudiiApp
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(application = TestPrudiiApp::class)
class ManifestTest {
    @Test
    fun backupIsDisabled() {
        val applicationInfo = ApplicationProvider.getApplicationContext<Context>().applicationInfo

        assertEquals(0, applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }

    @Test
    fun appLanguagesAreTheTranslatedOnes() {
        val locales = mutableListOf<String>()
        val parser = ApplicationProvider.getApplicationContext<Context>().resources.getXml(R.xml.locales_config)
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.name == "locale") {
                locales += parser.getAttributeValue("http://schemas.android.com/apk/res/android", "name")
            }
        }
        assertEquals(listOf("en", "de", "es", "fr", "pt", "ru", "zh"), locales)
    }

    @Test
    fun olderAndroidsLeaveEverythingOutToo() {
        val excluded = mutableSetOf<String>()
        val parser = ApplicationProvider.getApplicationContext<Context>().resources
            .getXml(R.xml.backup_rules)
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            if (parser.name == "exclude") excluded += parser.excludedDomain()
            assertFalse(parser.name == "include")
        }
        assertEquals(everything, excluded)
    }

    @Test
    fun transfersToANewDeviceLeaveEverythingOut() {
        val rules = mutableMapOf<String, MutableSet<String>>()
        val parser = ApplicationProvider.getApplicationContext<Context>().resources
            .getXml(R.xml.data_extraction_rules)
        var section = ""
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "cloud-backup", "device-transfer" -> section = parser.name
                "exclude" -> rules.getOrPut(section) { mutableSetOf() } += parser.excludedDomain()
                "include" -> error("nothing may be included")
            }
        }

        assertEquals(mapOf("cloud-backup" to everything, "device-transfer" to everything), rules)
    }

    @Test
    fun onlyTheExportFolderIsShared() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = context.packageManager
            .resolveContentProvider("${context.packageName}.export", 0)!!
        assertFalse(provider.exported)
        assertTrue(provider.grantUriPermissions)

        val shared = mutableListOf<String>()
        val parser = context.resources.getXml(R.xml.export_paths)
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG || parser.name == "paths") continue
            shared += parser.name + ":" + parser.getAttributeValue(null, "path")
        }
        assertEquals(listOf("cache-path:export/", "cache-path:parts/"), shared)
    }

    @Test
    fun theMicrosoftRedirectComesBackToTheApp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val config = context.resources.openRawResource(R.raw.msal_config).bufferedReader().use { it.readText() }
        val redirect = JSONObject(config).getString("redirect_uri")
        val uri = Uri.parse(Uri.decode(redirect))
        assertEquals("com.prudii.mail.debug", uri.host)

        val intent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        val found = context.packageManager.queryIntentActivities(intent, 0)
        assertEquals(
            listOf("com.microsoft.identity.client.BrowserTabActivity"),
            found.map { it.activityInfo.name },
        )
    }

    @Test
    fun testAppNeverAsksForUpdates() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val work = androidx.work.WorkManager.getInstance(context)
        val tag = "com.prudii.mail.update.UpdateWorker"
        // A check planned by an earlier version of the test app is removed on the next start.
        com.prudii.mail.update.UpdateScheduler.apply(context, true)
        assertTrue(work.getWorkInfosByTag(tag).get().any { !it.state.isFinished })

        scheduleUpdateCheck(context)

        assertFalse(BuildConfig.UPDATES)
        assertEquals(null, updateHost(context, ApplicationProvider.getApplicationContext<TestPrudiiApp>().sync))
        assertTrue(work.getWorkInfosByTag(tag).get().all { it.state.isFinished })
    }

    @Test
    fun writingFromOtherApps() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun names(intent: Intent) = context.packageManager.queryIntentActivities(intent, 0).map { it.activityInfo.name }
        val main = "com.prudii.mail.MainActivity"
        assertEquals(listOf(main), names(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:a@example.test"))))
        assertEquals(listOf(main), names(Intent(Intent.ACTION_VIEW, Uri.parse("mailto:a@example.test")).addCategory(Intent.CATEGORY_BROWSABLE)))
        assertEquals(listOf(main), names(Intent(Intent.ACTION_SEND).setType("application/pdf")))
        assertEquals(listOf(main), names(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/png")))
        // Web links stay with the browser.
        assertEquals(emptyList<String>(), names(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.test"))))
    }

    private val everything = setOf(
        "root", "file", "database", "sharedpref", "external",
        "device_root", "device_file", "device_database", "device_sharedpref",
    )

    private fun XmlResourceParser.excludedDomain(): String {
        assertEquals(".", getAttributeValue(null, "path"))
        return getAttributeValue(null, "domain")
    }
}
