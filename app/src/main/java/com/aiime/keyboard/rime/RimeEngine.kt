package com.aiime.keyboard.rime

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.aiime.keyboard.Diag
import com.aiime.keyboard.data.Prefs
import com.osfans.trime.core.Rime
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Rime 引擎宿主：负责 assets 释放、部署、按键投递与候选读取。
 *
 * 线程约定：librime 非线程安全。部署在后台线程完成，完成后所有调用只在主线程进行。
 */
object RimeEngine {

    enum class State { IDLE, PREPARING, READY, FAILED }

    /**
     * 22：本地换 rime-ice 大词库（page_size 6 -> 30、生僻字表、9键/双拼 schema），
     * 合并远程补的儿化词后一并触发已安装设备重新拷贝 assets。
     * 23：清掉词库里 17 条带单字母音节（n/b）的脏词条，并在拼写规则里 erase 掉单字母音节，
     * 修「只打一个字母没有候选」（n/b 被当成完整音节，简拼全失效）。
     * 24：修双拼/九宫格方案的八股文补丁写法失效（__patch:/n- 不是合法语法，被编译器丢弃，
     * 整句组句没有语言模型，同码字纯按字典词频排，"唱了一首歌"会被"长了一首歌"顶掉），
     * 统一改成 luna_pinyin 同款 list 写法 __patch: [- grammar:/hans_compact]。
     * 25：24 的修复在部分设备上不生效——assets 版本号已是 24 时 prepare() 走
     * `!= ASSET_VERSION` 判等直接跳过重拷，设备继续用坏的 schema。再 +1 强制重拷。
     * 36：摘掉全部拼音方案的 grammar:/hans_compact 补丁并删除 .gram/essay.txt。
     * 定位过程：补丁修好后"最近唱了一首歌"这类输入在实测中依然选"长"——
     * librime-octagram 的 compact 模型词汇表太弱（唱了 1824 : 长 24093），
     * 单字链(长+了+一+首+个)的搭配分反而压过"唱了一首歌"（1e7 加权也不行）；
     * 摘掉后短句立即正确，但带人名前缀的长句仍会被单字链顶掉。
     * 40：真正的根因修复——单字权重整体 /1e4（tools/rescale_char_weights.py，保底 1）。
     * librime 打分 = Σln(词权重) − 13.82×词数（grammar 缺失时的 kPenalty），
     * 明月 8105 字表合并进来的单字是原始字频（一 35M、个 14.8M），
     * 5 个单字之和比任何词高一个量级，组句必然退化成单字拼凑；
     * 缩放后实测「赵本山最近唱了一首歌」候选第一条正确、单字拼凑候选消失。
     * 同时 dict 补 4 条口语短语（唱了一首/唱了一首歌/最近唱了一首歌 1e7，
     * 赵本山最近唱了一首歌 1e8），兜住「V了+一+量+N」句式。
     * 若非必要不要再动单字权重——字与词的配平是全库级行为。
     * 44：换用官方八股文完整模型 zh-hans-t-essay-bgw.gram（40.9MB）并重开
     * 全部拼音方案的 grammar patch。之前删掉的是 bgc——那是「码表/单字流」
     * 用的搭配模型，拼音整句输入该用 bgw（官方 hans 配方）。bgw + 单字配平 +
     * 短语三者叠加后，5 条整句断言与 7 条基础断言全部 PASS。
     * 注意：模型 41MB 打进 APK 后包体到 ~91MB，release 应改首启下载。
     * 45：补常用 App / 品牌热词（tools/hotwords.txt，tools/apply_hotwords.py 写入）。
     * 起因：微软双拼打 dsiedi 出「动车帝」不出「懂车帝」——词库没收这个词，
     * 而 动车(10000)+帝(64) 按 Σln(词权重)−13.82×词数 能拿 -14.3 分，压过了所有脏路径。
     * 顺带发现一批品牌词在库里只有 100 权重（ln100−13.82≈-9.2），2+1 分词的普通词稳赢，
     * 等于永久进不了候选区，本次一并提到 1e6/1e9；有同音常用词的两字品牌（盒马/智己/古茗）只给 3e4~5e4。
     * 46：按行业补常用词（tools/industry_words.txt，约 1150 条，40+ 行业；
     * 银行金融/证券保险/财会税务/法律/医疗医药/教育/互联网/AI 云/半导体/通信/制造质量/
     * 汽车新能源/能源电力/化工材料/建筑地产/物流供应链/农业食品/零售电商/传媒广告/
     * 旅游酒店/人力/市场/外贸关务/政务/军工航天/环保双碳/纺织家居/体育/生物医药 等）。
     * 覆盖统计：1147 条里 1032 条库里已有，但 193 条权重 <1e3、153 条 1e3~1e4、307 条 1e4~1e5，
     * 说明行业词的毛病主要不是收录，而是权重太低（专业词被同音日常词顶掉）。
     * 因此新增/提权规则：三字及以上 1e6，两字 5e4——两字若给 1e6 会翻转 165 个高频同音词
     * （官网/钟表/大巴/医嘱/计量等），5e4 既能进首选又不至于顶掉日常词。
     * 拼音一律走 tools/fill_pinyin.py 用词库内最大概率切分回填，多音字已核对；
     * 另有 tools/pinyin_overrides.txt 兜手工修正。
     * 47：两字行业词里挑出 7 个「同音日常词更常用」的（车床/车窗、绿电/旅店、乙烯/依稀、
     * 司仪/肆意、厨电/触电、钣金/搬进、样衣/洋溢）从 5e4 压到 3e4，让日常词留在第一位；
     * 其余 165 个两字词维持 5e4（多是医嘱/遗嘱、定金/订金 这类行业词更该靠前的情况）。
     * 48：方案名说清输入方式——「26键」→「26键全拼」、「9键」→「9键全拼」。
     * 长按中英键的方案列表里还混着各家的双拼和五笔，只写键数看不出哪个是全拼；
     * 方案 id 不变（luna_pinyin / t9_pinyin），只改显示名，切换逻辑和布局映射不受影响。
     */
    private const val ASSET_VERSION = 48
    private const val SCHEMA_VERSION = "1.0.0"
    /** 升级后词库首次部署偶发失败时最多自动补几次，避免永久卡在 FAILED。 */
    private const val MAX_AUTO_RETRY = 3

    @Volatile
    var state: State = State.IDLE
        private set

    /** 当前方案 id 的缓存：每次按键都要问一次（分号映射 ing 键要用），别每次都过 JNI。 */
    @Volatile
    private var schemaId: String = ""

    val isReady: Boolean get() = state == State.READY

    /** 当前词库资源版本。debug 自测按它记账：词库一变就补跑一次。 */
    val assetVersion: Int get() = ASSET_VERSION

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "rime-prepare") }
    private val preparing = AtomicBoolean(false)
    @Volatile
    private var failStreak = 0

    /** 词库部署进度回调：true 表示可用（或已可用）。 */
    private val pendingCallbacks = mutableListOf<(Boolean) -> Unit>()

    fun prepareAsync(context: Context, onDone: ((Boolean) -> Unit)? = null) {
        if (isReady) {
            onDone?.invoke(true)
            return
        }
        if (onDone != null) pendingCallbacks += onDone
        if (!preparing.compareAndSet(false, true)) return
        state = State.PREPARING
        val app = context.applicationContext
        worker.execute {
            val ok = runCatching { prepare(app) }
                .onFailure { Diag.e("rime prepare failed", it) }
                .getOrDefault(false)
            if (ok) {
                failStreak = 0
                state = State.READY
            } else {
                failStreak++
                state = State.FAILED
            }
            main.post {
                // 关键：无论成功失败都放开标志。原来只在CAS时置一次，
                // 首次部署失败后 preparing 永远是 true，后续 prepareAsync 直接 return，
                // 进程不重启就再也恢复不了（用户要等到第二天系统杀进程才正常）。
                preparing.set(false)
                pendingCallbacks.forEach { runCatching { it(ok) } }
                pendingCallbacks.clear()
                if (!ok && failStreak <= MAX_AUTO_RETRY) {
                    main.postDelayed({ prepareAsync(app) }, 500L * failStreak)
                }
            }
        }
    }

    private fun prepare(context: Context): Boolean {
        if (!Rime.loaded) {
            val cause = runCatching { System.loadLibrary("librime_jni") }.exceptionOrNull()
            Diag.e("librime_jni.so 未加载: ${cause?.javaClass?.simpleName}: ${cause?.message}")
            return false
        }
        val base = File(context.filesDir, "rime")
        val shared = File(base, "shared")
        val user = File(base, "user")
        user.mkdirs()
        if (Prefs.rimeAssetVersion != ASSET_VERSION) {
            File(shared, "build").deleteRecursively()
            shared.deleteRecursively()
            shared.mkdirs()
            copyAssetDir(context, "rime", shared)
            Prefs.rimeAssetVersion = ASSET_VERSION
        }
        Rime.startupRime(shared.absolutePath, user.absolutePath, SCHEMA_VERSION, true)
        Rime.setRimeOption("ascii_mode", !Prefs.chineseMode)
        val wanted = Prefs.rimeSchema
        val schemas = runCatching { Rime.getRimeSchemaList().map { it.schemaId } }.getOrDefault(emptyList())
        val target = if (wanted in schemas) wanted else schemas.firstOrNull() ?: Prefs.DEFAULT_SCHEMA
        // 刚 startup 时 session 还没暖机，直接切方案可能不生效；切一次校验，失败就再切一次
        var current = applySchema(target)
        if (current != target) {
            runCatching { Rime.getRimeStatus() }
            runCatching { Rime.clearRimeComposition() }
            current = applySchema(target)
        }
        Prefs.rimeSchema = current.ifEmpty { target }
        schemaId = Prefs.rimeSchema
        Diag.d("rime ready, schemas=$schemas, current=$current")
        return true
    }

    private fun applySchema(id: String): String {
        runCatching { Rime.selectRimeSchema(id) }
        return runCatching { Rime.getCurrentRimeSchema() }.getOrDefault("")
    }

    private fun copyAssetDir(context: Context, assetPath: String, dest: File) {
        val children = context.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            runCatching {
                context.assets.open(assetPath).use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
            }
            return
        }
        dest.mkdirs()
        children.forEach { name -> copyAssetDir(context, "$assetPath/$name", File(dest, name)) }
    }

    // region 输入

    fun input(code: Int): Boolean {
        if (!isReady) return false
        return runCatching { Rime.processRimeKey(code, 0) }.getOrDefault(false)
    }

    fun takeCommit(): String? {
        if (!isReady) return null
        val text = runCatching { Rime.getRimeCommit()?.text }.getOrNull()
        return text?.takeIf { it.isNotEmpty() }
    }

    fun preedit(): String {
        if (!isReady) return ""
        return runCatching {
            val ctx = Rime.getRimeContext() ?: return ""
            @Suppress("SENSELESS_COMPARISON")
            val comp = ctx.composition ?: return ""
            if (comp.length <= 0) "" else comp.preedit.orEmpty()
        }.getOrDefault("")
    }

    /**
     * 是否处于组合态。
     *
     * 不要用 preedit()：那个走 getRimeContext，会把整页候选连同注释一起序列化回来，
     * 每次按键多花几毫秒。getRimeStatus 只回 9 个标量字段，够判断了。
     */
    fun isComposing(): Boolean {
        if (!isReady) return false
        val st = runCatching { Rime.getRimeStatus() }.getOrNull() ?: return preedit().isNotEmpty()
        return st.composing
    }

    /** getRimeRawInput 不可用时只告警一次，之后直接退回 preedit，别每帧都抛异常 */
    @Volatile
    private var rawInputBroken = false

    /**
     * 原始按键串（全拼/双拼码、九宫格数字码）。
     * 比 [preedit] 更适合当记忆 key：preedit 会按方案插音节分隔（"ni ha o"），
     * 原始串就是用户真正敲的那串。
     */
    fun rawInput(): String {
        if (!isReady) return ""
        if (rawInputBroken) return preedit()
        val raw = runCatching { Rime.getRimeRawInput() }
            .onFailure {
                rawInputBroken = true
                Diag.e("getRimeRawInput 不可用，退回 preedit", it)
            }
            .getOrNull()
        return if (raw.isNullOrBlank()) preedit() else raw
    }

    /**
     * @param pageIndex 在「当前页」里的原始下标。候选数组是定长的，末页会留空槽，
     *                  过滤空槽后这个下标才是 selectOnPage 要的值，不能用过滤后的序号。
     */
    data class Candidate(val text: String, val comment: String, val pageIndex: Int = 0)

    /** 当前组合态快照：preedit + 当前页候选 + 页码，一次取完，避免多次 JNI 调用状态不一致。 */
    data class Composition(
        val preedit: String,
        val candidates: List<Candidate>,
        val pageNumber: Int,
        val isLastPage: Boolean,
        /** 每页候选数（schema 的 menu/page_size），展开成多行时用来换算绝对下标 */
        val pageSize: Int = 6
    )

    fun composition(): Composition? {
        if (!isReady) return null
        val ctx = runCatching { Rime.getRimeContext() }.getOrNull() ?: return null
        // JNI 在「刚清空组合 / 正在收键盘」时会把数组返回成 null，
        // Kotlin 的非空声明拦不住，这里必须显式判空，否则 .map 会 NPE 崩进程
        @Suppress("SENSELESS_COMPARISON")
        val comp = ctx.composition
        if (comp == null) return null
        @Suppress("SENSELESS_COMPARISON")
        val menu = ctx.menu
        val pageNumber = menu?.pageNumber ?: 0
        val isLastPage = menu?.isLastPage ?: true
        val pageSize = menu?.pageSize?.takeIf { it > 0 } ?: 6
        @Suppress("SENSELESS_COMPARISON")
        val raw = menu?.candidates
        if (raw == null) {
            return Composition("", emptyList(), pageNumber, isLastPage, pageSize)
        }
        val preedit = if (comp.length > 0) comp.preedit.orEmpty() else ""
        // 候选数组按页大小定长分配，末页剩余位置是空串。只滤 null 会留下这些空槽，
        // 网格里就是一排空白格；滤掉它们但要记住原始下标，上屏还得靠下标选字。
        //
        // 另外要滤掉「系统字体没有字形」的候选：Rime 会给出扩展区生僻字，
        // 系统字体渲染不出，格子有底色却看不到字，观感就是一片空格。
        val list = raw.mapIndexedNotNull { idx, item ->
            val text = item?.text.orEmpty()
            when {
                text.isBlank() -> null
                isVisiblyEmpty(text) -> {
                    Diag.d("cand invisible at $idx: " + text.map { "U+%04X".format(it.code) })
                    null
                }
                else -> Candidate(text, item.comment.orEmpty(), idx)
            }
        }
        return Composition(preedit, list, pageNumber, isLastPage, pageSize)
    }

    /** 注意：getRimeCandidates 的 startIndex 是整张菜单的绝对下标，传 0 永远是第一页。
     *  需要翻页后的候选请用 [composition]（context proto 返回的是当前页）。 */
    fun candidates(limit: Int = 6): List<Candidate> {
        if (!isReady) return emptyList()
        return runCatching {
            @Suppress("SENSELESS_COMPARISON")
            val arr = Rime.getRimeCandidates(0, limit) ?: return emptyList()
            arr.mapIndexedNotNull { idx, item ->
                val text = item?.text.orEmpty()
                if (text.isBlank()) null else Candidate(text, item.comment.orEmpty(), idx)
            }
        }.getOrDefault(emptyList())
    }

    /**
     * 去掉控制符/零宽/变体选择符后还有没有可见内容。
     * 有些候选槽里塞的是 \u200B、\uFE0F 这类，isBlank() 判不出来，
     * 渲染出来就是一个有底色但看不见字的空格子。
     */
    private fun isVisiblyEmpty(text: String): Boolean {
        val visible = text.filter { ch ->
            ch.code >= 0x20 &&
                ch != '\u200B' && ch != '\u200C' && ch != '\u200D' && ch != '\uFEFF' &&
                ch !in '\uFE00'..'\uFE0F'
        }
        return visible.isBlank()
    }

    fun selectOnPage(index: Int): Boolean {
        if (!isReady) return false
        return runCatching { Rime.selectRimeCandidateOnCurrentPage(index) }.getOrDefault(false)
    }

    /** 当前页号（0 起）。展开多行候选时用来算绝对下标落在哪一页。 */
    fun currentPage(): Int {
        if (!isReady) return 0
        return runCatching {
            @Suppress("SENSELESS_COMPARISON")
            val menu = Rime.getRimeContext()?.menu
            menu?.pageNumber ?: 0
        }.getOrDefault(0)
    }

    /** 从整张菜单的任意位置取候选：startIndex 是绝对下标，不是页内下标。 */
    fun candidatesFrom(startIndex: Int, limit: Int): List<Candidate> {
        if (!isReady) return emptyList()
        return runCatching {
            @Suppress("SENSELESS_COMPARISON")
            val arr = Rime.getRimeCandidates(startIndex, limit) ?: return emptyList()
            arr.filterNotNull().map { Candidate(it.text.orEmpty(), it.comment.orEmpty()) }
        }.getOrDefault(emptyList())
    }

    fun pageNext(): Boolean = runCatching { Rime.changeRimeCandidatePage(false) }.getOrDefault(false)

    fun pagePrev(): Boolean = runCatching { Rime.changeRimeCandidatePage(true) }.getOrDefault(false)

    fun clearComposition() {
        if (!isReady) return
        runCatching { Rime.clearRimeComposition() }
    }

    fun commitComposition(): Boolean {
        if (!isReady) return false
        return runCatching { Rime.commitRimeComposition() }.getOrDefault(false)
    }

    fun setAscii(ascii: Boolean) {
        if (!isReady) return
        runCatching { Rime.setRimeOption("ascii_mode", ascii) }
    }

    // endregion

    // region 方案

    fun schemas(): List<Pair<String, String>> {
        if (!isReady) return emptyList()
        return runCatching { Rime.getRimeSchemaList().map { it.schemaId to it.name } }
            .getOrDefault(emptyList())
    }

    fun currentSchema(): String {
        val cached = schemaId
        if (cached.isNotEmpty()) return cached
        return runCatching { Rime.getCurrentRimeSchema() }
            .getOrDefault("")
            .also { if (it.isNotEmpty()) schemaId = it }
    }

    fun selectSchema(id: String): Boolean {
        if (!isReady) return false
        val ok = runCatching { Rime.selectRimeSchema(id) }.getOrDefault(false)
        Diag.d("selectSchema $id ok=$ok layout=${Prefs.keyboardLayout}")
        if (ok) {
            schemaId = id
            Prefs.rimeSchema = id
            // 选了非九宫格方案，说明用户要的是全键盘能力（双拼等没有九键变体），
            // 布局跟着退回全键盘，否则 onStartInputView 里的 applyLayoutSchema 会把他选的方案顶掉
            if (!id.startsWith("t9") && Prefs.keyboardLayout != Prefs.LAYOUT_QWERTY) {
                Prefs.keyboardLayout = Prefs.LAYOUT_QWERTY
            }
            Rime.setRimeOption("ascii_mode", !Prefs.chineseMode)
        }
        return ok
    }

    // endregion

    /**
     * 当前方案里「ing」落在哪个键上。
     *
     * 分号是双拼最常见的 ing 韵母键（微软/搜狗/四通/紫光），但小鹤、自然码、智能 ABC、
     * 拼音加加各用 k / y / y / q。方案表里没写对就会变成「按分号没反应」。
     */
    private fun ingKey(schema: String): Char? = when {
        schema.startsWith("double_pinyin_sogou") ||
            schema.startsWith("double_pinyin_mspy") ||
            schema.startsWith("double_pinyin_st") ||
            schema.startsWith("double_pinyin_ziguang") -> ';'
        schema.startsWith("double_pinyin_flypy") -> 'k'   // 小鹤：k = ing / uai
        schema.startsWith("double_pinyin_abc") -> 'y'     // 智能 ABC：y = ing
        schema.startsWith("double_pinyin_pyjj") -> 'q'    // 拼音加加：q = ing
        schema.startsWith("double_pinyin") -> 'y'         // 自然码：y = ing / uai
        else -> null
    }

    /** 纯全拼方案：没有 ing 韵母键，分号得按字母展开。 */
    private fun isFullPinyin(schema: String): Boolean =
        schema == "luna_pinyin" || schema == "pinyin_simp"

    /**
     * 输入一个字符，分号单独处理。
     *
     * 分号在键盘上只有一个键位（左下角组合态 / 底行），用户按它就是想打 ing：
     * - 双拼：换成该方案真正的 ing 韵母键
     * - 全拼：没有韵母键，展开成 i n g（b;zi → bingzi，出「并字」这类候选）
     * - 五笔等形码：原样送进去，仍是标点
     * 未处于组合态时一律原样送进去，交给 punctuator 上屏「；」，不抢标点。
     */
    fun typeChar(char: Char): Boolean {
        // 全角分号的码位是 U+FF1B，正好撞上 X11 的 Escape keysym，绝不能原样送进引擎
        val ch = if (char == '；') ';' else char
        if (ch != ';') return input(keyCodeOf(ch))
        if (!isComposing()) return input(keyCodeOf(';'))
        val schema = currentSchema()
        val key = ingKey(schema)
        if (key != null) return input(keyCodeOf(key))
        if (!isFullPinyin(schema)) return input(keyCodeOf(';'))
        var handled = false
        "ing".forEach { handled = input(keyCodeOf(it)) }
        return handled
    }

    /** 键盘码：Rime 用 X11 keysym，ASCII 字符直接取码。 */
    fun keyCodeOf(char: Char): Int = when (char) {
        in 'a'..'z', in 'A'..'Z' -> char.lowercaseChar().code
        in '0'..'9' -> char.code
        else -> char.code
    }

    const val KEY_SPACE = 0x20
    const val KEY_BACKSPACE = 0xFF08
    const val KEY_RETURN = 0xFF0D
    const val KEY_ESCAPE = 0xFF1B
}
