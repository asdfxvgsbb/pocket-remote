package com.pocketremote.app.ctl

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

/**
 * 被控端执行层：把对方发来的手指状态 / 按键 / 文字，注入到系统。
 * 手势注入交给 [TouchInjector]，这里只管消息分发。
 */
class RemoteControlService : AccessibilityService() {

    private var injector: TouchInjector? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        injector = TouchInjector(this) { screenSize() }
        Log.i(TAG, "accessibility connected")
    }

    override fun onDestroy() {
        runCatching { injector?.releaseAll() }
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    // ------------------------------------------------------------ 指令分发

    fun handle(payload: JSONObject) {
        when (payload.optString("t")) {
            "pt" -> handlePointers(payload)
            "key" -> globalKey(payload.optString("v"))
            "text" -> typeText(payload.optString("v"))
        }
    }

    /** 会话结束时把所有按着的手指抬起来，避免对方手机卡住一个触点 */
    fun releaseTouches() {
        runCatching { injector?.releaseAll() }
    }

    private fun handlePointers(payload: JSONObject) {
        val array = payload.optJSONArray("p") ?: return
        val points = ArrayList<TouchInjector.Ptr>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONArray(i) ?: continue
            points.add(
                TouchInjector.Ptr(
                    item.optInt(0),
                    item.optDouble(1).toFloat(),
                    item.optDouble(2).toFloat()
                )
            )
        }
        injector?.update(points)
    }

    // ------------------------------------------------------------ 按键 / 文字

    private fun screenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            val bounds = wm.maximumWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            @Suppress("DEPRECATION")
            val dm = resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun globalKey(name: String) {
        val action = when (name) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "lock" -> GLOBAL_ACTION_LOCK_SCREEN
            else -> return
        }
        runCatching { performGlobalAction(action) }
    }

    private fun typeText(text: String) {
        if (text.isEmpty()) return
        val root = rootInActiveWindow ?: return
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        if (!node.isEditable) return
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        node.recycle()
        root.recycle()
    }

    companion object {
        private const val TAG = "RemoteControl"

        /** 由服务自己在 onServiceConnected / onDestroy 里维护 */
        @Volatile
        var instance: RemoteControlService? = null

        fun isEnabled(context: Context): Boolean {
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE)
                as? android.view.accessibility.AccessibilityManager ?: return false
            val services = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            return services.any {
                it.resolveInfo?.serviceInfo?.packageName == context.packageName &&
                    it.resolveInfo?.serviceInfo?.name == RemoteControlService::class.java.name
            }
        }

        fun openSettings(context: Context) {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        }
    }
}
