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
    }
}

rootProject.name = "OpenCrow"

// Pure Kotlin/JVM modules: all agent, session and cost logic. Testable without an Android SDK.
include(":core:cost")
include(":core:runtime")

// Android shell. Skipped automatically when no Android SDK is configured, so the
// core modules still build and test on any machine (CI, cloud, laptop without Studio).
val hasAndroidSdk = System.getenv("ANDROID_HOME") != null ||
    System.getenv("ANDROID_SDK_ROOT") != null ||
    file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") }
if (hasAndroidSdk) {
    include(":app")
} else {
    logger.lifecycle("OpenCrow: no Android SDK found, skipping :app (core modules only)")
}
