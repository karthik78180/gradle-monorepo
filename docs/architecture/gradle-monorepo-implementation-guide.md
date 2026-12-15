# Gradle monorepo implementation guide

| | |
|---|---|
| **Implements** | [ADR-0001: Gradle monorepo standard](../adr/ADR-0001-gradle-monorepo-standard.md), revision 2 |
| **Owner** | Platform Build |
| **Status** | Living document. If this guide and the ADR disagree, the ADR wins; fix this guide. |

This guide holds the implementation detail that the ADR leaves out: layout, configuration baselines, the plugin contract, the release workflow, CI, rulesets, the migration procedure and the verification evidence. Decision IDs (D1–D14), risks (R*) and questions (Q*) refer to the ADR.

**Target state and the skeleton today.** This repository's skeleton was verified against ADR revision 1. Where revision 2 changed a decision, this guide describes the **target state** and marks the difference with **Skeleton today**. Section 10 lists the changes the skeleton still needs.

---

## 1. Repository layout (target state)

```text
<domain-monorepo>/
├── settings.gradle.kts          # applies the company settings plugin; rootProject.name
├── build.gradle.kts             # empty or absent: no shared logic
├── gradle.properties            # build-environment baseline (section 2) and company.group
├── gradlew, gradlew.bat
├── gradle/
│   ├── wrapper/gradle-wrapper.properties   # pinned version, distributionSha256Sum, Artifactory URL
│   ├── gradle-daemon-jvm.properties        # toolchainVersion = lowest active platform JDK
│   ├── jvm-v1.versions.toml                # catalog jvmV1Libs: jvm-v1 libraries and extra plugins
│   └── jvm-v2.versions.toml                # catalog jvmV2Libs: jvm-v2 libraries and extra plugins
├── functions/
│   ├── jvm-v1/<module>/   build.gradle.kts, src/        # one deployable, one or more functions
│   └── jvm-v2/<module>/   build.gradle.kts, src/
├── shared/                                  # subprojects of the same build; never published
│   ├── common/<lib>/      build.gradle.kts, src/        # JDK-only
│   ├── jvm-v1/<lib>/      ...
│   └── jvm-v2/<lib>/      ...
├── build-logic/                             # PILOT ONLY: in-repo copy of the convention plugins
└── .github/CODEOWNERS                       # CI workflows come from the reusable company template
```

A module's whole build file:

```kotlin
// functions/jvm-v1/orders-api/build.gradle.kts
plugins { id("company.function.jvm-v1") }

dependencies {
    implementation(platform(jvmV1Libs.vertx.bom))
    implementation(jvmV1Libs.vertx.core)
    implementation(project(":shared:common:common-lib"))
    implementation(project(":shared:jvm-v1:vertx-json"))
}
```

**Skeleton today:**

- `shared/` is an included build. Functions depend on `"monorepo.shared.<area>:<lib>"` coordinates, which Gradle substitutes.
- Each module has a `gradle.properties` with `version=`.
- A third catalog, `gradle/shared.versions.toml`, exists.
- `build-logic/` is in-repo and includes `platform-plugins-stub/`, which stands in for the real platform plugins.

### Naming rules

- Module and library folder names match `[a-z0-9-]+`.
- Module names are unique across all platform folders, because the name is the artifactId, the tag stem and the maintenance-branch component.
- Every folder directly under a module root or a shared area must contain `build.gradle.kts`. Otherwise the build fails, so a half-migrated Groovy module is not silently skipped (B17).
- Coordinates: the `groupId` is `company.group` from the root `gradle.properties`, and the `artifactId` is the module folder name. They never derive from the path, so a platform move keeps the coordinates (B15).

## 2. Build configuration baselines

### 2.1 Settings plugin responsibilities

The company settings plugin (in the skeleton, `settings.gradle.kts` itself) is the only place that decides:

| Concern | Rule |
|---|---|
| Repositories | `pluginManagement` and `dependencyResolutionManagement` point to Artifactory only, with `RepositoriesMode.FAIL_ON_PROJECT_REPOS`. Internal groups use `exclusiveContent`; `includeGroup` alone is not exclusive. |
| Catalogs | `jvmV1Libs` and `jvmV2Libs` from `gradle/*.versions.toml` |
| Project discovery | Folders under `functions/<platform>/` and `shared/<area>/`; fail on a folder without `build.gradle.kts`; fail on a duplicate module name |
| Guard | Every project under `functions/<platform>/` applies `company.function.<platform>`, and every project under `shared/<area>/` applies `company.shared.<area>` (`gradle.lifecycle.afterProject`, B4, B19) |
| Remote build cache | Configured only when CI provides `GRADLE_REMOTE_CACHE_URL`. Push only when `GRADLE_CACHE_PUSH` equals exactly `true`; an empty variable still counts as present (B18). |

Gotcha (B4): Gradle isolates (serialises) `gradle.lifecycle` actions. An action that captures a value defined at the top level of the settings script fails with "cannot serialize Gradle script object references". Declare the data inside the action.

### 2.2 Root `gradle.properties`

```properties
org.gradle.caching=true
org.gradle.configuration-cache=true
org.gradle.parallel=true
org.gradle.jvmargs=-Xmx3g -XX:+UseParallelGC -Dfile.encoding=UTF-8
org.gradle.java.installations.auto-download=false
org.gradle.java.installations.fromEnv=JDK21_HOME,JDK25_HOME
company.group=com.company.<domain>
```

- Do not set `org.gradle.configureondemand`: it is incubating, and the configuration cache supersedes it.
- Use `-D`, not `-P`, for toolchain properties on the command line (`-P` is deprecated since Gradle 9.1).

### 2.3 Daemon JVM

`gradle/gradle-daemon-jvm.properties` contains `toolchainVersion=21`. `./gradlew updateDaemonJvm` fails with "No toolchain download repositories configured" until the internal toolchain resolver exists, so the file is written by hand until then (B2).

## 3. Convention plugins

### 3.1 What each plugin does

| Plugin | Applies and configures |
|---|---|
| `company.function.jvm-vN` | The jvm-vN platform plugin, at the version pinned by this convention plugin release; toolchain and `options.release` = the platform JDK; test stack (JUnit platform); the jvm-vN security-floor BOM via `platform()`; group and version (section 5.4); guards 1–4 |
| `company.shared.common` | Toolchain and release = lowest active platform JDK; an extra `testOnJdkNN` task for every other active platform JDK, wired into `check` (B16); guard 5 |
| `company.shared.jvm-vN` | Toolchain and release = jvm-vN JDK; the jvm-vN floor BOM; guard 5 |
| Settings plugin | Section 2.1 |

**Skeleton today:** the JDK is read from `jdk = "21"` / `"25"` in each catalog, and the platform plugin version comes from the catalog entry `company-platform-plugin`. In the target state both are constants of the convention plugin release (ADR D4).

The plugins share code through a `conventions-base` project that has **no third-party plugin dependencies**, so it never couples the two platform plugins' dependency trees.

### 3.2 Guards

| # | Violation | Mechanism | Evidence (skeleton) |
|---|---|---|---|
| 1 | A module applies another platform version's plugin | The convention plugin checks that the project path is under `:functions:<platform>:` | B5 |
| 2 | A module applies no convention plugin | Settings `afterProject` guard | B4 |
| 3 | A function depends on another function, or on a shared area other than `common` and its own platform | Project-dependency allowlist in the convention plugin: `:shared:common:*` and `:shared:<platform>:*` only | B7, B23 (revision 1 used a group-name fence; re-verify) |
| 4 | JDK 25 bytecode on a JDK 21 classpath | Gradle's `org.gradle.jvm.version` attribute; `disableAutoTargetJvm()` forbidden by code review | B8 |
| 5 | A shared library depends outside its allowed areas (`common`: only `common`; `jvm-vN`: itself and `common`) | Project-dependency allowlist in the shared convention plugins | B23 |
| 6 | Source uses language features or JDK APIs newer than the platform JDK | `options.release` | B6, B21 |

Artifacts published without Gradle Module Metadata carry no JVM attribute. For those, guard 6 and tests on the platform JDK are the safety net.

### 3.3 Platform plugin contract (ADR D6)

| # | Requirement | Why |
|---|---|---|
| 1 | Bytecode level ≤ the daemon JVM (21) | The plugins run inside the daemon. |
| 2 | Configuration-cache compatible | The configuration cache is required. |
| 3 | Do not set `java.toolchain` or `options.release`, or set them to the same value | The convention plugin owns them and sets them last. |
| 4 | No `allprojects` / `subprojects` | Isolated Projects compatibility; no cross-project configuration |
| 5 | No volatile content in archives (timestamps, build numbers, `Implementation-Version`) | Reproducibility and build-cache hits. The version belongs in publication metadata only. |
| 6 | Publish Gradle Module Metadata (the `maven-publish` default) | Guard 4 then also protects consumers of published artifacts. |
| 7 | Build the fat jar from the runtime classpath | Bundles the shared libraries. Pilot check: each fat jar contains its shared classes. Nice-to-have: keep shared-library project dependencies out of the published POM and module metadata (B15 shows them with the stand-in plugin). |
| 8 | Take `group` and `version` from the project | The convention plugin sets them (section 5.4). |
| 9 | Build services registered by the plugin or its dependencies use names unique per platform version | Both platform plugins load in one build on separate classloaders. A service registered twice under one name, from different classes, collides. |

### 3.4 Classpath isolation rule

Never apply a platform plugin, or anything that depends on one, to the root project or to the intermediate projects `:functions`, `:functions:jvm-v1` and so on. Their classloader would become a parent of both platform versions. Isolation was shown empirically: B3 loads Gson 2.11.0 for jvm-v1 modules and 2.13.1 for jvm-v2 modules in one build. B3 is part of the Gradle-upgrade gate.

## 4. Versions

### 4.1 Where every version lives (target state)

| Version | Lives in | Changed by |
|---|---|---|
| Gradle | `gradle/wrapper/gradle-wrapper.properties` (with SHA-256) | Platform-driven Renovate waves |
| Daemon JVM | `gradle/gradle-daemon-jvm.properties` | Platform |
| JDK per platform version | Convention plugin release | Platform |
| Platform plugin | Convention plugin release (its dependency) | Platform plugin owners, through Platform |
| Convention plugins | Settings `plugins {}` block (one version for the set) | Renovate |
| Libraries and extra plugins | `gradle/jvm-vN.versions.toml`; modules never write versions | Developers and Renovate; reviewed by CODEOWNERS |
| Security floors | Floor BOM per platform version, applied by the convention plugin | Security and Platform |
| Module version | Release tag `<module>@<semver>` | Release workflow only |

### 4.2 Catalog rules

- Use the `Libs` suffix for catalog names (`jvmV1Libs`), as Gradle advises, to avoid clashes with extensions.
- The `plugins {}` block of a precompiled script plugin cannot use catalog accessors. Convention code reads catalogs through `VersionCatalogsExtension`.
- An extra plugin in a module is declared under `[plugins]` in its platform catalog and applied with `alias(...)`. An inline `id("…") version "…"` fails the lint (B24).
- Lint (`scripts/catalog-lint.sh`, run in CI):
  - `functions/jvm-v1/**` and `shared/jvm-v1/**` must not reference `jvmV2Libs`, and the reverse.
  - `shared/common/**` must reference no catalog.
  - No inline plugin versions.
- A library on both platform versions is declared in both catalogs. Renovate groups both updates into one PR when one fix applies to both.
- Where a function must hold a version below what a transitive dependency requests, declare it with `strictly`. Use `enforcedPlatform()` nowhere in function modules.

## 5. Release workflow

### 5.1 Inputs and policy

The owning team (or, under the D11 escalation, Security or Platform) runs the company release workflow with **module `m`** and **release type `t`** on the branch to release from:

- on `main`: `t` ∈ {`major`, `minor`};
- on `maintenance/<m'>/X.Y.x`: `t` = `patch` and `m` = `m'`.

Any other combination fails.

### 5.2 Algorithm

```text
1. last = highest SemVer among `git tag --merged HEAD -l '<m>@*'`.
   On maintenance/<m>/X.Y.x, restrict to <m>@X.Y.*.
   Only tags reachable from HEAD count, so <m>@2.0.0 on main is never the base for a 1.9.x patch.
   Imported tags and migration/<m>/baseline count (section 8). No tag at all: last = 0.0.0.
2. next = bump(last, t).
3. Build and test the module at HEAD: ./gradlew :functions:<platform>:<m>:build
4. Create the signed annotated tag <m>@<next> at HEAD (annotation in 5.3) and push it.
   No commit is made to the branch.
5. The tag push starts the publish job:
     - verify that the tag was created by the release identity;
     - platform = the module's folder at the tagged commit;
     - ./gradlew :functions:<platform>:<m>:publish -Pcompany.release.version=<next>
   Re-runnable: the Artifactory release repository refuses redeploys, so "already present with the
   same checksum" counts as success. A nightly job finds tags without artifacts and re-publishes them.
```

- Concurrency: one release at a time **per module**. Different modules release in parallel, because they never write the same ref.
- To release several modules, run the workflow once per module.
- Release notes: the titles of PRs merged since `last` that touched the module, `shared/`, `gradle/` or the convention-plugin version. They go into the tag annotation and the GitHub Release.
- Size: about 150–300 lines of script, owned by Platform Build. No evaluated tool fits without a second state file (ADR D11).

### 5.3 Tag annotation

```text
module=orders-api
platform=jvm-v1
jdk=21
version=1.5.0
artifact=com.company.orders:orders-api:1.5.0
source-branch=main
release-type=minor
requested-by=<user who ran the workflow>
```

Audit query: `git for-each-ref 'refs/tags/*@*' --format='%(refname:short) %(contents)'`.

Other tag namespaces, created only by bots:

- `migration/<module>/baseline`;
- `legacy/<module>/<original-name>` for imported tags that are not SemVer, and for all tags of imported shared libraries.

### 5.4 Version inside the build

- The convention plugin sets `version` to `company.release.version` when it is supplied, and otherwise to the fixed development version `0.0.0-SNAPSHOT`.
- It rejects a supplied value that is not `MAJOR.MINOR.PATCH`.
- It fails any publish task when no release version is supplied.

**Skeleton today:** the version is read from `functions/<platform>/<module>/gradle.properties` (B15).

### 5.5 Maintenance branches

- Pattern: `^maintenance/[a-z0-9-]+/\d+\.\d+\.x$`. Created only by the release identity, through a `cut-maintenance` workflow that takes the module and the `X.Y` line.
- Cut from a monorepo release tag (`orders-api@1.4.2`) or from `migration/<module>/baseline`, never from an imported pre-migration tag: that tag points at the old single-module tree, which cannot build in the monorepo.
- A maintenance branch releases only its own module. Commits that touch other code (for example a fix in `shared/`) are allowed, but release no other module.
- The release identity forward-ports platform files (`gradle/wrapper/**`, floor and convention-plugin versions) onto active maintenance branches. The drift report lists maintenance branches on an unsupported Gradle or plugin version.
- At end of life the branch is locked by ruleset, not deleted. Its tags stay.

### 5.6 Hotfix and back-port

```mermaid
sequenceDiagram
  participant Dev
  participant main
  participant maint as maintenance/orders-api/1.4.x
  participant Rel as release workflow
  Dev->>main: PR "Null check in orders-api" (merged)
  Dev->>Rel: release orders-api, minor (on main)
  Rel->>main: tag orders-api@1.5.0, publish
  Dev->>Rel: cut-maintenance orders-api 1.4 (from orders-api@1.4.2)
  Rel->>maint: create branch
  Dev->>maint: PR with git cherry-pick -x <fix sha>
  Dev->>Rel: release orders-api, patch (on maintenance)
  Rel->>maint: tag orders-api@1.4.3, publish
```

Fix forward first. If `main` has diverged too far (for example after a platform move), fix on the maintenance branch and forward-port.

### 5.7 Moving a module from jvm-v1 to jvm-v2

1. `git mv functions/jvm-v1/orders-api functions/jvm-v2/orders-api`.
2. Change the plugin to `company.function.jvm-v2`, `jvmV1Libs` to `jvmV2Libs`, and `:shared:jvm-v1:*` dependencies to their `:shared:jvm-v2:*` counterparts.
3. Fix the code for the new libraries (for example Vert.x 3 to 5).
4. Release with type `major`. The tag is `orders-api@2.0.0`, with `platform=jvm-v2` in its annotation.

The last jvm-v1 release stays patchable: cut `maintenance/orders-api/1.9.x` from `orders-api@1.9.3`. On that branch the module still lives under `functions/jvm-v1/` and builds with JDK 21. The tag stem and the coordinates do not change.

### 5.8 Example tag list

```text
$ git tag -l --sort=v:refname '*@*'
orders-api@1.4.1          ← imported from the old repository (was v1.4.1)
orders-api@1.4.2          ← imported (last release before migration)
orders-api@1.5.0
orders-api@1.9.3          ← last jvm-v1 release
orders-api@1.9.4          ← patch from maintenance/orders-api/1.9.x (platform=jvm-v1)
orders-api@2.0.0          ← moved to jvm-v2: MAJOR
pricing-engine@1.0.0
$ git tag -l 'migration/*' 'legacy/*'
legacy/orders-api/release-2019-03
migration/orders-api/baseline
```

## 6. CI

### 6.1 Reusable workflow responsibilities

| Job | Trigger | Does |
|---|---|---|
| `build` | PR; push to `main` and `maintenance/**` | Wrapper validation; `scripts/catalog-lint.sh`; `./gradlew build`. Cache: read-only for PRs, read-write for pushes. |
| `release` | Manual (`workflow_dispatch`: module, release type) | Section 5.2, steps 1–4 |
| `publish` | Push of a tag matching `*@*` | Section 5.2, step 5 |
| `cut-maintenance` | Manual (module, `X.Y`) | Section 5.5 |
| `drift-report` | Nightly | Compares the repository with the template: wrapper, convention-plugin version, rulesets, maintenance branches |

Sketch (GitHub Actions; pin every action by commit SHA in the real template):

```yaml
on:
  pull_request:
  push: { branches: [main, 'maintenance/**'] }
jobs:
  build:
    runs-on: company-jdk21-jdk25
    steps:
      - uses: actions/checkout@<sha>
        with: { fetch-depth: 1 }                  # PR builds need no history or tags
      - uses: gradle/actions/setup-gradle@<sha>   # validates wrapper checksums
        with: { cache-provider: basic, cache-read-only: ${{ github.event_name == 'pull_request' }} }
      - run: ./scripts/catalog-lint.sh
      - run: ./gradlew build
        env:
          GRADLE_REMOTE_CACHE_URL: https://artifactory.example.com/artifactory/gradle-cache-<domain>/
          GRADLE_CACHE_PUSH: ${{ github.event_name == 'push' && 'true' || 'false' }}
          GRADLE_CACHE_USER:  ${{ github.event_name == 'push' && secrets.CACHE_RW_USER  || secrets.CACHE_RO_USER }}
          GRADLE_CACHE_TOKEN: ${{ github.event_name == 'push' && secrets.CACHE_RW_TOKEN || secrets.CACHE_RO_TOKEN }}
```

The `release` job checks out with full history and tags (`fetch-depth: 0`, `filter: blob:none`).

`gradle/actions/setup-gradle`: its default "enhanced" caching provider is proprietary and free only for public repositories, so use `cache-provider: basic` unless Legal approves otherwise.

### 6.2 Build cache practice

| Practice | Why |
|---|---|
| Small modules and small shared libraries | A change invalidates only its dependents. A broad `shared/common` library invalidates every module's tests. |
| Relocatable tasks: no absolute paths; `@PathSensitive(RELATIVE/NONE)` in custom tasks | Cache hits across machines |
| One JDK vendor and patch level in CI and the resolver | The toolchain may be part of compile cache keys [Assumption]. Confirm with `-Dorg.gradle.caching.debug=true` in the pilot. |
| One cache repository per domain, with a quota and eviction (for example 14 days unused) | Limits the blast radius and makes cost visible. Gradle prescribes no remote eviction policy. |
| Measure | Hit rate, avoided tasks, configuration time and test time per repository. Alert when PR task avoidance falls below 80%. |
| Path-based task selection (optional) | `git diff --name-only` mapped to projects: `shared/common/**` selects everything; `shared/jvm-vN/**` and `gradle/jvm-vN.versions.toml` select that platform version. Add only when configuration time exceeds about 20% of PR time. Dropbox's AffectedModuleDetector was archived in 2026, so do not adopt it. |

### 6.3 Toolchains in CI and on developer machines

- CI images carry JDK 21 and JDK 25 from one vendor and export `JDK21_HOME` and `JDK25_HOME`.
- Developers install both JDKs (SDKMAN!, IntelliJ or OS packages are auto-detected). `./gradlew javaToolchains` shows what Gradle found.
- With one JDK missing, the build fails with "No matching toolchains found" on the first project of the other platform version. `./gradlew -p functions/jvm-v1 build` builds one platform version alone.
- Do not write `:functions:jvm-v1:build`: the parent project has no `build` task, and Gradle abbreviation-matches it to `buildEnvironment` (B14).
- The Foojay resolver downloads from public sources and is not allowed in CI. The internal resolver (a `JavaToolchainResolver` settings plugin serving JDK archives from Artifactory) replaces the manual install before phase 3.

## 7. Repository governance

### 7.1 Rulesets (organisation level)

| Ruleset | Target | Rules |
|---|---|---|
| `protect-main` | `main` | PR required; CODEOWNERS review; required checks `build` and `catalog-lint`; no force push or deletion; linear history. **No bypass.** |
| `protect-maintenance` | `maintenance/**` | As `main`. Creation restricted to the release identity. Required check `maintenance-scope`: changes touch only the branch's module, `shared/` or forward-ported platform files. |
| `release-tags` | All tags | Creation, update and deletion restricted to the release identity, and to the migration identity during an import. Tags are immutable. |
| `migration-import` | `main`, during an import window | The migration identity may bypass linear history for the one `--allow-unrelated-histories` merge of an import PR. |

Where releases are also created as GitHub Releases, enable immutable releases if the plan offers them (Q3).

### 7.2 CODEOWNERS

Domain owners own everything by default. Platform Build co-owns `gradle/`, `settings.gradle.kts`, `gradle.properties` and, during the pilot, `build-logic/`. Per-module owners are added only once multi-team domains are decided (Q6).

## 8. Migration procedure (per repository, automated by the migration tool)

```bash
# 0) Freeze the old repository (ruleset). Preconditions checked by the tool:
#    main == last release tag (release or revert pending work first), and every OLDER maintained
#    line has reached end of life or been ported.
# 1) Fresh mirror clone (git-filter-repo requires one)
git clone --mirror git@github.com:company/orders-api.git && cd orders-api.git
# 2) Move everything under the module folder; park all tags in a temporary namespace
git filter-repo --to-subdirectory-filter functions/jvm-v1/orders-api \
                --tag-rename '':'import/orders-api/'
# 3) Normalise tags (plain git): import/orders-api/v1.4.1 or .../1.4.1 -> orders-api@1.4.1 (annotated,
#    with migrated-from=<repo>@<old-sha>); any other tag -> legacy/orders-api/<orig>; delete import/**.
#    Old maintenance/* branches are not imported.
# 4) In the monorepo, on a migration branch:
git remote add orders-api ../orders-api.git && git fetch orders-api --tags
git merge --allow-unrelated-histories orders-api/main -m "Import orders-api with history"
# 5) Convert the build: delete the module's settings file, wrapper and gradle/ directory; replace its
#    build file with plugins { id("company.function.jvm-v1") } and dependencies mapped to catalog
#    aliases and shared-library projects; remove any version declaration.
# 6) Verify: ./gradlew :functions:jvm-v1:orders-api:build, then compare the jar's classes with the last
#    released artifact.
# 7) After the import PR merges, the migration identity tags the merge commit
#    migration/orders-api/baseline. Patch lines for the imported version are cut from it.
# 8) Write migration/orders-api.json: the old-sha -> new-sha map.
```

| Old tag | New tag |
|---|---|
| `v1.4.1` or `1.4.1` | `orders-api@1.4.1` |
| `release-2019-03`, `rc-…` | `legacy/orders-api/release-2019-03` |
| All tags in the old repository | Unchanged; that repository is archived |

Imported tags carry `migrated-from=` and **no** `platform=` entry, because the historical JDK is not known reliably.

**History options.**

- Full history through `filter-repo` (the default).
- Single-commit import for repositories over about 1 GB, heavy LFS use or secrets in history, with the archived repository kept as the history.
- `git subtree add` is not recommended: it gives the same result with less control over tags.

**Shared-library repositories.** Migrate them before their consumers:

1. Choose the area: `shared/common` if the library needs only the JDK, otherwise the area of its consumers' platform version. A framework-dependent library used on both platform versions is split into one copy per area.
2. Import it into `shared/<area>/<lib>` with the same steps. All its tags become `legacy/<lib>/<orig>`.
3. Apply `company.shared.<area>` and remove the library's version.
4. As each consumer is imported, replace `com.company:<lib>:<version>` with `project(":shared:<area>:<lib>")`. If a consumer depended on an older library version, fix it in the import PR.
5. Published versions stay in Artifactory. Archive the old library repository 30 days after the wave of its last consumer in the domain.

**Rollback.**

- For 30 days after a wave, the old repository is locked, not archived. To roll a module back: unlock the repository, replay its monorepo commits using the SHA map, re-enable its pipeline, and continue from the last monorepo tag.
- Archiving makes a repository read-only and does not redirect, so each archived README gets a pointer to the new location.

## 9. Phase deliverables (summary)

| Phase | Platform Build delivers |
|---|---|
| 0 | Skeleton updated to revision 2 (section 10), release workflow, migration tool, rulesets, CI images with both JDKs, cache repositories |
| 1 | Pilot support; telemetry dashboards (cache, configuration time, PR time) |
| 2 | Published convention and settings plugins; floor BOMs; internal toolchain resolver; dependency verification; drift report |

## 10. Skeleton changes required by revision 2

| Change | Work | Re-run |
|---|---|---|
| `shared/` becomes subprojects | Remove `shared/settings.gradle.kts`, `shared/build.gradle.kts` and `includeBuild("shared")`; discover `shared/<area>/<lib>` in the root settings; replace the group-based fence with a project-path allowlist; replace coordinates with `project(...)` dependencies; remove the root `check` wiring | B1, B14, B16, B19, B23 |
| Tag-derived version | Remove `version=` from module `gradle.properties`; read `company.release.version` (section 5.4); fail publishing without it | B15 |
| JDK and platform-plugin versions in the convention plugin | Move `jdk` and `company-platform-plugin` out of the catalogs into `build-logic` constants and dependencies | B1, B3 |
| No `shared/common` catalog | Delete `gradle/shared.versions.toml`; `company.shared.common` supplies its test stack | B16, B24 |
| Documentation | Update `README.md` to match | — |

## 11. Verification log (revision 1 skeleton)

Environment: Gradle 9.9.4, macOS, launcher JDK 25, daemon Zulu 21.0.9, toolchains Zulu 21 and OpenJDK 25. The results below are the latest runs against the revision 1 structure (2026-12-14). Tests B13 and the fingerprint results are in the [release fingerprint proposal](../proposals/release-fingerprint.md).

| Test | What | Result |
|---|---|---|
| B1 | `./gradlew build` on 2 jvm-v1 and 2 jvm-v2 modules, plus 3 libraries in the `shared/` included build (`common/common-lib`, `jvm-v1/vertx-json`, `jvm-v2/vertx-json`); function and library tests assert `Runtime.version().feature()` | Pass. Class-file major version: jvm-v1 = 65 (Java 21), jvm-v2 = 69 (Java 25), `shared/common` = 65, `shared/jvm-v1` = 65, `shared/jvm-v2` = 69. `module-b` resolves `monorepo.shared.jvm-v1:vertx-json` with Vert.x 3.9.16 and `module-d` resolves `monorepo.shared.jvm-v2:vertx-json` with Vert.x 5.2.4, both from source |
| B2 | Daemon JVM criteria `toolchainVersion=21` | `Daemon JVM: Compatible with Java 21 … (from gradle/gradle-daemon-jvm.properties)`; ran on Zulu 21 with launcher 25. `updateDaemonJvm` without download repositories fails: "No toolchain download repositories configured". One transient Kotlin DSL `ROOTS_RESOLUTION_ERROR` on the very first configuration; passed on retry. |
| B3 | Plugin classpath isolation (the stand-in platform plugins depend on Gson 2.11.0 and 2.13.1) | jvm-v1 modules load `gson-2.11.0.jar` and jvm-v2 modules load `gson-2.13.1.jar` in the same build |
| B4 | Module folder with no convention plugin | Fails: "Project :functions:jvm-v2:module-x is under ':functions:jvm-v2:' and must apply plugins { id("company.function.jvm-v2") }." Also found: a lifecycle action that captures a script-level value fails to serialise. |
| B5 | jvm-v1 module applies the jvm-v2 plugin | Fails: "…applies the jvm-v2 convention but is not under :functions:jvm-v2:" |
| B6 | JDK 22+ syntax in a jvm-v1 module | Fails: "unnamed variables are a preview feature and are disabled by default" |
| B7 | Module → module project dependency | Fails: ":functions:jvm-v1:module-b may not depend on project ':functions:jvm-v1:module-a'. Modules are independent; put shared code in shared/<area>/<lib> and depend on "monorepo.shared.<area>:<lib>"." |
| B8 | `shared/common` set to JDK 25, consumed by jvm-v1 | Fails: "Dependency resolution is looking for a library compatible with JVM runtime version 21, but 'project ':shared:common:common-lib'' is only compatible with JVM runtime version 25 or newer." |
| B9 | `-Dorg.gradle.isolated-projects=true build` | Pass (incubating warning only). A warm build takes about 1 s. Re-run after the review fixes: pass. |
| B10 | Deprecations (`--warning-mode all`, configuration cache off so configuration runs) | None |
| B11 | `clean` then `build` | 13 tasks from cache, 48 up to date. A jar rebuilt without cache is byte-identical (reproducible). |
| B12 | Bump the jvm-v1 catalog (Vert.x 3.9.16 → 3.9.15) | jvm-v1 `compileJava` UP-TO-DATE (compile avoidance), jvm-v1 tests re-run, jvm-v2 untouched |
| B13 | Release fingerprint | Removed with the fingerprint. The results are kept in [docs/proposals/release-fingerprint.md](../proposals/release-fingerprint.md), section 4. |
| B14 | `-p functions/jvm-v1 build`; `:shared:checkAll` and `:shared:common:common-lib:check` from the root; `scripts/catalog-lint.sh` | The jvm-v1-only build ran no jvm-v2 task. Included-build tasks ran from the root. Lint passes. `:functions:jvm-v1:build` ran `buildEnvironment` instead (abbreviation match). |
| B15 | `:functions:jvm-v1:module-a:publish`; the version of a non-release build | Published `com/company/orders/module-a/1.4.2` (jar, POM, module file). Nothing for `common-lib`. The POM lists `monorepo.shared.common:common-lib` with no version (stand-in plugin), hence the nice-to-have in contract item 7. A local build produces `module-a-1.4.2.jar`: the `gradle.properties` version as is. |
| B16 | Shared tests on every consuming JDK, from a root `./gradlew build` | Root `check` → `:shared:checkAll` → `:shared:common:common-lib:test` (JDK 21) and `testOnJdk25` (JDK 25); `:shared:jvm-v1:vertx-json:test` on 21 and `:shared:jvm-v2:vertx-json:test` on 25 |
| B17 | Folder `functions/jvm-v1/legacy-groovy` with only `build.gradle` | Fails: "'functions/jvm-v1/legacy-groovy' has no build.gradle.kts. Every folder under functions/jvm-v1 is a module." |
| B18 | Remote cache push against a local HTTP server, `--rerun-tasks` | `GRADLE_CACHE_PUSH` unset, empty or `false`: 0 PUTs. `true`: 35 PUTs |
| B19 | Shared-build guards | A library without its area's convention fails: "Shared library :jvm-v1:oops must apply plugins { id("company.shared.jvm-v1") }." A folder outside an area fails: "'shared/bad-lib' is not an area. Put libraries under shared/common, shared/jvm-v1 or shared/jvm-v2." A `shared/jvm-v1` library applying `company.shared.jvm-v2` fails: "…applies company.shared.jvm-v2 but is not under shared/jvm-v2/ of the shared/ included build". A function applying `company.shared.common` fails the same way. |
| B20 | A module with several functions | `module-a` holds `Handler` and `AuditHandler`; both are in one jar, tested together and released under one version |
| B21 | Does Gradle pass `--release` by itself? `options.release` removed in a scratch copy; `compileJava --rerun-tasks --debug` | No. Compiler arguments: `-source 21 -target 21` for jvm-v1 and `-source 25 -target 25` for jvm-v2, no `--release`. The explicit setting in the convention is required (7.3) |
| B22 | Option B of 8.1 in a scratch copy: both convention plugins on the settings classpath, applied by path in `gradle.lifecycle.beforeProject` | First fails: "Extension of type 'VersionCatalogsExtension' does not exist" (catalogs not yet available). With the catalog lookup removed, every module loads `gson-2.13.1.jar`, jvm-v1 included: isolation lost |
| B23 | Shared-area fences | jvm-v2 function → `monorepo.shared.jvm-v1:vertx-json` fails: "…(a jvm-v2 function) may not depend on 'monorepo.shared.jvm-v1:vertx-json'. Allowed shared groups: monorepo.shared.common, monorepo.shared.jvm-v2." The reverse fails the same way. `shared/common` → `project(":jvm-v1:vertx-json")` fails: "…(shared/common) may not depend on project ':jvm-v1:vertx-json'. Allowed: shared/common." `shared/jvm-v2` → `monorepo.shared.jvm-v1:vertx-json` fails. The same library name in `jvm-v1` and `jvm-v2` substitutes correctly (B1) |
| B24 | Catalog lint | An inline `plugins { id("org.openapi.generator") version "7.0.0" }` in a module fails: "plugin versions belong in the catalog…"; so does `kotlin("jvm") version "…"`. `jvmV2Libs` used in `shared/jvm-v1` fails. The skeleton passes |

## 12. Claims with the lowest confidence

1. **Plugin classloader isolation between sibling projects (ADR D6).** Gradle describes per-project classloader scopes but does not promise this use. The evidence is empirical (B3), so keep B3 in the upgrade gate.
2. **Toolchain identity in compile cache keys (section 6.2).** Inferred. Confirm in the pilot.
3. **The real platform plugins' fat jars bundle project dependencies (contract item 7).** The plugin owners report that the fat jar is built from the runtime classpath. The stand-in plugin builds a plain jar, so this is untested here.
4. **Sizing limits and cost estimates (ADR D1, section 5).** Judgement, to be calibrated in the pilot.
