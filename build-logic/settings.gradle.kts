// build-logic/settings.gradle.kts
// Included build: does NOT inherit repositories or catalogs from the main build,
// so the same TOML files are re-declared here. One file per platform version remains the single source.
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        gradlePluginPortal()   // PRODUCTION: Artifactory plugin virtual repo
        mavenCentral()
    }
    versionCatalogs {
        create("jvmV1Libs") { from(files("../gradle/jvm-v1.versions.toml")) }
        create("jvmV2Libs") { from(files("../gradle/jvm-v2.versions.toml")) }
        create("sharedLibs") { from(files("../gradle/shared.versions.toml")) }
    }
}

rootProject.name = "build-logic"

// One Gradle project = one plugin artifact = one classpath.
// A project that applies company.function.jvm-v1 only gets conventions-jvm-v1's runtime classpath.
include("conventions-base", "conventions-jvm-v1", "conventions-jvm-v2", "conventions-shared")

// SKELETON ONLY: stand-ins for the two existing platform plugins.
// In production delete this line; the coordinates in the catalogs resolve from Artifactory.
includeBuild("../platform-plugins-stub")
