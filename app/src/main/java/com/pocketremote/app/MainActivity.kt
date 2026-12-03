package com.pocketremote.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.pocketremote.app.rtc.RemoteSession
import com.pocketremote.app.service.SharingService
import com.pocketremote.app.ui.HomeScreen
import com.pocketremote.app.ui.PocketRemoteTheme
import com.pocketremote.app.ui.SessionScreen

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PocketRemoteTheme {
                Root()
            }
        }
    }
}

@Composable
private fun Root() {
    val state by RemoteSession.state.collectAsState()
    val context = LocalContext.current
    var pendingMode by remember { mutableStateOf(RemoteSession.HostMode.CLOUD) }

    val projectionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            SharingService.start(context, data, pendingMode)
        } else {
            RemoteSession.notifyError("没有获得屏幕录制权限，无法被控")
        }
    }

    // 通知（常驻通知）+ 录音（共享声音）
    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }
    LaunchedEffect(Unit) {
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(Manifest.permission.RECORD_AUDIO)
            }
        }
        if (wanted.isNotEmpty()) permissionLauncher.launch(wanted.toTypedArray())
    }

    val startHost: (RemoteSession.HostMode) -> Unit = { mode ->
        pendingMode = mode
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        runCatching { projectionLauncher.launch(manager.createScreenCaptureIntent()) }
            .onFailure { RemoteSession.notifyError("无法发起屏幕录制授权") }
    }

    when (state.phase) {
        RemoteSession.Phase.IDLE, RemoteSession.Phase.ERROR -> HomeScreen(state, startHost)
        else -> SessionScreen(state)
    }
}
