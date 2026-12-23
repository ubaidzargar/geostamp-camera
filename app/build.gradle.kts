import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// shortcut: without keystore.properties the release APK uses this computer's debug key; add a real key before a store release.
val signing = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "app.geostamp.camera"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.geostamp.camera"
        minSdk = 23
        targetSdk = 35
        versionCode = 6
        versionName = "1.2.1"
        manifestPlaceholders["label"] = "@string/app_name"
        if (project.hasProperty("beta")) { // ./gradlew -Pbeta: a test version that installs next to the normal app
            applicationIdSuffix = ".beta"
            versionNameSuffix = "-beta"
            manifestPlaceholders["label"] = "GeoStamp Beta"
        }
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a") // real phones; x86 is only emulators and would double the APK
            if (project.hasProperty("emulator")) abiFilters += "x86_64" // ./gradlew -Pemulator, to test old Android versions
        }
    }
    buildFeatures { buildConfig = true }
    dependenciesInfo { includeInApk = false } // an encrypted block only Google can read; F-Droid refuses it
    packaging { jniLibs { useLegacyPackaging = true } } // compressed: a much smaller download
    if (signing.isNotEmpty()) signingConfigs.create("release") {
        storeFile = file(signing.getProperty("storeFile"))
        storePassword = signing.getProperty("storePassword")
        keyAlias = signing.getProperty("keyAlias")
        keyPassword = signing.getProperty("storePassword")
    }
    buildTypes.getByName("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true // java.time before Android 8
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")
    val camerax = "1.4.2"
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("androidx.camera:camera-effects:$camerax")
    implementation("androidx.camera:camera-extensions:$camerax") // Night, HDR and Portrait of the phone maker
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.opencv:opencv:4.12.0") // finds faces and improves photos, on the phone
    testImplementation("junit:junit:4.13.2")
}
