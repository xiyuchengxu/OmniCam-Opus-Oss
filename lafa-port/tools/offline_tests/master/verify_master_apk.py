#!/usr/bin/env python3
"""Verify the three compiled GT8 read-only commands. --adb only reads the installed module.

No device files are created. Fixtures use existing module payload files,
substitute flag/receipt values in memory, and never run master_m1.sh or the camera.
"""
from __future__ import annotations

import argparse
import hashlib
from pathlib import Path
import re
import shlex
import struct
import subprocess
import tempfile
import time
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
JAVA = HERE.parents[2] / "app/src/main/java/local/jiege/master"
FLOCK = "flock -n 9 9>&9"
MODULE = "/data/adb/modules/lafa_look"
CONFIG = "/proc/1/root/odm/etc/camera/config"


def scripts(apk: Path) -> dict[str, str]:
    commands = {}
    with ZipFile(apk) as archive:
        assert archive.testzip() is None
        for name in archive.namelist():
            if not re.fullmatch(r"classes\d*\.dex", name):
                continue
            dex = archive.read(name)
            count, table = struct.unpack_from("<II", dex, 56)
            for i in range(count):
                start, = struct.unpack_from("<I", dex, table + 4*i)
                while dex[start] & 128:
                    start += 1
                start += 1
                raw = dex[start:dex.index(0, start)]
                if b"M1NOTREQUESTED" in raw and b"flock -n 8" in raw:
                    script = raw.decode("ascii")
                    assert "STATE" not in commands and 'exec 8< "' in script and "M1TX4|" in script
                    assert "--locked" not in script and "log=$(sh" not in script
                    commands["STATE"] = script
                    continue
                if b"flock -n 9" not in raw:
                    continue
                script = raw.decode("ascii")
                key = "M1" if "bin/master_m1.sh" in script else "C0"
                assert key not in commands and script.count(FLOCK) == 1 and 'exec 9< "' in script
                commands[key] = script
    assert set(commands) == {"C0", "M1", "STATE"}
    return commands


def run_device(adb: str, script: str, *, global_ns=False) -> tuple[int, str]:
    # No push, shell file, interactive su session or writable lock redirection.
    # The device daemon also takes the lock. Retry only a contested test setup or
    # an incidental busy read, never a failure of the actual lock-contention assertion.
    for attempt in range(4):
        command = "su -M -c " if global_ns else "su -c "
        result = subprocess.run([adb, "shell", command + shlex.quote(script)],
                                capture_output=True, timeout=16)
        output = (result.stdout + result.stderr).decode("utf-8").replace("\r\n", "\n")
        if attempt == 3 or not (result.returncode == 91 or
                (result.returncode == 1 and output.strip() == "M1_FLOCK_FAILED" and "exec 8<" not in script)):
            return result.returncode, output
        time.sleep(0.25)
    raise AssertionError("unreachable")


def fixture(script: str, pop: bool, xpan: bool, hp: bool) -> str:
    unit = ("xpan_pop" if xpan else "pop_seed") if pop else ("xpan" if xpan else "stock")
    feat = "hp" if hp else "pop_seed" if pop else "stock"
    config = ("pop-xpan" if xpan else "pop") if pop else ("xpan" if xpan else feat)
    p, x, h = ("on" if flag else "off" for flag in (pop, xpan, hp))
    script = script.replace(f"{CONFIG}/camera_unit_config", f"{MODULE}/payload/{unit}/camera_unit_config")
    script = script.replace(f"{CONFIG}/camera_unit_feature_config.protobuf",
                            f"{MODULE}/payload/{feat}/camera_unit_feature_config.protobuf")
    script = script.replace("/data/adb/pop/enable", f"{MODULE}/module.prop" if pop else "/dev/null/fixture_not_a_file")
    substitute = f"""
flag() {{ case "$1" in */hp) printf {h} ;; */xpan) printf {x} ;; */pop) printf {p} ;; esac; }}
first() {{ case "$1" in */hp_applied) printf {h} ;; */xpan_applied) printf {x} ;; */pop_applied) printf {p} ;; */config_applied) printf {config} ;; esac; }}
"""
    return script.replace("snapshot && snapshot", substitute + "\nsnapshot && snapshot")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("apk", type=Path)
    parser.add_argument("--adb", help="adb executable for opt-in, read-only Android mksh checks")
    parser.add_argument("--ksu", type=Path, help="verify the paired module and test against its packaged selector")
    args = parser.parse_args()
    commands = scripts(args.apk)
    print("APK SHA-256", hashlib.sha256(args.apk.read_bytes()).hexdigest())
    with tempfile.TemporaryDirectory(prefix="gt8-m1-apk-") as tmp:
        subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-d", tmp,
                        *map(str, JAVA.glob("*.java")), str(HERE/"MasterModuleTest.java")], check=True)
        java = ["java", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8",
                "-cp", tmp, "local.jiege.master.MasterModuleTest"]

        def check(mode: str, *params: str) -> str:
            return subprocess.check_output([*java, mode, *params], encoding="utf-8", timeout=10)

        # Verify every byte against the project's known read-only commands before using adb.
        for mode, script in commands.items():
            if script != check(mode):
                raise RuntimeError(f"{mode}: APK command differs from reviewed source")
            print(mode, "DEX command matches source", hashlib.sha256(script.encode()).hexdigest())
        if args.ksu:
            with ZipFile(args.ksu) as z:
                assert z.testzip() is None
                selector = hashlib.sha256(z.read("bin/config.sh")).hexdigest()
                assert selector in (JAVA / "MasterBaseline.java").read_text(encoding="utf-8")
                assert b"M1_COHORT=2" in z.read("bin/master_m1.sh").splitlines()
                assert b"versionCode=1402" in z.read("module.prop").splitlines()
                for name in z.namelist():
                    if name.endswith(".sh"):
                        assert b"\r" not in z.read(name) and (z.getinfo(name).external_attr >> 16) & 0o111, name
                print("KSU scripts, revision and pinned selector OK", selector)
        if not args.adb:
            return
        code, shell = run_device(args.adb, 'printf "%s" "$KSH_VERSION"')
        assert code == 0 and "MIRBSD" in shell.upper(), shell
        print("Android su -c", shell)
        state = commands.pop("STATE")
        code, reply = run_device(args.adb, state, global_ns=True)
        if code == 47:
            print("STATE old KSU does not support readback")
        else:
            assert code == 0, code
            if reply.strip() != "M1NOTREQUESTED":
                header = next(line for line in reply.splitlines() if line.startswith("M1TX4|"))
                assert header.split("|")[1] == header.split("|")[2], "readback changed generation"
                assert "M1END4" in reply
            code, raw = run_device(args.adb, commands["M1"])
            assert code == 0 and check("M1", "0", raw).strip() == "ok", "live M1 profile mismatch"
            flags = "".join({"on": "1", "off": "0"}[v] for v in raw.split("|")[4:7])
            verdict = check("inspect", reply, flags).strip()
            assert "尚未保存" in verdict or "未更改开关" in verdict, verdict
            print("STATE read-only", flags, verdict)
        for mode, script in commands.items():
            live = run_device(args.adb, script)
            if live[0] == 47 and mode == "M1" and args.ksu:
                print(mode, "live rejected installed old KSU", check(mode, "47", live[1]).strip())
            elif live[0] != 0:
                raise RuntimeError(f"{mode} live status: {check(mode, str(live[0]), live[1])}")
            else:
                rows = live[1].splitlines()
                assert len(rows) == 2 and rows[0] == rows[1] and len(rows[0].split("|")) == 14
                print(mode, "live 2 x 14", check(mode, "0", live[1]).strip())
            if args.ksu:
                # Separate read-only fixture. Substitute only the release identity from the verified
                # local ZIP, leaving every live switch, receipt and camera-table digest untouched.
                script = script.replace("grep -qx 'M1_COHORT=2' \"$m/bin/master_m1.sh\" || exit 47", ":")
                script = script.replace('$(sum "$m/bin/config.sh")', selector)
                live = run_device(args.adb, script)
            rows = live[1].splitlines()
            assert live[0] == 0 and len(rows) == 2 and rows[0] == rows[1] and len(rows[0].split("|")) == 14
            print(mode, "fixture using current device tables", rows[0].split("|")[4:11], check(mode,"0",live[1]).strip())
            for bits in range(8):
                pop, xpan, hp = (bool(bits & flag) for flag in (4, 2, 1))
                code, raw = run_device(args.adb, fixture(script, pop, xpan, hp))
                rows = raw.splitlines()
                assert code == 0 and len(rows) == 2 and rows[0] == rows[1] and len(rows[0].split("|")) == 14
                verdict = check(mode, "0", raw).strip()
                expect = ("POP" if pop or xpan else "哈苏超清") if bits and mode == "C0" else "ok"
                assert expect in verdict, verdict
                print(mode, "fixture POP/XPAN/HP", format(bits, "03b"), verdict)
            hold = f'exec 8< "{MODULE}/config/lifecycle.lock" || exit 90\n' \
                   '/data/adb/ksu/bin/busybox flock -n 8 8>&8 || exit 91\n'
            cases = [
                ("busy", hold + script, 1, "正忙"),
                ("absent lock", script.replace("lifecycle.lock", "missing.fixture.lock"), 46, "锁文件"),
                ("bad fd", script.replace(FLOCK, "flock -n 9"), 1, "描述符"),
                ("missing module", script.replace("module.prop", "module.fixture.missing"), 41, "模块"),
                ("non-root uid", script.replace("$(id -u)", "2000"), 40, "权限"),
            ]
            if mode == "M1":
                cases.append(("missing M1", script.replace("master_m1.sh", "missing.fixture.sh"), 44, "master_m1.sh"))
            for label, sample, expected, reason in cases:
                code, raw = run_device(args.adb, sample)
                verdict = check(mode, str(code), raw).strip()
                assert code == expected and "C0|" not in raw and reason in verdict, (label, code, verdict)
                print(mode, label, code, verdict)
    print("PASS")


if __name__ == "__main__":
    main()
