package com.aiime.keyboard.ai

/**
 * 按应用决定「这句话该怎么写」。
 *
 * 读屏已经拿到包名，等于免费知道用户此刻在哪儿说话：微信里要短、口语、像真人；
 * 邮件里要完整、有称呼；终端里多说一个字都是噪音。豆包输入法走的是通用路线，
 * MosMos 靠桌面端的热键做场景判断——这里用包名直接换语气，比两边都省事。
 *
 * 纯函数，便于单测；包名表放在这里而不是散在提示词里，加一个应用只改一处。
 */
enum class AppScene(val label: String) {
    CHAT("聊天"),
    MAIL("邮件"),
    DOC("文档"),
    CODE("代码"),
    SOCIAL("社交"),
    OTHER("通用")
}

object ScenePolicy {

    private val CHAT = setOf(
        "com.tencent.mm",                 // 微信
        "com.tencent.mobileqq",           // QQ
        "com.tencent.tim",                // TIM
        "com.ss.android.lark",            // 飞书
        "com.alibaba.android.rimet",      // 钉钉
        "com.tencent.wework",             // 企业微信
        "org.telegram.messenger",
        "com.whatsapp",
        "org.thoughtcrime.securesms",
        "com.instagram.android"
    )

    private val MAIL = setOf(
        "com.tencent.androidqqmail",
        "com.netease.mail",
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "cn.com.foxmail.android",
        "com.yahoo.mobile.client.android.mail"
    )

    private val DOC = setOf(
        "cn.wps.moffice_eng",             // WPS
        "com.microsoft.office.word",
        "com.youdao.note",
        "com.evernote",
        "com.google.android.apps.docs",
        "md.obsidian",
        "com.notion.id",
        "com.tencent.docs"
    )

    private val CODE = setOf(
        "com.termux",
        "com.termux.api",
        "com.zerotermux",
        "com.aide.ui",
        "com.jetbrains",
        "ru.iiec.cxxdroid",
        "com.rhmsoft.code",
        "com.dreamcode.editor"
    )

    private val SOCIAL = setOf(
        "com.xingin.xhs",                 // 小红书
        "com.sina.weibo",                 // 微博
        "com.ss.android.ugc.aweme",       // 抖音
        "com.zhihu.android",
        "com.douban.frodo"
    )

    fun of(pkg: String?, appLabel: String? = null): AppScene {
        val p = pkg.orEmpty()
        val name = appLabel.orEmpty()
        return when {
            p in CHAT || name.contains("微信") || name.contains("QQ") -> AppScene.CHAT
            p in MAIL || name.contains("邮箱") || name.contains("邮件") -> AppScene.MAIL
            p in DOC || name.contains("文档") || name.contains("笔记") -> AppScene.DOC
            p in CODE || name.contains("Termux") -> AppScene.CODE
            p in SOCIAL || name.contains("小红书") || name.contains("微博") -> AppScene.SOCIAL
            else -> AppScene.OTHER
        }
    }

    /**
     * 该场景下让模型照着写的语气。
     * 聊天沿用用户自己选的自然/简洁/热情/幽默，其它场景以场景为准——
     * 在邮件里「幽默」是帮倒忙，用户选的语气只作为次要修饰。
     */
    fun toneFor(scene: AppScene, baseTone: String): String = when (scene) {
        AppScene.CHAT -> "$baseTone；像微信里真人聊天，短句，不要书面语"
        AppScene.MAIL -> "正式、完整，补上称呼与必要的礼貌用语，句子可以长一些；用户的偏好是$baseTone，但以得体为先"
        AppScene.DOC -> "书面、条理清楚，必要时分点；用户的偏好是$baseTone，但不要口语化"
        AppScene.CODE -> "不要润色、不要解释、不要客套，把意思准确写成一句话"
        AppScene.SOCIAL -> "轻松有网感，短句，最多带一个 emoji；用户的偏好是$baseTone"
        AppScene.OTHER -> baseTone
    }

    /** 单条回复的字数上限：聊天短、邮件长。 */
    fun maxChars(scene: AppScene): Int = when (scene) {
        AppScene.CHAT -> 30
        AppScene.MAIL -> 80
        AppScene.DOC -> 60
        AppScene.CODE -> 80
        AppScene.SOCIAL -> 40
        AppScene.OTHER -> 30
    }

    /**
     * 语音整理强度的默认档：聊天要干净利落，代码/终端一个字都别动。
     * 用户手动选过档位就以用户为准，这里只作为「没选过」时的建议。
     */
    fun defaultVoiceLevel(scene: AppScene): String = when (scene) {
        AppScene.CODE -> "raw"
        AppScene.MAIL, AppScene.DOC -> "tight"
        else -> "standard"
    }

    /** 这个场景适合「说完直接发送」吗：只有聊天类应用有明确的发送动作。 */
    fun allowsAutoSend(scene: AppScene): Boolean = scene == AppScene.CHAT
}
