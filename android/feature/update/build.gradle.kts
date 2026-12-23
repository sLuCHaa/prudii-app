plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.prudii.mail.update"
    compileSdk = 37

    defaultConfig {
        minSdk = 29
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        targetSdk = 36
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    // Only core:data (plan 4.2): the module can be left out of a Play Store build.
    api(project(":core:data"))
    implementation(libs.okhttp)
    implementation(libs.work.runtime)

    testImplementation(libs.bundles.unit.test)
    testImplementation(libs.mockwebserver3)
    testImplementation(libs.work.testing)
}
