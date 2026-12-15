plugins {
    id("company.function.jvm-v1")
}

dependencies {
    implementation(platform(jvmV1Libs.vertx.bom))
    implementation(jvmV1Libs.vertx.core)
    implementation("monorepo.shared.common:common-lib")   // shared/ included build, substituted by Gradle
}
