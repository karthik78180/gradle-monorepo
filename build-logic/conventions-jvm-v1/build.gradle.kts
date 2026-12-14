plugins { `kotlin-dsl` }

dependencies {
    implementation(project(":conventions-base"))
    // The existing corporate jvm-v1 plugin. Its version lives ONLY in gradle/jvm-v1.versions.toml.
    implementation(jvmV1Libs.company.jvm.v1.plugin)
}
