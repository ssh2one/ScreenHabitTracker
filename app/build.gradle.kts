plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.habittracker.screenlog"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.habittracker.screenlog"
        minSdk = 29
        targetSdk = 34
        versionCode = 3
        versionName = "2.1.0"
    }

    val keystoreFile = file("release-secret.keystore")
    val hasCustomSigning = keystoreFile.exists() &&
        !System.getenv("SIGNING_STORE_PASSWORD").isNullOrBlank() &&
        !System.getenv("SIGNING_KEY_ALIAS").isNullOrBlank() &&
        !System.getenv("SIGNING_KEY_PASSWORD").isNullOrBlank()

    signingConfigs {
        if (hasCustomSigning) {
            create("secretPersonal") {
                storeFile = keystoreFile
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (hasCustomSigning) {
                signingConfig = signingConfigs.getByName("secretPersonal")
            }
        }
        getByName("release") {
            isMinifyEnabled = false
            if (hasCustomSigning) {
                signingConfig = signingConfigs.getByName("secretPersonal")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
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
        viewBinding = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
