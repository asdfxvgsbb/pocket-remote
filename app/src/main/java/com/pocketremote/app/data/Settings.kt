package com.pocketremote.app.data

import android.content.Context
import android.content.SharedPreferences
import com.pocketremote.app.BuildConfig

/**
 * 本地设置：信令服务器、TURN 中转、画面质量。
 */
object Settings {

    private const val FILE = "pocket_remote"
    private lateinit var sp: SharedPreferences

    /** 局域网模式监听端口（被控端开的热点式信令） */
    const val LAN_PORT = 8686

    fun init(context: Context) {
        sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    /**
     * 云端信令服务器。
     * 用户在设置里填过就用用户的；没填过就用编译时内置的（gradle.properties 的 relayUrl）。
     */
    var relayUrl: String
        get() = sp.getString("relay", "").takeIf { !it.isNullOrBlank() } ?: BuildConfig.RELAY_URL
        set(value) {
            sp.edit().putString("relay", value.trim()).apply()
        }

    /** 当前用的是不是内置默认地址（用来在界面上提示"不用填"） */
    val usingBuiltInRelay: Boolean
        get() = sp.getString("relay", "").isNullOrBlank() && BuildConfig.RELAY_URL.isNotBlank()

    /** TURN 中转，形如 turn:1.2.3.4:3478?transport=udp */
    var turnUrl: String
        get() = sp.getString("turn", "") ?: ""
        set(value) {
            sp.edit().putString("turn", value.trim()).apply()
        }

    var turnUser: String
        get() = sp.getString("turn_user", "") ?: ""
        set(value) {
            sp.edit().putString("turn_user", value.trim()).apply()
        }

    var turnPass: String
        get() = sp.getString("turn_pass", "") ?: ""
        set(value) {
            sp.edit().putString("turn_pass", value).apply()
        }

    /** 画面质量：0 流畅 / 1 均衡 / 2 清晰 */
    var quality: Int
        get() = sp.getInt("quality", 1)
        set(value) {
            sp.edit().putInt("quality", value).apply()
        }

    val hasCloudRelay: Boolean get() = relayUrl.isNotBlank()
}
