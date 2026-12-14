package com.aiime.keyboard.context

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import com.aiime.keyboard.Diag

/**
 * 从无障碍树里抽取当前界面的可见文字。
 *
 * 聊天类 App 的控件 id 各版本都在变，这里不依赖 id：
 * 先定位“文字最多的列表容器”（RecyclerView / ListView / ScrollView），
 * 按遍历顺序取文字，做噪声过滤，再交给大模型理解谁是对方、最后一句是什么。
 */
object ScreenTextExtractor {

    private val timePattern = Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$")
    /** 短日期：#昨天/#前天/#周三/#周五一类，允许紧跟时间（OCR 常把「周三18:30」挤成一行） */
    private val shortDatePattern = Regex(
        "^(昨天|前天|今天|星期[一二三四五六日天]|周[一二三四五六日天])(\\s*\\d{1,2}:\\d{2}(:\\d{2})?)?$"
    )
    /** 文件/图片大小：67.2 MB、1.5GB、512 KB —— 这类是附件元信息，不是聊天内容 */
    private val fileSizePattern = Regex(
        "^\\d+(\\.\\d+)?\\s*(B|K|KB|M|MB|G|GB|T|TB)$",
        RegexOption.IGNORE_CASE
    )
    /** 完整日期：2024-12-05、2024/12/05、2024年12月5日（可带时间） */
    private val datePattern = Regex(
        "^\\d{4}[-/年]\\d{1,2}[-/月]\\d{1,2}日?(\\s*\\d{1,2}:\\d{2}(:\\d{2})?)?$"
    )
    /** 月日：12月5日、12/05（可带时间） */
    private val monthDayPattern = Regex("^\\d{1,2}[/月]\\d{1,2}日?(\\s*\\d{1,2}:\\d{2})?$")
    /** 「昨天 22:30」这类带时间的相对日期 */
    private val relativeDatePattern = Regex("^(昨天|前天|今天|上午|下午|晚上)\\s*\\d{1,2}:\\d{2}.*$")
    /** 纯数字变体：67.2、1,234、99.5%、+86 138… 之外的各种数量值 */
    private val numberLikePattern = Regex("^[\\d.,%:：\\s+\\-]+$")
    /** 网速/流量条：0.51 KB/S、128 KB/s —— 状态栏里 OCR 出来的残字 */
    private val ratePattern = Regex("^\\d+(\\.\\d+)?\\s*[KMG]?B(/S)?$", RegexOption.IGNORE_CASE)
    private val noise = setOf(
        "发送", "按住说话", "按住 说话", "表情", "更多", "返回", "取消", "确定", "完成", "搜索",
        "微信", "通讯录", "发现", "我", "消息", "朋友圈", "视频号", "小程序", "扫一扫", "听筒模式",
        "语音输入", "键盘", "切换键盘", "收起键盘", "相册", "拍摄", "位置", "红包", "转账",
        "语音通话", "视频通话", "音视频通话", "消息免打扰", "置顶聊天", "复制", "转发", "删除",
        "撤回", "收藏", "翻译", "搜一搜", "引用", "提醒", "编辑", "全选", "粘贴", "清空",
        "以上是新消息", "以下为新消息", "对方正在输入", "查看更多消息", "加载中",
        // 截图 OCR 会把输入条、按钮上的字一起认出来，这些也是噪声
        "转文字", "按住转文字", "按住 转文字", "长按", "语音", "已读", "未读", "消息",
        "复制", "引用", "撤回", "更多"
    )
    private val listClasses = listOf("RecyclerView", "ListView", "ScrollView")
    private val labelCache = HashMap<String, String>()

    /**
     * 这一行里有没有「像内容」的字符。
     *
     * 截屏 OCR 会把界面上的纯图标认成文字：微信右上角的「···」被认成 ●●●，
     * 输入栏的 ⊕ 被认成 +)。这些行一个字母数字汉字都没有，既不是对方说的话，
     * 也不是自己能用的内容，整行丢掉。
     *
     * Emoji 算内容：群里有人发一串表情是真实发言，不能误杀。
     */
    private fun hasContentChar(line: String): Boolean {
        // 必须按 Unicode 码点遍历：😂 这类补充平面 emoji 在 String 里是两个 UTF-16 代理项，
        // 用 `for (ch in line)` 逐 char 看会永远落不进 0x1F000..0x1FAFF，纯表情发言会被误杀。
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            if (Character.isLetterOrDigit(cp)) return true
            // CJK 统一表意文字（含扩展 A）都算内容
            if (cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF) return true
            // Emoji：U+1F000–U+1FAFF、U+2600–U+27BF（杂项符号与图形，含 ☺★❤ 等）
            if (cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF) return true
            i += Character.charCount(cp)
        }
        return false
    }

    fun extract(context: Context, root: AccessibilityNodeInfo): ScreenContext? {
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isEmpty()) return null

        val draft = StringBuilder()
        val all = ArrayList<String>()
        visit(root, all, draft, 0, intArrayOf(500))

        val container = findListContainer(root)
        Diag.d("extract pkg=$pkg container=${container?.className?.toString()?.substringAfterLast('.') ?: "none"} " +
            "visible=${container?.isVisibleToUser}")
        val rawLines = if (container != null) {
            val lines = ArrayList<String>()
            visit(container, lines, StringBuilder(), 0, intArrayOf(400))
            lines
        } else {
            all
        }

        val lines = clean(rawLines)
        if (lines.isEmpty()) return null

        val maxLines = 40
        val trimmed = if (lines.size > maxLines) lines.takeLast(maxLines) else lines
        val capped = capChars(trimmed, 1400)

        return ScreenContext(
            packageName = pkg,
            appLabel = label(context, pkg),
            lines = capped,
            draft = draft.toString().trim().take(200),
            isChat = container != null && capped.size >= 2
        )
    }

    private fun visit(
        node: AccessibilityNodeInfo,
        out: MutableList<String>,
        draft: StringBuilder,
        depth: Int,
        budget: IntArray
    ) {
        if (budget[0]-- <= 0) return
        // 微信把会话列表和聊天窗口放在同一个 Activity 里，列表控件可能仍挂在树上。
        // 不看不可见节点，否则会把背后的会话列表当成聊天内容。
        if (depth > 0 && !node.isVisibleToUser) return
        val cls = node.className?.toString().orEmpty()
        val editable = node.isEditable || cls.contains("EditText")
        val text = node.text?.toString()?.trim().orEmpty()

        if (text.isNotEmpty()) {
            if (editable) {
                if (draft.isNotEmpty()) draft.append(' ')
                draft.append(text)
            } else {
                out.add(text)
            }
        } else if (depth in 1..40) {
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (desc.isNotEmpty() && desc.length <= 30) out.add(desc)
        }

        if (node.childCount == 0) return
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            visit(child, out, draft, depth + 1, budget)
        }
    }

    private fun findListContainer(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 400) {
            val (node, depth) = queue.removeFirst()
            if (depth > 25) continue
            val cls = node.className?.toString().orEmpty()
            if (listClasses.any { cls.contains(it) } && node.isVisibleToUser) {
                val score = textLength(node, intArrayOf(300))
                if (score > bestScore) {
                    bestScore = score
                    best = node
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                queue.add(child to depth + 1)
            }
        }
        return if (bestScore >= 24) best else null
    }

    private fun textLength(node: AccessibilityNodeInfo, budget: IntArray): Int {
        if (budget[0]-- <= 0) return 0
        if (!node.isVisibleToUser) return 0
        var sum = (node.text?.length ?: 0) + (node.contentDescription?.length ?: 0)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            sum += textLength(child, budget)
        }
        return sum
    }

    /**
     * 噪声判定用的紧凑串：去空格，并把全角数字/冒号/斜杠折成半角。
     *
     * OCR 认中文界面时经常吐出「昨天22：30」「１２：３０」这种全角标点，
     * 只按半角正则匹配会整行漏进 AI 上下文。
     */
    private fun compactOf(line: String): String {
        val sb = StringBuilder(line.length)
        for (ch in line) {
            when {
                ch == ' ' || ch == '\u3000' -> Unit
                ch == '：' -> sb.append(':')
                ch == '／' -> sb.append('/')
                ch in '０'..'９' -> sb.append('0' + (ch - '０'))
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun clean(lines: List<String>): List<String> {
        val out = ArrayList<String>(lines.size)
        for (raw in lines) {
            // OCR 常在行首带一个信号/图标残字（|、·、•、/），先剔掉再判定
            val line = raw.trim().replace(Regex("\\s+"), " ").trim { it in "|·•/\\-=~_" }
            if (line.isEmpty() || line.length > 200) continue
            if (line in noise) continue
            // 时间/日期判定用去空格、折半角的版本：OCR 会把「11月30 日 10:41」拆出空格，
            // 中文界面还会吐全角冒号「22：30」、全角数字「１２：３０」
            val compact = compactOf(line)
            if (timePattern.matches(compact)) continue
            if (shortDatePattern.matches(compact)) continue
            if (fileSizePattern.matches(compact)) continue
            if (ratePattern.matches(compact)) continue
            if (datePattern.matches(compact)) continue
            if (monthDayPattern.matches(compact)) continue
            if (relativeDatePattern.matches(compact)) continue
            if (numberLikePattern.matches(compact)) continue
            if (compact.matches(Regex("^\\d+$"))) continue
            if (line.matches(Regex("^[+\\-*/=,.!?…、。！？，]+$"))) continue
            // 「乌昂王头像」这类是 ImageView 的 contentDescription，不是对话内容
            if (line.endsWith("头像")) continue
            // 界面上没有文字、只有图标的行：截屏 OCR 会把微信的「···」更多按钮认成 ●●●，
            // 把输入栏的「⊕」加号按钮认成 +)。这类行一个字母数字汉字都没有，
            // 既不是对方说的话，也不是自己能用的内容，整行丢掉。
            if (!hasContentChar(line)) continue
            // 全局去重：聊天里重复出现的多为「图片」「昨天」这类占位描述
            if (out.contains(line)) continue
            out.add(line)
        }
        return out
    }

    private fun capChars(lines: List<String>, max: Int): List<String> {
        val result = ArrayList<String>()
        var total = 0
        for (line in lines.asReversed()) {
            if (total + line.length > max && result.isNotEmpty()) break
            result.add(0, line)
            total += line.length
        }
        return result
    }

    /**
     * OCR 出来的行：只清洗 + 截断，不找容器（截图上没有控件层级可用）。
     *
     * @param draft 输入框里已经存在的文字：OCR 会把它一起认出来，而这些字本来就是
     *              「我要发的内容」，当成聊天上下文会污染生成，所以整行剔掉。
     */
    fun cleanOcrLines(raw: List<String>, draft: String = ""): List<String> {
        // 比对草稿时忽略标点和空白：OCR 的逗号/冒号经常认错，逐字比对会全部漏掉
        val draftNorm = draft.filter { it.isLetterOrDigit() }
        val lines = clean(raw).filterNot { line ->
            val norm = line.filter { it.isLetterOrDigit() }
            draftNorm.isNotEmpty() && norm.length >= 4 && draftNorm.contains(norm)
        }
        if (lines.isEmpty()) return emptyList()
        val trimmed = if (lines.size > 40) lines.takeLast(40) else lines
        return capChars(trimmed, 1400)
    }

    /** 状态栏要用应用名说清楚「哪个应用读不到」，所以对外开放 */
    fun appLabel(context: Context, pkg: String): String = label(context, pkg)

    private fun label(context: Context, pkg: String): String {
        labelCache[pkg]?.let { return it }
        val name = runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
        labelCache[pkg] = name
        return name
    }
}
