package local.jiege.hook.gallery;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/** Plain Java. Optional arguments +path.dng and -path.dng check real positive/negative files. */
public final class Raw50DetailsTest {
    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    private static void entry(ByteBuffer b, int tag, int type, int count, int value) {
        b.putShort((short) tag).putShort((short) type).putInt(count).putInt(value);
    }

    public static void main(String[] args) {
        int offset = 2000000, bytes = 8192 * 6144 * 2;
        ByteBuffer b = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x002a4949).putInt(8).putShort((short) 6);
        entry(b, 254, 4, 1, 1);
        entry(b, 256, 4, 1, 4096);
        entry(b, 257, 4, 1, 3072);
        entry(b, 259, 3, 1, 7);
        entry(b, 305, 2, 14, 1536);
        entry(b, 330, 4, 1, 512);
        b.position(512).putShort((short) 8);
        entry(b, 254, 4, 1, 0);
        entry(b, 256, 4, 1, 8192);
        entry(b, 257, 4, 1, 6144);
        entry(b, 258, 3, 1, 16);
        entry(b, 259, 3, 1, 1);
        entry(b, 262, 3, 1, 32803);
        entry(b, 273, 4, 1, offset);
        entry(b, 279, 4, 1, bytes);
        b.position(1536).put("OmniCam RAW50\0".getBytes(StandardCharsets.US_ASCII));
        byte[] data = b.array();
        check(Raw50Details.verify(data, offset + bytes), "recognized RAW50");
        check(!Raw50Details.verify(data, offset + bytes - 1), "incomplete file");
        check(!Raw50Details.verify(Arrays.copyOf(data, 4095), offset + bytes), "short header");
        for (int i : new int[]{0, 4, 8, 18, 30, 42, 54, 66, 78, 512, 522, 534, 546, 558, 570, 582, 594, 606, 1536}) {
            byte[] bad = data.clone();
            Arrays.fill(bad, i, i + 4, (byte) 0xff);
            check(!Raw50Details.verify(bad, offset + bytes), "corrupt entry " + i);
        }
        check(Raw50Details.localDng("/storage/emulated/0/DCIM/Camera/IMG.DNG"), "file");
        check(!Raw50Details.localDng("/sdcard/DCIM/IMG.jpg"), "JPEG");
        check(!Raw50Details.localDng("content://other/IMG.dng"), "non-file URI");
        check(!Raw50Details.localDng(null), "empty path");
        check("8192 × 6144".equals(Raw50Details.fullSize("4096 × 3072", Locale.CHINA)), "landscape");
        check("6144×8192".equals(Raw50Details.fullSize("3072×4096", Locale.US)), "portrait");
        check(Raw50Details.fullSize("6144 × 8192", Locale.CHINA) == null, "already correct");
        check(Raw50Details.fullSize("640 × 480", Locale.CHINA) == null, "unrelated");
        for (String arg : args) {
            boolean ok = Raw50Details.verify(new File(arg.substring(1)));
            check(arg.startsWith("+") ? ok : arg.startsWith("-") && !ok, "unexpected " + arg);
        }
        System.out.println("RAW50 gallery details OK, real files checked " + args.length);
    }
}
