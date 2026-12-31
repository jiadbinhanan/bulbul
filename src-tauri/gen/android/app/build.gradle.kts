import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("rust")
}

val tauriProperties = Properties().apply {
    val propFile = file("tauri.properties")
    if (propFile.exists()) {
        propFile.inputStream().use { load(it) }
    }
}

// Release-signing config lives in ../keystore.properties (gitignored
// along with the keystore itself under /gen/android). On a fresh
// checkout the file is missing — the release build then falls back
// to the debug signing config, which still produces an installable
// APK but Play Protect will flag it.
val keystoreProperties = Properties().apply {
    val propFile = file("../keystore.properties")
    if (propFile.exists()) {
        propFile.inputStream().use { load(it) }
    }
}

android {
    compileSdk = 36
    ndkVersion = "29.0.13846066"
    namespace = "com.swaralipi.app"
    val defaultAppId = "com.swaralipi.app"
    defaultConfig {
        manifestPlaceholders["usesCleartextTraffic"] = "false"
        applicationId = project.findProperty("applicationId") as? String ?: defaultAppId
        minSdk = 24
        targetSdk = 36
        val baseVersionCode = tauriProperties.getProperty("tauri.android.versionCode", "1").toInt()
        val envVersionCode = System.getenv("ANDROID_VERSION_CODE")?.toIntOrNull()
        versionCode = if (envVersionCode != null && envVersionCode > baseVersionCode) envVersionCode else baseVersionCode
        versionName = System.getenv("ANDROID_VERSION_NAME")?.takeIf { it.isNotBlank() }
            ?: tauriProperties.getProperty("tauri.android.versionName", "1.0")
    }
    signingConfigs {
        // Only register the release signer if keystore.properties is
        // present — without that the file references would be null
        // and Gradle's eager config eval would explode.
        if (keystoreProperties.isNotEmpty()) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                // Both V1 (JAR signing) and V2 (APK signing block) on
                // so Android can verify the APK across the full range
                // of versions Swaralipi supports (minSdk 24 → API 36).
                // Skipping V2 makes Play Protect more aggressive
                // about flagging the install.
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        getByName("debug") {
            manifestPlaceholders["usesCleartextTraffic"] = "true"
            isDebuggable = true
            isJniDebuggable = true
            isMinifyEnabled = false
            packaging {                jniLibs.keepDebugSymbols.add("*/arm64-v8a/*.so")
                jniLibs.keepDebugSymbols.add("*/armeabi-v7a/*.so")
                jniLibs.keepDebugSymbols.add("*/x86/*.so")
                jniLibs.keepDebugSymbols.add("*/x86_64/*.so")
            }
        }
        getByName("release") {
            // Use the unique Swaralipi release keystore when available,
            // fall back to the debug signer otherwise. The debug
            // signer is the well-known Android dev key — Play Protect
            // blocks installs of APKs that combine it with the
            // accessibility + overlay + microphone permission set.
            signingConfig = if (keystoreProperties.isNotEmpty()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = true
            proguardFiles(
                *fileTree(".") { include("**/*.pro") }
                    .plus(getDefaultProguardFile("proguard-android-optimize.txt"))
                    .toList().toTypedArray()
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
}

rust {
    rootDirRel = "../../../"
}

dependencies {
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-process:2.8.5")

    // Jetpack Compose for System Keyboard
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.5")
    implementation("androidx.lifecycle:lifecycle-service:2.8.5")
    implementation("androidx.savedstate:savedstate-ktx:1.2.1")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.4")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.0")
}

apply(from = "tauri.build.gradle.kts")