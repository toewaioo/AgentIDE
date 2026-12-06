// AgentIDE — :app module.
// AGP 9.5.0 rule: NO `org.jetbrains.kotlin.android` plugin.
// AGP 9 ships built-in Kotlin support; only the Compose plugin is
// applied (version = Kotlin version). See gradle/libs.versions.toml.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.agentide"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.agentide"
        minSdk = 24
        targetSdk = 36
        versionCode = 50
        versionName = "0.23.4"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        // Native PTY (terminal:pty) ships an arm64-v8a .so via CMake.
        // arm64-v8a is the primary and only shipped ABI in Phase 1.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // Pinned debug signing key (v0.5.8, 2026-11-30).
    //
    // WHY: AGP's default debug key lives at /root/.android/
    // debug.keystore, and a VM replacement wipes /root — the
    // keystore was regenerated during the v0.5.7 build
    // (2026-11-29 17:56 UTC), so v0.5.7+ are signed with a
    // DIFFERENT key than v0.5.6 and earlier. Android refuses
    // to update over an app signed with another key
    // ("package conflicts with an existing package") — Ko hit
    // exactly that installing v0.5.8, and the old key is
    // unrecoverable: he must uninstall once. This pinned key
    // (a copy of the 17:56 keystore, kept in the repo dir so
    // it survives VM replacements; gitignored, never commit
    // it) makes every future debug build sign with the same
    // key, so install-over updates keep working. Debug keys
    // use the well-known default passwords ("android" /
    // "androiddebugkey") — this is not a release key and must
    // never be used for one.
    signingConfigs {
        getByName("debug") {
            // file() here resolves against the app/ module dir;
            // the key lives at the project root.
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // v0.5.1: proot must be EXECUTED from nativeLibraryDir, so its
        // .so files have to be real files on disk. AGP 9 defaults to
        // extractNativeLibs=false (libs stay inside the APK, loadable
        // only via dlopen) — execve then fails with ENOENT ("No such
        // file or directory"), which is exactly what Ko hit on the
        // v0.5.0 retest. Legacy packaging extracts them at install.
        // The Complete Linux Installer reference sets the same flag.
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Room schema export location (exportSchema = true in AgentIdeDatabase).
// Schema JSON history is committed so migrations are reviewable.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":core:filesystem"))
    implementation(project(":core:security"))
    implementation(project(":feature:workspace"))
    implementation(project(":feature:editor"))
    implementation(project(":feature:terminal"))
    implementation(project(":feature:agents"))
    implementation(project(":feature:git"))
    implementation(project(":runtime:manager"))
    implementation(project(":agent:opencode"))
    implementation(project(":editor:bridge"))
    implementation(project(":terminal:pty"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
    implementation(libs.androidx.room3.runtime)
    ksp(libs.androidx.room3.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
}
