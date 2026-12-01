package com.osfans.trime.core

/**
 * librime JNI 入口（类名与方法名由 .so 固定，勿改）。
 * 只暴露本项目需要的能力，其余按 ABI 保留声明以便将来启用。
 */
object Rime {

    @Volatile
    var loaded: Boolean = false
        private set

    private val listeners = mutableListOf<(type: Int, value: String) -> Unit>()

    init {
        loaded = runCatching { System.loadLibrary("librime_jni") }.isSuccess
    }

    fun addListener(l: (type: Int, value: String) -> Unit) {
        listeners += l
    }

    fun removeListener(l: (type: Int, value: String) -> Unit) {
        listeners -= l
    }

    /** .so 会以静态方法回调，签名固定 (I[Ljava/lang/Object;)V。 */
    @JvmStatic
    fun handleRimeMessage(type: Int, args: Array<Any?>) {
        val value = args.firstOrNull()?.toString().orEmpty()
        listeners.forEach { runCatching { it(type, value) } }
    }

    external fun startupRime(sharedDir: String, userDir: String, versionName: String, fullCheck: Boolean)

    external fun exitRime()

    external fun deployRimeSchemaFile(schemaFile: String): Boolean

    external fun deployRimeConfigFile(fileName: String, versionKey: String): Boolean

    external fun syncRimeUserData(): Boolean

    external fun processRimeKey(keycode: Int, mask: Int): Boolean

    external fun commitRimeComposition(): Boolean

    external fun clearRimeComposition()

    external fun getRimeCommit(): RimeProto.Commit?

    external fun getRimeContext(): RimeProto.Context?

    external fun getRimeStatus(): RimeProto.Status?

    external fun setRimeOption(option: String, value: Boolean)

    external fun getRimeOption(option: String): Boolean

    external fun getRimeSchemaList(): Array<SchemaItem>

    external fun getCurrentRimeSchema(): String

    external fun selectRimeSchema(schemaId: String): Boolean

    external fun getRimeRawInput(): String

    external fun getRimeCaretPos(): Int

    external fun selectRimeCandidateOnCurrentPage(index: Int): Boolean

    external fun deleteRimeCandidateOnCurrentPage(index: Int): Boolean

    external fun changeRimeCandidatePage(backward: Boolean): Boolean

    external fun getRimeCandidates(startIndex: Int, limit: Int): Array<CandidateItem>
}
