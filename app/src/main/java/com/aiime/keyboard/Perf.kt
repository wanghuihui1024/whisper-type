package com.aiime.keyboard

import java.io.File

/**
 * 按键链路耗时打点（仅 debug 包）。
 *
 * 为什么不用 logcat：iQOO Z1 上 `logcat -d` 读不到本进程日志（连 shell 自己写进去的都读不到），
 * 只能把统计结果落到 filesDir/perf.txt，再用 run-as 拉出来看。
 *
 * 用法：`Perf.mark(name, 起点nanoTime)`，结束后 `Perf.report()` 拿汇总文本。
 * 每次按键只多几次 nanoTime，不影响测量对象本身。
 */
object Perf {

    private const val CAP = 400

    private val samples = HashMap<String, MutableList<Long>>()

    fun mark(name: String, sinceNanos: Long) {
        if (!BuildConfig.DEBUG) return
        val ms = (System.nanoTime() - sinceNanos) / 1_000_000.0
        samples.getOrPut(name) { ArrayList() }.let { list ->
            if (list.size >= CAP) list.removeAt(0)
            list.add((ms * 10).toLong())   // 存 0.1ms 单位，省内存
        }
    }

    fun reset() {
        samples.clear()
    }

    fun report(): String {
        if (samples.isEmpty()) return "perf: no samples"
        val sb = StringBuilder("perf (ms) 每次按键的各段耗时\n")
        sb.append(String.format("%-14s %5s %8s %8s %8s %8s%n", "stage", "n", "avg", "p50", "p90", "max"))
        samples.forEach { (name, list) ->
            val v = list.map { it / 10.0 }.sorted()
            val avg = v.average()
            sb.append(
                String.format(
                    "%-14s %5d %8.2f %8.2f %8.2f %8.2f%n",
                    name, v.size, avg,
                    v[(v.size * 50) / 100], v[(v.size * 90) / 100], v.last()
                )
            )
        }
        return sb.toString()
    }

    /** 把报告写进 filesDir/perf.txt（覆盖），返回路径。 */
    fun dump(dir: File): String {
        val f = File(dir, "perf.txt")
        runCatching { f.writeText(report()) }
        return f.absolutePath
    }
}
