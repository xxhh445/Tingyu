plugins {
    alias(libs.plugins.android.application)
    id("org.jetbrains.kotlin.plugin.compose")
}

java {
    toolchain {
        // Miuix 0.9.4 是 Java 21 字节码，构建用 JDK 21
        // （~/workspace/android-tools/jdk21），同 Y cam。
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

android {
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    namespace = "com.lin.xmly"

    defaultConfig {
        applicationId = "com.lin.xmly"
        // HyperOS 风格 + 玻璃模糊：minSdk 33 起可用 RenderEffect 背景模糊，
        // lin 的小米 15 Pro 远高于此；不为旧机型做降级包袱。
        minSdk = 33
        targetSdk = 37
        versionCode = 42
        versionName = "0.8.2"
        ndk { abiFilters += "arm64-v8a" }
        // 轻量化：只保留简体中文资源（其余语言走默认 values），
        // 砍掉 core/media3 带进来的 70+ 语言包。
        resourceConfigurations += listOf("zh-rCN")
    }

    packaging {
        resources {
            // 依赖的 .version 标记文件对运行无用，不进包（LICENSE 保留）。
            excludes += "META-INF/*.version"
        }
        jniLibs {
            // .so 直接从 APK 加载，不解压落地，装包体积与空间都省。
            useLegacyPackaging = false
        }
    }

    buildTypes {
        getByName("release") {
            // 轻量化主力：R8 代码裁剪/混淆/优化 + 资源收缩。
            // Debug 包 38MB 主要是未裁剪的 Miuix 图标库/Compose/Media3 全量 dex，
            // Release 只留实际用到的图标与类。
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            // 默认生成未签名的 Release，发布时在仓库外使用原签名密钥。
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures { compose = true }

    // Robolectric 全界面渲染复检（test-only，不进 APK）
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "1536m"
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty(
                "robolectric.dependency.dir",
                rootProject.file("../../.gradle/robolectric-dependency-jars").absolutePath,
            )
            it.systemProperty(
                "xmly.screenshot.dir",
                rootProject.file("mockups/audit-0.4.0").absolutePath,
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    // activity-ktx/core-ktx 虽未直接使用，但声明它们把传递依赖钉到
    // 本地种子仓已有的新版本（去掉会回落到未缓存的旧版、离线构建失败）；
    // 包体由 R8 裁剪，不靠删声明。
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.icons)
    implementation(libs.miuix.blur) // 真 backdrop 玻璃模糊（minSdk 33 满足其要求）
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.runtime)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("junit:junit:4.13.2")
    // 网络/JSON/图片先用平台能力（HttpURLConnection + org.json + BitmapFactory），
    // 骨架阶段少依赖、少种子仓；稳定后再评估 OkHttp/Coil。
}
