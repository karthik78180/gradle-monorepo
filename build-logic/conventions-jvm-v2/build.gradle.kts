plugins { `kotlin-dsl` }

dependencies {
    implementation(project(":conventions-base"))
    // The existing jvm-v2 platform plugin. Its version lives ONLY in gradle/jvm-v2.versions.toml.
    implementation(jvmV2Libs.company.platform.plugin)
}
