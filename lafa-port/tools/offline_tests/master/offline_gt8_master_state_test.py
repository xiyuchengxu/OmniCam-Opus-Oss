#!/usr/bin/env python3
"""Compile and run the Hydrogen GT8 Master pure-Java state/preflight tests offline.

Does not load Android classes, start a camera, touch module settings or write config files.
"""
from __future__ import annotations

import hashlib
import json
import subprocess
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
LAFA = HERE.parents[2]
OUT = HERE / "offline_gt8_master_state_result.json"
SOURCES = (
    LAFA / "app/src/main/java/local/jiege/master/Gt8MasterController.java",
    LAFA / "app/src/main/java/local/jiege/master/MasterBaseline.java",
    LAFA / "app/src/main/java/local/jiege/master/MasterObservationWindow.java",
    LAFA / "app/src/main/java/local/jiege/master/MasterM1State.java",
    LAFA / "app/src/main/java/local/jiege/master/MasterProfile.java",
    LAFA / "app/src/main/java/local/jiege/master/MasterModule.java",
    HERE / "Gt8MasterControllerTest.java",
    HERE / "MasterProtocolCases.java",
    HERE / "MasterObservationWindowTest.java",
    HERE / "MasterBaselinePreflightTest.java",
    HERE / "MasterM1StateTest.java",
    HERE / "MasterModuleTest.java",
)


def run(*args: str) -> list[str]:
    p = subprocess.run(args, check=True, encoding="utf-8", capture_output=True, timeout=60)
    return p.stdout.strip().splitlines()


def main() -> None:
    hashes = {str(p.relative_to(LAFA)): hashlib.sha256(p.read_bytes()).hexdigest() for p in SOURCES}
    with tempfile.TemporaryDirectory(prefix="gt8-h-master-state-") as td:
        run("javac", "--release", "17", "-encoding", "UTF-8", "-Xlint:all", "-Werror",
            "-d", td, *(str(p) for p in SOURCES))
        cp = ("java", "-Dfile.encoding=UTF-8", "-Xmx128m", "-cp", td)
        checks = {}
        for klass, expected in (
            ("Gt8MasterControllerTest", "PASS 8 Java scenarios"),
            ("MasterObservationWindowTest", "PASS 7 C0 observation-window scenarios"),
            ("MasterBaselinePreflightTest", "PASS 6 C0 preflight scenarios"),
            ("MasterModuleTest", "PASS master snapshots, shell failures and generation receipts"),
        ):
            actual = run(*cp, "local.jiege.master." + klass)
            if actual != [expected]:
                raise AssertionError(f"{klass}: {actual}")
            checks[klass] = expected
        protocol = run(*cp, "local.jiege.master.MasterProtocolCases")
        if protocol[:19] != [f"PASS S{i:02}" for i in range(1, 20)] or len(protocol) != 35:
            raise AssertionError("S01-S19/matrix output mismatch")
        matrix = {}
        for line in protocol[19:]:
            tag, key, state = line.split()
            if tag != "MATRIX" or key in matrix:
                raise AssertionError(line)
            matrix[key] = state
        expected_states = ("OFF", "READY", "OFF", "OFF", "OFF", "BLOCKED", "BLOCKED", "BLOCKED")
        expected_matrix = {row + hp: state for row, state in zip("ABCDEFGH", expected_states) for hp in "01"}
        if matrix != expected_matrix:
            raise AssertionError("synthetic A-H x HP matrix mismatch")
        checks["MasterProtocolCases"] = "PASS S01-S19 + 16 synthetic decisions"
        m1_out = run(*cp, "local.jiege.master.MasterM1StateTest")
        if not m1_out or m1_out[-1] != "ALL MasterM1StateTest PASSED!":
            raise AssertionError(f"MasterM1StateTest: {m1_out}")
        checks["MasterM1StateTest"] = "PASS M1 gate, generation, JSON comments, JPEG boundaries and session isolation"
    if {str(p.relative_to(LAFA)): hashlib.sha256(p.read_bytes()).hexdigest() for p in SOURCES} != hashes:
        raise AssertionError("source changed during test")
    result = {
        "status": "PASS",
        "compiler": "javac --release 17 -Xlint:all -Werror",
        "checks": checks,
        "synthetic_matrix": matrix,
        "sha256": hashes,
        "scope": "Synthetic state/control and C0 preflight only; no device, camera, photo or activation profile tested.",
    }
    OUT.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print("PASS: 5 Java test groups (incl. M1 and storage), S01-S19, 16 synthetic decisions")


if __name__ == "__main__":
    main()
