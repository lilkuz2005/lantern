import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "app.lantern.printer"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.lantern.printer"
        minSdk = 29
        targetSdk = 35
        versionCode = 11
        versionName = (findProperty("asVersion") as String?) ?: ("0.8.0" + if (hasProperty("watchDir")) "-test" else "") // test builds count as older than the release
        ndk { abiFilters += "arm64-v8a" }
    }
    // Releases are signed with a private key that isn't in the repository. signing.properties (also private) names it:
    // storeFile, storePassword, keyAlias and keyPassword. Without that file, builds use Android's debug key.
    val keyFile = rootProject.file("signing.properties")
    val key = Properties().apply { if (keyFile.exists()) keyFile.inputStream().use(::load) }
    if (keyFile.exists()) signingConfigs {
        create("personal") {
            storeFile = rootProject.file(key.getProperty("storeFile"))
            storePassword = key.getProperty("storePassword")
            keyAlias = key.getProperty("keyAlias")
            keyPassword = key.getProperty("keyPassword")
        }
    }
    buildTypes {
        val by = signingConfigs.getByName(if (keyFile.exists()) "personal" else "debug")
        release { signingConfig = by; isMinifyEnabled = false }
        debug { signingConfig = by }
    }
    packaging { jniLibs.useLegacyPackaging = true } // compressed libraries keep the download small
    // Test builds can carry the failure detector inside: -PwatchDir=<folder with watch-1.onnx>
    (findProperty("watchDir") as String?)?.let { sourceSets["main"].assets.srcDir(it) }
    lint { checkReleaseBuilds = false }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.isIncludeAndroidResources = true; unitTests.all { it.maxHeapSize = "2g"; it.testLogging.showStandardStreams = true } }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.06.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0") // the last ones include usage reporting; this one doesn't
    testImplementation("junit:junit:4.13.2")
    // Android's stock org.json only exists on a device; tests use the same sources built as a plain jar.
    testImplementation(files("libs-test/orgjson.jar"))
}
