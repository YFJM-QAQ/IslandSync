# 岛际通（IslandSync）命令规范 **2.0**

> 面向同事 / 二次开发者的可读版。看完这一篇就能实现一个兼容客户端。
>
> 一句话总览：**每台设备只广播自己收集到的岛；收到别人的岛只显示、不转发。**
>
> 协议只包含五个业务命令：`all`、`del`、`get`、`put`、`ota`。  
> 在线判定、状态同步全部依靠 `all` 周期快照，没有独立的连接层命令。
>
> **2.0 新增安全层**：普通业务帧必须用房间密钥 AES-256-GCM 加密；设备在“搜索设备 / 配对”界面通过 ECDH + 6 位验证码配对，配对后共享房间密钥。未配对设备不发送媒体数据，也不接受业务帧。

---

## 0. 2.0 安全层

### 0.1 普通链路

- 传输端口：`55556`（组播 / 单播不变）
- 业务 JSON 明文只存在于加密层内部
- UDP 报文格式：

```text
sec:room:<base64(12 字节 IV + AES-256-GCM 密文 + 16 字节 tag)>
```

- 加密密钥：房间共享密钥（32 字节 AES 密钥）
- `all`、`del`、`get`、`put`、`ota` 全部使用同一房间密钥加密
- 未配对设备没有房间密钥：不发送 `all`，收到的 `sec:room:` 帧直接丢弃
- 明文业务帧一律丢弃
- 每台设备仍只在 `all` 中以明文形式出现在加密层内部，外层抓包只能看到密文和长度

### 0.2 配对发现

配对使用独立 UDP 端口 **55557**，只有在用户打开“搜索设备 / 配对”窗口期间才开启。

- 发现包只包含：设备短 id、显示名、公钥、是否已在房间中
- 不包含媒体标题、歌手、封面、通知
- 发送频率：搜索窗口打开期间每秒一次
- 配对窗口关闭后，不再发送发现包

消息流程：

```text
offer       广播  发现设备（仅短 id + 公钥 + hasRoom）
pair_req    单播  发起配对，携带 sid、公钥、initNonce
pair_ack    单播  回应配对，携带 sid、公钥、respNonce、hasRoom
pair_confirm 单播 双方确认验证码（HMAC(pairKey, "confirm|sid")）
pair_grant  单播  用 pairKey 加密下发 roomKey
pair_ok     单播  接收方确认已保存 roomKey
```

密钥协商：

- 设备身份：EC P-256 密钥对（首次运行生成并保存）
- 双方用 ECDH 得到共享密钥
- `pairKey = HMAC-SHA256` 组合 `shared + initNonce + respNonce + "islandsync/2.0/pair"`
- 验证码：`SHA-256(pairKey + "sas")` 前 4 字节取模 1,000,000，显示为 6 位数字
- 用户必须在两台设备上看到同一个验证码并分别点击“确认配对”
- 确认后由已有房间的一方（双方都没有则发起方创建）用 `pairKey` 加密下发新房间密钥
- 双方保存 peer 公钥和 roomKey；之后正常 `all` 使用房间密钥

### 0.3 信任边界

- 这是**房间级共享密钥**模型：同一房间的成员可以解密/发送业务帧
- 验证码只用于配对时防中间人；正常帧依靠房间密钥认证
- 没有二维码/账户/逐设备签名；不适合公开陌生人网络
- 房间密钥丢失/泄露需要重新配对；当前没有自动轮换
- 发现包明文暴露设备名、短 id 和公钥，但不暴露媒体内容
- 适合可信局域网 / 个人设备组；如果面向陌生用户发布，仍需逐设备身份和密钥轮换

---

## 1. 三个基本概念

| 概念 | 是什么 | 例子 |
|---|---|---|
| **model** | 设备标识 = `机型-4位短码`，安装时生成并永久保存 | `2410DPN6CC-7f3a` |
| **eid** | 事件 id = 4 位十六进制，一个岛从生到死**永不改变** | `a1b2` |
| **岛 id** | `model + ":" + eid`，**报文里不传**，由信封拼出来 | `2410DPN6CC-7f3a:a1b2` |

**分区（partition）**：以 `model` 为键的一组岛。

---

## 2. 两条铁律

```text
① 每个分区只有一个写者 —— 就是产生它的那台设备
② 报文里的 model 永远是"我自己"（get/put/ota 除外，它们是点对点请求）
```

推论：

- 不会出现"两个设备同时改同一个岛" → **不需要冲突解决算法**
- 收到别人的岛只显示，**绝不转发** → 不会形成环路
- 同型号两台设备靠 `-7f3a` 短码区分，互不干扰

---

## 3. 报文信封（所有命令共用）

```json
{ "cmd": "all", "model": "2410DPN6CC-7f3a", "ver": 18,
  "name": "Xiaomi 15 Pro",
  "payload": { } }
```

| 字段 | 类型 | 谁用 | 说明 |
|---|---|---|---|
| `cmd` | string | 全部 | `all` `del` `get` `put` `ota` |
| `model` | string | 全部 | 分区键（`get/put/ota` 里是目标设备） |
| `name` | string | `all` `del` | **可选**：发送方设备的显示名（`ro.product.marketname`），展示端优先用它 |
| `eid` | string | `del` `get` `put` · `ota`(可选) | 事件 id |
| `ver` | int64 | `all` `del` | 该 model 内单调递增，用于判新旧 |
| `payload` | object | 按命令 | 可变内容 |

事件条目内部的 `type` / `created` 只属于 `all` 的 `events[]`，不属于信封。

**没有** `v`（版本号）、`ts`（时间戳）、`sid` 字段。

---

## 4. 命令总表

| 命令 | 走哪条通道 | 作用 | 带 ver |
|---|---|---|---|
| `all` | **组播** | 全量基线 | ✓ |
| `del` | **组播** | 单个岛删除 | ✓ |
| `get` | **单播** | 索取大内容 | ✕ |
| `put` | **单播** | 回送大内容 | ✕ |
| `ota` | **单播** | 反向控制 | ✕ |

**通道分工**

```text
组播（239.255.42.99:55556）  全量快照、可丢、靠 2s 周期自愈
单播（对方 IP:55556）        点对点、要可靠、按需触发
```

---

## 5. 逐命令规范

### 5.1 `all` —— 全量基线（**每 2 秒**）

```json
{ "cmd":"all", "model":"2410DPN6CC-7f3a", "ver":17, "name":"Xiaomi 15 Pro",
  "payload": { "events": [
      { "eid":"a1b2", "type":"media", "created":1796597100000,
        "content":{ "title":"为了你唱下去", "artist":"周杰伦", "progress":42,
                    "playing":true, "pos":0, "dur":215000 } },
      { "eid":"c3d4", "type":"notify", "created":1796597200000,
        "content":{ "title":"微信" } }
  ]}}
```

| 规则 | 内容 |
|---|---|
| payload 字段 | **只允许** `events`（+ 分页时的 `page`） |
| `events` | 数组，最多 16 条；**空数组 = 我这个分区全没了** |
| 每条必填 | `eid` `type` `created` |
| 每条可选 | `content` |
| 分页 | 接收端支持 `page:{idx,total}`（≤8 页）；**当前发送端不再分页**（16 条以内一帧发完） |
| 周期 | **2 秒**；另外结构变化（建/删岛）时 200ms 内补一轮，ota 后连发两轮 |

**收到后怎么做**：收齐全部页 → **整组替换**这个 `model` 的岛（列表里没有的就算删了）。5 秒收不齐 → 丢弃本轮，等下一次（2 秒后就到）。

**内容（content）**：`media` 为 `{title, artist, progress, playing, pos, dur}`；`progress` 是整数百分比（发送端算好，接收端直接用）；`pos` 目前恒 0，`dur` 为时长毫秒。

---

### 5.2 `del` —— 单个岛删除

```json
{ "cmd":"del", "model":"2410DPN6CC-7f3a", "eid":"a1b2", "ver":19 }
```

| 规则 | 内容 |
|---|---|
| payload | **必须省略或为空对象** |
| 本地没有 | 静默忽略（幂等） |
| 发送端副作用 | 该 `eid` 永久作废，**不能再复用** |

---

### 5.3 `get` —— 索取大内容

```json
{ "cmd":"get", "model":"2410DPN6CC-7f3a", "eid":"a1b2",
  "payload": { "parts": ["cover"] } }
```

| 规则 | 内容 |
|---|---|
| 通道 | 单播（发给岛的 origin 设备） |
| `parts` | 非空数组，元素只能是 `cover` / `lyrics` |
| 节流 | 同一 `(model,eid,part)` 5 秒一次 |

---

### 5.4 `put` —— 回送大内容

**整块一帧**

```json
{ "cmd":"put", "model":"2410DPN6CC-7f3a", "eid":"a1b2",
  "payload":{ "part":"cover", "mime":"image/jpeg", "size":812, "data":"<base64>" } }
```

**分片**

```json
{ "cmd":"put", "model":"2410DPN6CC-7f3a", "eid":"a1b2",
  "payload":{ "msgId":"c3f1", "idx":0, "total":5,
              "part":"cover", "mime":"image/jpeg", "size":60000, "data":"<base64 1000字符>" } }
```

| 规则 | 内容 |
|---|---|
| `size` 上限 | 512 KB |
| 分片 | `idx` 0..`total-1`，每片 base64 1000 字符 |
| 重组 | 5 秒收不齐 → 丢弃 |
| 失败帧 | `{"part":"cover","error":"unsupported"}`，error ∈ unsupported / too_large / not_found |

---

### 5.5 `ota` —— 反向控制

```json
{ "cmd":"ota", "model":"2410DPN6CC-7f3a", "eid":"a1b2",
  "payload":{ "action":"pause", "args":{} } }
```

| 规则 | 内容 |
|---|---|
| 通道 | 单播（发给岛所属设备） |
| `model` | 必须是**执行端自己**，否则忽略 |
| `eid` | 可选；带则用于选择该 eid 对应的媒体会话 |
| `action` | 必须在白名单内，否则整条拒绝 |

**action 白名单**

| action | args | 含义 |
|---|---|---|
| `play` / `pause` / `toggle` | — | 播放控制 |
| `next` / `prev` | — | 切歌 |
| `stop` | — | 停止播放 |
| `seek` | `{"position": 秒}` | 跳转 |
| `dismiss` | — | 让产生端结束这个岛（等价 del） |
| `volume` | `{"value": 0..100}` | 设备级（AudioManager） |
| `mute` | — | 设备级静音 |

**执行端**：`MediaController.transportControls`（`volume/mute` 走 AudioManager）。

**执行完后必须广播两次 `all`**：

```text
立即 1 次 + 约 0.5 秒后 1 次
```

控制方（另一台手机或 PC）就能立刻看到新的播放状态，不必等下一个 2 秒周期。

---

## 6. 发送节律

```text
时间 → ────────────────────────────────────────────────
周期 all(2s):   all  all  all  all  all  all  all  all  all
结构变化:              all(200ms 内)
收到 ota:                    all（立即） + all（+0.52s）
```

| 触发 | 发什么 | 节流 |
|---|---|---|
| 定时兜底 / 状态同步 | `all` | **2s** |
| 岛新建 / 删除 | `all` | 200ms |
| 收到 `ota` 并执行 | `all` ×2 | 立即 + 520ms |
| 新设备首次出现 | `all`（补一轮） | 每 model 一次 |

`all` 与 `del` 共用同一个 `ver` 计数器，收端只按 ver 判新旧。

---

## 7. ver 的规则（很重要）

- 每个 `model` 自己维护，从 1 开始，**只增不减**
- **必须持久化**：重启后接着用，不能回到小数字（否则对端会把新数据当旧包丢掉）
- 落盘策略：每 64 次或每 2 秒写一次；重启后从磁盘值 + 64 起步
- 收端判断：`ver <= 已收到的最大 ver` → **整条丢弃**

---

## 8. 收端处理流程（伪代码）

```kotlin
fun onFrame(text, fromIp) {
    val env = parse(text) ?: return log("格式错误")

    if (env.model == myModel && env.cmd in setOf("all","del")) return log("自环，丢弃")

    if (env.ver != null) {
        if (env.ver <= lastVer[env.model] ?: 0) return log("旧包，丢弃")
        lastVer[env.model] = env.ver
    }

    ipOf[env.model] = fromIp          // 记住对方 IP，单播要用
    lastSeen[env.model] = now

    if (env.cmd in setOf("all","del")) {
        env.name?.let { peerNames[env.model] = it }   // 设备显示名
        if (是新设备) broadcastAll()                  // 立即补一轮
    }

    when (env.cmd) {
        "all" -> store.replacePartition(env.model, env.events)
        "del" -> store.remove(env.model, env.eid)
        "get" -> replyPutIfHave(env)      // 单播回送
        "put" -> cacheBlob(env)           // 重组/缓存
        "ota" -> executeControl(env); broadcastAll(); schedule(520ms){ broadcastAll() }
        else -> log("未知命令，丢弃")
    }
    render()
}
```

---

## 9. 超时与离线（在线判定 = 有没有收到 `all`）

| 项 | Android | PC |
|---|---|---|
| 周期帧 | `all`（2s 一条） | 同 |
| 判离线 | **12s** 没收到该 model 任何帧 | **8s** |
| 离线动作 | 清空该分区（岛消失） | 同 |
| 重连 | 对方出现即（首次）补一轮 `all` | 同 |

> 因为 `all` 2 秒一次，12s 窗口 = 容忍丢 5 帧，能吸收 WiFi 偶发丢包。

---

## 10. 实现常量

| 常量 | 值 |
|---|---|
| 组播地址 / 端口 | `239.255.42.99` / `55556` |
| UDP 单帧上限 | 1200 字节 |
| **`all` 周期** | **2 s** |
| `all` 结构变化补发 | 200 ms |
| `all` 分页 | 接收端支持 ≤8 页；发送端不分页 |
| `all` events 上限 | 16 |
| `del` | 立即 |
| `ota` 后 `all` | ×2（立即 + 520ms） |
| `get` 节流 | 5 s |
| `put` 重组超时 | 5 s |
| `put` 分片 | 1000 base64 字符/片 |
| 封面大小 / 缓存 | 512 KB / 20 张·20 MB |
| 分区离线判定 | Android 12 s / PC 8 s |
| `ver` 落盘批次 | 64 |

---

## 11. 一图流（完整交互）

```text
K90 Pro Max（产生岛）                        一加 12（显示岛）
────────────────────                        ────────────────
放歌 → 采集(1s/次)
  ├─ 本地建岛(自己分区)
  └─ 组播 all{events:[…], name:"K90"} ───→  整组替换 → 建岛并显示（无封面）
  │                                          ↓ 缺封面
  │         ←── 单播 get{eid, parts:["cover"]}
  ├─ 找到 ALBUM_ART
  └─ 单播 put{分片×20} ─────────────────→  重组 → 缓存 → 显示封面

每 2s： 组播 all{events:[…]} ──────────→  整组替换（自愈 + 同步进度/状态）

用户在 一加 12 点「暂停」
  └─ 单播 ota{eid, action:"pause"}  ───→  调 transportControls.pause()
                                           ├─ 立即 组播 all
                                           └─ 0.52s 后再 组播 all
        ←──────────────────────────────────  播放状态立刻变 ⏸

用户停止播放
  └─ 组播 del{eid}  ───────────────→  岛消失
```

---

## 12. 常见坑（写给下一个人）

1. **WiFi 组播必须持 MulticastLock**，否则收不到且无报错
2. **组播会丢**（实测 0.2s 突发连发 40 帧手机只收到 11 帧）→ 所以用 2s 周期全量自愈，单点帧不要指望必达
3. **手机息屏会让 RTT 从 30ms 涨到 200ms**（WiFi 省电）→ 判离线的窗口别设太紧（现在 12s）
4. **ver 不持久化**会导致重启后对端全丢你的包
5. **同型号设备**必须靠短码区分，否则分区互相污染
6. `all` 的 `events` 为空数组**不等于报文错误**，它是"我这个分区清空了"的意思
7. **`all` 的 `name` 字段**别丢 —— 设备显示名靠它
8. **未知命令直接丢弃**：协议只识别 `all` `del` `get` `put` `ota`
