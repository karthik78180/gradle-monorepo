// company.shared.common — a library under shared/common/: JDK-only code that every platform version uses.
// Built for the lowest platform JDK (sharedLibs jdk = 21), so jvm-v1 (21) and jvm-v2 (25) can both consume it,
// and tested on 21 AND 25. Not published and not versioned: functions consume it through included-build
// substitution ("monorepo.shared.common:<lib>") and bundle it into their fat jar.
plugins {
    `java-library`
}

configureSharedLibrary(SharedArea.COMMON)
