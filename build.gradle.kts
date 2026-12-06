// AgentIDE — root build file.
// AGP 9.5.0 / Gradle 9.6.0 / Kotlin 2.4.21 / JDK 17.
// See docs/BUILD.md for the toolchain requirements.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.ksp) apply false
}
