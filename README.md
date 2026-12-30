# IslandSync

<img src="docs/icon-preview.png" alt="IslandSync icon" width="128" />

**English** · [中文说明](readme_cn.md) · [Gitee 中文镜像](https://gitee.com/yfjm_qaq/island-sync)

> **中文用户：** 完整中文说明请看 [readme_cn.md](readme_cn.md)，下载、安装和快速开始也都在里面。  
> Chinese users: see the full [Chinese guide](readme_cn.md) for downloads, installation, and quick start.

**Island to island, connected in a tap.**

IslandSync is a cross-device media control synchronization tool: Android phones and Windows PCs automatically discover each other on the same local network, place the media currently playing on each device into an "island" for synchronized display, and support remote previous-track, pause, and resume playback.

> Current version: app version `1.0.end`, protocol version `2.1`. Currently only Android and Windows PC are supported.

---

## Features

- **Search and pairing**: discover devices on the same subnet from the "Search devices / Pair" screen, verify the 6-digit code, and join the same encrypted room
- **Encrypted sync**: after pairing, all connections are encrypted with AES-256-GCM using the room key; unpaired devices cannot receive media or send controls
- **Media sync**: synchronize title, artist, playback state, progress, and cover
- **Remote control**: previous, play/pause, and next on another device
- **Multiple devices**: each device broadcasts only its own media island; display devices only show it, without loops
- **Self-drawn capsule**: floating capsule at the top/bottom, supporting swipe gestures to switch devices and media islands
- **Accessibility keep-alive (optional)**: manually enable accessibility keep-alive in the Settings page to improve background survival only; it does not read screen content, perform gestures, or operate other apps
- **System island adaptation**: Android attempts to use system island control suites; support varies by OEM
- **Two UI styles**: Miuix / Material
- **Theme system**:
  - Light/dark mode
  - "App theme": page background image/color + accent color, supports importing independent theme packs
  - "Capsule theme": capsule JPG skin independent of the app theme, supports importing a background image and four button images

---

## Verified Devices

The following systems/devices are supported:

- **vivo / iQOO: OriginOS 7** (iQOO Neo11 / V2520A, Android 17 / SDK 37) — install both the main app and the vivo communication companion, and grant all permissions to the companion in vivo permission management
- Xiaomi / Redmi / POCO: HyperOS 3.0.300+ （Redmi K70 Pro / Xiaomi 15 Pro / Redmi K90 Pro : HyperOS 3.0.307 / 4.0.5.0 / 4.0.8.0）
- OPPO / OnePlus: ColorOS 16+ (OnePlus 12 : ColorOS 17）

Other Android 16+ systems are theoretically supported.

---

## Download and Run

Current builds:

- Android standard main APK: `IslandSync-1.0.end.apk` (`com.yfjm.islandsync`)
- Android vivo atomic island companion: `IslandSync-vivo-companion.apk` (`com.example.liveupdatetest`, only handles vivo promoted notifications)
- Windows PC: `IslandSyncPC.exe`

> vivo uses a "main app + communication companion" architecture: the main app keeps its normal package name and all business logic; the companion only turns the title / artist / progress / cover / color sent by the main app into a vivo-promotable native notification, and relays taps, previous/pause/next back to the main app. Both APKs must use the same signing certificate; install the main app first, then install the vivo communication companion, and open all notification permissions for the companion in permission management. The main app's settings page shows the "vivo atomic island communication companion / communication permission" status and can jump to the companion from "Open app permission settings". The companion is only for vivo devices; other ROMs do not need it.

### Android

Requires Android 8.0+ (minSdk 26); Android 16.0+ recommended.

1. Install the APK
2. Open the app and grant the required permissions:
   - Notification access (to read system media sessions)
   - Overlay permission (to display the self-drawn capsule)
   - Notification permission (for system island/foreground notifications)
   - Local network permission ("Local network" on Android 17+; "Nearby devices" on Android 16 and below)
3. It is recommended to disable battery optimization for this app so it is not killed in the background
4. On the "Sync" page, confirm that "Notification switch / Collection switch / Multicast switch" are enabled
5. On both devices, open "Connect" → "Search devices / Pair" and select each other from the list
6. Verify the 6-digit code shown on both devices and tap "Confirm pairing" on each
7. Play media in any music/video app and the capsule will appear
8. Optional: if the system frequently kills background apps, open Settings → Permission status and tap "开启无障碍保活", then enable "岛际通无障碍保活" in the system accessibility settings

> Accessibility keep-alive is off by default and fully optional. It does not read screen content, perform gestures, or operate other apps; the app works normally without it, and background survival is controlled by the system scheduler.

### vivo Atomic Island

1. Install the main app `IslandSync-1.0.end.apk`
2. Then install `IslandSync-vivo-companion.apk` (must be signed with the same certificate as the main app; the companion only handles atomic island communication; its UI is a single communication page using the same Miuix/Material skin as the main app)
3. Open "IslandSync vivo companion" and go to app permission settings; enable all vivo permissions including notifications, live updates/atomic island, background activity and autostart
4. The companion's "Theme" can independently select UI style, app theme, and turn off masks (Material style also has theme color); it supports importing app theme packs, but does not include capsule themes
5. Return to the main app and confirm on the "Sync" page that "vivo atomic island communication companion" and "vivo atomic island communication permission" are lit up, and the notification switch is on
6. Pair, sync, and play media normally; the atomic island is published by the communication companion, and tapping the island or previous/pause/next is executed by the main app

### Windows PC

Requires Windows 11 (relies on system SMTC media sessions).

1. Run `IslandSyncPC.exe` directly
2. Connect to the same Wi-Fi as the phone
3. If Windows Firewall prompts, allow local network access
4. Open "Connect" → "Search devices / Pair" and complete pairing with the phone using the verification code
5. Play media on the PC, or select the phone's media under "Received islands" to control it remotely
6. Optional: open "Settings" → "Desktop lyrics" and enable "On-screen lyrics" to show the current and next lyric lines always on top; the lyric settings then expand below automatically (and collapse when "On-screen lyrics" is turned off), including lock, follow-theme-color, transparent background, font size, stroke, opacity, and colors. By default the current line follows the current song's cover-derived theme color (same color extraction as the Android side); turn off "Follow theme color" to set custom current/next line colors. When unlocked, drag with the left mouse button and use the wheel to change font size; when locked, dragging and wheel font changes are disabled and mouse clicks pass through to the desktop

The phone and PC must be on the same LAN. If the router has AP isolation or client isolation enabled, or a device has multiple network interfaces, multicast may not reach other devices.

---

## Protocol Overview

See [docs/PROTOCOL.md](docs/PROTOCOL.md) for the full specification.

- Multicast address: `239.255.42.99:55556` (business frames)
- Pairing port: `55557` (open only while the search and pairing screen is open)
- After pairing, the room shares a 32-byte AES-256 key; business frames are wrapped as `sec:room:<base64(IV+ciphertext+tag)>`
- Each device broadcasts an encrypted `all` full snapshot every 2 seconds; a follow-up broadcast is sent within 200 ms when the structure changes
- After receiving another device's `all`, replace that device's partition as a whole; do not forward or modify other devices' partitions
- Large content (covers) is fetched on demand with unicast `get / put`, split into fragments and reassembled
- Remote control uses unicast `ota`; immediately after execution and again after about 0.52 seconds, an `all` is broadcast
- Protocol 2.1: when a peer's multicast `all` is missing for 4 seconds in a row, the receiver automatically falls back to unicast `want_latest`; unicast `all` carries `ackReq` with ACK and bounded retries. Enabled only when the peer advertises `proto ≥ 21`
- Protocol 2.1: `ota` carries a `reqId`; the executor deduplicates requests for 30 seconds and retries the same `reqId` when an ACK is lost, preventing duplicate `next`/`toggle` actions
- Protocol 2.1: media `content` adds `pos` (position in ms) and `posAt` (sampling time in Unix ms); each client extrapolates the current progress locally with `pos + (nowMs - posAt)` to drive progress bars, while the integer `progress` percentage remains for older clients
- Online detection depends only on continuing to receive decryptable `all` frames: 12 seconds timeout on Android and 12 seconds on PC
- Discovery packets contain only the device short ID, display name, public key, and whether it has joined a room; no media title or cover
- A room-level shared key is used, not per-device identity; members of the same room can decrypt and send business frames
- Suitable for trusted LANs and personal device groups; publishing to strangers still requires per-device identity and key rotation

> Protocol 2.1 is backward-compatible with the 2.0 base: it adds optional fields plus `want_latest` / `ack` commands, and fallback/reliable control is enabled only when both peers advertise `proto ≥ 21`. To fix ColorOS 17 multicast loss, both senders and receivers need to be updated to a 2.1-capable version.

---

## Themes and Customization

### App Theme

Page background and default theme color.

- Specification: [docs/THEME_PACK.md](docs/THEME_PACK.md)
- Location: Settings → Theme → App theme
- An app theme is a zip with `theme.json` and optional day/night JPGs at its root
- The last item in the dropdown is "Import app theme"

### Capsule Theme

A capsule skin independent of the app theme.

- Specification: [docs/CAPSULE_THEME.md](docs/CAPSULE_THEME.md)
- Location: Settings → Theme → Capsule theme (below "App theme")
- A capsule theme zip contains `capsule.json`, a background JPG, and four button JPGs (previous/play/pause/next)
- Affects only the self-drawn capsule; does not affect system islands, the vivo native island, or the notification shade
- The last item in the dropdown is "Import capsule theme"

---

## Building from Source

### Android

Requirements: JDK 17, Android SDK 37, Gradle Wrapper.

```powershell
cd E:\Codes\IslandSync
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :vivo:assembleDebug
```

APK outputs:

```text
app/build/outputs/apk/release/app-release.apk     # Standard main app, com.yfjm.islandsync
vivo/build/outputs/apk/release/vivo-release.apk   # vivo atomic island communication companion, com.example.liveupdatetest
```

After packaging, copy the APK/PC exe to `out/`.

Current `app/build.gradle.kts`:

- `applicationId = com.yfjm.islandsync`
- `versionCode = 15`
- `versionName = "1.0.end"`
- `minSdk = 26`, `targetSdk = 37`

### PC Client

Requirements: Windows 11, Python 3.10+ (the project currently uses `.venv`).

```powershell
cd E:\Codes\IslandSync
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe pc_music.py
```

Rebuild the exe:

```powershell
.\.venv\Scripts\python.exe -m PyInstaller --noconfirm --clean IslandSyncPC.spec
```

Output:

```text
岛际通PC.exe
```

---

## Directory Structure

```text
IslandSync/
├── Android/                               Android project root
│   ├── app/                               Standard main app (com.yfjm.islandsync, blue icon)
│   │   ├── build.gradle.kts
│   │   ├── .gitignore
│   │   └── src/
│   │       └── main/
│   │           ├── AndroidManifest.xml
│   │           ├── assets/                Default theme and device_models.tsv
│   │           ├── java/com/yfjm/islandsync/
│   │           │   ├── MainActivity.kt
│   │           │   ├── SyncHub.kt
│   │           │   ├── collect/           Media collection
│   │           │   ├── core/              Protocol, object store, media content model
│   │           │   ├── net/               UDP multicast link
│   │           │   ├── sec/               Pairing and encryption
│   │           │   ├── service/           Foreground service, notification listener, action receivers, accessibility keep-alive
│   │           │   ├── ui/                Home, themes, capsule overlay, island notifications
│   │           │   └── vivo/              vivo companion bridge on the main-app side
│   │           ├── keepRules/
│   │           └── res/                   Icons, Manifest resources, XML config
│   ├── vivo/                              vivo atomic island communication companion (com.example.liveupdatetest, pink icon)
│   │   ├── build.gradle.kts
│   │   └── src/main/
│   │       ├── AndroidManifest.xml
│   │       ├── assets/themes/default/     Default companion theme
│   │       ├── java/com/yfjm/islandsync/
│   │       │   ├── ui/                    Reused theme system (no capsule themes)
│   │       │   └── vivo/                  Communication host, notification builder, status provider, single-page UI
│   │       └── res/                       Pink launcher icon and other resources
│   ├── gradle/                            Gradle Wrapper and libs.versions.toml
│   ├── gradlew
│   ├── gradlew.bat
│   ├── build.gradle.kts
│   ├── settings.gradle.kts
│   └── gradle.properties
├── Windows/                               Windows PC client
│   ├── pc_music.py                        PC UI entry point
│   ├── pc_island.py                       PC protocol client / multicast communication
│   ├── pc_media.py                        Windows SMTC media listener
│   ├── pc_pairing.py                      PC pairing
│   ├── pc_security.py                     PC security protocol
│   ├── pc_names.py                        Device model name resolution
│   ├── pc_smtc_out.py                     SMTC output
│   ├── pc_smtc_workers.py                 SMTC worker process management
│   ├── smtc_worker.py                     SMTC child-process entry
│   ├── device_models.tsv                  Device model code table
│   ├── icon.ico                           PC icon
│   ├── IslandSyncPC.spec                  PyInstaller configuration
│   └── requirements.txt                   PC Python dependencies
├── README.md                              English guide
├── readme_cn.md                           Chinese guide
├── LICENSE                                GPL-3.0
└── .gitignore
```

Main modules of the Android main app (`Android/app/src/main/java/com/yfjm/islandsync/`):

- `core/`: protocol, object store, media content model
- `collect/`: Android media collection
- `service/`: multicast service, notification listener, accessibility keep-alive
- `net/`: UDP multicast link
- `ui/`: home, themes, capsule overlay, preview
- `vivo/`: vivo companion bridge on the main-app side

---

## Known Limitations

- Only Android + Windows PC are supported; iOS, macOS, Linux, and HarmonyOS NEXT are not supported
- Relies on LAN multicast/broadcast; AP isolation, multiple network interfaces, or firewalls may block discovery
- Pairing uses a 6-digit verification code; there is no QR-code pairing
- No unicast/TCP fallback or BLE channel
- Currently uses a room-level shared key; no per-device identity signing, automatic key rotation, or public-network discovery
- Discovery packets expose the device short ID, display name, and public key in plaintext (media content is not exposed)
- The vivo native atomic island requires both the "standard main app + vivo communication companion" to be installed: the companion sends `ProgressStyle` + `requestPromotedOngoing` notifications using the whitelisted package name `com.example.liveupdatetest`, while the main app handles all business logic; the user must grant all permissions to the companion in vivo permission management before it is promoted to an atomic island. When only the main app is used, it does not use the vivo native island and falls back to normal notifications
- Capsule themes only affect the self-drawn capsule; system island appearance is controlled by the system
- Multicast may occasionally drop packets, so a full snapshot is broadcast every 2 seconds for self-healing; not suitable for extremely low-latency scenarios
- The PC client relies on Windows 11 SMTC; other Windows versions or non-SMTC players may not be captured
- Accessibility keep-alive is an optional feature that must be manually enabled by the user in the system accessibility settings; without it, background survival depends on the system scheduler

---

## Related Documents

- [Protocol Specification 2.1](docs/PROTOCOL.md)
- [App Theme API](docs/THEME_PACK.md)
- [Capsule Theme API](docs/CAPSULE_THEME.md)

---

## License

This project is licensed under the [GNU General Public License v3.0](LICENSE). See [LICENSE](LICENSE) for details.
