import java.security.MessageDigest
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * SHA-256 over the bytes that would ship: the module jar plus its runtime classpath, in order.
 * File names (and therefore the version string) are excluded, so the fingerprint changes only
 * when shipped content changes — source, shared/ code, a dependency version, or build logic
 * that alters bytecode. Recorded in the release tag annotation; CI compares it to decide
 * which modules a shared-logic or catalog change actually needs to release (section 10.7).
 * Requires reproducible archives (the Gradle 9 default; verified for this skeleton).
 */
@CacheableTask
abstract class ReleaseFingerprint : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val artifact: RegularFileProperty

    @get:Classpath
    abstract val runtimeClasspath: ConfigurableFileCollection

    @get:OutputFile
    abstract val output: RegularFileProperty

    @TaskAction
    fun fingerprint() {
        val digest = MessageDigest.getInstance("SHA-256")
        (listOf(artifact.get().asFile) + runtimeClasspath.files).forEach {
            check(it.isFile) { "Fingerprint inputs must be archives, found directory or missing file: $it" }
            digest.update(MessageDigest.getInstance("SHA-256").digest(it.readBytes()))
        }
        output.get().asFile.writeText("sha256:" + digest.digest().joinToString("") { "%02x".format(it) } + "\n")
    }
}
