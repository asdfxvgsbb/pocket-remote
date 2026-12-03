package com.pocketremote.app

import android.app.Application
import com.pocketremote.app.data.Settings
import com.pocketremote.app.rtc.RemoteSession
import org.webrtc.PeerConnectionFactory

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        Settings.init(this)

        // WebRTC 全局初始化只能做一次
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(this)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )

        RemoteSession.init(this)
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
