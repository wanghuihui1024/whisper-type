package com.aiime.keyboard.ui

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import com.aiime.keyboard.Diag
import com.aiime.keyboard.Perf

/**
 * 候选字体：系统字体 + 遍黑体回退。
 *
 * 问题：拼音候选里会出现扩展 A/B 区生僻字，系统 NotoSansCJK 没有这些字形，
 * 渲染出来是有底色没笔画的空格子。
 *
 * 做法：遍黑体（Plangothic，OFL 授权）按词库字符做了子集（约 12MB），
 * 只补 4.9 万个扩展区字形。API 29+ 用 CustomFallbackBuilder 把系统字体和它串起来：
 * 常用字走系统字体（清晰、原生），缺的字自动落到扩展字形上。
 *
 * 低版本（< 29）没有 fallback 能力，返回 null，调用方按原样显示。
 */
object CjkFont {

    private const val P1 = "fonts/PlangothicP1-Regular-ext.otf"
    private const val P2 = "fonts/PlangothicP2-Regular-ext.otf"

    @Volatile
    private var cached: Typeface? = null

    @Volatile
    private var tried = false

    /** 拿到带扩展区回退的字体；拿不到返回 null */
    fun get(context: Context): Typeface? {
        cached?.let { return it }
        synchronized(this) {
            // 后台预热正在建的时候，这里会等它建完再返回，
            // 不会因为抢跑拿到 null 导致第一批候选丢了回退字体。
            cached?.let { return it }
            if (tried) return null
            tried = true
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                return null
            }
            val t0 = System.nanoTime()
            cached = runCatching {
                // CustomFallbackBuilder 只接受 FontFamily（API 29+），
                // 用资产里的字体当主族，系统默认字体会被自动追加在回退链末尾：
                // 常用字走系统字体，缺的扩展区字落到遍黑体上。
                fun familyOf(path: String) = android.graphics.fonts.FontFamily.Builder(
                    android.graphics.fonts.Font.Builder(context.assets, path).build()
                ).build()

                val builder = Typeface.CustomFallbackBuilder(familyOf(P1))
                runCatching { builder.addCustomFallback(familyOf(P2)) }
                    .onFailure { Diag.e("CjkFont 次级回退加载失败: ${it.message}", it) }
                builder.build()
            }.onFailure {
                Diag.e("CjkFont 构建失败: ${it.message}", it)
            }.getOrNull()
            Perf.mark("cjk.font", t0)
            return cached
        }
    }
}
