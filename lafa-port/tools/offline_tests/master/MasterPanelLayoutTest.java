package local.jiege.hook.master;

import local.jiege.master.MasterM1State;

/** GT8 1440 x 3136 UI tree and camera 7.006.424 scale dimensions, plus alternate densities. */
public final class MasterPanelLayoutTest {
    private MasterPanelLayoutTest() {}

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
    }

    public static void main(String[] args) {
        int requested = 320;
        int footer = 352;
        int old = 544;
        check(old - footer == 192 && old - footer < 49 * 4, "reproduce clipped ticks");
        int h = MasterPanelLayout.requiredHeight(old, footer, 0, requested);
        check(h == 672 && h - footer >= 67 * 4, "full native centre marker");
        check(MasterPanelLayout.requiredHeight(h, footer, 0, requested) == h, "idempotent height");
        check(MasterPanelLayout.requiredHeight(544, footer, 28, requested) == 700, "full-screen margin");
        check(MasterPanelLayout.requiredHeight(800, footer, 28, requested) == 800, "preserve roomy layouts");
        check(MasterPanelLayout.requiredHeight(-1, footer, 0, requested) == -1, "match parent");
        int base = 2956 - h;
        int shift = MasterPanelLayout.offset(base, h, Math.min(2676, 2728), 20, 0);
        check(shift == -300 && base + shift + h == 2656, "shutter clearance");
        check(MasterPanelLayout.offset(base, h, 2728, 20, 0) == -248, "thumbnail only");
        check(MasterPanelLayout.offset(base, h, Integer.MAX_VALUE, 20, 0) == 0, "no controls");
        check(MasterPanelLayout.offset(60, 200, 135, 10, 40) == -20, "stay within parent");
        for (int density = 1; density <= 5; density++) {
            int panel = MasterPanelLayout.requiredHeight(136*density, 88*density, 0, 80*density);
            int y = 571 * density;
            int displacement = 0;
            for (int frame = 0; frame < 120; frame++) {
                int button = (605 + Math.min(frame, 64)) * density;
                int next = MasterPanelLayout.offset(y - displacement, panel, button, 5*density, 0);
                y += next - displacement;
                displacement = next;
                check(y + panel == button - 5*density, "animated shutter and repeated layout");
            }
        }
        check(MasterPreview.accepted(0, false), "init OK");
        check(!MasterPreview.accepted(-1, false) && !MasterPreview.accepted(1, false)
                && !MasterPreview.accepted(null, false) && !MasterPreview.accepted(0, true), "init failed");
        check(MasterM1State.previewForMode(true, "professional")
                && !MasterM1State.previewForMode(false, "professional")
                && !MasterM1State.previewForMode(true, "xpan"), "preview renderer owner");
        MasterM1State.SessionTracker s = new MasterM1State.SessionTracker();
        s.onFactory("professional", "wm.m0");
        check(!s.masterPreview("professional"), "constructor alone");
        s.onStarting("professional", "wm.m0");
        check(s.masterPreview("professional") && s.session() == null, "load inside onStart");
        s.onModeSwitch();
        check(!s.masterPreview("master"), "aborted start");
        s.onEntered("professional", "wm.m0");
        check(s.masterPreview("master") && s.masterPreview("professional"), "master entered");
        for (String other : new String[]{"common", "gr", "xpan", "retroCamera", "highPixel", "video", null}) {
            check(!s.masterPreview(other), "other mode load");
        }
        s.onStarting("professional", "wm.j1");
        check(!s.masterPreview("professional"), "stock transition");
        s.onEntered("professional", "wm.u");
        check(!s.masterPreview("professional"), "stock session");
        s.onStarting("gr", "wm.m0");
        check(!s.masterPreview("master"), "mismatched name");
        System.out.println("Master panel layout, native status and preview isolation: PASS");
    }
}
