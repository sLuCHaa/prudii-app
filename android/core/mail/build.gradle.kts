plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.prudii.mail.mail"
    compileSdk = 37

    defaultConfig {
        minSdk = 29
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testFixtures {
        enable = true
    }

    testOptions {
        targetSdk = 36
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    api(project(":core:data"))
    implementation(libs.angus.mail)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.play.services.auth)
    implementation(libs.msal)

    testImplementation(libs.bundles.unit.test)
    testImplementation(libs.greenmail)
    testFixturesImplementation(libs.greenmail)
    testImplementation(libs.mockwebserver3)
}
