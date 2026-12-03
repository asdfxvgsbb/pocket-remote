package com.pocketremote.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pocketremote.app.ctl.RemoteControlService
import com.pocketremote.app.data.Settings
import com.pocketremote.app.rtc.RemoteSession
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(state: RemoteSession.UiState, onStartHost: (RemoteSession.HostMode) -> Unit) {
    val context = LocalContext.current
    var peerInput by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var showManualJoin by remember { mutableStateOf(false) }
    var offerCode by remember { mutableStateOf("") }
    var accessOn by remember { mutableStateOf(RemoteControlService.isEnabled(context)) }

    LaunchedEffect(Unit) {
        while (true) {
            accessOn = RemoteControlService.isEnabled(context)
            delay(1200)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            "遥控",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            "手机 ↔ 手机 · 远程看屏幕、远程操作",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (state.phase == RemoteSession.Phase.ERROR && state.message.isNotBlank()) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.15f)
                )
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        state.message,
                        modifier = Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                    TextButton(onClick = { RemoteSession.stop() }) { Text("关闭") }
                }
            }
        }

        // ---------------- 控制别人 ----------------
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "控制别人的手机",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "输入对方屏幕上的连接码；同一 WiFi 也可以直接填对方的 IP 地址。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = peerInput,
                    onValueChange = { peerInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("连接码 / 局域网 IP") },
                    placeholder = { Text("137234 或 192.168.1.5:8686") },
                    shape = RoundedCornerShape(12.dp)
                )
                Button(
                    onClick = { RemoteSession.join(context, peerInput) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = peerInput.isNotBlank()
                ) { Text("连接") }
                TextButton(
                    onClick = { showManualJoin = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("不用服务器 · 我有邀请码") }
            }
        }

        // ---------------- 被别人控制 ----------------
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "让别人控制这台手机",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "开始后会先弹出系统的「录制屏幕」授权，然后生成一次性连接码。" +
                        "对方输入后还会再问你一次，同意才真正连上。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = { onStartHost(RemoteSession.HostMode.CLOUD) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("开始共享（联网，可跨 WiFi）") }
                OutlinedButton(
                    onClick = { onStartHost(RemoteSession.HostMode.LAN) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("开始共享（同一 WiFi 直连）") }
                OutlinedButton(
                    onClick = { onStartHost(RemoteSession.HostMode.MANUAL) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("不用服务器（手动配对）") }

                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("远程操作权限", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (accessOn) "已开启，对方可以点击和输入" else "未开启，对方只能看屏幕",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (accessOn) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error
                        )
                    }
                    TextButton(onClick = { RemoteControlService.openSettings(context) }) {
                        Text(if (accessOn) "设置" else "去开启")
                    }
                }
            }
        }

        // ---------------- 设置 ----------------
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "服务器设置",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    TextButton(onClick = { showSettings = !showSettings }) {
                        Text(if (showSettings) "收起" else "展开")
                    }
                }
                if (showSettings) {
                    SettingsPanel()
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(
            "仅用于你本人设备或已获对方明确同意的设备。连接码等于控制权，用完记得停止共享。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    if (showManualJoin) {
        AlertDialog(
            onDismissRequest = { showManualJoin = false },
            title = { Text("粘贴邀请码") },
            text = {
                Column {
                    Text(
                        "让对方在「不用服务器（手动配对）」里生成邀请码，整段复制发给你。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = offerCode,
                        onValueChange = { offerCode = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                        label = { Text("邀请码（RM1: 开头）") }
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        RemoteSession.joinManual(context, offerCode)
                        showManualJoin = false
                    },
                    enabled = offerCode.isNotBlank()
                ) { Text("生成应答码") }
            },
            dismissButton = {
                TextButton(onClick = { showManualJoin = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun SettingsPanel() {
    var relay by remember { mutableStateOf(Settings.relayUrl) }
    var turn by remember { mutableStateOf(Settings.turnUrl) }
    var user by remember { mutableStateOf(Settings.turnUser) }
    var pass by remember { mutableStateOf(Settings.turnPass) }
    var quality by remember { mutableStateOf(Settings.quality) }
    var saved by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (Settings.usingBuiltInRelay) {
            Text(
                "已内置服务器：${Settings.relayUrl}（一般不用改）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        OutlinedTextField(
            value = relay,
            onValueChange = { relay = it; saved = false },
            label = { Text("信令服务器") },
            placeholder = { Text("wss://你的域名/ws") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )
        OutlinedTextField(
            value = turn,
            onValueChange = { turn = it; saved = false },
            label = { Text("TURN 中转（可选）") },
            placeholder = { Text("turn:1.2.3.4:3478") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = user,
                onValueChange = { user = it; saved = false },
                label = { Text("TURN 用户") },
                singleLine = true,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            )
            OutlinedTextField(
                value = pass,
                onValueChange = { pass = it; saved = false },
                label = { Text("TURN 密码") },
                singleLine = true,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            )
        }
        Text("画面质量", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("流畅" to 0, "均衡" to 1, "清晰" to 2).forEach { (label, value) ->
                FilterChip(
                    selected = quality == value,
                    onClick = { quality = value; saved = false },
                    label = { Text(label) }
                )
            }
        }
        Button(
            onClick = {
                Settings.relayUrl = relay
                Settings.turnUrl = turn
                Settings.turnUser = user
                Settings.turnPass = pass
                Settings.quality = quality
                saved = true
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (saved) "已保存" else "保存") }
    }
}
