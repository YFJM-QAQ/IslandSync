# vivo OriginOS 白名单包名探针

这个独立 APK 故意使用 vivo `liveupdate_whitelist_pkgs` 里已有的测试包名：

```text
applicationId = com.example.liveupdatetest
```

目的只有一个：验证 **OriginOS 7 国行是否只按包名放行原子岛**。它不包含岛际通正式功能，也不应与正式版一起分发。

## 构造

- `minSdk = 36`，`compileSdk / targetSdk = 37`
- 带 `POST_NOTIFICATIONS`、`POST_PROMOTED_NOTIFICATIONS`
- 点击后发送一条：
  - `Notification.ProgressStyle`
  - `setRequestPromotedOngoing(true)`（反射）
  - `FLAG_PROMOTED_ONGOING (0x40000)`（反射置位）
  - `android.requestPromotedOngoing`
  - vivo SuperX `notification.superx.*` extras
- 界面会显示 `canPostPromotedNotifications()` 与当前包名

## 构建

```powershell
$env:JAVA_HOME='D:\Java\jdk-17'
$env:ANDROID_HOME='D:\Android\Sdk'
$env:ANDROID_SDK_ROOT='D:\Android\Sdk'
$env:GRADLE_USER_HOME='D:\Android\gradle-home'
& 'E:\Codes\IslandSync\gradlew.bat' -p E:\Codes\IslandSync\vivo-probe :app:assembleDebug --console=plain
```

产物：`vivo-probe\app\build\outputs\apk\debug\app-debug.apk`

## 在 vivo 上测试

```powershell
adb install -r vivo-probe\app\build\outputs\apk\debug\app-debug.apk
adb shell pm grant com.example.liveupdatetest android.permission.POST_NOTIFICATIONS
adb shell cmd appops set com.example.liveupdatetest POST_PROMOTED_NOTIFICATIONS allow
adb shell am start -n com.example.liveupdatetest/.MainActivity
```

点“发送测试通知（Live Update / 原子岛）”，然后抓：

```powershell
adb shell dumpsys notification --noredact | Out-File -Encoding UTF8 notif_probe.txt
adb shell settings get secure island_state_json
adb shell settings get secure liveupdate_whitelist_pkgs
adb logcat -d -s VivoProbe
```

观察：

1. 顶部是否出现原子岛（或原子通知卡片）
2. `dumpsys notification` 里 `com.example.liveupdatetest` 的通知 flags 是否保留 `PROMOTED_ONGOING`
3. `island_state_json` 是否出现 `com.example.liveupdatetest`

如果包名放行成功，才能继续考虑“把正式包换成白名单包名”的可行性；如果仍被系统拒绝，说明 whitelist 不是唯一条件（可能还校验签名/UID/合作方证书），国行正式版只能走自绘胶囊。
