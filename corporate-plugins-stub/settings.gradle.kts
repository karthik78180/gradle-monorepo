// SKELETON ONLY. Simulates the two existing corporate plugins so the skeleton builds offline from Artifactory.
// Deliberately uses DIFFERENT net.ltgt.errorprone plugin versions per line to prove classpath isolation.
dependencyResolutionManagement {
    repositories { gradlePluginPortal(); mavenCentral() }
}
rootProject.name = "corporate-plugins-stub"
include("jvm-v1-plugin", "jvm-v2-plugin")
