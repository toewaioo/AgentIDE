// AgentIDE — com.agentide.editor.lsp module (Phase 11: LSP client).
// AGP 9.5.0 rule: NO `org.jetbrains.kotlin.android` plugin is applied
// anywhere in this project. AGP 9 has built-in Kotlin support; only
// the Compose plugin (version = Kotlin version) is used where needed.
//
// Dependency direction (deliberate, cycle-free): :editor:lsp depends on
// :editor:bridge for the DiagnosticsProvider/EditorDiagnostic contract
// defined there. :editor:bridge does NOT depend on :editor:lsp — the
// bridge only takes a DiagnosticsProvider as an optional constructor
// parameter, supplied by the app/feature wiring. The reverse dependency
// would be a Gradle module cycle.

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.agentide.editor.lsp"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 24
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":editor:bridge"))
    // Proot argv + environment for language servers (v0.4.0):
    // servers run inside the Ubuntu guest, built from RuntimePaths.
    implementation(project(":runtime:manager"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    // javax.inject (@Singleton / @Inject) only — no Hilt plugin or
    // codegen in this module; the app module provides the bindings.
    implementation(libs.hilt.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
