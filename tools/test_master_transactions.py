#!/usr/bin/env python3
"""Round-trip the APK's Master command and parser against the unmodified R3 controller.

Run with python -B tools/test_master_transactions.py (JDK 17+, POSIX sh or Git for Windows).
The Java bridge, mock OS utilities, camera data and module copy live in temporary directories.
"""
from pathlib import Path
import subprocess
import tempfile
import unittest

if __package__:
    from . import test_master_coexist as fixture
else:
    import test_master_coexist as fixture


SOURCE = Path(__file__).resolve().parents[1] / "lafa-port/app/src/main/java/local/jiege/master"
MODULE_PATH = "/data/adb/modules/lafa_look"
CAMERA_PATH = "/data/user/0/com.oplus.camera/files/jiege"
BUSYBOX = "/data/adb/ksu/bin/busybox"

# Preserve stdout byte for byte, including the last line and any shell diagnostics.
BRIDGE = r"""
package local.jiege.master;
import java.nio.charset.StandardCharsets;
public final class TransactionBridge {
    public static void main(String[] args) throws Exception {
        String reason = args[1];
        boolean lmt = Boolean.parseBoolean(args[2]);
        String out;
        if (args[0].equals("state")) {
            out = MasterModule.STATE_COMMAND;
        } else if (args[0].equals("command")) {
            out = MasterModule.actionCommand(reason, lmt);
        } else {
            var profile = new MasterProfile(Boolean.parseBoolean(args[3]),
                    Boolean.parseBoolean(args[4]), Boolean.parseBoolean(args[5]));
            String reply = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
            if (args[0].equals("inspect")) {
                out = MasterModule.inspect(reply, profile);
            } else {
                var result = MasterModule.confirm(reply, reason, lmt, profile);
                out = result.generation() + "\n" + (result.problem() == null ? "" : result.problem());
            }
        }
        System.out.write(out.getBytes(StandardCharsets.UTF_8));
    }
}
"""


class MasterTransactions(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        build = tempfile.TemporaryDirectory(prefix="gt8-transaction-java-")
        cls.addClassCleanup(build.cleanup)
        bridge = Path(build.name) / "TransactionBridge.java"
        fixture.write(bridge, BRIDGE)
        subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-d", build.name,
                        *map(str, sorted(SOURCE.glob("*.java"))), str(bridge)], check=True, timeout=60)
        cls.cli = ["java", "-cp", build.name, "local.jiege.master.TransactionBridge"]

    def setUp(self):
        f = self.f = fixture.Coexistence()
        self.addCleanup(f.doCleanups)
        f.setUp()
        # CHECK requires the companion file to be readable. The wrapper never runs it.
        (f.bin / "wide21.sh").write_bytes((fixture.MODULE / "bin/wide21.sh").read_bytes())
        self.lock = f.cfg / "lifecycle.lock"
        fixture.write(self.lock, "existing lock\n")
        f.shim("id", 'test "$*" = "-u" || exit 91\nprintf "%s\\n" "${FIXTURE_UID:-0}"')
        f.shim("busybox", """
test "$*" = "flock -n 8" && : <&8 || exit 92
printf '%s\\n' "$*" >> "$OMNICAM_TEST_ROOT/locks"
test "${FIXTURE_BUSY:-0}" = 0 || exit 1
IFS= read -r token <&8 && test "$token" = "existing lock"
""")
        # A second acquisition by the controller would deadlock against the wrapper's lock.
        f.shim("flock", 'echo nested-lock >> "$OMNICAM_TEST_ROOT/forbidden"\nexit 93')
        f.shim("sleep", ":")
        f.shim("sh", """
case "$1" in
  */master_m1.sh)
    printf '%s\\n' "$*" >> "$OMNICAM_TEST_ROOT/actions"
    if [ "${FIXTURE_NOISE:-0}" = 1 ]; then
      echo 'shell startup notice'
      echo 'warning from a successful command' >&2
    fi
    /bin/sh "$@"
    status=$?
    if [ "${FIXTURE_NOISE:-0}" = 1 ]; then echo 'shell shutdown notice' >&2; fi
    exit "$status" ;;
  *) exec /bin/sh "$@" ;;
esac
""")
        self.profile = (True, True, True)
        self.tables = f.select(*self.profile)

    def command(self, reason, lmt):
        operation = "state" if reason == "inspect" else "command"
        script = subprocess.check_output(self.cli + [operation, reason, str(lmt)], timeout=15).decode()
        self.assertIn(MODULE_PATH, script)
        self.assertIn(CAMERA_PATH, script)
        self.assertIn(BUSYBOX + " flock -n 8 8>&8", script)
        self.assertRegex(script, r"exec\s+8<\s*[^<]")
        # Substitute only fixture paths. Run from the temporary tree so spaces in the
        # host's temporary-directory name do not affect unquoted shell literals.
        script = script.replace(MODULE_PATH, "." + MODULE_PATH).replace(CAMERA_PATH, "." + CAMERA_PATH)
        script = script.replace(BUSYBOX, "./shims/busybox").replace("/system/bin/sh", "sh")
        self.assertNotRegex(script, r"(?<![.])/(?:data|odm|system|proc|dev/block)/")
        return script

    def execute(self, reason, lmt=False, *, success=True, **env):
        f = self.f
        script = self.command(reason, lmt)
        before = f.protected()
        result = subprocess.run([f.sh, "-c", script], cwd=f.root, env={**f.env, **env},
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=45)
        self.assertFalse((f.root / "forbidden").exists(), "unexpected privileged or nested command")
        self.assertEqual(f.protected(), before, "modified shared settings, payload or camera files")
        self.assertEqual(self.lock.read_bytes(), b"existing lock\n")
        self.assertEqual((f.bin / "master_m1.sh").read_bytes(),
                         (fixture.MODULE / "bin/master_m1.sh").read_bytes())
        self.assertEqual(result.returncode == 0, success, (reason, result.returncode, result.stdout))
        if success:
            self.assertTrue((f.root / "locks").exists(), "transaction did not acquire fd 8")
            if reason != "inspect":
                self.assertIn("--locked", (f.root / "actions").read_text().splitlines()[-1])
        return result.stdout

    def confirm(self, reply, reason, lmt=False, profile=None):
        args = ["confirm", reason, str(lmt), *map(str, profile or self.profile)]
        output = subprocess.check_output(self.cli + args, input=reply, timeout=15)
        gen, problem = output.decode().split("\n", 1)
        return int(gen), problem

    def test_consecutive_transactions(self):
        actions = [("enabled", False), ("enabled", False), ("lmt_updated", True),
                   ("lmt_updated", False), ("disabled", False), ("enabled", True),
                   ("manual_rollback", False)]
        for gen, (reason, lmt) in enumerate(actions, start=1):
            with self.subTest(reason=reason, generation=gen):
                reply = self.execute(reason, lmt)
                self.assertEqual(self.confirm(reply, reason, lmt), (gen, ""))
                enabled = reason in ("enabled", "lmt_updated")
                self.f.assert_mirror(gen, reason, enabled=enabled, lmt=lmt, tables=self.tables)
                self.assertEqual(self.f.private.exists(), lmt)
        self.assertEqual(len((self.f.root / "locks").read_text().splitlines()), len(actions))
        self.assertEqual(len((self.f.root / "actions").read_text().splitlines()), len(actions))

    def test_controller_noise_and_profile(self):
        reply = self.execute("enabled", FIXTURE_NOISE="1")
        self.assertNotIn(b"shell startup notice", reply)
        self.assertNotIn(b"warning from a successful command", reply)
        self.assertNotIn(b"shell shutdown notice", reply)
        reply = b"su: diagnostic before command\n" + reply + b"su: diagnostic after command\n"
        self.assertEqual(self.confirm(reply, "enabled"), (1, ""))
        self.assertEqual(self.confirm(reply.replace(b"\n", b"\r\n"), "enabled"), (1, ""))
        self.f.assert_mirror(1, "enabled", tables=self.tables)
        for reason, lmt, profile in (("disabled", False, self.profile), ("enabled", True, self.profile),
                                     ("enabled", False, (True, True, False))):
            gen, problem = self.confirm(reply, reason, lmt, profile)
            self.assertEqual(gen, 0)
            self.assertTrue(problem)

    def test_reject_inconsistent_or_repeated_receipts(self):
        reply = self.execute("enabled")
        for old, new in ((b"M1TX4|0|1|", b"M1TX4|1|1|"),
                         (b"|on|off|off\n", b"|on|off|on\n"),
                         (b"on|1|off|enabled", b"on|2|off|enabled"),
                         (b"gen=1", b"gen=2"),
                         (b"reason=enabled", b"reason=reconciled"),
                         (b"hp=on", b"hp=on\nhp=on"),
                         (b"unit=", b"unit=bad"),
                         (b"M1END4", b""),
                         (b"M1END4", b"M1END4\n" + reply)):
            with self.subTest(field=old):
                self.assertIn(old, reply)
                gen, problem = self.confirm(reply.replace(old, new, 1), "enabled")
                self.assertEqual(gen, 0)
                self.assertTrue(problem)

    def test_state_inspection_never_acts_on_pending_request(self):
        f = self.f
        self.assertEqual(self.execute("inspect").strip(), b"M1NOTREQUESTED")
        self.assertFalse((f.root / "actions").exists())
        # Simulate R3 having completed the shell step but not persisted the APK switch.
        f.master("enable", "--lmt", "on", "--locked")
        f.master("reconcile", "--locked")
        before = {p: fixture.digest(p) for d in (f.cfg, f.state.parent)
                  for p in d.rglob("*") if p.is_file()}
        reply = self.execute("inspect")
        args = ["inspect", "enabled", "True", *map(str, self.profile)]
        hint = subprocess.check_output(self.cli + args, input=reply, timeout=15).decode()
        self.assertIn("编号 1", hint)
        self.assertEqual(self.confirm(reply, "enabled", True)[0], 0,
                         "a read-only observation cannot acknowledge a new action")
        self.assertFalse((f.root / "actions").exists())
        self.assertEqual(before, {p: fixture.digest(p) for d in (f.cfg, f.state.parent)
                                  for p in d.rglob("*") if p.is_file()})

    def test_denied_and_busy_do_not_run_controller(self):
        self.execute("enabled", success=False, FIXTURE_UID="2000")
        self.assertFalse((self.f.root / "locks").exists())
        self.execute("enabled", success=False, FIXTURE_BUSY="1")
        self.assertTrue((self.f.root / "locks").exists())
        self.assertFalse((self.f.root / "actions").exists())
        self.assertFalse(self.f.state.exists())
        self.assertFalse((self.f.cfg / "master_m1_gen").exists())

    def test_controller_failure_never_confirms_old_state(self):
        self.assertEqual(self.confirm(self.execute("enabled"), "enabled"), (1, ""))
        fixture.write(self.f.payload / "master" / fixture.LMT, "corrupt")
        reply = self.execute("lmt_updated", True, success=False)
        self.f.assert_mirror(1, "enabled", tables=self.tables)
        gen, problem = self.confirm(reply, "lmt_updated", True)
        self.assertEqual(gen, 0)
        self.assertTrue(problem)


if __name__ == "__main__":
    unittest.main(verbosity=2)
