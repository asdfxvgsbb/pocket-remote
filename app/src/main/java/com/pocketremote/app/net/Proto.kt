package com.pocketremote.app.net

import org.json.JSONArray
import org.json.JSONObject

/**
 * 信令 / 控制消息格式（两端共用，中转服务器原样转发 signal）。
 *
 * 被控端 -> 中转：{"type":"register"}                    // 申请一次性连接码
 * 中转 -> 被控端：{"type":"code","code":"137234","expiresIn":300}
 * 控制端 -> 中转：{"type":"hello","role":"guest","code":"137234"}
 * 中转 -> 被控端：{"type":"peer","state":"requesting"}   // 有人想连，等你确认
 * 中转 -> 控制端：{"type":"waiting"}
 * 被控端 -> 中转：{"type":"approve","accept":true}
 * 双方     <- 中转：{"type":"peer","state":"joined|left"}
 * 双方互通：{"type":"signal","data":{...}}               // 中转原样转给对方
 */
object Proto {

    fun register(): JSONObject = JSONObject().put("type", "register")

    fun refresh(): JSONObject = JSONObject().put("type", "refresh")

    fun helloGuest(code: String): JSONObject =
        JSONObject().put("type", "hello").put("role", "guest").put("code", code)

    fun approve(accept: Boolean): JSONObject =
        JSONObject().put("type", "approve").put("accept", accept)

    fun signal(data: JSONObject): JSONObject =
        JSONObject().put("type", "signal").put("data", data)

    fun offer(sdp: String): JSONObject =
        JSONObject().put("kind", "offer").put("sdp", sdp)

    fun answer(sdp: String): JSONObject =
        JSONObject().put("kind", "answer").put("sdp", sdp)

    fun ice(mid: String?, index: Int, candidate: String): JSONObject =
        JSONObject().put("kind", "ice")
            .put("mid", mid ?: "")
            .put("index", index)
            .put("candidate", candidate)

    // ---- 控制指令（被控端执行） ----

    /** 当前所有按着的手指：[[id, x, y], ...]，坐标为 0~1 归一化；空数组表示全部抬起 */
    fun pointers(points: JSONArray): JSONObject =
        JSONObject().put("t", "pt").put("p", points)

    fun key(name: String): JSONObject = JSONObject().put("t", "key").put("v", name)

    fun text(value: String): JSONObject = JSONObject().put("t", "text").put("v", value)
}
