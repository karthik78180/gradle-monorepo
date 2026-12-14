plugins { `kotlin-dsl` }

dependencies {
    implementation(project(":conventions-base"))
    // The existing corporate jvm-v2 plugin. Its version lives ONLY in gradle/jvm-v2.versions.toml.
    implementation(jvmV2Libs.company.jvm.v2.plugin)
}
