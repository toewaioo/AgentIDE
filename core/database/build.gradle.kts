// AgentIDE — com.agentide.core.database module.
// AGP 9.5.0 rule: NO `org.jetbrains.kotlin.android` plugin is applied
// anywhere in this project. AGP 9 has built-in Kotlin support; only
// the Compose plugin (version = Kotlin version) is used where needed.

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.agentide.core.database"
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
    // api, not implementation: AgentIdeDatabase's supertype is
    // androidx.room3.RoomDatabase, so every module that references
    // the database class needs room3-runtime on its compile classpath.
    api(libs.androidx.room3.runtime)
    ksp(libs.androidx.room3.compiler)
    implementation(libs.kotlinx.coroutines.core)
}
