plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.prudii.mail.sync"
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
    api(project(":core:mail"))
    implementation(libs.work.runtime)
    implementation(libs.coroutines.android)

    testImplementation(testFixtures(project(":core:mail")))
    testImplementation(libs.bundles.unit.test)
    testImplementation(libs.work.testing)
}
