package com.aiime.keyboard.ime

import com.aiime.keyboard.data.EmojiSearch

/** 键盘页面：字母 / 符号 / 表情 */
internal enum class Page { LETTERS, SYMBOLS, EMOJI }

/**
 * 符号分类：底部一排图标切换，照微信输入法的做法分
 * 最近使用 / 中文 / 英文 / 数字 / 数学 / 特殊 / 箭头。
 *
 * 以前是五页符号靠「1/5」一路点着翻，找下划线得靠记忆翻到第几屏；
 * 现在每类一屏，点图标直达，翻页键也就不需要了。
 */
internal enum class SymbolGroup(val icon: String, val title: String) {
    RECENT("🕘", "最近"),
    CHINESE("。，", "中文"),
    ENGLISH("?!", "英文"),
    DIGIT("123", "数字"),
    MATH("±", "数学"),
    SPECIAL("★", "特殊"),
    ARROW("→", "箭头"),

    /**
     * 表情单独占一个分类，不摆在上屏主键区。
     * 它不是字符网格，点它会直接切到表情页（见 AiImeService 的 SymbolTab 分支），
     * 这样九键/全键盘底行都不用为了一个表情键去挤空格和完成。
     */
    EMOJI("😊", "表情");

    /** 键面两行：上面图标、下面分类名，纯图标认不出来时还有字兜底 */
    val tabLabel: String get() = "$icon\n$title"

    companion object {
        /** 按枚举名还原上次的分类；名字对不上（改过枚举）就回中文。 */
        fun fromId(id: String): SymbolGroup =
            values().firstOrNull { it.name == id } ?: CHINESE
    }
}

internal sealed interface KeyAction {
    data class Text(val value: String) : KeyAction
    data object Shift : KeyAction
    data object Delete : KeyAction
    data object Enter : KeyAction
    data object Space : KeyAction
    /**
     * 进符号页。[group] 非空表示直接落到该分类：
     * 「123」键要的是数字，点开就该看见 0-9，而不是上次停留的那一屏。
     */
    data class ToSymbols(val group: SymbolGroup? = null) : KeyAction
    data object ToLetters : KeyAction
    /** 表情页直达：以前要从符号页连点四次 » 才翻得到 */
    data object ToEmoji : KeyAction
    /** 底部符号分类：点图标切到对应的一屏符号 */
    data class SymbolTab(val group: SymbolGroup) : KeyAction

    data object ToggleChinese : KeyAction
    /** 占位：把整行往右推，模拟电脑键盘的阶梯错位 */
    data object Spacer : KeyAction
    /** 表情页：进入搜索模式 */
    data object EmojiSearch : KeyAction
    /** 表情页：退出搜索模式（回到普通表情页） */
    data object EmojiSearchClear : KeyAction
    /**
     * 选中一个表情直接上屏。
     *
     * 不能复用 [Text]：搜索态下所有 Text 都被当成关键词吃掉，
     * 结果行点一下只会往搜索框里塞一个 emoji 字符（还会被过滤掉），表情反而选不了。
     */
    data class EmojiPick(val value: String) : KeyAction
    /** 占位：无副作用（搜索框文本、无结果提示等） */
    data object Noop : KeyAction
}

internal data class KeySpec(
    val label: String,
    val weight: Float = 1f,
    val action: KeyAction,
    val accent: Boolean = false,
    val highlight: Boolean = false,
    val textSize: Float = 21f
)

internal data class RowSpec(val keys: List<KeySpec>, val paddingDp: Int = 0)

internal object KeyboardLayouts {
    private val KEY_LABEL_SIZE = 18f

    /** 默认会被画成彩色 emoji 的这些符号，键面加上 U+FE0E 强制走文字字形。 */
    private const val TEXT_PRESENTATION = "♠♣♥♦☺☻☀☁☂☃☾☽"

    /**
     * 左下角 ⇧ 格。键面固定按 ⇧ 建键，组合态只改这一格的文字和点击语义
     * （见 AiImeService 的 updateSemiSlot），不能再靠重建整块键盘去换字。
     */
    fun shiftSlotKey(shift: Boolean, width: Float = 1.3f): KeySpec =
        KeySpec("⇧", width, KeyAction.Shift, highlight = shift, textSize = 17f)

    /**
     * 字母键：键面恒为大写，跟 iOS / Gboard 以及自家九宫格的 ABC 字母组一致。
     * 注意键位是在建键盘时一次性生成的，[KeyAction.Text] 里只放小写字母原文；
     * 上屏时再按当时的 shift 决定大小写（见 AiImeService onKey），否则大小写会被烘死在键位上。
     */
    fun charKey(c: Char): KeySpec =
        KeySpec(c.uppercaseChar().toString(), 1f, KeyAction.Text(c.toString()), textSize = KEY_LABEL_SIZE)

    /** 九宫格：2-9 每键对应一组字母，按键直接喂数字码给 Rime 的 t9_pinyin / t9_wubi 方案。 */
    fun t9Rows(chinese: Boolean, enterLabel: String): List<RowSpec> {
        fun digitKey(digit: String, letters: String, size: Float = 15f): KeySpec {
            val label = if (letters.isEmpty()) digit else "$digit\n$letters"
            return KeySpec(label, 1f, KeyAction.Text(digit), textSize = size)
        }
        return listOf(
            RowSpec(listOf(
                // 逗号句号的键面跟着中英切换走，和全键盘一致：中文显示全角「，」
                KeySpec(punctLabel(",", chinese), 1f, KeyAction.Text(","), textSize = 18f),
                digitKey("2", "ABC"),
                digitKey("3", "DEF")
            )),
            RowSpec(listOf(
                digitKey("4", "GHI"),
                digitKey("5", "JKL"),
                digitKey("6", "MNO")
            )),
            RowSpec(listOf(
                digitKey("7", "PQRS"),
                digitKey("8", "TUV"),
                digitKey("9", "WXYZ")
            )),
            RowSpec(listOf(
                // 句号和空格换了位置：句号挪到第四行左侧（挨着字母区，连打逗号句号更顺），
                // 空格挪到最底行正中，拇指够得着
                KeySpec(punctLabel(".", chinese), 1f, KeyAction.Text("."), textSize = 18f),
                KeySpec("", 1f, KeyAction.ToggleChinese, highlight = chinese),
                KeySpec("⌫", 1f, KeyAction.Delete, textSize = 17f)
            )),
            RowSpec(listOf(
                // 九键的每一行都必须是 1 : 1 : 1，三列才会上下压在一条竖线上；
                // 底行曾经为了塞「123/符」调成 1.1 / 0.95 / 0.95，结果整列错开半格，
                // 一眼就能看出来歪。这里回到等比，长标签（123/符）靠字号解决。
                KeySpec("123/符", 1f, KeyAction.ToSymbols(SymbolGroup.DIGIT), textSize = 12f),
                KeySpec("空格", 1f, KeyAction.Space, textSize = 13f),
                KeySpec(enterLabel, 1f, KeyAction.Enter, accent = true, textSize = 13f)
            ))
        )
    }

    /**
     * 全键盘：四行都按 10 格等分，键宽才会上下对齐。
     *
     * 第二行不再放撇号（符号页里有），改成两侧各 0.5 的留白，跟 iOS / 搜狗 / 微信一致；
     * 第三行 ⇧、⌫ 各 1.5，正好补满 10 格。
     */
    fun letterRows(shift: Boolean, chinese: Boolean, enterLabel: String): List<RowSpec> = listOf(
        RowSpec("qwertyuiop".map { charKey(it) }),
        RowSpec(
            listOf(KeySpec("", 0.5f, KeyAction.Spacer)) +
                "asdfghjkl".map { charKey(it) } +
                listOf(KeySpec("", 0.5f, KeyAction.Spacer))
        ),
        RowSpec(
            listOf(shiftSlotKey(shift, 1.5f)) + "zxcvbnm".map { charKey(it) } + listOf(
                KeySpec("⌫", 1.5f, KeyAction.Delete, textSize = 19f)
            )
        ),
        RowSpec(bottomRowKeys(chinese, enterLabel))
    )

    /**
     * 字母页底行，合计 10 格。
     *
     * 去掉常驻的「；」（符号页第 1 屏就有，而且组合态它已经会顶替左下角 ⇧），
     * 把空间让给空格和表情直达：空格 3.95 格 ≈ 39.5%，和微信键盘差不多。
     * 逗号句号的键面跟着中英切换走，中文模式显示「，」「。」。
     */
    fun bottomRowKeys(chinese: Boolean, enterLabel: String): List<KeySpec> = listOf(
        // 「123/符」比单纯 123 更贴实际：这一页进去先是数字，但底部还有中文/英文/数学/箭头等分类，
        // 找符号的人也是点这个键。1.1 格只有 48dp，12sp 也会被挤成「123/」换行「符」，
        // 所以给它扩到 1.5 格（空格从 3.95 让出 0.4，仍是全键盘最长的一格），13sp 一行放得下
        KeySpec("123/符", 1.5f, KeyAction.ToSymbols(SymbolGroup.DIGIT), textSize = 13f),
        KeySpec(punctLabel(",", chinese), 0.85f, KeyAction.Text(","), textSize = 20f),
        KeySpec("空格", 4.4f, KeyAction.Space, textSize = 15f),
        KeySpec(punctLabel(".", chinese), 0.85f, KeyAction.Text("."), textSize = 20f),
        // 中英切换贴在空格右侧，键面由 LangKeyView 自己画
        KeySpec("", 1.1f, KeyAction.ToggleChinese, highlight = chinese),
        KeySpec(enterLabel, 1.3f, KeyAction.Enter, accent = true, textSize = 15f)
    )

    /** 逗号/句号键面：中文模式显示全角，跟实际输出一致。 */
    fun punctLabel(halfShape: String, chinese: Boolean): String = when {
        !chinese -> halfShape
        halfShape == "," -> "，"
        else -> "。"
    }

    /** 表情页：常用 emoji，点一下直接上屏；第一行是搜索入口。 */
    fun emojiRows(chinese: Boolean, enterLabel: String): List<RowSpec> {
        val faces = listOf("😀", "😂", "🤣", "😊", "😍", "😘", "😎", "🤔", "😅", "😭")
        val hands = listOf("👍", "👎", "👏", "🙏", "💪", "🤝", "✌️", "👌", "🫶", "🤞")
        val misc = listOf("❤️", "💔", "🔥", "⭐", "🎉", "🎁", "☕", "🌙", "☀️", "🍀")
        return listOf(
            RowSpec(listOf(KeySpec("🔍 搜表情", 10f, KeyAction.EmojiSearch, textSize = 16f))),
            RowSpec(faces.map { KeySpec(it, 1f, KeyAction.EmojiPick(it), textSize = KEY_LABEL_SIZE) }),
            RowSpec(hands.map { KeySpec(it, 1f, KeyAction.EmojiPick(it), textSize = KEY_LABEL_SIZE) }),
            RowSpec(misc.map { KeySpec(it, 1f, KeyAction.EmojiPick(it), textSize = KEY_LABEL_SIZE) }),
            emojiBottomRow(chinese, enterLabel)
        )
    }

    /**
     * 表情搜索模式：搜索词行 + 字母三行 + 一行结果 + 底部行。
     *
     * 之前这里只有搜索词行和结果网格，键盘上根本没有字母键，关键词打不进去
     * （搜索框点了是 Noop，ABC 直接退出搜索），等于搜索功能没法用。
     * 现在把字母区嵌进来，打字就落进搜索词；结果只留一行 10 个，
     * 靠继续输入收窄，避免键盘比表情页高出一大截。
     */
    fun emojiSearchRows(
        query: String,
        results: List<String>,
        chinese: Boolean,
        enterLabel: String
    ): List<RowSpec> {
        val out = mutableListOf<RowSpec>()
        out.add(
            RowSpec(
                listOf(
                    KeySpec("‹", 1.1f, KeyAction.EmojiSearchClear, textSize = 17f),
                    KeySpec("🔍", 1.1f, KeyAction.Noop, textSize = 17f),
                    KeySpec(
                        if (query.isEmpty()) "输关键词：笑 / 赞 / 爱心 / heart" else query,
                        6f,
                        KeyAction.Noop,
                        textSize = 15f
                    ),
                    KeySpec("⌫", 1.4f, KeyAction.Delete, textSize = 19f)
                )
            )
        )
        // 字母键三行照搬字母页：搜索态下按下的字母由服务侧截流进搜索词
        out.addAll(
            letterRows(false, chinese, enterLabel).take(3).map { row ->
                RowSpec(
                    row.keys.map { key ->
                        // 搜索不区分大小写，⇧ 在这里既没用又显得坏掉，换成错位占位
                        if (key.action == KeyAction.Shift) {
                            KeySpec("", key.weight, KeyAction.Spacer)
                        } else {
                            key
                        }
                    },
                    row.paddingDp
                )
            }
        )
        if (results.isEmpty()) {
            out.add(
                RowSpec(
                    listOf(
                        KeySpec(
                            if (query.isEmpty()) "输入关键词找表情" else "没有匹配的表情，换个词试试",
                            10f,
                            KeyAction.Noop,
                            textSize = 14f
                        )
                    )
                )
            )
        } else {
            out.add(
                RowSpec(
                    results.take(10).map {
                        KeySpec(it, 1f, KeyAction.EmojiPick(it), textSize = KEY_LABEL_SIZE)
                    }
                )
            )
        }
        out.add(
            RowSpec(
                listOf(
                    KeySpec("ABC", 1.6f, KeyAction.ToLetters, textSize = 15f),
                    KeySpec("表情", 5.2f, KeyAction.EmojiSearchClear, textSize = 15f),
                    KeySpec(enterLabel, 3.2f, KeyAction.Enter, accent = true, textSize = 15f)
                )
            )
        )
        return out
    }

    /**
     * 表情页底部行：返回 / 逗号 / 空格 / 句号 / 回车，合计 10 格。
     *
     * 表情现在是符号页的一个分类，所以这里的「返回」回符号页（停在原来那个分类），
     * 从符号页再点一次「‹ 返回」才回字母页——和面板里的层级一致。
     * 原来是「ABC + ‹」两个都回字母页，左边的 ABC 不像返回键、右边的 ‹ 又只有
     * 十来个像素宽，进了表情页只看得到「怎么退出去」；现在合成一个带箭头的宽键。
     */
    fun emojiBottomRow(chinese: Boolean, enterLabel: String): RowSpec = RowSpec(
        listOf(
            KeySpec("‹ 返回", 1.6f, KeyAction.ToSymbols(), textSize = 13f),
            KeySpec(punctLabel(",", chinese), 0.9f, KeyAction.Text(","), textSize = 20f),
            KeySpec("空格", 5.1f, KeyAction.Space, textSize = 15f),
            KeySpec(punctLabel(".", chinese), 0.9f, KeyAction.Text("."), textSize = 20f),
            KeySpec(enterLabel, 1.5f, KeyAction.Enter, accent = true, textSize = 15f)
        )
    )

    // region 符号页：底部一排分类图标 + 上面三行符号（照微信输入法）

    /**
     * 统一 3 行 × 10 格。分类之间只换内容不换网格，
     * 点图标切换时键位不会跳，手指可以接着按同一个位置。
     */
    private fun symbolGrid(vararg rows: String): List<RowSpec> = rows.map { line ->
        RowSpec(line.map { ch ->
            // 花色、笑脸、天气这几个码位在 Android 上会走彩色 emoji 字体，混在一片单色符号里很跳，
            // 补一个 U+FE0E（文本呈现选择符）让它们按普通字符画；上屏的仍是原字符。
            val label = if (ch in TEXT_PRESENTATION) "$ch\uFE0E" else ch.toString()
            KeySpec(label, 1f, KeyAction.Text(ch.toString()), textSize = KEY_LABEL_SIZE)
        })
    }

    private fun blankRow(): RowSpec =
        RowSpec((0 until 10).map { KeySpec("", 1f, KeyAction.Spacer) })

    /**
     * 最近使用：记最近 30 个上过屏的符号，新的排最前（见 AiImeService.rememberSymbol）。
     * 还没用过就不画 30 个空键帽，只留一句提示。
     */
    private fun recentGrid(recent: List<String>): List<RowSpec> {
        val items = recent.take(30)
        if (items.isEmpty()) {
            return listOf(
                RowSpec(
                    listOf(
                        KeySpec("", 1.2f, KeyAction.Spacer),
                        KeySpec("用过的符号会出现在这里", 7.6f, KeyAction.Noop, textSize = 13f),
                        KeySpec("", 1.2f, KeyAction.Spacer)
                    )
                ),
                blankRow(),
                blankRow()
            )
        }
        return (0 until 3).map { r ->
            RowSpec((0 until 10).map { c ->
                val v = items.getOrNull(r * 10 + c)
                if (v == null) KeySpec("", 1f, KeyAction.Spacer)
                else KeySpec(v, 1f, KeyAction.Text(v), textSize = KEY_LABEL_SIZE)
            })
        }
    }

    /**
     * 底部一条：返回 + 8 个分类图标 + ⌫，合计 10 格，和上面三行符号严格对齐。
     *
     * 当前分类用高亮胶囊标出来 —— 微信的底栏也是这样，翻到哪一类一眼能看到。
     * 符号页不再放空格/回车：要空格先点返回回字母页，和微信保持一致，也把宽度让给分类图标。
     *
     * 返回键：以前这里写的是「ABC」，进了符号页（尤其点 123 直接跳到数字）后
     * 只有一个纯字母标签，不像「回上一步」的键，容易以为退不出去；
     * 所以改成带箭头的「‹ 返回」，点一下回字母页。
     *
     * 分类从 7 个变 8 个（多一个「表情」），返回和 ⌫ 各收一点，
     * 8 个分类键统一 0.85 格：1.4 + 8×0.85 + 1.8 = 10。
     */
    fun symbolTabRow(current: SymbolGroup): RowSpec = RowSpec(
        listOf(KeySpec("‹ 返回", 1.4f, KeyAction.ToLetters, textSize = 13f)) +
            SymbolGroup.values().map {
                KeySpec(it.tabLabel, 0.85f, KeyAction.SymbolTab(it), highlight = it == current, textSize = 11f)
            } +
            listOf(KeySpec("⌫", 1.8f, KeyAction.Delete, textSize = 19f))
    )

    /** 符号页：按分类取三行符号，再拼上底部分类栏。 */
    fun symbolRows(group: SymbolGroup, recent: List<String>): List<RowSpec> {
        val grid = when (group) {
            SymbolGroup.RECENT -> recentGrid(recent)
            // 中文标点：全角，键面与实际输出一致
            SymbolGroup.CHINESE -> symbolGrid(
                "，。、；：？！…“”",
                "（）《》【】「」『』",
                "—～·‘’￥＄％＆＊"
            )
            // 英文符号：半角，按电脑键盘的顺序收全，下划线紧挨减号
            SymbolGroup.ENGLISH -> symbolGrid(
                "!\"#\$%&'()*",
                "+,-./:;<=>",
                "?@[\\]^_{|}~"
            )
            SymbolGroup.DIGIT -> symbolGrid(
                "1234567890",
                "①②③④⑤⑥⑦⑧⑨⑩",
                "ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩ"
            )
            SymbolGroup.MATH -> symbolGrid(
                "+-×÷=≠≈≤≥±",
                "∞√∑∫π°℃℉‰",
                "∵∴∠⊥∥∪∩∈∅"
            )
            SymbolGroup.SPECIAL -> symbolGrid(
                "★☆✦✧♠♣♥♦♪♫",
                "☀☁☂☃☺☻☾☽✓✗",
                "※§¶†‡•◆◇♀♂"
            )
            SymbolGroup.ARROW -> symbolGrid(
                "←↑→↓↔↕⇐⇒⇑⇓",
                "↖↗↘↙↺↻⤴⤵⇠⇢",
                "⟵⟶➜➤➔▶◀▲▼⟲"
            )
            // 表情不是字符网格：点这个分类会整页切到表情页，这里只兜底，
            // 万一 Prefs 里存过 EMOJI，也不会白屏或者崩
            SymbolGroup.EMOJI -> listOf(blankRow(), blankRow(), blankRow())
        }
        return grid + symbolTabRow(group)
    }

    // endregion
}
