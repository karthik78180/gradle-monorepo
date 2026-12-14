// company.function.jvm-v2 — the ONE plugin a functions/jvm-v2 module applies.
plugins {
    id("com.company.jvm-v2")   // existing corporate plugin: compilation, Error Prone, Artifactory publishing, JVM conventions
}

configureJvmLine(JvmLine.V2)
