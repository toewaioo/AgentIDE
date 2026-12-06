// AgentIDE — com.agentide.terminal.pty module.
// AGP 9.5.0 rule: NO `org.jetbrains.kotlin.android` plugin is applied
// anywhere in this project. AGP 9 has built-in Kotlin support; only
// the Compose plugin (version = Kotlin version) is used where needed.

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.agentide.terminal.pty"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 24
        // ARM64 only (spec): the PTY .so is built for arm64-v8a.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Native PTY (Phase 6): src/main/cpp/pty.cpp via CMake 3.22.1
    // (SDK cmake package, ~/sdk/android/cmake/3.22.1 on this VM).
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

}

dependencies {
    implementation(project(":core:common"))
    implementation(libs.kotlinx.coroutines.core)
}
