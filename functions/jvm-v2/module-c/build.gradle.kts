plugins {
    id("company.function.jvm-v2")
}

dependencies {
    implementation(platform(jvmV2Libs.vertx.bom))
    implementation(jvmV2Libs.vertx.core)
    implementation("monorepo.shared.common:common-lib")   // shared/ included build, substituted by Gradle
}
