// company.function.jvm-v1 — the ONE plugin a functions/jvm-v1 module applies.
plugins {
    id("com.company.jvm-v1")   // existing corporate plugin: compilation, Error Prone, Artifactory publishing, JVM conventions
}

configureJvmLine(JvmLine.V1)
