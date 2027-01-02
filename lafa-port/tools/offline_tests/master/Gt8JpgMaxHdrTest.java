package local.jiege.hook.master;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import local.jiege.hook.gr.GrZoom;
import local.jiege.hook.gr.GrDetail;
import local.jiege.hook.gr.GrHigh;
import local.jiege.hook.preview.QuickReview;

public final class Gt8JpgMaxHdrTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static byte[] fixture(ByteOrder order, String data) {
        byte[] xmp = ("http://ns.adobe.com/xap/1.0/\0" + data).getBytes(StandardCharsets.US_ASCII);
        int length = xmp.length + 12;
        ByteBuffer file = ByteBuffer.allocate(76 + length);
        file.putInt(0xffd8ffe2).putShort((short) 68).putInt(0x4d504600);
        file.order(order).putShort((short) (order == ByteOrder.LITTLE_ENDIAN ? 0x4949 : 0x4d4d));
        file.putShort((short) 42).putInt(8).putShort((short) 1);
        file.putShort((short) 0xb002).putShort((short) 7).putInt(32).putInt(30);
        file.position(60).putInt(length).putInt(66);
        file.position(72).order(ByteOrder.BIG_ENDIAN).putInt(0x0000ffd9);
        file.putInt(0xffd8ffe1).putShort((short) (xmp.length + 2)).put(xmp);
        file.putInt(0xffda0002).putShort((short) 0xffd9);
        return file.array();
    }

    private static void grDenoise() {
        String[] high = {"aps_algo_hybridraw", "aps_algo_basic_tone", "aps_algo_filter"};
        check(GrHigh.eligible(61, 0, 4, 3, 37, new int[4], high));
        check(GrHigh.eligible(78, 12, 4, 7, 37, new int[20], high));
        check(!GrHigh.eligible(78, 0, 4, 7, 37, new int[4], high));
        check(!GrHigh.eligible(61, 0, 6, 3, 37, new int[6], high));
        check(!GrHigh.eligible(61, 0, 4, 3, 32, new int[4], high));
        check(!GrHigh.eligible(61, 0, 4, 3, 37, new int[]{0,0,1,0}, high));
        check(!GrHigh.eligible(61, 0, 4, 3, 37, new int[3], high));
        check(!GrHigh.eligible(61, 0, 4, 3, 37, new int[4], new String[]{"aps_algo_super_raw"}));
        String hybrid = "ALGO_HYBRIDRAW_MASTER_MODE";
        int[] ev = new int[20];
        check(GrDetail.eligible("grmode", hybrid, 3, 63, 0, 6, 0, ev));
        for (String other : List.of("gr", "professional", "xpan", "common", "master")) {
            check(!GrDetail.eligible(other, hybrid, 3, 63, 0, 6, 0, ev));
        }
        check(!GrDetail.eligible("grmode", hybrid, 0, 63, 0, 6, 0, ev));
        check(!GrDetail.eligible("grmode", hybrid, 3, 60, 0, 6, 0, ev));
        check(!GrDetail.eligible("grmode", hybrid, 3, 63, 1, 6, 0, ev));
        check(!GrDetail.eligible("grmode", hybrid, 3, 63, 0, 4, 0, ev));
        check(!GrDetail.eligible("grmode", hybrid, 3, 63, 0, 6, 1, ev));
        check(!GrDetail.eligible("grmode", hybrid, 3, 63, 0, 6, 0, new int[5]));
        check(!GrDetail.eligible("grmode", hybrid, 3, 63, 0, 6, 0, null));
        check(!GrDetail.eligible("grmode", "ALGO_HYBRIDRAW_NIGHT", 3, 63, 0, 6, 0, ev));
        ev[5] = -1;
        check(!GrDetail.eligible("grmode", hybrid, 3, 63, 0, 6, 0, ev));
        String[] source = {"aps_algo_hybridraw", "aps_algo_oplus_segment", "aps_algo_basic_tone",
                "aps_algo_fb_hdr_convert", "aps_algo_filter", "aps_algo_rotate_mirror",
                "aps_algo_upscale", "aps_algo_hdr_transform", "aps_algo_watermark"};
        String[] original = source.clone();
        String[] next = GrDetail.substitute(source);
        check(Arrays.equals(original, source) && "aps_algo_mfnr".equals(next[0]));
        check(Arrays.equals(source, 1, source.length, next, 1, next.length));
        check(GrDetail.substitute(next) == null && GrDetail.substitute(null) == null);
        for (int i : new int[]{0,2,4,7}) {
            String[] partial = source.clone();
            partial[i] = "missing";
            check(GrDetail.substitute(partial) == null);
        }
        for (String forbidden : List.of("aps_algo_hybridraw", "aps_algo_mfnr", "aps_algo_super_raw")) {
            source[1] = forbidden;
            check(GrDetail.substitute(source) == null);
        }
    }

    public static void main(String[] args) {
        grDenoise();
        check(GrZoom.immediateJpeg("rear_wide", true) && GrZoom.immediateJpeg("rear_tele", true));
        for (String lens : new String[]{null, "rear_main", "rear_macro", "front", "rear_wide", "rear_tele"}) {
            check(!GrZoom.immediateJpeg(lens, false));
            if (!"rear_wide".equals(lens) && !"rear_tele".equals(lens)) check(!GrZoom.immediateJpeg(lens, true));
        }
        check(QuickReview.master200(true, 16384, 12288));
        check(QuickReview.master200(true, 12288, 16384));
        check(!QuickReview.master200(false, 16384, 12288));
        check(!QuickReview.master200(true, 8192, 6144));
        check(!QuickReview.master200(true, 12288, 12288));
        check(!QuickReview.master200(true, 960, 1280));
        check(QuickReview.grUltra("gr", "JPG", true));
        check(QuickReview.grUltra("gr", "jpeg", true));
        check(QuickReview.grUltra("gr", null, true));
        check(!QuickReview.grUltra("gr", "jpeg", false));
        check(!QuickReview.grUltra("gr", "raw", true));
        check(!QuickReview.grUltra("gr", "heic_10bits", true));
        check(!QuickReview.grUltra("common", "jpeg", true));
        check(!QuickReview.grUltra("master", "jpeg", true));
        check(!QuickReview.grUltra("xpan", "jpeg", true));
        check(QuickReview.eligible("gr", "JPG", true, false));
        check(!QuickReview.eligible("gr", "jpeg", false, true));
        check(!QuickReview.eligible("gr", "raw", true, true));
        check(QuickReview.eligible("xpan", null, false, false));
        check(QuickReview.eligible("professional", "jpeg", false, true));
        check(QuickReview.eligible("master", "JPEG", false, true));
        check(!QuickReview.eligible("professional", null, false, false));
        check(!QuickReview.eligible("master", "heic_10bits", true, true));
        check(!QuickReview.eligible("common", "JPG", true, true));
        check(QuickReview.fresh(8099L, 100L) && !QuickReview.fresh(8100L, 100L));
        check(!QuickReview.fresh(3L, 5L) && !QuickReview.fresh(0L, -1L));
        check(QuickReview.within(1900L, 101L) && !QuickReview.within(1901L, 101L));
        check(!QuickReview.within(0L, -1L) && !QuickReview.within(1L, 5L));
        List<Float> buttons = List.of(1.26f, 2f);
        List<Integer> focal = List.of(28, 35, 40, 50);
        check(GrZoom.acceptsStops(buttons, focal));
        check(!GrZoom.acceptsStops(buttons, List.of(28, 40)));
        check(!GrZoom.acceptsStops(List.of(1f, 2f), focal));
        check(!GrZoom.acceptsStops(null, focal));
        check(GrZoom.teleRatio(2.5f) == 1f && GrZoom.teleRatio(2.7f) == 1f);
        check(Math.abs(GrZoom.teleRatio(3f) - 1.111111f) < .00001f);
        check(Math.abs(GrZoom.teleRatio(5f) - 1.851852f) < .00001f);
        check(GrZoom.resetLook("xpan", "gr") && GrZoom.resetLook("gr", "xpan"));
        check(GrZoom.resetLook("xpan", "common") && GrZoom.resetLook("common", "gr"));
        check(!GrZoom.resetLook("gr", "gr") && !GrZoom.resetLook("xpan", "xpan"));
        check(!GrZoom.resetLook("common", "portrait") && !GrZoom.resetLook(null, "gr"));
        for (String name : new String[]{"gr", "xpan", "common", "professional", null}) {
            for (int flags = 0; flags < 4; ++flags) {
                check(GrZoom.correctTele(name, (flags & 1) != 0, (flags & 2) != 0)
                        == ("gr".equals(name) && flags == 3));
            }
        }
        Object mode = new Object();
        for (int i = 0; i < 64; ++i) {
            check(Gt8JpgHdr.allow((i & 1) != 0, (i & 2) != 0, mode,
                    (i & 4) != 0 ? mode : new Object(), (i & 8) != 0 ? "none" : "jpg_max",
                    (i & 16) != 0 ? "before_take_picture" : "preview", (i & 32) == 0) == (i == 63));
        }
        for (String raw : new String[]{"raw", "hq_raw", "super_raw", "jpg_max", null}) {
            check(!Gt8JpgHdr.allow(true, true, mode, mode, raw, "before_take_picture", false));
        }
        check(!Gt8JpgHdr.allow(true, true, null, null, "none", "before_take_picture", false));
        Set<String> original = Set.of("aps_algo_mfnr");
        Set<?> copy = Gt8JpgHdr.withTransform(original);
        check(copy.size() == 2 && copy.containsAll(original) && original.size() == 1);
        check(Gt8JpgHdr.transformReady(copy.toArray(new String[0])));
        check(!Gt8JpgHdr.transformReady(original.toArray(new String[0])));
        check(!Gt8JpgHdr.transformReady(null));
        check(Gt8JpgHdr.withTransform(null) == null && Gt8JpgHdr.withTransform(copy) == copy);
        check(Gt8JpgHdr.withTransform(Set.of()).isEmpty());
        Set<String> noop = Set.of("aps_algo_none");
        check(Gt8JpgHdr.withTransform(noop) == noop);
        for (int i = 0; i < 32; ++i) {
            check(Gt8JpgMax.allowGainMap((i & 1) != 0, (i & 2) != 0, mode,
                    (i & 4) != 0 ? mode : new Object(), (i & 8) != 0 ? "jpg_max" : "none",
                    (i & 16) != 0 ? "before_take_picture" : "preview") == (i == 31));
        }
        for (String raw : new String[]{"raw", "hq_raw", "super_raw", "jpg", null}) {
            check(!Gt8JpgMax.allowGainMap(true, true, mode, mode, raw, "before_take_picture"));
        }
        check(!Gt8GainMap.hasMetadata(null));
        for (ByteOrder order : new ByteOrder[]{ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN}) {
            check(!Gt8GainMap.hasMetadata(fixture(order, "local.hdr.linear.mask")));
            byte[] jpeg = fixture(order, "hdrgm:GainMapMax=\"1.7\"");
            check(Gt8GainMap.hasMetadata(jpeg));
            for (int i = 0; i < jpeg.length; i++) check(!Gt8GainMap.hasMetadata(Arrays.copyOf(jpeg, i)));
            for (int index : new int[]{14, 28, 60, 64}) {
                byte[] bad = jpeg.clone();
                ByteBuffer.wrap(bad).order(order).putInt(index, Integer.MAX_VALUE);
                check(!Gt8GainMap.hasMetadata(bad));
            }
        }
        System.out.println("JPG + JPG MAX HDR gates, APS copy and MPF metadata tests passed");
    }
}
