plugins {
    id("company.function.jvm-v1")
}

dependencies {
    implementation(platform(jvmV1Libs.vertx.bom))
    implementation(jvmV1Libs.vertx.core)
    implementation("monorepo.shared.common:common-lib")      // shared/common, substituted by Gradle
    implementation("monorepo.shared.jvm-v1:vertx-json")      // shared/jvm-v1: same platform version only
}
