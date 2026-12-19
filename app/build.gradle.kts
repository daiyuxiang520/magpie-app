import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// 从 local.properties / gradle 属性 / 环境变量读取配置（local.properties 不入库）
val localProps: Properties = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun prop(key: String): String? =
    localProps.getProperty(key) ?: (project.findProperty(key) as String?) ?: System.getenv(key)


android {
    namespace = "com.usemagpie.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.usemagpie.app"
        minSdk = 24
        targetSdk = 35
        // App 自有版本语义：与内置网关二进制版本解耦，便于独立发版/商店上报。
        // 网关版本单独通过 BuildConfig.GATEWAY_VERSION 暴露，供「关于」页显示。
        versionName = "1.0.1"
        versionCode = 101
        ndk { abiFilters += "arm64-v8a" }
        // 内置网关（libmagpie.so）的版本号：构建期从二进制里正则抠出，只读展示用，不影响 App 版本。
        buildConfigField("String", "GATEWAY_VERSION", "\"" + findGatewayVersion() + "\"")
        // 更新源由构建方注入（local.properties: magpie.feedUrl），开源版默认为空
        buildConfigField("String", "FEED_URL", "\"" + (prop("magpie.feedUrl") ?: "") + "\"")
        // 备用更新源：主源不可达时自动回落
        buildConfigField("String", "FALLBACK_FEED_URL", "\"" + (prop("magpie.fallbackFeedUrl") ?: "") + "\"")
        // 仅本机自建 HTTP 服务时才需要开启明文流量
        manifestPlaceholders["allowCleartext"] = prop("magpie.allowCleartext") ?: "false"
    }

    signingConfigs {
        create("release") {
            val ks = prop("magpie.keystore")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = prop("magpie.storePassword")
                keyAlias = prop("magpie.keyAlias") ?: "magpie"
                keyPassword = prop("magpie.keyPassword")
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        release {
            // R8 开启：原来 isMinifyEnabled=false，classes.dex 32MB + classes2.dex 10MB 全裸打包。
            // 现在有完整源码，shrink 掉未引用代码 + 混淆，dex 体积大幅下降。
            // 序列化相关规则见 app/proguard-rules.pro（漏了会在 release 包解析 usage.jsonl 时崩）。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        // android.util.Log 之类在 JVM 单测里是 stub，会抛 "not mocked"；返回默认值即可。
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        jniLibs {
            // true：native 库以压缩形式存放在 APK 里（80MB 级），安装时解压到 lib 目录。
            // 改成 false 会让 APK 直接膨胀到 ~190MB（未压缩 .so），不值得，保持 true。
            useLegacyPackaging = true
            // 可选「轻量包」：-Pmagpie.dropBun=true 时剔掉 Bun 插件运行时（未压缩 86MB，
            // 压缩后约占 APK 30~40MB）。网关不依赖它启动（GatewayManager 只在文件存在时
            // 才设 MAGPIE_BUN），代价是面板里依赖 JS 插件运行时的插件功能不可用。
            if (prop("magpie.dropBun")?.toBoolean() == true) {
                // AGP 的 jniLibs.excludes 按「包内路径」匹配，必须用 **/ 前缀才会命中
                excludes += "**/libmagpiebun.so"
            }
        }
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}


/**
 * 从内置的 libmagpie.so 中提取 magpie 版本号（形如 0.1.6064）。
 * 二进制里还嵌着依赖库的版本串，取出现次数最多的那个即为网关自身版本。
 * 找不到时回落到 "-dev"，避免构建失败。
 */
fun findGatewayVersion(): String {
    val so = file("src/main/jniLibs/arm64-v8a/libmagpie.so")
    if (!so.exists()) return "0.0.0-dev"
    val bytes = so.readBytes()
    val text = String(bytes, Charsets.ISO_8859_1)
    val re = Regex("""0\.1\.\d{4}""")
    return re.findAll(text)
        .groupingBy { it.value }
        .eachCount()
        .maxByOrNull { it.value }
        ?.key ?: "0.0.0-dev"
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.webkit)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    // 纯函数单测（JVM）。不引 Robolectric：只测不依赖 Android framework 的逻辑。
    testImplementation(libs.junit)
}
