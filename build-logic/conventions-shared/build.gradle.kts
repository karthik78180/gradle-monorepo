plugins { `kotlin-dsl` }

dependencies {
    implementation(project(":conventions-base"))
    implementation(sharedLibs.errorprone.gradle.plugin)
}
