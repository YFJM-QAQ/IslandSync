#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""PC 端“搜索设备 / 配对”窗口（协议 2.0）。"""

import base64
import json
import os
import secrets
import socket
import threading
import time
import tkinter as tk

PAIR_PORT = 55557


class PairingWindow:
    def __init__(self, parent, security, model="PC", name="我的电脑", on_success=None):
        self.security = security
        self.model = model
        self.name = name
        self.on_success = on_success
        self.top = tk.Toplevel(parent)
        self.top.title("配对设备")
        self.top.geometry("430x520")
        self.top.configure(bg="#F5F5F7")
        self.top.protocol("WM_DELETE_WINDOW", self.close)

        self.peers = {}
        self.peer_ip = {}
        self.sid = ""
        self.peer_model = ""
        self.peer_name = ""
        self.peer_pk = ""
        self.peer_ip_addr = ""
        self.peer_has_room = False
        self.initiator = False
        self.local_nonce = b""
        self.remote_nonce = b""
        self.pair_key = None
        self.local_confirmed = False
        self.peer_confirmed = False
        self.pending_since = 0.0
        self._pair_req_msg = None
        self._grant_msg = None
        self._last_req = 0.0
        self._last_confirm = 0.0
        self._last_grant = 0.0
        self.phase = "SEARCH"
        self.code = None
        self.message = None
        self.running = True
        self._last_offer = 0.0
        self.sock = None
        self._last_ui_peers = []

        self.title_var = tk.StringVar(value="正在搜索同网段设备…")
        self.code_var = tk.StringVar(value="")
        self.msg_var = tk.StringVar(value="")
        self._build()
        self._open_socket()
        self.thread = threading.Thread(target=self._loop, daemon=True)
        self.thread.start()
        self._tick()

    def _build(self):
        tk.Label(self.top, text="配对设备", bg="#F5F5F7", fg="#111",
                 font=("Segoe UI", 15, "bold")).pack(anchor="w", padx=20, pady=(18, 4))
        tk.Label(self.top, text="同一 Wi-Fi 下，另一台设备也打开“搜索设备 / 配对”",
                 bg="#F5F5F7", fg="#666", font=("Segoe UI", 9)).pack(anchor="w", padx=20)
        if self.security.has_room():
            tk.Label(self.top, text="本机已在房间中，只能配对尚未加入房间的设备",
                     bg="#F5F5F7", fg="#666", font=("Segoe UI", 9)).pack(anchor="w", padx=20, pady=(2, 0))
        tk.Label(self.top, textvariable=self.title_var, bg="#F5F5F7", fg="#666",
                 font=("Segoe UI", 9)).pack(anchor="w", padx=20, pady=(8, 0))
        self.listbox = tk.Listbox(self.top, height=7, font=("Segoe UI", 10),
                                  bg="white", fg="#111", selectbackground="#DCE7FA",
                                  relief="flat", highlightthickness=0)
        self.listbox.pack(fill="x", padx=20, pady=(8, 6))
        self.listbox.bind("<<ListboxSelect>>", lambda e: self._update_selection())
        self.pair_btn = tk.Button(self.top, text="配对选中的设备", command=self.select_selected,
                                  bg="#0A59F7", fg="white", relief="flat", bd=0,
                                  activebackground="#0A59F7", activeforeground="white",
                                  cursor="hand2", font=("Segoe UI", 10), pady=7)
        self.pair_btn.pack(fill="x", padx=20, pady=4)
        self.code_label = tk.Label(self.top, textvariable=self.code_var, bg="#F5F5F7", fg="#0A59F7",
                                   font=("Segoe UI", 28, "bold"))
        self.code_label.pack(pady=(10, 0))
        btn_row = tk.Frame(self.top, bg="#F5F5F7")
        btn_row.pack(fill="x", padx=20, pady=(8, 0))
        self.confirm_btn = tk.Button(btn_row, text="确认配对", command=self.confirm,
                                     bg="#0A59F7", fg="white", relief="flat", bd=0,
                                     cursor="hand2", font=("Segoe UI", 10), pady=7)
        self.confirm_btn.pack(side="left", expand=True, fill="x", padx=(0, 4))
        self.cancel_btn = tk.Button(btn_row, text="取消", command=self.cancel,
                                    bg="#E5E7EB", fg="#111", relief="flat", bd=0,
                                    cursor="hand2", font=("Segoe UI", 10), pady=7)
        self.cancel_btn.pack(side="left", expand=True, fill="x", padx=(4, 0))
        tk.Label(self.top, textvariable=self.msg_var, bg="#F5F5F7", fg="#666",
                 font=("Segoe UI", 9), wraplength=390, justify="left").pack(anchor="w", padx=20, pady=4)
        tk.Button(self.top, text="关闭", command=self.close, bg="#E5E7EB", fg="#111",
                  relief="flat", bd=0, cursor="hand2", font=("Segoe UI", 10), pady=7).pack(
            side="bottom", fill="x", padx=20, pady=12)
        self._refresh_controls()

    def _open_socket(self):
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        s.settimeout(0.4)
        try:
            s.bind(("", PAIR_PORT))
        except OSError as e:
            self.message = f"无法打开配对端口：{e}"
            self.msg_var.set(self.message)
        self.sock = s

    def _offer_json(self):
        return json.dumps({
            "cmd": "offer", "model": self.model, "name": self.name,
            "pk": self.security.public_key_b64(),
            "hasRoom": self.security.has_room(), "ts": int(time.time() * 1000),
        }, ensure_ascii=False, separators=(",", ":"))

    def _loop(self):
        buf = bytearray(8192)
        while self.running:
            now = time.time()
            if now - self._last_offer >= 1.0:
                self._last_offer = now
                try:
                    self.sock.sendto(self._offer_json().encode("utf-8"), ("255.255.255.255", PAIR_PORT))
                except OSError:
                    pass
            try:
                data, addr = self.sock.recvfrom(8192)
                text = data.decode("utf-8", errors="ignore")
                self._handle(text, addr[0], addr[1])
            except socket.timeout:
                pass
            except OSError:
                if not self.running:
                    break
            except Exception:
                pass
            if self.pending_since and now - self.pending_since > 180:
                if self.sid:
                    self._send({"cmd": "pair_cancel", "sid": self.sid}, self.peer_ip_addr)
                self._reset("配对超时，请重试")
            # UDP 可能丢包：等待 ack / 对方确认 / roomKey 时定时重发
            if self.phase == "WAIT" and self._pair_req_msg and now - self._last_req >= 1.0:
                self._last_req = now
                self._send(self._pair_req_msg, self.peer_ip_addr)
            if self.local_confirmed and not self.peer_confirmed and self.phase == "CONFIRM" and now - self._last_confirm >= 0.8:
                self._last_confirm = now
                key = self.pair_key
                if key is not None:
                    self._send({"cmd": "pair_confirm", "sid": self.sid,
                                "mac": self.security.confirm_mac(key, self.sid)}, self.peer_ip_addr)
            if self._grant_msg and self.phase != "SUCCESS" and now - self._last_grant >= 0.8:
                self._last_grant = now
                self._send(self._grant_msg, self.peer_ip_addr)
            # 清理 10 秒没刷新的 offer
            self.peers = {k: v for k, v in self.peers.items() if now - v.get("seen", 0) < 10}
            self._schedule_ui()

    def _schedule_ui(self):
        # Tk 控件必须由主线程更新；用 after 轮询状态最稳妥
        pass

    def _tick(self):
        if not self.running:
            return
        self._sync_ui()
        self.top.after(150, self._tick)

    def _sync_ui(self):
        peers = list(self.peers.values())
        names = [f"{p['name']}  ({p['model']})" + ("  · 已在房间" if p["hasRoom"] else "") for p in peers]
        if names != self._last_ui_peers:
            sel = self.listbox.curselection()
            self.listbox.delete(0, "end")
            for n in names:
                self.listbox.insert("end", n)
            self._last_ui_peers = names
            if sel and sel[0] < len(names):
                self.listbox.select_set(sel[0])
        if self.phase == "SEARCH":
            self.title_var.set("找到设备后点击配对；两台设备都要打开此窗口" if names else "正在搜索同网段设备…")
            self.code_var.set("")
        elif self.phase == "WAIT":
            self.title_var.set("等待对方响应…")
            self.code_var.set("")
        elif self.phase in ("CODE", "CONFIRM"):
            self.title_var.set(f"正在与 {self.peer_name} 配对")
            self.code_var.set(self.code or "")
            self.msg_var.set("请确认两台设备显示相同验证码后再点“确认配对”")
        elif self.phase == "SUCCESS":
            self.title_var.set("配对成功")
            self.code_var.set("")
            self.msg_var.set("两台设备已加入同一个加密房间，关闭本窗口后即可同步媒体。")
        elif self.phase == "ERROR":
            self.title_var.set("配对失败")
            self.code_var.set("")
            self.msg_var.set(self.message or "")
        self._refresh_controls()

    def _refresh_controls(self):
        searching = self.phase == "SEARCH"
        self.pair_btn.configure(state="normal" if (searching and self.peers) else "disabled")
        self.confirm_btn.configure(state="normal" if self.phase == "CODE" else "disabled")
        self.cancel_btn.configure(state="normal" if self.phase in ("WAIT", "CODE", "CONFIRM") else "disabled")

    def _update_selection(self):
        self._refresh_controls()

    def select_selected(self):
        sel = self.listbox.curselection()
        if not sel:
            return
        peers = list(self.peers.values())
        if sel[0] >= len(peers):
            return
        self.select_peer(peers[sel[0]]["model"])

    def _send(self, obj, ip=None):
        if self.sock is None:
            return
        try:
            data = json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            self.sock.sendto(data, (ip or "255.255.255.255", PAIR_PORT))
        except OSError:
            pass

    def _handle(self, text, ip, port):
        try:
            obj = json.loads(text)
        except Exception:
            return
        cmd = obj.get("cmd")
        model = obj.get("model", "")
        if cmd == "offer":
            if not model or model == self.model:
                return
            self.peers[model] = {
                "model": model, "name": obj.get("name", model),
                "pk": obj.get("pk", ""), "hasRoom": bool(obj.get("hasRoom", False)),
                "ip": ip, "seen": time.time(),
            }
        elif cmd == "pair_req":
            self._on_pair_req(obj, ip, port)
        elif cmd == "pair_ack":
            self._on_pair_ack(obj)
        elif cmd == "pair_confirm":
            self._on_pair_confirm(obj)
        elif cmd == "pair_grant":
            self._on_pair_grant(obj)
        elif cmd == "pair_ok":
            self._on_pair_ok(obj)
        elif cmd in ("pair_cancel", "pair_reject"):
            if obj.get("sid") == self.sid:
                self._reset(obj.get("reason") or "对方取消了配对")

    def select_peer(self, model):
        p = self.peers.get(model)
        if not p:
            return
        if self.security.has_room() and p.get("hasRoom"):
            self.phase = "ERROR"
            self.message = "两台设备都已在房间中；如需重新配对，请先重置其中一台的房间"
            self._sync_ui()
            return
        self.sid = base64.b64encode(secrets.token_bytes(8)).decode("ascii")
        self.peer_model = model
        self.peer_name = p["name"]
        self.peer_pk = p["pk"]
        self.peer_ip_addr = p["ip"]
        self.peer_has_room = bool(p.get("hasRoom"))
        self.initiator = True
        self.local_nonce = secrets.token_bytes(16)
        self.remote_nonce = b""
        self.pair_key = None
        self.local_confirmed = False
        self.peer_confirmed = False
        self._grant_msg = None
        self.pending_since = time.time()
        self.phase = "WAIT"
        self._pair_req_msg = {
            "cmd": "pair_req", "sid": self.sid, "model": self.model, "name": self.name,
            "pk": self.security.public_key_b64(),
            "nonce": base64.b64encode(self.local_nonce).decode("ascii"),
            "hasRoom": self.security.has_room(),
        }
        self._last_req = time.time()
        self._send(self._pair_req_msg, self.peer_ip_addr)

    def _send_ack(self):
        self._send({
            "cmd": "pair_ack", "sid": self.sid, "model": self.model, "name": self.name,
            "pk": self.security.public_key_b64(),
            "nonce": base64.b64encode(self.local_nonce).decode("ascii"),
            "hasRoom": self.security.has_room(),
        }, self.peer_ip_addr)

    def _on_pair_req(self, obj, ip, port):
        if obj.get("model") == self.model:
            return
        sid = obj.get("sid", "")
        pk = obj.get("pk", "")
        if not sid or not pk:
            return
        if self.initiator and self.phase == "WAIT":
            return
        if self.phase in ("CODE", "CONFIRM"):
            if not self.initiator and sid == self.sid:
                self._send_ack()
            return
        if self.security.has_room() and obj.get("hasRoom"):
            self._send({"cmd": "pair_reject", "sid": sid, "reason": "双方都已在房间中"}, ip)
            return
        self.sid = sid
        self.peer_model = obj.get("model", "")
        self.peer_name = obj.get("name", self.peer_model)
        self.peer_pk = pk
        self.peer_ip_addr = ip
        self.peer_has_room = bool(obj.get("hasRoom"))
        self.initiator = False
        self.remote_nonce = base64.b64decode(obj.get("nonce", ""))
        self.local_nonce = secrets.token_bytes(16)
        self.local_confirmed = False
        self.peer_confirmed = False
        self.pending_since = time.time()
        shared = self.security.derive_shared(pk)
        if shared is None:
            return
        self.pair_key = self.security.derive_pair_key(shared, self.remote_nonce, self.local_nonce)
        self.code = self.security.sas(self.pair_key)
        self.phase = "CODE"
        self._send_ack()

    def _on_pair_ack(self, obj):
        if not self.initiator or obj.get("sid") != self.sid:
            return
        if self.phase in ("CONFIRM", "SUCCESS"):
            return
        pk = obj.get("pk", "")
        rn = base64.b64decode(obj.get("nonce", ""))
        if not pk or not rn:
            return
        self.peer_pk = pk
        self.peer_name = obj.get("name", self.peer_name)
        self.peer_has_room = bool(obj.get("hasRoom"))
        self.remote_nonce = rn
        if self.security.has_room() and self.peer_has_room:
            self._reset("双方都已在房间中")
            return
        shared = self.security.derive_shared(pk)
        if shared is None:
            self._reset("密钥协商失败")
            return
        self.pair_key = self.security.derive_pair_key(shared, self.local_nonce, self.remote_nonce)
        self.code = self.security.sas(self.pair_key)
        self._pair_req_msg = None
        self.phase = "CODE"

    def confirm(self):
        if self.phase != "CODE" or self.pair_key is None:
            return
        self.local_confirmed = True
        self.phase = "CONFIRM"
        self._last_confirm = time.time()
        self._send({
            "cmd": "pair_confirm", "sid": self.sid,
            "mac": self.security.confirm_mac(self.pair_key, self.sid),
        }, self.peer_ip_addr)
        self._maybe_grant()

    def _on_pair_confirm(self, obj):
        if self.phase == "SUCCESS":
            return
        if obj.get("sid") != self.sid or self.pair_key is None:
            return
        if obj.get("mac") != self.security.confirm_mac(self.pair_key, self.sid):
            return
        self.peer_confirmed = True
        self._maybe_grant()

    def _maybe_grant(self):
        if not (self.local_confirmed and self.peer_confirmed) or self.pair_key is None:
            return
        if self.phase == "SUCCESS":
            return
        local_has = self.security.has_room()
        # 双方都没有房间时只能由发起方生成 roomKey；两边同时生成会互相覆盖。
        if local_has and self.peer_has_room:
            self._reset("双方都已在房间中")
            return
        if local_has:
            granter_local = True
        elif self.peer_has_room:
            granter_local = False
        else:
            granter_local = self.initiator
        if not granter_local:
            return
        if not local_has:
            self.security.generate_room_key()
            self.security.save_room_key()
        room = self.security.room_key
        plain = json.dumps({"roomKey": base64.b64encode(room).decode("ascii")}, separators=(",", ":"))
        data = self.security.seal_with_pair_key(self.pair_key, plain)
        self._grant_msg = {"cmd": "pair_grant", "sid": self.sid, "data": data}
        self._last_grant = time.time()
        self._send(self._grant_msg, self.peer_ip_addr)

    def _on_pair_grant(self, obj):
        if obj.get("sid") != self.sid or self.pair_key is None:
            return
        if self.phase == "SUCCESS":
            self._send({"cmd": "pair_ok", "sid": self.sid}, self.peer_ip_addr)
            return
        plain = self.security.open_with_pair_key(self.pair_key, obj.get("data", ""))
        if plain is None:
            self._reset("房间密钥解密失败")
            return
        room = base64.b64decode(json.loads(plain).get("roomKey", ""))
        if len(room) != 32:
            self._reset("房间密钥格式错误")
            return
        self.security.set_room_key(room)
        self.security.add_pair(self.peer_model, self.peer_pk)
        self._send({"cmd": "pair_ok", "sid": self.sid}, self.peer_ip_addr)
        self._success()

    def _on_pair_ok(self, obj):
        if obj.get("sid") != self.sid:
            return
        self.security.add_pair(self.peer_model, self.peer_pk)
        self._success()

    def _success(self):
        self.pending_since = 0
        self.phase = "SUCCESS"
        self.code = None
        self.local_confirmed = False
        self.peer_confirmed = False
        self._pair_req_msg = None
        self._grant_msg = None
        if callable(self.on_success):
            try:
                self.on_success(self.peer_model, self.peer_ip_addr, self.peer_name)
            except Exception:
                pass

    def cancel(self):
        if self.sid:
            self._send({"cmd": "pair_cancel", "sid": self.sid}, self.peer_ip_addr)
        self._reset(None)

    def _reset(self, message):
        self.pending_since = 0
        self.sid = ""
        self.peer_model = ""
        self.pair_key = None
        self.local_confirmed = False
        self.peer_confirmed = False
        self._pair_req_msg = None
        self._grant_msg = None
        self.code = None
        self.phase = "ERROR" if message else "SEARCH"
        self.message = message

    def close(self):
        self.running = False
        try:
            if self.sock:
                self.sock.close()
        except OSError:
            pass
        self.sock = None
        try:
            self.top.destroy()
        except Exception:
            pass
