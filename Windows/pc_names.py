#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""PC 端机型代号 → 市场名解析（复用 Android 的 device_models.tsv）。"""

import os
import sys

_EXTRA = None


def _table_path():
    base = getattr(sys, "_MEIPASS", None)
    if base:
        p = os.path.join(base, "device_models.tsv")
        if os.path.exists(p):
            return p
    here = os.path.dirname(os.path.abspath(__file__))
    for candidate in (
        os.path.join(here, "device_models.tsv"),
        os.path.join(here, "..", "Android", "app", "src", "main", "assets", "device_models.tsv"),
    ):
        if os.path.exists(candidate):
            return candidate
    return None


def _load():
    global _EXTRA
    if _EXTRA is not None:
        return _EXTRA
    table = {}
    path = _table_path()
    if path:
        try:
            with open(path, "r", encoding="utf-8") as f:
                for line in f:
                    line = line.rstrip("\n")
                    if not line or line.startswith("#") or "\t" not in line:
                        continue
                    code, name = line.split("\t", 1)
                    code, name = code.strip(), name.strip()
                    if code and name:
                        table[code] = name
        except OSError:
            pass
    _EXTRA = table
    return table


def _looks_like_code(name, base):
    if name.lower() == base.lower():
        return True
    if any(c.isspace() for c in name) or any(ord(c) > 0x2E80 for c in name):
        return False
    return any(c.isdigit() for c in name)


def display_name(model, name=None):
    """设备显示名：优先对端上报的真名；如果上报的是代号，则查对照表。"""
    base = model.rsplit("-", 1)[0] if "-" in model else model
    mapped = _load().get(base)
    peer = (name or "").strip()
    if not peer:
        return mapped or base
    if mapped and _looks_like_code(peer, base):
        return mapped
    return peer
