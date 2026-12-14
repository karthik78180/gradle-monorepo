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

/** The JVM lines this monorepo supports. Adding jvm-v3 = one enum entry + one convention project. */
enum class JvmLine(val dir: String, val catalog: String) {
    V1("jvm-v1", "jvmV1Libs"),
    V2("jvm-v2", "jvmV2Libs"),
    SHARED("shared", "sharedLibs");

    /** Path prefix of a function module. Shared libraries live in their own included build (path ":<lib>"). */
    val pathPrefix: String get() = ":functions:$dir:"
}

/** Maven group of shared libraries: a local substitution key only, because they are never published. */
const val SHARED_GROUP = "monorepo.shared"

/**
 * Applies everything that is the same for every line, parameterised by line.
 * Called from the precompiled script plugins company.function.jvm-v1 / -v2 / company.shared-library.
 */
fun Project.configureJvmLine(line: JvmLine) {
    // 1. Location guard: a module can only use its own line's plugin; a shared library only lives
    //    in the shared/ included build.
    if (line == JvmLine.SHARED) {
        if (isolated.rootProject.name != "shared" || path == ":") {
            throw GradleException("$path applies company.shared-library but is not a library of the shared/ included build")
        }
    } else if (!path.startsWith(line.pathPrefix)) {
        throw GradleException("$path applies the ${line.dir} convention but is not under ${line.pathPrefix}")
    }

    val catalog = extensions.getByType<VersionCatalogsExtension>().named(line.catalog)
    val jdk = catalog.findVersion("jdk").orElseThrow().requiredVersion.toInt()

    // 2. Toolchain: compile, test and javadoc all use this JDK, independent of the daemon JVM.
    extensions.getByType<JavaPluginExtension>().toolchain.languageVersion.set(JavaLanguageVersion.of(jdk))

    // 3. --release pins the language level AND the platform API (source/target do not check APIs).
    tasks.withType<JavaCompile>().configureEach { options.release.set(jdk) }

    // 4. Error Prone version is a per-line catalog entry (plugin is applied by the corporate plugin).
    configurations.matching { it.name == "errorprone" }.configureEach {
        dependencies.add(project.dependencies.create(catalog.findLibrary("errorprone-core").orElseThrow().get()))
    }

    // 5. Line-wide test stack: modules never declare test framework versions.
    dependencies.add("testImplementation", dependencies.platform(catalog.findLibrary("junit-bom").orElseThrow().get()))
    dependencies.add("testImplementation", catalog.findLibrary("junit-jupiter").orElseThrow().get())
    dependencies.add("testRuntimeOnly", catalog.findLibrary("junit-launcher").orElseThrow().get())
    tasks.withType<Test>().configureEach { useJUnitPlatform() }

    // 5b. shared/ code is compiled for 21 but runs on every line's JDK: test it on each one.
    if (line == JvmLine.SHARED) {
        val sourceSets = extensions.getByType<SourceSetContainer>()
        val toolchains = extensions.getByType<JavaToolchainService>()
        JvmLine.entries.filter { it != JvmLine.SHARED }
            .map { extensions.getByType<VersionCatalogsExtension>().named(it.catalog).findVersion("jdk").orElseThrow().requiredVersion.toInt() }
            .filter { it != jdk }.distinct()
            .forEach { consumerJdk ->
                val testOnJdk = tasks.register("testOnJdk$consumerJdk", Test::class.java) {
                    description = "Runs shared tests on JDK $consumerJdk, the runtime of a consuming JVM line."
                    group = "verification"
                    testClassesDirs = sourceSets.getByName("test").output.classesDirs
                    classpath = sourceSets.getByName("test").runtimeClasspath
                    javaLauncher.set(toolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(consumerJdk)) })
                }
                tasks.named("check") { dependsOn(testOnJdk) }
            }
    }

    // 6. Dependency fence: modules are independent. A function never depends on another project of
    //    this build; shared code comes from the shared/ included build by coordinates.
    //    (The org.gradle.jvm.version attribute separately blocks 25-bytecode on a 21 classpath.)
    if (line != JvmLine.SHARED) {
        configurations.configureEach {
            dependencies.withType(ProjectDependency::class.java).configureEach {
                throw GradleException("${project.path} may not depend on project '$path'. Modules are independent; " +
                    "put shared code in shared/<lib> and depend on \"$SHARED_GROUP:<lib>\".")
            }
        }
    }

    // 7. Release fingerprint of the shipped bytes (functions only), see ReleaseFingerprint.
    //    The runtime classpath includes the shared/ jars, so a shared change moves every consumer's fingerprint.
    if (line != JvmLine.SHARED) {
        tasks.register<ReleaseFingerprint>("releaseFingerprint") {
            artifact.set(tasks.named<Jar>("jar").flatMap { it.archiveFile })
            runtimeClasspath.from(configurations.named("runtimeClasspath"))
            output.set(layout.buildDirectory.file("release/fingerprint.txt"))
        }
    }

    // Shared libraries stop here: no coordinates beyond the substitution key, no version, no release.
    if (line == JvmLine.SHARED) {
        group = SHARED_GROUP
        return
    }

    // 8. Coordinates: group from the repo-level company.group property (never derived from the
    //    project path, so moving a module from jvm-v1 to jvm-v2 keeps groupId:artifactId).
    group = providers.gradleProperty("company.group").orNull
        ?: throw GradleException("Set company.group=<groupId> in the root gradle.properties")

    // 9. Version: the module's own gradle.properties `version=` is the single source of truth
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
