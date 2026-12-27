package com.prudii.mail.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.QuietButton
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.SettingsPane
import com.prudii.mail.ui.UnfoldCaret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val WEBSITE = "https://prudii.com"

/** The file of the Prudii license in the APK: the LICENSE of the repository root, copied there by the build of the app. */
internal const val OWN_LICENSE_ASSET = "licenses/prudii-license.txt"

/** What a third-party component is under. [asset]: the text, in the APK; null: only [url] has it. */
internal class Third(
    val title: String,
    val parts: String,
    val license: Int,
    val asset: String?,
    val url: String,
)

/**
 * The components that are in the app (the runtime classpath of the release build, checked against it), each with its license.
 * A group names what belongs to it in [Third.parts]. Test tools and build tools are not listed: they are not in the app.
 */
internal val ThirdParties = listOf(
    Third("AndroidX, Compose, Material 3", "AndroidX, Jetpack Compose, Material 3, Room, Paging, WorkManager, Lifecycle, Activity, DataStore", R.string.license_apache, "licenses/apache-2.0.txt", "https://www.apache.org/licenses/LICENSE-2.0"),
    Third("Kotlin and Coroutines", "Kotlin, kotlinx.coroutines, kotlinx.serialization, JetBrains Annotations", R.string.license_apache, "licenses/apache-2.0.txt", "https://www.apache.org/licenses/LICENSE-2.0"),
    Third("OkHttp, Okio, Moshi", "OkHttp, Okio, Moshi", R.string.license_apache, "licenses/apache-2.0.txt", "https://www.apache.org/licenses/LICENSE-2.0"),
    Third("Angus Mail", "Angus Mail, Jakarta Mail API", R.string.license_epl, "licenses/epl-2.0.txt", "https://www.eclipse.org/legal/epl-2.0/"),
    Third("Angus Activation, Jakarta Activation", "Angus Activation, Jakarta Activation API", R.string.license_edl, "licenses/edl-1.0.txt", "https://www.eclipse.org/org/documents/edl-v10.php"),
    Third("jsoup", "jsoup", R.string.license_mit, "licenses/jsoup-mit.txt", "https://jsoup.org/license"),
    Third("Microsoft Authentication Library (MSAL)", "Microsoft Authentication Library (MSAL), Microsoft Identity common libraries", R.string.license_mit, "licenses/msal-mit.txt", "https://github.com/AzureAD/microsoft-authentication-library-for-android/blob/dev/LICENSE"),
    Third("Nimbus JOSE + JWT, Gson, OpenTelemetry, YubiKit, others", "Nimbus JOSE + JWT, Gson, OpenTelemetry, YubiKit, Apache HttpComponents Core, JCIP Annotations, JSpecify, Guava ListenableFuture", R.string.license_apache, "licenses/apache-2.0.txt", "https://www.apache.org/licenses/LICENSE-2.0"),
    Third("SLF4J", "SLF4J API", R.string.license_mit, "licenses/slf4j-mit.txt", "https://www.slf4j.org/license.html"),
    Third("Google Play services", "Google Play services (Auth, Credentials)", R.string.license_google, null, "https://developer.android.com/studio/terms"),
    Third("Phosphor Icons", "Phosphor Icons", R.string.license_mit, "licenses/phosphor-icons.txt", "https://github.com/phosphor-icons/core/blob/main/LICENSE"),
)

/** The text of a file in the APK; empty if it is not there. */
internal fun readAsset(context: Context, name: String): String =
    try {
        context.assets.open(name).bufferedReader().use { it.readText() }
    } catch (_: java.io.IOException) {
        ""
    }

private fun open(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
    }
}

@Composable
private fun installedVersion(): String {
    val context = LocalContext.current
    return remember(context) {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            ""
        }
    }
}

/** The summary of the row in the settings: version and license. */
@Composable
internal fun aboutSummary(): String = stringResource(R.string.about_summary, installedVersion())

/** "About Prudii": name, version, license, the website and the third-party licenses. */
@Composable
internal fun AboutRoute(onBack: (() -> Unit)?, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val version = installedVersion()
    SettingsPane(stringResource(R.string.about_title), onBack, stringResource(R.string.settings_back), modifier) {
        RowCard {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.large), Alignment.Center) {
                    Text("P", color = MaterialTheme.colorScheme.onPrimary, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                }
                Column {
                    Text(stringResource(R.string.about_name), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                    Text(stringResource(R.string.about_version, version), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        SectionLabel(stringResource(R.string.about_license_section))
        RowCard {
            row(stringResource(R.string.license_title), stringResource(R.string.about_license_text), PrudiiIcons.Drafts) { onOpen(SettingsPages.LICENSE) }
        }
        SectionLabel(stringResource(R.string.about_more))
        RowCard {
            row(stringResource(R.string.about_website), stringResource(R.string.about_website_text), PrudiiIcons.OpenOutside, trailing = {}) { open(context, WEBSITE) }
            row(stringResource(R.string.third_title), stringResource(R.string.third_text), PrudiiIcons.Folder) { onOpen(SettingsPages.LICENSES) }
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.about_copyright), Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The full text of the Prudii Source-Available License, selectable and to copy. */
@Composable
internal fun LicenseRoute(onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val text by produceState<String?>(null, context) { value = withContext(Dispatchers.IO) { readAsset(context, OWN_LICENSE_ASSET) } }
    SettingsPane(stringResource(R.string.license_title), onBack, stringResource(R.string.settings_back), modifier) {
        val shown = text
        if (shown != null) {
            LicenseText(shown)
            if (shown.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                QuietButton(stringResource(R.string.license_copy), { copy(context, shown) }, Modifier.fillMaxWidth(), PrudiiIcons.Copy)
            }
        }
    }
}

private fun copy(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Prudii Source-Available License", text))
}

@Composable
private fun LicenseText(text: String) {
    SelectionContainer {
        Text(
            text, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp),
        )
    }
}

/** The licenses of the components in the app; a tap opens the text of one. */
@Composable
internal fun ThirdPartyRoute(onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
    SettingsPane(stringResource(R.string.third_title), onBack, stringResource(R.string.settings_back), modifier) {
        Text(stringResource(R.string.third_intro), Modifier.padding(horizontal = 4.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        var openIndex by rememberSaveable { mutableStateOf(-1) }
        RowCard {
            ThirdParties.forEachIndexed { index, third ->
                val open = openIndex == index
                row(
                    third.title, stringResource(third.license),
                    trailing = { UnfoldCaret(open) },
                ) { openIndex = if (open) -1 else index }
                unfold(open) { block { ThirdDetail(third) } }
            }
        }
    }
}

@Composable
private fun ThirdDetail(third: Third) {
    val context = LocalContext.current
    val text by produceState<String?>(null, third.asset) { value = third.asset?.let { withContext(Dispatchers.IO) { readAsset(context, it) } } ?: "" }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(third.parts, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        val shown = text.orEmpty()
        if (shown.isNotEmpty()) LicenseText(shown.trim())
        else Text(stringResource(R.string.third_text_online), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        QuietButton(stringResource(R.string.third_open_online), { open(context, third.url) }, Modifier.fillMaxWidth(), PrudiiIcons.OpenOutside)
    }
}
