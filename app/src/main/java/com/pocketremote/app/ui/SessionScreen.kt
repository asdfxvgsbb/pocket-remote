package com.pocketremote.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.pocketremote.app.net.Proto
import com.pocketremote.app.rtc.RemoteSession
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

@Composable
fun SessionScreen(state: RemoteSession.UiState) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when {
            state.phase == RemoteSession.Phase.CONNECTED ->
                if (state.isHost) HostConnectedView(state) else GuestView(state)

            state.manual -> ManualView(state)

            state.phase == RemoteSession.Phase.WAITING ||
                state.phase == RemoteSession.Phase.CONNECTING -> WaitingView(state)

            else -> Unit
        }
        if (state.requestPending) ApprovalDialog()
    }
}

// ------------------------------------------------------------------ 等待 / 被请求

@Composable
private fun WaitingView(state: RemoteSession.UiState) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(20.dp))
        Text(
            state.message.ifBlank { "正在连接…" },
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.titleMedium
        )

        if (state.isHost) {
            Spacer(Modifier.height(24.dp))
            if (state.code.isBlank()) {
                Text(
                    "正在获取连接码…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val display = if (state.code.length > 4) state.code.chunked(3).joinToString(" ")
                else state.lanAddress ?: state.code
                Text(
                    if (state.code.length > 4) "把这串数字告诉对方（5 分钟内有效，用一次就换）"
                    else "让对方填这个地址（同一 WiFi）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    display,
                    fontSize = 34.sp,
                    letterSpacing = 4.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("code", display))
                    }) { Text("复制") }
                    OutlinedButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, "用「遥控」连我：$display")
                        }
                        context.startActivity(Intent.createChooser(send, "分享连接码"))
                    }) { Text("分享") }
                    if (state.code.length > 4) {
                        OutlinedButton(onClick = { RemoteSession.refreshCode() }) { Text("换一个") }
                    }
                }
            }

            state.lanAddress?.let { address ->
                Spacer(Modifier.height(10.dp))
                Text(
                    "同一 WiFi 可填：$address",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }

        Spacer(Modifier.height(28.dp))
        TextButton(onClick = { RemoteSession.stop() }) { Text("取消") }
    }
}

@Composable
private fun ManualView(state: RemoteSession.UiState) {
    val context = LocalContext.current
    var answer by remember { mutableStateOf("") }
    val isHostOffer = state.manualStage == RemoteSession.ManualStage.HOST_OFFER

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            if (isHostOffer) "不用服务器 · 被控端" else "不用服务器 · 控制端",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            state.message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (state.manualCode.isBlank()) {
            Spacer(Modifier.height(20.dp))
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        } else {
            Text(
                if (isHostOffer) "邀请码（整段发给对方）" else "应答码（整段发回给对方）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp)
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 150.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp)
                ) {
                    Text(
                        state.manualCode,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("code", state.manualCode))
                }) { Text("复制") }
                OutlinedButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, state.manualCode)
                    }
                    context.startActivity(Intent.createChooser(send, "发送配对码"))
                }) { Text("发送") }
            }

            if (isHostOffer) {
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = answer,
                    onValueChange = { answer = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    label = { Text("粘贴对方回传的应答码") },
                    shape = RoundedCornerShape(12.dp)
                )
                Button(
                    onClick = { RemoteSession.submitAnswerCode(answer) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = answer.isNotBlank()
                ) { Text("连接") }
            } else {
                Text(
                    "发给对方后，等对方粘贴并点连接即可。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        TextButton(onClick = { RemoteSession.stop() }) { Text("取消") }
    }
}

@Composable
private fun ApprovalDialog() {
    AlertDialog(
        onDismissRequest = { RemoteSession.approve(false) },
        title = { Text("有设备请求连接") },
        text = { Text("对方想查看并操作这台手机。只在你认识的设备上点「允许」。") },
        confirmButton = {
            TextButton(onClick = { RemoteSession.approve(true) }) { Text("允许") }
        },
        dismissButton = {
            TextButton(onClick = { RemoteSession.approve(false) }) { Text("拒绝") }
        }
    )
}

// ------------------------------------------------------------------ 被控中

@Composable
private fun HostConnectedView(state: RemoteSession.UiState) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("对方正在操作这台手机", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            state.message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(28.dp))
        Button(onClick = { RemoteSession.stop() }) { Text("停止共享") }
    }
}

// ------------------------------------------------------------------ 控制中

@Composable
private fun GuestView(state: RemoteSession.UiState) {
    var showInput by remember { mutableStateOf(false) }
    var aspect by remember { mutableStateOf(0f) }
    val currentAspect by rememberUpdatedState(aspect)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                SurfaceViewRenderer(ctx).apply {
                    init(
                        RemoteSession.rendererEgl().eglBaseContext,
                        object : RendererCommon.RendererEvents {
                            override fun onFirstFrameRendered() {}
                            override fun onFrameResolutionChanged(
                                videoWidth: Int,
                                videoHeight: Int,
                                rotation: Int,
                            ) {
                                if (videoWidth > 0 && videoHeight > 0) {
                                    aspect = if (rotation % 180 == 0) {
                                        videoWidth.toFloat() / videoHeight
                                    } else {
                                        videoHeight.toFloat() / videoWidth
                                    }
                                }
                            }
                        }
                    )
                    setEnableHardwareScaler(true)
                    setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                    RemoteSession.attachRenderer(this)
                }
            },
            onRelease = { view ->
                RemoteSession.attachRenderer(null)
                runCatching { view.release() }
            }
        )

        Box(Modifier.fillMaxSize().remoteTouchLayer { currentAspect })

        if (!state.videoReady) {
            Text(
                "正在接收画面…",
                modifier = Modifier.align(Alignment.Center),
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 40.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ToolChip("返回") { RemoteSession.sendControl(Proto.key("back")) }
            ToolChip("主页") { RemoteSession.sendControl(Proto.key("home")) }
            ToolChip("多任务") { RemoteSession.sendControl(Proto.key("recents")) }
            ToolChip("输入") { showInput = true }
            ToolChip(if (state.muted) "开声音" else "静音") {
                RemoteSession.setAudioMuted(!state.muted)
            }
            ToolChip("断开", danger = true) { RemoteSession.stop() }
        }
    }

    if (showInput) {
        TextInputDialog(
            onDismiss = { showInput = false },
            onSend = { text ->
                RemoteSession.sendControl(Proto.text(text))
                showInput = false
            }
        )
    }
}

@Composable
private fun ToolChip(label: String, danger: Boolean = false, onClick: () -> Unit) {
    Surface(
        color = if (danger) Color(0xCC7F1D1D) else Color(0xCC111827),
        shape = RoundedCornerShape(20.dp),
        onClick = onClick
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            fontSize = 12.sp,
            color = Color.White
        )
    }
}

@Composable
private fun TextInputDialog(onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("输入文字") },
        text = {
            Column {
                Text(
                    "会替换被控端当前输入框里的内容",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSend(text) }, enabled = text.isNotEmpty()) { Text("发送") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

// ------------------------------------------------------------------ 触控转发

private const val HEARTBEAT_MS = 300L

/**
 * 多指 + 实时转发：每个触摸事件都把「当前所有按着的手指」整包发过去，
 * 被控端按快照做增量（新手指开新 stroke，移动就续接，消失就抬手）。
 * 坐标按视频实际显示区域（去掉黑边）归一化。
 *
 * 手指按住不动时没有事件，这里每 300ms 补发一次心跳，
 * 免得被控端以为断线把手指松开。
 */
private fun Modifier.remoteTouchLayer(aspectProvider: () -> Float): Modifier = pointerInput(Unit) {
    coroutineScope {
        val pressed = LinkedHashMap<Int, Pair<Float, Float>>()

        // 手指按住不动时不会有触摸事件，这里定时补发一次，免得被控端以为断线
        launch {
            while (isActive) {
                delay(HEARTBEAT_MS)
                if (pressed.isNotEmpty()) sendPointers(pressed)
            }
        }

        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()

                val w = size.width.toFloat().coerceAtLeast(1f)
                val h = size.height.toFloat().coerceAtLeast(1f)
                val aspect = aspectProvider()

                var displayW = w
                var displayH = h
                if (aspect > 0.01f) {
                    if (w / h > aspect) {
                        displayH = h
                        displayW = h * aspect
                    } else {
                        displayW = w
                        displayH = w / aspect
                    }
                }
                val offsetX = (w - displayW) / 2f
                val offsetY = (h - displayH) / 2f

                for (change in event.changes) {
                    val id = change.id.value.toInt()
                    if (!change.pressed) {
                        pressed.remove(id)
                        change.consume()
                        continue
                    }
                    val x = change.position.x
                    val y = change.position.y
                    val inside = x >= offsetX && x <= offsetX + displayW &&
                        y >= offsetY && y <= offsetY + displayH

                    if (!change.previousPressed && !inside) {
                        // 黑边上的按下直接忽略
                        pressed.remove(id)
                        change.consume()
                        continue
                    }

                    pressed[id] = ((x - offsetX) / displayW).coerceIn(0f, 1f) to
                        ((y - offsetY) / displayH).coerceIn(0f, 1f)
                    change.consume()
                }

                sendPointers(pressed)
            }
        }
    }
}

private fun sendPointers(pressed: Map<Int, Pair<Float, Float>>) {
    val array = JSONArray()
    for ((id, pos) in pressed) {
        array.put(
            JSONArray()
                .put(id)
                .put(pos.first.toDouble())
                .put(pos.second.toDouble())
        )
    }
    RemoteSession.sendControl(Proto.pointers(array))
}
