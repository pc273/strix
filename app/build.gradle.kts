import java.util.Properties

plugins {
    alias(libs.plugins.strix.android.application)
    alias(libs.plugins.strix.android.compose)
    alias(libs.plugins.strix.android.hilt)
}

val strixVersion = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }

// Official releases use the persistent key injected only for the signing build.
val signingPath = providers.environmentVariable("STRIX_KEYSTORE_PATH").orNull
val signingPassword = providers.environmentVariable("STRIX_KEYSTORE_PASSWORD").orNull
val signingRequired = providers.environmentVariable("STRIX_SIGNING_REQUIRED").orNull == "true"
val persistentSigning = !signingPath.isNullOrBlank() && !signingPassword.isNullOrBlank()
require(persistentSigning || (!signingRequired && signingPath == null && signingPassword == null)) {
    "Permanent Strix signing credentials are missing or incomplete"
}

android {
    if (persistentSigning) {
        signingConfigs.create("persistentRelease") {
            storeFile = file(requireNotNull(signingPath))
            storeType = "PKCS12"
            storePassword = signingPassword
            keyAlias = "strix"
            keyPassword = signingPassword
        }
    }

    namespace = "dev.strix"

    defaultConfig {
        applicationId = "dev.strix"
        versionCode = strixVersion.getProperty("versionCode").toInt()
        versionName = strixVersion.getProperty("versionName")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            // Debug signing remains available for local/test-only builds.
            signingConfig = signingConfigs.getByName(if (persistentSigning) "persistentRelease" else "debug")
            buildConfigField("boolean", "BENCH", "false")
            // Removes benchmark timing marks from shipped builds.
            proguardFile("proguard-strip-perf.pro")
        }
        // Local A/B measurements: release code and R8, profileable, debug-signed, with
        // StrixPerf timing marks in logcat. Never distributed.
        create("benchmark") {
            initWith(getByName("release"))
            setProguardFiles(listOf(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            buildConfigField("boolean", "BENCH", "true")
        }
        debug {
            buildConfigField("boolean", "BENCH", "false")
        }
    }
}

dependencies {
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.data)
    implementation(projects.core.domain)
    implementation(projects.core.designsystem)
    implementation(projects.feature.channels)
    implementation(projects.feature.onboarding)
    implementation(projects.feature.epg)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.hilt.navigation.compose)
    // Coil 3: the app installs the shared singleton ImageLoader (network fetcher comes
    // transitively from :core:designsystem).
    implementation(libs.coil.compose)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
