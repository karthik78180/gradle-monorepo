# Domain monorepo: reference skeleton

This repository is the reference implementation of [ADR-0001](docs/adr/ADR-0001-gradle-monorepo-standard.md), the company standard for Gradle monorepos. One monorepo holds one business domain: its function modules and its shared libraries.

> **Note:** this skeleton implements ADR-0001 revision 1. Revision 2 changes four points that are not yet reflected here: shared libraries become subprojects instead of an included build, a module's version comes from its release tag instead of `gradle.properties`, the JDK and platform-plugin versions move from the catalogs into the convention plugins, and `gradle/shared.versions.toml` is removed. See ADR-0001 section 9 and the [implementation guide](docs/architecture/gradle-monorepo-implementation-guide.md), section 10.

## Layout

```text
functions/
  jvm-v1/<module>/     platform version jvm-v1: builds and runs on JDK 21
  jvm-v2/<module>/     platform version jvm-v2: builds and runs on JDK 25
shared/                the domain's shared libraries (an included build, never published)
  common/<lib>/        JDK-only code that both platform versions use
  jvm-v1/<lib>/        code tied to jvm-v1 libraries (for example Vert.x 3); jvm-v1 functions only
  jvm-v2/<lib>/        code tied to jvm-v2 libraries (for example Vert.x 5); jvm-v2 functions only
build-logic/           convention plugins, one per platform version
gradle/*.versions.toml version catalogs: jvm-v1, jvm-v2 and shared
platform-plugins-stub/ SKELETON ONLY: stand-ins for the existing platform plugins
```

- The `jvm-v1` and `jvm-v2` folders only identify a module's platform version. The folder decides which platform plugin and JDK the module gets.
- A module is one deployable and can hold any number of functions. Modules never depend on each other; code they share goes into `shared/`.
- The existing platform plugins handle compilation settings, static analysis and publishing. This repository only applies the right one to each module and adds the monorepo rules.

## Prerequisites

- **JDK 21 and JDK 25, both installed (required).** Every build compiles and tests jvm-v1 modules on 21 and jvm-v2 modules on 25, so a full build needs both. Gradle never downloads JDKs (`auto-download=false`); it finds installed ones through SDKMAN!, `JAVA_HOME`, IntelliJ, the OS, or the `JDK21_HOME` and `JDK25_HOME` environment variables. Check what it found with `./gradlew javaToolchains`. For example, with SDKMAN!, list the available builds, then install one 21 and one 25 identifier from the list (use the vendor your CI images use):

  ```bash
  sdk list java
  ```

  With only one JDK, the build fails with "No matching toolchains found" on the first module of the other platform version. You can still build one platform version on its own, for example `./gradlew -p functions/jvm-v1 build`.
- Nothing else: the Gradle wrapper (9.9.4) is committed, and the Gradle daemon runs on JDK 21 (`gradle/gradle-daemon-jvm.properties`).

## Build

| Goal | Command |
|---|---|
| Build and test everything, including `shared/` | `./gradlew build` |
| One module | `./gradlew :functions:jvm-v1:module-a:build` |
| Every jvm-v1 module | `./gradlew -p functions/jvm-v1 build` |
| All shared libraries | `./gradlew :shared:checkAll` |
| One shared library | `./gradlew :shared:common:common-lib:check` |
| Catalog lint | `./scripts/catalog-lint.sh` |

- Do not run `./gradlew :functions:jvm-v1:build`: that folder has no `build` task, and Gradle silently runs `buildEnvironment` instead. Use `-p functions/jvm-v1 build`.
- Libraries in `shared/common` are tested on JDK 21 and again on JDK 25 (`testOnJdk25`), because jvm-v2 functions run them on 25. Libraries in `shared/jvm-v1` and `shared/jvm-v2` are tested on their platform version's JDK.
- Configuration cache, build cache and parallel execution are on by default (`gradle.properties`). A CI build also uses the remote cache when `GRADLE_REMOTE_CACHE_URL` is set. It writes to it only when `GRADLE_CACHE_PUSH=true`.

## Add a module

1. Create `functions/jvm-v1/<name>/` (or `jvm-v2`). The name must be unique across both folders.
2. Add `build.gradle.kts`:

   ```kotlin
   plugins { id("company.function.jvm-v1") }

   dependencies {
       implementation(platform(jvmV1Libs.vertx.bom))
       implementation(jvmV1Libs.vertx.core)
       implementation("monorepo.shared.common:common-lib")   // a library from shared/common
       implementation("monorepo.shared.jvm-v1:vertx-json")   // a library from shared/jvm-v1
   }
   ```

   A module may add any other plugin it needs. Declare the plugin in its platform version's catalog under `[plugins]` and apply it with `alias(jvmV1Libs.plugins.<name>)`. Writing a version inline (`id("x") version "1.0"`) fails the catalog lint.

3. Add `gradle.properties` with `version=0.1.0`. It is the version of the module's last release.

You don't need to edit `settings.gradle.kts`: it discovers module folders. The build fails if a module:

- applies no plugin, or the wrong platform version's plugin;
- depends on another module;
- uses a shared library of the other platform version (`shared/jvm-v2` from a jvm-v1 module, or the reverse);
- uses a library built for a newer JDK than its own.

## Add a shared library

Pick the area first:

| Area | Use when | Plugin | Catalog | Used by |
|---|---|---|---|---|
| `shared/common/<lib>` | The code needs only the JDK | `company.shared.common` | `sharedLibs` | Every function and every shared library |
| `shared/jvm-v1/<lib>` | The code needs a jvm-v1 library, such as Vert.x 3 | `company.shared.jvm-v1` | `jvmV1Libs` | jvm-v1 functions and `shared/jvm-v1` libraries |
| `shared/jvm-v2/<lib>` | The code needs a jvm-v2 library, such as Vert.x 5 | `company.shared.jvm-v2` | `jvmV2Libs` | jvm-v2 functions and `shared/jvm-v2` libraries |

1. Create `shared/<area>/<lib>/build.gradle.kts` with the area's plugin, for example `plugins { id("company.shared.jvm-v1") }`. Don't give it a version.
2. Declare its dependencies from the area's catalog. A library may also use `shared/common` libraries, for example `implementation(project(":common:common-lib"))`.
3. Functions depend on it as `implementation("monorepo.shared.<area>:<lib>")`. Gradle builds it from source, and the real platform plugins' fat jar bundles it into the function's deployable. (The stand-in plugins in this skeleton build a plain jar.)

The same library name may exist in both `shared/jvm-v1` and `shared/jvm-v2`, as `vertx-json` does here.

## Change a version

All versions live in `gradle/`; modules never write them.

| What | Where |
|---|---|
| A library for jvm-v1 or jvm-v2 modules | `gradle/jvm-v1.versions.toml` or `gradle/jvm-v2.versions.toml` |
| A library used by `shared/common` | `gradle/shared.versions.toml` (JDK-only by rule) |
| A library used by `shared/jvm-v1` or `shared/jvm-v2` | The jvm-v1 or jvm-v2 catalog |
| An extra plugin for a module | `[plugins]` in the jvm-v1 or jvm-v2 catalog |
| A platform plugin | `company-platform-plugin` in the jvm-v1 or jvm-v2 catalog |
| Gradle | `./gradlew wrapper --gradle-version <v> --gradle-distribution-sha256-sum <sha>` |

## Release

Each module has its own semantic version. A team releases a module when it chooses to, by running the release workflow in CI ([implementation guide](docs/architecture/gradle-monorepo-implementation-guide.md) §5); this skeleton does not contain that workflow. The rules:

- **Source of truth:** `version=` in the module's `gradle.properties`, the version of the module's last release on that branch. Only the release bot changes it. Every local, PR and branch build uses this version as is; only a release-tag build publishes.
- **Tag:** an annotated tag `<module>@<semver>`, for example `module-a@1.5.0`. Only the release bot creates tags. The annotation records the platform version, the JDK and the artifact.
- **Branches:**
  - `main` releases MAJOR and MINOR versions only.
  - `maintenance/<module>/<MAJOR>.<MINOR>.x` releases PATCH versions of that module only. The release bot cuts the branch from a release tag.
- **What gets released:** only what the team asks for. Changes that are not released wait until the team releases the module.
- **Shared libraries** are never released or tagged; they ship inside the functions that use them.

### How a release runs

1. The team runs the release workflow on `main` with two inputs: the module (`module-a`) and the release type (`minor` or `major`).
2. The workflow checks the branch policy: `patch` is rejected on `main`, and `minor` or `major` on a maintenance branch.
3. It computes the next version from the module's last tag on that branch (`module-a@1.4.2` → `1.5.0`).
4. The release bot commits `version=1.5.0` to `functions/jvm-v1/module-a/gradle.properties` and tags that commit `module-a@1.5.0`.
5. The tag build checks that the tag matches `gradle.properties`, then publishes with the platform plugin:

   ```bash
   ./gradlew :functions:jvm-v1:module-a:publish
   ```

To release several modules, run the workflow once per module.

### Patch an older version

1. Fix the bug on `main` first.
2. Ask the release bot to cut `maintenance/module-a/1.4.x` from the tag `module-a@1.4.2`.
3. Cherry-pick the fix with `git cherry-pick -x <sha>` in a PR to that branch.
4. Run the release workflow on that branch with release type `patch`. It releases `module-a@1.4.3`.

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

- [ADR-0001](docs/adr/ADR-0001-gradle-monorepo-standard.md) records the decisions, alternatives, consequences, risks and adoption plan.
- The [implementation guide](docs/architecture/gradle-monorepo-implementation-guide.md) covers layout, the platform plugin contract, the release workflow, CI, migration, and the verification log of every check run against this skeleton.
