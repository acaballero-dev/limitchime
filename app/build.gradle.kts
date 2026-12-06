plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "dev.acaballero.limitchime"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.acaballero.limitchime"
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "dev.acaballero.limitchime.MapSmokeRunner"
        versionCode = 10
        versionName = "0.4.2"
    }
    // Optional private pack supplied outside the checkout; normal builds include no map.
    providers.gradleProperty("limitChimePrivateAssets").orNull?.let { privateAssetsPath ->
        sourceSets.getByName("main").assets.srcDir(rootProject.file(privateAssetsPath))
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.ui:ui:1.9.4")
    implementation("androidx.compose.foundation:foundation:1.9.4")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
