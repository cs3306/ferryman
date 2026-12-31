plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.freeferry.phone"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "app.freeferry"
        minSdk = 26
        targetSdk = 36
        versionCode = providers.gradleProperty("app.code").get().toInt()
        versionName = providers.gradleProperty("app.version").get()
        ndk { abiFilters += "arm64-v8a" }
    }
    // 签名钥匙不在仓库里。没设这几个环境变量就用调试签名，自己编着玩不受影响
    val store = System.getenv("FREEFERRY_KEYSTORE")
    if (store != null) signingConfigs.create("release") {
        storeFile = file(store)
        storePassword = System.getenv("FREEFERRY_KEYSTORE_PASS")
        keyAlias = "freeferry"
        keyPassword = System.getenv("FREEFERRY_KEYSTORE_PASS")
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (store != null) "release" else "debug")
        }
    }
    packaging { jniLibs { useLegacyPackaging = true } }
}

dependencies {
    implementation(project(":common"))
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")
    implementation("com.google.zxing:core:3.6.0")
}
