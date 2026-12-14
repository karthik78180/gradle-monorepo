plugins { `kotlin-dsl` }

dependencies {
    implementation(project(":conventions-base"))
    // The existing jvm-v1 platform plugin. Its version lives ONLY in gradle/jvm-v1.versions.toml.
    implementation(jvmV1Libs.company.platform.plugin)
}
