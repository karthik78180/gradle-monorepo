// company.shared.jvm-v2 — a library under shared/jvm-v2/: code tied to the jvm-v2 platform version's libraries
// (versions from jvmV2Libs, JDK 25). Only jvm-v2 functions and other shared/jvm-v2 libraries may use it.
// Not published and not versioned: consumed as "monorepo.shared.jvm-v2:<lib>" and bundled into the fat jar.
plugins {
    `java-library`
}

configureSharedLibrary(SharedArea.JVM_V2)
