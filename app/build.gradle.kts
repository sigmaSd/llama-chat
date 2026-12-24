plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.sigmasd.llamachat"
    compileSdk = 37
    defaultConfig {
        applicationId = "io.github.sigmasd.llamachat"
        minSdk = 29
        targetSdk = 37
        versionCode = 32
        versionName = "0.4.19"
    }
    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Release signing comes from the environment, so the key never touches the repository (F-Droid builds
    // the same APK unsigned and checks it against the signed one).
    signingConfigs {
        val path = providers.environmentVariable("LLAMA_CHAT_KEYSTORE").orNull
        if (path != null) create("production") {
            storeFile = file(path)
            storePassword = providers.environmentVariable("LLAMA_CHAT_STORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("LLAMA_CHAT_KEY_ALIAS").get()
            keyPassword = providers.environmentVariable("LLAMA_CHAT_KEY_PASSWORD").get()
        }
    }
    buildTypes {
        debug {
            // Debug builds install beside the release one.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-dev"
            resValue("string", "app_name", "Llama Chat Dev")
            // told apart from the release one at a glance: in the share sheet, the launcher and the widgets
            resValue("string", "ask", "Ask Llama Chat Dev")
            resValue("color", "icon_background", "#FFC2410C")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfigs.findByName("production")?.let { signingConfig = it }
            // A build to try before a release (-PversionSuffix=-try.3) says so in Settings' About; releases have none.
            providers.gradleProperty("versionSuffix").orNull?.let { versionNameSuffix = it }
        }
    }
    dependenciesInfo {
        // F-Droid can't read Google's encrypted dependency block, and it changes nothing for users.
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Scanning llamatop's QR codes, without Google Play Services.
    implementation("androidx.camera:camera-camera2:1.6.2")
    implementation("androidx.camera:camera-lifecycle:1.6.2")
    implementation("androidx.camera:camera-view:1.6.2")
    implementation("com.google.zxing:core:3.5.3")
    // Scheduled tasks: each run, woken by an alarm.
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    // Android's org.json is only stubs in unit tests.
    testImplementation("org.json:json:20250517")
}
