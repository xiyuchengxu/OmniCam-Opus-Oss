#!/usr/bin/env python3
"""Exercise the KSU controller against temporary /data and /odm trees only.

Run with Python 3 and a POSIX sh (Git for Windows works). No device, root,
mount, service startup or real camera/database commands are used.
"""
import hashlib
import itertools
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

MODULE = Path(__file__).resolve().parents[1] / "module/lafa_look"
UNIT = "camera_unit_config"
FEAT = "camera_unit_feature_config.protobuf"
LMT = "master64_luma.lmt"
SWITCHES = ("pop", "xpan", "hp")


def shell():
    if os.name == "nt" and shutil.which("git"):
        git_sh = Path(shutil.which("git")).parents[1] / "usr/bin/sh.exe"
        if git_sh.is_file():
            return str(git_sh)
    return shutil.which("sh") or "sh"


def write(path, text):
    path.write_bytes(text.encode("utf-8"))


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def on(value):
    return "on" if value else "off"


class Coexistence(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="gt8-master-")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.mod = self.root / "data/adb/modules/lafa_look"
        self.bin = self.mod / "bin"
        self.cfg = self.mod / "config"
        self.pop = self.root / "data/adb/pop"
        self.target = self.root / "odm/etc/camera/config"
        self.shared = self.root / "odm/etc/camera/basictone/lmt"
        self.cam = self.root / "data/user/0/com.oplus.camera"
        self.private = self.cam / "files/jiege/gt8_master_lmt"
        self.state = self.private.parent / "gt8_master_m1_state"
        self.marker = self.private.parent / "gt8_master_m1_off"
        self.shims = self.root / "shims"
        self.payload = self.mod / "payload"
        self.sh = shell()
        for directory in (self.bin, self.cfg, self.pop, self.target, self.shims,
                          self.shared / "Photo/Sensor0", self.cam / "databases"):
            directory.mkdir(parents=True)
        for file in ("module.prop", "bin/config.sh", "bin/lifecycle.sh", "bin/master_m1.sh",
                     "payload/master/" + LMT, "payload/hp/" + FEAT, "payload/stock/" + FEAT,
                     "payload/pop_seed/" + FEAT, "payload/pop_seed/" + UNIT,
                     "payload/stock/" + UNIT, "payload/xpan/" + UNIT, "payload/xpan_pop/" + UNIT):
            (self.mod / file).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(MODULE / file, self.mod / file)
        for i in range(6):
            write(self.shared / f"LMTLut{i}", f"untouched factory LMT {i}")
        write(self.shared / "Photo/Sensor0/LMTLut0", "sensor")
        write(self.shared / "BaseLut", "base")
        write(self.shared / "SCLut0", "shared")
        write(self.cam / "databases/mode_data.db", "existing mode list")
        write(self.cam / "databases/mode_data.db-wal", "existing sidecar")
        # Windows has neither Android namespaces nor flock. Mock these OS
        # interfaces only in the child PATH. The real selector runs read-only.
        self.shim("readlink", "echo same_namespace")
        if os.name == "nt" or not shutil.which("flock"):
            self.shim("flock", 'test "$1" = -n && test "$2" = 9 && : >&9')
        for name in ("adb", "am", "mount", "umount", "nsenter", "chcon", "restorecon"):
            self.shim(name, 'echo "$0 $*" >> "$OMNICAM_TEST_ROOT/forbidden"\nexit 99')
        self.env = {k: v for k, v in os.environ.items()
                    if not k.startswith("OMNICAM_") and k not in ("ENV", "BASH_ENV")}
        if os.name == "nt":
            self.env["PATH"] = str(Path(self.sh).parent) + os.pathsep + self.env["PATH"]
        self.env["PATH"] = str(self.shims) + os.pathsep + self.env["PATH"]
        root = subprocess.check_output([self.sh, "-c", "pwd"], cwd=self.root, env=self.env,
                                       text=True).strip()
        self.env.update(OMNICAM_TEST_ROOT=root, OMNICAM_POP_DIR=root + "/data/adb/pop",
                        OMNICAM_MODDIR=root + "/data/adb/modules/lafa_look")

    def shim(self, name, body):
        dst = self.shims / name
        write(dst, "#!/bin/sh\n" + body + "\n")
        dst.chmod(0o755)

    def protected(self):
        dirs = (self.cfg, self.root / "odm", self.pop, self.cam / "databases", self.payload)
        return {p: digest(p) for directory in dirs for p in directory.rglob("*")
                if p.is_file() and p.name != "lifecycle.lock" and not (
                    p.parent == self.cfg and p.name.startswith("master_m1"))}

    def execute(self, script, *args, code=0):
        result = subprocess.run([self.sh, script, *args], env=self.env, cwd=self.bin,
                                text=True, capture_output=True, timeout=30)
        self.assertFalse((self.root / "forbidden").exists(), "unexpected privileged command")
        self.assertEqual(result.returncode, code, (script, args, result.stdout, result.stderr))
        return result.stdout.strip()

    def master(self, *args, code=0):
        before = self.protected()
        result = self.execute("master_m1.sh", *args, code=code)
        self.assertEqual(before, self.protected(), "Master changed shared files")
        return result

    def select(self, pop, xpan, hp, upgraded=False):
        for key, active in zip(SWITCHES, (pop, xpan, hp)):
            if active:
                write(self.cfg / key, "on\n")
            else:
                (self.cfg / key).unlink(missing_ok=True)
            write(self.cfg / (key + "_applied"), on(active) + "\n")
        if pop:
            write(self.pop / "enable", "on\n")
        else:
            (self.pop / "enable").unlink(missing_ok=True)
        shutil.copyfile(self.payload / "pop_seed" / UNIT, self.pop / UNIT)
        shutil.copyfile(self.payload / ("hp" if upgraded else "pop_seed") / FEAT, self.pop / FEAT)
        kind = ("pop-xpan" if xpan else "pop") if pop else (
            "xpan" if xpan else "hp" if hp else "stock")
        write(self.cfg / "config_applied", kind + "\n")
        # Independent expected matrix. The controller also queries config.sh
        # for its actual unit/feature sources and compares their contents.
        unit = {(False, False): "stock", (False, True): "xpan",
                (True, False): "pop_seed", (True, True): "xpan_pop"}[pop, xpan]
        feature = "hp" if hp or (pop and upgraded) else "pop_seed" if pop else "stock"
        shutil.copyfile(self.payload / unit / UNIT, self.target / UNIT)
        shutil.copyfile(self.payload / feature / FEAT, self.target / FEAT)
        return dict(config=kind, pop=on(pop), hp=on(hp), xpan=on(xpan),
                    unit=digest(self.target / UNIT), feat=digest(self.target / FEAT))

    def assert_mirror(self, gen, reason, *, enabled=True, lmt=False, tables=None):
        lines = self.state.read_text().splitlines()
        fields = dict(line.split("=", 1) for line in lines)
        self.assertEqual(len(lines), len(fields))
        expected = dict(schema="2", gen=str(gen), reason=reason, enabled=str(int(enabled)),
                        lmt=on(lmt), **(tables or {}))
        self.assertEqual({k: fields[k] for k in expected}, expected)
        self.assertEqual(self.marker.exists(), not enabled)
        self.assertEqual((self.cfg / "master_m1_applied").read_text().strip(),
                         f"{on(enabled)}|{gen}|{on(lmt)}|{reason}")

    def test_hp_receipt_uses_final_feature_table(self):
        # Exercise only the verify branch against the fixture paths. Emulate a
        # bind mount even for the factory table after returning from POP.
        script = (MODULE / "bin/hp.sh").read_text(encoding="utf-8")
        script = script.replace("/odm/etc/", "$OMNICAM_TEST_ROOT/odm/etc/").replace(
            "/data/adb/pop/", "$OMNICAM_POP_DIR/").replace("/proc/self/mountinfo", "$OMNICAM_TEST_ROOT/mountinfo")
        write(self.bin / "hp.sh", script)
        write(self.root / "mountinfo", " " + self.env["OMNICAM_TEST_ROOT"] + "/odm/etc/camera/config/" + FEAT + " ")
        for pop, hp, upgraded in itertools.product((False, True), repeat=3):
            self.select(pop, True, hp, upgraded)
            self.execute("./hp.sh", "verify", on(hp))
        self.select(True, True, True)
        shutil.copyfile(self.pop / FEAT, self.target / FEAT)
        self.execute("./hp.sh", "verify", "on", code=1)

    def test_all_eight_configurations_and_upgraded_pop(self):
        gen = 0
        for pop, xpan, hp in itertools.product((False, True), repeat=3):
            for upgraded in ((False, True) if pop else (False,)):
                with self.subTest(pop=pop, xpan=xpan, hp=hp, upgraded=upgraded):
                    expected = self.select(pop, xpan, hp, upgraded)
                    if gen:
                        self.master("reconcile", "--locked")
                        self.assert_mirror(gen, "reconciled", tables=expected)
                    gen += 1
                    self.assertEqual(self.master("enable", "--lmt", "off"),
                                     f"M1STATUS=on GEN={gen} LMT=off REASON=enabled")
                    self.assert_mirror(gen, "enabled", tables=expected)
        self.assertEqual(self.master("disable"),
                         "M1STATUS=off GEN=13 LMT=off REASON=disabled")
        self.assert_mirror(13, "disabled", enabled=False)

    def test_reject_incomplete_or_unsupported_configuration(self):
        for key, bad in (("pop_applied", "off"), ("xpan_applied", "failed-on"),
                         ("hp_applied", ""), ("config_applied", "pop")):
            self.select(True, True, True)
            write(self.cfg / key, bad)
            self.master("enable", code=1)
        self.select(True, True, True)
        (self.pop / "enable").unlink()
        self.master("enable", code=1)
        self.select(False, False, False)
        write(self.pop / "enable", "on")
        self.master("enable", code=1)
        self.select(True, True, True)
        shutil.copyfile(self.payload / "pop_seed" / FEAT, self.target / FEAT)
        self.master("enable", code=1)  # POP seed lacks the HP live feature
        self.select(True, True, False)
        shutil.copyfile(self.payload / "hp" / FEAT, self.pop / FEAT)
        self.master("enable", code=1)  # valid feature hash, wrong live POP source
        for file in (UNIT, FEAT):
            self.select(True, False, False)
            for directory in (self.pop, self.target):
                write(directory / file, "matching but unapproved")
            self.master("enable", code=1)
        self.select(False, True, True)
        shutil.copyfile(self.payload / "stock" / UNIT, self.target / UNIT)
        self.master("enable", code=1)
        self.assertFalse((self.cfg / "master_m1").exists())
        self.assertFalse(self.state.exists())

    def test_pause_recovery_and_rollback_preserve_other_modes(self):
        self.select(False, False, False)
        self.master("enable")
        tables = self.select(True, True, True, upgraded=True)
        write(self.cfg / "xpan_applied", "failed-on\n")
        self.master("reconcile", "--locked", code=1)
        self.assert_mirror(1, "config_pending", enabled=False)
        self.assertTrue((self.cfg / "master_m1").exists())
        write(self.cfg / "xpan_applied", "on\n")
        self.master("reconcile")
        self.assert_mirror(1, "reconciled", tables=tables)
        self.assertEqual(self.master("rollback"),
                         "M1STATUS=off GEN=2 LMT=off REASON=manual_rollback")
        self.assert_mirror(2, "manual_rollback", enabled=False)
        self.assertFalse((self.cfg / "master_m1").exists())

    def test_lmt_private_only_and_failures(self):
        self.select(True, True, True)
        self.master("enable")
        source = self.payload / "master" / LMT
        write(source, "bad LMT")
        self.master("lmt", "on", code=1)
        self.assert_mirror(1, "enabled")
        self.assertFalse(self.private.exists())
        shutil.copyfile(MODULE / "payload/master" / LMT, source)
        (self.shared / "BaseLut").unlink()
        self.master("lmt", "on", code=1)
        self.assert_mirror(1, "enabled")
        write(self.shared / "BaseLut", "base")
        self.assertEqual(self.master("lmt", "on"),
                         "M1STATUS=on GEN=2 LMT=on REASON=lmt_updated")
        self.assert_mirror(2, "lmt_updated", lmt=True)
        for i in range(6):
            self.assertEqual(digest(self.private / f"LMTLut{i}"), digest(source))
        self.assertEqual((self.private / "Photo/Sensor0/LMTLut0").read_text(), "sensor")
        self.assertEqual((self.private / "BaseLut").read_text(), "base")
        self.assertEqual((self.private / "SCLut0").read_text(), "shared")
        status = self.master("status")
        self.assertIn("M1_LMT_MOUNTED=0", status)
        self.assertIn("M1_LMT_PRIVATE=ready", status)
        (self.private / "LMTLut3").unlink()
        self.select(False, True, False)
        self.master("reconcile", "--locked")
        self.assert_mirror(2, "reconciled", lmt=True)
        self.assertEqual(digest(self.private / "LMTLut3"), digest(source))
        self.master("lmt", "off")
        self.assertFalse(self.private.exists())
        self.master("enable", "--lmt", "on")
        self.master("rollback")
        self.assertFalse(self.private.exists())

    def test_prepare_dir_only_labels_new_camera_subdirectory(self):
        source = (self.bin / "master_m1.sh").read_text(encoding="utf-8")
        prepare = source[source.index("prepare_dir() {"):].split("\n}", 1)[0] + "\n}"
        for name in ("chown", "chmod", "restorecon"):
            self.shim(name, f'echo "{name} $*" >> "$OMNICAM_TEST_ROOT/labels"')
        write(self.bin / "prepare.sh", "\n".join((
            'ROOT_PREFIX= CAM=$OMNICAM_TEST_ROOT/data/user/0/com.oplus.camera',
            'JIEGE=$CAM/files/jiege', prepare,
            'if prepare_dir; then exit 41; fi',  # files/ not accessible yet
            'mkdir "$CAM/files" && prepare_dir && prepare_dir',
        )))
        self.execute("prepare.sh")
        calls = (self.root / "labels").read_text().splitlines()
        self.assertEqual([line.split()[0] for line in calls], ["chown", "chmod", "restorecon"])
        self.assertIn("0700", calls[1])
        self.assertTrue(all(line.endswith("/com.oplus.camera/files/jiege") for line in calls))

    def test_pop_immediate_reconcile_and_original_status(self):
        self.select(False, True, True)
        self.master("enable")
        tables = self.select(True, True, True)
        (self.pop / "enable").unlink()
        self.master("reconcile", code=1)
        script = (MODULE / "bin/toggle-pop.sh").read_text(encoding="utf-8")
        write(self.bin / "toggle-pop.sh", script.replace("/data/adb/pop", "$OMNICAM_POP_DIR"))
        write(self.bin / "pop_off.sh", "exit 13\n")
        self.execute("toggle-pop.sh", "on")  # existing POP receipt, re-arm only
        self.assert_mirror(1, "reconciled", tables=tables)
        self.execute("toggle-pop.sh", "off", code=13)  # retains original failure code
        self.assert_mirror(1, "reconciled", tables=tables)

    def test_service_switches_and_no_idle_rehash(self):
        self.select(False, False, False)
        self.master("enable")
        tables = self.select(True, True, True)
        source = (MODULE / "service.sh").read_text(encoding="utf-8")
        self.assertNotIn('master_m1.sh" disable', source)
        self.assertIn('hp_record "$HP"\n    watch_master\n    unlock_module', source)
        reconcile = source[source.index("reconcile_master() {"):].split("\n}", 1)[0] + "\n}"
        watch = source[source.index("watch_master() {"):].split("\n}", 1)[0] + "\n}"
        # Exercise just the production daemon functions, never the boot script.
        write(self.bin / "watch.sh", "\n".join((
            'MODDIR=$OMNICAM_MODDIR', reconcile, watch.replace("/data/adb/pop", "$OMNICAM_POP_DIR"),
            'M1_LAST= M1_RETRY=-1 POP=on XPAN=on HP=on HP_RECHECK=1',
            'watch_master', 'HP_RECHECK=0', 'reconcile_master() { exit 77; }', 'watch_master',
        )))
        self.execute("watch.sh")
        self.assert_mirror(1, "reconciled", tables=tables)


if __name__ == "__main__":
    unittest.main(verbosity=2)
