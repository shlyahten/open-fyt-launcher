plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.android.launcher9"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.android.launcher9"
        minSdk = 24
        targetSdk = 34
        versionCode = 13
        versionName = "0.6.5"
    }

    androidResources {
        localeFilters += listOf("en", "ru")
    }

    signingConfigs {
        create("platform") {
            val repoKeystore = file("signing/platform.p12")
            val winKeystore = file("D:/Development/Android/Launcher/android-projects/tools/aosp-keys/platform.p12")
            val linuxKeystore = file("/mnt/hdd/android-projects/tools/aosp-keys/platform.p12")
            storeFile = when {
                repoKeystore.exists() -> repoKeystore
                winKeystore.exists() -> winKeystore
                else -> linuxKeystore
            }
            storePassword = "android"
            keyAlias = "platform"
            keyPassword = "android"
            storeType = "PKCS12"
            enableV1Signing = false
            enableV2Signing = true
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("platform")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("platform")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        viewBinding = true
        aidl = true
        buildConfig = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.recyclerview)
    implementation(libs.kotlinx.coroutines.android)
    // Material 3 (официальная AndroidX-библиотека): карточки, кнопки, слайдер,
    // прогресс, чипы, TextInputLayout, MaterialSwitch, ShapeableImageView.
    implementation(libs.material)
    testImplementation(libs.junit)
}
