package com.pocketremote.app.rtc

import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 手动配对用的「口令」编解码。
 *
 * WebRTC 的 SDP 里已经带了双方的全部候选地址（非 trickle），
 * 压缩 + Base64 后大约是 1~2KB，可以复制粘贴或发微信。
 */
object PairCode {

    private const val PREFIX = "RM1:"

    fun encode(sdp: String): String {
        val compressed = ByteArrayOutputStream().use { out ->
            GZIPOutputStream(out).use { it.write(sdp.toByteArray(Charsets.UTF_8)) }
            out.toByteArray()
        }
        val body = Base64.encodeToString(compressed, Base64.NO_WRAP or Base64.URL_SAFE)
        return PREFIX + body
    }

    /** 允许对方粘贴时带前缀、换行、空格 */
    fun decode(code: String): String? = runCatching {
        val cleaned = code.filterNot { it.isWhitespace() }.removePrefix(PREFIX)
        val bytes = Base64.decode(cleaned, Base64.NO_WRAP or Base64.URL_SAFE)
        GZIPInputStream(ByteArrayInputStream(bytes)).use {
            it.readBytes().toString(Charsets.UTF_8)
        }
    }.getOrNull()
}
