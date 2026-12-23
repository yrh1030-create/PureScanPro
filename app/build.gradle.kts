plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.purescan.pro"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.purescan.pro"
        minSdk = 24
        targetSdk = 35
        versionCode = 3
        versionName = "1.2.0"
        vectorDrawables { useSupportLibrary = true }
        // 只打包主流手机 CPU 架构，显著减小 APK 体积（OpenCV / ML Kit 都带有 so 库）
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 为了“开箱即可安装”，默认使用 debug 签名。正式发布请在 README 中按步骤换成自己的签名。
            signingConfig = signingConfigs.getByName("debug")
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
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "4g"
                it.maxParallelForks = 4
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                for (k in listOf("scan.samples", "scan.only")) System.getProperty(k)?.let { d -> it.systemProperty(k, d) }
            }
        }
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // OpenCV 与其他库可能同时携带 libc++_shared.so
            pickFirsts += "**/libc++_shared.so"
            useLegacyPackaging = true // 压缩运行库，安装包小很多，方便用微信传
        }
    }
}

dependencies {
    // ---------- Compose / AndroidX ----------
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // ---------- Room ----------
    val room = "2.6.1"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")

    // ---------- 图片加载（缩略图降采样，防 OOM） ----------
    implementation("io.coil-kt:coil-compose:2.7.0")

    // ---------- CameraX（无谷歌框架机型的内置扫描引擎） ----------
    val camerax = "1.4.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    // ---------- Google ML Kit ----------
    // 文档扫描（需要 Google Play 服务，国产机无 GMS 时自动回落到内置相机 + OpenCV）
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0-beta1")
    implementation("com.google.android.gms:play-services-base:18.5.0")
    // 中文离线 OCR（bundled 模型，打包进 APK，不依赖 GMS，完全离线）
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")

    // ---------- OpenCV（边缘检测 / 四角识别） ----------
    implementation("org.opencv:opencv:4.10.0")

    // ---------- 曲面还原模型的运行库（离线推理，模型在 assets/uvdoc_grid.onnx） ----------
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")

    // ---------- 云同步（WiFi 下后台自动上传：夸克网盘 / WebDAV） ----------
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // ---------- 本机单元测试（不进 APK） ----------
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("org.openpnp:opencv:4.9.0-0") // 提供 Windows 版 OpenCV 动态库
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.20.0") // 提供 Windows 版推理库
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
