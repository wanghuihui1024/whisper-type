package com.osfans.trime.core

/** 对应 librime_jni.so 中的 RimeKeyEvent：构造签名 (int keycode, int modifier, String repr)。 */
class RimeKeyEvent(val keycode: Int, val modifier: Int, val repr: String) {

    companion object {
        @JvmStatic
        external fun parse(repr: String): RimeKeyEvent?

        @JvmStatic
        external fun getKeycodeByName(name: String): Int

        @JvmStatic
        external fun getModifierByName(name: String): Int
    }
}
