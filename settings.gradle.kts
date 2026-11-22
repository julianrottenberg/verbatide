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
        // Robolectric's two large runtime jars (207 MB and 165 MB) come from
        // Google's copy of Maven Central, and only they: Maven Central answers
        // 429 to the CI runner's IPv4 address for them (2026-11-22). Same
        // files, still checked against gradle/verification-metadata.xml, so a
        // changed copy fails the build.
        exclusiveContent {
            forRepository {
                maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralGoogleCopy" }
            }
            filter {
                includeModule("org.robolectric", "android-all-instrumented")
                includeModule("org.robolectric", "nativeruntime-dist-compat")
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "verbatide"
include(":app")
