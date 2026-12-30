package local.jiege.hook.master;

import static local.jiege.hook.master.Gt8MasterCapture.allowPreviewLift;

public final class Gt8MasterR14Test {
    private Gt8MasterR14Test() {}

    public static void main(String[] args) {
        if (!allowPreviewLift(true, 1, 0, false, -1, -1L, 0, 0, 0)) {
            throw new AssertionError("normal GT8 Auto capture must use the preview correction");
        }
        if (allowPreviewLift(false, 1, 0, false, -1, -1L, 0, 0, 0)
                || allowPreviewLift(true, 0, 0, false, -1, -1L, 0, 0, 0)
                || allowPreviewLift(true, null, 0, false, -1, -1L, 0, 0, 0)
                || allowPreviewLift(true, 1, null, false, -1, -1L, 0, 0, 0)
                || allowPreviewLift(true, 1, -2, false, -1, -1L, 0, 0, 0)
                || allowPreviewLift(true, 1, 0, true, -1, -1L, 0, 0, 0)
                || allowPreviewLift(true, 1, 0, false, 125, -1L, 0, 0, 0)
                || allowPreviewLift(true, 1, 0, false, -1, 20000000L, 0, 0, 0)
                || allowPreviewLift(true, 1, 0, false, -1, -1L, -1, 0, 0)
                || allowPreviewLift(true, 1, 0, false, -1, -1L, 0, 2, 0)
                || allowPreviewLift(true, 1, 0, false, -1, -1L, 0, 0, -1)) {
            throw new AssertionError("do not normalize Pro, manual exposure, EV or AE lock");
        }
        System.out.println("PASS R14 RAW preview Auto, Pro, EV, AE lock and manual exposure");
    }
}
