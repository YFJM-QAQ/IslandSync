# 岛际通（IslandSync）命令规范 **2.1**

> 面向同事 / 二次开发者的可读版。看完这一篇就能实现一个兼容客户端。
>
> 一句话总览：**每台设备只广播自己收集到的岛；收到别人的岛只显示、不转发。**
>
> 基础业务命令：`all`、`del`、`get`、`put`、`ota`；2.1 新增可靠扩展命令：`want_latest`、`ack`。  
> 在线判定、状态同步全部依靠 `all` 周期快照，没有独立的连接层命令。
>
> **2.1 新增可靠扩展（向后兼容 2.0 基础帧）**：组播 `all` 连续 4 秒没收到时，接收端单播 `want_latest`；发送端回最新 `all` 单播副本并带 `ackReq`，接收端回 `ack`；`ota` 带 `reqId`、`ack`、接收端 30 秒去重和有限重试。详见第 13 节。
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
- `all`、`del`、`get`、`put`、`ota`、`want_latest`、`ack` 全部使用同一房间密钥加密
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
| `cmd` | string | 全部 | `all` `del` `get` `put` `ota` `want_latest` `ack` |
| `model` | string | 全部 | 分区键（`get/put/ota` 里是目标设备；`want_latest`/`ack` 里是发送方） |
| `name` | string | `all` `del` `want_latest` | **可选**：发送方设备的显示名（`ro.product.marketname`），展示端优先用它 |
| `eid` | string | `del` `get` `put` · `ota`(可选) | 事件 id |
| `ver` | int64 | `all` `del` | 该 model 内单调递增，用于判新旧 |
| `payload` | object | 按命令 | 可变内容 |
| `proto` | int | 2.1 全部新帧（可选） | 协议版本，当前 `21`；旧客户端忽略；用于能力识别 |
| `ackReq` | bool | `all`（单播兜底副本，可选） | `true` 表示接收端要回 `ack`；组播副本不带 |
| `reqId` | string | `ota`（2.1 可靠控制，可选） | 控制请求唯一 ID，用于 ACK/重试/去重 |

事件条目内部的 `type` / `created` 只属于 `all` 的 `events[]`，不属于信封。

**没有** `v`（版本号）、`ts`（时间戳）、`sid` 字段；`proto` 是 2.1 新增的可选字段，旧客户端会忽略顶层未知字段。

---

## 4. 命令总表

| 命令 | 走哪条通道 | 作用 | 带 ver |
|---|---|---|---|
| `all` | **组播 + 单播 fallback**（2.1） | 全量基线 | ✓ |
| `del` | **组播** | 单个岛删除 | ✓ |
| `get` | **单播** | 索取大内容 | ✕ |
| `put` | **单播** | 回送大内容 | ✕ |
| `ota` | **单播**（2.1 带 ACK） | 反向控制 | ✕ |
| `want_latest` | **单播**（2.1） | 组播静默兜底：请求最新 `all` | ✕ |
| `ack` | **单播**（2.1） | 确认单播 `all` 或 `ota` 执行结果 | ✕ |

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
| 周期 | **2 秒**；另外结构变化（建/删岛）时 200ms 内补一轮，ota 后先单播控制方再组播一轮（同 ver） |

**收到后怎么做**：收齐全部页 → **整组替换**这个 `model` 的岛（列表里没有的就算删了）。5 秒收不齐 → 丢弃本轮，等下一次（2 秒后就到）。

**内容（content）**：`media` 为 `{title, artist, progress, playing, pos, dur}`；`progress` 是整数百分比（发送端算好，接收端直接用）；`pos` 是采样时的播放位置（毫秒），`dur` 为时长毫秒。  
**2.1 进度采样时刻（可选）**：`content.posAt` 为 Unix 毫秒时间戳，表示 `pos` 的采样时刻（设备通过 NTP / 国家授时同步系统时间）；接收端可按 `pos + (nowMs - posAt)` 推算当前进度，再 clamp 到 `[0, dur]`；暂停时直接使用 `pos`。旧客户端会忽略 `content` 内新增的 `posAt`。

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

**执行完后发一份同 `ver` 的 `all`（2.1，顺序固定）**：

```text
1. 先单播 all 给控制方（IP:55556，带 ackReq:true）
2. 再组播 all 给房间其他设备（同一 ver，不再发第二次组播）
```

控制方（另一台手机或 PC）先收到单播，立即看到新播放状态；其他设备收组播。不再使用旧版的“两轮组播 all（立即 + 520ms）”。

---

## 6. 发送节律

```text
时间 → ────────────────────────────────────────────────
周期 all(2s):   all  all  all  all  all  all  all  all  all
结构变化:              all(200ms 内)
收到 ota:                    all(单播控制方) → all(组播)
```

| 触发 | 发什么 | 节流 |
|---|---|---|
| 定时兜底 / 状态同步 | `all` | **2s** |
| 岛新建 / 删除 | `all` | 200ms |
| 收到 `ota` 并执行 | 同 ver `all`：先单播控制方（`ackReq:true`），再组播一次 | 无额外延迟 |
| 新设备首次出现 | `all`（补一轮） | 每 model 一次 |

`all` 与 `del` 共用同一个 `ver` 计数器，收端只按 ver 判新旧。

---

## 7. ver 的规则（很重要）

- 每个 `model` 自己维护，从 1 开始，**只增不减**
- **必须持久化**：重启后接着用，不能回到小数字（否则对端会把新数据当旧包丢掉）
- 落盘策略：每 64 次或每 2 秒写一次；重启后从磁盘值 + 64 起步
- 收端判断：`ver <= 已收到的最大 ver` → **整条丢弃状态更新**
- 2.1 例外：带 `ackReq:true` 的单播 `all` 即使 `ver` 重复也要重新回 `ack`，但不覆盖本地状态（见第 13 节）

---

## 8. 收端处理流程（伪代码，2.1）

```kotlin
fun onFrame(text, fromIp) {
    val env = parse(text) ?: return log("格式错误")

    if (env.model == myModel && env.cmd in setOf("all","del")) return log("自环，丢弃")

    // 2.1：发送方能力（仅 sender=model 的命令）
    if (env.cmd in setOf("all","del","want_latest","ack")) {
        env.proto?.takeIf { it >= 21 }?.let { peerProto[env.model] = it }
    }

    // 2.1：单播 all 的 ACK 在 ver 去重之前处理；重复 ver 也要重新 ACK
    if (env.cmd == "all") {
        if (env.ackReq == true) {
            noteUnicastAll(env.model)
            unicastTo(fromIp, ackAll(env.model, env.ver))
        } else {
            noteMulticastAll(env.model)
        }
    }

    if (env.ver != null) {
        if (env.ver <= lastVer[env.model] ?: 0) return log("旧包，状态不重复应用")
        lastVer[env.model] = env.ver
    }

    if (env.model != myModel) {
        ipOf[env.model] = fromIp          // 记住对方 IP，单播要用
        lastSeen[env.model] = now
    }

    if (env.cmd in setOf("all","del")) {
        env.name?.let { peerNames[env.model] = it }   // 设备显示名
        if (是新设备) broadcastAll()                  // 立即补一轮
    }

    when (env.cmd) {
        "all" -> store.replacePartition(env.model, env.events)
        "del" -> store.remove(env.model, env.eid)
        "get" -> replyPutIfHave(env)
        "put" -> cacheBlob(env)
        "ota" -> onOta(env, fromIp)       // 2.1：reqId 去重 + ACK + 执行 + 单播控制方再组播 all
        "want_latest" -> markPreferredAndReplyAll(env.model, fromIp)
        "ack" -> resolveAck(env)          // all-ack / ota-ack
        else -> log("未知命令，丢弃")
    }
    render()
}
```

> 2.1 的组播静默兜底、单播优先租约、ACK 重试与 `ota` 去重详见第 13 节；`content` 进度字段与本地推算见第 14 节。

---

## 9. 超时与离线（在线判定 = 有没有收到 `all`）

| 项 | Android | PC |
|---|---|---|
| 周期帧 | `all`（2s 一条） | 同 |
| 判离线 | **12s** 没收到该 model 任何有效帧 | **12s**（2.1 默认；旧 8s 配置自动迁移一次） |
| 离线动作 | 清空该分区（岛消失） | 同 |
| 重连 | 对方出现即（首次）补一轮 `all` | 同 |
| 丢包兜底 | 4s 没收到组播 `all` → 单播 `want_latest`（2.1） | 同 |

> 因为 `all` 2 秒一次，12s 窗口 = 容忍丢 5 帧，能吸收 WiFi 偶发丢包。2.1 只在双方 `proto ≥ 21` 且本机组播总开关开启时启用单播兜底。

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
| `ota` 后 `all` | 同 ver：先单播控制方（`ackReq:true`），再组播一次，不做优先镜像 |
| `get` 节流 | 5 s |
| `put` 重组超时 | 5 s |
| `put` 分片 | 1000 base64 字符/片 |
| 封面大小 / 缓存 | 512 KB / 20 张·20 MB |
| 分区离线判定 | Android 12 s / PC 12 s |
| `ver` 落盘批次 | 64 |
| 协议版本字段 | `proto = 21`（2.1） |
| 组播静默兜底触发 | 4 s |
| `want_latest` 重试 / 续租 | 1 s / 5 s |
| 单播优先租约 | 20 s |
| 单播 `all` ACK 超时 / 重发 | 300 ms；300ms、600ms，最多 2 次重发 |
| `ota` 重试 | 300 ms；300ms、600ms，最多 2 次重发 |
| `ota` 去重缓存 | 30 s |
| `content.posAt` | Unix 毫秒，`pos` 的采样时刻（可选） |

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
8. **未知命令直接丢弃**：2.0 只识别 `all` `del` `get` `put` `ota`；2.1 另识别 `want_latest` `ack`
9. **2.1 兜底只在两端都声明 `proto ≥ 21` 后启用**：C17 的修复需要发送端（PC/其他手机）和接收端都升级；旧端不会被强制要求 ACK

---

## 13. 2.1 可靠扩展

> 背景：ColorOS 17 等设备会间歇性丢别人的组播 `all`，甚至丢到在线超时。2.1 不改 2.0 的状态模型，只对“收不到组播的 peer”做单播兜底。

### 13.1 能力识别

- 新版本在顶层带 `"proto": 21`
- 只在 `model` 代表发送方的命令上记录对端能力：`all` / `del` / `want_latest` / `ack`（`get` / `put` / `ota` 的 `model` 是目标方）
- 只有对端 `proto ≥ 21` 时才启用 `want_latest` 兜底和单播 `all` 的 `ackReq`；旧 peer 保持 2.0 行为
- `ota` 只有在目标 peer `proto ≥ 21` 时带 `reqId` 并重试；否则只发一次、不带 `reqId`

### 13.2 `all` 单播兜底状态机（按 peer 独立）

```text
NORMAL（每 2s 收组播 all，记录 lastMulticastAll）
  │ 本机组播开关开启、peer 已知且 proto ≥ 21
  │ 连续 4s 没收到该 peer 的组播 all（不带 ackReq）
  ▼
FALLBACK
  │ 单播 want_latest 给该 peer 的 IP:55556
  │ 1s 没响应继续每 1s 重试
  │ 收到单播 all 后改为每 5s 续租一次
  ▼
发送端收到 want_latest
  │ 把请求方加入单播优先名单（20s 租约，可续）
  │ 回复最新 all 的单播副本（ackReq=true，同 ver 可重发）
  │ 后续每轮 all 都额外单播给优先 peer（ackReq=true）
  ▼
收到组播 all 恢复 → 不再发 want_latest；发送端 20s 租约到期后停止单播副本
```

参数：

| 项 | 值 |
|---|---:|
| 组播静默触发 | 4s |
| `want_latest` 重试 / 续租 | 1s / 5s |
| 单播优先租约 | 20s |
| 单播 `all` ACK 超时 | 300ms |
| ACK 重发间隔 | 300ms、600ms，最多 2 次重发（初始 + 2 次） |
| 单播 all 默认行为 | 重复 ver 只重新 ACK，不再应用/覆盖状态 |
| PC 离线超时默认 | 12s（与 Android 一致；旧 8s 保存值自动迁移一次） |

### 13.3 `want_latest`

```json
{ "cmd":"want_latest", "model":"接收方-model", "name":"接收方显示名", "proto":21 }
```

- 仅单播，发给 peer 的 `IP:55556`
- 同一房间密钥加密；只处理 `proto ≥ 21` 且对方已在房间的请求
- 收到后回一轮最新 `all`（组播 + 单播优先副本）
- 旧客户端收到未知命令直接丢弃，无副作用

### 13.4 `ack`

**all ACK：**

```json
{ "cmd":"ack", "model":"接收方-model", "proto":21,
  "payload":{ "kind":"all", "ver":23 } }
```

- 接收端收到带 `ackReq:true` 的单播 `all` 时必须回 ACK
- 无论 `ver` 是否重复/过期都回；状态更新仍按 `ver` 去重（≤ 已应用最大 ver 不覆盖）
- ACK 自身不带 `ackReq`，不需要再确认

**ota ACK：**

```json
{ "cmd":"ack", "model":"执行方-model", "proto":21,
  "payload":{ "kind":"ota", "reqId":"PC-ab12-1", "ok":true } }
```

- 失败时可带 `error`（≤ 200 字符）；`ok:false`
- `ack` 只单播给原请求来源 IP

### 13.5 `ota` 可靠控制

```json
{ "cmd":"ota", "model":"目标-model", "eid":"a1b2", "proto":21,
  "reqId":"PC-ab12-1",
  "payload":{ "action":"next", "args":{} } }
```

- `reqId` 由发送方生成，格式 `[A-Za-z0-9_.:-]{1,96}`
- 发送端：同 `reqId` 重发，300ms 超时，重发间隔 300ms、600ms，最多初始 + 2 次重发
- 接收端：按 `reqId` 缓存结果 30s；重复 `reqId` 不再执行动作，只重发上次 ACK；避免 `toggle`/`next` 重复执行
- 旧发送端不带 `reqId`：接收端按 2.0 执行一次、不 ACK；新发送端对旧接收端不启用可靠 ota

### 13.6 组播开关语义

- “组播开关”是总开关：关闭后不发组播、不接收、不启动单播 fallback、不重发 ACK/ota
- 关闭后其他设备要等心跳超时才离线（PC 12s / Android 12s），这是预期行为

### 13.7 未纳入 2.1 的内容

- 封面 `get/put` 分片级 NACK/重传（其余按 2.0）
- `bye` / 主动离线通知（关闭组播仍等超时）

---

## 14. 进度采样与本地推算（2.1）

### 14.1 media content 字段

```json
{
  "title": "歌名",
  "artist": "歌手",
  "progress": 42,
  "playing": true,
  "pos": 12345,
  "dur": 215000,
  "posAt": 1796597100000
}
```

| 字段 | 含义 |
|---|---|
| `progress` | 0..100 整数百分比，**旧客户端兼容/兜底** |
| `pos` | 采样时刻的播放位置（毫秒） |
| `dur` | 总时长（毫秒） |
| `posAt` | `pos` 的采样时刻（Unix 毫秒）；设备系统时间通过 NTP / 国家授时同步 |
| `playing` | 播放中 / 暂停 |

- `posAt` 放在 `content` 字符串内，旧客户端解码时自动忽略，**不是 event 顶层字段**，不改变事件必填字段。
- Android 发送端在 `PlaybackState` 上计算当前毫秒位置，同时写 `pos` 和 `posAt`。
- PC 端 SMTC 时间轴有效时按 `last_updated_time` 外推；网易云 PC 等 SMTC 时间轴为 0 的播放器由本地只读播放日志 provider 给出真实 `pos/dur`，再写 `posAt = 当前采样时刻`。

### 14.2 接收端推算

```text
若 dur <= 0：进度未知（显示旧 progress 百分比，不推算）
若 posAt > 0：
    暂停：currentPos = clamp(pos, 0, dur)
    播放：currentPos = clamp(pos + max(0, nowMs - posAt), 0, dur)
否则（旧发送端没有 posAt）：
    currentPos = clamp(progress / 100 * dur, 0, dur)   // 不外推
```

- `currentPos` 用采样时刻的本地系统时间计算，网络传输延迟由 `nowMs - posAt` 自动补偿。
- 收到新的 `all`（或 `posAt/pos` 变化）时重新锚定；暂停、seek、切歌都由新状态重新起算。
- 每 2 秒 `all` 校准一次，期间各端用本地 ticker 推进，不等待下一个网络包。

### 14.3 显示粒度

- 协议只保证 `pos` 毫秒和 `posAt`，不新增进度条字段。
- 新 UI 不再直接用 `progress` 整数百分比画条；用 `currentPos * 100 / dur` 的细分刻度（例如 0..1000）驱动自绘胶囊/系统岛进度，减少 1% 一跳。
- `progress` 继续随 `all` 发送，供旧客户端和无法解析 `posAt` 的场景使用。
- 网易云 PC `cloudmusic.elog`、SMTC 外推属于客户端实现细节，不是协议必需字段/命令。

### 14.4 歌词文件与 `get/put` 传输

2.1 起双端歌词底层路径：

```text
播放端歌词源（NetEase / QQ / Kugou / LRCLIB 兜底）
  → 若是 KRC：本机解密/剥逐字标签，先转成 LRC
  → 保存为播放端本机 .lrc 文件
接收端收到 media 岛、本机没有对应 .lrc：
  → 单播 get { eid, parts:["lyrics"] } 给岛的源设备
源设备：
  → 有 .lrc：直接按 2.0 分片 put 回（最多 512KB）
  → 没有：异步拉取并保存后，再分片 put；无结果回 put error（not_found/unsupported）
接收端：
  → 按 msgId 重组，校验 size，UTF-8 解码为 LRC，保存本机独立的 .lrc 文件
```

- 传输内容始终是 **LRC 文本**，不会把 KRC 二进制发到网络上。
- `put(part:"lyrics", mime:"text/plain; charset=utf-8")`，`msgId = "<eid>-lyrics"`，沿用 1000 base64 字符分片。
- 本机歌词文件按歌曲 key 独立保存；当前实现：
  - PC：`~/.islandsync_lyrics/<sha1>.lrc`
  - Android：`filesDir/lyrics/<sha1>.lrc`
- 歌词只做整行同步（逐字信息在 KRC→LRC 时丢弃），UI 可独立读取 `.lrc` 并用本地 `pos + (nowMs - posAt)` 找当前行。
- 旧客户端不请求 lyrics 时零影响；没有歌词的媒体岛不影响标题、封面、进度和 OTA。

### 14.5 当前显示位置（UI 约定）

- Android 自绘胶囊：标题 → 歌手 → 设备来源（原位置）→ 进度条 → **居中的当前歌词行**（进度条下方）。
- Android Live Updates / 系统岛通知：`contentText` 优先放当前歌词行，`subText` 放原歌手（无歌词时回退原歌手）；MIUI 焦点通知扩展 `miui.focus.param` 的 `content` 同样优先歌词。
- vivo 通信组件：payload 增加 `lyric`，通知第二行优先歌词，第三行回退歌手。
- PC 端 SMTC：当前暂时恢复原布局（标题 + 歌手·设备）；歌词是否放入 SMTC 及用户可选方案后续再做。
