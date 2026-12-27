# 岛际通 · IslandSync

**岛与岛之间，一触即通。**

岛际通是一个跨设备媒体控件同步工具：Android 手机和 Windows PC 在同一局域网内自动发现，把各自正在播放的媒体放进“岛”里同步显示，并支持远程切歌、暂停和继续播放。

> 当前为早期版本，应用版本 `1.0.0`，协议版本 `2.0`。目前只有 Android 和 Windows PC 两端。

---

## 目录结构

```text
IslandSync/
├── Android/                       Android 工程根目录
│   ├── app/                       标准主程序（com.yfjm.islandsync，蓝色图标）
│   ├── vivo/                      vivo 原子岛通信小包（com.example.liveupdatetest，粉色图标）
│   ├── gradle/                    Gradle Wrapper 与版本目录
│   ├── gradlew / gradlew.bat
│   ├── build.gradle.kts
│   ├── settings.gradle.kts
│   └── gradle.properties
├── Windows/                       PC 端
│   ├── pc_music.py                PC 界面入口
│   ├── pc_island.py               PC 协议客户端/组播通信
│   ├── pc_media.py                Windows SMTC 媒体监听
│   ├── pc_pairing.py              PC 配对
│   ├── pc_security.py             PC 安全协议
│   ├── pc_names.py                机型代号名称解析
│   ├── pc_smtc_out.py             SMTC 输出
│   ├── pc_smtc_workers.py         SMTC 工作进程管理
│   ├── smtc_worker.py             SMTC 子进程入口
│   ├── device_models.tsv          机型代号表
│   ├── icon.ico                   PC 图标
│   ├── IslandSyncPC.spec          PyInstaller 配置
│   └── requirements.txt
├── README.md
├── LICENSE                        GPL-3.0
└── .gitignore
```

---

## 特性

- **搜索配对**：在“搜索设备 / 配对”界面发现同网段设备，核对 6 位验证码后加入同一个加密房间
- **加密同步**：配对后所有 `all / del / get / put / ota` 帧使用房间密钥 AES-256-GCM 加密，未配对设备收不到媒体，也不能控制
- **媒体同步**：同步歌名、歌手、播放状态、进度和封面
- **反向控制**：在另一台设备上执行上一首、播放/暂停、下一首
- **多设备**：每台设备只广播自己的媒体岛，显示端只展示、不转发
- **自绘胶囊**：顶部/底部悬浮胶囊，支持滑动切换设备、切换媒体岛
- **系统岛适配**：Android 端使用系统动态岛/流体云/原子岛通知；不同 OEM 的支持程度不同
- **双 UI 风格**：Miuix / Material 两套界面
- **主题系统**：日/夜模式、应用主题包导入、胶囊主题导入、关闭遮罩
- **协议 2.0**：五个业务命令 `all / del / get / put / ota` + 独立的配对发现/验证/房间密钥层

---

## 明确适配名单

以下系统/设备已实测可用：

- **vivo / iQOO：OriginOS 7 国行**（iQOO Neo11 / V2520A，Android 17 / SDK 37）— 需同时安装主包和 vivo 通信组件，并在 vivo 权限管理里将通信组件全部权限打开
- 小米 / 红米 / POCO：HyperOS 3.1+（实测 HyperOS 3 / 4）
- OPPO / 一加：ColorOS 16+（实测 ColorOS 17）

其他 Android 16+ 系统为理论支持，需实测。

---

## Android 使用

要求 Android 8.0+（minSdk 26）。

### 标准主包

1. 安装主包 APK
2. 打开应用，授予需要的权限：
   - 通知使用权（用于读取系统媒体会话）
   - 悬浮窗权限（用于显示自绘胶囊）
   - 通知权限（用于系统岛/前台通知）
   - 本地网络权限（Android 16+ 会单独询问）
3. 建议关闭本应用的电池优化，避免后台被系统清理
4. 在“同步”页确认“通知开关 / 采集开关 / 组播开关”已开启
5. 两台设备都打开“连接”页 →“搜索设备 / 配对”，在列表里选择对方
6. 核对两台设备显示的 6 位验证码，分别点击“确认配对”
7. 打开任意音乐/视频 App 播放媒体，即可看到胶囊

### vivo 原子岛

vivo 使用“主包 + 通信小包”结构：主包保持正常包名和全部业务逻辑；小包只把主包发来的标题/歌手/进度/封面/颜色发成 vivo 可提升的原生通知，并把点击、上一首/暂停/下一首回传给主包。两个 APK 必须使用同一签名证书。

1. 安装 `app-debug.apk`（主包，蓝色图标）
2. 再安装 `vivo-debug.apk`（vivo 通信组件，粉色图标）
3. 打开“岛际通 vivo 通信组件”，进入应用权限设置，把通知、实时更新/原子岛、后台/自启动等 vivo 权限全部打开
4. 小包内的“主题”可独立选择 UI 风格、应用主题、关闭遮罩（Material 风格下还有主题颜色），支持导入应用主题包；不包含胶囊主题
5. 回到主包，在“同步”页确认“vivo 原子岛通信组件”和“vivo 原子岛通信权限”都亮起，通知开关开启
6. 正常配对、同步、播放媒体即可；原子岛由通信小包发布，点击岛及上一首/暂停/下一首都会回到主包执行

---

## Windows PC 使用

要求 Windows 11（依赖系统 SMTC 媒体会话）。

1. 运行构建好的 `岛际通PC.exe`，或直接运行 `python pc_music.py`
2. 与手机连接同一个 Wi-Fi
3. 若 Windows 防火墙弹窗，允许局域网访问
4. 打开“连接”页 →“搜索设备 / 配对”，与手机完成验证码配对
5. 在 PC 上播放媒体，或在“收到的岛”里选择手机媒体进行反向控制

手机和 PC 必须处于同一局域网；如果路由器开启了 AP 隔离、客户端隔离，或设备有多网卡，组播可能无法互通。

---

## 从源码构建

### Android

环境：JDK 17、Android SDK 37、Gradle Wrapper。

```powershell
cd Android
.\gradlew.bat :app:assembleDebug :vivo:assembleDebug
```

APK 输出：

```text
app/build/outputs/apk/debug/app-debug.apk     # 标准主包，com.yfjm.islandsync
vivo/build/outputs/apk/debug/vivo-debug.apk   # vivo 原子岛通信组件，com.example.liveupdatetest
```

当前版本：

- 主包：`applicationId = com.yfjm.islandsync`，`versionCode = 8`，`versionName = "1.0.0"`
- vivo 小包：`applicationId = com.example.liveupdatetest`，`versionCode = 10`，`versionName = "1.0.0"`
- `minSdk = 26`，`targetSdk = 37`

### Windows PC

环境：Windows 11、Python 3.10+。

```powershell
cd Windows
python -m pip install -r requirements.txt
python pc_music.py
```

重新打包 exe：

```powershell
python -m PyInstaller --noconfirm --clean IslandSyncPC.spec
```

输出：

```text
Windows/dist/岛际通PC.exe
```

---

## 协议概览

- 组播地址：`239.255.42.99:55556`（业务帧）
- 配对端口：`55557`（只在搜索配对界面期间开启）
- 配对后房间共享 32 字节 AES-256 密钥；业务帧外层为 `sec:room:<base64(IV+密文+tag)>`
- 每台设备每 2 秒广播一次加密的 `all` 全量快照；结构变化时 200ms 内补发
- 收到别人的 `all` 后整组替换该设备分区；不转发、不修改对方分区
- 大内容（封面）用单播 `get / put` 按需获取，分片重组
- 反向控制用单播 `ota`，执行后立即及约 0.52 秒后各广播一次 `all`
- 在线判定只依赖是否持续收到可解密的 `all`：Android 12 秒、PC 8 秒超时
- 发现包只带设备短 id、显示名、公钥和是否已加入房间；不含媒体标题/封面
- 当前采用房间级共享密钥，不是逐设备身份；同一房间成员可以解密/发送业务帧
- 适合可信局域网/个人设备组；面向陌生用户发布仍需逐设备身份和密钥轮换

> 协议 2.0 不与旧客户端兼容，所有设备需一起更新并重新配对。

---

## 主题与定制

- 设置位置：设置 → 主题
- **应用主题**：页面背景和默认主题色，支持 zip 主题包导入（根目录含 `theme.json` 和可选日/夜图片）
- **胶囊主题**：独立于应用主题的胶囊皮肤，zip 含 `capsule.json`、背景图和四个按钮图；只影响自绘胶囊
- 支持 UI 风格切换（Miuix / Material）、日/夜模式、Material 主题颜色、关闭遮罩
- vivo 通信小包有独立的主题设置（UI 风格、应用主题、关闭遮罩、Material 主题颜色），不包含胶囊主题

---

## 已知限制

- 早期项目，未提供正式签名和自动更新
- 仅支持 Android + Windows PC；不支持 iOS、macOS、Linux、HarmonyOS NEXT 完整发送端
- 依赖局域网组播/广播；AP 隔离、多网卡、防火墙可能阻挡发现
- 配对使用 6 位验证码，没有二维码配对
- 没有单播/TCP 兜底或 BLE 通道
- 当前是房间级共享密钥；没有逐设备身份签名、自动密钥轮换或公网发现
- 发现包明文暴露设备短 id、显示名和公钥（不暴露媒体内容）
- vivo 原生原子岛需要“标准主包 + vivo 通信组件”同时安装，且小包需要在 vivo 权限管理里打开全部权限；仅装主包会退回普通通知或自绘胶囊
- 胶囊主题只作用于自绘胶囊；系统岛外观由系统控制
- 组播会偶发丢包，因此使用 2 秒周期全量快照自愈；极低延迟场景不适合
- PC 端依赖 Windows 11 SMTC；其他 Windows 版本或非 SMTC 播放器可能无法采集

---

## 许可证

本项目采用 [GNU General Public License v3.0](LICENSE) 授权，详见 [LICENSE](LICENSE)。
