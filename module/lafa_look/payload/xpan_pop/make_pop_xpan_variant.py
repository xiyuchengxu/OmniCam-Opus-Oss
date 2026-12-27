#!/usr/bin/env python3
"""Regenerate payload/xpan_pop/camera_unit_config = POP seed + XPAN registration.

2026-12-24：大师 SAT 下线。旧 payload/xpan 是在 master_sat 的 professional_case 之上叠
XPAN 的，professional_case 被改成 rear_sat 多摄 9 条、professional_hqraw_case 改成 3 路
RAW16，导致 424 上专业模式 RAW 只得到 JPEG 预览（HAL 建了 RAW 流却 0 帧）。

现在改成以 payload/pop_seed（= 原厂 + POP 的 retro 注册，professional_* 保持原厂形态）
为唯一底座，只加 XPAN 的四项注册：
  mode_operation_mode.xpan_mode = "80AC"
  mode_type_list.rear_main      += "xpan_mode"
  mode_type_list.rear_wide      += "xpan_mode"
  usecase_info.xpan_case        = 4 条 var_camera

Run from the repository root:
  python3 module/lafa_look/payload/xpan_pop/make_pop_xpan_variant.py
"""
from __future__ import annotations

import hashlib
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve()
OUT = HERE.parent / "camera_unit_config"
PAYLOAD = HERE.parent.parent            # .../payload
SEED = PAYLOAD / "pop_seed" / "camera_unit_config"

XPAN_CASE = [
    {"preview": "var_camera"},
    {"capture_raw10_fullsize": "var_camera"},
    {"raw_output": "var_camera"},
    {"capture_raw10_dol": "var_camera"},
]


def sha256(p: Path) -> str:
    return hashlib.sha256(p.read_bytes()).hexdigest()


def fail(msg: str) -> None:
    print("FAIL: " + msg, file=sys.stderr)
    raise SystemExit(1)


def logical_diff(a, b, path=""):
    out = []
    if type(a) is not type(b):
        return [(path, a, b)]
    if isinstance(a, dict):
        for k in a.keys() | b.keys():
            if k not in a:
                out.append((path + "/" + k, "<missing>", b[k]))
            elif k not in b:
                out.append((path + "/" + k, a[k], "<missing>"))
            else:
                out += logical_diff(a[k], b[k], path + "/" + k)
    elif isinstance(a, list):
        if all(not isinstance(x, (dict, list)) for x in a + b):
            ca, cb = {}, {}
            for x in map(str, a):
                ca[x] = ca.get(x, 0) + 1
            for x in map(str, b):
                cb[x] = cb.get(x, 0) + 1
            for x in ca:
                if ca[x] > cb.get(x, 0):
                    out.append((path + "[]", x, "<missing>"))
            for x in cb:
                if cb[x] > ca.get(x, 0):
                    out.append((path + "[]", "<missing>", x))
        else:
            for i in range(max(len(a), len(b))):
                if i >= len(a):
                    out.append((path + f"[{i}]", "<missing>", b[i]))
                elif i >= len(b):
                    out.append((path + f"[{i}]", a[i], "<missing>"))
                else:
                    out += logical_diff(a[i], b[i], path + f"[{i}]")
    elif a != b:
        out.append((path, a, b))
    return out


def main() -> int:
    if not SEED.is_file():
        fail(f"POP seed missing: {SEED}")
    seed = json.loads(SEED.read_text(encoding="utf-8"))

    # POP seed 的 professional_* 必须是原厂形态（这就是本脚本存在的前提）。
    if seed["usecase_info"]["professional_case"] != [
        {"preview": "var_camera"}, {"capture": "var_camera"},
        {"capture_raw": "var_camera"}, {"raw_output": "var_camera"},
        {"capture_raw_dol": "var_camera"},
    ]:
        fail("pop_seed professional_case is not factory shape")
    if seed["usecase_info"]["professional_hqraw_case"] != [
        {"capture_meta": "var_camera"}, {"preview": "var_camera"},
        {"raw16_output": "rear_main"},
    ]:
        fail("pop_seed professional_hqraw_case is not factory shape")
    if "retro_camera_case" not in seed["usecase_info"]:
        fail("pop_seed lost the POP retro_camera_case registration")
    if "xpan_mode" in seed["mode_operation_mode"]:
        fail("pop_seed already has xpan_mode")
    if "xpan_case" in seed["usecase_info"]:
        fail("pop_seed already has xpan_case")

    out = json.loads(json.dumps(seed))
    for mode in ("rear_wide", "rear_main"):
        if "xpan_mode" in out["mode_type_list"][mode]:
            fail(f"{mode} already registers xpan_mode")
        out["mode_type_list"][mode].append("xpan_mode")
    out["mode_operation_mode"]["xpan_mode"] = "80AC"
    out["usecase_info"]["xpan_case"] = XPAN_CASE

    want = {
        "/mode_operation_mode/xpan_mode",
        "/mode_type_list/rear_main[]",
        "/mode_type_list/rear_wide[]",
        "/usecase_info/xpan_case",
    }
    diffs = logical_diff(seed, out)
    got = {d[0] for d in diffs}
    if got != want:
        fail(f"unexpected diff vs pop_seed: {sorted(got)}")

    # 绝不能把退役的 SAT / 大师标记带回来。
    flat = json.dumps(out, ensure_ascii=False)
    for needle in ("master.mode.version", "com.oplus.feature.master"):
        if needle in flat:
            fail(f"retired marker found: {needle}")
    if out["usecase_info"]["professional_case"] == seed["usecase_info"]["professional_case"]:
        pass
    else:
        fail("professional_case changed")
    if out["usecase_info"]["professional_hqraw_case"] == seed["usecase_info"]["professional_hqraw_case"]:
        pass
    else:
        fail("professional_hqraw_case changed")

    text = json.dumps(out, ensure_ascii=False, indent=2) + "\n"
    OUT.write_text(text, encoding="utf-8", newline="\n")
    print(f"wrote {OUT}")
    print(f"  size   {OUT.stat().st_size}")
    print(f"  sha256 {sha256(OUT)}")
    print(f"  md5    {hashlib.md5(OUT.read_bytes()).hexdigest()}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
