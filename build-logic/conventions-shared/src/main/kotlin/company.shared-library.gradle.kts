// company.shared-library — a Java library under shared/ (an included build) that every platform
// version can use. Built for JDK 21 (--release 21) so jvm-v1 (21) and jvm-v2 (25) can both consume
// it, and tested on 21 AND 25. NOT published and NOT versioned: functions consume it through
// included-build substitution and bundle it into their deployable (section 11).
plugins {
    `java-library`
}

configurePlatformVersion(PlatformVersion.SHARED)
