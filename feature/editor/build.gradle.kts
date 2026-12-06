// AgentIDE — com.agentide.feature.editor module.
// AGP 9.5.0 rule: NO `org.jetbrains.kotlin.android` plugin is applied
// anywhere in this project. AGP 9 has built-in Kotlin support; only
// the Compose plugin (version = Kotlin version) is used where needed.

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.agentide.feature.editor"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 24
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":core:filesystem"))
    implementation(project(":editor:bridge"))
    implementation(project(":editor:lsp"))
    // SoraX editor engine (v0.23.0): the code editor View,
    // TextMate highlighting, and the native Oniguruma regex it
    // needs. textmate is compileOnly on editor + oniguruma, so
    // all three are declared here.
    implementation(libs.sorax.editor)
    implementation(libs.sorax.language.textmate)
    implementation(libs.sorax.oniguruma.native)
    implementation(project(":runtime:manager"))
    implementation(project(":feature:git"))
    implementation(project(":feature:terminal"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
