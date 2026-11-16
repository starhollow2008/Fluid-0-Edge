plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

// Release pins are public SHA-256 certificate fingerprints, not signing secrets.
// Format: -Pfluid.release.firstPartyPins=package.name=<64-hex-sha256>[;other.package=<64-hex-sha256>]
val rawReleasePins = providers.gradleProperty("fluid.release.firstPartyPins").orElse("").get()
val releasePinEntries = if (rawReleasePins.isBlank()) emptyList() else rawReleasePins.split(';')
val packageNamePattern = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
val fingerprintPattern = Regex("[0-9a-fA-F]{64}")
val validatedReleasePins = releasePinEntries.map { entry ->
    require(entry.isNotBlank() && entry == entry.trim()) {
        "Invalid fluid.release.firstPartyPins entry: empty entries and surrounding whitespace are not allowed"
    }
    val separator = entry.indexOf('=')
    require(separator > 0 && separator == entry.lastIndexOf('=')) {
        "Each release pin must use package.name=<64-character SHA-256>"
    }
    val packageName = entry.substring(0, separator)
    val fingerprint = entry.substring(separator + 1)
    require(packageNamePattern.matches(packageName)) {
        "Invalid provider package name in fluid.release.firstPartyPins: $packageName"
    }
    require(fingerprintPattern.matches(fingerprint)) {
        "Invalid SHA-256 fingerprint for $packageName in fluid.release.firstPartyPins"
    }
    packageName to fingerprint.lowercase()
}
require(validatedReleasePins.map { it.first }.distinct().size == validatedReleasePins.size) {
    "Duplicate provider package in fluid.release.firstPartyPins"
}
val encodedReleasePins = validatedReleasePins.joinToString(";") { "${it.first}=${it.second}" }

android {
    namespace = "app.fluid.core.service"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }

    // BuildConfig is the trust-mode boundary: release must never inherit debug fallback.
    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        getByName("debug") {
            buildConfigField("boolean", "IS_RELEASE_BUILD", "false")
            buildConfigField("String", "RELEASE_FIRST_PARTY_PINS", "\"\"")
        }
        getByName("release") {
            buildConfigField("boolean", "IS_RELEASE_BUILD", "true")
            buildConfigField("String", "RELEASE_FIRST_PARTY_PINS", "\"${encodedReleasePins}\"")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":fluid-core-api"))
    implementation(project(":fluid-core-registry"))
    implementation(project(":fluid-core-permissions"))
    implementation(project(":fluid-core-events"))
    implementation(project(":fluid-core-settings"))
    implementation(libs.androidx.core.ktx)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.test.core)
}
