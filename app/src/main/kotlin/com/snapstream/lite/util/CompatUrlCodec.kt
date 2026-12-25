package com.snapstream.lite.util

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.Charset

/**
 * Compatibility shim for java.net.URLDecoder.decode(String, Charset) and
 * java.net.URLEncoder.encode(String, Charset), which were added in Android API 33 (Java 10)
 * and throw NoSuchMethodError on Android 12 and older when called by NewPipeExtractor v0.26.5.
 */
object CompatUrlCodec {
    @JvmStatic
    fun decode(s: String, charset: Charset): String {
        return URLDecoder.decode(s, charset.name())
    }

    @JvmStatic
    fun encode(s: String, charset: Charset): String {
        return URLEncoder.encode(s, charset.name())
    }
}
