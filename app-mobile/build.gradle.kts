import java.util.Properties

plugins {
    alias(libs.plugins.strix.android.application)
    alias(libs.plugins.strix.android.hilt)
}
val strixVersion = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }

android {
    namespace = "dev.strix.mobile"
    defaultConfig { applicationId = "dev.strix.mobile"; versionCode = strixVersion.getProperty("versionCode").toInt(); versionName = strixVersion.getProperty("versionName") }
    buildTypes { release { signingConfig = signingConfigs.getByName("debug") } }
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
    implementation("io.coil-kt.coil3:coil:3.4.0")
    implementation(libs.coil.network.okhttp)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource.okhttp)
}
