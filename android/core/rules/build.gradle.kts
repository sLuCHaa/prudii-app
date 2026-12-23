plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

val fixturesDir = rootProject.projectDir.resolve("../test-fixtures")

// The list of tracker domains lives once, in the desktop app. It is copied into the resources when building.
tasks.processResources {
    from(rootProject.projectDir.resolve("../src/lib/trackerDomains.json"))
}

tasks.test {
    inputs.dir(fixturesDir).withPropertyName("fixtures")
    systemProperty("fixtures.dir", fixturesDir.absolutePath)
}

dependencies {
    implementation(libs.jsoup)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
