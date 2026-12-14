// SKELETON ONLY. Simulates the two existing platform plugins (jvm-v1, jvm-v2) so the skeleton builds
// without Artifactory. The real plugins already own compilation settings, static analysis and publishing.
// Each stand-in depends on a DIFFERENT version of the same library (Gson) to prove classpath isolation (B3).
dependencyResolutionManagement {
    repositories { gradlePluginPortal(); mavenCentral() }
}
rootProject.name = "platform-plugins-stub"
include("jvm-v1-plugin", "jvm-v2-plugin")
