pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://pkgs.dev.azure.com/MicrosoftDeviceSDK/DuoSDK-Public/_packaging/Duo-SDK-Feed/maven/v1")
            content { includeGroup("com.microsoft.device.display") }
        }
    }
}

rootProject.name = "prudii-android"

include(":app", ":core:rules", ":core:sync", ":core:mail", ":core:data", ":core:ui", ":feature:inbox", ":feature:accounts", ":feature:reader", ":feature:compose", ":feature:settings", ":feature:update")
