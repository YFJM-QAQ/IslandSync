# 岛际通 · IslandSync

<img src="docs/icon-preview.png" alt="岛际通图标" width="128" />

**中文** · [English](README.md)

**岛与岛之间，一触即通。**

岛际通是一个跨设备媒体控件同步工具：Android 手机和 Windows PC 在同一局域网内自动发现，把各自正在播放的媒体放进“岛”里同步显示，并支持远程切歌、暂停和继续播放。

> 当前版本：应用版本 `1.0.end`，协议版本 `2.1`。目前只有 Android 和 Windows PC 两端。

---

## 特性

- **搜索配对**：在“搜索设备 / 配对”界面发现同网段设备，核对 6 位验证码后加入同一个加密房间
- **加密同步**：配对后所有连接使用房间密钥 AES-256-GCM 加密，未配对设备收不到媒体，也不能控制
- **媒体同步**：同步歌名、歌手、播放状态、进度和封面
- **反向控制**：在另一台设备上执行上一首、播放/暂停、下一首
- **多设备**：每台设备只广播自己的媒体岛，显示端只展示；不造成回环
- **自绘胶囊**：顶部/底部悬浮胶囊，支持滑动切换设备、切换媒体岛
- **无障碍保活（可选）**：可在设置页手动开启无障碍保活，只用于提高后台存活率；不读取屏幕内容、不执行手势，也不会操作其它应用
- **系统岛适配**：Android 端尝试使用系统类岛控制套件；不同 OEM 的支持程度不同
- **双 UI 风格**：Miuix / Material 两套界面
- **主题系统**：
  - 日/夜模式
  - “应用主题”：页面背景图/背景色 + 主题色，支持独立主题包导入
  - “胶囊主题”：独立于应用主题的胶囊 JPG 皮肤，支持背景图和四个按钮图导入

---

## 明确适配名单

以下系统/设备已支持：

- **vivo / iQOO：OriginOS 7 **（iQOO Neo11 / V2520A，Android 17 / SDK 37）— 需同时安装主包和 vivo 通信组件，并在 vivo 权限管理里将通信组件全部权限打开
- 小米 / 红米 / POCO：HyperOS 3.0.300+（Redmi K70 Pro / Xiaomi 15 Pro / Redmi K90 Pro : HyperOS 3.0.307 / 4.0.5.0 / 4.0.8.0）
- OPPO / 一加：ColorOS 16+ （OnePlus 12 : ColorOS 17）

其他 Android 16+ 系统为理论支持。

---

## 下载与运行

当前构建产物：

- Android 标准主包 APK：岛际通-1.0.end.apk（`com.yfjm.islandsync`）
- Android vivo 原子岛通信组件：岛际通-vivo通信组件.apk（`com.example.liveupdatetest`，仅负责 vivo promoted 通知）
- Windows PC：岛际通PC.exe

> vivo 使用“主包 + 通信小包”结构：主包保持正常包名和全部业务逻辑；小包只把主包发来的标题/歌手/进度/封面/颜色发成 vivo 可提升的原生通知，并把点击、上一首/暂停/下一首回传给主包。两个 APK 必须使用同一签名证书；先装主包，再装 vivo 通信组件，然后在权限管理里把 vivo 通信组件的全部通知权限打开。主包设置页会显示“vivo 原子岛通信组件 / 通信权限”状态，并可从“打开应用权限设置”跳到小包。小包只用于 vivo 设备， 其他ROM无需安装。

### Android

要求 Android 8.0+（minSdk 26），推荐 Android 16.0+

1. 安装 APK
2. 打开应用，授予需要的权限：
   - 通知使用权（用于读取系统媒体会话）
   - 悬浮窗权限（用于显示自绘胶囊）
   - 通知权限（用于系统岛/前台通知）
   - 本地网络权限（Android 17+ 为“本地网络”；Android 16 及以下使用“附近的设备”权限）
3. 建议关闭本应用的电池优化，避免后台被系统清理
4. 在“同步”页确认“通知开关 / 采集开关 / 组播开关”已开启
5. 两台设备都打开“连接”页 →“搜索设备 / 配对”，在列表里选择对方
6. 核对两台设备显示的 6 位验证码，分别点击“确认配对”
7. 打开任意音乐/视频 App 播放媒体，即可看到胶囊
8. 可选：若系统经常清理后台，在“设置”页 →“权限状态”点击“开启无障碍保活”，再到系统无障碍设置中开启“岛际通无障碍保活”

> 无障碍保活默认关闭且完全可选，不会读取屏幕内容、执行手势或操作其它应用；未开启时不影响正常使用，后台存活由系统调度决定。

### vivo 原子岛

1. 安装主包 `岛际通-1.0.end.apk`
2. 再安装 `岛际通-vivo通信组件.apk`（必须与主包同签名；小包只负责原子岛通信；UI 为通信组件单页，套用与主包一致的 Miuix/Material 皮肤）
3. 打开“岛际通 vivo 通信组件”，进入应用权限设置，把通知、实时更新/原子岛、后台/自启动等 vivo 权限全部打开
4. 小包内的“主题”可独立选择 UI风格、应用主题、关闭遮罩（Material 风格下还有主题颜色），支持导入应用主题包；不包含胶囊主题
5. 回到主包，在“同步”页确认“vivo 原子岛通信组件”和“vivo 原子岛通信权限”都亮起，通知开关开启
6. 正常配对、同步、播放媒体即可；原子岛由通信小包发布，点击岛及上一首/暂停/下一首都会回到主包执行

### Windows PC

要求 Windows 11（依赖系统 SMTC 媒体会话）。

1. 直接运行 `岛际通PC.exe`
2. 与手机连接同一个 Wi-Fi
3. 若 Windows 防火墙弹窗，允许局域网访问
4. 打开“连接”页 →“搜索设备 / 配对”，与手机完成验证码配对
5. 在 PC 上播放媒体，或在“收到的岛”里选择手机媒体进行反向控制
6. 可选：打开“设置”页 →“桌面歌词” → 开启“屏幕歌词”，桌面上会置顶显示当前歌词和下一句，同时下方自动展开歌词设置（关闭“屏幕歌词”时下面收起）：锁定、跟随主题色、背景透明、字号、描边、不透明度、颜色等。默认跟随当前歌曲封面的主题色（和手机端同一套取色算法），关掉“跟随主题色”后可自定义当前/下一行颜色。未锁定时左键拖动位置、滚轮调字号；锁定后不可拖动/不可调字号，鼠标点击可穿透到桌面

手机和 PC 必须处于同一局域网；如果路由器开启了 AP 隔离、客户端隔离，或设备有多网卡，组播可能无法互通。

---

## 协议概览

完整规范见 [docs/PROTOCOL.md](docs/PROTOCOL.md)。

- 组播地址：`239.255.42.99:55556`（业务帧）
- 配对端口：`55557`（只在搜索配对界面期间开启）
- 配对后房间共享 32 字节 AES-256 密钥；业务帧外层为 `sec:room:<base64(IV+密文+tag)>`
- 每台设备每 2 秒广播一次加密的 `all` 全量快照；结构变化时 200ms 内补发
- 收到别人的 `all` 后整组替换该设备分区；不转发、不修改对方分区
- 大内容（封面）用单播 `get / put` 按需获取，分片重组
- 反向控制用单播 `ota`，执行后立即及约 0.52 秒后各广播一次 `all`
- 协议 2.1：连续 4 秒收不到某个对端的组播 `all` 时，自动切换单播 `want_latest` 兜底；单播 `all` 带 ACK 和有限重发。对端只有声明 `proto ≥ 21` 才启用
- 协议 2.1：`ota` 带 `reqId`，执行端 30 秒内去重，ACK 丢失时重发同一 `reqId`，避免 `next`/`toggle` 重复执行
- 协议 2.1：媒体 `content` 增加 `pos`（毫秒位置）和 `posAt`（采样时刻 Unix 毫秒）；各端按 `pos + (nowMs - posAt)` 在本地推算当前进度并驱动进度条，`progress` 整数百分比保留给旧客户端
- 在线判定只依赖是否持续收到可解密的 `all`：Android 12 秒、PC 12 秒超时
- 发现包只带设备短 id、显示名、公钥和是否已加入房间；不含媒体标题/封面
- 当前采用房间级共享密钥，不是逐设备身份；同一房间成员可以解密/发送业务帧
- 适合可信局域网/个人设备组；面向陌生用户发布仍需逐设备身份和密钥轮换

> 协议 2.1 在 2.0 基础上向后兼容：新增可选字段与 `want_latest` / `ack` 命令，兜底和可靠控制只在双方声明 `proto ≥ 21` 时启用。要解决 ColorOS 17 的组播丢包，发送端与接收端都需要升级到支持 2.1 的版本。

---

## 主题与定制

### 应用主题

页面背景和默认主题色。

- 规范：[docs/THEME_PACK.md](docs/THEME_PACK.md)
- 设置位置：设置 → 主题 → 应用主题
- 应用主题是一个 zip，根目录含 `theme.json` 和可选日/夜 JPG
- 下拉列表最后一项“导入应用主题”

### 胶囊主题

独立于应用主题的胶囊皮肤。

- 规范：[docs/CAPSULE_THEME.md](docs/CAPSULE_THEME.md)
- 设置位置：设置 → 主题 → 胶囊主题（位于“应用主题”下方）
- 胶囊主题 zip 含 `capsule.json`、背景 JPG 和四个按钮 JPG（上一首/播放/暂停/下一首）
- 只影响自绘胶囊；不影响系统岛、vivo 原生岛和通知栏
- 下拉列表最后一项“导入胶囊主题”

---

## 从源码构建

### Android

环境：JDK 17、Android SDK 37、Gradle Wrapper。

```powershell
cd E:\Codes\IslandSync
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :vivo:assembleDebug
```

APK 输出：

```text
app/build/outputs/apk/release/app-release.apk     # 标准主包，com.yfjm.islandsync
vivo/build/outputs/apk/release/vivo-release.apk   # vivo 原子岛通信组件，com.example.liveupdatetest
```

打包完成后把 APK/PC exe 复制到 `out/`。

当前 `app/build.gradle.kts`：

- `applicationId = com.yfjm.islandsync`
- `versionCode = 15`
- `versionName = "1.0.end"`
- `minSdk = 26`，`targetSdk = 37`

### PC 端

环境：Windows 11、Python 3.10+（当前项目使用 `.venv`）。

```powershell
cd E:\Codes\IslandSync
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe pc_music.py
```

重新打包 exe：

```powershell
.\.venv\Scripts\python.exe -m PyInstaller --noconfirm --clean IslandSyncPC.spec
```

输出：

```text
岛际通PC.exe
```

---

## 目录结构

```text
IslandSync/
├── Android/                               Android 工程根目录
│   ├── app/                               标准主程序（com.yfjm.islandsync，蓝色图标）
│   │   ├── build.gradle.kts
│   │   ├── .gitignore
│   │   └── src/
│   │       └── main/
│   │           ├── AndroidManifest.xml
│   │           ├── assets/                默认主题与 device_models.tsv
│   │           ├── java/com/yfjm/islandsync/
│   │           │   ├── MainActivity.kt
│   │           │   ├── SyncHub.kt
│   │           │   ├── collect/           媒体采集
│   │           │   ├── core/              协议、对象存储、媒体内容模型
│   │           │   ├── net/               UDP 组播链路
│   │           │   ├── sec/               配对与加密
│   │           │   ├── service/           前台服务、通知监听、动作接收、无障碍保活
│   │           │   ├── ui/                首页、主题、胶囊悬浮窗、岛通知
│   │           │   └── vivo/              主包侧 vivo 小包桥接
│   │           ├── keepRules/
│   │           └── res/                   图标、Manifest 资源、XML 配置
│   ├── vivo/                              vivo 原子岛通信小包（com.example.liveupdatetest，粉色图标）
│   │   ├── build.gradle.kts
│   │   └── src/main/
│   │       ├── AndroidManifest.xml
│   │       ├── assets/themes/default/     小包默认主题
│   │       ├── java/com/yfjm/islandsync/
│   │       │   ├── ui/                    复用的主题系统（不再包含胶囊主题）
│   │       │   └── vivo/                  通信宿主、通知构建、状态 Provider、单页 UI
│   │       └── res/                       粉色启动图标等资源
│   ├── gradle/                            Gradle Wrapper 与 libs.versions.toml
│   ├── gradlew
│   ├── gradlew.bat
│   ├── build.gradle.kts
│   ├── settings.gradle.kts
│   └── gradle.properties
├── Windows/                               Windows PC 端
│   ├── pc_music.py                        PC 界面入口
│   ├── pc_island.py                       PC 协议客户端 / 组播通信
│   ├── pc_media.py                        Windows SMTC 媒体监听
│   ├── pc_pairing.py                      PC 配对
│   ├── pc_security.py                     PC 安全协议
│   ├── pc_names.py                        机型代号名称解析
│   ├── pc_smtc_out.py                     SMTC 输出
│   ├── pc_smtc_workers.py                 SMTC 工作进程管理
│   ├── smtc_worker.py                     SMTC 子进程入口
│   ├── device_models.tsv                  机型代号表
│   ├── icon.ico                           PC 图标
│   ├── IslandSyncPC.spec                  PyInstaller 配置
│   └── requirements.txt                   PC Python 依赖
├── README.md                              英文说明
├── readme_cn.md                           中文说明
├── LICENSE                                GPL-3.0
└── .gitignore
```

Android 主程序主要模块（`Android/app/src/main/java/com/yfjm/islandsync/`）：

- `core/`：协议、对象存储、媒体内容模型
- `collect/`：Android 媒体采集
- `service/`：组播服务、通知监听、无障碍保活
- `net/`：UDP 组播链路
- `ui/`：首页、主题、胶囊悬浮窗、预览
- `vivo/`：主包侧 vivo 小包桥接

---

## 已知限制

- 仅支持 Android + Windows PC；不支持 iOS、macOS、Linux、HarmonyOS NEXT 
- 依赖局域网组播/广播；AP 隔离、多网卡、防火墙可能阻挡发现
- 配对使用 6 位验证码，没有二维码配对
- 没有单播/TCP 兜底或 BLE 通道
- 当前是房间级共享密钥；没有逐设备身份签名、自动密钥轮换或公网发现
- 发现包明文暴露设备短 id、显示名和公钥（不暴露媒体内容）
- vivo 原生原子岛需要“标准主包 + vivo 通信组件”同时安装：通信组件用白名单包名 `com.example.liveupdatetest` 发 `ProgressStyle` + `requestPromotedOngoing` 通知，主包负责全部业务；用户在 vivo 权限管理里把通信组件全部权限打开后才会提升为原子岛。主包单独使用时不走 vivo 原生岛，退回普通通知
- 胶囊主题只作用于自绘胶囊；系统岛外观由系统控制
- 组播会偶发丢包，因此使用 2 秒周期全量快照自愈；极低延迟场景不适合
- PC 端依赖 Windows 11 SMTC；其他 Windows 版本或非 SMTC 播放器可能无法采集
- 无障碍保活为可选功能，需由用户在系统无障碍设置中手动开启；未开启时后台存活由系统调度决定

---

## 相关文档

- [协议规范 2.1](docs/PROTOCOL.md)
- [应用主题 API](docs/THEME_PACK.md)
- [胶囊主题 API](docs/CAPSULE_THEME.md)

---

## 许可证

本项目采用 [GNU General Public License v3.0](LICENSE) 授权，详见 [LICENSE](LICENSE)。
