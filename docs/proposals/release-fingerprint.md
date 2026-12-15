# Proposal: release fingerprint (parked)

| | |
|---|---|
| **Status** | Parked: removed from ADR-0001 and from the skeleton code, pending review |
| **Date** | 2026-12-14 |
| **Related** | [ADR-0001](../adr/ADR-0001-gradle-monorepo-standard.md), decisions D9–D11 (versioning and release) |

This document keeps the release fingerprint idea, and the exact code that implemented it, so it can be reviewed and restored later. Nothing here is part of the current standard.

## 1. The problem it solves

In a monorepo, one commit can change what many modules ship without touching their folders:

- a library bump in `gradle/jvm-v1.versions.toml`;
- a change in a `shared/` library that several functions bundle;
- a change in `build-logic/` that alters the produced bytecode.

Looking only at "which folders changed" misses these. Releasing every module on any shared change creates releases whose bytes are identical to the previous one. The fingerprint answers one question precisely: **would this module ship different bytes than its last release?**

## 2. What the fingerprint is

A SHA-256 over the bytes that would ship:

1. the module's jar, then
2. every file on its `runtimeClasspath`, in classpath order (this includes the jars of `shared/` libraries, substituted from the included build).

Each file is hashed on its own, and the per-file hashes are fed into one outer SHA-256. **File names are not hashed**, so the version string in the jar name never affects the result. The output is a single line, for example `sha256:95cbae300e926d9d…`, written to `build/release/fingerprint.txt` in each function module.

It changes when, and only when, the shipped content changes: module source, a `shared/` library, a dependency version, or build logic that alters bytecode.

## 3. Implementation

### 3.1 The task: `build-logic/conventions-base/src/main/kotlin/ReleaseFingerprint.kt`

```kotlin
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
 * that alters bytecode. Recorded in the release tag annotation; CI can compare it to tell
 * which modules a shared-logic or catalog change actually affects.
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
```

Design notes:

- `@CacheableTask` with `@PathSensitive(NONE)` on the jar and `@Classpath` on the runtime classpath, so the task itself is relocatable and comes from the build cache when nothing changed.
- `check(it.isFile)` fails loudly on directory inputs, which would otherwise be silently skipped.

### 3.2 Registration: a new last step of `configureFunction()` in `PlatformVersion.kt`

`configureFunction()` runs for function modules only, which is right: shared libraries have no release of their own. Add this after step 7 (version).

```kotlin
// imports added to PlatformVersion.kt
import org.gradle.jvm.tasks.Jar
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register

    // 8. Release fingerprint of the shipped bytes, see ReleaseFingerprint.
    //    The runtime classpath includes the shared/ jars, so a shared change moves every consumer's fingerprint.
    tasks.register<ReleaseFingerprint>("releaseFingerprint") {
        artifact.set(tasks.named<Jar>("jar").flatMap { it.archiveFile })
        runtimeClasspath.from(configurations.named("runtimeClasspath"))
        output.set(layout.buildDirectory.file("release/fingerprint.txt"))
    }
```

Run it with `./gradlew releaseFingerprint`. Every function module then has `build/release/fingerprint.txt`.

### 3.3 Where the value is recorded

The release bot writes it into the annotation of each release tag:

```text
module=orders-api
platform=jvm-v1
jdk=21
version=1.5.0
artifact=com.company.orders:orders-api:1.5.0
source-branch=main
release-type=minor
requested-by=<user who ran the release workflow>
fingerprint=sha256:95cbae300e926d9d…
```

The migration bot also records it in `migration/<module>/baseline` right after a repository is imported, so the first comparison after import is against the converted build, not the old one.

### 3.4 How CI would use it

Two possible uses, either or both:

1. **Empty-release guard.** The release workflow builds the module, runs `releaseFingerprint`, reads `fingerprint=` from the annotation of the module's last tag reachable from `HEAD` (`git tag --merged HEAD -l '<module>@*'`, highest SemVer), and refuses the release if the two values are equal: nothing would ship.
2. **Pending-release report.** After every merge to `main`, CI runs `./gradlew releaseFingerprint` for all modules, compares each with its last tag's `fingerprint=`, and lists the modules that differ in the job summary ("orders-api: unreleased changes"). This tells a team that, for example, a security bump in the catalog affects their module. It releases nothing by itself.

The earlier draft of ADR-0001 went further and released fingerprint-changed modules automatically. That was dropped when releases became manual (the team chooses the module and the bump type).

## 4. Evidence (verified on Gradle 9.9.4, 2026-12-14)

| Scenario | Result |
|---|---|
| Same commit built as a non-release and as a release (different version strings) | Identical fingerprints |
| Same commit built in a copy of the repo at another path | Identical fingerprints |
| jvm-v1 catalog bump (Vert.x 3.9.16 → 3.9.15) | Fingerprints changed for both jvm-v1 modules, not for the jvm-v2 modules |
| Change in `shared/common/common-lib` (tested before the shared/ split into areas) | All four function fingerprints changed |
| `build-logic` refactor that does not change bytecode (renaming a function) | No fingerprint changed |

## 5. Known limits

- It covers the jar and the runtime classpath only. It does **not** cover the POM or Gradle Module Metadata (scopes, exclusions), nor extra archives such as a distribution zip. Fix: hash the published files (jar, POM, module file) with the version normalised.
- It depends on reproducible archives. A platform plugin that writes a timestamp, build number or version into the jar (for example `Implementation-Version`) changes the fingerprint on every build. The platform plugin contract (implementation guide §3.3, item 5) already forbids volatile archive content for build-cache reasons.
- It fails on directory inputs on the runtime classpath, by design.
- With the platform plugin's fat jar, hashing the fat jar alone would be enough, because it already contains the runtime classpath.

## 6. To restore it

1. Add `ReleaseFingerprint.kt` (3.1) and step 8 of `configureFunction()` (3.2) back to `build-logic/conventions-base`.
2. Add `fingerprint=` to the release bot's tag annotation (3.3) and to the migration baseline tag.
3. Choose the CI use (3.4): the guard, the report, or both.
4. Re-add the evidence rows (section 4) to the verification log in the implementation guide (§11) after re-running them.

## 7. Questions for the review

1. Is an empty-release guard wanted, given that the team chooses every release?
2. Is a pending-release report wanted, for example so Security can see which modules have not shipped a CVE floor bump?
3. Should it hash the fat jar only (simpler), or the full published file set?
