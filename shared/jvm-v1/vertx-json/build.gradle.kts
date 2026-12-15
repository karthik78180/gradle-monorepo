// A jvm-v1 shared library: uses the jvm-v1 catalog (Vert.x from jvmV1Libs). Used as "monorepo.shared.jvm-v1:vertx-json".
plugins {
    id("company.shared.jvm-v1")
}

dependencies {
    api(platform(jvmV1Libs.vertx.bom))
    api(jvmV1Libs.vertx.core)
    implementation(project(":common:common-lib"))   // a platform library may use shared/common
}
