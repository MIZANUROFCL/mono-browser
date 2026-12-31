plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.mono.browser"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.mono.browser"
        minSdk = 24
        targetSdk = 35
        versionCode = 10
        versionName = "1.9"
        androidResources.localeFilters += listOf("en")
    }

    // Release signing is taken from the environment, so no key ever lives in the repository.
    val storePath: String? = System.getenv("MONO_KEYSTORE")
    if (storePath != null) {
        signingConfigs.create("release") {
            storeFile = file(storePath)
            storePassword = System.getenv("MONO_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("MONO_KEY_ALIAS")
            keyPassword = System.getenv("MONO_KEY_PASSWORD")
        }
    }

    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            ndk.abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    packaging.jniLibs {
        useLegacyPackaging = true // Smaller to download.
        excludes += listOf("**/libwg.so", "**/libwg-quick.so", "**/libwg-go.so") // Android's own VPN is not used; see vpn/.
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions.unitTests.isIncludeAndroidResources = true
    lint { disable += listOf("SetJavaScriptEnabled"); abortOnError = true }
}

dependencies {
    implementation("androidx.webkit:webkit:1.18.0")
    implementation("com.wireguard.android:tunnel:1.0.20260102") // reads the .conf files
    implementation("com.google.zxing:core:3.5.3") // reads QR codes; the app makes its own
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
