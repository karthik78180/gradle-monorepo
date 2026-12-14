// STAND-IN for the existing jvm-v2 platform plugin. The real plugin owns compilation settings,
// static analysis and publishing; this stand-in only applies java + maven-publish.
plugins {
    java
    `maven-publish`
}

java { withSourcesJar() }

// Proof of classpath isolation (B3): prints which Gson jar this project's plugin classloader sees.
tasks.register("printPluginClasspathProbe") {
    val jar = com.google.gson.Gson::class.java.protectionDomain.codeSource.location.path.substringAfterLast('/')
    val projectPath = project.path
    doLast { println("$projectPath -> $jar") }
}

publishing {
    publications { create<MavenPublication>("function") { from(components["java"]) } }
    repositories {
        maven {
            name = "artifactory"
            url = uri(providers.gradleProperty("company.artifactory.url")
                .orElse(isolated.rootProject.projectDirectory.dir("build/fake-artifactory").asFile.toURI().toString()).get())
        }
    }
}
