// shared/settings.gradle.kts — the domain's shared libraries, as ONE included build.
// The root build includes it with includeBuild("shared"); functions consume a library by
// coordinates ("monorepo.shared.<area>:<lib>") and Gradle substitutes the project. Nothing is published.
// Three areas: common/ (JDK only, every platform version), jvm-v1/ and jvm-v2/ (tied to one platform version).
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
        // sharedLibs for shared/common; jvmV1Libs / jvmV2Libs for shared/jvm-v1 and shared/jvm-v2, and for the
        // JDKs that shared/common is tested on.
        create("sharedLibs") { from(files("../gradle/shared.versions.toml")) }
        create("jvmV1Libs") { from(files("../gradle/jvm-v1.versions.toml")) }
        create("jvmV2Libs") { from(files("../gradle/jvm-v2.versions.toml")) }
    }
}

rootProject.name = "shared"

// Every folder with a build.gradle.kts under an area is a shared library; adding one never edits this file.
// The same name may exist in two areas (for example a jvm-v1 and a jvm-v2 version of one library):
// the group (monorepo.shared.<area>) tells them apart.
val areas = listOf("common", "jvm-v1", "jvm-v2")
file(".").listFiles { f -> f.isDirectory && !f.name.startsWith(".") && f.name !in setOf("build", "gradle") && f.name !in areas }
    ?.forEach { throw GradleException("'shared/${it.name}' is not an area. Put libraries under shared/common, shared/jvm-v1 or shared/jvm-v2.") }
areas.forEach { area ->
    file(area).listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
        ?.onEach { dir ->
            if (!dir.resolve("build.gradle.kts").isFile) {
                throw GradleException("'shared/$area/${dir.name}' has no build.gradle.kts. Every folder under shared/$area is a library.")
            }
        }
        ?.sortedBy { it.name }
        ?.forEach { dir -> include(":$area:${dir.name}") }
}

// Guard: every shared library applies the convention of its area (same mechanism as the root build).
gradle.lifecycle.afterProject {
    val area = path.split(":").getOrNull(1)
    if (path.count { it == ':' } == 2 && area != null) {
        val pluginId = "company.shared.$area"
        if (!pluginManager.hasPlugin(pluginId)) {
            throw GradleException("Shared library $path must apply plugins { id(\"$pluginId\") }.")
        }
    }
}
