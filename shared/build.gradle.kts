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
