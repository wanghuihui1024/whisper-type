import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/**
 * 内置默认通道的凭据，从 local.properties（不进仓库）或 -P 参数读取。
 * 留空则默认账号不带 Key，用户需要自己配置。
 */
val localProps = Properties().also { p ->
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { p.load(it) }
}

fun cfg(name: String, def: String = ""): String {
    val raw = localProps.getProperty(name) ?: (project.findProperty(name) as? String) ?: def
    return raw.replace("\\", "\\\\").replace("\"", "\\\"")
}

android {
    namespace = "com.aiime.keyboard"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.aiime.keyboard"
        // 便于与手机上已安装的旧包共存排查：./gradlew assembleDebug -PdevSuffix=true
        if (project.hasProperty("devSuffix")) applicationIdSuffix = ".dev"
        minSdk = 26
        targetSdk = 34
        // 发版只改这两个数字：versionCode 必须递增，否则老版本收不到更新提示
        versionCode = 2
        versionName = "1.1.0"
        resourceConfigurations += listOf("zh", "en")

        // 默认 AI 通道：建议指向自建转发代理（Key 存代理侧），而不是把厂商 Key 打进 APK
        buildConfigField("String", "AI_BUILTIN_KEY", "\"${cfg("AI_BUILTIN_KEY")}\"")
        buildConfigField("String", "AI_BUILTIN_BASE", "\"${cfg("AI_BUILTIN_BASE")}\"")
        buildConfigField("String", "AI_BUILTIN_MODEL", "\"${cfg("AI_BUILTIN_MODEL")}\"")

        // 版本来源：发行版 API（Gitee / GitHub 的 releases/latest）。
        // 多个地址用 ; 分隔，按顺序尝试；可在 local.properties 覆盖：
        // UPDATE_MANIFEST_URL=https://gitee.com/api/v5/repos/you/aiime/releases/latest
        buildConfigField(
            "String",
            "UPDATE_MANIFEST_URL",
            "\"${cfg("UPDATE_MANIFEST_URL", "https://gitee.com/api/v5/repos/junjie2048/whisper-type/releases/latest")}\""
        )
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
