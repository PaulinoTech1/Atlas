plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "dev.paulinotech.atlas"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "dev.paulinotech.atlas"
        minSdk = 31
        targetSdk = 37
        val previewVersion = "0.7.0-preview"
        versionCode = 3
        versionName = previewVersion
        resValue("string", "atlas_version", previewVersion)

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += "arm64-v8a" }
    }

    androidResources { noCompress += "tflite" }
    packaging { jniLibs { useLegacyPackaging = true } }

    signingConfigs {
        // Phase 4 APK signing key protection: reads release signing credentials exclusively from
        // environment variables (zero secrets in VCS or gradle.properties). Falls back to unsigned
        // release APK locally when ATLAS_KEYSTORE_PATH is unset.
        val ksPath = System.getenv("ATLAS_KEYSTORE_PATH")
        if (!ksPath.isNullOrBlank() && file(ksPath).isFile) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("ATLAS_KEYSTORE_PASSWORD").orEmpty()
                keyAlias = System.getenv("ATLAS_KEY_ALIAS").orEmpty()
                keyPassword = System.getenv("ATLAS_KEY_PASSWORD").orEmpty()
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        resValues = true
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

dependencies {
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    // Tensor G5 (buenos_b0) TPU + LiteRT CPU fallback for on-device RF intelligence
    implementation("com.google.ai.edge.litert:litert:2.3.2") {
        exclude(group = "androidx.fragment", module = "fragment")
    }
    implementation("com.google.ai.edge.litert:litert-npu-runtime-google-tensor:2.3.2") {
        exclude(group = "androidx.fragment", module = "fragment")
    }
    // Pure-Java QR / Barcode encoder & decoder (zero native libs, zero transitive AndroidX; 3.5.4 adds RGBLuminanceSource bounds checks)
    implementation("com.google.zxing:core:3.5.4")
    // Bundled offline on-device Latin OCR for Optical Asset Intelligence (zero cloud calls)
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // 16 KB page-aligned SQLCipher AES-256 full-database encryption for Room telemetry (key sealed in Titan M2)
    implementation("net.zetetic:sqlcipher-android:4.20.0@aar")
    constraints {
        implementation("com.google.guava:guava:33.7.2-android") {
            because("Remediate CVE-2026-102554 / GHSA-xxph-c9ww-hj94 (HIGH): uncontrolled memory allocation in Guava deserialization pulled transitively by litert-api:2.3.2")
        }
    }
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.uiautomator)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

// Deterministic, reproducible archive packaging for verifiable builds
tasks.withType<org.gradle.api.tasks.bundling.AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
