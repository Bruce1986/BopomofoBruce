plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.bopomofobruce"
    compileSdk = 35
    // 剝除偵錯符號用。不寫的話 AGP 在這一層找不到工具，未剝除的 libbpmf.so 會原樣打包（ADR-0006 K7）。
    // 要和 :decoder、:decoder-native 同一版。
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.bopomofobruce"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "0.0.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // Ship matches what :decoder-native produces.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":common"))
    implementation(project(":ime"))
    implementation(project(":keyboards"))
    implementation(project(":decoder"))
    implementation(project(":theme"))
    implementation(project(":settings"))
    // :decoder-native 不直接 import；經由 :decoder 中介（W3-1 wiring 確認）

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.compose.ui.tooling.preview)

    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
}
