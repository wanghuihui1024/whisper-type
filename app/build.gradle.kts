import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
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

/**
 * 发版包绝不能退回 debug 签名：证书一变，所有已装用户都装不上新版本
 * （Flyme 会报「安装包无效或不兼容」，实为 INSTALL_FAILED_UPDATE_INCOMPATIBLE）。
 * 所以缺 keystore 时只拦「release 相关任务」，assembleDebug 照常能编。
 */
val wantsRelease = gradle.startParameter.taskNames.any {
    it.contains("Release", ignoreCase = true) || it.contains("bundle", ignoreCase = true)
}
if (wantsRelease && !hasReleaseKey) {
    throw GradleException(
        "缺少正式签名文件 keystore/aiime-release.jks，拒绝打 release 包。\n" +
            "换电脑时必须先把 keystore/ 和 local.properties 里的 RELEASE_STORE_PASSWORD / RELEASE_KEY_PASSWORD 拷过来。\n" +
            "证书指纹应为 SHA-256: 8d7abb84824723d74f7ef1901da647416fc6da7cad27f6d50e8933e5d03fa5e0"
    )
}

/**
 * 离线语音转文字：sherpa-onnx 官方只在 GitHub Release 发 AAR（不进 Maven Central），
 * 37MB 也不适合入库。首次构建自动下载到 app/libs 并校验 SHA-256，之后离线可用；
 * 用 static-link-onnxruntime 版本，避免再拖一个 39MB 的 onnxruntime 依赖。
 */
val offlineAsrVersion = "2.0.1"
val offlineAsrAarName = "sherpa-onnx-static-link-onnxruntime-$offlineAsrVersion.aar"
val offlineAsrAar = rootProject.file("app/libs/$offlineAsrAarName")
val offlineAsrSha256 = "07e042d97f3a6bd5b7fe74d4eef0513dc01a714b16c15a903250095aba43a575"
fun sha256Of(file: File): String =
    MessageDigest.getInstance("SHA-256").let { md ->
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }
if (!offlineAsrAar.exists() || !sha256Of(offlineAsrAar).equals(offlineAsrSha256, ignoreCase = true)) {
    offlineAsrAar.parentFile.mkdirs()
    val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$offlineAsrVersion/$offlineAsrAarName"
    val tmp = File(offlineAsrAar.parentFile, offlineAsrAarName + ".tmp")
    try {
        println("下载离线语音库 $url ...")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 120_000
        conn.inputStream.use { input ->
            tmp.outputStream().use { input.copyTo(it) }
        }
        if (!sha256Of(tmp).equals(offlineAsrSha256, ignoreCase = true)) {
            throw GradleException("离线语音库下载校验失败，请删除 ${tmp.path} 后重试")
        }
        if (!tmp.renameTo(offlineAsrAar)) {
            tmp.copyTo(offlineAsrAar, overwrite = true)
            tmp.delete()
        }
    } catch (e: Exception) {
        tmp.delete()
        throw GradleException("下载离线语音库失败：$url\n${e.message}", e)
    }
}

android {
    namespace = "com.aiime.keyboard"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.aiime.keyboard"
        // 便于与手机上已安装的旧包共存排查：./gradlew assembleDebug -PdevSuffix=true
        if (project.hasProperty("devSuffix")) applicationIdSuffix = ".dev"
        minSdk = 26
        targetSdk = 35
        // 发版只改这两个数字：versionCode 必须递增，否则老版本收不到更新提示
        versionCode = 20
        versionName = "1.3.2"
        resourceConfigurations += listOf("zh", "en")

        // 只保留 arm64：离线语音的 sherpa-onnx so（23MB）+ ML Kit OCR so（10MB）
        // 都是按 ABI 平铺的，带上 armeabi-v7a 会让 APK 冲到 142MB，
        // 远超 Gitee 发行版附件的 100MB 上限。现在主流设备都是 arm64。
        // x86 / x86_64 只在模拟器上用到，本来就不带。
        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        // 默认 AI 通道：建议指向自建转发代理（Key 存代理侧），而不是把厂商 Key 打进 APK
        buildConfigField("String", "AI_BUILTIN_KEY", "\"${cfg("AI_BUILTIN_KEY")}\"")
        buildConfigField("String", "AI_BUILTIN_BASE", "\"${cfg("AI_BUILTIN_BASE")}\"")
        buildConfigField("String", "AI_BUILTIN_MODEL", "\"${cfg("AI_BUILTIN_MODEL")}\"")
        // 内置账号的语音模型单独可配：厂商 Key 没买 ASR 资源包时留空，
        // 免得语音按钮点下去只会拿到「余额不足」。
        buildConfigField("String", "AI_BUILTIN_ASR_MODEL", "\"${cfg("AI_BUILTIN_ASR_MODEL")}\"")

        // 版本来源：多源，; 分隔按顺序尝试，可在 local.properties 覆盖。
        // 第一源为仓库内静态 update.json（raw 直链，不占 API 配额）；
        // 第二源为发行版 API 兜底。别只用 api/v5/releases/latest：
        // Gitee 匿名 API 限流 60 次/小时，超限返回 403，客户端会静默收不到更新提示。
        // UPDATE_MANIFEST_URL=https://gitee.com/junjie2048/whisper-type/raw/master/update.json;https://gitee.com/api/v5/repos/junjie2048/whisper-type/releases/latest
        //
        // 注意：私有仓库的发行版接口匿名读不到（要 token，而 token 打进 APK 等于公开），
        // 所以仓库是公开的——源码、发行版、apk 都放在同一个仓库里。
        buildConfigField(
            "String",
            "UPDATE_MANIFEST_URL",
            "\"${cfg("UPDATE_MANIFEST_URL", "https://gitee.com/junjie2048/whisper-type/raw/master/update.json;https://gitee.com/api/v5/repos/junjie2048/whisper-type/releases/latest")}\""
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
            // 上面已经拦过「无 keystore 打 release」，这里不会走到 null
            signingConfig = signingConfigs.findByName("aiime")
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

    packaging {
        jniLibs {
            // Rime / OCR / sherpa 的 so 默认不压缩（为运行期 mmap 对齐）。
            // 压进 APK 再省约 18MB，Gitee 100MB 附件上限才装得下；
            // 代价是安装时多一次解压，对输入法体积与首启影响可忽略。
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // 离线语音转文字（Whisper / SenseVoice 等端侧模型推理）
    implementation(files(offlineAsrAar))

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // 截图 OCR 兜底：微信 8.0.52+ 不给无障碍节点树，只能自己截图认字。
    // 中文识别用 bundled 版模型（离线、不走 Play 服务、无网络请求），代价是包体约 +20MB。
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    // API Key 等敏感配置的加密存储：EncryptedSharedPreferences（Keystore 加密，换机不可读）
    implementation("androidx.security:security-crypto:1.0.0")

    // JVM 单元测试：只测不依赖 Android framework 的纯逻辑。
    // android.jar 里的 org.json 是空壳（方法直接抛 "not mocked"），要带真实实现。
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
