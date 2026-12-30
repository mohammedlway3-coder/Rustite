plugins {
    id("com.android.application")
    id("com.google.gms.google-services")
}

val geckoviewVersion = providers.gradleProperty("geckoviewVersion").get()

android {
    namespace = "dev.rustite"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "dev.rustite.browser"
        minSdk = 26
        targetSdk = 35
        versionCode = System.getenv("RUSTITE_VERSION_CODE")?.toIntOrNull() ?: 22
        versionName = "1.5.2"
    }

    // Publish one signed APK per supported native ABI. No universal APK is
    // generated, so the updater only downloads the GeckoView binaries a device needs.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            // A one-time migration release can include a universal bridge APK for older updaters.
            isUniversalApk = providers.gradleProperty("rustiteUniversalApk").orNull?.toBoolean() ?: false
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


dependencies {
    implementation("org.mozilla.geckoview:geckoview:$geckoviewVersion")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("com.google.zxing:core:3.6.0")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")

    implementation(platform("com.google.firebase:firebase-bom:35.3.0"))
    implementation("com.google.firebase:firebase-appcheck-playintegrity")
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-functions")
    implementation("com.google.firebase:firebase-firestore")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.fragment:fragment-ktx:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")

    testImplementation("junit:junit:4.13.2")
}
