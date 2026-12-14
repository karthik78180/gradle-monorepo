import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.jvm.tasks.Jar
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType

/**
 * The platform versions this monorepo supports. The folder name (functions/jvm-v1, functions/jvm-v2)
 * only identifies a module's platform version; it decides which platform plugin and JDK apply.
 * Adding jvm-v3 = one enum entry + one convention project. SHARED is the shared/ included build.
 */
enum class PlatformVersion(val dir: String, val catalog: String) {
    V1("jvm-v1", "jvmV1Libs"),
    V2("jvm-v2", "jvmV2Libs"),
    SHARED("shared", "sharedLibs");

    /** Path prefix of a function module. Shared libraries live in their own included build (path ":<lib>"). */
    val pathPrefix: String get() = ":functions:$dir:"
}

/** Maven group of shared libraries: a local substitution key only, because they are never published. */
const val SHARED_GROUP = "monorepo.shared"

/**
 * Applies everything that is the same for every platform version, parameterised by version.
 * Called from the precompiled script plugins company.function.jvm-v1 / -v2 / company.shared-library.
 */
fun Project.configurePlatformVersion(platform: PlatformVersion) {
    // 1. Location guard: a module can only use its own platform version's plugin; a shared library only lives
    //    in the shared/ included build.
    if (platform == PlatformVersion.SHARED) {
        if (isolated.rootProject.name != "shared" || path == ":") {
            throw GradleException("$path applies company.shared-library but is not a library of the shared/ included build")
        }
    } else if (!path.startsWith(platform.pathPrefix)) {
        throw GradleException("$path applies the ${platform.dir} convention but is not under ${platform.pathPrefix}")
    }

    val catalog = extensions.getByType<VersionCatalogsExtension>().named(platform.catalog)
    val jdk = catalog.findVersion("jdk").orElseThrow().requiredVersion.toInt()

    // 2. Toolchain: compile, test and javadoc all use this JDK, independent of the daemon JVM.
    extensions.getByType<JavaPluginExtension>().toolchain.languageVersion.set(JavaLanguageVersion.of(jdk))

    // 3. --release pins the language level AND the platform API (source/target do not check APIs).
    tasks.withType<JavaCompile>().configureEach { options.release.set(jdk) }

    // 4. Test stack per platform version: modules never declare test framework versions.
    dependencies.add("testImplementation", dependencies.platform(catalog.findLibrary("junit-bom").orElseThrow().get()))
    dependencies.add("testImplementation", catalog.findLibrary("junit-jupiter").orElseThrow().get())
    dependencies.add("testRuntimeOnly", catalog.findLibrary("junit-launcher").orElseThrow().get())
    tasks.withType<Test>().configureEach { useJUnitPlatform() }

    // 4b. shared/ code is compiled for 21 but runs on every platform version's JDK: test it on each one.
    if (platform == PlatformVersion.SHARED) {
        val sourceSets = extensions.getByType<SourceSetContainer>()
        val toolchains = extensions.getByType<JavaToolchainService>()
        PlatformVersion.entries.filter { it != PlatformVersion.SHARED }
            .map { extensions.getByType<VersionCatalogsExtension>().named(it.catalog).findVersion("jdk").orElseThrow().requiredVersion.toInt() }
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

    // 5. Dependency fence: modules are independent. A function never depends on another project of
    //    this build; shared code comes from the shared/ included build by coordinates.
    //    (The org.gradle.jvm.version attribute separately blocks 25-bytecode on a 21 classpath.)
    if (platform != PlatformVersion.SHARED) {
        configurations.configureEach {
            dependencies.withType(ProjectDependency::class.java).configureEach {
                throw GradleException("${project.path} may not depend on project '$path'. Modules are independent; " +
                    "put shared code in shared/<lib> and depend on \"$SHARED_GROUP:<lib>\".")
            }
        }
    }

    // 6. Release fingerprint of the shipped bytes (functions only), see ReleaseFingerprint.
    //    The runtime classpath includes the shared/ jars, so a shared change moves every consumer's fingerprint.
    if (platform != PlatformVersion.SHARED) {
        tasks.register<ReleaseFingerprint>("releaseFingerprint") {
            artifact.set(tasks.named<Jar>("jar").flatMap { it.archiveFile })
            runtimeClasspath.from(configurations.named("runtimeClasspath"))
            output.set(layout.buildDirectory.file("release/fingerprint.txt"))
        }
    }

    // Shared libraries stop here: no coordinates beyond the substitution key, no version, no release.
    if (platform == PlatformVersion.SHARED) {
        group = SHARED_GROUP
        return
    }

    // 7. Coordinates: group from the repo-level company.group property (never derived from the
    //    project path, so moving a module from jvm-v1 to jvm-v2 keeps groupId:artifactId).
    group = providers.gradleProperty("company.group").orNull
        ?: throw GradleException("Set company.group=<groupId> in the root gradle.properties")

    // 8. Version: the module's own gradle.properties `version=` is the single source of truth
    //    (the version of the LAST release on this branch). Release builds pass -Pcompany.release=true.
    //    Any other build is labelled with the NEXT version as a -SNAPSHOT, so it sorts above the last
    //    release: next MINOR by default (main), next PATCH with -Pcompany.snapshotBump=patch (maintenance/*).
    val declared = version.toString()
    val m = Regex("""(\d+)\.(\d+)\.(\d+)""").matchEntire(declared)
        ?: throw GradleException("$path: gradle.properties must declare version=MAJOR.MINOR.PATCH (found '$declared')")
    val (major, minor, patch) = m.destructured.toList().map { it.toInt() }
    val isRelease = providers.gradleProperty("company.release").map { it.toBoolean() }.getOrElse(false)
    val bumpPatch = providers.gradleProperty("company.snapshotBump").map { it == "patch" }.getOrElse(false)
    version = when {
        isRelease -> declared
        bumpPatch -> "$major.$minor.${patch + 1}-SNAPSHOT"
        else -> "$major.${minor + 1}.0-SNAPSHOT"
    }
}
