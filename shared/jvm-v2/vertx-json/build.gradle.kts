// A jvm-v2 shared library: uses the jvm-v2 catalog (Vert.x from jvmV2Libs). Used as "monorepo.shared.jvm-v2:vertx-json".
plugins {
    id("company.shared.jvm-v2")
}

dependencies {
    api(platform(jvmV2Libs.vertx.bom))
    api(jvmV2Libs.vertx.core)
    implementation(project(":common:common-lib"))   // a platform library may use shared/common
}
