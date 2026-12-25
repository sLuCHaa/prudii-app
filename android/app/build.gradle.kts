import java.net.URI
import java.net.URISyntaxException

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Set in the user's ~/.gradle/gradle.properties; absent in CI.
val testKeystore = providers.gradleProperty("prudii.testKeystore").orNull
val testKeystorePassword = providers.gradleProperty("prudii.testKeystorePassword").orNull
if ((testKeystore == null) != (testKeystorePassword == null)) {
    // Otherwise the APK would silently get the debug key and not install over the last one.
    throw GradleException(
        "Set both prudii.testKeystore and prudii.testKeystorePassword, or neither of them.",
    )
}

// Test variant for a local mail server (docs/android/testapp.md): -PprudiiLokal installs next to
// the existing app under its own ID; -PprudiiLokalCa=<pem> makes only that variant trust the
// test certificate. Without the switch nothing changes.
val lokal = providers.gradleProperty("prudiiLokal").isPresent
val lokalCa = providers.gradleProperty("prudiiLokalCa").orNull
if (lokalCa != null && !lokal) {
    throw GradleException("-PprudiiLokalCa needs -PprudiiLokal.")
}
// -PprudiiLokalGraph=<https-url> points the local variant's Outlook accounts at a test Graph server
// (docs/android/messung/testgraph.py) and swaps Microsoft sign-in for an invented test account.
val lokalGraph = providers.gradleProperty("prudiiLokalGraph").orNull
if (lokalGraph != null) {
    if (!lokal) throw GradleException("-PprudiiLokalGraph needs -PprudiiLokal.")
    val uri: URI? = try { URI(lokalGraph) } catch (e: URISyntaxException) { null }
    if (uri == null || uri.scheme != "https" || uri.host != "localhost") {
        throw GradleException("-PprudiiLokalGraph must be an https url on localhost.")
    }
}
// -PwithoutUpdates leaves the update module out (a Play Store build must not update itself).
val updates = !providers.gradleProperty("withoutUpdates").isPresent
val lokalRes = layout.buildDirectory.dir("generated/lokal/res").get().asFile

android {
    namespace = "com.prudii.mail"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.prudii.mail"
        manifestPlaceholders["networkConfig"] = "@xml/network_security_config"
        minSdk = 29
        targetSdk = 36
        // The release workflow passes both (scripts/android-version.sh); local builds keep the defaults.
        versionCode = providers.gradleProperty("versionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("versionName").orNull ?: "0.1.0"
        buildConfigField("boolean", "UPDATES", updates.toString())
    }

    if (lokal) {
        sourceSets.getByName("debug").res.srcDir(lokalRes)
        val dir = lokalRes
        dir.resolve("values").mkdirs()
        dir.resolve("values/strings.xml").writeText(
            """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name" translatable="false">Prudii Lokal</string>
</resources>
""",
        )
        if (lokalCa != null) {
            dir.resolve("raw").mkdirs()
            dir.resolve("xml").mkdirs()
            file(lokalCa).copyTo(dir.resolve("raw/lokal_ca.pem"), overwrite = true)
            dir.resolve("xml/network_security_config_lokal.xml").writeText(
                """<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="false">
        <trust-anchors>
            <certificates src="system" />
            <certificates src="@raw/lokal_ca" />
        </trust-anchors>
    </base-config>
</network-security-config>
""",
            )
        }
    }

    signingConfigs {
        if (testKeystore != null && testKeystorePassword != null) {
            create("prudiiTest") {
                storeFile = file(testKeystore)
                storePassword = testKeystorePassword
                keyAlias = "prudii-test"
                keyPassword = testKeystorePassword
            }
        }
        // Release key from the environment (CI only); without it release stays unsigned.
        if (System.getenv("ANDROID_KEYSTORE_PATH") != null) {
            create("prudiiRelease") {
                storeFile = file(System.getenv("ANDROID_KEYSTORE_PATH"))
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = if (lokal) ".debug.lokal" else ".debug"
            buildConfigField("String", "LOKAL_GRAPH", "\"${lokalGraph ?: ""}\"")
            // The log of the 24 h test is shared from here; it is not part of the release.
            buildConfigField("boolean", "DIAGNOSTICS", "true")
            if (lokal) {
                manifestPlaceholders["networkConfig"] =
                    if (lokalCa != null) "@xml/network_security_config_lokal" else "@xml/network_security_config"
            }
            signingConfigs.findByName("prudiiTest")?.let { signingConfig = it }
        }
        // Fast test APK: like release (not debuggable, R8), but installs over the test app
        // (same ID with ".debug", same test key, versionCode 1) so the accounts stay.
        // No src/debug here: no user certificates are trusted, as in release.
        create("schnell") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            applicationIdSuffix = ".debug"
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            buildConfigField("String", "LOKAL_GRAPH", "\"\"")
            buildConfigField("boolean", "DIAGNOSTICS", "true")
            signingConfig = signingConfigs.findByName("prudiiTest")
        }
        release {
            buildConfigField("String", "LOKAL_GRAPH", "\"\"")
            buildConfigField("boolean", "DIAGNOSTICS", "false")
            // Without the environment key: no signingConfig, an unsigned APK beats one signed with a debug key.
            signingConfigs.findByName("prudiiRelease")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets.getByName("main").kotlin.srcDir(if (lokal) "src/lokal/kotlin" else "src/standard/kotlin")
    sourceSets.getByName("main").kotlin.srcDir(if (updates) "src/updates/kotlin" else "src/noupdates/kotlin")

    packaging {
        // Angus Mail and Jakarta Mail ship the same notice files; keep them in the APK.
        resources.merges += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md")
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

// The local variant is for a device test only: no release build next to it.
androidComponents {
    beforeVariants(selector().withBuildType("release")) { it.enable = !lokal }
    beforeVariants(selector().withBuildType("schnell")) { it.enable = !lokal }
}

dependencies {
    implementation(project(":core:sync"))
    implementation(project(":core:ui"))
    implementation(project(":feature:inbox"))
    implementation(project(":feature:accounts"))
    implementation(project(":feature:reader"))
    implementation(project(":feature:compose"))
    implementation(project(":feature:settings"))
    if (updates) implementation(project(":feature:update"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.exifinterface)

    testImplementation(libs.bundles.unit.test)
    testImplementation(testFixtures(project(":core:mail")))
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.work.testing)
}
