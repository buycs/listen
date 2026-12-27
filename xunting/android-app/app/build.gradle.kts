plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

import java.io.File
import java.util.Properties

val keystorePropsFile = rootProject.file("keystore/keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

// 优先读取 CI/环境变量注入，未设置时回退本地 keystore/keystore.properties
fun signingValue(envName: String, propName: String): String? =
    System.getenv(envName)?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(propName)?.takeIf { it.isNotBlank() }

val fixedStoreFile = signingValue("XUNTING_STORE_FILE", "storeFile")?.let { raw ->
    val direct = File(raw)
    if (direct.isAbsolute) direct else rootProject.file(raw)
}
val fixedStorePassword = signingValue("XUNTING_STORE_PASSWORD", "storePassword")
val fixedKeyAlias = signingValue("XUNTING_KEY_ALIAS", "keyAlias")
val fixedKeyPassword = signingValue("XUNTING_KEY_PASSWORD", "keyPassword")
val hasFixedKeystore = fixedStoreFile != null &&
    fixedStoreFile.exists() &&
    fixedStorePassword != null &&
    fixedKeyAlias != null &&
    fixedKeyPassword != null

// 关于页「支持项目」入口编译开关：默认开启；上架应用商店等场景可经 -PenableSponsorEntry=false 一键隐藏
val enableSponsorEntry = providers.gradleProperty("enableSponsorEntry").orNull
    ?.trim()
    ?.let { !it.equals("false", ignoreCase = true) }
    ?: true

android {
    namespace = "com.xunting"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.xunting"
        minSdk = 26
        targetSdk = 34
        versionCode = 14
        versionName = "1.0.10"

        // BuildConfig.ENABLE_SPONSOR_ENTRY：关于页右侧「支持项目」按钮是否渲染（关闭时「检查更新」铺满整行）
        buildConfigField("boolean", "ENABLE_SPONSOR_ENTRY", enableSponsorEntry.toString())

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        // ABI 过滤由下方 splits.abi.include 统一管理（AGP 不允许 ndk.abiFilters 与 splits 同时设置）
    }

    signingConfigs {
        if (hasFixedKeystore) {
            create("xuntingFixed") {
                storeFile = fixedStoreFile
                storePassword = fixedStorePassword
                keyAlias = fixedKeyAlias
                keyPassword = fixedKeyPassword
            }
        }
    }

    // ABI 分包：分别产出 arm64-v8a 与 armeabi-v7a 两个独立 Release APK，不生成超大 universal 包。
    // 不加 versionCode 偏移：双包保持同一 versionCode（14），确保 version.json 检查更新双架构一致。
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    // Release 产物自定义命名：ShijiBanting-v<versionName>-<abi>.apk（如 ShijiBanting-v1.0.10-arm64-v8a.apk）
    applicationVariants.all {
        val variant = this
        if (variant.buildType.name == "release") {
            variant.outputs.all {
                val outputImpl = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
                val abi = outputImpl.filters.firstOrNull { it.filterType == "ABI" }?.identifier
                val abiSuffix = if (!abi.isNullOrBlank()) "-$abi" else ""
                outputImpl.outputFileName = "ShijiBanting-v${variant.versionName}${abiSuffix}.apk"
            }
        }
    }

    buildTypes {
        debug {
            // 若本机存在 keystore/keystore.properties，则使用固定签名，确保开发期与正式版可免卸载覆盖安装
            if (hasFixedKeystore) {
                signingConfig = signingConfigs.getByName("xuntingFixed")
            }
            applicationIdSuffix = ""
            isDebuggable = true
        }
        release {
            if (hasFixedKeystore) {
                signingConfig = signingConfigs.getByName("xuntingFixed")
            }
            isMinifyEnabled = false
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
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // 配合 AndroidManifest extractNativeLibs="true"，确保 Android 11/12 安装时解压 libopenlist.so 并赋予可执行权限
            useLegacyPackaging = true
            // 保护 Go 编译的 libopenlist.so 不被 AGP 误 strip
            keepDebugSymbols += "**/libopenlist.so"
        }
        resources {
            // 保留多依赖同名许可证声明并去重，避免合并冲突；版权归属统一见 THIRD_PARTY_NOTICES.md
            pickFirsts += "/META-INF/AL2.0"
            pickFirsts += "/META-INF/LGPL2.1"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/io.netty.versions.properties"
            excludes += "/META-INF/DEPENDENCIES"
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

// 每次构建前自动将 web-console/ 同步到 assets/web/，保证 Cloudflare Pages 与本机本地兜底完全同源
val syncWebConsoleAssets by tasks.registering(Sync::class) {
    from(rootProject.file("../web-console")) {
        // Cloudflare Pages 专用响应头配置与 Node 回归脚本无需打入 APK
        exclude("_headers")
        exclude("tests/**")
    }
    into(file("src/main/assets/web"))
}

tasks.named("preBuild") {
    dependsOn(syncWebConsoleAssets)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    // Core & Lifecycle
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Jetpack Compose Material 3
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Coroutines & Serialization
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")

    // Room (SQLite)
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // DataStore Preferences
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Media3 (ExoPlayer + Session + OkHttp DataSource + Jellyfin FFmpeg 软解扩展)
    val media3Version = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")
    implementation("androidx.media3:media3-common:$media3Version")
    implementation("androidx.media3:media3-datasource:$media3Version")
    implementation("androidx.media3:media3-datasource-okhttp:$media3Version")
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")

    // M3: OkHttp 4 (OpenList WebDAV 列目录 + Range 断点续传)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // M2: EMQX MQTT (HiveMQ TLS) + Ktor CIO 本地兜底服务 + ZXing 配对二维码生成
    implementation("com.hivemq:hivemq-mqtt-client:1.3.3")
    implementation("io.ktor:ktor-server-core:2.3.12")
    implementation("io.ktor:ktor-server-cio:2.3.12")
    implementation("com.google.zxing:core:3.5.3")

    // Unit Tests
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
