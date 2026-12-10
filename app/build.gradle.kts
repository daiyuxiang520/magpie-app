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
        targetSdk = 34
        versionCode = 28
        versionName = "0.1.6035"
        ndk { abiFilters += "arm64-v8a" }
        // 更新源由构建方注入（local.properties: magpie.feedUrl），开源版默认为空
        buildConfigField("String", "FEED_URL", "\"" + (prop("magpie.feedUrl") ?: "") + "\"")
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
            isMinifyEnabled = false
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
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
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
}
