# ADR-0001: Gradle monorepo standard for domain function repositories (jvm-v1 on JDK 21, jvm-v2 on JDK 25)

| | |
|---|---|
| **Status** | Proposed (revision 2) |
| **Date** | 2026-12-15 (revision 1: 2026-12-14) |
| **Deciders** | Principal Architects (Build & Release), VP Technology, Platform Build team lead, Security Architecture |
| **Consulted** | Owners of the jvm-v1 and jvm-v2 platform plugins, Artifactory administrators, CI platform team, one pilot domain lead per platform version |
| **Scope** | All JVM function repositories (about 6,000) and the shared-library repositories of the same domains |
| **Supporting documents** | [Implementation guide](../architecture/gradle-monorepo-implementation-guide.md) (layout, plugin contract, release workflow, CI, migration procedure, verification log) · [Release fingerprint proposal](../proposals/release-fingerprint.md) (parked) |
| **Reference implementation** | This repository. It predates revision 2 in four points; see section 9. |

## Summary

Each business domain consolidates its function repositories and shared-library repositories into **one Gradle multi-project build**. Function modules and shared libraries are subprojects. A module declares its **platform version** (jvm-v1 = JDK 21, jvm-v2 = JDK 25) by its folder and by the one **published convention plugin** it applies. That plugin applies the existing platform plugin and owns the JDK, the compiler release level and the monorepo guards. Dependency versions live in **one version catalog per platform version**. Each module is **versioned independently**: the release tag `<module>@<semver>` is the only source of truth for its version. Owning teams start releases. `main` releases major and minor versions, and `maintenance/<module>/<X.Y>.x` branches release patches.

Decision requested: approve the standard, fund phase 0 (foundations) and phase 1 (pilot with two domains), and accept the reference-implementation changes in section 9 as a phase 0 exit criterion.

---

## 1. Context and problem statement

**Today.** About 6,000 function repositories each hold one deployable (one or more function handlers) and publish one versioned artifact to Artifactory through the platform plugin of their platform version. Each domain also has several shared-library repositories, which publish libraries that every consumer then bumps by hand. Every repository has its own Gradle wrapper, copied build logic, dependency declarations, CI pipeline and tags.

**The cost of that model.**

- A library bump, platform-plugin upgrade or CVE fix is the same change repeated in every repository, with a separate review, pipeline and release for each. Repositories drift apart and are patched at different speeds.
- A shared-library change needs a publish step, then a bump in every consumer, then a release of every consumer. A breaking change is discovered only after the library is published.
- Governance (branch protection, code owners, scanning) and Gradle upgrades are configured per repository.

**Two platform versions must coexist for several years.**

| Platform version | JDK | Typical stack | Status |
|---|---|---|---|
| jvm-v1 | 21 (LTS) | Vert.x 3.9 (end of life upstream since 2022 [VERTX-3916]) | Sunset path; modules move to jvm-v2 one at a time |
| jvm-v2 | 25 (LTS) | Vert.x 5 and current libraries | Target |

Each platform version has an existing **platform plugin**. It owns compilation settings, static analysis, the fat jar and publishing to Artifactory. This ADR does not replace those plugins. It integrates them.

**The question.** What repository and build architecture lets each domain build, test and release many independently versioned functions on two JDKs, keeps the JDKs and their plugin stacks from leaking into each other, and can be rolled out across about 6,000 repositories with central governance?

## 2. Decision drivers

**Goals**

| ID | Goal |
|---|---|
| G1 | One repository layout and one build architecture for every domain, so that tooling, documentation and support are written once. |
| G2 | Hard isolation between platform versions: compiler level, JDK API, runtime, dependency consumption and plugin classpath. |
| G3 | Minimal per-module build code. A module declares its platform version and its own dependencies, and nothing else is required. |
| G4 | Dependency versions declared once per platform version per domain, readable by people and updatable by bots. Platform-level choices (JDK, platform plugin, security floors) changed centrally. |
| G5 | Independent semantic versioning per module, with immutable, auditable release records. The owning team decides when a module is released and what kind of release it is. |
| G6 | CI cost that grows with the size of the change, not with the size of the repository. |
| G7 | A safe, reversible migration that keeps history and version continuity. |
| G8 | Supply-chain controls that hold by default, with no privileged write path to protected branches. |

**Constraints**

- C1: Company release policy: `main` produces MAJOR and MINOR releases only, and `maintenance/*` branches produce PATCH releases only.
- C2: The existing platform plugins are integrated as they are, subject to a short compatibility contract (D6).
- C3: Gradle with the Kotlin DSL. JDK 25 needs Gradle 9.1.0 or later [G-COMPAT].
- C4: Artifact coordinates of existing functions must not change, because consumers and deployment tooling depend on them.

**Non-goals**

- One company-wide monorepo.
- Publishing shared libraries. Libraries used by more than one domain stay in their own repositories (Q5).
- Deployment and runtime orchestration after Artifactory.
- Choosing a CI vendor. Examples assume GitHub and GitHub Actions (Q2).
- Automatic detection of which modules need a release ([release fingerprint proposal](../proposals/release-fingerprint.md), parked).

## 3. Decision

Terms used throughout:

- **Module:** one deployable, holding one or more functions, released under one version. It corresponds to one of today's function repositories.
- **Shared library:** code used by several modules of the same domain. It is built from source and bundled into each consumer's fat jar.
- **Platform version:** jvm-v1 or jvm-v2. It fixes a module's JDK, platform plugin and dependency catalog.
- **Convention plugin:** a company-owned Gradle plugin that applies and configures the platform plugin and the monorepo rules.

### 3.1 Repository and build structure

**D1. One monorepo per business domain.** Domains are more stable than team structures. To begin with, each domain monorepo has one owning team. Domains shared by several teams are deferred (Q6). A monorepo has a soft limit of about 150 modules or about 40 regular contributors, to be calibrated in the pilot. Beyond that limit the domain is split. Small domains get the same layout, because uniformity (G1) matters more than the small fixed cost.

**D2. One Gradle multi-project build per monorepo, with function modules and shared libraries as subprojects.**

- Layout: `functions/<platform>/<module>`, `shared/common/<lib>` and `shared/<platform>/<lib>`. Settings discovers projects from these folders, so adding a module never edits a shared file.
- The root project holds no build logic: no `allprojects {}` or `subprojects {}`. Gradle's best practices discourage these blocks, and they are incompatible with Isolated Projects [G-BP-GENERAL][G-IP].
- Build scripts use the Kotlin DSL. Module names are unique in the monorepo, because a module name is the artifactId, the tag stem and the maintenance-branch component.

*Rationale.* Gradle describes the multi-project build as "the standard in Gradle" [G-ORG]. A single build gives one configuration (repositories, catalogs, build cache), one configuration cache, one IDE import and one `./gradlew build` that tests a shared-library change against every consumer. Composite (included) builds are designed for builds that "can also be worked on in isolation", and included builds "do not share any configuration" [G-COMP]. Neither property is wanted here: the platform versions and the shared code are developed, tested and governed together.

*Change from revision 1.* Revision 1 put `shared/` in a separate included build. Shared libraries are never published and are versioned with their consumers, so an included build added a second settings file with duplicated repository and catalog declarations, a second set of guards, explicit wiring so that the root `check` runs shared tests, and artificial Maven coordinates used only for substitution. As subprojects they need none of these. If a library is later promoted to a published, cross-domain library, its consumers change one dependency line each.

**D3. Build logic is published as versioned convention plugins.**

- Platform Build publishes to Artifactory:
  - one project convention plugin per platform version (`company.function.jvm-v1`, `company.function.jvm-v2`);
  - shared-library convention plugins (`company.shared.common`, `company.shared.jvm-v1`, `company.shared.jvm-v2`);
  - one settings plugin for repositories, catalogs, the build cache, project discovery and guards.
- A monorepo pins one version of this plugin set. Renovate (or the company equivalent) proposes upgrades.
- During the pilot only, the same plugins live in an in-repository `build-logic` included build, so they can change quickly. They are published, with the same plugin IDs, before any phase 3 wave starts. `buildSrc` is not used.

*Rationale.* Copying build logic into hundreds of repositories recreates the drift this ADR removes. Gradle recommends an included `build-logic` build over `buildSrc` [G-BP-STRUCT], and publishing its plugins is a direct step from that layout. Published plugins also remove the Kotlin DSL compilation of build logic from every cold CI run.

**D4. A module declares its platform version twice: by its folder and by the one convention plugin it applies. The build rejects any disagreement.**

- A module under `functions/jvm-v1/` must apply `company.function.jvm-v1`, and likewise for jvm-v2. A settings-level guard fails the build if a module applies no convention plugin or the wrong one.
- The platform version determines the JDK, the platform plugin and its version, the catalog, and the shared areas the module may use. **The published convention plugin release defines this mapping. Repository files cannot override it.** A domain therefore cannot make jvm-v1 compile for another JDK, or pin a platform plugin that the platform owners do not support.
- Moving a module from jvm-v1 to jvm-v2 is a folder move and a plugin change, released as a new MAJOR version. Coordinates do not change, because the groupId comes from a repository-level property and the artifactId from the module name, never from the path (C4).

*Rationale.* An explicit `plugins {}` line is visible, navigable in the IDE, and the only mechanism that keeps the two platform plugins on separate classpaths (D6). The folder makes the platform version visible in the tree, in CODEOWNERS and in CI path rules. The guard makes the duplication safe. Applying plugins automatically by path from settings was tested and rejected: it puts both platform plugins on the settings classloader, which is the parent of every project's classloader, and isolation is lost [G-IP] (verification B22).

*Change from revision 1.* Revision 1 read the JDK version and the platform-plugin version from each repository's TOML catalog, so every domain could edit them. Ownership of both moves to the convention plugin release (G4).

### 3.2 JDK and plugin isolation

**D5. Each project compiles and tests on its platform version's JDK through Gradle toolchains. `--release` is set explicitly. Gradle itself runs on a separately pinned daemon JVM.**

| Layer | Mechanism | What it prevents |
|---|---|---|
| Compile and test JDK | Java toolchain per project, set by the convention plugin [G-TOOLCHAINS] | Building or testing on the wrong JDK. Test tasks follow the toolchain. |
| Language level and JDK API | `options.release` set explicitly | Code that uses newer language features or JDK APIs. Gradle passes only `-source`/`-target` when a toolchain is set (verified, B21), and these do not check API use. Gradle recommends `--release` for strict cross-compilation [G-TOOLCHAINS]. |
| Consumption | Gradle's `org.gradle.jvm.version` variant attribute [G-VARIANT-ATTR] | A JDK 21 project consuming JDK 25 bytecode (verified, B8). `disableAutoTargetJvm()` is forbidden. |
| Cross-platform shared code | Shared-area fence in the convention plugins (D7) | A jvm-v2 module using jvm-v1-only code. The JVM attribute does not catch this case, because JDK 21 bytecode runs on JDK 25. |
| Gradle runtime | Daemon JVM criteria, `gradle/gradle-daemon-jvm.properties` [G-DAEMON] | Build logic depending on whichever JDK the developer's shell happens to use. |

- **Daemon JVM = the lowest active platform JDK (21 today).** Platform plugins run inside the daemon, so they must target that level or lower (D6). The daemon moves forward when the oldest platform version retires.
- **JDK provisioning: pre-installed, never downloaded implicitly.** CI images carry every active platform JDK from one vendor, and `auto-download` is disabled. Gradle's public download resolver (Foojay) is not used in CI. Before phase 3, Platform delivers an internal toolchain resolver that serves approved JDK archives from Artifactory [G-TOOLCHAIN-PLUGINS]. Until then, developers install both JDKs. A single platform version can still be built on its own with one JDK.

**D6. Platform plugins of different platform versions stay on separate classpaths, and their owners meet a compatibility contract.**

- Each convention plugin is a separate artifact that depends on exactly one platform plugin. No platform-specific plugin is ever applied to the root project or to any common parent project. Gradle resolves a project's `plugins {}` requests into a classloader scope that inherits from its parent's scope, with the settings scope as the parent of all [G-IP]. Sibling projects of different platform versions therefore load their own platform plugin's dependencies (verified, B3: two conflicting Gson versions loaded side by side in one build).
- **This behaviour is described by Gradle, not guaranteed as a compatibility promise.** The B3 test is part of Platform's Gradle-upgrade gate. If it ever fails, the fallback is a composite build with one included build per platform version (alternative A2). Included builds do not share plugins or configuration [G-COMP].
- **Contract for the platform plugins** (details in the implementation guide):
  1. They run on the daemon JVM (bytecode level 21 or lower).
  2. They are configuration-cache compatible.
  3. They do not override the toolchain or the release level.
  4. They do not configure other projects (`allprojects`/`subprojects`).
  5. They put no volatile data (timestamp, build number, version) inside archives.
  6. They publish Gradle Module Metadata.
  7. They build the fat jar from the runtime classpath.
  8. They take group and version from the project.
  9. Their build services have names unique to the platform version, because a service registered from two classloaders under one name collides.

### 3.3 Shared code

**D7. Shared code is split into three areas, consumed from source and never published.**

| Area | Contains | Compiled for | Tested on | May be used by |
|---|---|---|---|---|
| `shared/common` | JDK-only code: no third-party runtime dependencies | Lowest active platform JDK | Every active platform JDK | Every module and every shared library |
| `shared/jvm-v1` | Code tied to jvm-v1 libraries (for example Vert.x 3) | JDK 21, jvm-v1 catalog | JDK 21 | jvm-v1 modules and `shared/jvm-v1` |
| `shared/jvm-v2` | Code tied to jvm-v2 libraries (for example Vert.x 5) | JDK 25, jvm-v2 catalog | JDK 25 | jvm-v2 modules and `shared/jvm-v2` |

- Function modules never depend on other function modules. Code they share moves to `shared/`.
- The convention plugins enforce the allowed project dependencies. A violation fails the build with a message that names the allowed areas.
- Each module's fat jar bundles the shared libraries it uses, through contract item 7.
- `shared/common` is JDK-only so that one version of a third-party library is never chosen by two catalogs at once. Gradle's conflict resolution picks the higher version, and a catalog does not enforce its versions [G-CATALOGS]. A library that needs a framework goes into the area of its platform version. Framework-dependent code needed by both platform versions exists once per area.

*Rationale.* jvm-v1 and jvm-v2 use incompatible framework versions, so framework-bound code cannot be shared across them. JDK-only code can be, provided it is compiled for the oldest JDK and tested on every JDK that runs it.

*Consequence: code is shared "at head".* A shared-library change must keep every consumer building and passing its tests in the same pull request. A module's next release ships every shared change merged since its last release. This is the intended trade-off: integration is continuous instead of version-pinned. In a single-team domain (D1) the owner reviews both sides of the change.

### 3.4 Dependency and plugin versions

**D8. One version catalog per platform version per domain, a company security floor, and no versions in module build files.**

- `gradle/jvm-v1.versions.toml` and `gradle/jvm-v2.versions.toml` hold every library and extra-plugin version used by that platform version's modules and shared libraries. Modules reference catalog entries and never write versions, including for extra plugins applied with `alias(...)`.
- `shared/common` has no runtime dependencies, so it needs no catalog. Its test dependencies come from the convention plugin.
- **Catalogs cannot be scoped:** every catalog is visible to every project in the build [G-CATALOGS]. A CI lint rejects a jvm-v1 path that references the jvm-v2 catalog, and the reverse. The `--release` level and the JVM attribute catch most consequences of a mistake that gets past the lint.
- **Security floors:** Platform and Security publish one Java platform (BOM) per platform version with minimum versions of CVE-relevant libraries. The convention plugin applies it with `platform()`, not `enforcedPlatform()`. A floor raises versions but never pins them down [G-PLATFORMS]. One floor release, picked up through the convention plugin version, raises the floor across every domain.
- No dependency locking by default. Catalog versions are exact and floors are monotonic. Locking is reserved for modules that need dynamic versions [G-LOCKING].

*Rationale.* The two platform versions mostly use different library versions (Vert.x 3.9 against 5.x). Separate catalogs make each upgrade an explicit decision per platform version, with independent ownership and review. A library used on both platform versions appears in both files, and that duplication is intentional: it is two decisions. Renovate updates both files in one pull request when a fix applies to both. The rejected alternatives are covered in section 4.

### 3.5 Versioning, tagging, branching and release

**D9. The release tag is the single source of truth for a module's version. The version is never committed to a file.**

- The release workflow computes the next version from the highest `<module>@*` tag reachable from the branch's HEAD, creates the tag, and builds from it. The tag's version is passed into the build when the artifact is published.
- Builds that are not releases (local, PR, branch) use a fixed non-release version. They are never published: only tag builds, running under the CI release identity, may deploy to the release repository.
- Release notes are generated from the merged pull requests and stored in the tag annotation and in the hosting platform's release entry.

*Rationale.* In revision 1 the version lived in each module's `gradle.properties` and a release bot committed the bump directly to `main` and maintenance branches. That required:

- a bot identity allowed to bypass branch protection on every monorepo, a high-value target at this scale;
- a second source of truth that had to be cross-checked against tags;
- a check that blocks people from editing the file;
- serialised releases per repository, to avoid commit races.

Revision 1's stated benefit, that the version is visible in review, did not hold, because the bot's commit was not reviewed. Deriving the version from tags removes the bypass, the consistency check and the race. Tag-derived versioning is an established Gradle pattern [AXION]. The cost: a developer reads a module's current version from tags or from Artifactory, not from a file, and the release job needs the repository's tags (PR builds do not).

**D10. Release tags are `<module>@<MAJOR>.<MINOR>.<PATCH>`, annotated, signed by the release identity and immutable.**

- The annotation records the module, platform version, JDK, artifact coordinates, source branch, release type and requester.
- Only function modules are tagged. Shared libraries are not released.
- Tag rulesets restrict creation, update and deletion of tags to the release and migration identities [GH-RULESETS].

*Rationale.*

- The tag stem never changes for the life of the module, including when it moves to another platform version, so `orders-api@*` finds every release.
- Module names are `[a-z0-9-]+`, so `@` is an unambiguous separator. With `<module>-v<semver>`, a module named `api-v2` makes the tag ambiguous.
- Tag names have no `/`, so git's ref-hierarchy restriction does not apply [GIT-REFFMT].
- The format is the default for independently versioned packages in Lerna [LERNA].
- Putting the platform version in the SemVer string was rejected. Build metadata (`+jdk21`) does not affect precedence, and a pre-release suffix (`-jdk21`) sorts below the release [SEMVER].
- Trade-off: the platform version is not in the tag name. It is recorded in the immutable annotation and in the module's folder at the tagged commit.

**D11. Releases are started by the owning team, per module, under the branch policy (C1).**

- The team runs the company release workflow with two inputs: the module and the release type.
  - On `main` only `major` and `minor` are accepted.
  - On `maintenance/<module>/<X.Y>.x` only `patch` is accepted, and only for that module.
- Maintenance branches are created only by the release identity, from a monorepo release tag or from the module's migration baseline. They are never deleted. At end of life they are locked.
- Fixes go forward first (on `main`) and are back-ported with `cherry-pick -x`.
- **Security escalation:** when a fix merged into a catalog, floor or shared library is not released within the Security SLA, Security or Platform may run the same release workflow for the affected module. The default release type is `minor` on `main` and `patch` on the module's supported maintenance line. Nothing else is released automatically.
- The workflow is built in-house. No evaluated tool (release-please, axion-release, JReleaser, semantic-release) combines a release type chosen by the team, the branch policy and per-module tags in one repository without a second state file [RP][AXION][JRELEASER]. It is small, stateless and re-runnable. A tag without a published artifact is detected and re-published.

*Rationale.* Teams already decide their own releases today. Automatic releases on every change would publish byte-identical artifacts after shared-file edits (see the parked fingerprint proposal). The escalation path closes the main gap of team-triggered releases at company scale: a merged security fix that is never shipped (R5).

### 3.6 CI, build performance and supply chain

**D12. Build correctness comes from Gradle's incremental build and the build cache. Selecting projects by changed paths is only an optimisation.**

- `org.gradle.caching`, `org.gradle.configuration-cache` and `org.gradle.parallel` are enabled in every monorepo [G-BUILD-ENV]. The configuration cache is required, and all convention code must also be compatible with Isolated Projects. Enabling Isolated Projects is optional while it is incubating [G-IP].
- PR builds run `./gradlew build` and rely on up-to-date checks, compile avoidance and the remote cache to skip unaffected work (verified, B11 and B12). Gradle has no built-in "affected projects" feature. Platform adds path-based task selection to the reusable workflow only if telemetry shows configuration time above about 20% of PR build time, because a wrong path map silently skips needed work, whereas a cache hit is always correct.
- **Remote cache trust:** only CI builds of protected branches write to the cache. PR builds and developers read only [G-CACHE-USE]. This is enforced server-side with separate credentials. A client-side flag alone would let a PR that edits the build push poisoned entries.
- Tasks must be relocatable and free of volatile inputs. The cache is partitioned per domain with quotas, and its hit rate and task avoidance are measured per repository.

**D13. Supply-chain controls are part of the standard.**

- Repositories are declared only centrally (`RepositoriesMode.FAIL_ON_PROJECT_REPOS`), through Artifactory [G-CENTRAL-REPOS]. Internal groups resolve only from internal repositories (`exclusiveContent`), which prevents dependency confusion [G-REPO-FILTER].
- The wrapper distribution is pinned by SHA-256 and served from Artifactory, and the wrapper JAR is validated in CI [G-WRAPPER].
- Dependency verification (SHA-256 checksums for every configuration, including plugins) is enabled from phase 2, once the dependency bot regenerates the metadata on every bump [G-DEP-VERIFY].
- Only the CI release identity can publish to the release repository or create release tags. No identity may bypass branch protection (D9).
- SBOM and provenance attestation are deferred to a follow-up ADR (Q4).

### 3.7 Platform lifecycle and Gradle governance

**D14. Platform versions and the Gradle version are governed centrally, with explicit lifecycle rules.**

- **One company Gradle version** (9.9.4 at the time of writing [G-RELEASES]), with a support window of N-1 minor versions. Platform validates each new release against the reference implementation and its verification suite, including the isolation test B3. Renovate then rolls it out in waves (10%, 50%, 100%).
- **Adding a platform version** (for example jvm-v3 on the next LTS JDK) requires:
  - a Gradle version that supports that JDK [G-COMPAT];
  - a new convention plugin, catalog, folder and shared area;
  - a platform-plugin release that runs on the current daemon JVM.

  No existing module changes. `shared/common` gains one more JDK to test on.
- **At most two platform versions accept new modules.** Any older version is in sunset, with a published retirement date and a migration plan. This bounds the test matrix of `shared/common` and the number of JDKs in CI images and on developer machines.
- **Retiring a platform version** removes its convention plugin, catalog, folder and shared area, and raises the daemon JVM and the `shared/common` compile level to the next-lowest JDK.

---

## 4. Alternatives considered

Scores are not given: the comparison rests on the stated reasons and the cited evidence.

**Repository and build structure**

| Alternative | Why not chosen |
|---|---|
| A1. Keep one repository per module (status quo) | Fails G1, G4, G6 and the drivers in section 1. It is the problem being solved. |
| A2. Composite build per domain: one included build per platform version, plus a shared build | Gradle documents this "monorepo layout" for independently developed builds [G-COMP]. It gives true catalog scoping and structural plugin isolation. Settings, repositories, cache and catalog declarations are duplicated per build, aggregate tasks must be wired by hand, and `shared/common` must become a third build. The isolation it adds is already achieved by D5 to D7. **Kept as the fallback** if plugin isolation (D6) or catalog misuse becomes a real incident class. |
| A3. Separate repository per platform version per domain | Strongest isolation. Moving a module between platform versions becomes a cross-repository move with history surgery. Shared code would have to be published, and governance overhead doubles. |
| A4. One company-wide monorepo | Clone size, CI scale and ownership at about 6,000 modules need tooling the company does not have (virtual file systems, distributed builds). Domain boundaries give most of the benefit. |
| A5. `shared/` as an included build (revision 1) | Works and was verified, but adds a second settings file, duplicated declarations, explicit check wiring and substitution-only coordinates for code that is never built independently. See D2. |

**Build logic and plugin application**

| Alternative | Why not chosen |
|---|---|
| B1. `buildSrc` | Any change invalidates the whole build, and all build logic shares one classpath [G-BP-STRUCT]. |
| B2. In-repository `build-logic` copied from a template (permanently) | Copies drift across hundreds of repositories. Accepted for the pilot only. |
| B3. Git submodule for build logic | Adds submodule friction and a hidden pin. It gives nothing that a published plugin version lacks. |
| B4. A settings plugin applies plugins by path (no `plugins {}` line in modules) | Both platform plugins land on the settings classloader, the parent of every project, and isolation is lost (verified, B22). It also hides where configuration comes from. |
| B5. Modules apply the platform plugin directly, plus copied glue | The duplication this ADR removes. |

**Version catalogs**

| Alternative | Why not chosen |
|---|---|
| C1. One catalog with version-suffixed aliases (`vertx-v1`, `vertx-v2`) | One file with two owners causes merge contention and blurs ownership, and nothing prevents cross-use. |
| C2. Centrally published catalogs only (`from("group:artifact:version")`) [G-CATALOG-PLUGIN] | Every new library needs a central release, so domains lose local control. The security-floor BOM gives central control where it matters. Revisit if domain catalogs drift harmfully. |
| C3. A third catalog for `shared/common` (revision 1) | Its libraries could silently upgrade a platform catalog's versions through conflict resolution. Removed by making `shared/common` JDK-only (D7). |

**Version source of truth**

| Alternative | Why not chosen |
|---|---|
| V1. Version in `gradle.properties`, committed by a release bot (revision 1) | Needs a branch-protection bypass, a second source of truth and serialised releases. See D9. |
| V2. Version in `gradle.properties`, bumped by a release pull request (release-please style) | No bypass, but every release is a reviewed PR, and concurrent releases conflict on the same files. Adds latency and noise for teams that release often, and keeps two sources of truth. |
| V3. Conventional-commit-driven automatic versioning | The release type is inferred from commit messages instead of chosen by the team. This conflicts with G5. |

**Tags:** `<platform>/<module>/v<semver>` changes the stem when a module moves to another platform version and is subject to ref-hierarchy conflicts. `<module>/v<semver>` is also subject to ref-hierarchy conflicts. `<module>-v<semver>` can be ambiguous. Platform-in-SemVer variants break precedence. See D10.

**Branching:** `maintenance/<platform>/<module>/<X.Y>.x` is redundant with the tag annotation and changes when a module moves. Release trains per platform version break independent versioning. Patching from `main` violates C1.

## 5. Consequences

**Positive**

- One build shape across the company: tooling, CI templates, documentation and support are written once.
- A library, platform-plugin, floor or Gradle bump is one change per domain. Platform-level changes are one convention-plugin version.
- A shared-library change is built and tested against every consumer before it merges.
- Mixing JDK levels, platform plugins or platform-specific shared code fails the build with an explicit message.
- Modules move from JDK 21 to JDK 25 one at a time, and the jvm-v1 patch line of each module stays available.
- No identity can bypass branch protection. Release records are immutable tags.
- CI execution cost follows the change. Unaffected work is up to date or comes from the cache.

**Negative**

- Platform Build takes on a new product to own: convention and settings plugins, release workflow, migration tool, CI images, toolchain resolver and floors. Estimate: 2–3 FTE in phases 0–1, 1 FTE ongoing [Assumption].
- Shared code lives at head: a shared change must keep every consumer green, and a module's next release ships all shared changes since its previous release.
- All catalogs are visible to all projects, so cross-platform use is caught by a lint, not by Gradle.
- Framework-dependent shared code is duplicated per platform version.
- A module's version is not in a file. It is read from tags or Artifactory.
- One maintenance branch per maintained module and minor version.
- Clone size, configuration time and CI wall-time grow with the monorepo. The soft size limit (D1) and measurement handle this.
- Developers need both JDKs installed until the internal toolchain resolver ships.
- Plugin isolation between sibling projects rests on described Gradle behaviour, not on a documented guarantee (R2).
- History rewriting during migration changes commit SHAs. A mapping file keeps provenance traceable.

**Neutral**

- The platform plugins keep their responsibilities. A contract is added (D6).
- Gradle does not enable the configuration cache by default [G-CC]. This standard requires it, so incompatible plugins are found when they are introduced, not later.

## 6. Risks and mitigations

| # | Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|---|
| R1 | Platform plugins fail the contract (bytecode level, configuration cache, build services, fat jar) | Medium | High | Contract confirmed in phase 0 (Q1); pilot gate runs the real plugins |
| R2 | Sibling-project plugin isolation changes in a future Gradle | Low | High | B3 in the Gradle-upgrade gate; fallback A2 for the affected platform version |
| R3 | Incubating APIs used by the guards (`gradle.lifecycle`, since 8.8 [G-JAVADOC-GRADLE]) change | Medium | Low | Guards are small and replaceable; covered by the upgrade gate |
| R4 | A broad `shared/common` library destroys cache efficiency and couples every module | High | Medium | Keep shared libraries small and split by concern; cache telemetry alerts below 80% PR task avoidance |
| R5 | A security fix is merged but not shipped, because releases are team-triggered | Medium | High | Exposure report per released artifact; Security SLA with release escalation (D11) |
| R6 | Vert.x 3.9 (end of life) keeps CVE exposure on jvm-v1 | High | High | Not caused by this ADR. Floors and in-place migration (D4) make it tractable. jvm-v1 gets a retirement date (D14). |
| R7 | A monorepo outgrows the soft limit (clone, configuration time, review load) | Medium | Medium | Size telemetry; split by sub-domain; partial clone in CI |
| R8 | The release workflow fails or stalls releases | Medium | High | Stateless and idempotent; re-runnable; break-glass runbook with a two-person rule |
| R9 | Remote cache poisoning | Low | High | Server-side read-only credentials for PRs and developers (D12) |
| R10 | Maintenance branches freeze an old wrapper or old plugins | Medium | High | Release identity forward-ports wrapper, floor and plugin versions; drift report |
| R11 | History import bloats a repository (binaries, LFS, secrets in history) | Medium | Medium | Size and secret gates in the migration tool; single-commit import option |
| R12 | Rulesets and templates drift across hundreds of repositories | Low | Medium | Organisation-level rulesets [GH-ORG-RULESETS-TEAM]; nightly drift report |
| R13 | Toolchain identity (vendor or patch level) differs between CI and developers, causing cache misses | Medium | Low | One pinned vendor; internal resolver; confirm in pilot [Assumption] |

## 7. Adoption and migration

**Phases**

| Phase | Scope | Exit criteria |
|---|---|---|
| 0. Foundations (6–8 weeks) | Platform Build | Reference implementation updated to revision 2 (section 9) and its verification suite green with the real platform plugins; release workflow, migration tool, rulesets, CI images and cache repositories ready; dry-run migration of 10 repositories |
| 1. Pilot (6 weeks) | 2 domains (one mostly jvm-v1, one with jvm-v2), about 20–40 source repositories | Every module released from the monorepo; each fat jar verified to contain its shared classes; one maintenance patch and one platform move done; PR task avoidance at least 80%; no Sev-2 incidents |
| 2. Early adopters (1 quarter) | About 10% of domains | Published convention and settings plugins, security floors, internal toolchain resolver, dependency verification and drift report in place. These are the entry criteria for phase 3. Median PR time no worse than the old per-repository median. |
| 3. Waves (2–4 quarters) | Remaining domains | Self-service migration; go/no-go per wave on defect rate |
| 4. Decommission | Old repositories | Archived 30 days after their wave, with a pointer to the new location |

**Migration principles** (procedure in the implementation guide)

- **History is kept.** Each repository is imported under its module folder with `git filter-repo`, and its history is merged into the monorepo [FILTER-REPO]. Repositories that are very large, LFS-heavy or have secrets in their history use a single-commit import and keep the archived repository as their history.
- **Version continuity.**
  - SemVer tags are renamed to `<module>@<semver>`, and the next release continues from the highest one.
  - Other tags are kept under `legacy/<module>/…`.
  - A `migration/<module>/baseline` tag marks the first monorepo build of the last released version, and patch lines for that version are cut from it.
  - Older maintained lines must reach end of life, or be ported, before the module migrates.
- **Shared libraries first.** A domain's shared-library repositories are imported into their area before their consumers. Their published versions stay in Artifactory for consumers outside the monorepo. Libraries used by other domains are not migrated (Q5).
- **Coordinates do not change** (C4), so consumers and deployment are unaffected.
- **Rollback:** for 30 days after a wave, the old repository is locked, not archived. A module can be moved back by replaying its monorepo commits from the SHA map. After that window, rollback is a manual reverse migration.

## 8. Open questions and assumptions

| # | Question | Working assumption | Owner |
|---|---|---|---|
| Q1 | Do the jvm-v1 and jvm-v2 platform plugins meet the D6 contract? | Yes, or fixable in phase 0 | Platform plugin owners |
| Q2 | CI platform and runners | GitHub Actions with self-hosted images | CI platform |
| Q3 | GitHub plan: organisation rulesets (Team or Enterprise) and immutable releases | Team or Enterprise | Developer productivity |
| Q4 | SBOM and provenance requirements | Follow-up ADR | Security |
| Q5 | Inventory of shared libraries used by more than one domain | Few; they stay in their own repositories | Architecture |
| Q6 | Domains with several owning teams: per-module code owners and release rights | Deferred; one team per domain to start | Architecture |
| Q7 | Security SLA and who may trigger an escalated release (D11) | Security on-call and Platform Build | Security |
| Q8 | Is tag-derived versioning (D9) acceptable to audit, with the version absent from source files? | Yes: the signed tag and the Artifactory record are the audit trail | Compliance |
| Q9 | JDK vendor for CI images and the toolchain resolver | One vendor, for example Temurin | Platform Build |
| Q10 | Develocity licence (build scans, test selection, configuration-cache restore on CI) | Not assumed; the design uses open-source Gradle features only | Platform Build |
| Q11 | Runtime support for JDK 25 functions on the deployment target | Confirmed before jvm-v2 modules reach production | Runtime platform |
| Q12 | Adopt the release fingerprint for release suggestions? | Parked | Platform Build |

## 9. Reference implementation status

The skeleton in this repository was built and verified with Gradle 9.9.4 for revision 1 (verification log in the implementation guide). Revision 2 changes four points that the skeleton does not yet reflect. Updating it and re-running the affected verifications is a phase 0 exit criterion.

| Revision 2 decision | Skeleton today | Verifications to re-run |
|---|---|---|
| D2: `shared/` libraries are subprojects of the domain build | `shared/` is an included build with its own settings | B1, B14, B16, B19, B23 |
| D9: version comes from the release tag | `version=` in each module's `gradle.properties` | B15 |
| D4: JDK and platform-plugin version come from the convention plugin | Read from the TOML catalogs (acceptable while `build-logic` is in-repository) | B1, B3 |
| D7/D8: no `shared/common` catalog | `gradle/shared.versions.toml` exists | B16, B24 |

## 10. Revision history

| Revision | Date | Changes |
|---|---|---|
| 1 | 2026-12-14 | Initial proposal with reference skeleton and verification log |
| 2 | 2026-12-15 | Restructured as a decision record; code, configuration, procedures and verification log moved to the implementation guide; weighted scoring removed. Decisions changed: shared libraries become subprojects (D2); the release tag becomes the version source of truth and the release bot loses its branch-protection bypass (D9); JDK and platform-plugin versions are owned by the published convention plugin (D4); the `shared/common` catalog is removed (D7, D8). Added: the platform lifecycle policy (D14), the security-release escalation (D11), and build-service naming in the plugin contract (D6). |

## 11. References

Gradle documentation is cited at docs.gradle.org/current, which served version 9.9.4. All sources were accessed on 2026-12-14. Those marked † were re-checked for revision 2 on 2026-12-15.

| Key | Source |
|---|---|
| G-RELEASES † | Current Gradle release: https://services.gradle.org/versions/current ; https://gradle.org/releases/ |
| G-COMPAT † | Compatibility matrix (Java 25 requires 9.1.0; 26 requires 9.4.0; 27 requires 9.8.0): https://docs.gradle.org/current/userguide/compatibility.html |
| G-ORG † | Organizing Gradle projects ("A multi-project build is the standard in Gradle"): https://docs.gradle.org/current/userguide/organizing_gradle_projects.html |
| G-COMP † | Composite builds (configuration not shared; co-development and monorepo layouts): https://docs.gradle.org/current/userguide/composite_builds.html |
| G-BP-STRUCT † | Best practices for structuring builds (prefer `build-logic` over `buildSrc`): https://docs.gradle.org/current/userguide/best_practices_structuring_builds.html |
| G-BP-GENERAL | Best practices, general: https://docs.gradle.org/current/userguide/best_practices_general.html |
| G-IP † | Isolated Projects (incubating; classloader scopes; `gradle.lifecycle` callbacks): https://docs.gradle.org/current/userguide/isolated_projects.html |
| G-JAVADOC-GRADLE † | `Gradle.getLifecycle()`, @Incubating since 8.8: https://docs.gradle.org/current/javadoc/org/gradle/api/invocation/Gradle.html |
| G-TOOLCHAINS † | Toolchains for JVM projects (`--release` for strict cross-compilation; `fromEnv`): https://docs.gradle.org/current/userguide/toolchains.html |
| G-TOOLCHAIN-PLUGINS | Toolchain resolver plugins: https://docs.gradle.org/current/userguide/toolchain_plugins.html |
| G-DAEMON † | Gradle daemon and daemon JVM criteria: https://docs.gradle.org/current/userguide/gradle_daemon.html |
| G-VARIANT-ATTR | Variant attributes: https://docs.gradle.org/current/userguide/variant_attributes.html |
| G-CATALOGS † | Version catalogs ("Each catalog is visible to all projects"; catalogs do not enforce versions): https://docs.gradle.org/current/userguide/version_catalogs.html |
| G-CATALOG-PLUGIN | Version catalog plugin: https://docs.gradle.org/current/userguide/version_catalog_plugin.html |
| G-PLATFORMS † | Platforms (`platform()` recommends, `enforcedPlatform()` forces): https://docs.gradle.org/current/userguide/platforms.html |
| G-LOCKING | Dependency locking: https://docs.gradle.org/current/userguide/dependency_locking.html |
| G-CC † | Configuration cache, enabling ("By default, Gradle does not use the Configuration Cache"): https://docs.gradle.org/current/userguide/configuration_cache_enabling.html |
| G-BUILD-ENV | Build environment properties: https://docs.gradle.org/current/userguide/build_environment.html |
| G-CACHE-USE | Build cache use cases: https://docs.gradle.org/current/userguide/build_cache_use_cases.html |
| G-CENTRAL-REPOS | Centralizing repositories: https://docs.gradle.org/current/userguide/centralizing_repositories.html |
| G-REPO-FILTER | Filtering repository content: https://docs.gradle.org/current/userguide/filtering_repository_content.html |
| G-WRAPPER | Gradle wrapper: https://docs.gradle.org/current/userguide/gradle_wrapper.html |
| G-DEP-VERIFY | Dependency verification: https://docs.gradle.org/current/userguide/dependency_verification.html |
| LERNA † | Lerna `version` command, independent mode tags (`package-1@3.0.1`): https://github.com/lerna/lerna/blob/main/libs/commands/version/README.md |
| AXION | axion-release-plugin (tag-derived Gradle versioning): https://github.com/allegro/axion-release-plugin |
| RP | release-please: https://github.com/googleapis/release-please |
| JRELEASER | JReleaser: https://jreleaser.org/guide/latest/index.html |
| SEMVER | Semantic Versioning 2.0.0: https://semver.org/ |
| GIT-REFFMT | git-check-ref-format: https://git-scm.com/docs/git-check-ref-format |
| FILTER-REPO | git-filter-repo: https://github.com/newren/git-filter-repo/blob/main/Documentation/git-filter-repo.txt |
| GH-RULESETS | GitHub rulesets: https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/about-rulesets |
| GH-ORG-RULESETS-TEAM | Organization rulesets on GitHub Team (16 June 2025): https://github.blog/changelog/2025-06-16-organization-rulesets-now-available-for-github-team-plans/ |
| VERTX-3916 | Eclipse Vert.x 3.9.16: https://vertx.io/blog/eclipse-vert-x-3-9-16/ |
