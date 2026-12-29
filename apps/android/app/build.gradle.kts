plugins {
    id("com.android.application")
}

android {
    namespace = "sh.superspace.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "sh.superspace.android"
        minSdk = 34
        // Deliberately old, as in Termux: from 29 on, Android refuses to start programs from an app's
        // own files, and agents do little else.
        targetSdk = 28
        versionCode = 2
        versionName = "0.2.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    // The runtime is compressed already.
    androidResources { noCompress += "zip" }
    // Claude Code, Codex and the loader must be real files on the phone to be started.
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/*.so" } }
    lint { disable += "ExpiredTargetSdkVersion" }
}

// Fails early instead of building an app without its runtime.
tasks.named("preBuild") {
    doFirst {
        check(file("src/main/assets/runtime.id").exists()) { "Run `node apps/android/build-runtime.ts` first" }
    }
}

// The app uses only the Android framework, plus ZXing to read the pairing QR code: no Google Play
// services and no AndroidX.
dependencies {
    implementation("com.google.zxing:core:3.6.0")
    testImplementation("junit:junit:4.13.2")
}
