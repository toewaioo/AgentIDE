// AgentIDE — root settings.
// Phase 1 foundation. See docs/ARCHITECTURE.md.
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

rootProject.name = "agentide"

// SoraX (v0.23.0) — the Sora editor engine, vendored from
// https://github.com/RohitKushvaha01/soraX.git (v0.24.7) at
// soraX/ and built from source as an included build, as
// Xed-Editor does. The "soraX:..." coordinates are placeholders
// that Gradle replaces with the matching project in the soraX
// build; they are never published or resolved from a repository.
includeBuild("soraX") {
    dependencySubstitution {
        substitute(module("soraX:editor")).using(project(":editor"))
        substitute(module("soraX:language-textmate")).using(project(":language-textmate"))
        substitute(module("soraX:oniguruma-native")).using(project(":oniguruma-native"))
    }
}

include(":app")
include(":core:common")
include(":core:database")
include(":core:filesystem")
include(":core:security")
include(":feature:workspace")
include(":feature:editor")
include(":feature:terminal")
include(":feature:agents")
include(":feature:git")
include(":runtime:manager")
include(":agent:opencode")
include(":editor:bridge")
include(":editor:lsp")
include(":terminal:pty")
