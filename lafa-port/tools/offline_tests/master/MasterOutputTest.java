package local.jiege.hook.master;

public final class MasterOutputTest {
    private MasterOutputTest() {}
    private static boolean use(String mode, int lens, int ft, int count, int format, int bracket, int[] ev) {
        return Master200.eligible(mode, "ALGO_HYBRIDRAW_MASTER_HQRAW", lens, ft, count, format, bracket,
                ev, new String[]{"aps_algo_hybridraw", "aps_algo_upscale"});
    }
    public static void main(String[] args) {
        if (MasterProcessing.accepts(0,0) || MasterProcessing.accepts(42,41)
                || MasterProcessing.accepts(41,42) || !MasterProcessing.accepts(42,42))
            throw new AssertionError("only the same completed shot can clear the animation");
        MasterProcessing.captureSize(16384, 12288);
        MasterProcessing.captureSize(8192, 6144);
        if (MasterProcessing.claim200()) throw new AssertionError("50 MP with 16K thumbnail");
        MasterProcessing.captureSize(16384, 12288);
        if (!MasterProcessing.claim200() || MasterProcessing.claim200())
            throw new AssertionError("one animation per 200 MP shutter");
        MasterProcessing.captureSize(16384, 12288);
        MasterProcessing.cancel();
        if (MasterProcessing.claim200()) throw new AssertionError("mode switch clears pending capture");
        if (!Master200.supportsCrop(8192,6144) || !Master200.supportsCrop(4096,3072)
                || Master200.supportsCrop(0,0) || Master200.supportsCrop(8192,4608)
                || Master200.supportsCrop(6144,6144)) throw new AssertionError("keep other crops");
        if (!Master200.is200Output(16384, 12288) || Master200.is200Output(8192, 6144)
                || Master200.is200Output(16384, 9216) || Master200.is200Output(4096, 3072))
            throw new AssertionError("16K output dimensions");
        // Preserve Master, ProXDR, filter and unrelated bits through the SDK merge.
        long before = 0x800300520L, marked = 0x800302520L;
        for (int mask = 0; mask < 32; ++mask) {
            long after = Master200.photoFlags(before, (mask & 1) != 0 ? "professional_mode" : "photo_mode",
                    (mask & 2) != 0 ? "jpg_max" : "super_raw", (mask & 4) != 0 ? "rear_tele" : "rear_main",
                    (mask & 8) != 0 ? 60 : 51, (mask & 16) != 0 ? 4 : 6);
            if (after != (mask == 31 ? marked : before)) throw new AssertionError("16K flag scope " + mask);
        }
        if (Master200.photoFlags(marked, "professional_mode", "jpg_max", "rear_tele", 60, 4) != marked
                || Master200.photoFlags(0x120L, "professional_mode", "jpg_max", "rear_tele", 60, 4)
                != 0x2120L) throw new AssertionError("16K flag merge");
        int[] ev = new int[6];
        if (!use("master",3,51,6,37,0,ev) || !use("master",3,60,4,37,35,ev)
                || use("grmode",3,51,6,37,0,ev) || use("master",0,51,6,37,0,ev)
                || use("master",3,51,4,37,0,ev) || use("master",3,51,6,32,0,ev)
                || use("master",3,60,4,37,35,new int[3])) throw new AssertionError("tele routing");
        ev[3] = -6;
        if (use("master",3,60,4,37,35,ev)) throw new AssertionError("keep exposure brackets");
        System.out.println("Master output checks passed");
    }
}
