// company.shared.jvm-v1 — a library under shared/jvm-v1/: code tied to the jvm-v1 platform version's libraries
// (versions from jvmV1Libs, JDK 21). Only jvm-v1 functions and other shared/jvm-v1 libraries may use it.
// Not published and not versioned: consumed as "monorepo.shared.jvm-v1:<lib>" and bundled into the fat jar.
plugins {
    `java-library`
}

configureSharedLibrary(SharedArea.JVM_V1)
