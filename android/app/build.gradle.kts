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

android {
    namespace = "com.prudii.mail"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.prudii.mail"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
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
            applicationIdSuffix = ".debug"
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
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.work.testing)
}
