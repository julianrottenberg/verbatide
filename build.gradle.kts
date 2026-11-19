// Top-level build file. Versions live in gradle/libs.versions.toml.
// AGP 9 compiles Kotlin itself, so there is no separate kotlin-android plugin.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
