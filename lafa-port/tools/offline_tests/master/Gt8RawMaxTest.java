package local.jiege.hook.master;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;

public final class Gt8RawMaxTest {
    private Gt8RawMaxTest() {}

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void entry(ByteBuffer b, int tag, int type, int n, int value) {
        b.putShort((short) tag).putShort((short) type).putInt(n);
        if (type == 3) b.putShort((short) value).putShort((short) 0);
        else b.putInt(value);
    }

    private static byte[] dng(ByteOrder order, int photometric, int width, int height) {
        ByteBuffer b = ByteBuffer.allocate(160).order(order);
        b.putShort((short) (order == ByteOrder.LITTLE_ENDIAN ? 0x4949 : 0x4d4d));
        b.putShort((short) 42).putInt(8).putShort((short) 6);
        entry(b, 254, 4, 1, 1);
        entry(b, 256, 4, 1, 2048);
        entry(b, 257, 4, 1, 1536);
        entry(b, 262, 3, 1, 6);
        entry(b, 330, 4, 1, 88);
        b.putShort((short) 50706).putShort((short) 1).putInt(4).put(new byte[]{1, 4, 0, 0});
        b.position(88).putShort((short) 4);
        entry(b, 254, 4, 1, 0);
        entry(b, 256, 4, 1, width);
        entry(b, 257, 3, 1, height);
        entry(b, 262, 3, 1, photometric);
        return b.array();
    }

    public static void main(String[] args) throws Exception {
        check(Gt8RawMax.superRawEnabled("1") && Gt8RawMax.superRawEnabled(Boolean.TRUE),
                "string and Boolean Super RAW flags");
        check(!Gt8RawMax.superRawEnabled("0") && !Gt8RawMax.superRawEnabled(Boolean.FALSE)
                && !Gt8RawMax.superRawEnabled(null) && !Gt8RawMax.superRawEnabled("10"),
                "disabled or absent Super RAW flag");
        byte[] sample = dng(ByteOrder.LITTLE_ENDIAN, 32803, 4096, 3072);
        byte[] original = sample.clone();
        check("4096×3072".equals(Gt8RawMax.dimensions(sample)), "CFA SubIFD");
        check("8192×6144".equals(Gt8RawMax.dimensions(
                dng(ByteOrder.BIG_ENDIAN, 34892, 8192, 6144))), "big endian LinearRaw");
        check(Gt8RawMax.dimensions(dng(ByteOrder.LITTLE_ENDIAN, 6, 8192, 6144)) == null,
                "never use JPEG dimensions");
        for (int n = 0; n < 142; n++) {
            check(Gt8RawMax.dimensions(Arrays.copyOf(sample, n)) == null, "truncated " + n);
        }
        byte[] broken = sample.clone();
        ByteBuffer.wrap(broken).order(ByteOrder.LITTLE_ENDIAN).putInt(66, Integer.MAX_VALUE);
        check(Gt8RawMax.dimensions(broken) == null, "overflow");
        check("super_raw".equals(Gt8MasterCapture.requestR11("hq_raw", true, true)), "preserve APS");
        check(!Gt8MasterCapture.isMasterSingleRaw("super_raw", "professional", 1, false,
                false, 1, true), "no Java encoding");
        UUID session = UUID.randomUUID();
        Gt8MasterCapture.Flight flight = new Gt8MasterCapture.Flight();
        check(flight.begin(session, 1000, true), "begin max");
        Gt8RawMax max = flight.rawMax(session);
        check(max != null && flight.rawMax(UUID.randomUUID()) == null, "session gate");
        max.input(5, 1, "raw", 1, 1, false);
        max.input(7, 2, "super_raw", 4, 3, true);
        max.input(7, 2, "super_raw", 4, 3, true);
        max.input(7, 3, "super_raw", 4, 3, true);
        max.input(8, 4, "super_raw", 6, 6, true);
        max.storage(8, "dng", sample);
        max.storage(7, "jpg", sample);
        check(max.receipt(2048, 1536).contains("未匹配"), "foreign callbacks");
        max.storage(7, "raw", null);
        check(max.receipt(2048, 1536).contains("未取得"), "native write without bytes");
        max.storage(7, "dng", sample);
        String report = max.receipt(2048, 1536);
        check(report.contains("DNG 主图 4096×3072") && report.contains("存储回调 2048×1536")
                && report.contains("合并 3") && report.contains("输入 2")
                && report.contains("实际融合帧数未知"), report);
        check(Arrays.equals(original, sample), "no byte edits");
        check(flight.complete(session, "professional", "raw", 1001, 1010, 4096, 3072)
                && flight.rawMax(session) == null, "complete");
        check(flight.begin(session, 1030, false) && flight.rawMax(session) == null, "single RAW");
        if (args.length == 1) {
            byte[] actual = Files.readAllBytes(Path.of(args[0]));
            check("4096×3072".equals(Gt8RawMax.dimensions(actual)), "GT8 reference DNG");
        }
        System.out.println("R16 RAW MAX diagnostics passed");
    }
}
