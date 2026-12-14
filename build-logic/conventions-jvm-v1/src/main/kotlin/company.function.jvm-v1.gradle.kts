// company.function.jvm-v1 — the ONE plugin a functions/jvm-v1 module applies.
plugins {
    id("com.company.jvm-v1")   // existing jvm-v1 platform plugin (compilation, static analysis, publishing)
}

configurePlatformVersion(PlatformVersion.V1)
