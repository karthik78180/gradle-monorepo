plugins {
    id("company.function.jvm-v2")
}

dependencies {
    implementation(platform(jvmV2Libs.vertx.bom))
    implementation(jvmV2Libs.vertx.core)
    implementation("monorepo.shared.common:common-lib")      // shared/common, substituted by Gradle
    implementation("monorepo.shared.jvm-v2:vertx-json")      // shared/jvm-v2: same platform version only
}
