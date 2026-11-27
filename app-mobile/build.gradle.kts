import java.util.Properties

plugins {
    alias(libs.plugins.strix.android.application)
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

    namespace = "dev.strix.mobile"
    defaultConfig { applicationId = "dev.strix.mobile"; versionCode = strixVersion.getProperty("versionCode").toInt(); versionName = strixVersion.getProperty("versionName") }
    buildTypes { release { signingConfig = signingConfigs.getByName(if (persistentSigning) "persistentRelease" else "debug") } }
}
dependencies {
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.domain)
    implementation(projects.core.data)
    implementation(projects.core.network)
    implementation(projects.core.player)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.zxing.core)
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("io.coil-kt.coil3:coil:3.4.0")
    implementation(libs.coil.network.okhttp)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource.okhttp)
}
