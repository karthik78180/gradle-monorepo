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
