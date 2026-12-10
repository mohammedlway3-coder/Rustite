import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services")
}

val geckoviewVersion = providers.gradleProperty("geckoviewVersion").get()

android {
    namespace = "dev.rustite"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.rustite.browser"
        minSdk = 26
        targetSdk = 35
        versionCode = System.getenv("RUSTITE_VERSION_CODE")?.toIntOrNull() ?: 22
        versionName = "1.2.2"
    }

    // Each published APK is a complete, independently installable Rustite build
    // containing GeckoView's native engine for exactly one Android ABI.
    flavorDimensions += "abi"
    productFlavors {
        create("arm64V8a") {
            dimension = "abi"
            ndk { abiFilters += "arm64-v8a" }
        }
        create("armV7a") {
            dimension = "abi"
            ndk { abiFilters += "armeabi-v7a" }
        }
        create("x86_64") {
            dimension = "abi"
            ndk { abiFilters += "x86_64" }
        }
        create("x86") {
            dimension = "abi"
            ndk { abiFilters += "x86" }
        }
    }

    signingConfigs {
        create("release") {
            storeFile = file("rustite-release.jks")
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.fromTarget("17")
    }
}

dependencies {
    implementation("org.mozilla.geckoview:geckoview:$geckoviewVersion")

    implementation(platform("com.google.firebase:firebase-bom:33.9.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-functions")
    implementation("com.google.firebase:firebase-firestore")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.browser:browser:1.9.0")
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
}
