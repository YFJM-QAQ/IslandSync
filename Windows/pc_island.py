#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
岛际通（IslandSync）PC 端客户端（2.0 加密协议）

功能：
  · 组播 239.255.42.99:55556 自动发现（无需填 IP）
  · 发自己的岛（媒体）：all / del
  · 收对端的岛：all / del
  · 大内容：收到 get → 回 put（分片）；收到 put → 重组并显示封面
  · 反向控制：对选中的对端岛发 ota（play/pause/toggle/next/prev/stop/dismiss）
  · 设置持久化：三个开关、组播地址 / 超时 / 发包间隔、本机短码与 ver

用法：
    python pc_island.py

依赖：只用标准库（封面显示需要 Pillow，可选）
"""

import base64
import json
import os
import queue
import socket
import struct
import threading
import time
import tkinter as tk
from tkinter import filedialog, messagebox, ttk

from pc_security import SecurityStore
import pc_lyrics

# ---------------- 协议常量 ----------------
GROUP = "239.255.42.99"
PORT = 55556

CMD_ALL, CMD_DEL = "all", "del"
CMD_GET, CMD_PUT, CMD_OTA = "get", "put", "ota"
CMD_WANT_LATEST, CMD_ACK = "want_latest", "ack"

# 协议 2.1：all 4s 组播静默 → want_latest 单播兜底 + ack；ota reqId + ack + 去重
PROTO_VERSION = 21
FALLBACK_S = 4.0
PREFERRED_S = 20.0
WANT_RETRY_S = 1.0
WANT_RENEW_S = 5.0
ACK_RETRY_S = 0.3
MAX_RETRIES = 2
OTA_DEDUP_S = 30.0

TYPES = {"media", "call", "notify", "nav", "timer"}
PARTS = {"cover", "lyrics"}
ACTIONS = {"play", "pause", "toggle", "next", "prev", "stop", "seek", "dismiss", "volume", "mute"}

PEER_TIMEOUT_S = 12.0
ALL_PERIOD_S = 2.0
MAX_EVENTS = 16
CHUNK = 1000          # base64 分片大小

# ---------------- PC 端持久化设置 ----------------
# 与手机端设置页对应：三个开关、高级选项（组播/超时/间隔）、展开状态；另存本机短码与协议 ver。
SETTINGS_FILE = os.path.join(os.path.expanduser("~"), ".islandsync_pc.json")
DEFAULT_SETTINGS = {
    "short": "", "ver": 0,
    "group": GROUP, "timeout_s": PEER_TIMEOUT_S, "interval_s": ALL_PERIOD_S,
    "notify_on": True, "collect_on": True, "multicast_on": True,
    "lyrics_on": False,
    "advanced_on": False, "dev_on": False, "timeout_v12": False,
}


def valid_multicast(addr):
    try:
        raw = socket.inet_aton(addr)
        return 224 <= raw[0] <= 239
    except OSError:
        return False


def load_pc_settings():
    data = dict(DEFAULT_SETTINGS)
    try:
        with open(SETTINGS_FILE, "r", encoding="utf-8") as f:
            raw = json.load(f)
        if isinstance(raw, dict):
            data.update({k: raw[k] for k in DEFAULT_SETTINGS if k in raw})
    except (OSError, ValueError):
        pass

    group = str(data.get("group") or GROUP).strip()
    data["group"] = group if valid_multicast(group) else GROUP

    try:
        data["timeout_s"] = min(600.0, max(2.0, float(data.get("timeout_s", PEER_TIMEOUT_S))))
    except (TypeError, ValueError):
        data["timeout_s"] = PEER_TIMEOUT_S
    try:
        data["interval_s"] = min(60.0, max(0.5, float(data.get("interval_s", ALL_PERIOD_S))))
    except (TypeError, ValueError):
        data["interval_s"] = ALL_PERIOD_S

    for key in ("notify_on", "collect_on", "multicast_on", "lyrics_on", "advanced_on", "dev_on", "timeout_v12"):
        data[key] = bool(data.get(key, True if key in ("notify_on", "collect_on", "multicast_on") else False))

    # 2.1 起默认离线超时从 8s 改为 12s：已有设置里若是旧的默认值 8s，自动迁移一次
    if not data["timeout_v12"]:
        if abs(data["timeout_s"] - 8.0) < 1e-6:
            data["timeout_s"] = PEER_TIMEOUT_S
        data["timeout_v12"] = True

    short = str(data.get("short") or "").lower()
    data["short"] = short if len(short) == 4 and all(c in "0123456789abcdef" for c in short) else ""
    try:
        data["ver"] = max(0, int(data.get("ver", 0) or 0))
    except (TypeError, ValueError):
        data["ver"] = 0
    return data


def save_pc_settings(settings):
    try:
        tmp = SETTINGS_FILE + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(settings, f, ensure_ascii=False, indent=2)
        os.replace(tmp, SETTINGS_FILE)
    except OSError as e:
        print(f"保存 PC 设置失败: {e}")


def now_ms() -> int:
    return int(time.time() * 1000)


def current_position_ms(content, now=None):
    """按 content 里的 pos + posAt 本地推算当前播放位置；兼容旧端 progress 百分比。"""
    if not isinstance(content, dict):
        return 0
    try:
        dur = max(0, int(content.get("dur", 0) or 0))
        prog = max(0, min(100, int(content.get("progress", 0) or 0)))
        base = max(0, int(content.get("pos", 0) or 0))
        pos_at = int(content.get("posAt", 0) or 0)
    except (TypeError, ValueError):
        return 0
    if dur <= 0:
        return 0
    base = min(base, dur)
    # 旧发送端：没有 posAt，pos 可能为 0，退回整数百分比（不外推）
    if pos_at <= 0:
        if base == 0 and prog > 0:
            return min(dur, dur * prog // 100)
        return base
    if not bool(content.get("playing", True)):
        return base
    now = now_ms() if now is None else int(now)
    elapsed = max(0, now - pos_at)
    return min(dur, base + elapsed)


def format_progress_ms(content, now=None):
    """列表展示用：有 dur 时显示 mm:ss / mm:ss，否则回退百分比。"""
    if not isinstance(content, dict):
        return "0%"
    dur = int(content.get("dur", 0) or 0)
    if dur <= 0:
        return f"{int(content.get('progress', 0) or 0)}%"
    pos = current_position_ms(content, now)
    return f"{pos // 60000}:{(pos // 1000) % 60:02d} / {dur // 60000}:{(dur // 1000) % 60:02d}"


class Island:
    """本地保存的一个岛对象"""

    def __init__(self, model, eid, itype, created, content):
        self.model = model
        self.eid = eid
        self.type = itype
        self.created = created
        self.content = content if isinstance(content, dict) else {}

    @property
    def id(self):
        return f"{self.model}:{self.eid}"


class IslandSyncPC:
    """协议层 + 网络层（无 UI）"""

    def __init__(self, name="我的电脑", on_event=None, settings=None):
        self.name = name
        if settings is None:
            settings = load_pc_settings()
        self.settings = settings
        self.security = SecurityStore()

        # 与手机端 id.cfg 相同：短码持久化；ver 重启后从落盘值 +64 起步，保证不回退
        short = str(settings.get("short") or "")
        if len(short) != 4 or any(c not in "0123456789abcdef" for c in short):
            short = "%04x" % (int(time.time() * 1000) & 0xFFFF)
        settings["short"] = short
        self.model = "PC-" + short
        stored_ver = int(settings.get("ver", 0) or 0)
        self.ver = stored_ver + 64
        settings["ver"] = self.ver
        self._ver_dirty = 0

        self.group = str(settings.get("group") or GROUP)
        self.port = PORT
        self.peer_timeout_s = float(settings.get("timeout_s", PEER_TIMEOUT_S))
        self.all_period_s = float(settings.get("interval_s", ALL_PERIOD_S))
        self.multicast_on = bool(settings.get("multicast_on", True))

        self.objects = {}          # model -> {eid: Island}
        self._last_ver = {}        # model -> 已应用的最大 ver（2.1 重传去重）
        self.peers = {}            # model -> {"name","ip","seen"}
        self.covers = {}           # "model:eid" -> bytes
        self._cover_asked = {}     # "model:eid" -> 上次请求时间
        self._cover_denied = set()  # 对端回过 error 的（没有封面），别再问
        # 歌词：每台设备自己保存 LRC 文件，通过 get/put parts:["lyrics"] 传输
        self._lyrics_asked = {}
        self._lyrics_denied = {}
        self._lyrics_inflight = set()
        self._lyrics_tried = {}
        self._lyrics_lock = threading.Lock()
        self._lyrics_reply_inflight = set()
        self._pending_lyrics = {}

        self.my_eid = None
        self.my_content = None
        self.my_cover_path = None
        self.my_cover_bytes = None

        self.on_event = on_event or (lambda *a: None)
        self.running = True
        self.t0 = time.time()
        self.local_ip = None
        self.sock = None
        self._mreq = None
        self._sock_lock = threading.Lock()
        self._net_gen = 0
        self._all_wake = threading.Event()
        self._put_buf = {}

        # 2.1 可靠性：对端协议版本、单播优先租约、ACK 重试、ota 去重
        self.peer_proto = {}
        self._preferred_until = {}
        self._last_mcast_all = {}
        self._last_unicast_all = {}
        self._last_want_sent = {}
        self._pending_all = {}
        self._pending_ota = {}
        self._ota_seen = {}
        self._ota_seq = 0
        self._want_logged = set()

        self.sock, self._mreq = self._open_socket()
        self._start_threads()
        save_pc_settings(settings)

        # 进程刚起来先发一轮 all（空列表）：把对端可能残留的"上一轮岛"清掉
        self.send_all()

    def save_settings(self):
        save_pc_settings(self.settings)

    def _open_socket(self):
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind(("", self.port))

        # Windows 多网卡时组播默认出口可能是错的网卡（WiFi / 虚拟网卡 / VPN 并存）
        # 这里用"默认路由那张网卡"做组播出口，并把组成员关系绑在它上面
        self.local_ip = None
        try:
            probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            probe.connect(("8.8.8.8", 80))
            self.local_ip = probe.getsockname()[0]
            probe.close()
        except OSError:
            self.local_ip = None

        iface = socket.inet_aton(self.local_ip) if self.local_ip else socket.INADDR_ANY
        mreq = struct.pack("4s4s", socket.inet_aton(self.group), iface)
        if self.multicast_on:
            s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
        s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 1)
        s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_LOOP, 1)
        if self.local_ip:
            s.setsockopt(
                socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(self.local_ip))
        s.settimeout(0.5)
        return s, mreq

    def _start_threads(self):
        self._net_gen += 1
        gen = self._net_gen
        sock = self.sock
        if sock is None:
            return
        threading.Thread(target=self._recv_loop, args=(sock, gen), daemon=True).start()
        threading.Thread(target=self._all_loop, args=(gen,), daemon=True).start()
        threading.Thread(target=self._reliability_loop, args=(gen,), daemon=True).start()

    def _rebuild_network(self):
        old = self.sock
        self.sock = None
        if old is not None:
            try:
                old.close()
            except OSError:
                pass
        self._all_wake.clear()
        self.sock, self._mreq = self._open_socket()
        self._start_threads()
        self.send_all()

    def restart_network(self):
        self._rebuild_network()
        self.on_event("log", "组播已重启")

    def set_multicast(self, on):
        on = bool(on)
        if on == self.multicast_on:
            return True
        if on:
            if self.sock is not None and self._mreq is not None:
                try:
                    self.sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, self._mreq)
                except OSError as e:
                    self.on_event("log", f"加入组播失败: {e}")
                    return False
            self.multicast_on = True
        else:
            if self.sock is not None and self._mreq is not None:
                try:
                    self.sock.setsockopt(socket.IPPROTO_IP, socket.IP_DROP_MEMBERSHIP, self._mreq)
                except OSError as e:
                    self.on_event("log", f"退出组播失败: {e}")
            self.multicast_on = False
        self.settings["multicast_on"] = self.multicast_on
        # 组播开关是总开关：关闭时不保留任何单播兜底/重试状态
        self._preferred_until.clear()
        self._pending_all.clear()
        self._pending_ota.clear()
        self._last_want_sent.clear()
        self._last_mcast_all.clear()
        self._last_unicast_all.clear()
        self._want_logged.clear()
        save_pc_settings(self.settings)
        return True

    def register_peer(self, model, ip, name=""):
        """配对成功后登记 peer，供 4s 单播兜底使用（不直接标记在线）。"""
        if not model or not ip or model == self.model:
            return
        p = self.peers.setdefault(model, {"name": "", "ip": ip, "seen": 0})
        p["ip"] = ip
        if name:
            p["name"] = name
        self._last_mcast_all.setdefault(model, time.time())
        self.on_event("refresh")

    def apply_settings(self, group=None, timeout_s=None, interval_s=None):
        restart = False
        if group is not None:
            group = str(group).strip()
            if not valid_multicast(group):
                return False
            if group != self.group:
                self.group = group
                self.settings["group"] = group
                restart = True
        if timeout_s is not None:
            self.peer_timeout_s = min(600.0, max(2.0, float(timeout_s)))
            self.settings["timeout_s"] = self.peer_timeout_s
        if interval_s is not None:
            self.all_period_s = min(60.0, max(0.5, float(interval_s)))
            self.settings["interval_s"] = self.all_period_s
            self._all_wake.set()
        save_pc_settings(self.settings)
        if restart:
            self._rebuild_network()
        return True

    def leave_room(self):
        """让本机退出房间：清除房间密钥、配对记录、房间设备和收到的岛。"""
        self.security.clear_room()
        self.peers.clear()
        for model in [m for m in self.objects if m != self.model]:
            self.objects.pop(model, None)
        for key in [k for k in self.covers if not k.startswith(self.model + ":")]:
            self.covers.pop(key, None)
        self._cover_asked.clear()
        self._cover_denied.clear()
        self._put_buf.clear()
        self._last_ver.clear()
        self.peer_proto.clear()
        self._preferred_until.clear()
        self._last_mcast_all.clear()
        self._last_unicast_all.clear()
        self._last_want_sent.clear()
        self._pending_all.clear()
        self._pending_ota.clear()
        self._ota_seen.clear()
        self._want_logged.clear()
        self.on_event("refresh")

    def clear_remote(self):
        count = 0
        for model in [m for m in self.objects if m != self.model]:
            count += len(self.objects.pop(model, {}) or {})
        for key in [k for k in self.covers if not k.startswith(self.model + ":")]:
            self.covers.pop(key, None)
        self._cover_asked.clear()
        self._cover_denied.clear()
        self.on_event("refresh")
        return count

    def close(self):
        self.running = False
        self._net_gen += 1
        self._all_wake.set()
        old = self.sock
        self.sock = None
        if old is not None:
            try:
                old.close()
            except OSError:
                pass

    # ---------- 网络 ----------
    def _send(self, payload: bytes):
        if not self.multicast_on:
            return
        try:
            with self._sock_lock:
                s = self.sock
                if s is not None:
                    s.sendto(payload, (self.group, self.port))
        except OSError as e:
            self.on_event("log", f"发送失败: {e}")

    def _send_to(self, ip, payload: bytes):
        """点对点单播（get/put/ota 走的通道，和手机端一致）；组播开关关闭时也不发"""
        if not self.multicast_on:
            return
        try:
            with self._sock_lock:
                s = self.sock
                if s is not None:
                    s.sendto(payload, (ip, self.port))
        except OSError as e:
            self.on_event("log", f"单播 {ip} 失败: {e}")

    @staticmethod
    def _json(obj) -> bytes:
        """紧凑 JSON（无空格）：报文体更小，且避免对端用字符串匹配判命令时踩坑"""
        return json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8")

    def _send_proto(self, env, ip=None):
        if isinstance(env, dict) and "proto" not in env:
            env = dict(env)
            env["proto"] = PROTO_VERSION
        sealed = self.security.seal_room(self._json(env).decode("utf-8"))
        if sealed is None:
            return
        payload = ("sec:room:" + sealed).encode("utf-8")
        if ip:
            self._send_to(ip, payload)
        else:
            self._send(payload)

    def _send_env(self, cmd, eid=None, ver=None, payload=None):
        env = {"cmd": cmd, "model": self.model}
        if cmd in (CMD_ALL, CMD_DEL):
            env["name"] = self.name
        if eid is not None:
            env["eid"] = eid
        if ver is not None:
            env["ver"] = ver
        if payload is not None:
            env["payload"] = payload
        self._send_proto(env)

    def _all_loop(self, gen):
        while self.running and gen == self._net_gen:
            if self._all_wake.wait(timeout=self.all_period_s):
                self._all_wake.clear()
            if not self.running or gen != self._net_gen:
                break
            self.send_all()

    def _reliability_loop(self, gen):
        """2.1：每 100ms 巡检 ACK 重试 / 4s 组播静默单播兜底（总开关关闭时不动）"""
        while self.running and gen == self._net_gen:
            time.sleep(0.1)
            if not self.running or gen != self._net_gen:
                break
            try:
                self._tick_reliability()
            except Exception as e:
                self.on_event("log", f"可靠层巡检失败: {e}")

    # ---------- 发 ----------
    def _next_ver(self):
        self.ver += 1
        self._ver_dirty += 1
        if self._ver_dirty >= 16:
            self._ver_dirty = 0
            self.settings["ver"] = self.ver
            save_pc_settings(self.settings)
        return self.ver

    def _build_all_env(self):
        events = []
        for isl in self.objects.get(self.model, {}).values():
            if len(events) >= MAX_EVENTS:
                break
            events.append({
                "eid": isl.eid, "type": isl.type, "created": isl.created,
                "content": isl.content,
            })
        return {
            "cmd": CMD_ALL, "model": self.model, "name": self.name,
            "ver": self._next_ver(), "proto": PROTO_VERSION,
            "payload": {"events": events},
        }

    def send_all(self):
        env = self._build_all_env()
        self._send_proto(env)
        if self.multicast_on:
            self._mirror_all(env)

    def send_ota_all(self, controller_ip):
        """OTA 执行后的响应：同一 ver 的 all 先单播给控制方，再组播一次，不走优先镜像。"""
        env = self._build_all_env()
        if controller_ip:
            uni = dict(env)
            uni["ackReq"] = True
            uni["proto"] = PROTO_VERSION
            self._send_proto(uni, controller_ip)
        self._send_proto(env)

    def _mirror_all(self, base_env):
        """给单播优先 peer 镜像同一 ver 的 all 副本，并要求 ACK。"""
        now = time.time()
        for peer, until in list(self._preferred_until.items()):
            if until <= now or peer == self.model:
                continue
            p = self.peers.get(peer) or {}
            ip = p.get("ip")
            if ip:
                self._send_unicast_all(peer, base_env, ip)

    def _send_unicast_all(self, peer, base_env, ip):
        if not self.multicast_on:
            return
        env = dict(base_env)
        env["ackReq"] = True
        env["proto"] = PROTO_VERSION
        self._send_proto(env, ip)
        self._pending_all[peer] = {
            "env": env, "ip": ip, "attempts": 0,
            "next_at": time.time() + ACK_RETRY_S,
        }

    def _tick_reliability(self):
        now = time.time()
        if not self.multicast_on:
            self._preferred_until.clear()
            self._pending_all.clear()
            self._pending_ota.clear()
            self._last_want_sent.clear()
            return

        # 单播 all：没 ACK 就重发同一个 ver
        for peer, p in list(self._pending_all.items()):
            if now < p["next_at"]:
                continue
            if p["attempts"] >= MAX_RETRIES:
                self._pending_all.pop(peer, None)
                continue
            p["attempts"] += 1
            self._send_proto(p["env"], p["ip"])
            p["next_at"] = now + ACK_RETRY_S * (p["attempts"] + 1)

        # ota：同一个 reqId 重发；接收端去重
        for req_id, p in list(self._pending_ota.items()):
            if now - p["created"] > OTA_DEDUP_S:
                self._pending_ota.pop(req_id, None)
                continue
            if now < p["next_at"]:
                continue
            if p["attempts"] >= MAX_RETRIES:
                self._pending_ota.pop(req_id, None)
                action = (p["env"].get("payload") or {}).get("action", "?")
                self.on_event("log", f"ota {action} 无 ACK，已停止重试")
                continue
            p["attempts"] += 1
            self._send_proto(p["env"], p["ip"])
            p["next_at"] = now + ACK_RETRY_S * (p["attempts"] + 1)

        for key, val in list(self._ota_seen.items()):
            if now - val["at"] > OTA_DEDUP_S:
                self._ota_seen.pop(key, None)

        # 4s 没有收到某个 peer 的组播 all → 单播 want_latest；收到单播后每 5s 续租
        for peer, info in list(self.peers.items()):
            if peer == self.model:
                continue
            if self.peer_proto.get(peer, 0) < PROTO_VERSION:
                continue
            ip = info.get("ip")
            if not ip:
                continue
            last_m = self._last_mcast_all.setdefault(peer, now)
            if now - last_m < FALLBACK_S:
                continue
            last_u = self._last_unicast_all.get(peer, 0.0)
            interval = WANT_RENEW_S if now - last_u < 2.0 else WANT_RETRY_S
            if now - self._last_want_sent.get(peer, 0.0) < interval:
                continue
            self._last_want_sent[peer] = now
            if peer not in self._want_logged:
                self._want_logged.add(peer)
                name = info.get("name") or peer
                self.on_event("log", f"↔ {name} 4s 无组播 all，单播兜底")
            self._send_proto({
                "cmd": CMD_WANT_LATEST, "model": self.model,
                "name": self.name, "proto": PROTO_VERSION,
            }, ip)

    def _send_ack_all(self, ver, ip):
        self._send_proto({
            "cmd": CMD_ACK, "model": self.model, "proto": PROTO_VERSION,
            "payload": {"kind": "all", "ver": int(ver)},
        }, ip)

    def _send_ota_ack(self, req_id, ok, error, ip):
        payload = {"kind": "ota", "reqId": req_id, "ok": bool(ok)}
        if error:
            payload["error"] = str(error)[:200]
        self._send_proto({
            "cmd": CMD_ACK, "model": self.model, "proto": PROTO_VERSION,
            "payload": payload,
        }, ip)

    def _on_want_latest(self, model, ip, name, proto_i):
        if model == self.model or proto_i < PROTO_VERSION or not self.multicast_on:
            return
        self.peer_proto[model] = max(self.peer_proto.get(model, 0), proto_i)
        self._touch(model, ip, name)
        self._last_mcast_all.setdefault(model, time.time())
        self._preferred_until[model] = time.time() + PREFERRED_S
        if model not in self._want_logged:
            self._want_logged.add(model)
            self.on_event("log", f"↔ {name or model} want_latest：单播兜底")
        # 回一轮最新 all：组播 + 单播优先 peer（含请求方）的单播副本
        self.send_all()

    def _on_ack(self, obj, ip):
        payload = obj.get("payload") or {}
        model = obj.get("model", "")
        kind = payload.get("kind")
        if kind == "all":
            ver = payload.get("ver")
            pending = self._pending_all.get(model)
            if pending and pending["env"].get("ver") == ver:
                self._pending_all.pop(model, None)
        elif kind == "ota":
            req_id = payload.get("reqId")
            pending = self._pending_ota.pop(req_id, None)
            if pending:
                ok = bool(payload.get("ok", True))
                err = payload.get("error") or ""
                self.on_event("log", f"← {model} ota ACK {'成功' if ok else '失败'}" +
                              (f"：{err}" if err else ""))

    def _on_ota_received(self, obj, payload, action, ip):
        req_id = obj.get("reqId")
        now = time.time()
        if req_id:
            cached = self._ota_seen.get(req_id)
            if cached and now - cached["at"] <= OTA_DEDUP_S:
                self._send_ota_ack(req_id, cached["ok"], cached.get("error"), ip)
                self.on_event("log", f"← ota 重复请求 {req_id}，跳过执行")
                return
            self._ota_seen[req_id] = {"ok": True, "error": None, "at": now}
        self.on_event("ota", action, payload, ip)
        if req_id:
            self._send_ota_ack(req_id, True, None, ip)

    def request_cover(self, model, eid):
        """向岛的原设备单播 get 要封面（PC 也要封面：给 Win11 媒体控件/列表用）"""
        peer = self.peers.get(model)
        ip = peer.get("ip") if peer else None
        if not ip:
            return
        key = f"{model}:{eid}"
        if key in self._cover_denied:
            return
        now = time.time()
        if now - self._cover_asked.get(key, 0.0) < 8.0:
            return
        self._cover_asked[key] = now
        env = {"cmd": CMD_GET, "model": model, "eid": eid, "payload": {"parts": ["cover"]}}
        self._send_proto(env, ip)

    # ---------- 本地岛管理 ----------
    def _apply_pos(self, c, pos_ms=None, progress_pct=None, pos_at_ms=None):
        """统一写 pos / progress / posAt；pos 是毫秒，progress 保留给旧客户端。"""
        try:
            dur_ms = max(0, int(c.get("dur", 0) or 0))
        except (TypeError, ValueError):
            dur_ms = 0
        if pos_ms is not None:
            try:
                p = max(0, int(pos_ms))
            except (TypeError, ValueError):
                p = 0
            if dur_ms > 0:
                p = min(p, dur_ms)
            c["pos"] = p
            c["progress"] = int(p * 100 / dur_ms) if dur_ms > 0 else 0
        elif progress_pct is not None:
            try:
                pct = max(0, min(100, int(progress_pct)))
            except (TypeError, ValueError):
                pct = 0
            c["progress"] = pct
            c["pos"] = int(dur_ms * pct / 100) if dur_ms > 0 else 0
        if pos_at_ms is not None:
            try:
                c["posAt"] = int(pos_at_ms)
            except (TypeError, ValueError):
                c["posAt"] = now_ms()
        elif pos_ms is not None or progress_pct is not None or c.get("posAt") is None:
            c["posAt"] = now_ms()

    def create_media(self, title, artist, dur_ms, progress_pct, playing, cover_path=None, cover_bytes=None,
                     pos_ms=None, pos_at_ms=None):
        # 换歌：先把上一首结束掉（否则旧的 eid 会一直留在 objects 里，每次 all 都把它带上）
        if self.my_eid:
            self.delete_media()
        self.my_eid = "%04x" % (int(time.time() * 1000) & 0xFFFF)
        self.my_cover_path = cover_path
        self.my_cover_bytes = cover_bytes
        dur_ms = max(0, int(dur_ms or 0))
        content = {
            "title": title, "artist": artist,
            "progress": int(progress_pct or 0), "playing": bool(playing),
            "pos": 0, "dur": dur_ms,
        }
        self._apply_pos(content, pos_ms=pos_ms, progress_pct=progress_pct, pos_at_ms=pos_at_ms)
        isl = Island(self.model, self.my_eid, "media", now_ms(), content)
        self.objects.setdefault(self.model, {})[self.my_eid] = isl
        self.my_content = content
        self.send_all()
        self._warm_my_lyrics()
        self.on_event("log", f"已发布岛 {isl.id}")

    def update_media(self, progress_pct=None, playing=None, title=None, artist=None,
                     pos_ms=None, dur_ms=None, pos_at_ms=None):
        if self.my_eid is None or self.my_content is None:
            return
        c = self.my_content
        if title is not None:
            c["title"] = title
        if artist is not None:
            c["artist"] = artist
        if dur_ms is not None:
            c["dur"] = max(0, int(dur_ms or 0))
        if pos_ms is not None:
            self._apply_pos(c, pos_ms=pos_ms, pos_at_ms=pos_at_ms)
        elif progress_pct is not None:
            self._apply_pos(c, progress_pct=progress_pct, pos_at_ms=pos_at_ms)
        elif pos_at_ms is not None:
            c["posAt"] = int(pos_at_ms)
            if c.get("posAt") is None:
                c["posAt"] = now_ms()
        if playing is not None:
            c["playing"] = bool(playing)
            if pos_at_ms is None and (pos_ms is None and progress_pct is None):
                # 仅播放状态变化：以当前 pos 重新起算
                c["posAt"] = now_ms()
        isl = self.objects[self.model][self.my_eid]
        isl.content = c
        self._warm_my_lyrics()

    def _warm_my_lyrics(self):
        """本机媒体变化时异步拉取歌词并保存单独的 .lrc 文件，失败短时间不重复请求。"""
        content = dict(self.my_content or {})
        if not content.get("title"):
            return
        if pc_lyrics.load_cached(content):
            return
        key = pc_lyrics.content_song_key(content)
        now = time.time()
        with self._lyrics_lock:
            if key in self._lyrics_inflight:
                return
            if now - self._lyrics_tried.get(key, 0.0) < 300.0:
                return
            self._lyrics_tried[key] = now
            self._lyrics_inflight.add(key)

        def work():
            try:
                got = pc_lyrics.fetch_and_store(content)
                if got:
                    text, source, path = got
                    self._lyrics_tried.pop(key, None)
                    self.on_event("log", f"歌词已缓存：{content.get('title', '')}（{source}）")
                    self.on_event("lyrics", self.model, self.my_eid, path)
            finally:
                with self._lyrics_lock:
                    self._lyrics_inflight.discard(key)

        threading.Thread(target=work, name="lyrics-fetch", daemon=True).start()

    def delete_media(self):
        if self.my_eid is None:
            return
        eid = self.my_eid
        self.objects.get(self.model, {}).pop(eid, None)
        self.my_eid = None
        self.my_content = None
        self.my_cover_bytes = None
        self._send_env(CMD_DEL, eid=eid, ver=self._next_ver())
        self.on_event("log", f"已删除岛 {self.model}:{eid}")

    # ---------- 收 ----------
    def _recv_loop(self, sock, gen):
        while self.running and gen == self._net_gen:
            try:
                data, addr = sock.recvfrom(8192)
            except socket.timeout:
                continue
            except OSError:
                break
            if gen != self._net_gen or not self.multicast_on:
                continue
            try:
                self._handle(data, addr[0])
            except Exception as e:
                self.on_event("log", f"处理失败: {e}")

    def _handle(self, data: bytes, ip: str):
        try:
            text = data.decode("utf-8")
        except Exception:
            return
        if not text.startswith("sec:room:"):
            return
        plain = self.security.open_room(text[len("sec:room:"):])
        if plain is None:
            return
        try:
            obj = json.loads(plain)
        except Exception:
            return

        cmd = obj.get("cmd")
        model = obj.get("model", "")

        if not model:
            return
        try:
            proto_i = int(obj.get("proto", 0) or 0)
        except (TypeError, ValueError):
            proto_i = 0
        # 只有 sender=model 的命令能代表对方能力；get/put/ota 的 model 是目标方
        if cmd in (CMD_ALL, CMD_DEL, CMD_WANT_LATEST, CMD_ACK) and model != self.model:
            if proto_i >= PROTO_VERSION:
                self.peer_proto[model] = max(self.peer_proto.get(model, 0), proto_i)

        # 通告类命令里 model 是"发送方"；get/put/ota 里 model 是"目标方"
        if cmd in (CMD_ALL, CMD_DEL):
            if model == self.model:
                return          # 自己的回环
            self._touch(model, ip, obj.get("name"))

        eid = obj.get("eid")

        if cmd == CMD_ALL:
            ack_req = obj.get("ackReq") is True
            ver = obj.get("ver")
            if ack_req and isinstance(ver, int):
                self._last_unicast_all[model] = time.time()
                self._send_ack_all(ver, ip)
            elif not ack_req:
                self._last_mcast_all[model] = time.time()
            # ver 去重：重复的单播 all（ACK 重试）只回 ACK，不再覆盖状态
            if isinstance(ver, int):
                last = self._last_ver.get(model, 0)
                if ver <= last:
                    return
                self._last_ver[model] = ver
            events = (obj.get("payload") or {}).get("events") or []
            part = {}
            for e in events[:MAX_EVENTS]:
                content = e.get("content") or {}
                part[e.get("eid")] = Island(model, e.get("eid"), e.get("type", "media"),
                                            e.get("created", now_ms()), content)
            old_part = self.objects.get(model, {})
            self.objects[model] = part
            for e in part:
                oid = f"{model}:{e}"
                old = old_part.get(e)
                if old is not None and (old.content.get("title") != part[e].content.get("title")):
                    # 同一 eid 换歌：旧封面作废，重新要
                    self.covers.pop(oid, None)
                    self._cover_asked.pop(oid, None)
                    self._cover_denied.discard(oid)
                if oid not in self.covers:
                    self.request_cover(model, e)
            for e, isl in part.items():
                if isl.type != "media" or not isl.content.get("title"):
                    continue
                pending = self._pending_lyrics.pop(f"{model}:{e}", None)
                if pending:
                    pc_lyrics.save_cached(isl.content, pending)
                    self.on_event("lyrics", model, e, pc_lyrics.lyric_path(isl.content))
                self._maybe_request_lyrics(model, e, isl.content)
            self.on_event("refresh")

        elif cmd == CMD_DEL:
            self.objects.get(model, {}).pop(eid, None)
            self.on_event("refresh")

        elif cmd == CMD_GET:
            self._reply_get(model, eid, obj.get("payload") or {}, ip)

        elif cmd == CMD_PUT:
            self._assemble_put(model, eid, obj.get("payload") or {})

        elif cmd == CMD_OTA:
            payload = obj.get("payload") or {}
            action = payload.get("action", "")
            if model == self.model:
                self._on_ota_received(obj, payload, action, ip)

        elif cmd == CMD_WANT_LATEST:
            self._on_want_latest(model, ip, obj.get("name"), proto_i)

        elif cmd == CMD_ACK:
            self._on_ack(obj, ip)

    def _touch(self, model, ip, name=None):
        p = self.peers.setdefault(model, {"name": "", "ip": ip, "seen": 0})
        p["ip"] = ip
        p["seen"] = time.time()
        if name:
            p["name"] = name
        self.on_event("refresh")

    # ---------- get / put（封面 / 歌词） ----------

    def _maybe_request_lyrics(self, model, eid, content):
        """收到 media 岛后请求歌词；每首歌每端请求一次，失败短时间不再问。"""
        if not isinstance(content, dict) or not content.get("title"):
            return
        if pc_lyrics.load_cached(content):
            return
        sk = pc_lyrics.content_song_key(content)
        key = f"{model}:{eid}:{sk}"
        now = time.time()
        denied_until = self._lyrics_denied.get(key, 0.0)
        if now < denied_until:
            return
        if now - self._lyrics_asked.get(key, 0.0) < 8.0:
            return
        self._lyrics_asked[key] = now
        env = {"cmd": CMD_GET, "model": model, "eid": eid,
               "payload": {"parts": ["lyrics"]}, "proto": PROTO_VERSION}
        peer = self.peers.get(model) or {}
        ip = peer.get("ip")
        if ip:
            self._send_proto(env, ip)
        else:
            self._send_proto(env)

    def _reply_get(self, target_model, eid, payload, ip):
        if not eid:
            return
        parts = payload.get("parts") if isinstance(payload, dict) else None
        if not isinstance(parts, list) or not parts:
            parts = ["cover"]
        for part in parts:
            if part == "cover":
                self._reply_cover(target_model, eid, ip)
            elif part == "lyrics":
                self._reply_lyrics(target_model, eid, ip)
            else:
                self._send_put_error(target_model, eid, str(part), "unsupported", ip)

    def _send_put_error(self, target_model, eid, part, error, ip):
        env = {"cmd": CMD_PUT, "model": target_model, "eid": eid,
               "payload": {"part": part, "error": error}}
        if ip:
            self._send_proto(env, ip)
        else:
            self._send_proto(env)

    def _reply_lyrics(self, target_model, eid, ip):
        """对端 get lyrics：只由岛的源设备回 put；没有缓存就异步拉取后回复。"""
        if target_model != self.model:
            self._send_put_error(target_model, eid, "lyrics", "unsupported", ip)
            return
        obj = self.objects.get(self.model, {}).get(eid)
        if obj is None or obj.type != "media":
            self._send_put_error(self.model, eid, "lyrics", "not_found", ip)
            return
        content = dict(obj.content or {})
        text = pc_lyrics.load_cached(content)
        if text:
            self._send_put_lyrics(self.model, eid, text, ip)
            return
        if not content.get("title"):
            self._send_put_error(self.model, eid, "lyrics", "not_found", ip)
            return
        job_key = f"{eid}:{ip}"
        with self._lyrics_lock:
            if job_key in self._lyrics_reply_inflight:
                return
            self._lyrics_reply_inflight.add(job_key)

        def work():
            try:
                got = pc_lyrics.fetch_and_store(content)
                if got:
                    self._send_put_lyrics(self.model, eid, got[0], ip)
                else:
                    self._send_put_error(self.model, eid, "lyrics", "not_found", ip)
            except Exception as e:
                self.on_event("log", f"歌词拉取失败: {e}")
                self._send_put_error(self.model, eid, "lyrics", "not_found", ip)
            finally:
                with self._lyrics_lock:
                    self._lyrics_reply_inflight.discard(job_key)

        threading.Thread(target=work, name="lyrics-reply", daemon=True).start()

    def _send_put_lyrics(self, model, eid, text, ip):
        raw = pc_lyrics.normalize_lyrics(text).encode("utf-8")
        if not raw or len(raw) > 512 * 1024:
            return
        b64 = base64.b64encode(raw).decode("ascii")
        chunks = [b64[i:i + CHUNK] for i in range(0, len(b64), CHUNK)] or [""]
        total = len(chunks)
        msgid = f"{eid}-lyrics"
        for idx, ch in enumerate(chunks):
            payload = {
                "part": "lyrics", "mime": "text/plain; charset=utf-8", "size": len(raw),
                "data": ch, "msgId": msgid, "idx": idx, "total": total,
            }
            env = {"cmd": CMD_PUT, "model": model, "eid": eid, "payload": payload}
            self._send_proto(env, ip)
            time.sleep(0.002)
        self.on_event("log", f"→ 歌词已发送 {msgid}（{total} 片，{len(raw)}B）")

    def _reply_cover(self, target_model, eid, ip):
        """对端 get：如果这个岛有封面就回 put"""
        raw = None
        if target_model == self.model:
            if self.my_cover_bytes:
                raw = self.my_cover_bytes
            elif self.my_cover_path:
                try:
                    raw = open(self.my_cover_path, "rb").read()
                except OSError:
                    raw = None
        if not raw:
            return
        if len(raw) > 512 * 1024:
            return
        b64 = base64.b64encode(raw).decode("ascii")
        chunks = [b64[i:i + CHUNK] for i in range(0, len(b64), CHUNK)] or [""]
        total = len(chunks)
        msgid = "%s-cover" % eid
        mime = "image/png" if (self.my_cover_path or "").lower().endswith(".png") else "image/jpeg"
        for idx, ch in enumerate(chunks):
            payload = {"part": "cover", "mime": mime, "size": len(raw), "data": ch,
                       "msgId": msgid, "idx": idx, "total": total}
            env = {"cmd": CMD_PUT, "model": self.model, "eid": eid, "payload": payload}
            self._send_proto(env)
            time.sleep(0.002)

    def _assemble_put(self, model, eid, payload):
        part = str(payload.get("part") or "cover")
        if payload.get("error"):
            if part == "cover":
                # 对端说这个岛没封面（比如 B 站视频）→ 标记，以后不再重复请求
                self._cover_denied.add(f"{model}:{eid}")
            else:
                if part == "lyrics":
                    obj = self.objects.get(model, {}).get(eid)
                    if obj is not None:
                        sk = pc_lyrics.content_song_key(obj.content)
                        self._lyrics_denied[f"{model}:{eid}:{sk}"] = time.time() + 600.0
                self.on_event("log", f"← {model} {part} 获取失败: {payload.get('error')}")
            return
        data = str(payload.get("data", ""))
        total = max(1, int(payload.get("total", 1) or 1))
        msgid = str(payload.get("msgId") or f"{eid}:{part}")
        if total <= 1:
            self._store_blob(model, eid, part, data)
            return
        buf = self._put_buf.setdefault(
            msgid, {"total": total, "parts": {}, "part": part, "model": model, "eid": eid}
        )
        buf["parts"][int(payload.get("idx", 0))] = data
        if len(buf["parts"]) >= total:
            self._put_buf.pop(msgid, None)
            joined = "".join(str(buf["parts"].get(i, "")) for i in range(total))
            self._store_blob(buf.get("model", model), buf.get("eid", eid), buf.get("part", part), joined)

    def _store_blob(self, model, eid, part, b64):
        try:
            raw = base64.b64decode(b64)
        except Exception:
            return
        if part == "lyrics":
            text = pc_lyrics.normalize_lyrics(raw.decode("utf-8", "replace"))
            if not text.strip():
                return
            obj = self.objects.get(model, {}).get(eid)
            if obj is None:
                # put 比 all 先到：先挂着，等 all 带着 content 到达再落盘
                self._pending_lyrics[f"{model}:{eid}"] = text
                return
            path = pc_lyrics.save_cached(obj.content, text)
            if path:
                sk = pc_lyrics.content_song_key(obj.content)
                self._lyrics_denied.pop(f"{model}:{eid}:{sk}", None)
                self.on_event("log", f"← {model} 收到歌词（{len(raw)}B）")
                self.on_event("lyrics", model, eid, path)
            return
        # 封面兼容原逻辑
        self.covers[f"{model}:{eid}"] = raw
        self.on_event("refresh")

    # ---------- 反向控制 ----------
    def send_ota(self, target_model, eid, action, args=None):
        payload = {"action": action}
        if args:
            payload["args"] = args
        # ota 是点对点命令：优先单播到对端 IP（组播丢包率高，手机上偶发收不到）
        peer = self.peers.get(target_model)
        ip = peer.get("ip") if peer else None
        reliable = ip is not None and self.peer_proto.get(target_model, 0) >= PROTO_VERSION
        if reliable:
            self._ota_seq += 1
            req_id = f"{self.model}-{int(time.time() * 1000):x}-{self._ota_seq}"
            env = {
                "cmd": CMD_OTA, "model": target_model, "eid": eid,
                "payload": payload, "proto": PROTO_VERSION, "reqId": req_id,
            }
            self._send_proto(env, ip)
            now = time.time()
            self._pending_ota[req_id] = {
                "env": env, "ip": ip, "target": target_model,
                "attempts": 0, "next_at": now + ACK_RETRY_S, "created": now,
            }
            self.on_event("log", f"→ ota {action} ({target_model}:{eid}) 单播，等待 ACK")
            return
        env = {"cmd": CMD_OTA, "model": target_model, "eid": eid, "payload": payload}
        if ip:
            self._send_proto(env, ip)
        else:
            self._send_proto(env)
        self.on_event("log", f"→ ota {action} ({target_model}:{eid}) " +
                      (f"unicast {ip}" if ip else "multicast(未知IP)"))


# ================= UI =================

class App:
    def __init__(self, root):
        self.root = root
        root.title("岛际通 · PC 端")
        root.geometry("760x720")

        self.q = queue.Queue()
        self.client = IslandSyncPC(name="我的电脑", on_event=self._post)

        # 顶部：身份
        top = ttk.Frame(root, padding=8)
        top.pack(fill="x")
        ttk.Label(top, text=f"本机  {self.client.model} · {self.client.name}").pack(side="left")
        self.peer_lbl = ttk.Label(top, text="在线 0")
        self.peer_lbl.pack(side="right")

        # 我的岛
        mine = ttk.LabelFrame(root, text="我的岛（电脑端播放）", padding=8)
        mine.pack(fill="x", padx=8)
        row = ttk.Frame(mine); row.pack(fill="x")
        ttk.Label(row, text="歌名").pack(side="left")
        self.title_var = tk.StringVar(value="电脑里的歌")
        ttk.Entry(row, textvariable=self.title_var, width=18).pack(side="left", padx=4)
        ttk.Label(row, text="歌手").pack(side="left")
        self.artist_var = tk.StringVar(value="PC")
        ttk.Entry(row, textvariable=self.artist_var, width=14).pack(side="left", padx=4)
        ttk.Button(row, text="发布", command=self.publish).pack(side="left", padx=6)

        row2 = ttk.Frame(mine); row2.pack(fill="x", pady=(6, 0))
        ttk.Label(row2, text="进度").pack(side="left")
        self.progress = tk.IntVar(value=20)
        ttk.Scale(row2, from_=0, to=100, variable=self.progress, orient="horizontal",
                  length=280, command=self.on_progress).pack(side="left", padx=4)
        ttk.Button(row2, text="播放/暂停", command=self.toggle).pack(side="left", padx=4)
        ttk.Button(row2, text="结束", command=self.stop).pack(side="left", padx=4)

        row3 = ttk.Frame(mine); row3.pack(fill="x", pady=(6, 0))
        ttk.Label(row3, text="封面").pack(side="left")
        self.cover_var = tk.StringVar(value="（未选择）")
        ttk.Label(row3, textvariable=self.cover_var, width=44).pack(side="left", padx=4)
        ttk.Button(row3, text="选择…", command=self.pick_cover).pack(side="left")
        self.playing = False

        # 对端的岛
        remote = ttk.LabelFrame(root, text="收到的岛（点选后可反向控制）", padding=8)
        remote.pack(fill="both", expand=False, padx=8, pady=8)
        cols = ("model", "title", "artist", "progress", "playing")
        self.tree = ttk.Treeview(remote, columns=cols, show="headings", height=7)
        for c, w in zip(cols, (150, 180, 140, 70, 70)):
            self.tree.heading(c, text={"model": "设备", "title": "歌名", "artist": "歌手",
                                       "progress": "进度", "playing": "播放"}[c])
            self.tree.column(c, width=w, anchor="w")
        self.tree.pack(fill="x")
        self.tree.bind("<<TreeviewSelect>>", self.on_select)

        ctl = ttk.Frame(remote); ctl.pack(fill="x", pady=(6, 0))
        for label, act in (("⏮", "prev"), ("⏯", "toggle"), ("⏭", "next"),
                           ("退出岛", "dismiss")):
            ttk.Button(ctl, text=label, width=6,
                       command=lambda a=act: self.send_ota(a)).pack(side="left", padx=2)

        # 对端设备
        peers = ttk.LabelFrame(root, text="设备", padding=8)
        peers.pack(fill="x", padx=8)
        self.peer_tree = ttk.Treeview(peers, columns=("model", "name", "age"),
                                      show="headings", height=4)
        for c, w in zip(("model", "name", "age"), (160, 200, 80)):
            self.peer_tree.heading(c, text={"model": "model", "name": "名称", "age": "最近"}[c])
            self.peer_tree.column(c, width=w, anchor="w")
        self.peer_tree.pack(fill="x")

        # 日志
        logf = ttk.LabelFrame(root, text="日志", padding=4)
        logf.pack(fill="both", expand=True, padx=8, pady=8)
        self.log = tk.Text(logf, height=8, state="disabled")
        self.log.pack(fill="both", expand=True)

        self.selected = None
        self.root.after(200, self._pump)
        self._last_all = 0

    # ---------- 事件 ----------
    def _post(self, kind, *args):
        self.q.put((kind, args))

    def _pump(self):
        while True:
            try:
                kind, args = self.q.get_nowait()
            except queue.Empty:
                break
            if kind == "log":
                self._append_log(args[0])
            elif kind == "refresh":
                self._refresh()
            elif kind == "ota":
                self._append_log(f"← ota {args[0]}（{args[1]}）")
        self.root.after(300, self._pump)

    def _append_log(self, text):
        self.log.configure(state="normal")
        self.log.insert("end", f"[{time.strftime('%H:%M:%S')}] {text}\n")
        self.log.see("end")
        self.log.configure(state="disabled")

    def _refresh(self):
        c = self.client
        now = time.time()
        self.peer_lbl.configure(text=f"在线 {sum(1 for p in c.peers.values() if now - p['seen'] < c.peer_timeout_s)}")

        self.tree.delete(*self.tree.get_children())
        for model, part in c.objects.items():
            for eid, isl in part.items():
                if model == c.model:
                    continue
                ct = isl.content
                self.tree.insert("", "end", iid=isl.id,
                                 values=(model, ct.get("title", ""), ct.get("artist", ""),
                                         f"{ct.get('progress', 0)}%",
                                         "播放中" if ct.get("playing", True) else "已暂停"))
        self.peer_tree.delete(*self.peer_tree.get_children())
        for model, p in sorted(c.peers.items(), key=lambda kv: -kv[1]["seen"]):
            age = now - p["seen"]
            self.peer_tree.insert("", "end", values=(model, p["name"] or "-",
                                                     f"{age:.0f}s" if age < 60 else f"{age/60:.0f}m"))

        # 远程媒体会话活跃时，PC 不该再发自己的 all（这里是简化处理）

    # ---------- 动作 ----------
    def publish(self):
        if self.client.my_eid:
            self.client.delete_media()
        self.client.create_media(self.title_var.get(), self.artist_var.get(),
                                 dur_ms=3 * 60 * 1000,
                                 progress_pct=self.progress.get(),
                                 playing=True,
                                 cover_path=getattr(self, "cover_path", None))
        self.playing = True
        self._append_log("已发布")

    def on_progress(self, _=None):
        if self.client.my_eid:
            self.client.update_media(progress_pct=self.progress.get())

    def toggle(self):
        self.playing = not self.playing
        self.client.update_media(playing=self.playing)
        self._append_log(f"播放 = {self.playing}")

    def stop(self):
        self.client.delete_media()
        self.playing = False

    def pick_cover(self):
        p = filedialog.askopenfilename(filetypes=[("图片", "*.jpg *.jpeg *.png")])
        if p:
            self.cover_path = p
            self.cover_var.set(p.split("/")[-1].split("\\")[-1])

    def on_select(self, _=None):
        sel = self.tree.selection()
        self.selected = sel[0] if sel else None

    def send_ota(self, action):
        if not self.selected:
            messagebox.showinfo("提示", "先在列表里选一个岛")
            return
        model, eid = self.selected.split(":", 1)
        self.client.send_ota(model, eid, action)


if __name__ == "__main__":
    # 直接运行 pc_island.py 时也启动新的 PC 界面（pc_music.MusicPCUI）
    from pc_music import main as run_pc_ui

    run_pc_ui()





