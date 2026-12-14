// company.function.jvm-v2 — the ONE plugin a functions/jvm-v2 module applies.
plugins {
    id("com.company.jvm-v2")   // existing jvm-v2 platform plugin (compilation, static analysis, publishing)
}

configurePlatformVersion(PlatformVersion.V2)
