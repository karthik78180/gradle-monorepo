// shared/settings.gradle.kts — the domain's shared libraries, as ONE included build.
// The root build includes it with includeBuild("shared"); functions consume a library by
// coordinates ("monorepo.shared:<lib>") and Gradle substitutes the project. Nothing is published.
// An included build inherits neither repositories nor catalogs, so both are declared again here
// from the same files: one source of truth per platform version.
pluginManagement {
    includeBuild("../build-logic")
    repositories {
        gradlePluginPortal()   // PRODUCTION: Artifactory plugin virtual repo
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()         // PRODUCTION: Artifactory maven virtual repo
    }
    versionCatalogs {
        // sharedLibs for the libraries' own dependencies; the jvm-v1/jvm-v2 catalogs only provide each
        // platform version's JDK, so shared code is tested on every JDK that consumes it.
        create("sharedLibs") { from(files("../gradle/shared.versions.toml")) }
        create("jvmV1Libs") { from(files("../gradle/jvm-v1.versions.toml")) }
        create("jvmV2Libs") { from(files("../gradle/jvm-v2.versions.toml")) }
    }
}

rootProject.name = "shared"

// Every folder with a build.gradle.kts is a shared library; adding one never edits this file.
file(".").listFiles { f -> f.isDirectory && !f.name.startsWith(".") && f.name != "build" && f.name != "gradle" }
    ?.onEach { dir ->
        if (!dir.resolve("build.gradle.kts").isFile) {
            throw GradleException("'shared/${dir.name}' has no build.gradle.kts. Every folder under shared/ is a library.")
        }
    }
    ?.sortedBy { it.name }
    ?.forEach { include(it.name) }

// Guard: every shared library applies the shared convention (same mechanism as the root build).
gradle.lifecycle.afterProject {
    if (path != ":" && !pluginManager.hasPlugin("company.shared-library")) {
        throw GradleException("Shared library $path must apply plugins { id(\"company.shared-library\") }.")
    }
}
