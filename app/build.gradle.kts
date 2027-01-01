plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.bopomofobruce"
    compileSdk = 35
    // 剝除偵錯符號用。不寫的話 AGP 在這一層找不到工具，未剝除的 libbpmf.so 會原樣打包（ADR-0006 K7）。
    ndkVersion = libs.versions.ndk.get()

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
        // 附近鍵預測：owner 2026-12-28 裁決先只放測試版。
        debug { buildConfigField("boolean", "TYPO_TOLERANCE", "true") }
        release {
            buildConfigField("boolean", "TYPO_TOLERANCE", "false")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// NoBackupTest 直接讀這兩個檔；不登記的話，只改它們時 Gradle 會沿用上次的測試結果。
tasks.withType<Test>().configureEach {
    inputs.files("src/main/AndroidManifest.xml", "src/main/res/xml/data_extraction_rules.xml")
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
