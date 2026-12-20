import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.shellmgr.plugin.ocr"
    compileSdk = 36

    buildFeatures {
        // IPluginProvider.aidl 需要 AIDL 编译器；AGP 8 起默认关闭
        aidl = true
    }

    defaultConfig {
        applicationId = "com.shellmgr.plugin.ocr"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
        }
    }

    buildTypes {
        release {
            // 插件暂用 debug 签名：本地安装验证足够；正式分发再配独立 keystore
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
    }

    packaging {
        resources {
            excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
        }
    }
}

dependencies {
    // ★ 只有插件 APK 带第三方依赖（ML Kit 离线中英文 OCR，bundled 模型，不需要 GMS）。
    //   主 App 保持零第三方依赖 —— 插件在独立进程/独立 APK，不共享依赖树。
    //   中文包不含 Latin 选项类，英文模型要单独引 text-recognition（同 vFlow 的做法）。
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
