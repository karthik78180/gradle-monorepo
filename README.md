# Domain monorepo: reference skeleton

This repository is the reference implementation of [ADR-0001](docs/adr/ADR-0001-gradle-monorepo-standard.md), the company standard for Gradle monorepos. One monorepo holds one business domain: its function modules and its shared libraries.

## Layout

```text
functions/
  jvm-v1/<module>/     platform version jvm-v1: builds and runs on JDK 21
  jvm-v2/<module>/     platform version jvm-v2: builds and runs on JDK 25
shared/<lib>/          the domain's shared libraries (an included build, never published)
build-logic/           convention plugins, one per platform version
gradle/*.versions.toml version catalogs: jvm-v1, jvm-v2 and shared
platform-plugins-stub/ SKELETON ONLY: stand-ins for the existing platform plugins
```

- The `jvm-v1` and `jvm-v2` folders only identify a module's platform version. The folder decides which platform plugin and JDK the module gets.
- A module is one deployable and can hold any number of functions. Modules never depend on each other; code they share goes into `shared/`.
- The existing platform plugins handle compilation settings, static analysis and publishing. This repository only applies the right one to each module and adds the monorepo rules.

## Prerequisites

- JDK 21 and JDK 25 installed. Gradle finds them through `JAVA_HOME`, SDKMAN!, IntelliJ or the OS, or through the `JDK21_HOME` and `JDK25_HOME` environment variables. Gradle never downloads JDKs (`auto-download=false`).
- Nothing else: the Gradle wrapper (9.9.4) is committed, and the Gradle daemon runs on JDK 21 (`gradle/gradle-daemon-jvm.properties`).

## Build

| Goal | Command |
|---|---|
| Build and test everything, including `shared/` | `./gradlew build` |
| One module | `./gradlew :functions:jvm-v1:module-a:build` |
| Every jvm-v1 module | `./gradlew -p functions/jvm-v1 build` |
| All shared libraries | `./gradlew :shared:checkAll` |
| One shared library | `./gradlew :shared:common-lib:check` |
| Release fingerprints | `./gradlew releaseFingerprint` (writes `build/release/fingerprint.txt` per module) |
| Catalog lint | `./scripts/catalog-lint.sh` |

- Do not run `./gradlew :functions:jvm-v1:build`: that folder has no `build` task, and Gradle silently runs `buildEnvironment` instead. Use `-p functions/jvm-v1 build`.
- Shared libraries are tested on JDK 21 and again on JDK 25 (`testOnJdk25`), because jvm-v2 functions run them on 25.
- Configuration cache, build cache and parallel execution are on by default (`gradle.properties`). A CI build also uses the remote cache when `GRADLE_REMOTE_CACHE_URL` is set. It writes to it only when `GRADLE_CACHE_PUSH=true`.

## Add a module

1. Create `functions/jvm-v1/<name>/` (or `jvm-v2`). The name must be unique across both folders.
2. Add `build.gradle.kts`:

   ```kotlin
   plugins { id("company.function.jvm-v1") }

   dependencies {
       implementation(platform(jvmV1Libs.vertx.bom))
       implementation(jvmV1Libs.vertx.core)
       implementation("monorepo.shared:common-lib")   // a library from shared/
   }
   ```

3. Add `gradle.properties` with `version=0.1.0`. It is the version of the module's last release.

You don't need to edit `settings.gradle.kts`: it discovers module folders. The build fails if a module:

- applies no plugin, or the wrong platform version's plugin;
- depends on another module;
- uses a library built for a newer JDK than its own.

## Add a shared library

1. Create `shared/<lib>/build.gradle.kts` with `plugins { id("company.shared-library") }`. Don't give it a version.
2. Declare its dependencies from `sharedLibs`. Keep them few, and never repeat a library that a jvm-v1 or jvm-v2 catalog already declares.
3. Functions depend on it as `implementation("monorepo.shared:<lib>")`. Gradle builds it from source.

## Change a version

All versions live in `gradle/`; modules never write them.

| What | Where |
|---|---|
| A library for jvm-v1 or jvm-v2 modules | `gradle/jvm-v1.versions.toml` or `gradle/jvm-v2.versions.toml` |
| A library used by `shared/` | `gradle/shared.versions.toml` |
| A platform plugin | `company-platform-plugin` in the jvm-v1 or jvm-v2 catalog |
| Gradle | `./gradlew wrapper --gradle-version <v> --gradle-distribution-sha256-sum <sha>` |

## Release

Each module has its own semantic version. Releases are made by the release orchestrator in CI (ADR §10.4), not by hand; this skeleton does not contain the orchestrator. The rules:

- **Source of truth:** `version=` in the module's `gradle.properties`. Only the release bot changes it, through a release PR.
- **Tag:** an annotated tag `<module>@<semver>`, for example `module-a@1.5.0`. Only the release bot creates tags. The annotation records the platform version, the JDK, the artifact and the release fingerprint.
- **Branches:**
  - `main` releases MAJOR and MINOR versions only.
  - `maintenance/<module>/<MAJOR>.<MINOR>.x` releases PATCH versions of that module only. The release bot cuts the branch from a release tag.
- **What gets released:** a module is released when its folder changed, or when its release fingerprint changed. A catalog bump or a `shared/` change therefore releases exactly the modules whose shipped bytes changed.
- **Shared libraries** are never released or tagged; they ship inside the functions that use them.

### How a release runs

1. A change merges to `main`, for example `feat(module-a): add bulk endpoint`.
2. The orchestrator opens a release PR. It bumps `functions/jvm-v1/module-a/gradle.properties` from `1.4.2` to `1.5.0` and updates the changelog.
3. A code owner approves the release PR and merges it. The bot then tags the merge commit `module-a@1.5.0`.
4. The tag build checks that the tag matches `gradle.properties`, then publishes with the platform plugin:

   ```bash
   ./gradlew :functions:jvm-v1:module-a:publish -Pcompany.release=true
   ```

Without `-Pcompany.release=true` the build is a snapshot of the next version (`1.5.0-SNAPSHOT` on `main`; `1.4.3-SNAPSHOT` with `-Pcompany.snapshotBump=patch` on a maintenance branch). Snapshots are never published to the release repository.

### Patch an older version

1. Fix the bug on `main` first.
2. Ask the release bot to cut `maintenance/module-a/1.4.x` from the tag `module-a@1.4.2`.
3. Cherry-pick the fix with `git cherry-pick -x <sha>` in a PR to that branch.
4. The bot releases `module-a@1.4.3`. A MINOR or MAJOR bump on a maintenance branch fails CI.

### Move a module from jvm-v1 to jvm-v2

1. `git mv functions/jvm-v1/<module> functions/jvm-v2/<module>`.
2. Change the plugin to `company.function.jvm-v2` and the catalog to `jvmV2Libs`, then fix the code for the new libraries.
3. The next release is a new MAJOR version.

The tag name doesn't change. The last jvm-v1 version can still be patched from its maintenance branch.

## Skeleton only

`platform-plugins-stub/` stands in for the existing jvm-v1 and jvm-v2 platform plugins, so this skeleton builds without Artifactory. In a real monorepo:

- delete that folder;
- delete the `includeBuild("../platform-plugins-stub")` line in `build-logic/settings.gradle.kts`;
- point the repositories in the settings files at Artifactory.

The stand-ins publish to `build/fake-artifactory` unless `-Pcompany.artifactory.url=<url>` is set.

## More

- [ADR-0001](docs/adr/ADR-0001-gradle-monorepo-standard.md) covers the decision, alternatives, caching, CI, security and migration.
- Appendix B of the ADR lists every verification run against this skeleton.
