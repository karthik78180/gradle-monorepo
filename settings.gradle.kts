// settings.gradle.kts — Gradle 9.9.4, Kotlin DSL
// The only place that decides WHICH projects exist and WHERE versions/repositories come from.

pluginManagement {
    // Convention plugins (one artifact per platform version, see build-logic/).
    includeBuild("build-logic")
    repositories {
        // PRODUCTION: replace both with the Artifactory virtual repo for Gradle plugins.
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    // Projects may not declare their own repositories (supply-chain control, section 14).
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        // PRODUCTION: maven { name = "artifactory"; url = uri("https://artifactory.example.com/artifactory/maven-virtual"); credentials(PasswordCredentials::class) }
        mavenCentral()
    }
    versionCatalogs {
        // One catalog per platform version + one for shared/ libraries (section 9).
        create("jvmV1Libs") { from(files("gradle/jvm-v1.versions.toml")) }
        create("jvmV2Libs") { from(files("gradle/jvm-v2.versions.toml")) }
        create("sharedLibs") { from(files("gradle/shared.versions.toml")) }
    }
}

rootProject.name = "orders-domain-monorepo"

// ---------------------------------------------------------------------------
// shared/ is ONE included build holding all of the domain's shared libraries (section 5).
// Functions depend on them by coordinates, e.g. implementation("monorepo.shared.common:common-lib");
// Gradle substitutes the included project. Shared libraries are never published.
// ---------------------------------------------------------------------------
includeBuild("shared")

// ---------------------------------------------------------------------------
// Remote build cache (section 12.2). Configured only when CI provides a URL.
// Push ONLY when GRADLE_CACHE_PUSH is exactly "true" (an empty variable still counts as
// "present", so isPresent would be wrong). The real control is server-side: PR jobs get a
// read-only credential, so even a PR that edits this file cannot write to the cache.
// ---------------------------------------------------------------------------
val remoteCacheUrl = providers.environmentVariable("GRADLE_REMOTE_CACHE_URL").orNull
if (remoteCacheUrl != null) {
    buildCache {
        remote<HttpBuildCache> {
            url = uri(remoteCacheUrl)
            isAllowInsecureProtocol = url?.host in setOf("localhost", "127.0.0.1")   // local cache-node testing only
            isPush = providers.environmentVariable("GRADLE_CACHE_PUSH").map { it == "true" }.getOrElse(false)
            providers.environmentVariable("GRADLE_CACHE_USER").orNull?.let { user ->
                credentials {
                    username = user
                    password = providers.environmentVariable("GRADLE_CACHE_TOKEN").get()
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Module discovery: a directory with a build.gradle.kts under one of these roots
// IS a module. Adding a module never requires editing this file.
// ---------------------------------------------------------------------------
val moduleRoots = listOf("functions/jvm-v1", "functions/jvm-v2")
val seen = mutableMapOf<String, String>()

moduleRoots.forEach { root ->
    file(root).listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
        ?.onEach { dir ->
            // A folder under a module root without build.gradle.kts is a mistake (e.g. a half-migrated
            // module still on Groovy build.gradle): fail instead of silently skipping it.
            if (!dir.resolve("build.gradle.kts").isFile) {
                throw GradleException("'$root/${dir.name}' has no build.gradle.kts. Every folder under $root is a module.")
            }
        }
        ?.sortedBy { it.name }
        ?.forEach { dir ->
            // Module names must be unique across platform versions: they are the artifactId,
            // the tag (<module>@<semver>) and the maintenance-branch component (section 10).
            seen.put(dir.name, root)?.let { other ->
                throw GradleException("Module name '${dir.name}' exists in both '$other' and '$root'. Names must be unique.")
            }
            include(":${root.replace('/', ':')}:${dir.name}")
        }
}

// ---------------------------------------------------------------------------
// Guard: every function module MUST apply the convention plugin of its platform version.
// gradle.lifecycle.afterProject is Isolated-Projects-safe: it only touches the
// project it is called for.
// ---------------------------------------------------------------------------
// NOTE: the action is isolated (serialised) by Gradle, so it must not capture
// script-level values; the map is therefore declared inside the lambda.
gradle.lifecycle.afterProject {
    val requiredPlugin = mapOf(
        ":functions:jvm-v1:" to "company.function.jvm-v1",
        ":functions:jvm-v2:" to "company.function.jvm-v2",
    )
    requiredPlugin.entries.firstOrNull { path.startsWith(it.key) }?.let { (prefix, pluginId) ->
        if (!pluginManager.hasPlugin(pluginId)) {
            throw GradleException("Project $path is under '$prefix' and must apply plugins { id(\"$pluginId\") }.")
        }
    }
}
