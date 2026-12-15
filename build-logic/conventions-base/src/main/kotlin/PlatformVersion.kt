import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType

/**
 * The platform versions this monorepo supports. The folder name (functions/jvm-v1, functions/jvm-v2)
 * only identifies a module's platform version; it decides which platform plugin and JDK apply.
 * Adding jvm-v3 = one entry here, one in SharedArea, and one convention project.
 */
enum class PlatformVersion(val dir: String, val catalog: String) {
    V1("jvm-v1", "jvmV1Libs"),
    V2("jvm-v2", "jvmV2Libs");

    /** Path prefix of a function module in the root build. */
    val pathPrefix: String get() = ":functions:$dir:"
}

/** Common prefix of every shared-library group. A local substitution key only: shared libraries are never published. */
const val SHARED_GROUP_PREFIX = "monorepo.shared"

/**
 * The three areas of the shared/ included build:
 * - shared/common/<lib>: JDK-only code that both platform versions use. Built for the lowest JDK, tested on every JDK.
 * - shared/jvm-v1/<lib>, shared/jvm-v2/<lib>: code tied to one platform version's libraries (for example Vert.x 3 or 5),
 *   using that platform version's catalog and JDK. Only functions of the same platform version may use them.
 */
enum class SharedArea(val dir: String, val catalog: String, val platform: PlatformVersion?) {
    COMMON("common", "sharedLibs", null),
    JVM_V1("jvm-v1", "jvmV1Libs", PlatformVersion.V1),
    JVM_V2("jvm-v2", "jvmV2Libs", PlatformVersion.V2);

    /** Maven group used for included-build substitution, e.g. monorepo.shared.jvm-v1:<lib>. */
    val group: String get() = "$SHARED_GROUP_PREFIX.$dir"

    /** Path prefix of a library inside the shared/ included build. */
    val pathPrefix: String get() = ":$dir:"

    /** The shared areas a consumer in this area may depend on: itself and common. */
    val allowedDependencies: Set<SharedArea> get() = setOf(this, COMMON)

    companion object {
        fun of(platform: PlatformVersion): SharedArea = entries.single { it.platform == platform }
    }
}

/** Toolchain, --release and test stack, identical for functions and shared libraries. Returns the JDK. */
private fun Project.configureJava(catalog: VersionCatalog): Int {
    val jdk = catalog.findVersion("jdk").orElseThrow().requiredVersion.toInt()

    // Toolchain: compile, test and javadoc all use this JDK, independent of the daemon JVM.
    extensions.getByType<JavaPluginExtension>().toolchain.languageVersion.set(JavaLanguageVersion.of(jdk))

    // --release pins the language level AND the platform API. Gradle does not pass it by itself:
    // with only a toolchain it passes -source/-target, which do not check API use (verified, ADR-0001 §7.3).
    tasks.withType<JavaCompile>().configureEach { options.release.set(jdk) }

    // Test stack per platform version: modules never declare test framework versions.
    dependencies.add("testImplementation", dependencies.platform(catalog.findLibrary("junit-bom").orElseThrow().get()))
    dependencies.add("testImplementation", catalog.findLibrary("junit-jupiter").orElseThrow().get())
    dependencies.add("testRuntimeOnly", catalog.findLibrary("junit-launcher").orElseThrow().get())
    tasks.withType<Test>().configureEach { useJUnitPlatform() }
    return jdk
}

/** Rejects a dependency on a shared library of an area this project may not use. */
private fun Project.fenceSharedAreas(allowed: Set<SharedArea>, ownerDescription: String) {
    val allowedGroups = allowed.map { it.group }.toSet()
    configurations.configureEach {
        dependencies.withType(ExternalModuleDependency::class.java).configureEach {
            val g = group
            if (g != null && g.startsWith(SHARED_GROUP_PREFIX) && g !in allowedGroups) {
                throw GradleException("${project.path} ($ownerDescription) may not depend on '$g:$name'. " +
                    "Allowed shared groups: ${allowedGroups.sorted().joinToString()}.")
            }
        }
    }
}

/**
 * Everything a function module gets: called from company.function.jvm-v1 / company.function.jvm-v2.
 */
fun Project.configureFunction(platform: PlatformVersion) {
    // 1. Location guard: a module can only use its own platform version's plugin.
    if (!path.startsWith(platform.pathPrefix)) {
        throw GradleException("$path applies the ${platform.dir} convention but is not under ${platform.pathPrefix}")
    }

    // 2-4. Toolchain, --release, test stack.
    configureJava(extensions.getByType<VersionCatalogsExtension>().named(platform.catalog))

    // 5. Dependency fence. Modules are independent: no project dependencies at all; shared code comes from
    //    the shared/ included build by coordinates, and only from shared/common or this platform version's area.
    //    (The org.gradle.jvm.version attribute separately blocks 25-bytecode on a 21 classpath.)
    configurations.configureEach {
        dependencies.withType(ProjectDependency::class.java).configureEach {
            throw GradleException("${project.path} may not depend on project '$path'. Modules are independent; " +
                "put shared code in shared/<area>/<lib> and depend on \"$SHARED_GROUP_PREFIX.<area>:<lib>\".")
        }
    }
    fenceSharedAreas(SharedArea.of(platform).allowedDependencies, "a ${platform.dir} function")

    // 6. Coordinates: group from the repo-level company.group property (never derived from the
    //    project path, so moving a module from jvm-v1 to jvm-v2 keeps groupId:artifactId).
    group = providers.gradleProperty("company.group").orNull
        ?: throw GradleException("Set company.group=<groupId> in the root gradle.properties")

    // 7. Version: the module's own gradle.properties `version=` is the single source of truth, the version of
    //    the last release on this branch. Every build uses it as is; only a release-tag build in CI publishes.
    val declared = version.toString()
    if (!Regex("""\d+\.\d+\.\d+""").matches(declared)) {
        throw GradleException("$path: gradle.properties must declare version=MAJOR.MINOR.PATCH (found '$declared')")
    }
}

/**
 * Everything a shared library gets: called from company.shared.common / company.shared.jvm-v1 / company.shared.jvm-v2.
 * Shared libraries have no version and are never published; functions bundle them into their fat jar.
 */
fun Project.configureSharedLibrary(area: SharedArea) {
    // 1. Location guard: only inside the shared/ included build, in the folder of its area.
    if (isolated.rootProject.name != "shared" || !path.startsWith(area.pathPrefix)) {
        throw GradleException("$path applies company.shared.${area.dir} but is not under shared/${area.dir}/ of the shared/ included build")
    }

    // 2-4. Toolchain, --release, test stack from the area's catalog.
    val catalogs = extensions.getByType<VersionCatalogsExtension>()
    val jdk = configureJava(catalogs.named(area.catalog))

    // 4b. shared/common is compiled for the lowest JDK but runs on every platform version's JDK: test it on each one.
    if (area == SharedArea.COMMON) {
        val sourceSets = extensions.getByType<SourceSetContainer>()
        val toolchains = extensions.getByType<JavaToolchainService>()
        PlatformVersion.entries
            .map { catalogs.named(it.catalog).findVersion("jdk").orElseThrow().requiredVersion.toInt() }
            .filter { it != jdk }.distinct()
            .forEach { consumerJdk ->
                val testOnJdk = tasks.register("testOnJdk$consumerJdk", Test::class.java) {
                    description = "Runs shared tests on JDK $consumerJdk, the runtime of a consuming platform version."
                    group = "verification"
                    testClassesDirs = sourceSets.getByName("test").output.classesDirs
                    classpath = sourceSets.getByName("test").runtimeClasspath
                    javaLauncher.set(toolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(consumerJdk)) })
                }
                tasks.named("check") { dependsOn(testOnJdk) }
            }
    }

    // 5. Fence: a library may use libraries of its own area and of common, nothing else.
    val allowedPrefixes = area.allowedDependencies.map { it.pathPrefix }
    configurations.configureEach {
        dependencies.withType(ProjectDependency::class.java).configureEach {
            if (allowedPrefixes.none { path.startsWith(it) }) {
                throw GradleException("${project.path} (shared/${area.dir}) may not depend on project '$path'. " +
                    "Allowed: ${area.allowedDependencies.joinToString(" and ") { "shared/${it.dir}" }}.")
            }
        }
    }
    fenceSharedAreas(area.allowedDependencies, "a shared/${area.dir} library")

    // 6. Coordinates: the substitution key only.
    group = area.group
}
