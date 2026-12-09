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

/**
 * 正式签名：keystore/aiime-release.jks + local.properties 里的密码。
 * 存在就 release 和 debug 都用它签——两边签名一致，手机上才能用 debug 包
 * 验证「下载新版本 → 覆盖安装」这条链路，不会互相顶掉。
 * 文件缺失（换了台机器没拷 keystore）时退回 debug 签名，保证还能编译。
 */
val releaseKeyStore = rootProject.file("keystore/aiime-release.jks")
val hasReleaseKey = releaseKeyStore.exists()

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
        versionCode = 3
        versionName = "1.2.0"
        resourceConfigurations += listOf("zh", "en")

        // 默认 AI 通道：建议指向自建转发代理（Key 存代理侧），而不是把厂商 Key 打进 APK
        buildConfigField("String", "AI_BUILTIN_KEY", "\"${cfg("AI_BUILTIN_KEY")}\"")
        buildConfigField("String", "AI_BUILTIN_BASE", "\"${cfg("AI_BUILTIN_BASE")}\"")
        buildConfigField("String", "AI_BUILTIN_MODEL", "\"${cfg("AI_BUILTIN_MODEL")}\"")

        // 版本来源：发行版 API（Gitee / GitHub 的 releases/latest）。
        // 多个地址用 ; 分隔，按顺序尝试；可在 local.properties 覆盖：
        // UPDATE_MANIFEST_URL=https://gitee.com/api/v5/repos/you/aiime/releases/latest
        //
        // 注意：私有仓库的发行版接口匿名读不到（要 token，而 token 打进 APK 等于公开），
        // 所以仓库是公开的——源码、发行版、apk 都放在同一个仓库里。
        buildConfigField(
            "String",
            "UPDATE_MANIFEST_URL",
            "\"${cfg("UPDATE_MANIFEST_URL", "https://gitee.com/api/v5/repos/junjie2048/whisper-type/releases/latest")}\""
        )
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("aiime") {
                storeFile = releaseKeyStore
                storePassword = cfg("RELEASE_STORE_PASSWORD")
                keyAlias = cfg("RELEASE_KEY_ALIAS", "aiime")
                keyPassword = cfg("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (hasReleaseKey) {
                signingConfigs.getByName("aiime")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            // 与 release 同签名：真机上可以直接用 debug 包验证升级链路
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("aiime")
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
