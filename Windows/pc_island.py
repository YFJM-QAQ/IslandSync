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

# ---------------- 协议常量 ----------------
GROUP = "239.255.42.99"
PORT = 55556

CMD_ALL, CMD_DEL = "all", "del"
CMD_GET, CMD_PUT, CMD_OTA = "get", "put", "ota"

TYPES = {"media", "call", "notify", "nav", "timer"}
PARTS = {"cover", "lyrics"}
ACTIONS = {"play", "pause", "toggle", "next", "prev", "stop", "seek", "dismiss", "volume", "mute"}

PEER_TIMEOUT_S = 8.0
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
    "advanced_on": False, "dev_on": False,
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

    for key in ("notify_on", "collect_on", "multicast_on", "advanced_on", "dev_on"):
        data[key] = bool(data.get(key, True if key in ("notify_on", "collect_on", "multicast_on") else False))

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
        self.peers = {}            # model -> {"name","ip","seen"}
        self.covers = {}           # "model:eid" -> bytes
        self._cover_asked = {}     # "model:eid" -> 上次请求时间
        self._cover_denied = set()  # 对端回过 error 的（没有封面），别再问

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
        save_pc_settings(self.settings)
        return True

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

    # ---------- 发 ----------
    def _next_ver(self):
        self.ver += 1
        self._ver_dirty += 1
        if self._ver_dirty >= 16:
            self._ver_dirty = 0
            self.settings["ver"] = self.ver
            save_pc_settings(self.settings)
        return self.ver

    def send_all(self):
        events = []
        for isl in self.objects.get(self.model, {}).values():
            if len(events) >= MAX_EVENTS:
                break
            events.append({
                "eid": isl.eid, "type": isl.type, "created": isl.created,
                "content": isl.content,
            })
        self._send_env(CMD_ALL, ver=self._next_ver(), payload={"events": events})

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
    def create_media(self, title, artist, dur_ms, progress_pct, playing, cover_path=None, cover_bytes=None):
        # 换歌：先把上一首结束掉（否则旧的 eid 会一直留在 objects 里，每次 all 都把它带上）
        if self.my_eid:
            self.delete_media()
        self.my_eid = "%04x" % (int(time.time() * 1000) & 0xFFFF)
        self.my_cover_path = cover_path
        self.my_cover_bytes = cover_bytes
        content = {
            "title": title, "artist": artist,
            "progress": progress_pct, "playing": playing,
            "pos": int(dur_ms * progress_pct / 100), "dur": dur_ms,
        }
        isl = Island(self.model, self.my_eid, "media", now_ms(), content)
        self.objects.setdefault(self.model, {})[self.my_eid] = isl
        self.my_content = content
        self.send_all()
        self.on_event("log", f"已发布岛 {isl.id}")

    def update_media(self, progress_pct=None, playing=None, title=None, artist=None):
        if self.my_eid is None or self.my_content is None:
            return
        c = self.my_content
        if title is not None:
            c["title"] = title
        if artist is not None:
            c["artist"] = artist
        if progress_pct is not None:
            c["progress"] = progress_pct
            c["pos"] = int(c.get("dur", 0) * progress_pct / 100)
        if playing is not None:
            c["playing"] = playing
        isl = self.objects[self.model][self.my_eid]
        isl.content = c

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
        # 通告类命令里 model 是"发送方"；get/put/ota 里 model 是"目标方"
        if cmd in (CMD_ALL, CMD_DEL):
            if model == self.model:
                return          # 自己的回环
            self._touch(model, ip, obj.get("name"))

        eid = obj.get("eid")

        if cmd == CMD_ALL:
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
            self.on_event("refresh")

        elif cmd == CMD_DEL:
            self.objects.get(model, {}).pop(eid, None)
            self.on_event("refresh")

        elif cmd == CMD_GET:
            self._reply_cover(model, eid, ip)

        elif cmd == CMD_PUT:
            self._assemble_put(model, eid, obj.get("payload") or {})

        elif cmd == CMD_OTA:
            payload = obj.get("payload") or {}
            action = payload.get("action", "")
            if model == self.model:
                self.on_event("ota", action, payload)

    def _touch(self, model, ip, name=None):
        p = self.peers.setdefault(model, {"name": "", "ip": ip, "seen": 0})
        p["ip"] = ip
        p["seen"] = time.time()
        if name:
            p["name"] = name
        self.on_event("refresh")

    # ---------- 封面 ----------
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
        if payload.get("error"):
            # 对端说这个岛没封面（比如 B 站视频）→ 标记，以后不再重复请求
            self._cover_denied.add(f"{model}:{eid}")
            return
        data = payload.get("data", "")
        total = int(payload.get("total", 1))
        msgid = payload.get("msgId", "")
        if total <= 1:
            self._store_cover(model, eid, data)
            return
        buf = self._put_buf.setdefault(msgid, {"total": total, "parts": {}})
        buf["parts"][int(payload.get("idx", 0))] = data
        if len(buf["parts"]) >= total:
            self._put_buf.pop(msgid, None)
            self._store_cover(model, eid, "".join(buf["parts"][i] for i in range(total)))

    _put_buf = {}

    def _store_cover(self, model, eid, b64):
        try:
            raw = base64.b64decode(b64)
            self.covers[f"{model}:{eid}"] = raw
            self.on_event("refresh")
        except Exception:
            pass

    # ---------- 反向控制 ----------
    def send_ota(self, target_model, eid, action, args=None):
        payload = {"action": action}
        if args:
            payload["args"] = args
        env = {"cmd": CMD_OTA, "model": target_model, "eid": eid, "payload": payload}
        # ota 是点对点命令：优先单播到对端 IP（组播丢包率高，手机上偶发收不到）
        peer = self.peers.get(target_model)
        ip = peer.get("ip") if peer else None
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





