// build.gradle.kts (root) — no shared logic: no allprojects {} / subprojects {}.
// Conventions live in build-logic plugins, which keeps the build Configuration-Cache and
// Isolated-Projects compatible. The only task wiring here: `./gradlew build` (or `check`)
// at the root also verifies the shared/ included build, which a root build does not do by itself.
plugins { base }

tasks.named("check") {
    dependsOn(gradle.includedBuild("shared").task(":checkAll"))
}
