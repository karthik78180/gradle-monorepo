# ADR-0001: Company standard for Gradle monorepos with two platform versions (jvm-v1 on JDK 21, jvm-v2 on JDK 25)

| | |
|---|---|
| **Status** | Proposed |
| **Date** | 2026-12-14 |
| **Deciders** | Principal Architects (Build & Release), VP Technology, Platform Build team lead, Security Architecture, one pilot domain lead per platform version |
| **Consulted** | Owners of the existing jvm-v1 and jvm-v2 platform plugins, Artifactory administrators, CI platform team |
| **Targets** | Gradle 9.9.4 (current release; built 2026-12-10 per services.gradle.org), Kotlin DSL with the Kotlin bundled in Gradle 9.9.4 |
| **Reference implementation** | This repository. Every build file listed in Appendix A was built and tested with Gradle 9.9.4 on 2026-12-14 (results in Appendix B). |

## 1. Decision summary (for a 60-second read)

**What we decided**

- Each **business domain** (not each team) gets **one monorepo**: a Gradle multi-project build for its function modules, plus one included build for its shared libraries. It replaces the domain's function repositories (about 6,000 company-wide today) and its shared-library repositories (additional to the 6,000).
- Function modules live under `functions/jvm-v1` or `functions/jvm-v2`. The folder only **identifies the module's platform version**: jvm-v1 builds and runs on JDK 21, jvm-v2 on JDK 25. A module is one deployable that holds any number of functions. Modules are independent: no module depends on another.
- The domain's shared Java libraries live under `shared/`, which is a Gradle **included build** with three areas:
  - `shared/common` holds JDK-only code that both platform versions use. It is built for JDK 21 and tested on both JDKs.
  - `shared/jvm-v1` and `shared/jvm-v2` hold code tied to one platform version's libraries, for example Vert.x 3 or 5. Only functions of that platform version may use them.
  - Functions consume all of them from source, and the platform plugin's fat jar bundles them. They are **never published** (publishing shared libraries is out of scope).
- Each module applies exactly **one convention plugin for its platform version**. That plugin applies the existing platform plugin, which already handles compilation, static analysis and publishing, and adds the monorepo rules, chiefly:
  - the JDK toolchain and `--release` level;
  - the location and dependency guards;
  - the module's version.
- Gradle loads each platform version's plugins on a separate classpath. We proved this works.
- Versions live in **one TOML catalog per platform version plus a small catalog for `shared/common`**. This follows the requested design, with two documented limits.
- Each module has an **independent semantic version**. It is stored in the module's own `gradle.properties` and recorded as an annotated tag **`<module>@<semver>`**, for example `orders-api@1.5.0`. The tag annotation records the platform version.
- Branch policy:
  - `main` publishes major and minor releases only.
  - `maintenance/<module>/<major>.<minor>.x` publishes patches only.
- **The owning team decides every release.** It runs the release workflow with two inputs, the module and the release type; the release bot checks the branch policy, writes the version, tags and publishes. Nothing is released automatically.

**What it buys**

- One way to build, test, cache and release across the company.
- JDK 21 and 25 cannot mix by accident: every mix-up we tried failed the build with a clear message.
- A library, platform plugin or security bump is one change per domain instead of one per repository.
- *Execution* time on CI grows with the size of the change; clone and configuration time still grow slowly with repo size (section 12).
- Teams move modules from JDK 21 to JDK 25 one at a time, with no big-bang migration.

**Top risks**

1. The existing platform plugins must meet a short compatibility contract (section 8.3, Q1).
2. Vert.x 3.9 on jvm-v1 is end of life upstream, so jvm-v1 carries CVE exposure until modules move.
3. Releases are manual, so a security fix in a catalog reaches production only when each team releases its module (R17).

**Decision requested:** approve the standard and fund phase 0 (Foundations) and phase 1 (Pilot with two domains).

---

## 2. Context and problem statement

**How the platform works today**

- About **6,000 function repositories**. Each holds one deployable with any number of functions (handlers) and publishes one versioned artifact to Artifactory through the platform plugin of its platform version.
- **Shared libraries live in further repositories**, not counted in the 6,000. A domain usually has several. The owning team publishes each library, and every consumer bumps the version in its own repository.
- Every repository has its own Gradle version, wrapper, copy-pasted build logic, version declarations, CI pipeline and tags. Each publishes major and minor releases from `main` and patches from `maintenance/*`.

**Why we are launching monorepo support**

Function teams asked the platform to support monorepos. Their reasons, and the further gains for the platform, are:

1. **Dependency and platform updates.** Today a library bump, or a platform plugin upgrade, is the same one-line change repeated in every repository, each with its own PR, review, pipeline run and release. In a domain monorepo it is one change to one catalog line.
2. **Vulnerabilities.** A CVE fix lands once per domain and platform version, instead of in dozens of repositories that drift apart and are patched at different speeds.
3. **Shared libraries.** Today a library change means publish, then bump each consumer, then release each consumer. In a monorepo the library and all its consumers are built and tested in the same PR, and nothing is published in between.
4. **Atomic cross-module changes.** A refactoring that touches a library and five functions is one reviewed PR, not six coordinated ones.
5. **One build and one pipeline per domain**, with one remote build cache, instead of dozens of pipelines that each start cold.
6. **Governance set up once.** Branch protection, CODEOWNERS, secret scanning and dependency bots are configured per domain, not per repository.
7. **Visibility.** Code search, impact analysis ("who uses this library?") and ownership are in one place.
8. **Gradual JDK migration.** Modules move from jvm-v1 (JDK 21) to jvm-v2 (JDK 25) one at a time, in place, with their jvm-v1 patch lines kept alive.
9. **Fewer repositories** to create, audit and archive: a few hundred instead of thousands.

Items 4 to 9 are [Recommendation]. A monorepo also brings a larger clone, the need for change-aware CI and caching, release tooling for per-module versions, and more people sharing one repository. Sections 10, 12 and 16 deal with them.

**Boundary: the domain, not the team.** The company will consolidate repositories into **one monorepo per business domain**. Domains are stable while teams reorganise. **To start, each domain monorepo is owned by one team.** Domains that several teams share (several code owners, release approvals across teams) are parked for a later decision (Q12).

**Two platform versions.** Each platform version has an existing platform plugin that already handles compilation settings, static analysis, publishing to Artifactory and JVM conventions. This ADR does not change those plugins; it only applies the right one to each module. The `jvm-v1` and `jvm-v2` folders exist **only to identify a module's platform version**. They are not separate builds, and nothing else about a module depends on them.

| Platform version | Folder | JDK | Typical stack today |
|---|---|---|---|
| jvm-v1 | `functions/jvm-v1/<module>` | 21 | Vert.x 3.9.16 (end of life upstream; see 9.1) |
| jvm-v2 | `functions/jvm-v2/<module>` | 25 | Vert.x 5.x and other current libraries |

Both platform versions will coexist for several years while modules move from jvm-v1 to jvm-v2.

The questions this ADR answers:

1. How do two JDKs coexist in one build without bleeding into each other?
2. How is the right platform plugin applied automatically and in isolation?
3. Where do versions live?
4. How are thousands of independently versioned modules tagged, branched, released and migrated, including their existing tags?
5. How does the build stay fast as modules accumulate?
6. How do functions use a domain's shared libraries without publishing them?

## 3. Goals and non-goals

**Goals**

- G1: One repository layout and build architecture for every domain monorepo, so tooling is written once.
- G2: Hard isolation between JDK 21 and JDK 25: compile level, runtime level, consumption and plugin classpath.
- G3: No per-module boilerplate. A module needs one `plugins {}` line plus its own dependencies. A team may add any further plugin or task its module needs; plugin versions come from the platform version's catalog.
- G4: Versions declared in one place per platform version, readable by humans and updatable by bots.
- G5: Independent semantic versioning per module, with immutable, auditable tags. The owning team decides when a module is released and whether it is MAJOR, MINOR or PATCH.
- G6: CI cost that grows with the change, not the repo size.
- G7: A safe, reversible migration of about 6,000 function repositories and the domains' shared-library repositories, keeping history and tag continuity.
- G8: Supply-chain controls that hold by default.

**Non-goals**

- Replacing or rewriting the existing jvm-v1 and jvm-v2 platform plugins. We integrate them as they are.
- Deployment and runtime orchestration, which come after Artifactory.
- A single company-wide mega-monorepo.
- Publishing shared libraries. Shared code is consumed from source through an included build. Libraries used by more than one domain stay in their own repositories and are not covered here (Q11).
- Choosing a CI vendor. Examples use GitHub Actions and GitHub rulesets; see the assumptions in 12 and 19.
- Detecting automatically which modules need a release. A release fingerprint was designed and tested for this and is parked for review: [docs/proposals/release-fingerprint.md](../proposals/release-fingerprint.md) (Q13).

## 4. Requirements

### 4.1 Functional

| ID | Requirement |
|---|---|
| F1 | jvm-v1 modules compile, test and run on JDK 21. jvm-v2 modules do the same on JDK 25. |
| F2 | A JDK 25 module cannot be compiled at the wrong level or consumed by a JDK 21 module. |
| F3 | The correct platform plugin is applied per platform version, with no logic copied into modules. |
| F4 | Each platform version has its own dependency and plugin versions, declared centrally. |
| F5 | `shared/common` libraries can be consumed by both platform versions; `shared/jvm-v1` and `shared/jvm-v2` libraries only by their own platform version. All are consumed from source and never published. |
| F6 | Each module (one deployable holding one or more functions) is published as an independently versioned artifact. Tags identify the module and the version; the tag annotation records the platform version. |
| F7 | Publishing is allowed only from `main` (major and minor) and `maintenance/*` (patch). |
| F8 | A module can move from jvm-v1 to jvm-v2 on its own, and patches for its jvm-v1 release line stay possible. |
| F9 | Existing repositories migrate in with their history and their tags. |
| F10 | Modules are independent: a function module never depends on another function module. |
| F11 | A release is started by the owning team, with the module and the release type (major, minor or patch) as inputs. |

### 4.2 Non-functional

| ID | Requirement | Target |
|---|---|---|
| N1 | PR build time for a change to one module | Grows with the module and its dependents, not the repo. At least 80% of tasks avoided (up to date or from cache) on a typical PR. |
| N2 | Configuration cache compatible | Required. Isolated Projects compatible: required for convention code; adopting it is optional. |
| N3 | Reproducible artifacts | Same inputs give byte-identical jars. Verified; see Appendix B. |
| N4 | Governance at scale | One Gradle version across the company, inside a window of N-1. Central upgrades by automation. |
| N5 | Auditability | Signed, annotated, immutable tags. Publish only from CI identities. |
| N6 | IDE | A single import in IntelliJ IDEA. No custom IDE setup. |
| N7 | Developer setup | **Requirement:** JDK 21 and JDK 25 both installed, because Gradle never downloads JDKs. It stays a requirement until the internal toolchain resolver (7.5) ships, which must happen before phase 3. |

---

## 5. Decision and repository structure

**[Recommendation]** Use **one monorepo per business domain**: a **multi-project Gradle build for the function modules**, with the domain's shared libraries in **one included build, `shared/`**. Build logic lives in a second included build (`build-logic`) with **one plugin project per platform version**, and each platform version has its own version catalog. The full alternatives analysis is in section 15.

```text
<domain-monorepo>/
├── settings.gradle.kts              # module discovery, includeBuild("shared"), repositories, catalogs, guards
├── build.gradle.kts                 # no shared logic; root `check` also runs shared/ checks
├── gradle.properties                # caching, configuration cache, parallel, toolchain detection
├── gradlew, gradlew.bat
├── gradle/
│   ├── wrapper/gradle-wrapper.properties   # pinned version + SHA-256
│   ├── gradle-daemon-jvm.properties        # daemon JVM = 21
│   ├── jvm-v1.versions.toml                # catalog "jvmV1Libs"
│   ├── jvm-v2.versions.toml                # catalog "jvmV2Libs"
│   └── shared.versions.toml                # catalog "sharedLibs"
├── build-logic/                     # included build; one project = one plugin artifact = one classpath
│   ├── settings.gradle.kts
│   ├── conventions-base/            # shared Kotlin: PlatformVersion, SharedArea, guards, versioning
│   ├── conventions-jvm-v1/          # plugin id: company.function.jvm-v1  → applies the jvm-v1 platform plugin
│   ├── conventions-jvm-v2/          # plugin id: company.function.jvm-v2  → applies the jvm-v2 platform plugin
│   └── conventions-shared/          # plugin ids: company.shared.common, company.shared.jvm-v1, company.shared.jvm-v2
├── functions/
│   ├── jvm-v1/                      # platform version jvm-v1 = JDK 21 (folder name identifies it)
│   │   └── <module>/  build.gradle.kts, gradle.properties (version=…), src/   # one deployable, n functions
│   └── jvm-v2/                      # platform version jvm-v2 = JDK 25
│       └── <module>/  build.gradle.kts, gradle.properties (version=…), src/   # one deployable, n functions
├── shared/                          # INCLUDED BUILD: the domain's libraries; never published, never versioned
│   ├── settings.gradle.kts          # its own repositories, catalogs, library discovery, guard
│   ├── build.gradle.kts             # checkAll aggregate (wired into the root check)
│   ├── common/<lib>/                # JDK only; --release 21, tested on 21 and 25; used by every function
│   ├── jvm-v1/<lib>/                # jvm-v1 catalog and JDK 21; used by jvm-v1 functions only
│   └── jvm-v2/<lib>/                # jvm-v2 catalog and JDK 25; used by jvm-v2 functions only
├── scripts/catalog-lint.sh          # catalog lint across platform versions (§9.2)
├── .github/CODEOWNERS               # ownership (§10.2); workflows come from the reusable CI template
└── release/ (optional)               # release workflow configuration
```

What each module needs, and nothing else:

```kotlin
// functions/jvm-v1/orders-api/build.gradle.kts
plugins { id("company.function.jvm-v1") }

dependencies {
    implementation(platform(jvmV1Libs.vertx.bom))
    implementation(jvmV1Libs.vertx.core)
    implementation("monorepo.shared.common:common-lib")   // shared/common, substituted by Gradle from source
    implementation("monorepo.shared.jvm-v1:vertx-json")   // shared/jvm-v1: same platform version only
}
```

```properties
# functions/jvm-v1/orders-api/gradle.properties
version=1.4.2
```

**A module is a deployable, not a function.** A module holds any number of functions (handlers). They are built, versioned, released and deployed together, like one of today's repositories, which is why one old repository becomes one module. If two functions need different release cadences, put them in different modules. Modules never depend on each other (guard 3 in 7.4); code they share goes into `shared/`. [Verified, B20] `module-a` in the skeleton holds two handlers.

Why each choice was made:

| Choice | Why |
|---|---|
| One multi-project build, not a composite of one build per platform version | One `./gradlew build`, one configuration cache, one IDE import, one place for repositories and caching. Gradle calls the multi-project build "the standard" [G-ORG]. Composite builds duplicate settings: included builds "do not share any configuration" [G-COMP]. |
| `build-logic` included build, not `buildSrc` | Gradle's best-practice guide prefers an included `build-logic`. "Any change in `buildSrc` causes the entire build to become out-of-date" [G-BP-STRUCT]. |
| One plugin project per platform version inside `build-logic` | Each plugin artifact has its own runtime classpath. This is what gives plugin classpath isolation between platform versions, proven in Appendix B, test B3. |
| `shared/` as **one** included build, consumed by coordinates | Shared libraries are not published. An included build lets a function declare `implementation("monorepo.shared.common:common-lib")`, and Gradle substitutes the project from source [G-COMP], so a library change and all its consumers build and test in one PR. The platform plugin's fat jar is built from the runtime classpath, so it bundles the substituted libraries with no plugin change. One included build for all libraries keeps a single extra settings file, however many libraries the domain has. The costs: `shared/settings.gradle.kts` re-declares repositories and catalogs, because included builds "do not share any configuration" [G-COMP], and the root build must wire in shared checks explicitly (root `build.gradle.kts`). [Verified, B1/B16] |
| Three areas in `shared/`: `common`, `jvm-v1`, `jvm-v2` | jvm-v1 uses Vert.x 3.9 and jvm-v2 uses Vert.x 5, whose APIs differ, so code built on them cannot be shared across platform versions. `common` holds JDK-only code for both; `jvm-v1` and `jvm-v2` hold code tied to one platform version and use that version's catalog and JDK. Each area has its own Maven group (`monorepo.shared.<area>`), and a fence rejects a dependency on another platform version's area (guard 6 in 7.4). The same library name may exist in both `jvm-v1` and `jvm-v2`. [Verified, B23] |
| `functions/jvm-v1` and `functions/jvm-v2` folders | They only identify a module's platform version. The folder selects the convention plugin (and with it the platform plugin and JDK), and guards 1 and 2 in 7.4 reject a module whose plugin does not match its folder. Moving a module to another platform version is a folder move (10.6). |
| Modules discovered from folders in `settings.gradle.kts` | Adding a module never touches shared files, which avoids merge-conflict hot spots at scale. Module names must be unique across platform versions, because the name is the artifactId, the tag component and the maintenance branch component. |
| Root `build.gradle.kts` without shared logic | Gradle discourages `allprojects {}` and `subprojects {}`, and they break Isolated Projects [G-BP-GENERAL][G-IP]. Its only content makes root `check` depend on `:shared:checkAll`, because a root build does not run an included build's tests on its own. |
| Version in the module's `gradle.properties` | It is read without git, works offline and from source archives, is visible in review, and is cheap to read at configuration time. |
| `groupId` from the repo-level `company.group` property; `artifactId` = module folder name | Coordinates never depend on the project path, so moving a module from jvm-v1 to jvm-v2 keeps `groupId:artifactId`. [Verified, B15] Gradle's default group would have been `<root>.functions.jvm-v1`. |

**Where shared build logic is hosted at company scale.** Copying `build-logic` into hundreds of domain monorepos would bring back the drift we are trying to remove. The decision has two stages:

1. **Pilot (phase 1):** `build-logic` lives in the template repository and is copied into each monorepo. This allows fast iteration while the conventions settle.
2. **From phase 2** (section 17), and before any phase 3 wave starts: the Platform Build team publishes the `conventions-*` projects and an equivalent settings plugin to Artifactory as versioned plugins, for example `com.company.monorepo.function-jvm-v1`. Each monorepo's `build-logic` then shrinks to optional team-specific extras. The plugin IDs and the code are the same in both stages, so the switch is mechanical. Renovate (or the company's equivalent) then bumps one version per repo.

---

## 6. Gradle architecture and project configuration

### 6.1 Versions targeted

| Component | Version | Status |
|---|---|---|
| Gradle | 9.9.4 | Current release, 10 Dec 2026. It fixes a critical Kotlin DSL code-injection issue, so upgrade promptly [G-REL-994]. [Verified] |
| JVM to run Gradle 9.x | 17 or later | [Verified] [G-COMPAT] |
| Configuration cache | Preferred mode since 9.0; default in Gradle 10 | [Verified] preferred-mode status; Gradle 10 default is an announced plan [G-CC] |
| Isolated Projects | Incubating | [Verified] [G-IP]. The skeleton passes with it on (Appendix B, test B9). |
| Daemon JVM criteria | Stable since 9.2.0 | [Verified] [G-REL-920] |
| `gradle.lifecycle.afterProject` | **Incubating since 8.8** [G-JAVADOC-GRADLE]; Isolated-Projects-safe callback, registered from settings | Used for the plugin guard (R3 covers API change). [Verified] works in 9.9.4 (B4). The Isolated Projects page recommends `gradle.lifecycle` callbacks [G-IP]. |

### 6.2 Settings (summary; full file in Appendix A)

`settings.gradle.kts` is the only place that decides:

- Which builds are included: `build-logic` (plugins) and `shared` (libraries).
- Which projects exist: folder discovery under `functions/jvm-v1` and `functions/jvm-v2`. Every folder under a module root must have a `build.gradle.kts` (a half-migrated Groovy module fails instead of being skipped silently, B17), and names must be unique.
- The remote build cache: configured only when CI provides a URL, and pushing only when `GRADLE_CACHE_PUSH` is exactly `true` (12.2).
- Where plugins and dependencies come from: `pluginManagement` and `dependencyResolutionManagement` with `RepositoriesMode.FAIL_ON_PROJECT_REPOS` [G-CENTRAL-REPOS].
- Which catalogs exist: `jvmV1Libs`, `jvmV2Libs` and `sharedLibs`.
- That every module applies the convention plugin of its platform version. The check is in `gradle.lifecycle.afterProject`.

> **Gotcha we hit while testing (B4):** Gradle *isolates* (serialises) `gradle.lifecycle` actions. An action that captures a value defined at the top of the settings script fails with "cannot serialize Gradle script object references". Declare the data inside the lambda, as the skeleton does.

### 6.3 `gradle.properties` (root)

```properties
org.gradle.caching=true
org.gradle.configuration-cache=true
org.gradle.parallel=true
org.gradle.jvmargs=-Xmx3g -XX:+UseParallelGC -Dfile.encoding=UTF-8
org.gradle.java.installations.auto-download=false
org.gradle.java.installations.fromEnv=JDK21_HOME,JDK25_HOME
```

- [Verified] Caching and the configuration cache are off by default and must be enabled explicitly [G-BUILD-ENV].
- [Verified] When the configuration cache is on, tasks in the same project also run in parallel [G-CC].
- [Recommendation] Do not set `org.gradle.configureondemand`. It is still incubating [G-BUILD-ENV], and the configuration cache supersedes it.

### 6.4 Convention plugin layering

```mermaid
flowchart LR
  subgraph build-logic
    base[conventions-base<br/>PlatformVersion, SharedArea, guards, version]
    v1[conventions-jvm-v1<br/>id company.function.jvm-v1]
    v2[conventions-jvm-v2<br/>id company.function.jvm-v2]
    sh[conventions-shared<br/>ids company.shared.common, .jvm-v1, .jvm-v2]
    v1 --> base
    v2 --> base
    sh --> base
  end
  v1 --> cp1[(jvm-v1 platform plugin<br/>version from jvm-v1.versions.toml)]
  v2 --> cp2[(jvm-v2 platform plugin<br/>version from jvm-v2.versions.toml)]
  m1[functions/jvm-v1/*] -->|plugins id| v1
  m2[functions/jvm-v2/*] -->|plugins id| v2
  subgraph shared [shared/ included build]
    sc[shared/common/*]
    s1[shared/jvm-v1/*]
    s2[shared/jvm-v2/*]
  end
  sc & s1 & s2 -->|plugins id| sh
  m1 & m2 -->|monorepo.shared.common:lib| sc
  m1 -->|monorepo.shared.jvm-v1:lib| s1
  m2 -->|monorepo.shared.jvm-v2:lib| s2
```

`conventions-base` has **no third-party plugin dependencies**, so sharing it never couples the two platform plugins' dependencies.

---

## 7. JDK 21 and JDK 25 isolation strategy

### 7.1 Toolchains versus the daemon JVM

| Concept | What it controls | Where it is configured here |
|---|---|---|
| **Launcher JVM** | The JVM that runs `gradlew` | Whatever is on `PATH` or `JAVA_HOME` |
| **Daemon JVM** | Runs Gradle itself, build scripts and plugins | `gradle/gradle-daemon-jvm.properties` → `toolchainVersion=21` |
| **Java toolchain** | Runs `javac`, tests, javadoc and `JavaExec` for a project | `java.toolchain.languageVersion`, set per platform version by the convention plugin |

- [Verified] "By default, Gradle uses the same Java toolchain for running Gradle itself and building JVM projects." Daemon JVM criteria separate the two [G-TOOLCHAINS][G-DAEMON].
- [Verified] Daemon JVM criteria arrived in 8.8 as incubating. Auto-download came in 8.13, and the feature has been stable since 9.2 [G-REL-88][G-REL-813][G-REL-920].
- [Verified in B2] With the launcher on JDK 25, `./gradlew --version` reports "Daemon JVM: Compatible with Java 21 … (from gradle/gradle-daemon-jvm.properties)". The daemon ran on the installed Zulu 21, and module tests asserted JDK 21 and JDK 25 respectively.
- [Recommendation] **Daemon JVM = 21.** The platform plugins must run on the daemon. A plugin compiled for Java 25 would not load on a 21 daemon, so require the platform plugins to target Java 17 or 21. Move the daemon to 25 when jvm-v1 retires, or earlier once every plugin is tested on 25.
- [Verified] `./gradlew updateDaemonJvm` **fails unless toolchain download repositories are configured**. In 9.9.4 the error is "No toolchain download repositories configured" (B2; consistent with [G-UPG-9]). Until the internal resolver from 7.5 exists, the file is written by hand with `toolchainVersion` only.

### 7.2 Minimum Gradle version for JDK 25

- [Verified] **Gradle 9.1.0** is the first version that supports Java 25, both for toolchains (compile and test) and for running Gradle itself. The compatibility matrix row reads "25 | 9.1.0 | 9.1.0 and after" [G-COMPAT][G-REL-910]. The 9.1.0 release notes warn: "Third-party tool compatibility with Java 25 may still be limited."
- [Recommendation] The company floor is **9.9.4**. The reasons are the security fix [G-REL-994], the improvements to the daemon toolchain and Isolated Projects, and the fact that this ADR is tested on it.

### 7.3 `--release` versus source and target compatibility

- [Verified] Gradle's docs call `sourceCompatibility`/`targetCompatibility` "a legacy mechanism": they do not stop code from using newer JDK APIs. `options.release` "ensures the specified language level is used" [G-BUILD-JAVA].
- [Verified] With a toolchain set, `sourceCompatibility` defaults to the toolchain's language version [G-JAVA-PLUGIN].
- [Verified, B21] Gradle 9.9.4 does **not** pass `--release` by itself. With only a toolchain set, `javac` receives `-source 21 -target 21` (or 25), which does not stop code from calling newer JDK APIs. The toolchains page shows `options.release` set alongside a toolchain for strict cross-compilation [G-TOOLCHAINS].
- [Recommendation] The convention plugin therefore sets **`options.release = <JDK of the platform version>` explicitly**. This is required, not optional: it pins both the language level and the platform API.
- [Verified in B6] Code using unnamed variables (a JDK 22+ feature) fails in a jvm-v1 module with "unnamed variables are a preview feature and are disabled by default".

### 7.4 Preventing wrong-level compilation and consumption

There are six layers of defence. Each one was proven in Appendix B.

| # | Guard | Mechanism | Test |
|---|---|---|---|
| 1 | A module uses the wrong platform version's plugin | `configureFunction()` checks that `project.path` starts with `:functions:<platform>:` | B5: "…applies the jvm-v2 convention but is not under :functions:jvm-v2:" |
| 2 | A module applies no convention at all | `gradle.lifecycle.afterProject` in settings | B4: "…must apply plugins { id("company.function.jvm-v2") }" |
| 3 | A module depends on another module | Dependency fence: any project dependency in a function module fails. Shared code comes from the `shared/` included build by coordinates | B7: "…may not depend on project ':functions:jvm-v1:module-a'. Modules are independent…" |
| 4 | 25-level bytecode on a 21 classpath | Gradle's `org.gradle.jvm.version` variant attribute (automatic) | B8: "Dependency resolution is looking for a library compatible with JVM runtime version 21, but 'project ':shared:common:common-lib'' is only compatible with JVM runtime version 25 or newer." |
| 5 | Source written for a newer JDK in an older module | `options.release` | B6 |
| 6 | A function or shared library uses a shared library of the other platform version | Shared-area fence on the `monorepo.shared.<area>` group: allowed are `common` and the consumer's own platform version. It also covers jvm-v2 using `shared/jvm-v1`, which guard 4 does not catch because 21 bytecode runs on 25 | B23: "…(a jvm-v2 function) may not depend on 'monorepo.shared.jvm-v1:vertx-json'. Allowed shared groups: monorepo.shared.common, monorepo.shared.jvm-v2." |

- [Verified] Gradle "refuses to use a dependency built for a more recent JVM than this module's target compatibility." This also holds for external artifacts that carry Gradle Module Metadata [G-JAVA-PLUGIN][G-VARIANT-ATTR].
- [Recommendation] Forbid `java { disableAutoTargetJvm() }` in function modules; a code-review rule enforces it.
- Artifacts published **without** Gradle Module Metadata (POM only) carry no JVM attribute. For those, the `--release` compile check and tests on the platform version's JDK are the safety net. Contract item 6 (8.3) requires the platform plugins to publish Gradle Module Metadata, Gradle's default with `maven-publish`; confirm in Q1.

### 7.5 Toolchain provisioning: auto-provisioning versus pre-installed JDKs

| Option | Pros | Cons | Verdict |
|---|---|---|---|
| Pre-installed JDKs in CI images, `auto-download=false` | Deterministic, no network access at build time, vendor and patch version controlled by image owners | Images must carry both JDKs; developers need a setup step | **[Recommendation] Default now** |
| `foojay-resolver-convention` (1.0.0) | Zero setup | Downloads from public sources (Foojay Disco API), which is unacceptable for a regulated supply chain; no documented way to use an internal mirror [G-FOOJAY] | Not allowed in CI. Optional for developers only if Security approves. |
| Internal `JavaToolchainResolver` settings plugin that serves JDK archives from an Artifactory generic repository | Controlled auto-provisioning; also enables `updateDaemonJvm` download URLs | ~200 lines to build and own | **[Recommendation] Phase 2 deliverable** [G-TOOLCHAIN-PLUGINS] |

- [Verified] Gradle auto-detects installations from SDKMAN!, `JAVA_HOME` (since 9.0), OS locations and `org.gradle.java.installations.fromEnv` [G-TOOLCHAINS][G-REL-900].
- [Verified] Setting toolchain properties with `-P` is deprecated since 9.1, so use `-D` [G-UPG-9].
- **Requirement (N7):** until the internal resolver ships, every developer installs JDK 21 and JDK 25. Gradle finds SDKMAN!, `JAVA_HOME`, IntelliJ and OS installs, and `./gradlew javaToolchains` shows what it found. With one JDK missing, the build fails with "No matching toolchains found" on the first module of the other platform version; `./gradlew -p functions/jvm-v1 build` still builds one platform version alone. The resolver must be in place before phase 3 waves bring in developers who are not early adopters.
- [Recommendation] CI images export `JDK21_HOME` and `JDK25_HOME` and pin one vendor, for example Temurin. Both JDKs are LTS: vendors support 21 to at least Sept 2031 and 25 to at least Sept 2033 [ADOPTIUM][AZUL].

---

## 8. Version-specific plugin integration

### 8.1 How the right plugin is applied automatically

| Option | Boilerplate | Plugin isolation | Configuration cache / Isolated Projects | IDE clarity | Verdict |
|---|---|---|---|---|---|
| A. One line per module, `plugins { id("company.function.jvm-v1") }`, plus guards that reject a wrong or missing plugin | 1 line | **Full**: each platform version's plugin sits on a separate classpath | Safe | Explicit and navigable | **Chosen** |
| B. A settings plugin applies plugins by path, using `gradle.lifecycle.beforeProject { pluginManager.apply(...) }` | 0 lines | **Lost** (verified, B22): both platform versions' plugins must be on the settings classpath, which is the parent of every project's classloader, so conflicting versions collapse into one | Safe | Hidden ("where does this come from?") | Rejected: it breaks goal G2 (isolation) |
| C. Root `subprojects { if (path…) apply(…) }` | 0 lines | Lost, for the same reason | Breaks Isolated Projects; discouraged [G-BP-GENERAL] | Hidden | Rejected |
| D. Each module applies the platform plugin directly, plus copied glue | Many lines | Full | Depends on the glue | Explicit | Rejected: duplication |

- [Recommendation] Option A puts one line of code in each module, and that line is the module's declaration of its platform version. The `afterProject` guard makes forgetting it impossible.
- [Verified, B22] Option B was built with both convention plugins on the settings classpath and applied by path. Every module, jvm-v1 included, then loaded `gson-2.13.1.jar`, the jvm-v2 plugin's version. It also failed before that point, because the version catalogs are not yet available to a plugin applied in `beforeProject`.

### 8.2 Classpath isolation, proven

The two stand-in platform plugins deliberately depend on **different** versions of the same library, Gson 2.11.0 for jvm-v1 and 2.13.1 for jvm-v2, as two real platform plugins with conflicting dependencies would. One build prints:

```text
:functions:jvm-v1:module-a -> gson-2.11.0.jar
:functions:jvm-v1:module-b -> gson-2.11.0.jar
:functions:jvm-v2:module-c -> gson-2.13.1.jar
:functions:jvm-v2:module-d -> gson-2.13.1.jar
```

- [Verified, B3] Isolation holds because:
  1. each convention plugin is a separate project in `build-logic`, so it is a separate artifact with its own runtime classpath;
  2. modules of different platform versions are siblings, so no common parent project loads either plugin.
- **Rule:** never apply a platform version's plugin, or anything that depends on one, to the root project or to `:functions`. If you did, its classloader would become a parent of both platform versions.
- [Assumption] Official docs do not describe classloader isolation between sibling projects. Our evidence is empirical (B3). Re-run B3 on every Gradle upgrade; it is part of the platform's compatibility test suite.

### 8.3 Contract with the platform plugin owners

The platform plugins already own compilation settings, static analysis, publishing and Artifactory credentials, and this ADR leaves them as they are. [Recommendation] To work inside a monorepo, both plugins must also:

1. Target Java 17 or 21 bytecode, so they run on the daemon JVM.
2. Be configuration-cache compatible.
3. Not set `java.toolchain`, or set it to the same value; the convention sets it last.
4. Not use `allprojects`/`subprojects`.
5. Put **no version, timestamp or build number inside archives** (for example `Implementation-Version` in the manifest). Volatile content breaks reproducibility and the build cache; the version belongs in publication metadata only.
6. Publish Gradle Module Metadata (Gradle's default with `maven-publish`), so guard 4 in 7.4 also protects consumers of published artifacts.
7. **Keep building a fat jar from the runtime classpath.** The platform plugins already do this, and it is what bundles the `shared/` libraries, which the included build substitutes onto the runtime classpath. No change is needed; the pilot checks that each fat jar contains its shared classes. *Nice-to-have:* keep `monorepo.shared.*` out of the published POM and Gradle Module Metadata. [Verified, B15] The stand-in plugin's POM lists `monorepo.shared.common:common-lib` with no version. Nothing resolves the published POM today, so this is not a blocker (Q10).
8. Take `group` and `version` from the project. The convention sets `group` from `company.group` and `version` from the module's `gradle.properties`.

[Assumption] These are not yet confirmed with the owners; see open question Q1.

---

## 9. Version catalogs, platforms and version management

### 9.1 Facts that constrain the design

| Fact | Status |
|---|---|
| Multiple catalogs are supported. Each is created in `dependencyResolutionManagement.versionCatalogs`, and `from()` can be called **only once** per catalog, so two TOML files cannot be merged into one catalog | [Verified] [G-CATALOGS] |
| **Every catalog is visible to every project** in the build. A catalog cannot be scoped to some projects | [Verified] [G-CATALOGS] |
| A "Libs" suffix is advised to avoid clashes with extension names; it is not required | [Verified] [G-CATALOGS] |
| Included builds (`build-logic`) do not inherit catalogs. Re-declare them with `from(files("../gradle/…"))` | [Verified] for `buildSrc` [G-CATALOGS]; [Verified] works for `build-logic` in B1 |
| The `plugins {}` block of a precompiled script plugin cannot use catalog accessors. Use `VersionCatalogsExtension` | [Verified] [G-CATALOGS]; used in `PlatformVersion.kt` |
| Catalogs declare versions but do not influence resolution. Platforms do (`platform()` recommends, `enforcedPlatform()` forces) | [Verified] [G-PLATFORMS][G-CENTRAL-CAT-PLAT] |
| Catalogs can be published (`version-catalog` plugin) and imported with `from("group:artifact:version")` | [Verified] [G-CATALOG-PLUGIN] |
| Vert.x 3.9 has been end of life since 2022. 3.9.16 (May 2023) was a best-effort CVE release | [Verified] [VERTX-3916] |

### 9.2 Options evaluated

| Option | Fit for this platform (versions mostly differ: Vert.x 3.9.16 vs 5.x) | Main drawback |
|---|---|---|
| **One catalog per platform version** (the requested design) | Strong. Each platform version's library versions are owned, reviewed and bumped independently, and a JDK 21 module cannot pick up a JDK-25-only library version by "upgrading the shared entry". | All catalogs are visible to all projects, so a jvm-v1 module *could* write `jvmV2Libs.x`. Overlapping libraries are declared twice. |
| One shared catalog with version-suffixed aliases (`vertx-v1`, `vertx-v2`) | Weak. One file for two owners creates merge contention, and the aliases are noisy. | Nothing stops cross-use; ownership is blurred. |
| **Hybrid: catalogs per platform version + `shared` catalog + security-floor BOM per platform version** | Strongest. The requested design, plus enforcement of security floors across hundreds of repos. | One more artifact per platform version for the Platform team to publish. |
| Published central catalogs imported with `from("com.company:jvm-v1-catalog:…")` | Good for uniformity | Teams lose local control, and adding one library needs a central release. Overrides are possible but awkward. |

**[Recommendation] Hybrid.** The requested design is sound for this platform. Its two real drawbacks are handled as follows:

1. **Cross-version accessor use.** `scripts/catalog-lint.sh` fails CI if `functions/jvm-v1/**` or `shared/jvm-v1/**` references `jvmV2Libs`, or the reverse, and if `shared/common/**` references either platform catalog. Guards 4 to 6 in 7.4 catch most consequences anyway.
2. **Duplicated entries.** This is intentional: the same library on two platform versions is two decisions. Renovate updates both files in one PR when a security fix applies to both.

How the hybrid works:

- **`gradle/jvm-v1.versions.toml` and `gradle/jvm-v2.versions.toml`** hold every dependency version for their platform version, plus the version of its platform plugin. These are the same files `build-logic` reads, so **one file per platform version governs both dependencies and plugins**.
- **`gradle/shared.versions.toml`** holds only what `shared/common` needs, compiled at `--release 21`. `shared/jvm-v1` and `shared/jvm-v2` use the jvm-v1 and jvm-v2 catalogs instead. `shared/settings.gradle.kts` declares all three from the same files.
  - Rule: `shared/common` is JDK-only. Code that needs a framework goes into the area of its platform version.
  - **Overlap is the trap.** If a shared library and a platform version both use a library, Gradle's conflict resolution picks the *higher* version, and `platform()` only recommends a version; it does not stop the upgrade [G-PLATFORMS]. A jvm-v1 module could silently get a newer version from the shared catalog, so the jvm-v1 catalog would not be authoritative.
  - [Recommendation] Forbid libraries in `shared.versions.toml` that also appear in the jvm-v1 or jvm-v2 catalog, and extend `catalog-lint` to check it. Where overlap is unavoidable, the function module declares the version from its own catalog with `strictly`, which wins conflict resolution.
  - `shared/common` code is compiled for 21 but runs on 25 inside jvm-v2 functions. The `company.shared.common` convention therefore adds a `testOnJdk25` task (one per JDK of a consuming platform version) to `check`. [Verified, B16]: the same tests ran on JDK 21 and JDK 25.
- **Extra plugins in a module.** A team may apply any plugin and write its own tasks. The one rule: the plugin is declared in its platform version's catalog under `[plugins]` and applied with `alias(...)`, so versions stay central and bots can update them. `catalog-lint.sh` rejects an inline `id("…") version "…"` [Verified, B24]. Applying a catalog plugin with `alias(...)` is standard Gradle [G-CATALOGS]; the skeleton's catalogs have no `[plugins]` entry yet, so that path is not exercised here. A plugin that breaks the configuration cache fails that team's PR build, which is enough of a check.
- **Security-floor BOM per platform version, a phase 2 deliverable.** The Platform team publishes `com.company.platform:jvm-v1-platform` and `…jvm-v2-platform`. These are `java-platform` projects carrying **minimum (floor) versions** for CVE-relevant libraries. The convention plugin adds `implementation(platform(…))` automatically.
  - Floors use `platform()`, not `enforcedPlatform()`, which Gradle reserves for applications [G-PLATFORMS].
  - This lets Security raise a Netty floor across 6,000 modules with one release plus a Renovate bump.

### 9.3 Where every version lives

| Version | Lives in | Changed by |
|---|---|---|
| Gradle | `gradle/wrapper/gradle-wrapper.properties` (with SHA-256) | Platform-driven Renovate wave |
| Daemon JVM | `gradle/gradle-daemon-jvm.properties` | Platform |
| JDK per platform version | `jdk = "21"` / `"25"` in the jvm-v1 / jvm-v2 catalog | Platform (a decision per platform version, not per module) |
| Platform plugin | `jvm-v1`/`jvm-v2` catalog → `build-logic/conventions-jvm-vN/build.gradle.kts` | Renovate; owned by the plugin owners |
| Libraries | jvm-v1 / jvm-v2 catalog (functions and `shared/jvm-vN`) or shared catalog (`shared/common`); modules never write versions | Renovate / developers, reviewed by CODEOWNERS |
| Extra module plugins | `[plugins]` in the jvm-v1 / jvm-v2 catalog | Teams; Renovate |
| Security floors | Security-floor BOM per platform version (phase 2) | Security / Platform |
| Module version | `functions/<platform>/<module>/gradle.properties` | **Only** the release bot, when the owning team runs the release workflow |

---

## 10. Git tagging, versioning, branching and release strategy

### 10.1 Tag convention

| Convention | Example | Platform version visible | Module unambiguous | Name stable across a platform-version move | Precedent | Tooling fit |
|---|---|---|---|---|---|---|
| T1 `<platform>/<module>/v<semver>` | `jvm-v1/orders-api/v1.4.2` | In the name | Yes | No: the prefix changes at the MAJOR that moves the platform version, so lookups must glob `*/orders-api/v*` | Go modules use `<subdir>/vX.Y.Z` [GO-MOD] | Rulesets per platform prefix; a ref `a/b` and a ref `a/b/c` cannot coexist [GIT-REFFMT] |
| T2 `<module>/v<semver>` | `orders-api/v1.4.2` | Annotation only | Yes | Yes | Go | Same ref-hierarchy constraint as T1 |
| T3 `<module>-v<semver>` | `orders-api-v1.4.2` | No | No: a module named `api-v2` makes `api-v2-v1.0.0` ambiguous | Yes | release-please default [RP-MANIFEST] | Fine |
| **T4 `<module>@<semver>` (chosen)** | `orders-api@1.4.2` | Annotation only | **Yes**: `@` cannot appear in a module name | **Yes** | npm monorepo tools (Lerna/Changesets; [Assumption], format not confirmed from primary docs) | `@` is legal in a ref; `@{` and a lone `@` are not [GIT-REFFMT] |
| T5 Version carries the platform version, `1.4.2+jdk21` or `1.4.2-jdk21` | — | — | — | — | — | **Rejected.** SemVer ignores `+build` metadata for precedence, so `1.4.2+jdk21` and `1.4.2+jdk25` are equal. A pre-release suffix sorts *below* `1.4.2` [SEMVER]. |

**Decision: T4, `<module>@<MAJOR>.<MINOR>.<PATCH>`**, as annotated tags signed by the release bot. Only function modules are tagged; shared libraries are not released, so they have no tags. Reasons:

- **Stable name.** A module keeps the same tag stem for life. When `orders-api` moves from jvm-v1 to jvm-v2, `orders-api@1.9.3` is followed by `orders-api@2.0.0`, and one glob, `orders-api@*`, finds every release. T1 would change the prefix at the move.
- **Unambiguous.** Module names match `[a-z0-9-]+`, so `@` is a clean separator: `orders@*` never matches `orders-api@1.0.0`. T3 cannot promise that.
- **Flat.** There is no `/`, so git's ref-hierarchy constraint (T1, T2) never applies.
- **Familiar** from JavaScript monorepo tooling, and short in release notes and chat.

**Trade-off: the platform version is not in the tag name.** The original requirement asked for the platform version to be visible. With T4 it is recorded in the **tag annotation** (`platform=`, `jdk=`) and in the module's folder at the tagged commit, both immutable. Audits read it with one command: `git for-each-ref 'refs/tags/*@*' --format='%(refname:short) %(contents)'` prints every release tag with its annotation. [Recommendation] The release index (CHANGELOG and Artifactory properties) also records the platform version per release.

Tag annotation (machine-readable):

```text
module=orders-api
platform=jvm-v1
jdk=21
version=1.5.0
artifact=com.company.orders:orders-api:1.5.0
source-branch=main
release-type=minor
requested-by=<user who ran the release workflow>
```

Other tag namespaces, created only by bots: `migration/<module>/baseline` (17.2) and `legacy/<module>/<original-name>` for imported tags that are not SemVer, and for every tag of an imported shared library.

### 10.2 Single source of truth and ownership

| Item | Role | Owner |
|---|---|---|
| `functions/<platform>/<module>/gradle.properties` → `version=` | **The single source of truth**: the version of the last release on this branch | Written only by the release bot, when the owning team runs the release workflow |
| Signed annotated tag | Immutable *record* of a release, created from the source of truth | Release bot |
| Artifactory release repository | Immutable *copy* of the published bytes | CI release identity |

- [Recommendation] The release workflow keeps **no state of its own** (for example, no `.release-please-manifest.json` as a second truth); it derives everything from the version files and tags.
- [Recommendation] A required check, `version-guard`, fails any PR that changes a `version=` line, except the migration import PR (17.2 step 5). The release bot does not use PRs: it commits directly (10.4 step 4).
- [Verified, B1/B15] The convention plugin reads the version and rejects anything that is not `MAJOR.MINOR.PATCH`.
- Every build that is not a release (local, PR, branch) uses the `gradle.properties` version as is, which is the last released version. Such builds are never published: publishing runs only in a release-tag build, and only the CI release identity may deploy to the release repository (section 14).
- **Rule:** publishing happens only in a build of a release tag, and only when the tag's version equals `gradle.properties` at that commit (10.4).

### 10.3 Branching strategy

**Constraint from your policy:** `main` publishes MAJOR and MINOR releases. `maintenance/*` publishes PATCH releases.

In a monorepo with independent module versions, a repo-wide `maintenance/1.4.x` would be meaningless, so the branch name must carry the module.

| Option | Pattern | Example | Pros | Cons |
|---|---|---|---|---|
| **M1 (recommended)** | `maintenance/<module>/<MAJOR>.<MINOR>.x` | `maintenance/orders-api/1.4.x` | Short; module names are unique (enforced); stable when the module later changes platform version; maps 1:1 to a patch stream and to the tag stem `orders-api@1.4.*` | Platform version not visible in the branch name (it is in every tag annotation) |
| M2 | `maintenance/<platform>/<module>/<MAJOR>.<MINOR>.x` | `maintenance/jvm-v1/orders-api/1.4.x` | Platform version visible; rulesets per platform version | Longer; redundant with the annotation |
| M3 | `maintenance/<platform>/<YYYY.MM>` (train per platform version) | `maintenance/jvm-v1/2026.12` | Few branches | Breaks independent versioning; patches unrelated modules |
| M4 | Patch from `main` with a hotfix flag | — | No branches | **Violates policy** |

**[Recommendation] M1**, together with these rules:

- **Branch identification**
  - Name pattern: `^maintenance/[a-z0-9-]+/\d+\.\d+\.x$`.
  - Only the release bot creates maintenance branches, through a `cut-maintenance` workflow that takes the module and version.
  - The branch is always cut **from a release tag made in the monorepo** (for example `orders-api@1.4.2`), or from the module's **migration baseline** (17.2). An imported pre-migration tag points at the old single-module tree, which cannot build in the monorepo.
- **Platform currency:** a maintenance branch freezes the wrapper, `build-logic` and catalogs of its cut point. The release bot may forward-port `gradle/wrapper/**`, security floors in `gradle/*.toml` and `build-logic/**` onto active maintenance branches, and `maintenance-scope` allows those paths. The drift report lists maintenance branches on an unsupported Gradle version.
- **Release scope:** a maintenance branch releases **only its own module**. Commits touching other code are allowed, for example a fix in `shared/`, but release no other module.
- **Version rule:** on `maintenance/<m>/X.Y.x` the release workflow accepts only release type `patch`, giving `X.Y.(Z+1)`, and only for module `<m>`.
- **Main rule:** on `main` the team chooses `minor` or `major`; `patch` is rejected. PATCH releases from `main` are impossible by construction.
- **Feature branches:** `feature/<ticket>-…` or `fix/<ticket>-…`. They never publish; their CI runs with remote-cache read-only.
- **End of life:** a maintenance branch is locked by a ruleset, not deleted, when its release line reaches end of life. Tags stay.

**Branch protection with GitHub rulesets** [GH-RULESETS][GH-RULES-AVAIL]:

- [Verified] Organisation-level rulesets are available on **GitHub Team and Enterprise** (Team since 16 June 2025) [GH-ORG-RULESETS-TEAM]. One org ruleset governs every monorepo, which is the recommended mechanism at this scale.
- Patterns use fnmatch.

| Ruleset | Target | Rules |
|---|---|---|
| `protect-main` | branch `main` | PR required; CODEOWNERS review; required checks `build`, `version-guard` (10.2), `catalog-lint`; block force push and deletion; linear history. Bypass: the release bot, for its signed `version=` commits only |
| `protect-maintenance` | branch `maintenance/**` | Same as main. **Restrict creation** (bypass: release bot only). Required check `maintenance-scope` (changes touch only the branch's module or `shared/`) |
| `release-tags` | **all tags** | **Restrict creation, update and deletion** (bypass: release bot; migration bot during an import only) → tags are immutable. The bots only create `<module>@<semver>`, `migration/**` and `legacy/**` names |
| `migration-import` | branch `main`, during an import window | The migration bot may bypass *linear history* for the single `--allow-unrelated-histories` merge commit of an import PR |

- [Recommendation] Where releases are also created as GitHub Releases, enable **immutable releases** [GH-IMMUTABLE].
- [Assumption] Immutable-release GA status and plan availability need confirmation for your GitHub edition.

### 10.4 Release workflow

[Recommendation] A **company release workflow**: a small script wrapped as a reusable CI workflow, owned by Platform. The owning team starts it by hand (`workflow_dispatch`) on `main` or on a maintenance branch, with two inputs: the **module** and the **release type** (`major`, `minor` or `patch`). This matches how teams release today. Nothing is released automatically.

```text
Inputs: module m, release type t. Runs on the branch it was started on.
0. Policy: on main, t ∈ {major, minor}; on maintenance/<m'>/X.Y.x, t = patch and m = m'. Otherwise fail.
1. last(m) = highest SemVer among `git tag --merged HEAD -l '<m>@*'`; on maintenance/<m>/X.Y.x restrict to
   <m>@X.Y.*. Only ancestors of HEAD count, so <m>@2.0.0 on main is never the base for a 1.9.x patch.
   For a just-imported module with no monorepo release yet, the imported tags and migration/<m>/baseline count.
2. Check gradle.properties version == last(m), else fail (someone changed it by hand).
3. next = bump(last(m), t). Build and test: ./gradlew :functions:<platform>:<m>:build
4. The release bot commits `version=<next>` to the module's gradle.properties, plus a CHANGELOG entry from
   the PR titles since last(m), directly to the branch (signed; ruleset bypass for the bot only, 10.3).
5. The bot creates the signed annotated tag <m>@<next> at that commit (annotation as 10.1; platform version
   taken from the module's folder).
6. The tag push triggers the publish job:
     check tag version == gradle.properties at the tag
     ./gradlew :functions:<platform>:<m>:publish        (<platform> = folder at the tag)
   Re-runnable: Artifactory refuses redeploys to the release repo, so "already present with the same
   checksum" counts as success; a tag without an artifact is detected nightly and re-published.
```

- One release runs at a time per repository (a CI concurrency group), so two bot commits never race.
- To release several modules, the team runs the workflow once per module.
- Changes that are not released wait for the module's next release; that is the team's decision. Its main risk, a security bump that a team does not release, is R17.

Tools evaluated as the engine:

| Tool | Status (Dec 2026) | Fit | Gap |
|---|---|---|---|
| release-please (manifest mode) | v17.12.0, active [RP] | Per-path components, `extra-files`, configurable `tag-separator` [RP-SCHEMA]; versioning strategies include `always-bump-minor` and `always-bump-patch` [RP-CUSTOMIZING] | Built around release PRs that compute the bump from conventional commits; here the team chooses the release type. Its manifest file would be a second source of truth. |
| axion-release-plugin | v1.21.5, active [AXION] | Tag-derived versions, per-module prefix, `fallbackPrefixes` for migration, a `monorepo {}` block in code | Version comes from tags, not a file, which conflicts with 10.2. Monorepo mode is thinly documented. |
| JReleaser | v1.27.0 [JRELEASER] | Strong publishing and announcing | Per-module monorepo tagging not confirmed |
| semantic-release | v26, npm-centric; monorepo issue #193 still open [SEMREL] | Poor | — |

**[Recommendation]** Build the release workflow in-house, at about 150–300 lines. No evaluated tool combines a release type chosen by the team, a version kept in a file, the branch policy and the "last release reachable from HEAD" rule.

### 10.5 Hotfix and back-port flow

```mermaid
sequenceDiagram
  participant Dev
  participant main
  participant maint as maintenance/orders-api/1.4.x
  participant Bot as release bot
  Dev->>main: PR "Null check in orders-api" (merged)
  Dev->>Bot: release workflow on main: orders-api, minor
  Bot->>main: commit version=1.5.0, tag orders-api@1.5.0, publish
  Dev->>Bot: cut-maintenance orders-api 1.4 (from tag orders-api@1.4.2)
  Bot->>maint: create branch
  Dev->>maint: cherry-pick -x <fix sha> (PR, CODEOWNERS review)
  Dev->>Bot: release workflow on maint: orders-api, patch
  Bot->>maint: commit version=1.4.3, tag orders-api@1.4.3, publish
```

- Fix **forward first** (on `main`), then back-port with `git cherry-pick -x`, which records the original SHA for traceability.
- If the code on `main` has diverged too far, for example because the module has moved to jvm-v2, fix on the maintenance branch and forward-port.

### 10.6 Moving a module from jvm-v1 to jvm-v2

[Recommendation] Moving a module to another platform version is a **MAJOR** version, because the runtime contract changes.

1. `git mv functions/jvm-v1/orders-api functions/jvm-v2/orders-api`.
2. Change `id("company.function.jvm-v1")` to `id("company.function.jvm-v2")`, change `jvmV1Libs` to `jvmV2Libs`, and change any `monorepo.shared.jvm-v1:*` dependency to its `shared/jvm-v2` counterpart.
3. Fix the code for the new library versions, for example Vert.x 3 to 5.
4. The team runs the release workflow with type `major`: `2.0.0`, tagged `orders-api@2.0.0` with `platform=jvm-v2` in its annotation.

- The last jvm-v1 release, `orders-api@1.9.3`, stays patchable. Cut `maintenance/orders-api/1.9.x` from it. In that branch the module still lives under `functions/jvm-v1/`, so its patches are built with JDK 21 and their annotations say `platform=jvm-v1`.
- The tag stem does not change at the move, so the release workflow's lookup (`orders-api@*` among tags reachable from HEAD, 10.4 step 1) needs no special case.
- Maven coordinates do not change (`com.company.orders:orders-api`), because `group` comes from `company.group`, not from the path.

### 10.7 Worked examples

**Tag list for one monorepo:**

```text
$ git tag -l --sort=v:refname '*@*'
inventory-sync@0.9.0
inventory-sync@0.10.0
orders-api@1.4.0
orders-api@1.4.1          ← migrated from the old orders-api repo (was v1.4.1)
orders-api@1.4.2          ← migrated (last release before import)
orders-api@1.5.0
orders-api@1.9.3          ← last JDK 21 release (annotation: platform=jvm-v1)
orders-api@1.9.4          ← patch from maintenance/orders-api/1.9.x after the move (platform=jvm-v1)
orders-api@2.0.0          ← moved to JDK 25: MAJOR (platform=jvm-v2)
pricing-engine@1.0.0

$ git tag -l 'migration/*' 'legacy/*'
legacy/orders-api/release-2019-03 ← non-SemVer tag from the old repo, preserved
migration/orders-api/baseline     ← post-conversion commit; patch branches for imported versions are cut here (17.2)
```

There are no tags for shared libraries: they are not released.

**Example A: release of one module.** A developer merges a PR "Add bulk endpoint to orders-api", which touches only `functions/jvm-v1/orders-api/`.

1. CI on the PR: `./gradlew build`. Only orders-api tasks execute; everything else is up to date or comes from the cache.
2. The team runs the release workflow on `main`: module `orders-api`, type `minor`.
3. The workflow finds `last = orders-api@1.4.2`, checks `gradle.properties` says `1.4.2`, builds and tests the module, and the bot commits `version=1.5.0` with a CHANGELOG entry.
4. The bot tags that commit `orders-api@1.5.0`. The tag build checks that the tag version equals `gradle.properties`, then runs `./gradlew :functions:jvm-v1:orders-api:publish` and publishes `com.company.orders:orders-api:1.5.0`.

**Example B: a change to shared build logic (a catalog bump).** Platform bumps a library in `gradle/jvm-v1.versions.toml`. In the skeleton (B12) we changed Vert.x 3.9.16 to 3.9.15 to simulate this.

1. CI on the PR: `./gradlew build`.
   - [Verified, B12] The jvm-v1 `compileJava` tasks stayed **UP-TO-DATE**: same ABI, so compile avoidance applied. Only the jvm-v1 tests re-ran.
   - Every jvm-v2 task was untouched.
2. Nothing is released by the merge. Each team releases its affected jvm-v1 modules when it chooses, with type `minor` on `main`. A change in a `shared/` library reaches a function the same way: at that function's next release.

**Example C: a patch on a maintenance branch.**

1. `cut-maintenance orders-api 1.4` creates `maintenance/orders-api/1.4.x` from the tag `orders-api@1.4.2`.
2. The developer cherry-picks the fix in a PR to that branch.
3. The team runs the release workflow on that branch: module `orders-api`, type `patch`. It gives `1.4.3`. Type `minor`, or another module, is rejected.
4. The tag is `orders-api@1.4.3`.

---

## 11. Build, test and publishing workflows

| Workflow | Command | Notes |
|---|---|---|
| Full local build | `./gradlew build` | Configuration cache, parallel, build cache. A second run takes about 1 s (B9). |
| One module | `./gradlew :functions:jvm-v1:orders-api:build` | |
| Shared libraries | `./gradlew :shared:checkAll` or `./gradlew :shared:common:common-lib:check` | Tasks of the included build are addressed from the root build [G-COMP]. Root `./gradlew build` runs them too, because root `check` depends on `:shared:checkAll`. [Verified, B14/B16] To build everything a shared change affects, run the full `./gradlew build`; the cache keeps unaffected work cheap. |
| One platform version only | `./gradlew -p functions/jvm-v1 build` | Task-name selection across every jvm-v1 project. **Do not** write `:functions:jvm-v1:build`: the parent project has no `build` task, and Gradle silently abbreviation-matches it to `buildEnvironment`. [Verified] |
| Publish (CI only, from a tag build) | `./gradlew :functions:<platform>:<m>:publish` | The platform plugin's existing publish task. [Verified, B15] Coordinates `com.company.orders:<module>`. Shared libraries are never published; see below. |
| Isolated Projects trial | `./gradlew build -Dorg.gradle.isolated-projects=true` | Incubating; the skeleton passes (B9) |

**Tests** run on the platform version's toolchain automatically. Each `Test` task's `javaLauncher` follows `java.toolchain` [G-TOOLCHAINS]. The skeleton's tests assert `Runtime.version().feature()` equals 21 or 25 (B1).

**Publishing** stays with the platform plugins, which already publish to Artifactory. The monorepo decides only when it runs and with which version:

- Publishing runs only in a build of a release tag (10.4 step 6), with the CI release identity.
- The artifactId is the module name, which is unique by guard. The groupId is `company.group` in the root `gradle.properties` (Q4 covers the company policy for its value).
- Shared libraries are **not published** (out of scope). The platform plugin's fat jar contains them, because it is built from the runtime classpath (plugin contract item 7). [Verified, B15] The stand-in plugin's POM and module file still list `monorepo.shared.common:common-lib` without a version; removing that entry is a nice-to-have, because nothing resolves the published POM today (Q10).

---

## 12. CI/CD: affected modules, caching, toolchains

*Examples assume GitHub Actions.* [Assumption] The CI platform is not confirmed (Q2). The design depends only on Gradle and git.

### 12.1 Affected-module detection, in layers

| Layer | Mechanism | What it saves |
|---|---|---|
| 1. Gradle up-to-date checks and remote build cache | Always on. Unaffected modules' tasks are `UP-TO-DATE` or `FROM-CACHE` | Execution time. [Verified] B11: after `clean`, 13 tasks came from cache and 48 were up to date. B12: a catalog bump re-ran only the affected platform version's tests. |
| 2. Compile avoidance | Gradle recompiles dependents only when the ABI changes | Compile time. [Verified] B12 |
| 3. Path-scoped task selection (optional; consider above ~150 modules) | `git diff --name-only $BASE...HEAD` → map paths to projects. `shared/common/*` changes select every function, `shared/jvm-vN/*` changes only that platform version's functions; `gradle/*.toml` or `build-logic/*` changes select one platform version or both | Configuration time and cache-lookup overhead in very large repos |
| 4. Develocity Predictive Test Selection (optional, licensed) | Selects relevant tests from history | Test time [DV-PTS] |

- [Verified] Gradle has no built-in "affected modules" feature.
- Dropbox's AffectedModuleDetector was **archived in June 2026** [AMD]. Do not adopt it.
- [Recommendation] Layers 1 and 2 are the standard, because they are always correct. Layer 3 is an optimisation that Platform adds to the reusable workflow when telemetry shows configuration time above about 20% of PR build time. A wrong path map can skip needed work, whereas a cache hit is always correct.

### 12.2 Build cache: keeping it effective as modules grow

[Verified] The remote cache follows Gradle's guidance [G-CACHE][G-CACHE-USE]:

- **CI pushes** from trusted builds (`main`, `maintenance/**`).
- PR builds and developers **only pull**. Developer uploads are "not recommended".

```kotlin
// settings.gradle.kts (exact skeleton code; see Appendix A)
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
```

- [Verified, B18] With `GRADLE_CACHE_PUSH` unset, empty or `false`, the build made 0 PUTs to a local HTTP cache. With `true` it made 35. Test with exact equality: an *empty* environment variable still counts as "present".
- **[Recommendation] The real control is server-side.** `isPush` is decided by the client, so a PR that edits `settings.gradle.kts` could push. PR jobs therefore get a **read-only** cache credential. Only `push` jobs on protected branches (`main`, `maintenance/**`) get the write credential. Without this split, the remote cache is a cache-poisoning path into release builds (also in section 14).

Practices that keep the hit rate high as modules accumulate:

| Practice | Why it scales |
|---|---|
| **Small modules, small `shared/` libraries** | A change invalidates only its dependents. A "god" library in `shared/common` invalidates every function's tests on every change. Split shared code by concern, and keep it stable. |
| **Relocatable, reproducible tasks** | No absolute paths in inputs; `@PathSensitive(RELATIVE/NONE)` in custom tasks. [Verified] archives are reproducible by default (B11) [G-CACHE-CONCEPTS][G-CACHE-JAVA]. |
| **Same JDK distribution in CI and developer setups** | [Assumption] The toolchain's identity is part of `JavaCompile`'s cache key, so differing vendor or patch versions cause misses. Validate with `-Dorg.gradle.caching.debug=true` [G-CACHE-DEBUG]. |
| **No volatile inputs** | No timestamps, git SHAs or build numbers in jars. Stamp the version only in publication metadata. |
| **Configuration cache on, Isolated Projects when stable** | Configuration time grows with project count. A configuration-cache hit skips it entirely [G-CC]. Ephemeral CI runners start cold. Develocity Setup Cache can restore configuration-cache entries on CI [G-CC-ENABLE] (licensed). Isolated Projects parallelises configuration. |
| **Cache per domain, quota, eviction** | One Artifactory generic repository per domain or org unit, with a size quota and a cleanup policy (for example, entries unused for 14 days). Gradle's docs do not give a remote eviction policy, so this is [Recommendation]. Content-addressed keys mean sharing across repos is safe; separation limits the blast radius and makes cost visible. |
| **Measure** | Track cache hit rate, avoided tasks, configuration time and test time per repo (Build Scans/Develocity, or the `--scan`-free `build/reports` + a CI summary). Alert when task avoidance on PRs drops below 80%. |
| **Gradle User Home caching in CI** | `gradle/actions/setup-gradle@v6` with `cache-provider: basic` (MIT). [Verified] The default "enhanced caching" provider is proprietary and free only for public repos; for private repos it is in "Free Preview" [GH-ACTIONS-GRADLE]. Legal must review it before use. |

### 12.3 Toolchain provisioning in CI

- CI images carry Temurin (or the chosen vendor's) JDK 21 and JDK 25, and export `JDK21_HOME` and `JDK25_HOME`.
- `org.gradle.java.installations.auto-download=false` is committed.
- The daemon picks JDK 21 through its criteria file.

### 12.4 Reusable workflow (sketch, [Assumption] on CI vendor)

```yaml
# .github/workflows/ci.yml (illustrative; pin every action by commit SHA in the real template)
on:
  pull_request:
  push: { branches: [main, 'maintenance/**'] }
jobs:
  build:
    runs-on: company-jdk21-jdk25          # image with both JDKs
    steps:
      - uses: actions/checkout@<sha>      # v4
        with: { fetch-depth: 0, filter: 'blob:none' }   # full history + tags for the release workflow, blobs on demand
      - uses: gradle/actions/setup-gradle@<sha>         # v6; validates wrapper checksums on every run
        with: { cache-provider: basic, cache-read-only: ${{ github.event_name == 'pull_request' }} }
      - run: ./scripts/catalog-lint.sh
      - run: ./gradlew build
        env:
          GRADLE_REMOTE_CACHE_URL: https://artifactory.example.com/artifactory/gradle-cache-orders/
          GRADLE_CACHE_PUSH: ${{ github.event_name == 'push' && 'true' || 'false' }}
          GRADLE_CACHE_USER: ${{ github.event_name == 'push' && secrets.CACHE_RW_USER || secrets.CACHE_RO_USER }}
          GRADLE_CACHE_TOKEN: ${{ github.event_name == 'push' && secrets.CACHE_RW_TOKEN || secrets.CACHE_RO_TOKEN }}
```

```yaml
# .github/workflows/release.yml (illustrative): started by the owning team, 10.4
on:
  workflow_dispatch:
    inputs:
      module:       { required: true, type: string }
      release-type: { required: true, type: choice, options: [major, minor, patch] }
concurrency: { group: release, cancel-in-progress: false }   # one release at a time per repository
jobs:
  release:
    uses: company/release-workflow/.github/workflows/release.yml@<sha>   # policy check, version commit, tag
    with: { module: '${{ inputs.module }}', release-type: '${{ inputs.release-type }}' }
# A separate workflow on `push: tags: ['*@*']` runs the publish job (10.4 step 6).
```

[Verified] `setup-gradle` v4+ validates wrapper JARs on every run [GH-ACTIONS-GRADLE].

---

## 13. Scalability and performance at about 6,000 repositories

| Dimension | Mechanism |
|---|---|
| **Monorepo sizing** | [Recommendation] One monorepo per business domain, owned by one team to start (Q12). Soft limit of about 150 modules or about 40 regular contributors; split by domain past that. Gradle documents no project-count ceiling ([Assumption]). The limit comes from CI wall-time, CODEOWNERS clarity and configuration time. Measure in the pilot. |
| **Number of monorepos** | Estimated a few hundred, from about 6,000 function repositories plus the domains' shared-library repositories. Each is identical in shape, so every central tool works across all of them. |
| **Small domains** | A domain with two or three repositories gets the same layout as a large one. Uniformity is the point (G1), and the fixed cost (one settings file, one pipeline) is small. Domains are never merged to reach a minimum size. |
| **Gradle upgrades** | One company Gradle version. Platform validates a new release on the skeleton and its Appendix B suite, then Renovate opens wrapper PRs in waves (10% → 50% → 100%). Window: N-1 minor. |
| **Convention plugin upgrades** | Published plugins from phase 2. One version bump per repo, also by Renovate. |
| **Catalog and security floors** | Security-floor BOM per platform version (9.2): one release raises the floor everywhere. |
| **Central compliance** | Org-level rulesets (Team or Enterprise), the reusable CI workflow, `wrapper-validation`, and a nightly "drift report" that checks each monorepo against the template. |
| **Cache infrastructure** | Domain-partitioned remote cache repositories with quotas. CDN or replicated nodes if latency matters (Develocity build cache nodes are an option [G-CACHE]). |
| **Developer machine** | JDK 21 and 25 installed (N7); daemon 21; `vfs.watch` on by default [G-BUILD-ENV]; configuration cache. A warm build of the skeleton takes about 1 s. |

---

## 14. Security and supply chain

| Control | Implementation | Status |
|---|---|---|
| Wrapper integrity | `distributionSha256Sum` in `gradle-wrapper.properties` (generated with `--gradle-distribution-sha256-sum`). A mismatch fails the build | [Verified] [G-WRAPPER]; present in the skeleton |
| Wrapper distribution from inside the network | `distributionUrl` → Artifactory remote of `services.gradle.org` | [Verified] option [G-WRAPPER] |
| Wrapper JAR validation | `gradle/actions/wrapper-validation`, or built into `setup-gradle` v4+ | [Verified] [GH-ACTIONS-GRADLE] |
| Only central repositories | `RepositoriesMode.FAIL_ON_PROJECT_REPOS` in the root and `build-logic` | [Verified] [G-CENTRAL-REPOS]; in the skeleton |
| Dependency confusion | `exclusiveContent { forRepository { artifactory-internal }; filter { includeGroupByRegex("com\\.company.*") } }` | [Verified] API [G-REPO-FILTER]. `includeGroup` alone is "not exclusive". |
| Dependency verification | `gradle/verification-metadata.xml` with **sha256** for all configurations, including plugins and build-logic; PGP optional | [Verified] mechanism [G-DEP-VERIFY]. [Recommendation] Turn it on in **phase 2**, with the published plugins, once the dependency bot is confirmed to regenerate the metadata file on every bump; it is not a pilot criterion. sha256 first: PGP adds key-management burden, and a valid signature does not prove a trustworthy signer. |
| Dependency locking | **Not** adopted by default. Catalog versions are exact and platforms set floors; add locking only for modules with dynamic versions | [Recommendation] [G-LOCKING] |
| Artifactory credentials | Unchanged: handled by the platform plugins' existing publish logic | — |
| Who can publish | The release repository accepts deploys only from the release CI identity. Developers have read access only | [Recommendation] |
| Build-cache poisoning | Read-only cache credential for PR jobs and developers; write credential only for push builds on protected branches; push decided by exact `GRADLE_CACHE_PUSH == "true"` | [Verified] client side (B18); server-side split is [Recommendation] |
| Tag integrity | Signed annotated tags by the release bot; a tag ruleset restricts creation, update and deletion to the bot | [Verified] mechanisms [GIT-TAG][GH-RULESETS] |
| SBOM / provenance | [Recommendation] Add CycloneDX/SPDX generation and build provenance attestation to the release workflow. Out of scope here; Q7. | — |

---

## 15. Alternatives considered

Scores run from 1 (poor) to 5 (excellent). All options assume the same platform plugins.

| Criterion (weight) | **A. Domain build: functions multi-project build + `shared/` included build + `build-logic` plugins per platform version (chosen)** | B. Single build + `buildSrc` | C. Composite: one build per platform version + `shared` build, root aggregates | D. Separate repo per platform version per domain | E. Status quo: repo per module |
|---|---|---|---|---|---|
| Build performance (15%) | 5 | 3: any `buildSrc` change invalidates everything [G-BP-STRUCT] | 4 | 4 | 3: no cross-module cache reuse, per-repo overhead |
| Configuration-cache compatibility (10%) | 5 (verified) | 5 | 4: more moving parts across builds | 5 | 4 |
| IDE experience (10%) | 5: one import | 5 | 3: composite import works, but navigation and run configs are heavier | 3: two windows | 2: many windows |
| CI cost (15%) | 5: one pipeline, shared cache | 4 | 4 | 3: two pipelines per domain | 2: 6,000+ pipelines |
| JDK and plugin isolation (15%) | 4: proven (B3, B5–B8); catalogs visible to all | 3: one classpath for all build logic | **5**: separate settings, so catalogs are scoped too | **5** | 5 |
| Version-management overhead (10%) | 4 | 4 | 3: repositories, cache and catalogs re-declared in each build's settings | 2 | 1 |
| Migration effort (10%) | 4 | 4 | 3 | 3 | 5: none |
| Governance at scale (15%) | 5: one shape | 4 | 3 | 3 | 1 |
| **Weighted score** | **4.65** | 3.90 | 3.70 | 3.55 | 2.85 |

**Sensitivity.** [Recommendation] If "JDK and plugin isolation" is weighted 25% (taking 5% each from IDE and migration effort), the totals become A 4.60, B 3.75, C 3.90, D 3.75, E 3.00. A still leads; C moves to second. Scores are the authors' judgement, informed by the evidence cited in each cell. Option E's build performance could fairly be argued at 4 (tiny single builds); that does not change the ranking.

Option A already uses an included build for `shared/`, because shared code is not published. Its scores include that cost: one extra settings file that re-declares repositories and catalogs. Option C goes further and makes each platform version its own build too.

**C. Composite build: the closest alternative.**

- *Pros:*
  - Catalogs can be truly scoped per platform version.
  - A build failure in one platform version cannot block configuring the other.
- *Cons:*
  - Three settings files that drift.
  - Repositories and cache configuration are duplicated, because included builds do not share configuration [G-COMP].
  - Root-level aggregate tasks must be wired by hand.
  - IDE ergonomics are weaker.
- *Revisit if* catalog misuse across platform versions becomes a real incident class despite the lint.

**D. Separate repos per platform version.**

- *Pros:* the strongest isolation.
- *Cons:*
  - Moving a module from jvm-v1 to jvm-v2 becomes a cross-repo move with history surgery.
  - Shared code would have to be published, which is out of scope.
  - It doubles governance overhead.

**Hosting shared build logic, scored on the same criteria (1–5):**

| Criterion (weight) | `buildSrc` | In-repo `build-logic` (template copy) | **Published convention plugins + thin in-repo `build-logic`** | Git submodule of build logic |
|---|---|---|---|---|
| Build performance (15%) | 2: any change invalidates the whole build [G-BP-STRUCT] | 4 | 5: pre-built jars, nothing to compile | 4 |
| Configuration-cache compatibility (10%) | 5 | 5 | 5 | 5 |
| IDE experience (10%) | 5 | 5 | 4: sources via the published sources jar | 2: submodule friction |
| CI cost (15%) | 3 | 4 | 5 | 3: extra checkout and sync |
| JDK and plugin isolation (15%) | 2: one classpath | 5: one project per platform version (B3) | 5: same structure | 5 |
| Version-management overhead (10%) | 3 | 3: copies drift | 5: one version bump | 3: hidden pin |
| Migration effort (10%) | 4 | 5 | 3: needs a publishing pipeline | 3 |
| Governance at scale (15%) | 1 | 2: hundreds of diverging copies | 5 | 3 |
| **Weighted** | **2.90** | **4.05** | **4.70** | **3.55** |

Decision: in-repo `build-logic` for the pilot, phase 1 (fast iteration); published convention plugins from phase 2, before the phase 3 waves.

---

## 16. Risks, trade-offs and mitigations

| # | Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|---|
| R1 | A jvm-v1 module uses a `jvmV2Libs` accessor (all catalogs are visible) | Medium | Medium | CI catalog lint; JVM attribute (B8) and `--release` (B6) catch the consequences |
| R2 | Platform plugins are not configuration-cache compatible, or are compiled for Java 25 | Medium | High | Plugin contract (8.3); pilot gate; stand-ins prove the integration pattern |
| R3 | Incubating APIs change (`gradle.lifecycle`, Isolated Projects) | Medium | Low | Isolated Projects stays optional; the `afterProject` guard is ~10 lines and replaceable; the Appendix B suite runs on every Gradle upgrade |
| R4 | Sibling-classloader isolation changes in a future Gradle | Low | High | Test B3 in Platform's upgrade suite. Fallback: the composite variant (C) for platform versions whose plugins conflict. |
| R5 | A large `shared/common` library destroys cache efficiency | High | Medium | Keep `shared/` small and split by concern; put platform-specific code in `shared/jvm-vN`, which invalidates only one platform version; cache telemetry alerts |
| R6 | History import makes repos huge (binaries, LFS) | Medium | Medium | Size gate in the migration tool; single-commit import option for repos over 1 GB (17.2) |
| R7 | Old SHAs referenced by provenance or SBOM break after rewrite | High | Low | Keep the old repo archived and read-only; record the old→new SHA map in the migration report; the tag annotation keeps `migrated-from=` |
| R8 | Release workflow becomes a bottleneck or single point of failure | Medium | High | Stateless, idempotent, re-runnable; a manual break-glass runbook with a two-person rule |
| R9 | Vert.x 3.9 is EOL, with CVE exposure on jvm-v1 | High | High | Not caused by this ADR, but the jvm-v1 catalog and security-floor BOM make the CVE floor and eventual migration (10.6) tractable. Track jvm-v1 retirement. |
| R10 | Rulesets drift across hundreds of repos | Low | Medium | Organisation rulesets (Team and Enterprise) [GH-ORG-RULESETS-TEAM]; drift report |
| R11 | Transient Kotlin DSL compilation failure on first-ever configuration of nested included builds (seen once in B2; passed on retry) | Low | Low | Retry once in CI; report upstream if reproducible |
| R12 | Maintenance branches freeze an old wrapper or plugins (missing security fixes) | Medium | High | Bot forward-ports platform files (10.3); drift report |
| R13 | Remote cache poisoning from PR builds | Low | High | Read-only PR credential; exact-match push flag (12.2) |
| R14 | Published function POM references the unpublished `monorepo.shared.*` libraries (seen in B15 with the stand-in plugin) | High | Low | The fat jar already bundles them, and nothing resolves the POM today; pilot check of the fat jar; plugin fix is a nice-to-have (Q10) |
| R15 | Shared-library tests skipped because a root build does not run included-build tasks by itself | Low | Medium | Root `check` depends on `:shared:checkAll` (verified, B16); CI runs `./gradlew build` |
| R16 | A developer has only one of the two JDKs and cannot build | Medium | Low | Requirement N7 and the README setup step; `-p functions/jvm-vN` builds one platform version; internal toolchain resolver before phase 3 |
| R17 | A security bump in a catalog or security-floor BOM is merged but not released, because releases are manual | Medium | High | Teams own their releases; Security tracks exposure through its scanners |

---

## 17. Migration and adoption plan

### 17.1 Phases

| Phase | Scope | Deliverables | Exit criteria |
|---|---|---|---|
| **0. Foundations** (6–8 weeks) | Platform team | Template repo (this skeleton); stand-ins replaced by the real platform plugins; migration tool; release workflow v0; rulesets; CI images with JDK 21 and 25; remote cache repositories | Appendix B suite green with the real plugins; one dry-run migration of 10 repos |
| **1. Pilot** (6 weeks) | 2 domains: one mostly jvm-v1, one with jvm-v2; about 20–40 source repos including their shared libraries | Two production domain monorepos | Every module released at least once from the monorepo; each fat jar contains its shared libraries; one maintenance patch released; one platform-version move (v1→v2) done; PR task avoidance ≥ 80%; no Sev-2 incidents |
| **2. Early adopters** (1 quarter) | About 10% of domains | Published convention plugins and settings plugin; security-floor BOMs per platform version; internal toolchain resolver; dependency verification; drift report | Template drift report clean; median PR time ≤ the old per-repo median. All phase 2 deliverables in place: they are the entry criteria for phase 3 |
| **3. Waves** (2–4 quarters) | Remaining domains | Self-service migration | Wave defect rate below threshold; per-wave go/no-go |
| **4. Decommission** | Old repos | Archive; README pointer; redirect notes | Every old repository archived 30 days after its wave (17.3) |

### 17.2 Per-repository migration procedure (automated by the migration tool)

```bash
# 0) Freeze: lock the old repo's main and maintenance branches (ruleset). Preconditions, checked by the tool:
#    main == last release tag (release or revert pending work first), so the migration baseline equals a
#    released version; and every OLDER maintained version has reached end of life or been ported (see below).
# 1) Fresh mirror clone (git-filter-repo requires a fresh clone)
git clone --mirror git@github.com:company/orders-api.git && cd orders-api.git
# 2) Move everything under the module folder and park all tags in a temporary namespace
git filter-repo \
  --to-subdirectory-filter functions/jvm-v1/orders-api \
  --tag-rename '':'import/orders-api/'          # v1.4.1 → import/orders-api/v1.4.1
# 3) Normalise (plain git, by the tool): import/orders-api/v1.4.1 or …/1.4.1 → orders-api@1.4.1;
#    any other tag → legacy/orders-api/<orig>; then delete import/**.
#    Old maintenance/* branches are NOT imported: the latest patch line is re-cut from
#    migration/orders-api/baseline after step 7.
# 4) In the monorepo, on a migration branch:
git remote add orders-api ../orders-api.git && git fetch orders-api --tags
git merge --allow-unrelated-histories orders-api/main -m "Import orders-api with history"
# 5) Convert the build: delete the module's settings.gradle(.kts), wrapper and gradle/ dir;
#    replace build.gradle(.kts) with plugins { id("company.function.jvm-v1") } + dependencies
#    mapped to jvmV1Libs aliases; write gradle.properties version=<last released version>.
# 6) Verify: ./gradlew :functions:jvm-v1:orders-api:build
#    and compare the jar's content with the last released artifact (expected: same classes).
# 7) After the import PR merges: the migration bot creates the annotated tag
#    migration/orders-api/baseline at the merge commit with version=<last release>. Patch branches
#    for the imported version are cut from it, because imported tags point at the old single-module
#    tree, which cannot build in the monorepo.
```

**Pre-migration patch lines.** Imported tags and branches point at the old single-module tree, which has no monorepo settings and cannot build here.
- The patch line of the **latest** release is cut from `migration/<module>/baseline` (identical code, monorepo build).
- **Older** maintained versions (for example `1.2.x` while `main` is on `1.4`) must reach end of life, or be ported onto the monorepo build by hand, **before** the module migrates. The migration tool refuses to start otherwise. The old repository is archived after migration (17.3) and can no longer publish, so no patch can come from it.

- [Verified] `--to-subdirectory-filter` and `--tag-rename old:new` (with an empty `old`) exist as described [FILTER-REPO].
- [Verified] `git merge --allow-unrelated-histories` [GIT-MERGE].
- Old branches are not imported (step 3), so no branch renaming is needed.

**What happens to existing tags:**

| Old tag | New tag | Rationale |
|---|---|---|
| `v1.4.1` (SemVer) | `orders-api@1.4.1` | Continuity of the version history; the next release continues from the highest imported version |
| `1.4.1` (no `v`) | `orders-api@1.4.1` | Normalised |
| `release-2019-03`, `rc-…` | `legacy/orders-api/release-2019-03` | Preserved but outside the release namespace |
| Old repository tags | Unchanged in the archived repo | Provenance: old SHAs stay resolvable there |

- T4 tag names carry no platform version, so imported tags need no platform-version decision. The tool re-creates each imported tag as an annotated tag with `migrated-from=<repo>@<old-sha>` and **no** `platform=` entry, because the historical JDK is not known reliably. If audit requires it, the tool can add the JDK found in the old build file (Q5).
- The new tags point to **rewritten** commits, so their SHAs differ. The migration tool writes an `old-sha → new-sha` map into `migration/<module>.json`.

**History options:**

| Option | When |
|---|---|
| Full history via filter-repo (default) | Normal repos |
| Single-commit import, with the old repo archived as the history | Repos over 1 GB, LFS-heavy, or with secrets in history that need a separate purge |
| `git subtree add` | Not recommended: same result as filter-repo, with less tag control |

**Shared-library repositories.** Migrate a domain's shared libraries **before** the functions that use them.

1. Choose the area: `shared/common` if the library needs only the JDK; otherwise `shared/jvm-v1` or `shared/jvm-v2`, by the platform version of the functions that use it. A library used by both platform versions that depends on a framework is split into one copy per area.
2. Import each library repository into `shared/<area>/<lib>` with the same steps, using `--to-subdirectory-filter shared/<area>/<lib>`. Its old tags become `legacy/<lib>/<orig>`, because shared libraries are not released from the monorepo.
3. Replace the library's build with `plugins { id("company.shared.<area>") }` and its dependencies, mapped to the area's catalog. Delete its `version`.
4. As each function is imported, replace its dependency `com.company:<lib>:<version>` with `monorepo.shared.<area>:<lib>`. The function now builds against the library's source on `main`. If it relied on an older library version, fix it in the import PR.
5. Versions already published to Artifactory stay there for consumers that have not migrated. The old library repository is archived 30 days after the wave of its last consumer in the domain (17.3), once no consumer outside the monorepo needs new versions of it.
6. A library that **other domains** also use stays in its own repository and keeps publishing; the monorepo consumes it like any external dependency (Q11).

### 17.3 Rollback

- For **30 days after the module's migration wave**, the old repository is **locked, not archived**. Its rulesets block pushes; they do not make it read-only.
- Rollback for a module within that window:
  1. Unlock the old repo.
  2. Cherry-pick any monorepo commits for that module, using the SHA map.
  3. Re-enable the old pipeline.
  4. Continue the version from the last monorepo tag.
- After the window, the old repository is archived and can no longer publish. A rollback after that is a manual reverse migration.
- Artifactory coordinates are unchanged by the migration, so consumers are unaffected.
- Archiving makes a repository read-only, and **does not redirect** [GH-ARCHIVE]. Each old README gets a pointer to the new location.

---

## 18. Consequences

**Positive**

- One build shape for the whole company. Tooling, docs and support are written once.
- Mixing JDK 21 and 25 fails the build with clear errors (six guards, all tested).
- CI cost tracks the change.
- Teams keep control of their releases: which module, when, and which release type.
- Teams can move modules from JDK 21 to 25 one at a time, while patch streams for JDK 21 continue.
- Security floors and Gradle upgrades can be rolled out centrally.
- A library or platform plugin bump is one change per domain, and a shared-library change is tested against every consumer before it merges.

**Negative**

- A new Platform-owned layer: convention plugins, release workflow, migration tool, CI images. Estimate 2–3 FTE in phases 0–1 and 1 FTE ongoing [Assumption].
- Module names must be unique within a monorepo, and some will need renaming during migration.
- Every catalog is technically visible everywhere, so a lint is needed.
- Rewritten history changes commit SHAs, so a mapping file is needed for old provenance.
- More branches: one per maintained module and minor version.
- `shared/settings.gradle.kts` repeats the repository and catalog declarations of the root settings (included builds share no configuration).
- Shared libraries cannot be consumed outside the domain without a separate decision (Q11).
- Framework-dependent shared code exists once per platform version (`shared/jvm-v1`, `shared/jvm-v2`).
- Developers must install two JDKs until the internal toolchain resolver ships (N7).
- A security fix reaches production only when each team releases its module (R17).
- The platform version is not in the tag name; audits read it from the tag annotation.

**Neutral**

- Platform plugins stay as they are; we add a contract (8.3).
- Gradle 10 will make the configuration cache the default; we already run with it.

---

## 19. Open questions

| # | Question | Default assumed here | Owner |
|---|---|---|---|
| Q1 | Do the existing jvm-v1/jvm-v2 plugins meet the contract in 8.3 (bytecode level, configuration cache, toolchain, reproducible archives, Gradle Module Metadata, fat jar from the runtime classpath)? | Yes, or fixable within phase 0 | Plugin owners |
| Q2 | CI platform and runners (GitHub Actions? Jenkins?) | GitHub Actions, self-hosted images | CI platform |
| Q3 | GitHub plan (org rulesets need Team or Enterprise) and availability of immutable releases | Team or Enterprise | Dev productivity |
| Q4 | Maven `groupId` policy per domain, and whether artifactIds must stay identical to the old repos | Same coordinates as today | Architecture |
| Q5 | Do audit rules require the historical JDK on imported tags? | No (imported tags carry `migrated-from=` only) | Compliance |
| Q6 | Develocity licence (Build Scans, Predictive Test Selection, Setup Cache for configuration cache)? | No; open-source features only | Platform |
| Q7 | SBOM and provenance requirements for published functions | Out of scope; follow-up ADR | Security |
| Q8 | JDK vendor for CI images (Temurin, Zulu, Corretto…) | Temurin | Platform |
| Q9 | Deployment target runtime for JDK 25 functions | If AWS Lambda: `java25` is a managed runtime since Nov 2025 [AWS-JAVA25]. AWS currently forecasts deprecation of both `java21` and `java25` for 30 Jun 2029, "subject to change" [AWS-RUNTIMES] | Runtime platform |
| Q10 | Can the platform plugins keep `monorepo.shared.*` out of the published POM and module metadata (contract item 7)? | Nice-to-have: the fat jar already bundles the libraries, and nothing resolves the published POM | Plugin owners |
| Q11 | Which shared libraries are used by more than one domain? Those stay in their own repositories and keep publishing, outside this ADR | Few; inventory in phase 0 | Architecture |
| Q12 | Domains that several teams share: code owners per module, and who may release which module | Parked. One team per domain to start | Architecture |
| Q13 | Should the release fingerprint be adopted, and for what? Design and code in [docs/proposals/release-fingerprint.md](../proposals/release-fingerprint.md) | Parked, under review | Platform |

---

## 20. References

Gradle documentation (docs.gradle.org/current unless a version is shown) and other primary sources. All were accessed on 2026-12-14.

| Key | Source |
|---|---|
| G-REL-994 | Gradle 9.9.4 release notes: https://docs.gradle.org/current/release-notes.html ; releases list: https://gradle.org/releases/ |
| G-COMPAT | Compatibility matrix: https://docs.gradle.org/current/userguide/compatibility.html |
| G-REL-910 | Gradle 9.1.0 release notes (Java 25): https://docs.gradle.org/9.1.0/release-notes.html |
| G-REL-900 | Gradle 9.0.0 release notes: https://docs.gradle.org/9.0.0/release-notes.html |
| G-REL-88 | Gradle 8.8 release notes (daemon JVM criteria): https://docs.gradle.org/8.8/release-notes.html |
| G-REL-813 | Gradle 8.13 release notes (daemon JVM auto-provisioning): https://docs.gradle.org/8.13/release-notes.html |
| G-REL-920 | Gradle 9.2.0 release notes ("Daemon toolchain is now stable"): https://docs.gradle.org/9.2.0/release-notes.html |
| G-JAVADOC-GRADLE | `Gradle.getLifecycle()` (@Incubating, since 8.8): https://docs.gradle.org/current/javadoc/org/gradle/api/invocation/Gradle.html |
| G-UPG-9 | Upgrading within Gradle 9.x: https://docs.gradle.org/current/userguide/upgrading_version_9.html |
| G-TOOLCHAINS | Toolchains for JVM projects: https://docs.gradle.org/current/userguide/toolchains.html |
| G-TOOLCHAIN-PLUGINS | Toolchain resolver plugins: https://docs.gradle.org/current/userguide/toolchain_plugins.html |
| G-DAEMON | Gradle daemon (daemon JVM criteria): https://docs.gradle.org/current/userguide/gradle_daemon.html |
| G-FOOJAY | foojay-resolver: https://github.com/gradle/foojay-toolchains ; https://plugins.gradle.org/plugin/org.gradle.toolchains.foojay-resolver-convention |
| G-JAVA-PLUGIN | Java plugin: https://docs.gradle.org/current/userguide/java_plugin.html |
| G-BUILD-JAVA | Building Java projects: https://docs.gradle.org/current/userguide/building_java_projects.html |
| G-VARIANT-ATTR | Variant attributes: https://docs.gradle.org/current/userguide/variant_attributes.html ; variant-aware resolution: https://docs.gradle.org/current/userguide/variant_aware_resolution.html |
| G-CATALOGS | Version catalogs: https://docs.gradle.org/current/userguide/version_catalogs.html |
| G-CATALOG-PLUGIN | Version catalog plugin: https://docs.gradle.org/current/userguide/version_catalog_plugin.html |
| G-PLATFORMS | Platforms: https://docs.gradle.org/current/userguide/platforms.html |
| G-CENTRAL-CAT-PLAT | Centralizing with catalogs and platforms: https://docs.gradle.org/current/userguide/centralizing_catalog_platform.html |
| G-BP-STRUCT | Best practices: structuring builds: https://docs.gradle.org/current/userguide/best_practices_structuring_builds.html |
| G-BP-GENERAL | Best practices: general: https://docs.gradle.org/current/userguide/best_practices_general.html |
| G-ORG | Organizing Gradle projects: https://docs.gradle.org/current/userguide/organizing_gradle_projects.html |
| G-COMP | Composite builds: https://docs.gradle.org/current/userguide/composite_builds.html |
| G-IP | Isolated Projects: https://docs.gradle.org/current/userguide/isolated_projects.html |
| G-CC / G-CC-ENABLE | Configuration cache: https://docs.gradle.org/current/userguide/configuration_cache.html ; https://docs.gradle.org/current/userguide/configuration_cache_enabling.html |
| G-BUILD-ENV | Build environment properties: https://docs.gradle.org/current/userguide/build_environment.html |
| G-CACHE | Build cache: https://docs.gradle.org/current/userguide/build_cache.html |
| G-CACHE-USE | Build cache use cases: https://docs.gradle.org/current/userguide/build_cache_use_cases.html |
| G-CACHE-CONCEPTS | Build cache concepts: https://docs.gradle.org/current/userguide/build_cache_concepts.html |
| G-CACHE-JAVA | Caching Java projects: https://docs.gradle.org/current/userguide/caching_java_projects.html |
| G-CACHE-DEBUG | Debugging cache misses: https://docs.gradle.org/current/userguide/build_cache_debugging.html ; https://docs.gradle.org/current/userguide/common_caching_problems.html |
| G-WRAPPER | Gradle wrapper: https://docs.gradle.org/current/userguide/gradle_wrapper.html |
| G-CENTRAL-REPOS | Centralizing repositories: https://docs.gradle.org/current/userguide/centralizing_repositories.html |
| G-REPO-FILTER | Filtering repository content: https://docs.gradle.org/current/userguide/filtering_repository_content.html |
| G-DEP-VERIFY | Dependency verification: https://docs.gradle.org/current/userguide/dependency_verification.html ; https://docs.gradle.org/current/userguide/securing_dependencies.html |
| G-LOCKING | Dependency locking: https://docs.gradle.org/current/userguide/dependency_locking.html |
| VERTX-3916 | Vert.x 3.9.16 announcement: https://vertx.io/blog/eclipse-vert-x-3-9-16/ ; https://vertx.io/ |
| ADOPTIUM / AZUL | https://adoptium.net/support/ ; https://www.azul.com/products/azul-support-roadmap/ |
| AWS-RUNTIMES | AWS Lambda runtimes: https://docs.aws.amazon.com/lambda/latest/dg/lambda-runtimes.html |
| AWS-JAVA25 | AWS What's New, "AWS Lambda now supports Java 25" (14 Nov 2025): https://aws.amazon.com/about-aws/whats-new/2025/11/aws-lambda-java-25/ |
| GIT-REFFMT / GIT-TAG / GIT-MERGE | https://git-scm.com/docs/git-check-ref-format ; https://git-scm.com/docs/git-tag ; https://git-scm.com/docs/git-merge |
| FILTER-REPO | https://github.com/newren/git-filter-repo/blob/main/Documentation/git-filter-repo.txt |
| SEMVER | https://semver.org/ |
| GO-MOD | Go modules reference: https://go.dev/ref/mod |
| RP / RP-MANIFEST / RP-SCHEMA | https://github.com/googleapis/release-please ; https://github.com/googleapis/release-please/blob/main/docs/manifest-releaser.md ; https://github.com/googleapis/release-please/blob/main/schemas/config.json |
| AXION | https://github.com/allegro/axion-release-plugin ; https://github.com/allegro/axion-release-plugin/blob/main/docs/configuration/version.md |
| JRELEASER | https://jreleaser.org/guide/latest/index.html |
| SEMREL | https://github.com/semantic-release/semantic-release/issues/193 |
| GH-RULESETS / GH-RULES-AVAIL | https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/about-rulesets ; https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets |
| GH-ORG-RULESETS-TEAM | GitHub changelog, 16 Jun 2025, "Organization rulesets now available for GitHub Team plans": https://github.blog/changelog/2025-06-16-organization-rulesets-now-available-for-github-team-plans/ |
| RP-CUSTOMIZING | release-please versioning strategies: https://github.com/googleapis/release-please/blob/main/docs/customizing.md |
| GH-IMMUTABLE | https://docs.github.com/en/code-security/concepts/supply-chain-security/immutable-releases |
| GH-ARCHIVE | https://docs.github.com/en/repositories/archiving-a-github-repository/archiving-repositories |
| GH-ACTIONS-GRADLE | https://github.com/gradle/actions |
| DV-PTS | Develocity Predictive Test Selection: https://docs.develocity.ai/2026.2/using-develocity/predictive-test-selection/ |
| AMD | Dropbox AffectedModuleDetector (archived): https://github.com/dropbox/AffectedModuleDetector |

---

## Appendix A: Complete build files of the reference skeleton

These are the exact files from this repository that were verified in Appendix B (Java sources and tests are not listed). The `platform-plugins-stub/` build in the repository stands in for the two existing platform plugins and is not part of the standard, so it is not listed. In production, delete it and the `includeBuild("../platform-plugins-stub")` line; the catalog coordinates then resolve from Artifactory.

### `settings.gradle.kts`

```kotlin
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
```

### `build.gradle.kts`

```kotlin
// build.gradle.kts (root) — no shared logic: no allprojects {} / subprojects {}.
// Conventions live in build-logic plugins, which keeps the build Configuration-Cache and
// Isolated-Projects compatible. The only task wiring here: `./gradlew build` (or `check`)
// at the root also verifies the shared/ included build, which a root build does not do by itself.
plugins { base }

tasks.named("check") {
    dependsOn(gradle.includedBuild("shared").task(":checkAll"))
}
```

### `gradle.properties`

```properties
# --- Performance (section 12/13) -------------------------------------------
org.gradle.caching=true
org.gradle.configuration-cache=true
org.gradle.parallel=true
org.gradle.jvmargs=-Xmx3g -XX:+UseParallelGC -Dfile.encoding=UTF-8

# --- Toolchains (section 7) -------------------------------------------------
# Never download JDKs implicitly; CI images and developer machines provide 21 and 25.
# Gradle auto-detects SDKMAN!, asdf, IntelliJ, JAVA_HOME and OS installs.
# Use -D (not -P) on the command line: -P for toolchain properties is deprecated since 9.1.
org.gradle.java.installations.auto-download=false
# CI images expose JDK21_HOME / JDK25_HOME:
org.gradle.java.installations.fromEnv=JDK21_HOME,JDK25_HOME

# --- Coordinates (section 11) -----------------------------------------------
# groupId for every module in this monorepo; artifactId = module folder name (unique by guard).
company.group=com.company.orders
```

### `gradle/wrapper/gradle-wrapper.properties`

```properties
distributionBase=GRADLE_USER_HOME
distributionPath=wrapper/dists
distributionSha256Sum=b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b
distributionUrl=https\://services.gradle.org/distributions/gradle-9.9.4-bin.zip
networkTimeout=10000
retries=0
retryBackOffMs=500
validateDistributionUrl=true
zipStoreBase=GRADLE_USER_HOME
zipStorePath=wrapper/dists
```

### `gradle/gradle-daemon-jvm.properties`

```properties
# Daemon JVM criteria (stable since Gradle 9.2). The daemon runs Gradle and plugins;
# it does NOT compile or test modules — toolchains do that (21 for jvm-v1, 25 for jvm-v2).
# No toolchainUrl.* entries: CI images pre-install the JDK. Generate URLs with
# `./gradlew updateDaemonJvm --jvm-version=21` once an internal toolchain resolver exists (section 7.5).
toolchainVersion=21
```

### `gradle/jvm-v1.versions.toml`

```toml
# Platform version jvm-v1 (JDK 21). Owned by: platform-build team + domain owners (CODEOWNERS).
# Every version used by functions/jvm-v1/** and build-logic/conventions-jvm-v1 lives here.
[versions]
jdk = "21"
company-platform-plugin = "0.0.0-stub"   # PRODUCTION: the published version of the existing jvm-v1 platform plugin
vertx = "3.9.16"
junit = "5.14.5"

[libraries]
company-platform-plugin = { module = "com.company.gradle:jvm-v1-plugin", version.ref = "company-platform-plugin" }
vertx-bom = { module = "io.vertx:vertx-stack-depchain", version.ref = "vertx" }
vertx-core = { module = "io.vertx:vertx-core" }               # version from vertx-bom
vertx-web = { module = "io.vertx:vertx-web" }                 # version from vertx-bom
junit-bom = { module = "org.junit:junit-bom", version.ref = "junit" }
junit-jupiter = { module = "org.junit.jupiter:junit-jupiter" }
junit-launcher = { module = "org.junit.platform:junit-platform-launcher" }
```

### `gradle/jvm-v2.versions.toml`

```toml
# Platform version jvm-v2 (JDK 25). Owned by: platform-build team + domain owners (CODEOWNERS).
[versions]
jdk = "25"
company-platform-plugin = "0.0.0-stub"   # PRODUCTION: the published version of the existing jvm-v2 platform plugin
vertx = "5.2.4"
junit = "6.1.3"

[libraries]
company-platform-plugin = { module = "com.company.gradle:jvm-v2-plugin", version.ref = "company-platform-plugin" }
vertx-bom = { module = "io.vertx:vertx-stack-depchain", version.ref = "vertx" }
vertx-core = { module = "io.vertx:vertx-core" }
vertx-web = { module = "io.vertx:vertx-web" }
junit-bom = { module = "org.junit:junit-bom", version.ref = "junit" }
junit-jupiter = { module = "org.junit.jupiter:junit-jupiter" }
junit-launcher = { module = "org.junit.platform:junit-platform-launcher" }
```

### `gradle/shared.versions.toml`

```toml
# shared/common libraries. Compiled with --release 21 so BOTH platform versions can consume them.
# JDK-only by rule: nothing that a platform version catalog also declares. shared/jvm-v1 and shared/jvm-v2
# use the jvm-v1 and jvm-v2 catalogs instead.
[versions]
jdk = "21"
junit = "5.14.5"

[libraries]
junit-bom = { module = "org.junit:junit-bom", version.ref = "junit" }
junit-jupiter = { module = "org.junit.jupiter:junit-jupiter" }
junit-launcher = { module = "org.junit.platform:junit-platform-launcher" }
```

### `build-logic/settings.gradle.kts`

```kotlin
// build-logic/settings.gradle.kts
// Included build: does NOT inherit repositories or catalogs from the main build,
// so the same TOML files are re-declared here. One file per platform version remains the single source.
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        gradlePluginPortal()   // PRODUCTION: Artifactory plugin virtual repo
        mavenCentral()
    }
    versionCatalogs {
        create("jvmV1Libs") { from(files("../gradle/jvm-v1.versions.toml")) }
        create("jvmV2Libs") { from(files("../gradle/jvm-v2.versions.toml")) }
        create("sharedLibs") { from(files("../gradle/shared.versions.toml")) }
    }
}

rootProject.name = "build-logic"

// One Gradle project = one plugin artifact = one classpath.
// A project that applies company.function.jvm-v1 only gets conventions-jvm-v1's runtime classpath.
include("conventions-base", "conventions-jvm-v1", "conventions-jvm-v2", "conventions-shared")

// SKELETON ONLY: stand-ins for the two existing platform plugins.
// In production delete this line; the coordinates in the catalogs resolve from Artifactory.
includeBuild("../platform-plugins-stub")
```

### `build-logic/conventions-base/build.gradle.kts`

```kotlin
plugins { `kotlin-dsl` }
// No third-party plugin dependencies: base code is the same for every platform version, so both
// convention plugins can share it without dragging either platform plugin's dependencies along.
```

### `build-logic/conventions-base/src/main/kotlin/PlatformVersion.kt`

```kotlin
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
```

### `build-logic/conventions-jvm-v1/build.gradle.kts`

```kotlin
plugins { `kotlin-dsl` }

dependencies {
    implementation(project(":conventions-base"))
    // The existing jvm-v1 platform plugin. Its version lives ONLY in gradle/jvm-v1.versions.toml.
    implementation(jvmV1Libs.company.platform.plugin)
}
```

### `build-logic/conventions-jvm-v1/src/main/kotlin/company.function.jvm-v1.gradle.kts`

```kotlin
// company.function.jvm-v1 — the ONE plugin a functions/jvm-v1 module applies.
plugins {
    id("com.company.jvm-v1")   // existing jvm-v1 platform plugin (compilation, static analysis, publishing)
}

configureFunction(PlatformVersion.V1)
```

### `build-logic/conventions-jvm-v2/build.gradle.kts`

```kotlin
plugins { `kotlin-dsl` }

dependencies {
    implementation(project(":conventions-base"))
    // The existing jvm-v2 platform plugin. Its version lives ONLY in gradle/jvm-v2.versions.toml.
    implementation(jvmV2Libs.company.platform.plugin)
}
```

### `build-logic/conventions-jvm-v2/src/main/kotlin/company.function.jvm-v2.gradle.kts`

```kotlin
// company.function.jvm-v2 — the ONE plugin a functions/jvm-v2 module applies.
plugins {
    id("com.company.jvm-v2")   // existing jvm-v2 platform plugin (compilation, static analysis, publishing)
}

configureFunction(PlatformVersion.V2)
```

### `build-logic/conventions-shared/build.gradle.kts`

```kotlin
plugins { `kotlin-dsl` }

dependencies {
    implementation(project(":conventions-base"))
}
```

### `build-logic/conventions-shared/src/main/kotlin/company.shared.common.gradle.kts`

```kotlin
// company.shared.common — a library under shared/common/: JDK-only code that every platform version uses.
// Built for the lowest platform JDK (sharedLibs jdk = 21), so jvm-v1 (21) and jvm-v2 (25) can both consume it,
// and tested on 21 AND 25. Not published and not versioned: functions consume it through included-build
// substitution ("monorepo.shared.common:<lib>") and bundle it into their fat jar.
plugins {
    `java-library`
}

configureSharedLibrary(SharedArea.COMMON)
```

### `build-logic/conventions-shared/src/main/kotlin/company.shared.jvm-v1.gradle.kts`

```kotlin
// company.shared.jvm-v1 — a library under shared/jvm-v1/: code tied to the jvm-v1 platform version's libraries
// (versions from jvmV1Libs, JDK 21). Only jvm-v1 functions and other shared/jvm-v1 libraries may use it.
// Not published and not versioned: consumed as "monorepo.shared.jvm-v1:<lib>" and bundled into the fat jar.
plugins {
    `java-library`
}

configureSharedLibrary(SharedArea.JVM_V1)
```

### `build-logic/conventions-shared/src/main/kotlin/company.shared.jvm-v2.gradle.kts`

```kotlin
// company.shared.jvm-v2 — a library under shared/jvm-v2/: code tied to the jvm-v2 platform version's libraries
// (versions from jvmV2Libs, JDK 25). Only jvm-v2 functions and other shared/jvm-v2 libraries may use it.
// Not published and not versioned: consumed as "monorepo.shared.jvm-v2:<lib>" and bundled into the fat jar.
plugins {
    `java-library`
}

configureSharedLibrary(SharedArea.JVM_V2)
```

### `functions/jvm-v1/module-a/build.gradle.kts`

```kotlin
plugins {
    id("company.function.jvm-v1")
}

dependencies {
    implementation(platform(jvmV1Libs.vertx.bom))
    implementation(jvmV1Libs.vertx.core)
    implementation("monorepo.shared.common:common-lib")   // shared/ included build, substituted by Gradle
}
```

### `functions/jvm-v1/module-a/gradle.properties`

```properties
# Single source of truth for this module's version. Changed only by the release automation.
version=1.4.2
```

### `functions/jvm-v1/module-b/build.gradle.kts`

```kotlin
plugins {
    id("company.function.jvm-v1")
}

dependencies {
    implementation(platform(jvmV1Libs.vertx.bom))
    implementation(jvmV1Libs.vertx.core)
    implementation("monorepo.shared.common:common-lib")      // shared/common, substituted by Gradle
    implementation("monorepo.shared.jvm-v1:vertx-json")      // shared/jvm-v1: same platform version only
}
```

### `functions/jvm-v1/module-b/gradle.properties`

```properties
# Single source of truth for this module's version. Changed only by the release automation.
version=0.9.0
```

### `functions/jvm-v2/module-c/build.gradle.kts`

```kotlin
plugins {
    id("company.function.jvm-v2")
}

dependencies {
    implementation(platform(jvmV2Libs.vertx.bom))
    implementation(jvmV2Libs.vertx.core)
    implementation("monorepo.shared.common:common-lib")   // shared/ included build, substituted by Gradle
}
```

### `functions/jvm-v2/module-c/gradle.properties`

```properties
# Single source of truth for this module's version. Changed only by the release automation.
version=2.0.0
```

### `functions/jvm-v2/module-d/build.gradle.kts`

```kotlin
plugins {
    id("company.function.jvm-v2")
}

dependencies {
    implementation(platform(jvmV2Libs.vertx.bom))
    implementation(jvmV2Libs.vertx.core)
    implementation("monorepo.shared.common:common-lib")      // shared/common, substituted by Gradle
    implementation("monorepo.shared.jvm-v2:vertx-json")      // shared/jvm-v2: same platform version only
}
```

### `functions/jvm-v2/module-d/gradle.properties`

```properties
# Single source of truth for this module's version. Changed only by the release automation.
version=1.0.0
```

### `shared/settings.gradle.kts`

```kotlin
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
```

### `shared/build.gradle.kts`

```kotlin
// shared/build.gradle.kts (root of the shared included build).
// checkAll lets the root build run every shared library's checks (shared/common is tested on JDK 21 and 25):
// a root `./gradlew build` does not run tasks of included builds unless asked to.
val libraries = listOf("common", "jvm-v1", "jvm-v2").flatMap { area ->
    layout.projectDirectory.dir(area).asFile
        .listFiles { f -> f.isDirectory && f.resolve("build.gradle.kts").isFile }
        .orEmpty().map { ":$area:${it.name}" }
}.sorted()

tasks.register("checkAll") {
    group = "verification"
    description = "Runs check in every shared library."
    dependsOn(libraries.map { "$it:check" })
}
```

### `shared/common/common-lib/build.gradle.kts`

```kotlin
// A shared library: no version, never published. Functions use it as "monorepo.shared.common:common-lib".
plugins {
    id("company.shared.common")
}
```

### `shared/jvm-v1/vertx-json/build.gradle.kts`

```kotlin
// A jvm-v1 shared library: uses the jvm-v1 catalog (Vert.x from jvmV1Libs). Used as "monorepo.shared.jvm-v1:vertx-json".
plugins {
    id("company.shared.jvm-v1")
}

dependencies {
    api(platform(jvmV1Libs.vertx.bom))
    api(jvmV1Libs.vertx.core)
    implementation(project(":common:common-lib"))   // a platform library may use shared/common
}
```

### `shared/jvm-v2/vertx-json/build.gradle.kts`

```kotlin
// A jvm-v2 shared library: uses the jvm-v2 catalog (Vert.x from jvmV2Libs). Used as "monorepo.shared.jvm-v2:vertx-json".
plugins {
    id("company.shared.jvm-v2")
}

dependencies {
    api(platform(jvmV2Libs.vertx.bom))
    api(jvmV2Libs.vertx.core)
    implementation(project(":common:common-lib"))   // a platform library may use shared/common
}
```

### `scripts/catalog-lint.sh`

```bash
#!/usr/bin/env bash
# Catalog lint (ADR-0001 §9.2). Gradle makes every catalog visible to every project, so this script
# enforces the boundaries, and keeps every plugin version in a catalog:
#   1. A build file may only use its own platform version's catalog.
#   2. No plugin version written inline in a build file: declare the plugin in the catalog's [plugins]
#      section and apply it with alias(...), so versions stay central and bots can update them.
set -euo pipefail
cd "$(dirname "$0")/.."
fail=0
forbid() { # <dir> <forbidden accessor>
  if [ -d "$1" ] && grep -RIn --include='*.gradle.kts' "$2\." "$1"; then
    echo "ERROR: $1 must not use catalog '$2'"; fail=1
  fi
}
forbid functions/jvm-v1 jvmV2Libs
forbid functions/jvm-v2 jvmV1Libs
forbid shared/common    jvmV1Libs
forbid shared/common    jvmV2Libs
forbid shared/jvm-v1    jvmV2Libs
forbid shared/jvm-v2    jvmV1Libs

if grep -RInE --include='*.gradle.kts' '\b(id|kotlin)\("[^"]+"\)[[:space:]]+version[[:space:]]' functions shared; then
  echo "ERROR: plugin versions belong in the catalog: add the plugin under [plugins] and use alias(...)"; fail=1
fi
exit $fail
```

### `.github/CODEOWNERS`

```text
# Ownership (ADR-0001 §10.2). Later rules win.
*                                   @company/orders-domain-owners
/functions/jvm-v1/orders-api/       @company/orders-api-team
/shared/                            @company/orders-domain-owners
# Build platform: conventions, catalogs, wrapper, daemon criteria
/build-logic/                       @company/platform-build
/gradle/                            @company/platform-build @company/orders-domain-owners
/settings.gradle.kts                @company/platform-build
/gradle.properties                  @company/platform-build
```

### `.gitignore`

```text
# Gradle: caches, build outputs and local state (every nested build too)
.gradle/
build/
.kotlin/
# Never commit machine-local settings or secrets
local.properties
gradle-user-home/
*.env
.env
# IDEs and OS files
.idea/
*.iml
.vscode/
out/
.DS_Store
# Logs
*.log
```

## Appendix B: Verification log

Environment: Gradle 9.9.4, macOS. Launcher JDK 25; daemon Zulu 21.0.9; toolchains Zulu 21 and OpenJDK 25.
Tests B1–B14 were run by the authors. An independent reviewer re-ran B1, B3, B10 and the task-selection check. B15–B20 were added later. After `shared/` was split into the `common`, `jvm-v1` and `jvm-v2` areas, B1, B3–B10, B14–B17, B19 and B21–B24 were re-run on 2026-12-14. B2, B11, B12, B18 and B20 cover code that did not change. The results below are the latest.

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

## Appendix C: Claims with the lowest confidence

1. **Plugin classloader isolation between sibling projects (8.2).** This is empirical only (B3). No Gradle document guarantees it, and the whole plugin-isolation design depends on it. Keep B3 in the Gradle upgrade gate.
2. **Toolchain identity in `JavaCompile` cache keys (12.2).** Whether a different JDK vendor or patch version causes cache misses is inferred. Confirm with `-Dorg.gradle.caching.debug=true` during the pilot.
3. **The real platform plugins' fat jar (contract item 7).** The plugin owners report that it is built from the runtime classpath, which would bundle the substituted `shared/` libraries. The stand-in plugin builds a plain jar, so this is not tested here. Check in the pilot that each fat jar contains its shared classes.
4. **Monorepo sizing limits (13)** and the cost and timeline estimates (17, 18). These are judgement, to be calibrated in the pilot.
