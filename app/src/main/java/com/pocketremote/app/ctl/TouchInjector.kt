package com.pocketremote.app.ctl

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * 多指 + 实时手势注入。
 *
 * 关键点：不用「抬手才发一条完整路径」，而是每 40ms 续一次
 * StrokeDescription(willContinue = true)，手指按住期间画面就是连续跟手的。
 *
 * 控制端每个触摸事件都会发来「当前所有按着的手指」，这里按快照做增量：
 *  - 新出现的手指 -> 新开一条 stroke
 *  - 位置变了 -> continueStroke 一段新路径
 *  - 消失了 -> continueStroke(..., willContinue = false) 抬手
 */
class TouchInjector(
    private val service: AccessibilityService,
    private val screenSize: () -> Pair<Int, Int>,
) {

    data class Ptr(val id: Int, val x: Float, val y: Float)

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()

    private var desired: List<Ptr> = emptyList()
    private val pendingDown = mutableSetOf<Int>()
    private val lastKnown = java.util.concurrent.ConcurrentHashMap<Int, Ptr>()
    private var active = LinkedHashMap<Int, Chain>()
    private var lastUpdate = 0L
    private var ticking = false

    private class Chain(val stroke: GestureDescription.StrokeDescription, val x: Float, val y: Float)

    fun update(points: List<Ptr>) {
        synchronized(lock) {
            val known = desired.map { it.id }.toHashSet()
            for (p in points) {
                lastKnown[p.id] = p
                if (p.id !in known) pendingDown.add(p.id)
            }
            desired = points
            lastUpdate = SystemClock.uptimeMillis()
            if (lastKnown.size > 32) {
                lastKnown.keys.retainAll(points.map { it.id }.toHashSet())
            }
        }
        if (!ticking) {
            ticking = true
            main.post(tickRunnable)
        }
    }

    /** 会话结束 / 被控端要停止时，把按着的手指全部抬起，避免卡住 */
    fun releaseAll() {
        main.post {
            val strokes = mutableListOf<GestureDescription.StrokeDescription>()
            for (chain in active.values) {
                runCatching {
                    val path = Path().apply { moveTo(chain.x, chain.y) }
                    strokes.add(chain.stroke.continueStroke(path, 0, END_MS, false))
                }
            }
            if (strokes.isNotEmpty()) dispatch(strokes)
            active = LinkedHashMap()
            synchronized(lock) {
                desired = emptyList()
                pendingDown.clear()
            }
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            apply()
            val busy = active.isNotEmpty() || synchronized(lock) { desired.isNotEmpty() }
            if (busy) {
                main.postDelayed(this, TICK_MS)
            } else {
                ticking = false
            }
        }
    }

    private fun apply() {
        val now = SystemClock.uptimeMillis()
        val stale = now - lastUpdate > STALE_MS

        val snapshot: List<Ptr>
        val downs: Set<Int>
        synchronized(lock) {
            if (stale) {
                desired = emptyList()
                pendingDown.clear()
            }
            snapshot = desired
            downs = pendingDown.toSet()
            pendingDown.clear()
        }

        val (width, height) = screenSize()
        val continued = mutableListOf<GestureDescription.StrokeDescription>()
        val created = mutableListOf<GestureDescription.StrokeDescription>()
        val next = LinkedHashMap<Int, Chain>()

        // 1. 已经在按的手指：续接或抬手
        for ((id, chain) in active) {
            val p = snapshot.firstOrNull { it.id == id }
            if (p != null) {
                val x = toPx(p.x, width)
                val y = toPx(p.y, height)
                val path = Path().apply {
                    moveTo(chain.x, chain.y)
                    if (x != chain.x || y != chain.y) lineTo(x, y)
                }
                val cont = runCatching {
                    chain.stroke.continueStroke(path, 0, TICK_MS + SLACK_MS, true)
                }.getOrNull()
                if (cont != null) {
                    continued.add(cont)
                    next[id] = Chain(cont, x, y)
                }
            } else {
                val path = Path().apply { moveTo(chain.x, chain.y) }
                runCatching { chain.stroke.continueStroke(path, 0, END_MS, false) }
                    .onSuccess { continued.add(it) }
            }
        }

        // 2. 新按下的手指（含「按一下立刻抬」的快速点击）
        var count = next.size
        for (id in downs) {
            if (active.containsKey(id)) continue
            if (count >= GestureDescription.getMaxStrokeCount()) break
            val p = lastKnown[id] ?: continue
            val x = toPx(p.x, width)
            val y = toPx(p.y, height)
            val stillDown = snapshot.any { it.id == id }
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(
                path,
                0,
                if (stillDown) TICK_MS + SLACK_MS else TAP_MS,
                stillDown
            )
            created.add(stroke)
            count++
            if (stillDown) next[id] = Chain(stroke, x, y)
        }

        if (continued.isEmpty() && created.isEmpty()) {
            active = next
            return
        }

        var ok = dispatch(continued + created)
        if (!ok && created.isNotEmpty() && continued.isNotEmpty()) {
            // 新手指出现在已有手势里不被接受时，优先保证已有手指不断
            ok = dispatch(continued)
            next.keys.retainAll(active.keys)
        }
        if (!ok && continued.isEmpty()) {
            next.clear()
        }
        active = next
    }

    private fun dispatch(strokes: List<GestureDescription.StrokeDescription>): Boolean {
        if (strokes.isEmpty()) return false
        val builder = GestureDescription.Builder()
        var added = 0
        for (stroke in strokes) {
            runCatching { builder.addStroke(stroke); added++ }
        }
        if (added == 0) return false
        return runCatching {
            service.dispatchGesture(builder.build(), null, null)
        }.getOrElse {
            Log.w(TAG, "dispatchGesture failed", it)
            false
        }
    }

    private fun toPx(value: Float, max: Int): Float =
        (value * max).coerceIn(0f, (max - 1).toFloat())

    private companion object {
        const val TAG = "TouchInjector"
        const val TICK_MS = 40L
        const val SLACK_MS = 60L
        const val TAP_MS = 60L
        const val END_MS = 40L
        const val STALE_MS = 2000L
    }
}
