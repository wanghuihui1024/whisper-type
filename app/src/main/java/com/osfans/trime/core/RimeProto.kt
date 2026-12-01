package com.osfans.trime.core

/**
 * ABI 桥接层：类名/方法名/构造签名必须与 jniLibs 中的 librime_jni.so 完全一致，
 * 否则 JNI_OnLoad 阶段的 FindClass/GetMethodID 会直接抛异常。
 * 只做数据承载，不放业务逻辑。
 */
class RimeProto private constructor() {

    class Commit(val text: String)

    class Candidate(val text: String, val comment: String, val label: String)

    class Context(
        val composition: Composition,
        val menu: Menu,
        val input: String,
        val caretPos: Int
    ) {
        class Composition(
            val length: Int,
            val caretPos: Int,
            val selStart: Int,
            val selEnd: Int,
            val preedit: String,
            val commitText: String
        )

        class Menu(
            val pageSize: Int,
            val pageNumber: Int,
            val isLastPage: Boolean,
            val highlightedIndex: Int,
            val candidates: Array<Candidate>,
            val selectKeys: String,
            val labels: Array<String>
        )
    }

    class Status(
        val schemaId: String,
        val schemaName: String,
        val disabled: Boolean,
        val composing: Boolean,
        val asciiMode: Boolean,
        val fullShape: Boolean,
        val simplification: Boolean,
        val traditional: Boolean,
        val asciiPunct: Boolean
    )
}
