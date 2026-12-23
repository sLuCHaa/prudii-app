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

tasks.test {
    inputs.dir(fixturesDir).withPropertyName("fixtures")
    systemProperty("fixtures.dir", fixturesDir.absolutePath)
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
