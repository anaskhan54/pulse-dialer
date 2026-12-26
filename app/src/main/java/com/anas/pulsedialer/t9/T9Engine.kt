package com.anas.pulsedialer.t9

/** JNI bridge to the native T9 index in cpp/t9_engine.cpp. */
object T9Engine {
    init {
        System.loadLibrary("pulse_t9")
    }

    @JvmStatic
    private external fun nativeSetContacts(names: Array<String>, numbers: Array<String>)

    @JvmStatic
    private external fun nativeSearch(query: String): IntArray

    /** Hot-swaps the native index. [names] and [numbers] must be index-aligned. */
    fun setContacts(names: List<String>, numbers: List<String>) {
        nativeSetContacts(names.toTypedArray(), numbers.toTypedArray())
    }

    /** Returns indices into the last contact list passed to [setContacts], best match first. */
    fun search(query: String): IntArray = nativeSearch(query)
}
