# ADR-0001: Company standard for Gradle monorepos with two JVM lines (JDK 21 and JDK 25)

| | |
|---|---|
| **Status** | Proposed |
| **Date** | 2026-12-14 |
| **Deciders** | Principal Architects (Build & Release), VP Technology, Platform Build team lead, Security Architecture, one pilot domain lead per JVM line |
| **Consulted** | Owners of the existing jvm-v1 and jvm-v2 corporate plugins, Artifactory administrators, CI platform team |
| **Targets** | Gradle 9.9.4 (current release; built 2026-12-10 per services.gradle.org), Kotlin DSL with the Kotlin bundled in Gradle 9.9.4, Error Prone 2.54.0, `net.ltgt.errorprone` 5.2.0 |
| **Reference implementation** | This repository. Every build file listed in Appendix A was built and tested with Gradle 9.9.4 on 2026-12-14 (results in Appendix B). |

## 1. Decision summary (for a 60-second read)

**What we decided**

- Each **business domain** (not each team) gets **one monorepo**: a Gradle multi-project build for its function modules, plus one included build for its shared libraries. It replaces the domain's function repositories (about 6,000 company-wide today) and its shared-library repositories (additional to the 6,000).
- Function modules live under `functions/jvm-v1` (JDK 21) or `functions/jvm-v2` (JDK 25). A module is one deployable that holds any number of functions. Modules are independent: no module depends on another.
- Line-neutral Java libraries live under `shared/`, which is a Gradle **included build**. Functions consume them from source; they are built for JDK 21, tested on both JDKs, and **never published** (publishing shared libraries is out of scope).
- Each module applies exactly **one convention plugin for its line**. That plugin wraps the existing corporate plugin for the line and adds the monorepo rules:
  - the JDK toolchain and `--release` level;
  - the location and dependency guards;
  - the Error Prone version;
  - Maven coordinates and versioning.
- Gradle loads each line's plugins on a separate classpath. We proved this works.
- Versions live in **one TOML catalog per JVM line plus a small catalog for `shared/`**. Your preference holds, with two documented limits.
- Each module has an **independent semantic version**. It is stored in the module's own `gradle.properties` and recorded as an annotated tag **`<module>@<semver>`**, for example `orders-api@1.5.0`. The tag annotation records the JVM line.
- Branch policy:
  - `main` publishes major and minor releases only.
  - `maintenance/<module>/<major>.<minor>.x` publishes patches only.
- A **release fingerprint** of the bytes that would ship means a change to shared build logic or a catalog releases only the modules whose output actually changed.

**What it costs**

- A new Platform-owned layer: thin convention plugins, a release orchestrator, a migration tool, and CI images with both JDKs.
- Estimated 2–3 FTE during foundations and pilot, then about 1 FTE ongoing [Assumption].
- Roughly 18–24 months to move all domains, in five phases with go/no-go gates (section 17).

**What it buys**

- One way to build, test, cache and release across the company.
- JDK 21 and 25 cannot mix by accident: every mix-up we tried failed the build with a clear message.
- A library, platform or security bump is one change per domain instead of one per repository.
- *Execution* time on CI grows with the size of the change; clone and configuration time still grow slowly with repo size (section 12).
- Teams move modules from JDK 21 to JDK 25 one at a time, with no big-bang migration.

**Top risks**

1. The existing corporate plugins must meet a short compatibility contract (section 8.4, Q1).
2. Vert.x 3.9 on jvm-v1 is end of life upstream, so jvm-v1 carries CVE exposure until modules move.
3. Migrated history needs a "migration baseline" so the first release after import is a real change (section 17.2).

**Decision requested:** approve the standard and fund phase 0 (Foundations) and phase 1 (Pilot with two domains).

---

## 2. Context and problem statement

**How the platform works today**

- About **6,000 function repositories**. Each holds one deployable with any number of functions (handlers) and publishes one versioned artifact to Artifactory.
- **Shared libraries live in further repositories**, not counted in the 6,000. A domain usually has several. The owning team publishes each library, and every consumer bumps the version in its own repository.
- Every repository has its own Gradle version, wrapper, copy-pasted build logic, version declarations, CI pipeline and tags. Each publishes major and minor releases from `main` and patches from `maintenance/*`.

**Why teams asked for monorepo support**

Function teams asked the platform to support monorepos, for three reasons:

1. **Dependency and platform updates.** Today a library bump, or a change of the platform version, is the same one-line change repeated in every repository, each with its own PR, review, pipeline run and release. In a domain monorepo it is one change to one catalog line.
2. **Vulnerabilities.** A CVE fix lands once per domain and line, instead of in dozens of repositories that drift apart and are patched at different speeds.
3. **Shared libraries.** Today a library change means publish, then bump each consumer, then release each consumer. In a monorepo the library and all its consumers are built and tested in the same PR, and nothing is published in between.

Further benefits [Recommendation]:

- **Atomic cross-module changes.** A refactoring that touches a library and five functions is one reviewed PR, not six coordinated ones.
- **One build and one pipeline per domain**, with one remote build cache, instead of dozens of pipelines that each start cold.
- **Governance set up once.** Branch protection, CODEOWNERS, secret scanning and dependency bots are configured per domain, not per repository.
- **Visibility.** Code search, impact analysis ("who uses this library?") and ownership are in one place.
- **Gradual JDK migration.** Modules move from JDK 21 to JDK 25 one at a time, in place, with their JDK 21 patch lines kept alive.
- **Fewer repositories** to create, audit and archive: a few hundred instead of thousands.

The costs are real too: a larger clone, the need for change-aware CI and caching, release tooling for per-module versions, and more people sharing one repository. Sections 10, 12 and 16 deal with them.

**Boundary: the domain, not the team.** The company will consolidate repositories into **one monorepo per business domain**. Domains are stable while teams reorganise. Several teams may work in one domain; CODEOWNERS assigns each module and shared library to a team.

Two JVM lines must coexist during a migration window of several years:

| Line | JDK | Typical stack today | Corporate plugin |
|---|---|---|---|
| jvm-v1 | 21 | Vert.x 3.9.16 (end of life upstream; see 9.1) | existing `jvm-v1` plugin: compilation and targets, Error Prone, Artifactory publishing, JVM conventions |
| jvm-v2 | 25 | Vert.x 5.x and other current libraries | existing `jvm-v2` plugin, equivalent to jvm-v1 |

The questions this ADR answers:

1. How do two JDKs coexist in one build without bleeding into each other?
2. How is the right corporate plugin applied automatically and in isolation?
3. Where do versions live?
4. How are thousands of independently versioned modules tagged, branched, released and migrated, including their existing tags?
5. How does the build stay fast as modules accumulate?
6. How do functions use a domain's shared libraries without publishing them?

## 3. Goals and non-goals

**Goals**

- G1: One repository layout and build architecture for every domain monorepo, so tooling is written once.
- G2: Hard isolation between JDK 21 and JDK 25: compile level, runtime level, consumption and plugin classpath.
- G3: No per-module boilerplate. A module needs one `plugins {}` line plus its own dependencies.
- G4: Versions declared in one place per line, readable by humans and updatable by bots.
- G5: Independent semantic versioning per module, with immutable, auditable tags. Release only what changed.
- G6: CI cost that grows with the change, not the repo size.
- G7: A safe, reversible migration of about 6,000 function repositories and the domains' shared-library repositories, keeping history and tag continuity.
- G8: Supply-chain controls that hold by default.

**Non-goals**

- Replacing or rewriting the existing jvm-v1 and jvm-v2 corporate plugins. We integrate them as they are.
- Deployment and runtime orchestration, which come after Artifactory.
- A single company-wide mega-monorepo.
- Publishing shared libraries. Shared code is consumed from source through an included build. Libraries used by more than one domain stay in their own repositories and are not covered here (Q11).
- Choosing a CI vendor. Examples use GitHub Actions and GitHub rulesets; see the assumptions in 12 and 19.

## 4. Requirements

### 4.1 Functional

| ID | Requirement |
|---|---|
| F1 | jvm-v1 modules compile, test and run on JDK 21. jvm-v2 modules do the same on JDK 25. |
| F2 | A JDK 25 module cannot be compiled at the wrong level or consumed by a JDK 21 module. |
| F3 | The correct corporate plugin is applied per line, with no logic copied into modules. |
| F4 | Each line has its own dependency and plugin versions, declared centrally. |
| F5 | `shared/` libraries can be consumed by both lines, from source, without being published. |
| F6 | Each module (one deployable holding one or more functions) is published as an independently versioned artifact. Tags identify the module and the version; the tag annotation records the line. |
| F7 | Publishing is allowed only from `main` (major and minor) and `maintenance/*` (patch). |
| F8 | A module can move from jvm-v1 to jvm-v2 on its own, and patches for its jvm-v1 release line stay possible. |
| F9 | Existing repositories migrate in with their history and their tags. |
| F10 | Modules are independent: a function module never depends on another function module. |

### 4.2 Non-functional

| ID | Requirement | Target |
|---|---|---|
| N1 | PR build time for a change to one module | Grows with the module and its dependents, not the repo. At least 80% of tasks avoided (up to date or from cache) on a typical PR. |
| N2 | Configuration cache compatible | Required. Isolated Projects compatible: required for convention code; adopting it is optional. |
| N3 | Reproducible artifacts | Same inputs give byte-identical jars. Verified; see Appendix B. |
| N4 | Governance at scale | One Gradle version across the company, inside a window of N-1. Central upgrades by automation. |
| N5 | Auditability | Signed, annotated, immutable tags. Publish only from CI identities. |
| N6 | IDE | A single import in IntelliJ IDEA. No custom IDE setup. |

---

## 5. Decision and repository structure

**[Recommendation]** Use **one monorepo per business domain**: a **multi-project Gradle build for the function modules**, with the domain's shared libraries in **one included build, `shared/`**. Build logic lives in a second included build (`build-logic`) with **one plugin project per JVM line**, and each line has its own version catalog. The full alternatives analysis is in section 15.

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
│   ├── conventions-base/            # line-neutral Kotlin: JvmLine, guards, versioning, fingerprint
│   ├── conventions-jvm-v1/          # plugin id: company.function.jvm-v1  → wraps corporate jvm-v1 plugin
│   ├── conventions-jvm-v2/          # plugin id: company.function.jvm-v2  → wraps corporate jvm-v2 plugin
│   └── conventions-shared/          # plugin id: company.shared-library
├── functions/
│   ├── jvm-v1/                      # JDK 21
│   │   └── <module>/  build.gradle.kts, gradle.properties (version=…), src/   # one deployable, n functions
│   └── jvm-v2/                      # JDK 25
│       └── <module>/  build.gradle.kts, gradle.properties (version=…), src/   # one deployable, n functions
├── shared/                          # INCLUDED BUILD: the domain's libraries; --release 21, tested on 21 and 25, never published
│   ├── settings.gradle.kts          # its own repositories, catalogs, library discovery, guard
│   ├── build.gradle.kts             # checkAll aggregate (wired into the root check)
│   └── <lib>/  build.gradle.kts, src/          # no version: consumed from source
├── scripts/catalog-lint.sh          # cross-line catalog lint (§9.2)
├── .github/CODEOWNERS               # ownership (§10.2); workflows come from the reusable CI template
└── release/ (optional)               # release orchestrator configuration
```

What each module needs, and nothing else:

```kotlin
// functions/jvm-v1/orders-api/build.gradle.kts
plugins { id("company.function.jvm-v1") }

dependencies {
    implementation(platform(jvmV1Libs.vertx.bom))
    implementation(jvmV1Libs.vertx.core)
    implementation("monorepo.shared:common-lib")   // from the shared/ included build, substituted by Gradle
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
| One multi-project build, not a composite of per-line builds | One `./gradlew build`, one configuration cache, one IDE import, one place for repositories and caching. Gradle calls the multi-project build "the standard" [G-ORG]. Composite builds duplicate settings: included builds "do not share any configuration" [G-COMP]. |
| `build-logic` included build, not `buildSrc` | Gradle's best-practice guide prefers an included `build-logic`. "Any change in `buildSrc` causes the entire build to become out-of-date" [G-BP-STRUCT]. |
| One plugin project per line inside `build-logic` | Each plugin artifact has its own runtime classpath. This is what gives plugin classpath isolation between lines, proven in Appendix B, test B3. |
| `shared/` as **one** included build, consumed by coordinates | Shared libraries are not published. An included build lets a function declare `implementation("monorepo.shared:common-lib")`, and Gradle substitutes the project from source [G-COMP], so a library change and all its consumers build and test in one PR. One included build for all libraries keeps a single extra settings file, however many libraries the domain has. The costs: `shared/settings.gradle.kts` re-declares repositories and catalogs, because included builds "do not share any configuration" [G-COMP], and the root build must wire in shared checks explicitly (root `build.gradle.kts`). [Verified, B1/B16] |
| Modules discovered from folders in `settings.gradle.kts` | Adding a module never touches shared files, which avoids merge-conflict hot spots at scale. Module names must be unique across lines, because the name is the artifactId, the tag component and the maintenance branch component. |
| Root `build.gradle.kts` without shared logic | Gradle discourages `allprojects {}` and `subprojects {}`, and they break Isolated Projects [G-BP-GENERAL][G-IP]. Its only content makes root `check` depend on `:shared:checkAll`, because a root build does not run an included build's tests on its own. |
| Version in the module's `gradle.properties` | It is read without git, works offline and from source archives, is visible in review, and is cheap to read at configuration time. |
| `groupId` from the repo-level `company.group` property; `artifactId` = module folder name | Coordinates never depend on the project path, so moving a module from jvm-v1 to jvm-v2 keeps `groupId:artifactId`. [Verified, B15] Gradle's default group would have been `<root>.functions.jvm-v1`. |

**Where shared build logic is hosted at company scale.** Copying `build-logic` into hundreds of domain monorepos would bring back the drift we are trying to remove. The decision has two stages:

1. **Pilot and early phases:** `build-logic` lives in the template repository and is copied into each monorepo. This allows fast iteration while the conventions settle.
2. **From phase 3** (section 17): the Platform Build team publishes the `conventions-*` projects and an equivalent settings plugin to Artifactory as versioned plugins, for example `com.company.monorepo.function-jvm-v1`. Each monorepo's `build-logic` then shrinks to optional team-specific extras. The plugin IDs and the code are the same in both stages, so the switch is mechanical. Renovate (or the company's equivalent) then bumps one version per repo.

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
| `gradle.lifecycle.afterProject` | **Incubating since 8.8** [G-JAVADOC-GRADLE]; Isolated-Projects-safe callback, registered from settings | Used for the plugin guard (R4 covers API change). [Verified] works in 9.9.4 (B4). The Isolated Projects page recommends `gradle.lifecycle` callbacks [G-IP]. |
| Error Prone / `net.ltgt.errorprone` | 2.54.0 / 5.2.0 | [Verified] [EP-REL][EPG-REL] |

### 6.2 Settings (summary; full file in Appendix A)

`settings.gradle.kts` is the only place that decides:

- Which builds are included: `build-logic` (plugins) and `shared` (libraries).
- Which projects exist: folder discovery under `functions/jvm-v1` and `functions/jvm-v2`. Every folder under a module root must have a `build.gradle.kts` (a half-migrated Groovy module fails instead of being skipped silently, B17), and names must be unique.
- The remote build cache: configured only when CI provides a URL, and pushing only when `GRADLE_CACHE_PUSH` is exactly `true` (12.2).
- Where plugins and dependencies come from: `pluginManagement` and `dependencyResolutionManagement` with `RepositoriesMode.FAIL_ON_PROJECT_REPOS` [G-CENTRAL-REPOS].
- Which catalogs exist: `jvmV1Libs`, `jvmV2Libs` and `sharedLibs`.
- That every module applies its line's convention plugin. The check is in `gradle.lifecycle.afterProject`.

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
    base[conventions-base<br/>JvmLine, guards, version, fingerprint]
    v1[conventions-jvm-v1<br/>id company.function.jvm-v1]
    v2[conventions-jvm-v2<br/>id company.function.jvm-v2]
    sh[conventions-shared<br/>id company.shared-library]
    v1 --> base
    v2 --> base
    sh --> base
  end
  v1 --> cp1[(corporate jvm-v1 plugin<br/>version from jvm-v1.versions.toml)]
  v2 --> cp2[(corporate jvm-v2 plugin<br/>version from jvm-v2.versions.toml)]
  sh --> ep[(net.ltgt.errorprone)]
  m1[functions/jvm-v1/*] -->|plugins id| v1
  m2[functions/jvm-v2/*] -->|plugins id| v2
  subgraph shared [shared/ included build]
    s1[shared/*]
  end
  s1 -->|plugins id| sh
  m1 & m2 -->|monorepo.shared:lib, substituted from source| s1
```

`conventions-base` has **no third-party plugin dependencies**, so sharing it never couples the two lines' plugin versions.

---

## 7. JDK 21 and JDK 25 isolation strategy

### 7.1 Toolchains versus the daemon JVM

| Concept | What it controls | Where it is configured here |
|---|---|---|
| **Launcher JVM** | The JVM that runs `gradlew` | Whatever is on `PATH` or `JAVA_HOME` |
| **Daemon JVM** | Runs Gradle itself, build scripts and plugins | `gradle/gradle-daemon-jvm.properties` → `toolchainVersion=21` |
| **Java toolchain** | Runs `javac`, tests, javadoc and `JavaExec` for a project | `java.toolchain.languageVersion`, set per line by the convention plugin |

- [Verified] "By default, Gradle uses the same Java toolchain for running Gradle itself and building JVM projects." Daemon JVM criteria separate the two [G-TOOLCHAINS][G-DAEMON].
- [Verified] Daemon JVM criteria arrived in 8.8 as incubating. Auto-download came in 8.13, and the feature has been stable since 9.2 [G-REL-88][G-REL-813][G-REL-920].
- [Verified in B2] With the launcher on JDK 25, `./gradlew --version` reports "Daemon JVM: Compatible with Java 21 … (from gradle/gradle-daemon-jvm.properties)". The daemon ran on the installed Zulu 21, and module tests asserted JDK 21 and JDK 25 respectively.
- [Recommendation] **Daemon JVM = 21.** The corporate plugins must run on the daemon. A plugin compiled for Java 25 would not load on a 21 daemon, so require the corporate plugins to target Java 17 or 21. Move the daemon to 25 when jvm-v1 retires, or earlier once every plugin is tested on 25.
- [Verified] `./gradlew updateDaemonJvm` **fails unless toolchain download repositories are configured**. In 9.9.4 the error is "No toolchain download repositories configured" (B2; consistent with [G-UPG-9]). Until the internal resolver from 7.5 exists, the file is written by hand with `toolchainVersion` only.

### 7.2 Minimum Gradle version for JDK 25

- [Verified] **Gradle 9.1.0** is the first version that supports Java 25, both for toolchains (compile and test) and for running Gradle itself. The compatibility matrix row reads "25 | 9.1.0 | 9.1.0 and after" [G-COMPAT][G-REL-910]. The 9.1.0 release notes warn: "Third-party tool compatibility with Java 25 may still be limited."
- [Recommendation] The company floor is **9.9.4**. The reasons are the security fix [G-REL-994], the improvements to the daemon toolchain and Isolated Projects, and the fact that this ADR is tested on it.

### 7.3 `--release` versus source and target compatibility

- [Verified] Gradle's docs call `sourceCompatibility`/`targetCompatibility` "a legacy mechanism": they do not stop code from using newer JDK APIs. `options.release` "ensures the specified language level is used" [G-BUILD-JAVA].
- [Verified] With a toolchain set, `sourceCompatibility` defaults to the toolchain's language version [G-JAVA-PLUGIN].
- [Assumption] The docs do not say whether Gradle passes `--release` automatically when a toolchain is set. To validate, run `--info` on `compileJava` and inspect the compiler arguments.
- [Recommendation] The convention plugin sets **`options.release = <line JDK>` explicitly**. It is harmless if Gradle already does so, and it pins both the language level and the platform API.
- [Verified in B6] Code using unnamed variables (a JDK 22+ feature) fails in a jvm-v1 module with "unnamed variables are a preview feature and are disabled by default".

### 7.4 Preventing wrong-level compilation and consumption

There are five layers of defence. Each one was proven in Appendix B.

| # | Guard | Mechanism | Test |
|---|---|---|---|
| 1 | A module uses the wrong line's plugin | `configureJvmLine()` checks that `project.path` starts with `:functions:<line>:` | B5: "…applies the jvm-v2 convention but is not under :functions:jvm-v2:" |
| 2 | A module applies no convention at all | `gradle.lifecycle.afterProject` in settings | B4: "…must apply plugins { id("company.function.jvm-v2") }" |
| 3 | A module depends on another module | Dependency fence: any project dependency in a function module fails. Shared code comes from the `shared/` included build by coordinates | B7: "…may not depend on project ':functions:jvm-v1:module-a'. Modules are independent…" |
| 4 | 25-level bytecode on a 21 classpath | Gradle's `org.gradle.jvm.version` variant attribute (automatic) | B8: "Dependency resolution is looking for a library compatible with JVM runtime version 21, but 'project ':shared:common-lib'' is only compatible with JVM runtime version 25 or newer." |
| 5 | Source written for a newer JDK in an older module | `options.release` | B6 |

- [Verified] Gradle "refuses to use a dependency built for a more recent JVM than this module's target compatibility." This also holds for external artifacts that carry Gradle Module Metadata [G-JAVA-PLUGIN][G-VARIANT-ATTR].
- [Recommendation] Forbid `java { disableAutoTargetJvm() }` in function modules; a code-review rule enforces it.
- Artifacts published **without** Gradle Module Metadata (POM only) carry no JVM attribute. For those, the `--release` compile check and tests on the line JDK are the safety net. **[Recommendation]** The corporate plugins must publish Gradle Module Metadata. That is Gradle's default with `maven-publish`.

### 7.5 Toolchain provisioning: auto-provisioning versus pre-installed JDKs

| Option | Pros | Cons | Verdict |
|---|---|---|---|
| Pre-installed JDKs in CI images, `auto-download=false` | Deterministic, no network access at build time, vendor and patch version controlled by image owners | Images must carry both JDKs; developers need a setup step | **[Recommendation] Default now** |
| `foojay-resolver-convention` (1.0.0) | Zero setup | Downloads from public sources (Foojay Disco API), which is unacceptable for a regulated supply chain; no documented way to use an internal mirror [G-FOOJAY] | Not allowed in CI. Optional for developers only if Security approves. |
| Internal `JavaToolchainResolver` settings plugin that serves JDK archives from an Artifactory generic repository | Controlled auto-provisioning; also enables `updateDaemonJvm` download URLs | ~200 lines to build and own | **[Recommendation] Phase 2 deliverable** [G-TOOLCHAIN-PLUGINS] |

- [Verified] Gradle auto-detects installations from SDKMAN!, `JAVA_HOME` (since 9.0), OS locations and `org.gradle.java.installations.fromEnv` [G-TOOLCHAINS][G-REL-900].
- [Verified] Setting toolchain properties with `-P` is deprecated since 9.1, so use `-D` [G-UPG-9].
- [Recommendation] CI images export `JDK21_HOME` and `JDK25_HOME` and pin one vendor, for example Temurin. Both JDKs are LTS: vendors support 21 to at least Sept 2031 and 25 to at least Sept 2033 [ADOPTIUM][AZUL].

---

## 8. Version-specific plugin integration

### 8.1 How the right plugin is applied automatically

| Option | Boilerplate | Plugin isolation | Configuration cache / Isolated Projects | IDE clarity | Verdict |
|---|---|---|---|---|---|
| A. One line per module, `plugins { id("company.function.jvm-v1") }`, plus guards that reject a wrong or missing plugin | 1 line | **Full**: each line's plugin sits on a separate classpath | Safe | Explicit and navigable | **Chosen** |
| B. A settings plugin applies plugins by path, using `gradle.lifecycle.beforeProject { pluginManager.apply(...) }` | 0 lines | **Lost**: both lines' plugins must be on the settings classpath, which is the parent of every project's classloader, so conflicting versions collapse into one | Safe | Hidden ("where does this come from?") | Rejected: it breaks requirement F3 isolation |
| C. Root `subprojects { if (path…) apply(…) }` | 0 lines | Lost, for the same reason | Breaks Isolated Projects; discouraged [G-BP-GENERAL] | Hidden | Rejected |
| D. Each module applies the corporate plugin directly, plus copied glue | Many lines | Full | Depends on the glue | Explicit | Rejected: duplication |

- [Recommendation] Option A puts one line of code in each module, and that line is the module's declaration of its JVM line. The `afterProject` guard makes forgetting it impossible.
- [Assumption] The classloader reasoning for option B. Validate by building option B with the two stand-in plugins and observing that only one `net.ltgt.errorprone` version loads.

### 8.2 Classpath isolation, proven

The stand-in corporate plugins deliberately depend on **different** versions of the Error Prone Gradle plugin: 4.4.0 for jvm-v1 and 5.2.0 for jvm-v2. One build prints:

```text
:functions:jvm-v1:module-a -> gradle-errorprone-plugin-4.4.0.jar
:functions:jvm-v1:module-b -> gradle-errorprone-plugin-4.4.0.jar
:functions:jvm-v2:module-c -> gradle-errorprone-plugin-5.2.0.jar
:functions:jvm-v2:module-d -> gradle-errorprone-plugin-5.2.0.jar
```

- [Verified, B3] Isolation holds because:
  1. each line plugin is a separate project in `build-logic`, so it is a separate artifact with its own runtime classpath;
  2. modules of different lines are siblings, so no common parent project loads either plugin.
- **Rule:** never apply a line plugin, or anything that depends on one, to the root project or to `:functions`. If you did, its classloader would become a parent of both lines.
- [Assumption] Official docs do not describe classloader isolation between sibling projects. Our evidence is empirical (B3). Re-run B3 on every Gradle upgrade; it is part of the platform's compatibility test suite.

### 8.3 Error Prone on JDK 21 and JDK 25

| Fact | Status |
|---|---|
| Error Prone 2.43.0+ requires **JDK 21 or newer to run** ("The minimum supported JDK version to run Error Prone is now JDK 21") | [Verified] [EP-243][EP-INSTALL] |
| Error Prone's upstream CI tests on JDK 21 and 25 | [Verified] [EP-CI] |
| No release note states "first version supporting JDK 25" | [Assumption]. 2.54.0 passed on a 25 toolchain in B1 (sample code only). Validate on real modules in the pilot. |
| 2.46.0+ needs `-XDaddTypeAnnotationsToSymbol=true` on JDK 21; `net.ltgt.errorprone` 4.4.0+ passes it automatically | [Verified] [EP-REL][EPG-REL] |
| The plugin adds the needed `--add-exports`/`--add-opens` and forks `javac`, choosing the JDK from the task's toolchain | [Verified] [EPG-README] |
| `net.ltgt.errorprone` **4.x calls `Configuration.setVisible`, which is deprecated for removal in Gradle 11** | [Verified, B10]: the deprecation trace points to `ErrorPronePlugin.kt` in 4.4.0. 5.x is a Java rewrite [EPG-REL]. |

**[Recommendation]**

- One Error Prone version (2.54.0) can serve both lines. It is still declared **per line catalog**, so a JDK-specific regression can be pinned on one line without blocking the other.
- The convention plugin adds `error_prone_core` from the line catalog to the `errorprone` configuration. The corporate plugin only applies `net.ltgt.errorprone`.
- Ask the jvm-v1 plugin owners to move to `net.ltgt.errorprone` 5.x before Gradle 11.

### 8.4 Contract with the corporate plugin owners

[Recommendation] Both plugins must:

1. Target Java 17 or 21 bytecode, so they run on the daemon JVM.
2. Be configuration-cache compatible.
3. Not set `java.toolchain`, or set it to the same value; the convention sets it last.
4. Not hard-code `error_prone_core`, or let the `errorprone` configuration be extended.
5. Read Artifactory credentials through `credentials(PasswordCredentials::class)`.
6. Publish Gradle Module Metadata.
7. Not use `allprojects`/`subprojects`.
8. Put **no version, timestamp or build number inside archives** (for example `Implementation-Version` in the manifest). Volatile content breaks reproducibility, the build cache and the release fingerprint (10.4); the version belongs in publication metadata only.
9. Not set `group`; the convention sets it from `company.group`.
10. **Ship a self-contained deployable.** Bundle the `shared/` libraries into the function artifact (for example a shaded jar or a Lambda zip with `lib/`), and keep `monorepo.shared:*` out of the published POM and Gradle Module Metadata. [Verified, B15] Without this, the published metadata lists `monorepo.shared:common-lib` with no version, which no consumer can resolve.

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
| The `plugins {}` block of a precompiled script plugin cannot use catalog accessors. Use `VersionCatalogsExtension` | [Verified] [G-CATALOGS]; used in `JvmLine.kt` |
| Catalogs declare versions but do not influence resolution. Platforms do (`platform()` recommends, `enforcedPlatform()` forces) | [Verified] [G-PLATFORMS][G-CENTRAL-CAT-PLAT] |
| Catalogs can be published (`version-catalog` plugin) and imported with `from("group:artifact:version")` | [Verified] [G-CATALOG-PLUGIN] |
| Vert.x 3.9 has been end of life since 2022. 3.9.16 (May 2023) was a best-effort CVE release | [Verified] [VERTX-3916] |

### 9.2 Options evaluated

| Option | Fit for your platform (versions mostly differ: Vert.x 3.9.16 vs 5.x) | Main drawback |
|---|---|---|
| **One catalog per line** (your preference) | Strong. Each line's versions are owned, reviewed and bumped independently, and a JDK 21 module cannot pick up a JDK-25-only library version by "upgrading the shared entry". | All catalogs are visible to all projects, so a jvm-v1 module *could* write `jvmV2Libs.x`. Overlapping libraries are declared twice. |
| One shared catalog with line-suffixed aliases (`vertx-v1`, `vertx-v2`) | Weak. One file for two owners creates merge contention, and the aliases are noisy. | Nothing stops cross-use; ownership is blurred. |
| **Hybrid: per-line catalogs + `shared` catalog + per-line company platform (BOM) for org-wide floors** | Strongest. Your preference, plus enforcement of security floors across hundreds of repos. | One more artifact per line for the Platform team to publish. |
| Published central catalogs imported with `from("com.company:jvm-v1-catalog:…")` | Good for uniformity | Teams lose local control, and adding one library needs a central release. Overrides are possible but awkward. |

**[Recommendation] Hybrid.** Your preference is sound for this platform. Its two real drawbacks are handled as follows:

1. **Cross-line accessor use.** A one-line CI lint fails the build if `functions/jvm-v1/**` references `jvmV2Libs` or the reverse. Guards 4 and 5 in 7.4 catch the consequences anyway, because 25-level bytecode cannot reach a 21 classpath.
2. **Duplicated entries.** This is intentional: the same library on two lines is two decisions. Renovate updates both files in one PR when a security fix applies to both.

How the hybrid works:

- **`gradle/jvm-v1.versions.toml` and `gradle/jvm-v2.versions.toml`** hold every dependency version for the line, plus the line's corporate plugin and Error Prone versions. These are the same files `build-logic` reads, so **one file per line governs both dependencies and plugins**.
- **`gradle/shared.versions.toml`** holds only what `shared/` code needs, compiled at `--release 21`. `shared/settings.gradle.kts` declares it, plus the two line catalogs (used only for their `jdk` entry), from the same files.
  - Rule: shared libraries depend on as little as possible, ideally only the JDK.
  - **Overlap is the trap.** If a shared module and a line both use a library, Gradle's conflict resolution picks the *higher* version, and `platform()` only recommends a version; it does not stop the upgrade [G-PLATFORMS]. A jvm-v1 module could silently get a newer version from the shared catalog, so the line catalog would not be authoritative.
  - [Recommendation] Forbid libraries in `shared.versions.toml` that also appear in a line catalog, and extend `catalog-lint` to check it. Where overlap is unavoidable, the function module declares the line version with `strictly`, which wins conflict resolution.
  - Shared code is compiled for 21 but runs on 25 inside jvm-v2 functions. The `company.shared-library` convention therefore adds a `testOnJdk25` task (one per consuming line JDK) to `check`. [Verified, B16]: the same tests ran on JDK 21 and JDK 25.
- **Per-line company platform (BOM), recommended from phase 3.** The Platform team publishes `com.company.platform:jvm-v1-platform` and `…jvm-v2-platform`. These are `java-platform` projects carrying **minimum (floor) versions** for CVE-relevant libraries. The line convention adds `implementation(platform(…))` automatically.
  - Floors use `platform()`, not `enforcedPlatform()`, which Gradle reserves for applications [G-PLATFORMS].
  - This lets Security raise a Netty floor across 6,000 modules with one release plus a Renovate bump.

### 9.3 Where every version lives

| Version | Lives in | Changed by |
|---|---|---|
| Gradle | `gradle/wrapper/gradle-wrapper.properties` (with SHA-256) | Platform-driven Renovate wave |
| Daemon JVM | `gradle/gradle-daemon-jvm.properties` | Platform |
| JDK per line | `jdk = "21"` / `"25"` in the line catalog | Platform (a decision per line, not per module) |
| Corporate plugin per line | Line catalog → `build-logic/conventions-jvm-vN/build.gradle.kts` | Renovate; owned by the plugin owners |
| Error Prone per line | Line catalog | Renovate |
| Libraries | Line catalog or shared catalog (modules never write versions) | Renovate / developers, reviewed by CODEOWNERS |
| Security floors | Per-line company platform (phase 3) | Security / Platform |
| Module version | `functions/<line>/<module>/gradle.properties` | **Only** the release orchestrator |

---

## 10. Git tagging, versioning, branching and release strategy

### 10.1 Tag convention

| Convention | Example | Line visible | Module unambiguous | Name stable across a line move | Precedent | Tooling fit |
|---|---|---|---|---|---|---|
| T1 `<line>/<module>/v<semver>` | `jvm-v1/orders-api/v1.4.2` | In the name | Yes | No: the prefix changes at the MAJOR that moves the line, so lookups must glob `*/orders-api/v*` | Go modules use `<subdir>/vX.Y.Z` [GO-MOD] | Rulesets per line prefix; a ref `a/b` and a ref `a/b/c` cannot coexist [GIT-REFFMT] |
| T2 `<module>/v<semver>` | `orders-api/v1.4.2` | Annotation only | Yes | Yes | Go | Same ref-hierarchy constraint as T1 |
| T3 `<module>-v<semver>` | `orders-api-v1.4.2` | No | No: a module named `api-v2` makes `api-v2-v1.0.0` ambiguous | Yes | release-please default [RP-MANIFEST] | Fine |
| **T4 `<module>@<semver>` (chosen)** | `orders-api@1.4.2` | Annotation only | **Yes**: `@` cannot appear in a module name | **Yes** | npm monorepo tools (Lerna/Changesets; [Assumption], format not confirmed from primary docs) | `@` is legal in a ref; `@{` and a lone `@` are not [GIT-REFFMT] |
| T5 Version carries the line, `1.4.2+jdk21` or `1.4.2-jdk21` | — | — | — | — | — | **Rejected.** SemVer ignores `+build` metadata for precedence, so `1.4.2+jdk21` and `1.4.2+jdk25` are equal. A pre-release suffix sorts *below* `1.4.2` [SEMVER]. |

**Decision: T4, `<module>@<MAJOR>.<MINOR>.<PATCH>`**, as annotated tags signed by the release bot. Only function modules are tagged; shared libraries are not released, so they have no tags. Reasons:

- **Stable name.** A module keeps the same tag stem for life. When `orders-api` moves from jvm-v1 to jvm-v2, `orders-api@1.9.3` is followed by `orders-api@2.0.0`, and one glob, `orders-api@*`, finds every release. T1 would change the prefix at the move.
- **Unambiguous.** Module names match `[a-z0-9-]+`, so `@` is a clean separator: `orders@*` never matches `orders-api@1.0.0`. T3 cannot promise that.
- **Flat.** There is no `/`, so git's ref-hierarchy constraint (T1, T2) never applies.
- **Familiar** from JavaScript monorepo tooling, and short in release notes and chat.

**Trade-off: the JVM line is not in the tag name.** The original requirement asked for the line to be visible. With T4 it is recorded in the **tag annotation** (`line=`, `jdk=`) and in the module's folder at the tagged commit, both immutable. Audits read it with one command: `git for-each-ref 'refs/tags/*@*' --format='%(refname:short) %(contents)'` prints every release tag with its annotation. [Recommendation] The release index (CHANGELOG and Artifactory properties) also records the line per release.

Tag annotation (machine-readable):

```text
module=orders-api
line=jvm-v1
jdk=21
version=1.5.0
artifact=com.company.orders:orders-api:1.5.0
fingerprint=sha256:95cbae300e926d9d…
source-branch=main
```

Other tag namespaces, created only by bots: `migration/<module>/baseline` (17.2) and `legacy/<module>/<original-name>` for imported tags that are not SemVer, and for every tag of an imported shared library.

### 10.2 Single source of truth and ownership

| Item | Role | Owner |
|---|---|---|
| `functions/<line>/<module>/gradle.properties` → `version=` | **The single source of truth**: the version of the last release on this branch | Written only by the release orchestrator; module owners approve the release PR (CODEOWNERS) |
| Signed annotated tag | Immutable *record* of a release, created from the source of truth | Release bot |
| Artifactory release repository | Immutable *copy* of the published bytes | CI release identity |

- [Recommendation] The orchestrator keeps **no state of its own** (for example, no `.release-please-manifest.json` as a second truth); it derives everything from the version files and tags.
- [Recommendation] A required check fails any PR not authored by the release bot that changes a `version=` line.
- [Verified, B1/B15] The convention plugin reads the version and rejects anything that is not `MAJOR.MINOR.PATCH`.
- Non-release builds are labelled with the **next** version as a `-SNAPSHOT`, so they sort *above* the last release. That is the next MINOR by default (`1.4.2` → `1.5.0-SNAPSHOT`, for `main`), or the next PATCH with `-Pcompany.snapshotBump=patch` (`1.4.3-SNAPSHOT`, set by CI on `maintenance/**`). [Verified, B15] Non-release builds are never published to release repositories.
- **Rule:** publishing happens only in a build of a release tag, and only when the tag's version equals `gradle.properties` at that commit (10.4).

### 10.3 Branching strategy

**Constraint from your policy:** `main` publishes MAJOR and MINOR releases. `maintenance/*` publishes PATCH releases.

In a monorepo with independent module versions, a repo-wide `maintenance/1.4.x` would be meaningless, so the branch name must carry the module.

| Option | Pattern | Example | Pros | Cons |
|---|---|---|---|---|
| **B1 (recommended)** | `maintenance/<module>/<MAJOR>.<MINOR>.x` | `maintenance/orders-api/1.4.x` | Short; module names are unique (enforced); stable when the module later changes line; maps 1:1 to a patch stream and to the tag stem `orders-api@1.4.*` | Line not visible in the branch name (it is in every tag annotation) |
| B2 | `maintenance/<line>/<module>/<MAJOR>.<MINOR>.x` | `maintenance/jvm-v1/orders-api/1.4.x` | Line visible; rulesets per line | Longer; redundant with the annotation |
| B3 | `maintenance/<line>/<YYYY.MM>` (train per line) | `maintenance/jvm-v1/2026.12` | Few branches | Breaks independent versioning; patches unrelated modules |
| B4 | Patch from `main` with a hotfix flag | — | No branches | **Violates policy** |

**[Recommendation] B1**, together with these rules:

- **Branch identification**
  - Name pattern: `^maintenance/[a-z0-9-]+/\d+\.\d+\.x$`.
  - Only the release bot creates maintenance branches, through a `cut-maintenance` workflow that takes the module and version.
  - The branch is always cut **from a release tag made in the monorepo** (for example `orders-api@1.4.2`), or from the module's **migration baseline** (17.2). An imported pre-migration tag points at the old single-module tree, which cannot build in the monorepo.
- **Platform currency:** a maintenance branch freezes the wrapper, `build-logic` and catalogs of its cut point. The release bot may forward-port `gradle/wrapper/**`, security floors in `gradle/*.toml` and `build-logic/**` onto active maintenance branches, and `maintenance-scope` allows those paths. The drift report lists maintenance branches on an unsupported Gradle version.
- **Release scope:** a maintenance branch releases **only its own module**. Commits touching other code are allowed, for example a fix in `shared/`, but release no other module.
- **Version rule:** on `maintenance/<m>/X.Y.x` only `X.Y.(Z+1)` may be released. CI rejects any computed MINOR or MAJOR bump.
- **Main rule:**
  - On `main` the bump is `max(MINOR, conventional-commit bump)`. A breaking change gives MAJOR; everything else, `fix:` included, gives MINOR.
  - PATCH releases from `main` are impossible by construction.
- **Feature branches:** `feature/<ticket>-…` or `fix/<ticket>-…`. They never publish; their CI runs with remote-cache read-only.
- **End of life:** a maintenance branch is locked by a ruleset, not deleted, when its line is EOL. Tags stay.

**Branch protection with GitHub rulesets** [GH-RULESETS][GH-RULES-AVAIL]:

- [Verified] Organisation-level rulesets are available on **GitHub Team and Enterprise** (Team since 16 June 2025) [GH-ORG-RULESETS-TEAM]. One org ruleset governs every monorepo, which is the recommended mechanism at this scale.
- Patterns use fnmatch.

| Ruleset | Target | Rules |
|---|---|---|
| `protect-main` | branch `main` | PR required; CODEOWNERS review; required checks `build`, `release-policy`, `catalog-lint`; block force push and deletion; linear history |
| `protect-maintenance` | branch `maintenance/**` | Same as main. **Restrict creation** (bypass: release bot only). Required check `maintenance-scope` (patch-only, own module only) |
| `release-tags` | **all tags** | **Restrict creation, update and deletion** (bypass: release bot; migration bot during an import only) → tags are immutable. The bots only create `<module>@<semver>`, `migration/**` and `legacy/**` names |
| `migration-import` | branch `main`, during an import window | The migration bot may bypass *linear history* for the single `--allow-unrelated-histories` merge commit of an import PR |

- [Recommendation] Where releases are also created as GitHub Releases, enable **immutable releases** [GH-IMMUTABLE].
- [Assumption] Immutable-release GA status and plan availability need confirmation for your GitHub edition.

### 10.4 Release automation

[Recommendation] A **company release orchestrator**: a small CLI wrapped as a reusable CI workflow, owned by Platform. It uses Gradle for facts and git for history. It runs on push to `main` and to `maintenance/**`.

```text
0. last(m) = highest SemVer among `git tag --merged HEAD -l '<m>@*'` (plus `migration/<m>/baseline`);
   on maintenance/<m>/X.Y.x restrict to <m>@X.Y.*. Only ancestors of HEAD count, so <m>@2.0.0 on main
   is never the base for a 1.9.x patch.
1. Candidates = modules whose folder changed since last(m)
              ∪ modules whose releaseFingerprint ≠ fingerprint in last(m)'s annotation
   (maintenance branch: only its own module)
2. For each candidate: bump = conventional commits that touch the module's path
   (or "deps"/"build" commits for fingerprint-only candidates → MINOR on main, PATCH on maintenance)
   Apply branch policy (10.3): main = max(MINOR, computed); maintenance = PATCH or fail.
3. Open or update ONE release PR: bump each module's gradle.properties + CHANGELOG.md
4. When the release PR merges: for each bumped module, create a signed annotated tag
   <m>@<version> (annotation as 10.1, line taken from the module's folder) at the merge commit.
5. Each tag push triggers the publish job for that tag:
     check tag version == gradle.properties at the tag
     ./gradlew :functions:<line>:<m>:publish -Pcompany.release=true    (<line> = folder at the tag)
   Re-runnable: Artifactory refuses redeploys to the release repo, so "already present with the
   same checksum" counts as success; a tag without an artifact is detected nightly and re-published.
```

Tools evaluated as the engine:

| Tool | Status (Dec 2026) | Fit | Gap |
|---|---|---|---|
| release-please (manifest mode) | v17.12.0, active [RP] | Per-path components, release PRs, `extra-files`, configurable `tag-separator` [RP-SCHEMA]; versioning strategies include `always-bump-minor` and `always-bump-patch` [RP-CUSTOMIZING] | No fingerprint-based candidates. [Verified] `always-bump-minor` is documented only as "Always bump minor version", so it cannot express "MAJOR on breaking, else MINOR"; the orchestrator must compute that. Its manifest file would be a second source of truth. A line move needs a manual bootstrap. |
| axion-release-plugin | v1.21.5, active [AXION] | Tag-derived versions, per-module prefix, `fallbackPrefixes` for migration, a `monorepo {}` block in code | Version comes from tags, not a file. Monorepo mode is thinly documented. |
| JReleaser | v1.27.0 [JRELEASER] | Strong publishing and announcing | Per-module monorepo tagging not confirmed |
| semantic-release | v26, npm-centric; monorepo issue #193 still open [SEMREL] | Poor | — |

**[Recommendation]**

- The **company orchestrator owns version computation**, because no evaluated tool expresses the branch policy, fingerprint candidates and the "last release reachable from HEAD" rule together. It is estimated at about 300–500 lines.
- Reuse release-please or a conventional-changelog library for changelog text only, if useful.

### 10.5 Hotfix and back-port flow

```mermaid
sequenceDiagram
  participant Dev
  participant main
  participant maint as maintenance/orders-api/1.4.x
  participant Bot as release bot
  Dev->>main: PR "fix(orders-api): null check" (merged)
  Bot->>main: release PR → orders-api 1.5.0 (MINOR floor on main)
  Bot->>main: tag orders-api@1.5.0, publish
  Dev->>Bot: cut-maintenance orders-api 1.4 (from tag orders-api@1.4.2)
  Bot->>maint: create branch
  Dev->>maint: cherry-pick -x <fix sha> (PR, CODEOWNERS review)
  Bot->>maint: release PR → 1.4.3 (PATCH only), tag orders-api@1.4.3, publish
```

- Fix **forward first** (on `main`), then back-port with `git cherry-pick -x`, which records the original SHA for traceability.
- If the code on `main` has diverged too far, for example because the module has moved to jvm-v2, fix on the maintenance branch and forward-port.

### 10.6 Moving a module from jvm-v1 to jvm-v2

[Recommendation] Moving lines is a **MAJOR** version, because the runtime contract changes.

1. `git mv functions/jvm-v1/orders-api functions/jvm-v2/orders-api`.
2. Change `id("company.function.jvm-v1")` to `id("company.function.jvm-v2")`, and change `jvmV1Libs` to `jvmV2Libs`.
3. Fix the code for the new library versions, for example Vert.x 3 to 5.
4. The release PR gives `2.0.0`, tagged `orders-api@2.0.0` with `line=jvm-v2` in its annotation.

- The last jvm-v1 release, `orders-api@1.9.3`, stays patchable. Cut `maintenance/orders-api/1.9.x` from it. In that branch the module still lives under `functions/jvm-v1/`, so its patches are built with JDK 21 and their annotations say `line=jvm-v1`.
- The tag stem does not change at the move, so the orchestrator's lookup (`orders-api@*` among tags reachable from HEAD, 10.4 step 0) needs no special case.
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
orders-api@1.9.3          ← last JDK 21 release (annotation: line=jvm-v1)
orders-api@1.9.4          ← patch from maintenance/orders-api/1.9.x after the move (line=jvm-v1)
orders-api@2.0.0          ← moved to JDK 25: MAJOR (line=jvm-v2)
pricing-engine@1.0.0

$ git tag -l 'migration/*' 'legacy/*'
legacy/orders-api/release-2019-03 ← non-SemVer tag from the old repo, preserved
migration/orders-api/baseline     ← post-conversion commit, fingerprint recorded (17.2)
```

There are no tags for shared libraries: they are not released.

**Example A: release of one module.** A developer merges `feat(orders-api): add bulk endpoint`, which touches only `functions/jvm-v1/orders-api/`.

1. CI on the PR: `./gradlew build`. Only orders-api tasks execute; everything else is up to date or comes from the cache.
2. The orchestrator on `main` finds one candidate, `orders-api`. Its `feat` commit gives MINOR: 1.4.2 → 1.5.0.
3. Release PR #812: `functions/jvm-v1/orders-api/gradle.properties` changes `version=1.4.2` to `version=1.5.0`, and the CHANGELOG is updated. The CODEOWNER approves and it merges.
4. The bot tags the merge commit `orders-api@1.5.0`. The tag build checks that the tag version equals `gradle.properties`, then runs `./gradlew :functions:jvm-v1:orders-api:publish -Pcompany.release=true` and publishes `com.company.orders:orders-api:1.5.0`.

**Example B: a release triggered by a change to shared build logic (catalog).** Platform bumps a library in `gradle/jvm-v1.versions.toml`. In the skeleton (B12) we changed Vert.x 3.9.16 to 3.9.15 to simulate this.

1. CI on the PR: `./gradlew build`.
   - [Verified, B12] The jvm-v1 `compileJava` tasks stayed **UP-TO-DATE**: same ABI, so compile avoidance applied. Only the jvm-v1 tests re-ran.
   - Every jvm-v2 task was untouched.
2. The orchestrator: `releaseFingerprint` changed for `module-a` and `module-b` (jvm-v1) and **not** for `module-c` and `module-d` (jvm-v2). Verified in B13.
3. Release PR: two MINOR releases (on `main`). Tags `module-a@1.5.0` and `module-b@0.10.0`.
4. A **build-logic refactor that does not change bytes**, such as renaming a function, gives *no* fingerprint change ([Verified, B13]), so it triggers no releases.
5. A change in `shared/common-lib` changes the fingerprint of every function that bundles it ([Verified, B13], re-run with `shared/` as an included build). Shared libraries have no release of their own, so the release PR bumps the four consuming functions.
6. **Known limits of the fingerprint:** it covers the jar and the runtime classpath, not the POM or Gradle module metadata (scopes, exclusions) or extra archives such as a distribution zip. It fails on directory inputs. [Recommendation] In phase 0, extend it to the published files (jar, POM and module file, with the version normalised), and require plugin contract item 8.

**Example C: a patch on a maintenance branch.**

1. `cut-maintenance orders-api 1.4` creates `maintenance/orders-api/1.4.x` from the tag `orders-api@1.4.2`.
2. The developer cherry-picks the fix.
3. The release PR gives `1.4.3`. If a `feat:` commit appears, the `maintenance-scope` check fails.
4. The tag is `orders-api@1.4.3`.

---

## 11. Build, test and publishing workflows

| Workflow | Command | Notes |
|---|---|---|
| Full local build | `./gradlew build` | Configuration cache, parallel, build cache. A second run takes about 1 s (B9). |
| One module | `./gradlew :functions:jvm-v1:orders-api:build` | |
| Shared libraries | `./gradlew :shared:checkAll` or `./gradlew :shared:common-lib:check` | Tasks of the included build are addressed from the root build [G-COMP]. Root `./gradlew build` runs them too, because root `check` depends on `:shared:checkAll`. [Verified, B14/B16] To build everything a shared change affects, run the full `./gradlew build`; the cache keeps unaffected work cheap. |
| One line only | `./gradlew -p functions/jvm-v1 build` | Task-name selection across every jvm-v1 project. **Do not** write `:functions:jvm-v1:build`: the parent project has no `build` task, and Gradle silently abbreviation-matches it to `buildEnvironment`. [Verified] |
| Release fingerprint | `./gradlew releaseFingerprint` | Writes `build/release/fingerprint.txt` per function |
| Publish (CI only, from a tag build) | `./gradlew :functions:<line>:<m>:publish -Pcompany.release=true` | Corporate plugin's `artifactory` repository; credentials from the environment. [Verified, B15] Coordinates `com.company.orders:<module>`. Shared libraries are never published; see the last publishing rule below. |
| Isolated Projects trial | `./gradlew build -Dorg.gradle.isolated-projects=true` | Incubating; the skeleton passes (B9) |

**Tests** run on the line toolchain automatically. Each `Test` task's `javaLauncher` follows `java.toolchain` [G-TOOLCHAINS]. The skeleton's tests assert `Runtime.version().feature()` equals 21 or 25 (B1).

**Publishing** rules:

- Only the corporate plugin's publication is used.
- The convention never adds repositories at project level; `FAIL_ON_PROJECT_REPOS` would reject them anyway.
- The artifactId is the module name, which is unique by guard. The groupId is `company.group` in the root `gradle.properties` (Q4 covers the company policy for its value).
- Shared libraries are **not published** (out of scope). The function's deployable must therefore contain them, and its published metadata must not list them (plugin contract item 10). [Verified, B15] The stand-in plugin's POM and module file still list `monorepo.shared:common-lib` without a version; the real corporate plugins must not (Q10).

---

## 12. CI/CD: affected modules, caching, toolchains

*Examples assume GitHub Actions.* [Assumption] The CI platform is not confirmed (Q2). The design depends only on Gradle and git.

### 12.1 Affected-module detection, in layers

| Layer | Mechanism | What it saves |
|---|---|---|
| 1. Gradle up-to-date checks and remote build cache | Always on. Unaffected modules' tasks are `UP-TO-DATE` or `FROM-CACHE` | Execution time. [Verified] B11: after `clean`, 13 tasks came from cache and 48 were up to date. B12: a catalog bump re-ran only the affected line's tests. |
| 2. Compile avoidance | Gradle recompiles dependents only when the ABI changes | Compile time. [Verified] B12 |
| 3. Path-scoped task selection (optional; consider above ~150 modules) | `git diff --name-only $BASE...HEAD` → map paths to projects. `shared/*` changes select every function of the domain (later: only the consumers, from a dependency report); `gradle/*.toml` or `build-logic/*` changes select the whole line or all lines | Configuration time and cache-lookup overhead in very large repos |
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
| **Small modules, small `shared/` libraries** | A change invalidates only its dependents. A "god" `shared/common` invalidates every function's tests on every change (B13 shows all four fingerprints moving). Split shared code by concern, and keep it stable. |
| **Relocatable, reproducible tasks** | No absolute paths in inputs; `@PathSensitive(RELATIVE/NONE)` in custom tasks. The fingerprint task uses `NONE` and `@Classpath`. [Verified] archives are reproducible by default (B11) [G-CACHE-CONCEPTS][G-CACHE-JAVA]. |
| **Same JDK distribution in CI and developer setups** | [Assumption] The toolchain's identity is part of `JavaCompile`'s cache key, so differing vendor or patch versions cause misses. Validate with `-Dorg.gradle.caching.debug=true` [G-CACHE-DEBUG]. |
| **No volatile inputs** | No timestamps, git SHAs or build numbers in jars. Stamp the version only in publication metadata. The fingerprint ignores file names, so the version never reaches it (B13). |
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
        with: { fetch-depth: 0, filter: 'blob:none' }   # full history + tags for the orchestrator, blobs on demand
      - uses: gradle/actions/setup-gradle@<sha>         # v6; validates wrapper checksums on every run
        with: { cache-provider: basic, cache-read-only: ${{ github.event_name == 'pull_request' }} }
      - run: ./scripts/catalog-lint.sh
      - run: ./gradlew build releaseFingerprint ${{ startsWith(github.ref_name, 'maintenance/') && '-Pcompany.snapshotBump=patch' || '' }}
        env:
          GRADLE_REMOTE_CACHE_URL: https://artifactory.example.com/artifactory/gradle-cache-orders/
          GRADLE_CACHE_PUSH: ${{ github.event_name == 'push' && 'true' || 'false' }}
          GRADLE_CACHE_USER: ${{ github.event_name == 'push' && secrets.CACHE_RW_USER || secrets.CACHE_RO_USER }}
          GRADLE_CACHE_TOKEN: ${{ github.event_name == 'push' && secrets.CACHE_RW_TOKEN || secrets.CACHE_RO_TOKEN }}
  release:
    if: github.event_name == 'push'
    needs: build
    uses: company/release-orchestrator/.github/workflows/release.yml@<sha>   # policy, release PR, tags
# A separate workflow on `push: tags: ['*@*']` runs the publish job (10.4 step 5).
```

[Verified] `setup-gradle` v4+ validates wrapper JARs on every run [GH-ACTIONS-GRADLE].

---

## 13. Scalability and performance at about 6,000 repositories

| Dimension | Mechanism |
|---|---|
| **Monorepo sizing** | [Recommendation] One monorepo per business domain. Several teams may share it; CODEOWNERS assigns each module and shared library to a team. Soft limit of about 150 modules or about 40 regular contributors; split by domain past that. Gradle documents no project-count ceiling ([Assumption]). The limit comes from CI wall-time, CODEOWNERS clarity and configuration time. Measure in the pilot. |
| **Number of monorepos** | Estimated a few hundred, from about 6,000 function repositories plus the domains' shared-library repositories. Each is identical in shape, so every central tool works across all of them. |
| **Gradle upgrades** | One company Gradle version. Platform validates a new release on the skeleton and its Appendix B suite, then Renovate opens wrapper PRs in waves (10% → 50% → 100%). Window: N-1 minor. |
| **Convention plugin upgrades** | Published plugins from phase 3. One version bump per repo, also by Renovate. |
| **Catalog and security floors** | Per-line platform BOM (9.2): one release raises the floor everywhere. |
| **Central compliance** | Org-level rulesets (Team or Enterprise), the reusable CI workflow, `wrapper-validation`, and a nightly "drift report" that checks each monorepo against the template. |
| **Cache infrastructure** | Domain-partitioned remote cache repositories with quotas. CDN or replicated nodes if latency matters (Develocity build cache nodes are an option [G-CACHE]). |
| **Developer machine** | Daemon 21; `vfs.watch` on by default [G-BUILD-ENV]; configuration cache. A warm build of the skeleton takes about 1 s. |

---

## 14. Security and supply chain

| Control | Implementation | Status |
|---|---|---|
| Wrapper integrity | `distributionSha256Sum` in `gradle-wrapper.properties` (generated with `--gradle-distribution-sha256-sum`). A mismatch fails the build | [Verified] [G-WRAPPER]; present in the skeleton |
| Wrapper distribution from inside the network | `distributionUrl` → Artifactory remote of `services.gradle.org` | [Verified] option [G-WRAPPER] |
| Wrapper JAR validation | `gradle/actions/wrapper-validation`, or built into `setup-gradle` v4+ | [Verified] [GH-ACTIONS-GRADLE] |
| Only central repositories | `RepositoriesMode.FAIL_ON_PROJECT_REPOS` in the root and `build-logic` | [Verified] [G-CENTRAL-REPOS]; in the skeleton |
| Dependency confusion | `exclusiveContent { forRepository { artifactory-internal }; filter { includeGroupByRegex("com\\.company.*") } }` | [Verified] API [G-REPO-FILTER]. `includeGroup` alone is "not exclusive". |
| Dependency verification | `gradle/verification-metadata.xml` with **sha256** for all configurations, including plugins and build-logic; PGP optional | [Verified] mechanism [G-DEP-VERIFY]. [Recommendation] sha256 first: PGP adds key-management burden, and a valid signature does not prove a trustworthy signer. |
| Dependency locking | **Not** adopted by default. Catalog versions are exact and platforms set floors; add locking only for modules with dynamic versions | [Recommendation] [G-LOCKING] |
| Artifactory credentials | `credentials(PasswordCredentials::class)` in the corporate plugin's repository named `artifactory` → properties `artifactoryUsername`/`artifactoryPassword` | [Verified] [G-SECURE-REPOS]. Supplying them as `ORG_GRADLE_PROJECT_artifactoryUsername` env vars is [Assumption], standard Gradle project-property behaviour that docs do not tie to credentials explicitly. Prefer short-lived CI tokens (OIDC federation), [Assumption] on your Artifactory edition. |
| Who can publish | The release repository accepts deploys only from the release CI identity. Developers have read access only | [Recommendation] |
| Build-cache poisoning | Read-only cache credential for PR jobs and developers; write credential only for push builds on protected branches; push decided by exact `GRADLE_CACHE_PUSH == "true"` | [Verified] client side (B18); server-side split is [Recommendation] |
| Tag integrity | Signed annotated tags by the release bot; a tag ruleset restricts creation, update and deletion to the bot | [Verified] mechanisms [GIT-TAG][GH-RULESETS] |
| SBOM / provenance | [Recommendation] Add CycloneDX/SPDX generation and build provenance attestation to the release workflow, with the fingerprint in the attestation. Out of scope here; Q7. | — |

---

## 15. Alternatives considered

Scores run from 1 (poor) to 5 (excellent). All options assume the same corporate plugins.

| Criterion (weight) | **A. Domain build: functions multi-project build + `shared/` included build + `build-logic` per-line plugins (chosen)** | B. Single build + `buildSrc` | C. Composite: one build per line + `shared` build, root aggregates | D. Separate repo per JVM line per domain | E. Status quo: repo per module |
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

Option A already uses an included build for `shared/`, because shared code is not published. Its scores include that cost: one extra settings file that re-declares repositories and catalogs. Option C goes further and makes each JVM line its own build too.

**C. Composite build: the closest alternative.**

- *Pros:*
  - Catalogs can be truly scoped per line.
  - A build failure in one line cannot block configuring the other.
- *Cons:*
  - Three settings files that drift.
  - Repositories and cache configuration are duplicated, because included builds do not share configuration [G-COMP].
  - Root-level aggregate tasks must be wired by hand.
  - IDE ergonomics are weaker.
- *Revisit if* cross-line catalog misuse becomes a real incident class despite the lint.

**D. Separate repos per line.**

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
| JDK and plugin isolation (15%) | 2: one classpath | 5: one project per line (B3) | 5: same structure | 5 |
| Version-management overhead (10%) | 3 | 3: copies drift | 5: one version bump | 3: hidden pin |
| Migration effort (10%) | 4 | 5 | 3: needs a publishing pipeline | 3 |
| Governance at scale (15%) | 1 | 2: hundreds of diverging copies | 5 | 3 |
| **Weighted** | **2.90** | **4.05** | **4.70** | **3.55** |

Decision: in-repo `build-logic` for the pilot and phase 2 (fast iteration); published convention plugins from phase 3.

---

## 16. Risks, trade-offs and mitigations

| # | Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|---|
| R1 | A jvm-v1 module uses a `jvmV2Libs` accessor (all catalogs are visible) | Medium | Medium | CI catalog lint; JVM attribute (B8) and `--release` (B6) catch the consequences |
| R2 | Corporate plugins are not configuration-cache compatible, or are compiled for Java 25 | Medium | High | Plugin contract (8.4); pilot gate; stand-ins prove the integration pattern |
| R3 | Error Prone regression specific to JDK 25 | Low | Medium | Per-line Error Prone version; pin the jvm-v2 line independently |
| R4 | Incubating APIs change (`gradle.lifecycle`, Isolated Projects) | Medium | Low | Isolated Projects stays optional; the `afterProject` guard is ~10 lines and replaceable; the Appendix B suite runs on every Gradle upgrade |
| R5 | Sibling-classloader isolation changes in a future Gradle | Low | High | Test B3 in Platform's upgrade suite. Fallback: the composite variant (C) for lines whose plugins conflict. |
| R6 | A large `shared/` library destroys cache efficiency | High | Medium | Keep `shared/` small and split by concern; fingerprints make the blast radius visible; cache telemetry alerts |
| R7 | History import makes repos huge (binaries, LFS) | Medium | Medium | Size gate in the migration tool; snapshot import option for repos over 1 GB (17.3) |
| R8 | Old SHAs referenced by provenance or SBOM break after rewrite | High | Low | Keep the old repo archived and read-only; record the old→new SHA map in the migration report; the tag annotation keeps `migrated-from=` |
| R9 | Release orchestrator becomes a bottleneck or single point of failure | Medium | High | Stateless, idempotent, re-runnable; a manual break-glass runbook with a two-person rule |
| R10 | Vert.x 3.9 is EOL, with CVE exposure on jvm-v1 | High | High | Not caused by this ADR, but the per-line catalog and platform make the CVE floor and eventual migration (10.6) tractable. Track jvm-v1 retirement. |
| R11 | Rulesets drift across hundreds of repos | Low | Medium | Organisation rulesets (Team and Enterprise) [GH-ORG-RULESETS-TEAM]; drift report |
| R13 | Maintenance branches freeze an old wrapper or plugins (missing security fixes) | Medium | High | Bot forward-ports platform files (10.3); drift report |
| R14 | Remote cache poisoning from PR builds | Low | High | Read-only PR credential; exact-match push flag (12.2) |
| R15 | Published function metadata references the unpublished `monorepo.shared:*` libraries (seen in B15 with the stand-in plugin) | High until fixed | High | Plugin contract item 10; pilot exit criterion; Q10 |
| R16 | Shared-library tests skipped because a root build does not run included-build tasks by itself | Low | Medium | Root `check` depends on `:shared:checkAll` (verified, B16); CI runs `./gradlew build` |
| R12 | Transient Kotlin DSL compilation failure on first-ever configuration of nested included builds (seen once in B2; passed on retry) | Low | Low | Retry once in CI; report upstream if reproducible |

---

## 17. Migration and adoption plan

### 17.1 Phases

| Phase | Scope | Deliverables | Exit criteria |
|---|---|---|---|
| **0. Foundations** (6–8 weeks) | Platform team | Template repo (this skeleton); stand-ins replaced by the real corporate plugins; migration tool; release orchestrator v0; rulesets; CI images with JDK 21 and 25; remote cache repositories | Appendix B suite green with the real plugins; one dry-run migration of 10 repos |
| **1. Pilot** (6 weeks) | 2 domains: one mostly jvm-v1, one with jvm-v2; about 20–40 source repos including their shared libraries | Two production domain monorepos | Every module released at least once from the monorepo; each deployed artifact contains its shared libraries and no published metadata references `monorepo.shared:*`; one maintenance patch released; one line move (v1→v2) done; PR task avoidance ≥ 80%; no Sev-2 incidents |
| **2. Early adopters** (1 quarter) | About 10% of domains | Published convention plugins and settings plugin; per-line platform BOMs; drift report | Template drift report clean; median PR time ≤ the old per-repo median |
| **3. Waves** (2–4 quarters) | Remaining domains | Self-service migration | Wave defect rate below threshold; per-wave go/no-go |
| **4. Decommission** | Old repos | Archive; README pointer; redirect notes | No pipeline in an old repo has run for 90 days |

### 17.2 Per-repository migration procedure (automated by the migration tool)

```bash
# 0) Freeze: lock the old repo's main and maintenance branches (ruleset). Precondition: main == last
#    release tag (release or revert pending work first), so the migration baseline equals a released version.
# 1) Fresh mirror clone (git-filter-repo requires a fresh clone)
git clone --mirror git@github.com:company/orders-api.git && cd orders-api.git
# 2) Move everything under the module folder and park all tags in a temporary namespace
git filter-repo \
  --to-subdirectory-filter functions/jvm-v1/orders-api \
  --tag-rename '':'import/orders-api/'          # v1.4.1 → import/orders-api/v1.4.1
# 3) Normalise (plain git, by the tool): import/orders-api/v1.4.1 or …/1.4.1 → orders-api@1.4.1;
#    any other tag → legacy/orders-api/<orig>; then delete import/**.
#    Old maintenance/* branches are NOT imported: the latest patch line is re-cut from
#    migration/orders-api/baseline after step 7; older lines stay in the old repo (see below).
# 4) In the monorepo, on a migration branch:
git remote add orders-api ../orders-api.git && git fetch orders-api --tags
git merge --allow-unrelated-histories orders-api/main -m "Import orders-api with history"
# 5) Convert the build: delete the module's settings.gradle(.kts), wrapper and gradle/ dir;
#    replace build.gradle(.kts) with plugins { id("company.function.jvm-v1") } + dependencies
#    mapped to jvmV1Libs aliases; write gradle.properties version=<last released version>.
# 6) Verify: ./gradlew :functions:jvm-v1:orders-api:build releaseFingerprint
#    and compare the jar's content with the last released artifact (expected: same classes).
# 7) After the import PR merges: the migration bot creates the annotated tag
#    migration/orders-api/baseline at the merge commit with version=<last release> and
#    fingerprint=<releaseFingerprint>. The orchestrator treats it as last(m) (10.4 step 0), so the
#    first release after import happens only on a real change, not because the build logic changed.
```

**Pre-migration patch lines.** Imported tags and branches point at the old single-module tree, which has no monorepo settings and cannot build here.
- The patch line of the **latest** release is cut from `migration/<module>/baseline` (identical code, monorepo build).
- **Older** maintained lines (for example `1.2.x` while `main` is on `1.4`) stay in the old repository, locked except for `maintenance/*`, until they reach end of life. Then the old repo is archived. The alternative, porting each old line onto the monorepo build, is allowed but done by hand.

- [Verified] `--to-subdirectory-filter` and `--tag-rename old:new` (with an empty `old`) exist as described [FILTER-REPO].
- [Verified] `git merge --allow-unrelated-histories` [GIT-MERGE].
- Old branches are not imported (step 3), so no branch renaming is needed.

**What happens to existing tags:**

| Old tag | New tag | Rationale |
|---|---|---|
| `v1.4.1` (SemVer) | `orders-api@1.4.1` | Continuity of the version history; the next release continues from the highest imported version. The *base for change detection* is `migration/<module>/baseline` |
| `1.4.1` (no `v`) | `orders-api@1.4.1` | Normalised |
| `release-2019-03`, `rc-…` | `legacy/orders-api/release-2019-03` | Preserved but outside the release namespace |
| Old repository tags | Unchanged in the archived repo | Provenance: old SHAs stay resolvable there |

- T4 tag names carry no line, so imported tags need no line decision. The tool re-creates each imported tag as an annotated tag with `migrated-from=<repo>@<old-sha>` and **no** `line=` entry, because the historical JDK is not known reliably. If audit requires it, the tool can add the JDK found in the old build file (Q5).
- The new tags point to **rewritten** commits, so their SHAs differ. The migration tool writes an `old-sha → new-sha` map into `migration/<module>.json`.

**History options:**

| Option | When |
|---|---|
| Full history via filter-repo (default) | Normal repos |
| Snapshot import (single commit), with the old repo archived as the history | Repos over 1 GB, LFS-heavy, or with secrets in history that need a separate purge |
| `git subtree add` | Not recommended: same result as filter-repo, with less tag control |

**Shared-library repositories.** Migrate a domain's shared libraries **before** the functions that use them.

1. Import each library repository into `shared/<lib>` with the same steps, using `--to-subdirectory-filter shared/<lib>`. Its old tags become `legacy/<lib>/<orig>`, because shared libraries are not released from the monorepo.
2. Replace the library's build with `plugins { id("company.shared-library") }` and its dependencies, mapped to `sharedLibs` aliases. Delete its `version`.
3. As each function is imported, replace its dependency `com.company:<lib>:<version>` with `monorepo.shared:<lib>`. The function now builds against the library's source on `main`. If it relied on an older library version, fix it in the import PR.
4. Versions already published to Artifactory stay there for consumers that have not migrated. When every consumer in the domain is in the monorepo, archive the old library repository.
5. A library that **other domains** also use stays in its own repository and keeps publishing; the monorepo consumes it like any external dependency (Q11).

### 17.3 Rollback

- Until **phase 4**, the old repository is **locked, not archived**. Its rulesets block pushes; they do not make it read-only.
- Rollback for a module:
  1. Unlock the old repo.
  2. Cherry-pick any monorepo commits for that module, using the SHA map.
  3. Re-enable the old pipeline.
  4. Continue the version from the last monorepo tag.
- Artifactory coordinates are unchanged by the migration, so consumers are unaffected.
- Archiving makes a repository read-only, and **does not redirect** [GH-ARCHIVE]. Each old README gets a pointer to the new location.

---

## 18. Consequences

**Positive**

- One build shape for the whole company. Tooling, docs and support are written once.
- Mixing JDK 21 and 25 fails the build with clear errors (five guards, all tested).
- CI cost tracks the change. Catalog and build-logic changes release only modules whose bytes change.
- Teams can move modules from JDK 21 to 25 one at a time, while patch streams for JDK 21 continue.
- Security floors and Gradle upgrades can be rolled out centrally.
- A library or platform-version bump is one change per domain, and a shared-library change is tested against every consumer before it merges.

**Negative**

- A new Platform-owned layer: convention plugins, orchestrator, migration tool, CI images. Estimate 2–3 FTE in phases 0–1 and 1 FTE ongoing [Assumption].
- Module names must be unique within a monorepo, and some will need renaming during migration.
- Every catalog is technically visible everywhere, so a lint is needed.
- Rewritten history changes commit SHAs, so a mapping file is needed for old provenance.
- More branches: one per maintained module and minor version.
- `shared/settings.gradle.kts` repeats the repository and catalog declarations of the root settings (included builds share no configuration).
- Shared libraries cannot be consumed outside the domain without a separate decision (Q11).
- The JVM line is not in the tag name; audits read it from the tag annotation.

**Neutral**

- Corporate plugins stay as they are; we add a contract (8.4).
- Gradle 10 will make the configuration cache the default; we already run with it.

---

## 19. Open questions

| # | Question | Default assumed here | Owner |
|---|---|---|---|
| Q1 | Do the existing jvm-v1/jvm-v2 plugins meet the contract in 8.4 (bytecode level, configuration cache, toolchain, Error Prone wiring, credentials, Gradle Module Metadata)? | Yes, or fixable within phase 0 | Plugin owners |
| Q2 | CI platform and runners (GitHub Actions? Jenkins?) | GitHub Actions, self-hosted images | CI platform |
| Q3 | GitHub plan (org rulesets need Team or Enterprise) and availability of immutable releases | Team or Enterprise | Dev productivity |
| Q4 | Maven `groupId` policy per domain, and whether artifactIds must stay identical to the old repos | Same coordinates as today | Architecture |
| Q5 | Do audit rules require the historical JDK on imported tags? | No (imported tags carry `migrated-from=` only) | Compliance |
| Q6 | Develocity licence (Build Scans, Predictive Test Selection, Setup Cache for configuration cache)? | No; open-source features only | Platform |
| Q7 | SBOM and provenance requirements for published functions | Out of scope; follow-up ADR | Security |
| Q8 | JDK vendor for CI images (Temurin, Zulu, Corretto…) | Temurin | Platform |
| Q10 | How do the corporate plugins bundle `shared/` libraries into the deployable (shaded jar, Lambda zip with `lib/`) and keep `monorepo.shared:*` out of the published POM and module metadata (contract item 10)? | They already build a self-contained deployable; metadata fix in phase 0 | Plugin owners |
| Q11 | Which shared libraries are used by more than one domain? Those stay in their own repositories and keep publishing, outside this ADR | Few; inventory in phase 0 | Architecture |
| Q9 | Deployment target runtime for JDK 25 functions | If AWS Lambda: `java25` is a managed runtime since Nov 2025, and `java21`/`java25` deprecate on 30 Jun 2029 [AWS-RUNTIMES] | Runtime platform |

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
| G-SHARING | Sharing build logic between subprojects: https://docs.gradle.org/current/userguide/sharing_build_logic_between_subprojects.html |
| G-ORG | Organizing Gradle projects: https://docs.gradle.org/current/userguide/organizing_gradle_projects.html |
| G-COMP | Composite builds: https://docs.gradle.org/current/userguide/composite_builds.html |
| G-PRECOMPILED | Precompiled script plugins: https://docs.gradle.org/current/userguide/implementing_gradle_plugins_precompiled.html |
| G-PLUGINS-INT | Using plugins (apply false, pluginManagement): https://docs.gradle.org/current/userguide/plugins_intermediate.html |
| G-IP | Isolated Projects: https://docs.gradle.org/current/userguide/isolated_projects.html |
| G-CC / G-CC-ENABLE | Configuration cache: https://docs.gradle.org/current/userguide/configuration_cache.html ; https://docs.gradle.org/current/userguide/configuration_cache_enabling.html |
| G-BUILD-ENV | Build environment properties: https://docs.gradle.org/current/userguide/build_environment.html |
| G-PERF | Improving performance: https://docs.gradle.org/current/userguide/performance.html |
| G-CACHE | Build cache: https://docs.gradle.org/current/userguide/build_cache.html |
| G-CACHE-USE | Build cache use cases: https://docs.gradle.org/current/userguide/build_cache_use_cases.html |
| G-CACHE-CONCEPTS | Build cache concepts: https://docs.gradle.org/current/userguide/build_cache_concepts.html |
| G-CACHE-JAVA | Caching Java projects: https://docs.gradle.org/current/userguide/caching_java_projects.html |
| G-CACHE-DEBUG | Debugging cache misses: https://docs.gradle.org/current/userguide/build_cache_debugging.html ; https://docs.gradle.org/current/userguide/common_caching_problems.html |
| G-WRAPPER | Gradle wrapper: https://docs.gradle.org/current/userguide/gradle_wrapper.html |
| G-CENTRAL-REPOS | Centralizing repositories: https://docs.gradle.org/current/userguide/centralizing_repositories.html |
| G-REPO-FILTER | Filtering repository content: https://docs.gradle.org/current/userguide/filtering_repository_content.html |
| G-SECURE-REPOS | Securing repositories (credentials): https://docs.gradle.org/current/userguide/securing_repositories.html |
| G-DEP-VERIFY | Dependency verification: https://docs.gradle.org/current/userguide/dependency_verification.html ; https://docs.gradle.org/current/userguide/securing_dependencies.html |
| G-LOCKING | Dependency locking: https://docs.gradle.org/current/userguide/dependency_locking.html |
| EP-INSTALL | Error Prone installation: https://errorprone.info/docs/installation |
| EP-REL / EP-243 | Error Prone releases: https://github.com/google/error-prone/releases ; v2.43.0: https://github.com/google/error-prone/releases/tag/v2.43.0 |
| EP-CI | Error Prone CI matrix: https://github.com/google/error-prone/blob/master/.github/workflows/ci.yml |
| EPG-README / EPG-REL | gradle-errorprone-plugin: https://github.com/tbroyer/gradle-errorprone-plugin ; releases: https://github.com/tbroyer/gradle-errorprone-plugin/releases |
| VERTX-3916 | Vert.x 3.9.16 announcement: https://vertx.io/blog/eclipse-vert-x-3-9-16/ ; https://vertx.io/ |
| ADOPTIUM / AZUL | https://adoptium.net/support/ ; https://www.azul.com/products/azul-support-roadmap/ |
| AWS-RUNTIMES | AWS Lambda runtimes: https://docs.aws.amazon.com/lambda/latest/dg/lambda-runtimes.html |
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

## Appendix B: Verification log

Environment: Gradle 9.9.4, macOS. Launcher JDK 25; daemon Zulu 21.0.9; toolchains Zulu 21 and OpenJDK 25.
Tests B1–B14 were run by the authors. An independent reviewer re-ran B1, B3, B10 and the task-selection check. B15–B18 were added after the review. After `shared/` became an included build, B1, B4, B7–B10, B13–B16, B19 and B20 were re-run on 2026-12-14 with the results below.

| Test | What | Result |
|---|---|---|
| B1 | `./gradlew build` on 2 jvm-v1 and 2 jvm-v2 modules plus 1 library in the `shared/` included build; function tests assert `Runtime.version().feature()` | Pass. Class-file major version: jvm-v1 = 65 (Java 21), jvm-v2 = 69 (Java 25), shared = 65 |
| B2 | Daemon JVM criteria `toolchainVersion=21` | `Daemon JVM: Compatible with Java 21 … (from gradle/gradle-daemon-jvm.properties)`; ran on Zulu 21 with launcher 25. `updateDaemonJvm` without download repositories fails: "No toolchain download repositories configured". One transient Kotlin DSL `ROOTS_RESOLUTION_ERROR` on the very first configuration; passed on retry. |
| B3 | Plugin classpath isolation (stand-ins use net.ltgt.errorprone 4.4.0 vs 5.2.0) | jvm-v1 modules load 4.4.0 and jvm-v2 modules load 5.2.0 in the same build |
| B4 | Module folder with no convention plugin | Fails: "Project :functions:jvm-v2:module-x is under ':functions:jvm-v2:' and must apply plugins { id("company.function.jvm-v2") }." Also found: a lifecycle action that captures a script-level value fails to serialise. |
| B5 | jvm-v1 module applies the jvm-v2 plugin | Fails: "…applies the jvm-v2 convention but is not under :functions:jvm-v2:" |
| B6 | JDK 22+ syntax in a jvm-v1 module | Fails: "unnamed variables are a preview feature and are disabled by default" |
| B7 | Module → module project dependency | Fails: ":functions:jvm-v1:module-b may not depend on project ':functions:jvm-v1:module-a'. Modules are independent; put shared code in shared/<lib> and depend on "monorepo.shared:<lib>"." |
| B8 | `shared/` (included build) set to JDK 25, consumed by jvm-v1 | Fails: "Dependency resolution is looking for a library compatible with JVM runtime version 21, but 'project ':shared:common-lib'' is only compatible with JVM runtime version 25 or newer." |
| B9 | `-Dorg.gradle.isolated-projects=true build` | Pass (incubating warning only). A warm build takes about 1 s. Re-run after the review fixes: pass. |
| B10 | Deprecations (`--warning-mode all`, configuration cache off so configuration runs) | One: `Configuration.setVisible` (removal in Gradle 11), from `net.ltgt.errorprone` 4.4.0, applied by the jvm-v1 stand-in |
| B11 | `clean` then `build` | 13 tasks from cache, 48 up to date. A jar rebuilt without cache is byte-identical (reproducible). |
| B12 | Bump the jvm-v1 catalog (Vert.x 3.9.16 → 3.9.15) | jvm-v1 `compileJava` UP-TO-DATE (compile avoidance), jvm-v1 tests re-run, jvm-v2 untouched |
| B13 | `releaseFingerprint` | Same in snapshot and release builds, and in a copy of the repo at another path. The catalog bump changes only the jvm-v1 modules. A change in the `shared/` included build changes all four. A build-logic edit that does not change bytes changes none. |
| B14 | `-p functions/jvm-v1 build`; `:shared:checkAll` and `:shared:common-lib:check` from the root; `scripts/catalog-lint.sh` | Line-scoped build ran no jvm-v2 task. Included-build tasks ran from the root. Lint passes. `:functions:jvm-v1:build` ran `buildEnvironment` instead (abbreviation match). |
| B15 | `:functions:jvm-v1:module-a:publish -Pcompany.release=true`; snapshot labels | Published `com/company/orders/module-a/1.4.2` (jar, POM, module file). Nothing for `common-lib`. **The POM and module file list `monorepo.shared:common-lib` with no version** (stand-in plugin), hence contract item 10. Non-release version `1.5.0-SNAPSHOT`; with `-Pcompany.snapshotBump=patch`, `1.4.3-SNAPSHOT`. |
| B16 | Shared tests on every consuming JDK, from a root `./gradlew build` | Root `check` → `:shared:checkAll` → `:shared:common-lib:test` (JDK 21) and `testOnJdk25` (JDK 25) |
| B17 | Folder `functions/jvm-v1/legacy-groovy` with only `build.gradle` | Fails: "'functions/jvm-v1/legacy-groovy' has no build.gradle.kts. Every folder under functions/jvm-v1 is a module." |
| B18 | Remote cache push against a local HTTP server, `--rerun-tasks` | `GRADLE_CACHE_PUSH` unset, empty or `false`: 0 PUTs. `true`: 35 PUTs |
| B19 | Shared-build guards | A folder `shared/bad-lib` without the convention fails: "Shared library :bad-lib must apply plugins { id("company.shared-library") }." A function applying `company.shared-library` fails: "…applies company.shared-library but is not a library of the shared/ included build". |
| B20 | A module with several functions | `module-a` holds `Handler` and `AuditHandler`; both are in one jar, tested together and released under one version |

## Appendix C: Claims with the lowest confidence

1. **Plugin classloader isolation between sibling projects (8.2).** This is empirical only (B3). No Gradle document guarantees it, and the whole plugin-isolation design depends on it. Keep B3 in the Gradle upgrade gate.
2. **Error Prone 2.54.0 on JDK 25 at scale.** Upstream CI tests JDK 25, but no release note declares JDK 25 support. We compiled only sample code.
3. **Toolchain identity in `JavaCompile` cache keys (12.2).** Whether a different JDK vendor or patch version causes cache misses is inferred. Confirm with `-Dorg.gradle.caching.debug=true` during the pilot.
4. **`ORG_GRADLE_PROJECT_artifactoryUsername` as the CI credential channel (14).** This is standard project-property behaviour, but no official document ties it to repository credentials.
5. **How the real corporate plugins bundle `shared/` libraries (contract item 10).** The stand-in shows the problem (B15), not the fix. The fix depends on how each plugin builds the deployable; confirm in phase 0 (Q10).
6. **Monorepo sizing limits (13)** and the cost and timeline estimates (1, 18). These are judgement, to be calibrated in the pilot.

## Appendix A: Complete build files of the reference skeleton

These are the exact files from this repository that were verified in Appendix B (Java sources and tests are not listed). The `corporate-plugins-stub/` build stands in for the two existing corporate plugins. In production, delete it and the `includeBuild("../corporate-plugins-stub")` line; the catalog coordinates then resolve from Artifactory.

### `settings.gradle.kts`

```kotlin
// settings.gradle.kts — Gradle 9.9.4, Kotlin DSL
// The only place that decides WHICH projects exist and WHERE versions/repositories come from.

pluginManagement {
    // Convention plugins (one artifact per JVM line, see build-logic/).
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
        // One catalog per JVM line + one for shared/ modules (section 9).
        create("jvmV1Libs") { from(files("gradle/jvm-v1.versions.toml")) }
        create("jvmV2Libs") { from(files("gradle/jvm-v2.versions.toml")) }
        create("sharedLibs") { from(files("gradle/shared.versions.toml")) }
    }
}

rootProject.name = "orders-domain-monorepo"

// ---------------------------------------------------------------------------
// shared/ is ONE included build holding all of the domain's shared libraries (section 5).
// Functions depend on them by coordinates, e.g. implementation("monorepo.shared:common-lib");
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
            // Module names must be unique across lines: they are the artifactId,
            // the tag (<module>@<semver>) and the maintenance-branch component (section 10).
            seen.put(dir.name, root)?.let { other ->
                throw GradleException("Module name '${dir.name}' exists in both '$other' and '$root'. Names must be unique.")
            }
            include(":${root.replace('/', ':')}:${dir.name}")
        }
}

// ---------------------------------------------------------------------------
// Guard: every function module MUST apply the convention plugin of its line.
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
# jvm-v1 line (JDK 21). Owned by: platform-build team + line owners (CODEOWNERS).
# Every version used by functions/jvm-v1/** and build-logic/conventions-jvm-v1 lives here.
[versions]
jdk = "21"
company-jvm-v1-plugin = "0.0.0-stub"   # PRODUCTION: the published version of the existing jvm-v1 corporate plugin
errorprone = "2.54.0"
vertx = "3.9.16"
junit = "5.14.5"

[libraries]
company-jvm-v1-plugin = { module = "com.company.gradle:jvm-v1-plugin", version.ref = "company-jvm-v1-plugin" }
errorprone-core = { module = "com.google.errorprone:error_prone_core", version.ref = "errorprone" }
vertx-bom = { module = "io.vertx:vertx-stack-depchain", version.ref = "vertx" }
vertx-core = { module = "io.vertx:vertx-core" }               # version from vertx-bom
vertx-web = { module = "io.vertx:vertx-web" }                 # version from vertx-bom
junit-bom = { module = "org.junit:junit-bom", version.ref = "junit" }
junit-jupiter = { module = "org.junit.jupiter:junit-jupiter" }
junit-launcher = { module = "org.junit.platform:junit-platform-launcher" }
```

### `gradle/jvm-v2.versions.toml`

```toml
# jvm-v2 line (JDK 25). Owned by: platform-build team + line owners (CODEOWNERS).
[versions]
jdk = "25"
company-jvm-v2-plugin = "0.0.0-stub"   # PRODUCTION: the published version of the existing jvm-v2 corporate plugin
errorprone = "2.54.0"
vertx = "5.2.4"
junit = "6.1.3"

[libraries]
company-jvm-v2-plugin = { module = "com.company.gradle:jvm-v2-plugin", version.ref = "company-jvm-v2-plugin" }
errorprone-core = { module = "com.google.errorprone:error_prone_core", version.ref = "errorprone" }
vertx-bom = { module = "io.vertx:vertx-stack-depchain", version.ref = "vertx" }
vertx-core = { module = "io.vertx:vertx-core" }
vertx-web = { module = "io.vertx:vertx-web" }
junit-bom = { module = "org.junit:junit-bom", version.ref = "junit" }
junit-jupiter = { module = "org.junit.jupiter:junit-jupiter" }
junit-launcher = { module = "org.junit.platform:junit-platform-launcher" }
```

### `gradle/shared.versions.toml`

```toml
# shared/ modules. Compiled with --release 21 so BOTH lines can consume them.
# Keep this catalog small: only what shared code needs, and nothing that differs by line.
[versions]
jdk = "21"
errorprone = "2.54.0"
errorprone-gradle-plugin = "5.2.0"
junit = "5.14.5"

[libraries]
errorprone-core = { module = "com.google.errorprone:error_prone_core", version.ref = "errorprone" }
errorprone-gradle-plugin = { module = "net.ltgt.gradle:gradle-errorprone-plugin", version.ref = "errorprone-gradle-plugin" }
junit-bom = { module = "org.junit:junit-bom", version.ref = "junit" }
junit-jupiter = { module = "org.junit.jupiter:junit-jupiter" }
junit-launcher = { module = "org.junit.platform:junit-platform-launcher" }
```

### `build-logic/settings.gradle.kts`

```kotlin
// build-logic/settings.gradle.kts
// Included build: does NOT inherit repositories or catalogs from the main build,
// so the same TOML files are re-declared here. One file per line remains the single source.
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

// SKELETON ONLY: stand-ins for the two existing corporate plugins.
// In production delete this line; the coordinates in the catalogs resolve from Artifactory.
includeBuild("../corporate-plugins-stub")
```

### `build-logic/conventions-base/build.gradle.kts`

```kotlin
plugins { `kotlin-dsl` }
// No third-party plugin dependencies: base code is line-neutral, so it can be shared
// by both line plugins without dragging either line's plugin versions along.
```

### `build-logic/conventions-base/src/main/kotlin/JvmLine.kt`

```kotlin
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
```

### `build-logic/conventions-base/src/main/kotlin/ReleaseFingerprint.kt`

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
```

### `build-logic/conventions-jvm-v1/build.gradle.kts`

```kotlin
plugins { `kotlin-dsl` }

dependencies {
    implementation(project(":conventions-base"))
    // The existing corporate jvm-v1 plugin. Its version lives ONLY in gradle/jvm-v1.versions.toml.
    implementation(jvmV1Libs.company.jvm.v1.plugin)
}
```

### `build-logic/conventions-jvm-v1/src/main/kotlin/company.function.jvm-v1.gradle.kts`

```kotlin
// company.function.jvm-v1 — the ONE plugin a functions/jvm-v1 module applies.
plugins {
    id("com.company.jvm-v1")   // existing corporate plugin: compilation, Error Prone, Artifactory publishing, JVM conventions
}

configureJvmLine(JvmLine.V1)
```

### `build-logic/conventions-jvm-v2/build.gradle.kts`

```kotlin
plugins { `kotlin-dsl` }

dependencies {
    implementation(project(":conventions-base"))
    // The existing corporate jvm-v2 plugin. Its version lives ONLY in gradle/jvm-v2.versions.toml.
    implementation(jvmV2Libs.company.jvm.v2.plugin)
}
```

### `build-logic/conventions-jvm-v2/src/main/kotlin/company.function.jvm-v2.gradle.kts`

```kotlin
// company.function.jvm-v2 — the ONE plugin a functions/jvm-v2 module applies.
plugins {
    id("com.company.jvm-v2")   // existing corporate plugin: compilation, Error Prone, Artifactory publishing, JVM conventions
}

configureJvmLine(JvmLine.V2)
```

### `build-logic/conventions-shared/build.gradle.kts`

```kotlin
plugins { `kotlin-dsl` }

dependencies {
    implementation(project(":conventions-base"))
    implementation(sharedLibs.errorprone.gradle.plugin)
}
```

### `build-logic/conventions-shared/src/main/kotlin/company.shared-library.gradle.kts`

```kotlin
// company.shared-library — a line-neutral Java library under shared/ (an included build).
// Built for JDK 21 (--release 21) so jvm-v1 (21) and jvm-v2 (25) can both consume it, and
// tested on 21 AND 25. NOT published and NOT versioned: functions consume it through
// included-build substitution and bundle it into their deployable (section 11).
plugins {
    `java-library`
    id("net.ltgt.errorprone")
}

configureJvmLine(JvmLine.SHARED)
```

### `functions/jvm-v1/module-a/build.gradle.kts`

```kotlin
plugins {
    id("company.function.jvm-v1")
}

dependencies {
    implementation(platform(jvmV1Libs.vertx.bom))
    implementation(jvmV1Libs.vertx.core)
    implementation("monorepo.shared:common-lib")   // shared/ included build, substituted by Gradle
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
    implementation("monorepo.shared:common-lib")   // shared/ included build, substituted by Gradle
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
    implementation("monorepo.shared:common-lib")   // shared/ included build, substituted by Gradle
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
    implementation("monorepo.shared:common-lib")   // shared/ included build, substituted by Gradle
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
// coordinates ("monorepo.shared:<lib>") and Gradle substitutes the project. Nothing is published.
// An included build inherits neither repositories nor catalogs, so both are declared again here
// from the same files: one source of truth per line.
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
        // sharedLibs for the libraries' own dependencies; the line catalogs only provide each
        // line's JDK, so shared code is tested on every JDK that consumes it.
        create("sharedLibs") { from(files("../gradle/shared.versions.toml")) }
        create("jvmV1Libs") { from(files("../gradle/jvm-v1.versions.toml")) }
        create("jvmV2Libs") { from(files("../gradle/jvm-v2.versions.toml")) }
    }
}

rootProject.name = "shared"

// Every folder with a build.gradle.kts is a shared library; adding one never edits this file.
file(".").listFiles { f -> f.isDirectory && !f.name.startsWith(".") && f.name != "build" && f.name != "gradle" }
    ?.onEach { dir ->
        if (!dir.resolve("build.gradle.kts").isFile) {
            throw GradleException("'shared/${dir.name}' has no build.gradle.kts. Every folder under shared/ is a library.")
        }
    }
    ?.sortedBy { it.name }
    ?.forEach { include(it.name) }

// Guard: every shared library applies the shared convention (same mechanism as the root build).
gradle.lifecycle.afterProject {
    if (path != ":" && !pluginManager.hasPlugin("company.shared-library")) {
        throw GradleException("Shared library $path must apply plugins { id(\"company.shared-library\") }.")
    }
}
```

### `shared/build.gradle.kts`

```kotlin
// shared/build.gradle.kts (root of the shared included build).
// checkAll lets the root build run every shared library's checks (tests on JDK 21 and 25):
// a root `./gradlew build` does not run tasks of included builds unless asked to.
val libraries = layout.projectDirectory.asFile
    .listFiles { f -> f.isDirectory && f.resolve("build.gradle.kts").isFile }
    .orEmpty().map { it.name }.sorted()

tasks.register("checkAll") {
    group = "verification"
    description = "Runs check in every shared library."
    dependsOn(libraries.map { ":$it:check" })
}
```

### `shared/common-lib/build.gradle.kts`

```kotlin
// A shared library: no version, never published. Functions use it as "monorepo.shared:common-lib".
plugins {
    id("company.shared-library")
}
```

### `scripts/catalog-lint.sh`

```bash
#!/usr/bin/env bash
# Fails if a module references another JVM line's catalog. Gradle makes every catalog
# visible to every project, so this lint enforces the per-line boundary (ADR-0001 §9.2).
set -euo pipefail
cd "$(dirname "$0")/.."
fail=0
check() { # <dir> <forbidden accessor>
  if [ -d "$1" ] && grep -RIn --include='*.gradle.kts' "$2\." "$1"; then
    echo "ERROR: $1 must not use catalog '$2'"; fail=1
  fi
}
check functions/jvm-v1 jvmV2Libs
check functions/jvm-v2 jvmV1Libs
check shared jvmV1Libs
check shared jvmV2Libs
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

### `corporate-plugins-stub/settings.gradle.kts`

```kotlin
// SKELETON ONLY. Simulates the two existing corporate plugins so the skeleton builds offline from Artifactory.
// Deliberately uses DIFFERENT net.ltgt.errorprone plugin versions per line to prove classpath isolation.
dependencyResolutionManagement {
    repositories { gradlePluginPortal(); mavenCentral() }
}
rootProject.name = "corporate-plugins-stub"
include("jvm-v1-plugin", "jvm-v2-plugin")
```

### `corporate-plugins-stub/jvm-v1-plugin/build.gradle.kts`

```kotlin
plugins { `kotlin-dsl` }
group = "com.company.gradle"
version = "0.0.0-stub"
dependencies {
    implementation("net.ltgt.gradle:gradle-errorprone-plugin:4.4.0")
}
```

### `corporate-plugins-stub/jvm-v1-plugin/src/main/kotlin/com.company.jvm-v1.gradle.kts`

```kotlin
// STAND-IN for the existing corporate jvm-v1 plugin.
import net.ltgt.gradle.errorprone.errorprone

plugins {
    java
    id("net.ltgt.errorprone")
    `maven-publish`
}

java { withSourcesJar() }

tasks.withType<JavaCompile>().configureEach {
    options.errorprone.disableWarningsInGeneratedCode.set(true)
}

// Proof of classpath isolation (read by the skeleton's verification step).
tasks.register("printErrorPronePluginJar") {
    val jar = net.ltgt.gradle.errorprone.ErrorPronePlugin::class.java.protectionDomain.codeSource.location.path.substringAfterLast('/')
    val projectPath = project.path
    doLast { println("$projectPath -> $jar") }
}

publishing {
    publications { create<MavenPublication>("function") { from(components["java"]) } }
    repositories {
        maven {
            name = "artifactory"
            // Real plugin: Artifactory URL + credentials(PasswordCredentials::class) -> artifactoryUsername / artifactoryPassword
            url = uri(providers.gradleProperty("company.artifactory.url")
                .orElse(isolated.rootProject.projectDirectory.dir("build/fake-artifactory").asFile.toURI().toString()).get())
        }
    }
}
```

### `corporate-plugins-stub/jvm-v2-plugin/build.gradle.kts`

```kotlin
plugins { `kotlin-dsl` }
group = "com.company.gradle"
version = "0.0.0-stub"
dependencies {
    implementation("net.ltgt.gradle:gradle-errorprone-plugin:5.2.0")
}
```

### `corporate-plugins-stub/jvm-v2-plugin/src/main/kotlin/com.company.jvm-v2.gradle.kts`

```kotlin
// STAND-IN for the existing corporate jvm-v2 plugin.
import net.ltgt.gradle.errorprone.errorprone

plugins {
    java
    id("net.ltgt.errorprone")
    `maven-publish`
}

java { withSourcesJar() }

tasks.withType<JavaCompile>().configureEach {
    options.errorprone.disableWarningsInGeneratedCode.set(true)
}

// Proof of classpath isolation (read by the skeleton's verification step).
tasks.register("printErrorPronePluginJar") {
    val jar = net.ltgt.gradle.errorprone.ErrorPronePlugin::class.java.protectionDomain.codeSource.location.path.substringAfterLast('/')
    val projectPath = project.path
    doLast { println("$projectPath -> $jar") }
}

publishing {
    publications { create<MavenPublication>("function") { from(components["java"]) } }
    repositories {
        maven {
            name = "artifactory"
            // Real plugin: Artifactory URL + credentials(PasswordCredentials::class) -> artifactoryUsername / artifactoryPassword
            url = uri(providers.gradleProperty("company.artifactory.url")
                .orElse(isolated.rootProject.projectDirectory.dir("build/fake-artifactory").asFile.toURI().toString()).get())
        }
    }
}
```
