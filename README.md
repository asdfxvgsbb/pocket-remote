# 遥控（PocketRemote）

手机 ↔ 手机的远程协助：**看对方屏幕 + 多指实时操作 + 听对方声音**。跨局域网、跨运营商都能连，只有 Android 端，没有电脑端。

## 一次完整的连接长这样

1. 被控手机点「开始共享」→ 系统问「录制屏幕」→ 允许。
2. 屏幕上出现一串**一次性连接码**（6 位数字，5 分钟有效，用一次就自动换新的）。
3. 点「分享」发给对方（微信、短信都行）。
4. 对方输入这串码 → 你的手机弹出「有设备请求连接」→ 你点**允许**。
5. 连上了：对方能看到画面、点屏幕、听声音；顶部有「返回 / 主页 / 多任务 / 输入 / 静音 / 断开」。

另外两种连法：

- **同一 WiFi**：被控端选「开始共享（同一 WiFi 直连）」，屏幕上会多出一个 `192.168.x.x:8686`，
  对方填这个地址即可（仍然要你点允许）。
- **完全不用服务器**：被控端选「不用服务器（手动配对）」，生成一段**邀请码**发给对方；
  对方粘贴后生成**应答码**回传；你再把应答码粘贴回来，就连上了。全程不经过任何中转。

对方断开后**不用重新授权录屏**，会直接回到等待界面，重新给一个码。

---

## 一、它是怎么跑通的

```
被控手机                                          控制手机
┌──────────────────────────┐                 ┌──────────────────────────┐
│ MediaProjection 采集屏幕  │                 │  SurfaceViewRenderer 播放 │
│ H.264 硬编               │                 │  H.264 硬解               │
│ AudioPlaybackCapture     │                 │  AudioTrack 播放 PCM      │
│        │                 │                 │        ▲                  │
│        ▼                 │   WebRTC 视频   │        │                  │
│   WebRTC PeerConnection  │◄───────────────►│   WebRTC PeerConnection   │
│        ▲                 │  （P2P 打洞）    │        │                  │
│        │ DataChannel     │  音频（不可靠）  │        │                  │
│  无障碍服务 dispatchGesture│◄── 点击/滑动 ───│   触摸事件（归一化坐标）    │
└──────────────────────────┘                 └──────────────────────────┘
             ▲                                            ▲
             └──── 信令中转：发码 / 等你确认 / 转发 SDP ────┘
                     server/server.js（不碰画面和声音）
```

- **画面**：MediaProjection → WebRTC 视频轨，P2P；两端都在 NAT 后面时 STUN 打洞，打不通才走 TURN。
- **控制**：`ctl` 通道（可靠有序）传 JSON，被控端用**无障碍服务的 `dispatchGesture`** 注入到系统，任何 App 都生效。
- **声音**：`audio` 通道（不可靠无序，丢了就丢了）传 20ms 一帧的 PCM，16kHz 单声道。
- **连接码**：由中转服务器生成、限时、一次性；配对成功即作废，对方离开后自动发新码。

> 服务器是必须的吗？跨局域网必须有（否则两端互相找不到）。它只是个 WebSocket 转发，
> 不是「电脑端客户端」，随便找台有公网的机器跑起来就行。

---

## 二、编译

需要 Android Studio（Koala 及以上）或命令行 Gradle + JDK 17 + Android SDK 34。

```bash
cd pocket-remote
./gradlew assembleDebug        # 产物 app/build/outputs/apk/debug/app-debug.apk
```

没有 `gradlew`（本工程没带 wrapper jar）时，用 Android Studio 打开一次，或：

```bash
gradle wrapper --gradle-version 8.7
```

最低支持 Android 8.0（API 26）；共享声音需要 Android 10（API 29）及以上。

### 可能要动的地方

- **WebRTC 依赖**：`io.github.webrtc-sdk:android:125.6422.07`。不同版本的 `PeerConnection.Observer`
  回调签名偶尔会变，编译报「overrides nothing」时按 IDE 提示删掉/补上 `WebRtcEngine.kt` 里对应回调即可。
- 换包名：改 `applicationId` + 目录名。

---

## 三、部署信令服务器（跨局域网必需）

`server/` 目录里是完整实现，只需要 Node 18+：

```bash
cd server
npm install
node server.js          # 默认 ws://0.0.0.0:8080
```

或者 Docker：

```bash
docker compose up -d    # 仓库根目录的 docker-compose.yml
```

可选环境变量：

| 变量 | 默认 | 说明 |
|---|---|---|
| `PORT` | 8080 | 监听端口 |
| `CODE_TTL_SECONDS` | 300 | 连接码有效期 |
| `APPROVE_TIMEOUT_SECONDS` | 30 | 等被控端点「允许」的超时 |
| `MAX_FAILED_JOINS` | 10 | 同一 IP 每分钟最多失败次数 |

放到公网建议套 TLS（App 里填 `wss://`）：

```nginx
location /ws {
    proxy_pass http://127.0.0.1:8080;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_read_timeout 600s;
}
```

**推荐做法**：编译时就把地址写死，装好后用户完全不用填。
在 `gradle.properties` 里加一行，重新编译即可：

```properties
relayUrl=wss://你的域名/ws
```

这样 App 里默认就用这个地址，设置页只是「高级覆盖」。
临时换服务器也可以在 App 里手填，会覆盖内置值。

### TURN（可选，强烈建议）

对称型 NAT / 部分移动网络下打洞会失败：

```bash
docker run -d --network=host coturn/coturn \
  -n --log-file=stdout \
  --lt-cred-mech --user=user:pass --realm=example.com \
  --external-ip=<公网IP> --min-port=49152 --max-port=65535
```

App 里填 TURN 地址 `turn:<公网IP>:3478`、用户名、密码。

---

## 四、使用

### 被控端

1. 「开始共享（联网）」或「开始共享（同一 WiFi）」→ 允许录屏。
2. 把屏幕上的连接码发给对方。
3. 对方输入后，这里会弹「有设备请求连接」→ 允许。
4. 要能远程点击：首页「远程操作权限 → 去开启」，打开「遥控 · 远程操作」。
5. 结束：点「停止共享」或通知栏的「停止共享」。

### 控制端

1. 输入连接码（或局域网 IP）→ 连接 → 等对方点允许。
2. 直接在画面上点/滑；顶部工具栏可以返回、回主页、多任务、发文字、静音。

---

## 五、不用服务器（手动配对）

跨网的两台手机互相找不到对方，这是 NAT 决定的，所以「服务器」本质上只是个**见面地点**。
如果你不想搭服务器，可以用手动配对：双方各复制一段码发过去，把 SDP 直接交换掉。

```
被控端                                   控制端
点「不用服务器（手动配对）」
  → 生成邀请码（RM1:...）  ──微信/短信──▶  粘贴邀请码
                                        → 生成应答码（RM1:...）
  ◀────────── 应答码 ──────────────────
粘贴应答码 → 点「连接」
```

- 码里已经包含双方的全部候选地址（非 trickle），压缩后大约 1~2KB。
- 不经过任何服务器，**连码都不经过第三方**。
- 缺点是要来回传两次、手输/粘贴，适合偶尔用一次；日常还是用服务器模式省事。
- 打洞失败（对称型 NAT）时仍然连不上——这种情况下任何 P2P 方案都需要 TURN。

## 六、目录结构

```
pocket-remote/
├── app/src/main/java/com/pocketremote/app/
│   ├── App.kt                     # 全局初始化（WebRTC）
│   ├── MainActivity.kt            # 入口 + 录屏/录音授权
│   ├── data/Settings.kt           # 服务器 / TURN / 画质
│   ├── net/
│   │   ├── Proto.kt               # 信令 & 控制消息格式
│   │   ├── SignalingClient.kt     # WebSocket 信令通道
│   │   ├── LanRelayServer.kt      # 局域网直连用的迷你中转
│   │   └── NetUtils.kt            # 本机 IP / 地址识别
│   ├── rtc/
│   │   ├── WebRtcEngine.kt        # PeerConnection / 采集 / 双数据通道
│   │   ├── AudioCapture.kt        # 抓系统播放的声音
│   │   ├── AudioPlayer.kt         # 控制端播放
│   │   └── RemoteSession.kt       # 会话状态机
│   ├── ctl/RemoteControlService.kt# 无障碍注入
│   ├── service/SharingService.kt  # 屏幕采集前台服务
│   └── ui/                        # Compose 界面
├── server/                        # Node 信令中转 + Dockerfile
└── docker-compose.yml
```

## 七、信令协议

```
被控端 → 中转  {"type":"register"}
中转 → 被控端  {"type":"code","code":"137234","expiresIn":300}
被控端 → 中转  {"type":"refresh"}                     # 主动换码
控制端 → 中转  {"type":"hello","role":"guest","code":"137234"}
中转 → 被控端  {"type":"peer","state":"requesting"}   # 弹窗问你
中转 → 控制端  {"type":"waiting"}
被控端 → 中转  {"type":"approve","accept":true}
双方  ← 中转  {"type":"peer","state":"joined"}        # 码此刻作废
双方  ↔ 中转  {"type":"signal","data":{...}}          # 原样转发 SDP/ICE
中转 → 被控端  {"type":"peer","state":"left"}         # 对方走了，随后发新码
```

控制指令（控制端 → 被控端，走 `ctl` 通道）：

```json
{"t":"pt","p":[[0,0.51,0.33],[1,0.72,0.61]]}   // 当前所有按着的手指：[id, x, y]，空数组=全部抬起
{"t":"key","v":"back|home|recents|notifications"}
{"t":"text","v":"要输入的文字"}
```

手势是**实时**的：控制端每个触摸事件都发一次「当前所有手指」的快照，被控端按快照做增量
（新手指开新 stroke、移动就 `continueStroke` 续接、消失就抬手），按住期间画面连续跟手，
不是等抬手才动。支持最多 10 指同时按（系统上限），手指不动时控制端每 300ms 发一次心跳。

---

## 八、已知限制

- 被控端必须保持「屏幕录制」授权；锁屏后采集会停（系统行为）。
- 声音走的是 AudioPlaybackCapture：**抓不到**通话、DRM 版权内容、以及自己声明不允许被录的 App。
- 需要无障碍权限才能远程点击；不开只能看。
- 手势是系统级模拟触摸，个别游戏 / 银行类 App 会检测无障碍服务或注入事件，可能闪退或提示环境异常。
- 最多 10 指同时按（系统 `GestureDescription` 上限）；跨网延迟仍是 0.3 秒级，动作类游戏依然不现实。
- 断线重连时若对方换了网络、TURN 又没配，可能连不上，需要重新开始共享。
- 连接码 = 控制权。服务端有一次性的码 + 被控端手动确认 + 限流，但仍请只在信任的设备上用。
- 本工程未做账号体系，也没有做屏幕内容加密之外的额外鉴权（WebRTC 本身 DTLS-SRTP 加密）。
