package local.jiege.hook.master;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

public final class Gt8ProSnapshotTest {
    private static int checks;

    public static void main(String[] args) {
        var auto = new Gt8ProSnapshot.Parameter(null, null, null);
        var iso = new Gt8ProSnapshot.Parameter("400", true, 6);
        var allAuto = new Gt8ProSnapshot(0, List.of(auto, auto, auto, auto, auto, auto));
        var pro = new Gt8ProSnapshot(0, List.of(
                new Gt8ProSnapshot.Parameter("5300", true, 15),
                new Gt8ProSnapshot.Parameter("-5", true, 2), iso,
                new Gt8ProSnapshot.Parameter("0", false, -1),
                new Gt8ProSnapshot.Parameter("30000000000", true, 42),
                new Gt8ProSnapshot.Parameter("0.25", true, 3)));
        check(Gt8ProSnapshot.NAMES.size() == 6);
        check(!Objects.equals(Gt8ProSnapshot.preference(""), Gt8ProSnapshot.preference("custom_0")));
        check(Gt8ProSnapshot.preference("800t_master.bin") != null);
        check(Gt8ProSnapshot.preference("custom_11") != null);
        check(Gt8ProSnapshot.preference("../custom_11") == null);
        check(Gt8ProSnapshot.preference(null) == null);
        for (Gt8ProSnapshot record : List.of(allAuto, pro)) {
            check(record.equals(Gt8ProSnapshot.decode(record.encode(), 0)));
            check(Gt8ProSnapshot.decode(record.encode(), 1) == null);
        }
        String data = pro.encode();
        for (String invalid : Arrays.asList(null, "", "1|0|", data + "|extra",
                "2" + data.substring(1), data.replace("400", "400\n"),
                data.replace("400", "4".repeat(65)), data.replace("400", "wrong"),
                data.replace("0.25", "NaN"), data.replace("|6|", "|-2|"),
                data.replace("|6|", "|65536|"), data.replace("|6|", "|?|"),
                data.replace("|1|6|", "|yes|6|"), data.substring(0, data.lastIndexOf('|')))) {
            check(Gt8ProSnapshot.decode(invalid, 0) == null);
        }
        check(allAuto.release(pro, pro).equals(allAuto));
        var edited = new ArrayList<>(pro.parameters());
        edited.set(2, new Gt8ProSnapshot.Parameter("800", true, 7));
        var changed = new Gt8ProSnapshot(0, edited);
        var result = allAuto.release(pro, changed);
        for (int i = 0; i < 6; i++) check(result.parameters().get(i).equals(i == 2 ? edited.get(i) : auto));
        var otherLens = new Gt8ProSnapshot(3, pro.parameters());
        check(allAuto.release(pro, otherLens).equals(otherLens));
        String text = Gt8ProSnapshot.updateLens("", 0, allAuto);
        text = Gt8ProSnapshot.updateLens(text, 3, otherLens);
        check(Gt8ProSnapshot.forLens(text, 0).equals(allAuto));
        check(Gt8ProSnapshot.forLens(text, 3).equals(otherLens));
        check(Gt8ProSnapshot.forLens(text, 5) == null);
        text = Gt8ProSnapshot.updateLens(text, 0, pro);
        check(Gt8ProSnapshot.forLens(text, 0).equals(pro));
        check(Gt8ProSnapshot.forLens("1|wrong|bad\n" + text, 3).equals(otherLens));
        text = Gt8ProSnapshot.updateLens(text, 3, null);
        check(Gt8ProSnapshot.forLens(text, 3) == null);
        check(Gt8ProSnapshot.forLens(text, 0).equals(pro));
        check(Gt8ProSnapshot.updateLens(text, 0, null).isEmpty());
        System.out.println("GT8 Pro preset tests passed (" + checks + ")");
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("case " + (checks + 1));
        ++checks;
    }
}
