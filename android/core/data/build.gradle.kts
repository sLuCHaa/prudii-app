plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.prudii.mail.data"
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
    api(libs.coroutines.android)

    testImplementation(libs.bundles.unit.test)
}
