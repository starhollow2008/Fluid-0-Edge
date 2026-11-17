plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":fluid-ai-catalog"))
    api(project(":fluid-ai-backend-api"))
    api(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
}
