package local.jiege.hook.master;

public final class MasterOutputTest {
    private MasterOutputTest() {}
    private static boolean use(String mode, int lens, int ft, int count, int format, int bracket, int[] ev) {
        return Master200.eligible(mode, "ALGO_HYBRIDRAW_MASTER_HQRAW", lens, ft, count, format, bracket,
                ev, new String[]{"aps_algo_hybridraw", "aps_algo_upscale"});
    }
    public static void main(String[] args) {
        if (!Master200.supportsCrop(8192,6144) || !Master200.supportsCrop(4096,3072)
                || Master200.supportsCrop(0,0) || Master200.supportsCrop(8192,4608)
                || Master200.supportsCrop(6144,6144)) throw new AssertionError("keep other crops");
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
