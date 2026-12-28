package local.jiege.master;

/** Synthetic preflight fixtures for the read-only C0 baseline guard. */
public final class MasterBaselinePreflightTest {
    private static String state(String pop, String xpan, String hp, String config,
            String unit, String feature, String marker, String module) {
        return String.join("|", "C0", "1402", MasterBaseline.WIDE21, MasterBaseline.SELECTOR,
                pop, xpan, hp, pop, xpan, hp, config, unit + ":" + feature, marker, module);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        String clean = state("off", "off", "off", "stock", Gt8MasterController.UNIT,
                Gt8MasterController.STOCK, "clear", "ok");
        require(MasterBaseline.problem(clean + "\n" + clean) == null, "stable stock accepted");
        require(MasterBaseline.problem(clean) != null, "single sample rejected");
        require(MasterBaseline.problem(clean + "\n" + clean.replace("|stock|", "|hp|")) != null,
                "unstable samples rejected");
        require(MasterBaseline.problem(state("on", "on", "on", "pop-xpan", "unknown", "unknown",
                "armed", "ok") + "\n" + state("on", "on", "on", "pop-xpan", "unknown", "unknown",
                "armed", "ok")).contains("POP"), "POP/XPAN conflict reported, not switched");
        require(MasterBaseline.problem(state("off", "off", "on", "hp", Gt8MasterController.UNIT,
                Gt8MasterController.HP, "clear", "ok") + "\n" + state("off", "off", "on", "hp",
                Gt8MasterController.UNIT, Gt8MasterController.HP, "clear", "ok")).contains("哈苏超清"),
                "HP is not silently reused as stock baseline");
        require(MasterBaseline.problem(state("off", "off", "off", "stock", "bad", "bad",
                "clear", "ok") + "\n" + state("off", "off", "off", "stock", "bad", "bad",
                "clear", "ok")) != null, "unknown mounted bytes rejected");
        require(MasterBaseline.problem(state("off", "off", "off", "stock", Gt8MasterController.UNIT,
                Gt8MasterController.STOCK, "clear", "off") + "\n" + state("off", "off", "off", "stock",
                Gt8MasterController.UNIT, Gt8MasterController.STOCK, "clear", "off")).contains("停用"),
                "inactive module rejected");
        System.out.println("PASS 6 C0 preflight scenarios");
    }
}
