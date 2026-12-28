package local.jiege.master;

import static local.jiege.master.Gt8MasterController.*;

/** Host-side protocol checks. "commands" only exports the two production read-only scripts. */
public final class MasterModuleTest {
    private static void require(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    private static String twice(String line) {
        return line + "\n" + line + "\n";
    }

    private static void matrix() {
        String[] names = {"stock", "hp", "xpan", "xpan", "pop", "pop", "pop-xpan", "pop-xpan"};
        long[] lengths = {21575, 21776, 19272, 30393};
        String[] units = {UNIT, MasterProfile.XPAN_UNIT, MasterProfile.POP_UNIT, MasterProfile.BOTH_UNIT};
        for (int bits = 0; bits < 8; bits++) {
            boolean pop = (bits & 4) != 0, xpan = (bits & 2) != 0, hp = (bits & 1) != 0;
            var settings = new MasterProfile(pop, xpan, hp);
            String p = pop ? "on" : "off", x = xpan ? "on" : "off", h = hp ? "on" : "off";
            String unit = units[bits >> 1];
            String feat = hp ? HP : pop ? MasterProfile.POP_SEED : STOCK;
            String sample = twice(String.join("|", "C0", "1402", MasterBaseline.WIDE21, MasterBaseline.SELECTOR,
                    p, x, h, p, x, h, names[bits], unit + ":" + feat, pop ? "armed" : "clear", "ok"));
            String mirror = "schema=2\nenabled=1\ngen=12\nlmt=off\nunit=" + unit + "\nfeat=" + feat
                    + "\npop=" + p + "\nxpan=" + x + "\nhp=" + h + "\nconfig=" + names[bits] + "\nreason=enabled\n";
            String ack = "M1TX4|11|12|on|off|off\non|12|off|enabled\n";
            require(MasterBaseline.m1Problem(sample, settings) == null, "UI profile " + bits);
            require((MasterBaseline.problem(sample) == null) == (bits == 0), "C0 observer " + bits);
            require(MasterModule.confirm(ack + mirror + "M1END4\n", "enabled", false, settings).generation() == 12, "ack " + bits);
            for (int other = 0; other < 8; other++) {
                var switches = new MasterProfile((other & 4) != 0, (other & 2) != 0, (other & 1) != 0);
                require((MasterBaseline.m1Problem(sample, switches) == null) == (other == bits), "stale UI " + other);
                for (long len : lengths) {
                    boolean matching = other == bits && len == lengths[bits >> 1];
                    var gate = MasterM1State.evaluateGate(true, true, true, switches, false, len, mirror);
                    require(gate.active() == matching, "profile, mirror or length " + bits + "/" + other);
                    require(!MasterM1State.evaluateGate(true, false, true, switches, false, len, mirror).active(), "disabled");
                    require(!MasterM1State.evaluateGate(true, true, true, switches, true, len, mirror).active(), "rollback");
                }
            }
            for (String bad : new String[]{mirror.replace("schema=2", "schema=1"), mirror + "config=stock\n",
                    mirror.replace(unit, "unknown"), mirror.replace(feat, "unknown"), mirror.replace("gen=12", "gen=012"),
                    mirror.replace("config=" + names[bits], "config=wrong"), mirror.replace("hp=" + h, "hp=maybe")}) {
                require(MasterModule.confirm(ack + bad + "M1END4\n", "enabled", false, settings).generation() == 0, "bad receipt " + bits);
            }
            if (pop && !hp) require(MasterBaseline.m1Problem(sample.replace(feat, HP)) == null, "POP shared HP table");
            if (pop && hp) require(MasterBaseline.m1Problem(sample.replace(feat, MasterProfile.POP_SEED)) != null,
                    "POP seed lacks HP live");
        }
    }

    public static void main(String[] args) {
        if (args.length == 1) {
            switch (args[0]) {
                case "C0" -> System.out.print(MasterModule.C0_COMMAND);
                case "STATE" -> System.out.print(MasterModule.STATE_COMMAND);
                case "M1" -> System.out.print(MasterModule.M1_COMMAND);
                default -> throw new IllegalArgumentException("unknown script");
            }
            return;
        }
        if (args.length == 3 && "inspect".equals(args[0])) {
            var profile = new MasterProfile(args[2].charAt(0) == '1', args[2].charAt(1) == '1', args[2].charAt(2) == '1');
            System.out.println(MasterModule.inspect(args[1], profile));
            return;
        }
        if (args.length == 3) {
            String problem = MasterModule.problem(Integer.parseInt(args[1]), args[2]);
            if (problem == null) problem = args[0].equals("C0")
                    ? MasterBaseline.problem(args[2]) : MasterBaseline.m1Problem(args[2]);
            System.out.println(problem == null ? "ok" : problem);
            return;
        }
        String clean = String.join("|", "C0", "1402", MasterBaseline.WIDE21, MasterBaseline.SELECTOR,
                "off", "off", "off", "off", "off", "off", "stock", UNIT + ":" + STOCK, "clear", "ok");
        String hp = clean.replace("off|off|off|off|off|off|stock", "off|off|on|off|off|on|hp")
                .replace(STOCK, HP);
        require(MasterBaseline.m1Problem(twice(clean)) == null, "stock");
        require(MasterBaseline.m1Problem(twice(hp)) == null, "HP");
        require(MasterBaseline.problem(twice(hp)).contains("哈苏超清"), "C0 must reject HP");
        require(MasterBaseline.m1Problem(clean + "\n" + hp).contains("不一致"), "two different samples");
        require(MasterBaseline.m1Problem(twice(clean) + "\n") != null, "third empty sample");
        require(MasterBaseline.m1Problem(twice(clean) + "debug") != null, "trailing data");
        require(MasterBaseline.m1Problem(twice(clean + "|extra")) != null, "extra field");
        require(MasterBaseline.m1Problem(twice(hp.replace(HP, STOCK))) != null, "HP wrong hash");
        require(MasterBaseline.m1Problem(twice(hp.replace("|hp|", "|stock|"))) != null, "HP wrong config");
        for (int index = 0; index < 14; index++) {
            String[] items = clean.split("\\|");
            items[index] = "unknown";
            String bad = twice(String.join("|", items));
            require(MasterBaseline.m1Problem(bad) != null && MasterBaseline.problem(bad) != null,
                    "unknown field " + index);
            if (index >= 4 && index <= 9) {
                items[index] = "on";
                String error = MasterBaseline.m1Problem(twice(String.join("|", items)));
                require(error != null && error.contains(new String[]{"POP","XPAN","哈苏超清"}[(index-4)%3]),
                        "flag/receipt " + index);
            }
        }
        require(MasterBaseline.m1Problem(twice(clean.replace("clear", "armed"))).contains("POP"), "armed");
        require(MasterModule.problem(1, "Permission denied").contains("授权"), "denied");
        require(MasterModule.problem(1, "M1_FLOCK_FAILED\n").contains("正忙"), "busy");
        require(MasterModule.problem(1, "flock: Bad file descriptor\nM1_FLOCK_FAILED").contains("描述符"), "fd");
        require(MasterModule.problem(44, "").contains("master_m1.sh"), "missing M1");
        require(MasterModule.problem(46, "").contains("锁文件"), "missing lock");
        require(MasterModule.problem(47, "").contains("R3"), "old KSU");
        matrix();
        require(!MasterModule.problem(1, "").contains("授权"), "generic error misclassified");
        require(MasterModule.problem(0, clean) == null, "shell success");
        var stock = new MasterProfile(false, false, false);
        String ok = "M1TX4|41|42|on|off|off\non|42|off|enabled\nschema=2\npop=off\nxpan=off\nhp=off\nconfig=stock\nenabled=1\ngen=42\n"
                + "lmt=off\nunit=" + UNIT + "\nfeat=" + STOCK + "\nreason=enabled\nM1END4\n";
        for (String good : new String[]{ok, "warning\n" + ok, "\n" + ok + "extra text\n", ok.replace("\n", "\r\n")}) {
            var result = MasterModule.confirm(good, "enabled", false, stock);
            require(result.generation() == 42 && result.problem() == null, "valid receipt");
        }
        for (String bad : new String[]{ok.replace("gen=42", "gen=41"), ok.replace("41|42", "42|42"),
                ok.replace("41|42", "40|42"), ok.replace("41|42", "0|0"), ok.replace("41|42", "041|42"),
                ok.replace(STOCK, "unknown"), ok.replace("lmt=off", "lmt=on"), ok.replace("on|off|off","on|off|on"),
                ok.replace("enabled=1", "enabled=1\nenabled=1"), ok.replace("on|42", "on|43"),
                ok.replace("reason=enabled", "reason=reconciled"), ok.split("\n")[0], "noise" + ok, ok + ok,
                ok.replace("M1END4", ""), ok.replace("schema=2", "warning\nschema=2"), ok + "M1END4"}) {
            var rejected = MasterModule.confirm(bad, "enabled", false, stock);
            require(rejected.generation() == 0 && rejected.problem() != null, "bad receipt");
        }
        require(MasterModule.confirm(ok, "enabled", false, new MasterProfile(true, true, true)).generation() == 0,
                "stale profile");
        require(MasterModule.confirm(ok, "enabled", true, stock).generation() == 0, "wrong lmt");
        String readonly = ok.replace("41|42", "42|42");
        require(MasterModule.inspect(readonly, stock).contains("尚未保存"), "R3 unsaved state");
        require(MasterModule.inspect("M1NOTREQUESTED\n", stock).contains("未更改"), "clean state");
        require(MasterModule.confirm(readonly, "enabled", false, stock).generation() == 0, "read is not an action");
        String off = ok.replace("on|off|off", "off|off|on").replace("on|42|off|enabled", "off|42|off|manual_rollback")
                .replace("enabled=1", "enabled=0").replace("=enabled", "=manual_rollback").replace(UNIT, "unknown");
        require(MasterModule.confirm(off, "manual_rollback", false, stock).generation() == 42,
                "rollback must remain possible without stock tables");
        require(MasterModule.confirm(off, "disabled", false, stock).generation() == 0, "wrong action");
        require(!MasterModule.STATE_COMMAND.contains("--locked") && !MasterModule.STATE_COMMAND.contains("log=$(sh"),
                "state command is read only");
        try {
            MasterModule.actionCommand("unexpected", false);
            throw new AssertionError("invalid action accepted");
        } catch (IllegalArgumentException expected) { /* known actions only */ }
        System.out.println("PASS master snapshots, shell failures and generation receipts");
    }
}
