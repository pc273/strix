plugins {
    alias(libs.plugins.strix.android.application)
    alias(libs.plugins.strix.android.hilt)
}
android {
    namespace = "dev.strix.mobile"
    defaultConfig { applicationId = "dev.strix.mobile"; versionCode = 1; versionName = "0.3.0-dev" }
    buildTypes { release { signingConfig = signingConfigs.getByName("debug") } }
}
dependencies {
    implementation(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.domain)
    implementation(projects.core.data)
    implementation(projects.core.network)
    implementation(projects.core.player)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.zxing.core)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource.okhttp)
}
