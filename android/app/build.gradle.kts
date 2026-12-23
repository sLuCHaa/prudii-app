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
val lokalRes = layout.buildDirectory.dir("generated/lokal/res").get().asFile

android {
    namespace = "com.prudii.mail"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.prudii.mail"
        manifestPlaceholders["networkConfig"] = "@xml/network_security_config"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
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
    }

    buildTypes {
        debug {
            applicationIdSuffix = if (lokal) ".debug.lokal" else ".debug"
            if (lokal) {
                manifestPlaceholders["networkConfig"] =
                    if (lokalCa != null) "@xml/network_security_config_lokal" else "@xml/network_security_config"
            }
            signingConfigs.findByName("prudiiTest")?.let { signingConfig = it }
        }
        // No signingConfig for release: an unsigned APK beats one signed with a debug key.
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        // Angus Mail and Jakarta Mail ship the same notice files; keep them in the APK.
        resources.merges += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md")
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(project(":core:sync"))
    implementation(project(":core:ui"))
    implementation(project(":feature:inbox"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)

    testImplementation(libs.bundles.unit.test)
    testImplementation(testFixtures(project(":core:mail")))
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.work.testing)
}
