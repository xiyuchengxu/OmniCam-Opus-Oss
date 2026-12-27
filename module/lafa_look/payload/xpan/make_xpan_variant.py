#!/usr/bin/env python3
"""Generate the minimal XPAN camera_unit_config variant for OmniCam M1.0b.

Source of truth: the accepted stock unit config (byte-for-byte copy of the factory
file).  The POP+XPAN variant is generated separately under payload/xpan_pop/.

Only four logical additions are made (all four are XPAN's own registration):
  mode_operation_mode.xpan_mode = "80AC"
  mode_type_list.rear_main      += "xpan_mode"
  mode_type_list.rear_wide      += "xpan_mode"
  usecase_info.xpan_case        = 4 var_camera streams (same as the old payload)

Everything else must stay semantically identical to the stock file.  The edit is
textual so the stock formatting (and the diff) stays small; the result is
validated by parsing it as JSON and diffing the parsed tree against stock.

Run from the repository root:
  python3 module/lafa_look/payload/xpan/make_xpan_variant.py
"""
from __future__ import annotations

import hashlib
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve()
PAYLOAD = HERE.parent                 # .../payload/xpan
STOCK = PAYLOAD.parent / "stock" / "camera_unit_config"
XPAN_POP = PAYLOAD.parent / "xpan_pop" / "camera_unit_config"
OUT = PAYLOAD / "camera_unit_config"

STOCK_SHA256 = "3280dc065b5d77bcbfcbd3531db1a5049df8e7428c38b4f43e06e5f6b3fca18c"
XPAN_POP_SHA256 = "ac683b62e093da7ef1b4e456fbf516e7aeee790a148045dee339f246b16949c3"

XPAN_CASE = ('[{"preview":"var_camera"}, {"capture_raw10_fullsize":"var_camera"}, '
             '{"raw_output":"var_camera"}, {"capture_raw10_dol":"var_camera"}]')


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def logical_diff(a, b, path=""):
    """Return the list of differing JSON paths (arrays as multisets of scalars)."""
    out = []
    if type(a) is not type(b):
        return [(path, a, b)]
    if isinstance(a, dict):
        for key in a.keys() | b.keys():
            if key not in a:
                out.append((path + "/" + key, "<missing>", b[key]))
            elif key not in b:
                out.append((path + "/" + key, a[key], "<missing>"))
            else:
                out += logical_diff(a[key], b[key], path + "/" + key)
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
    else:
        if a != b:
            out.append((path, a, b))
    return out


def fail(message: str) -> None:
    print("FAIL: " + message, file=sys.stderr)
    raise SystemExit(1)


def main() -> int:
    if not STOCK.is_file():
        fail(f"stock source missing: {STOCK}")
    if not XPAN_POP.is_file():
        fail(f"POP+XPAN reference missing: {XPAN_POP}")
    if sha256(STOCK) != STOCK_SHA256:
        fail(f"stock sha256 changed: {sha256(STOCK)}")
    if sha256(XPAN_POP) != XPAN_POP_SHA256:
        fail(f"POP+XPAN sha256 changed: {sha256(XPAN_POP)}")

    text = STOCK.read_text(encoding="utf-8")
    stock = json.loads(text)

    # --- sanity: the stock base is the accepted M1.0a factory shape -------------
    prof = stock["usecase_info"]["professional_case"]
    if prof != [
        {"preview": "var_camera"},
        {"capture": "var_camera"},
        {"capture_raw": "var_camera"},
        {"raw_output": "var_camera"},
        {"capture_raw_dol": "var_camera"},
    ]:
        fail(f"stock professional_case is not factory: {prof}")
    hq = stock["usecase_info"]["professional_hqraw_case"]
    if hq != [
        {"capture_meta": "var_camera"},
        {"preview": "var_camera"},
        {"raw16_output": "rear_main"},
    ]:
        fail(f"stock professional_hqraw_case is not factory: {hq}")
    if "xpan_mode" in stock["mode_operation_mode"]:
        fail("stock already has mode_operation_mode.xpan_mode")
    if "xpan_mode" in stock["mode_type_list"]["rear_main"] or \
       "xpan_mode" in stock["mode_type_list"]["rear_wide"]:
        fail("stock already registers xpan_mode")
    if "xpan_case" in stock["usecase_info"]:
        fail("stock already has xpan_case")
    if "retro_camera_mode" in stock["mode_operation_mode"] or \
       "retro_camera_mode" in stock["mode_type_list"]["rear_main"]:
        fail("stock unexpectedly carries POP retro_camera_mode")

    # --- four surgical additions ------------------------------------------------
    for mode in ("rear_wide", "rear_main"):
        needle = f'"{mode}":[' 
        start = text.find(needle)
        if start < 0:
            fail(f"could not find mode list {mode}")
        end = text.find("]", start)
        if end < 0:
            fail(f"could not find end of mode list {mode}")
        segment = text[start:end]
        if "xpan_mode" in segment:
            fail(f"mode list {mode} already has xpan_mode")
        text = text[:end] + ', "xpan_mode"' + text[end:]

    anchor = '    "tilt_shift_mode":"8001"\n'
    if text.count(anchor) != 1:
        fail("could not uniquely locate the end of mode_operation_mode")
    text = text.replace(anchor, '    "tilt_shift_mode":"8001",\n    "xpan_mode": "80AC"\n', 1)

    anchor = '    "professional_case":[{"preview":"var_camera"}, {"capture":"var_camera"}, {"capture_raw":"var_camera"}, {"raw_output":"var_camera"}, {"capture_raw_dol":"var_camera"}],\n'
    if text.count(anchor) != 1:
        fail("could not uniquely locate professional_case in usecase_info")
    text = text.replace(
        anchor,
        anchor + '    "xpan_case":' + XPAN_CASE + ',\n',
        1,
    )

    out = json.loads(text)

    # --- validation: only the four XPAN additions may differ from stock ---------
    want = {
        "/mode_operation_mode/xpan_mode",
        "/mode_type_list/rear_main[]",
        "/mode_type_list/rear_wide[]",
        "/usecase_info/xpan_case",
    }
    diffs = logical_diff(stock, out)
    got = {d[0] for d in diffs}
    if got != want:
        fail(f"unexpected logical diff vs stock: {sorted(got)}")
    for path, before, after in diffs:
        if path in ("/mode_type_list/rear_main[]", "/mode_type_list/rear_wide[]"):
            if not (before == "<missing>" and after == "xpan_mode"):
                fail(f"unexpected mode list diff: {path} {before!r} -> {after!r}")
        elif path == "/mode_operation_mode/xpan_mode":
            if after != "80AC":
                fail(f"unexpected xpan opmode: {after!r}")
        elif path == "/usecase_info/xpan_case":
            if after != [
                {"preview": "var_camera"},
                {"capture_raw10_fullsize": "var_camera"},
                {"raw_output": "var_camera"},
                {"capture_raw10_dol": "var_camera"},
            ]:
                fail(f"unexpected xpan_case: {after!r}")

    # The old XPAN additions must match exactly what we add (no drifting).
    old = json.loads(XPAN_POP.read_text(encoding="utf-8"))
    if old["mode_operation_mode"]["xpan_mode"] != out["mode_operation_mode"]["xpan_mode"]:
        fail("xpan opmode differs from old payload")
    if old["usecase_info"]["xpan_case"] != out["usecase_info"]["xpan_case"]:
        fail("xpan_case differs from old payload")
    if old["mode_type_list"]["rear_main"][-1] != "xpan_mode" or \
       old["mode_type_list"]["rear_wide"][-1] != "xpan_mode":
        fail("old payload xpan_mode position changed")

    # --- no POP registration or retired Master identity may sneak in -------------
    flat = json.dumps(out, ensure_ascii=False)
    for needle in ("retro_camera_mode", "master.mode.version",
                   "com.oplus.feature.master"):
        if needle in flat:
            fail(f"retired marker found in output: {needle}")
    if "professional_mode" in out["mode_type_list"]["rear_sat"]:
        fail("rear_sat carries the retired professional_mode registration")
    if "retro_camera_case" in out["usecase_info"]:
        fail("retro_camera_case (POP) must not be in the XPAN variant")
    if out["usecase_info"]["professional_case"] != prof:
        fail("professional_case changed")
    if out["usecase_info"]["professional_hqraw_case"] != hq:
        fail("professional_hqraw_case changed")
    if out["capture_stream_number"].get("xpan_mode") != \
       stock["capture_stream_number"].get("xpan_mode"):
        fail("capture_stream_number.xpan_mode changed")

    OUT.write_text(text, encoding="utf-8", newline="\n")
    print(f"wrote {OUT}")
    print(f"  size   {OUT.stat().st_size}")
    print(f"  sha256 {sha256(OUT)}")
    print(f"  md5    {hashlib.md5(OUT.read_bytes()).hexdigest()}")
    print(f"  logical diff vs stock: {sorted(got)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
