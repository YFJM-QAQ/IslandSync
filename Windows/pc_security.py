"""岛际通 2.0 安全层（PC 端，与 Android SecureTransport.kt 对齐）。

- 设备身份：EC P-256 密钥对
- 房间：32 字节 AES-256 房间密钥；普通 all/del/get/put/ota 帧使用 AES-GCM 加密
- 配对：ECDH 派生 pairKey，6 位 SAS 验证码，确认后 pairKey 加密下发 roomKey
"""

import base64
import hashlib
import hmac
import json
import os
import secrets

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

SEC_FILE = os.path.join(os.path.expanduser("~"), ".islandsync_sec.json")
ROOM_FILE = os.path.join(os.path.expanduser("~"), ".islandsync_room.key")


class SecurityStore:
    def __init__(self):
        self._priv = None
        self._pub = None
        self.room_key = None
        self.pairs = {}
        self._load()

    def _load(self):
        try:
            if os.path.isfile(SEC_FILE):
                with open(SEC_FILE, "r", encoding="utf-8") as f:
                    data = json.load(f)
                self._priv = serialization.load_der_private_key(
                    base64.b64decode(data["priv"]), password=None
                )
                self._pub = self._priv.public_key()
                self.pairs = data.get("pairs", {})
            else:
                self._priv = ec.generate_private_key(ec.SECP256R1())
                self._pub = self._priv.public_key()
                self._save()
        except Exception:
            self._priv = ec.generate_private_key(ec.SECP256R1())
            self._pub = self._priv.public_key()
            self.pairs = {}
            self._save()
        try:
            if os.path.isfile(ROOM_FILE):
                raw = open(ROOM_FILE, "rb").read()
                if len(raw) == 32:
                    self.room_key = raw
        except Exception:
            self.room_key = None

    def _save(self):
        if self._priv is None or self._pub is None:
            return
        priv_der = self._priv.private_bytes(
            serialization.Encoding.DER,
            serialization.PrivateFormat.PKCS8,
            serialization.NoEncryption(),
        )
        pub_der = self._pub.public_bytes(
            serialization.Encoding.DER,
            serialization.PublicFormat.SubjectPublicKeyInfo,
        )
        data = {
            "priv": base64.b64encode(priv_der).decode("ascii"),
            "pub": base64.b64encode(pub_der).decode("ascii"),
            "pairs": self.pairs,
        }
        with open(SEC_FILE, "w", encoding="utf-8") as f:
            json.dump(data, f)

    def public_key_b64(self):
        der = self._pub.public_bytes(
            serialization.Encoding.DER,
            serialization.PublicFormat.SubjectPublicKeyInfo,
        )
        return base64.b64encode(der).decode("ascii")

    def has_room(self):
        return self.room_key is not None and len(self.room_key) == 32

    def generate_room_key(self):
        self.room_key = secrets.token_bytes(32)
        return self.room_key

    def set_room_key(self, key):
        if key and len(key) == 32:
            self.room_key = key
            self.save_room_key()

    def clear_room(self):
        """退出房间：清除内存与磁盘中的房间密钥，并清空配对记录。"""
        self.room_key = None
        self.pairs.clear()
        self._save()
        try:
            os.remove(ROOM_FILE)
        except FileNotFoundError:
            pass

    def save_room_key(self):
        if self.room_key:
            with open(ROOM_FILE, "wb") as f:
                f.write(self.room_key)

    def add_pair(self, model, pub_b64):
        self.pairs[model] = pub_b64
        self._save()

    def derive_shared(self, peer_pub_b64):
        try:
            peer_der = base64.b64decode(peer_pub_b64)
            peer = serialization.load_der_public_key(peer_der)
            return self._priv.exchange(ec.ECDH(), peer)
        except Exception:
            return None

    @staticmethod
    def _hmac(key, data):
        return hmac.new(key, data, hashlib.sha256).digest()

    @classmethod
    def derive_pair_key(cls, shared, init_nonce, resp_nonce):
        prk = cls._hmac(bytes(32), shared)
        return cls._hmac(prk, init_nonce + resp_nonce + b"islandsync/2.0/pair")

    @staticmethod
    def sas(pair_key):
        h = hashlib.sha256(pair_key + b"sas").digest()
        n = int.from_bytes(h[:4], "big") & 0x7FFFFFFF
        return "%06d" % (n % 1000000)

    @staticmethod
    def confirm_mac(pair_key, sid):
        return base64.b64encode(
            hmac.new(pair_key, ("confirm|" + sid).encode("utf-8"), hashlib.sha256).digest()
        ).decode("ascii")

    @staticmethod
    def _encrypt(key, plain):
        iv = secrets.token_bytes(12)
        ct = AESGCM(key).encrypt(iv, plain, None)
        return base64.b64encode(iv + ct).decode("ascii")

    @staticmethod
    def _decrypt(key, b64):
        try:
            raw = base64.b64decode(b64)
            if len(raw) < 28:
                return None
            iv, ct = raw[:12], raw[12:]
            return AESGCM(key).decrypt(iv, ct, None)
        except Exception:
            return None

    def seal_room(self, text):
        if not self.has_room():
            return None
        return self._encrypt(self.room_key, text.encode("utf-8"))

    def open_room(self, b64):
        if not self.has_room():
            return None
        pt = self._decrypt(self.room_key, b64)
        return pt.decode("utf-8") if pt is not None else None

    def seal_with_pair_key(self, pair_key, text):
        return self._encrypt(pair_key, text.encode("utf-8"))

    def open_with_pair_key(self, pair_key, b64):
        pt = self._decrypt(pair_key, b64)
        return pt.decode("utf-8") if pt is not None else None
