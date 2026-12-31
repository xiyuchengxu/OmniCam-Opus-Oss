package local.jiege.hook.master;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.imageio.ImageIO;

/** Desktop regression for the GT8 single-frame DNG directory rewrite. */
public final class Gt8DngPreviewTest {
    private Gt8DngPreviewTest() {}

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static ByteBuffer le(byte[] a) {
        return ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int entry(byte[] a, int offset, int tag) {
        ByteBuffer buf = le(a);
        int count = buf.getShort(offset);
        for (int i = 0; i < count; ++i) {
            int p = offset + 2 + 12 * i;
            if ((buf.getShort(p) & 0xffff) == tag) return p;
        }
        return -1;
    }

    private static int value(byte[] a, int offset, int tag) {
        int p = entry(a, offset, tag);
        check(p >= 0, "missing field " + tag);
        return le(a).getInt(p + 8);
    }

    private static byte[] input() {
        int[][] tags = {
            {254,4,1,0}, {256,4,1,64}, {257,4,1,48}, {258,3,1,16}, {259,3,1,1},
            {262,3,1,32803}, {273,4,48,512}, {274,3,1,6}, {277,3,1,1}, {278,4,1,1},
            {279,4,48,704}, {284,3,1,1}, {33421,3,2,0x00020002}, {33422,1,4,0x02010100},
            {50706,1,4,0x0401}, {50713,3,2,0x00020002}, {50714,5,4,352}, {50717,4,1,1023},
            {50721,10,9,384}, {50728,5,3,456}, {50730,10,1,904}, {50778,3,1,21}
        };
        ByteBuffer b = le(new byte[1024 + 64 * 48 * 2]);
        b.putInt(0x002a4949).putInt(8).putShort((short) tags.length);
        for (int[] t : tags) {
            b.putShort((short) t[0]).putShort((short) t[1]).putInt(t[2]).putInt(t[3]);
        }
        for (int i = 0; i < 48; i++) {
            b.putInt(512 + 4 * i, 1024 + 128 * i);
            b.putInt(704 + 4 * i, 128);
        }
        b.position(352);
        for (int v : new int[]{6400, 6403, 6403, 6400}) b.putInt(v).putInt(100);
        for (int v : new int[]{8504,-2761,-835,-4157,12484,2047,-952,2223,5016})
            b.putInt(v).putInt(10000);
        for (int v : new int[]{455, 1024, 538}) b.putInt(v).putInt(1024);
        b.putInt(904, -40).putInt(908, 100);
        for (int i = 1024; i < b.capacity(); i += 2) b.putShort(i, (short) (i % 1023));
        return b.array();
    }

    private static int neutral(byte[] source, float signal) {
        byte[] bytes = source.clone();
        Gt8DngPreview.Layout layout = Gt8DngPreview.inspect(bytes);
        ByteBuffer data = le(bytes);
        for (int y = 0; y < layout.height; y++) {
            for (int x = 0; x < layout.width; x++) {
                int site = 2 * (y % 2) + x % 2;
                int value = Math.round(layout.black[site] + signal / layout.wb[layout.cfa[site]]);
                data.putShort(layout.first + 2 * (y * layout.width + x), (short) value);
            }
        }
        byte[] before = bytes.clone();
        int[] rowCount = {0}, center = {0};
        boolean ok = new Gt8BayerPreview(bytes, layout).render(true, (y, row) -> {
            check(row.length == 32 && rowCount[0]++ == y, "preview row order");
            center[0] = row[16];
        });
        check(ok && rowCount[0] == 24 && Arrays.equals(bytes, before), "read-only render");
        return center[0];
    }

    private static int[] curve(int mid, int upper, int hi, boolean auto) {
        int[] result = new int[4097];
        Gt8BayerPreview.fillCurve(result, mid, upper, hi, auto);
        check(result[0] == 0 && result[4096] == 255, "preserve black and white");
        for (int i = 1; i <= 4096; i++) check(result[i] >= result[i-1], "no tone reversal");
        return result;
    }

    private static void testLightResponse() {
        // Normalized green levels from GT8 Pro single-frame captures. No image fixtures required.
        int[] manual = curve(78, 147, 616, false);
        int[] adapted = curve(78, 147, 616, true);
        check(manual[78] < 60 && adapted[78] >= 85 && adapted[78] <= 100, "midtone correction");
        check(adapted[3700] - manual[3700] <= 1, "preserve near-white highlights");
        int[] tabletop = curve(107, 187, 861, true);
        check(tabletop[107] >= 105 && tabletop[107] <= 125, "table and keyboard midtones");
        check(tabletop[655] - curve(107, 187, 861, false)[655] < 30, "protect keycaps");
        check(Arrays.equals(curve(52, 128, 2012, true), curve(52, 128, 2012, false)),
                "backlit sample already balanced");
        check(Arrays.equals(curve(4, 12, 45, true), curve(4, 12, 45, false)), "noise floor");
        check(Arrays.equals(curve(256, 750, 1900, true), curve(256, 750, 1900, false)), "bright scene");
        for (int v : new int[]{0, 8, 9, 15, 32, 144, 256, 1024, 4096}) {
            curve(v, v, v, true);
            curve(v, v, 4096, true);
        }
    }

    private static void testExif(byte[] jpeg) {
        // Expand the tiny fixture to leave space for the EXIF directory and GPS.
        byte[] base = input();
        byte[] raw = Arrays.copyOf(base, 2048 + 128 * 96);
        ByteBuffer b = le(raw);
        int add = entry(base, 8, 50706);
        System.arraycopy(base, add, raw, add + 60, 278 - add);
        b.putShort(8, (short) 27).position(add);
        for (int[] t : new int[][]{{33434,5,1540}, {33437,5,1548}, {34853,4,1564},
                {34855,3,160}, {37386,5,1556}}) {
            b.putShort((short) t[0]).putShort((short) t[1]).putInt(1).putInt(t[2]);
        }
        b.position(1540);
        b.putInt(1).putInt(50).putInt(18).putInt(10).putInt(500).putInt(100);
        b.putShort((short) 1).putShort((short) 0).putShort((short) 1).putInt(4).putInt(0x0302).putInt(0);
        b.putInt(entry(raw, 8, 257) + 8, 96);
        b.putInt(entry(raw, 8, 273) + 4, 96);
        b.putInt(entry(raw, 8, 279) + 4, 96).putInt(entry(raw, 8, 279) + 8, 1024);
        for (int i = 0; i < 96; ++i) {
            b.putInt(512 + i * 4, 2048 + 128 * i);
            b.putInt(1024 + i * 4, 128);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            ImageIO.write(new BufferedImage(32, 48, BufferedImage.TYPE_INT_RGB), "jpg", bytes);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        byte[] original = raw.clone();
        for (int ev : new int[]{-6, -3, 0, 2}) {
            Gt8RawExif info = new Gt8RawExif(ev, 1, 6, 24, 5, 1.8f, null);
            byte[] dng = Gt8DngPreview.embed(raw, bytes.toByteArray(), 32, 48, info);
            int exif = value(dng, 8, 34665), sub = value(dng, 8, 330);
            int offsets = value(dng, sub, 273);
            check(exif == 512 && Arrays.equals(original, raw), "non-destructive EXIF");
            check(Arrays.equals(raw, 512, 896, dng, offsets, offsets + 384)
                    && Arrays.equals(raw, 2048, raw.length, dng, 2048, raw.length), "RAW strips");
            check(value(dng, 8, 34853) == 1564 && Arrays.equals(raw, 1564, 1582, dng, 1564, 1582)
                    && value(dng, 8, 50730) == 904 && le(dng).getInt(904) == -40, "GPS and baseline");
            int cursor = exif + 6 + le(dng).getShort(exif) * 12;
            for (int t : new int[]{33434,33437,37380,37386,37510,41988,42036}) {
                int pos = value(dng, exif, t);
                check(pos >= cursor && pos < 896, "forward-only EXIF values");
                cursor = pos + 8;
            }
            String mode = "ASCII\0\0\0oplus_34360787232\0";
            check(le(dng).getShort(entry(dng, exif, 37510)+2) == 7 &&
                    new String(dng, value(dng, exif, 37510), mode.length(), StandardCharsets.US_ASCII)
                            .equals(mode), "Master RAW gallery comment");
            int bias = value(dng, exif, 37380), zoom = value(dng, exif, 41988);
            check(le(dng).getShort(entry(dng, exif, 37380) + 2) == 10
                    && le(dng).getInt(bias) == ev && le(dng).getInt(bias + 4) == 6, "signed EV");
            check(value(dng, exif, 41989) == 24 && le(dng).getInt(zoom) == 24
                    && le(dng).getInt(zoom + 4) == 21, "equivalent and zoom");
            check(value(dng, exif, 34855) == 160 && le(dng).getInt(value(dng, exif, 33434) + 4) == 50
                    && le(dng).getInt(value(dng, exif, 33437)) == 18
                    && le(dng).getInt(value(dng, exif, 37386)) == 500, "original exposure fields");
            String lens = "realme GT 8 Pro wide camera 21mm f/1.8\0";
            check(new String(dng, value(dng, exif, 42036), lens.length(), StandardCharsets.US_ASCII)
                    .equals(lens), "wide lens");
        }
        check(new Gt8RawExif(2, 0, 0, 0, 0, 0, null).biasDenominator == 0, "unknown step");
        check(new Gt8RawExif(0, 0, 0, 0, 0, 0, null).biasDenominator == 1, "zero without step");
        check(new Gt8RawExif(null, 1, 6, 0, 0, 0, null).lensName() == null, "unknown lens");
        check(Gt8RawExif.equivalentMm(2, 5f, 1.1428572f, 1f) == 24
                && Gt8RawExif.equivalentMm(2, 5f, 1f, 0.875f) == 21
                && Gt8RawExif.equivalentMm(3, 2.31f, 1f, 0.6f) == 16
                && Gt8RawExif.equivalentMm(4, 15.38f, 1f, 2.7f) == 65
                && Gt8RawExif.equivalentMm(0, 15.38f, 3f, 3f) == 72, "zoom basis");
        check(Gt8DngPreview.embed(raw, jpeg, 32, 24) == raw, "aspect mismatch");
    }

    private static void testFullRender() throws IOException {
        for (int pattern : new int[]{0x02010100, 0x00010102, 0x01020001, 0x01000201}) {
            byte[] raw = input();
            ByteBuffer b = le(raw);
            b.putInt(entry(raw, 8, 33422) + 8, pattern);
            Gt8DngPreview.Layout l = Gt8DngPreview.inspect(raw);
            check(l != null, "Bayer phase");
            for (int y = 0; y < l.height; y++) {
                for (int x = 0; x < l.width; x++) {
                    int site = (y % 2) * 2 + x % 2;
                    // Two green sites in the same 2x2 have opposite detail.
                    // Their average is flat, so enlarging a half render cannot pass.
                    float signal = l.cfa[site] == 1 && x >= 20 && x < 44
                            ? (y % 2 == 0 ? 300 : 100) : 200;
                    int v = Math.round(l.black[site] + signal / l.wb[l.cfa[site]]);
                    b.putShort(l.first + 2 * (y * l.width + x), (short) v);
                }
            }
            byte[] before = raw.clone();
            BufferedImage image = new BufferedImage(l.width, l.height, BufferedImage.TYPE_INT_RGB);
            int[] rows = {0};
            check(new Gt8BayerPreview(raw, l).renderFull(true, (y, row) -> {
                check(row.length == l.width && y == rows[0]++, "full scanline");
                image.setRGB(0, y, l.width, 1, row, 0, l.width);
            }), "full render");
            check(rows[0] == l.height && Arrays.equals(raw, before), "all sensor rows read-only");
            int x = l.cfa[0] == 1 ? 30 : 31;
            check(((image.getRGB(x, 20) >> 8) & 255) > ((image.getRGB(x ^ 1, 21) >> 8) & 255) + 15,
                    "individual green photosites preserved");
            for (int y : new int[]{0, 1, 46, 47}) {
                for (int edge : new int[]{0, 1, 62, 63}) {
                    int pixel = image.getRGB(edge, y);
                    int r = (pixel >> 16) & 255, g = (pixel >> 8) & 255, blue = pixel & 255;
                    check(g > 40 && Math.abs(r - g) < 4 && Math.abs(blue - g) < 4, "mirrored border");
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "jpg", out);
            byte[] dng = Gt8DngPreview.embed(raw, out.toByteArray(), l.width, l.height);
            int sub = value(dng, 8, 330);
            check(value(dng, 8, 256) == 64 && value(dng, 8, 257) == 48
                    && value(dng, sub, 256) == 64 && value(dng, sub, 257) == 48
                    && value(dng, 8, 254) == 1 && value(dng, sub, 254) == 0, "full IFDs");
            check(Arrays.equals(raw, l.first, raw.length, dng, l.first, raw.length), "unchanged RAW");
        }
    }

    public static void main(String[] args) throws IOException {
        testLightResponse();
        testFullRender();
        byte[] raw = input(), original = raw.clone();
        Gt8DngPreview.Layout layout = Gt8DngPreview.inspect(raw);
        check(layout != null && layout.width == 64 && layout.height == 48 && layout.first == 1024
                && layout.white == 1023, "uncompressed sensor raster");
        check(Arrays.equals(layout.cfa, new int[]{0, 1, 1, 2})
                && Arrays.equals(layout.black, new float[]{64, 64.03f, 64.03f, 64}), "RGGB levels");
        check(Arrays.equals(layout.wb, new float[]{1024f / 455, 1, 1024f / 538})
                && layout.matrix[0] == 0.8504f && layout.matrix[1] == -0.2761f, "D65 colour metadata");
        byte[] bggr = raw.clone();
        le(bggr).putInt(entry(bggr, 8, 33422) + 8, 0x00010102);
        check(Arrays.equals(Gt8DngPreview.inspect(bggr).cfa, new int[]{2,1,1,0}), "BGGR site order");
        check(Gt8BayerPreview.colorMatrix(new float[9]) == null, "reject singular matrix");
        check(neutral(raw, 0) == 0xff000000, "black level");
        int gray = neutral(raw, 120);
        check(gray == neutral(bggr, 120), "sensor phases render the same white balance");
        int red = gray >> 16 & 255, green = gray >> 8 & 255, blue = gray & 255;
        check(Math.abs(green - red) < 4 && Math.abs(green - blue) < 4, "neutral D65 output");
        check((neutral(raw, 10) & 255) > 10 && (neutral(raw, 10) & 255) < green
                && (neutral(raw, 940) & 255) > 245, "open shadows and retain highlights");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB), "jpg", out);
        byte[] jpeg = out.toByteArray();
        testExif(jpeg);
        byte[] landscape = raw.clone();
        int direction = entry(landscape, 8, 274) + 8;
        le(landscape).putInt(direction, 9);
        Gt8RawExif normal = new Gt8RawExif(0, 1, 6, 24, 5, 1.8f, null);
        Gt8RawExif zero = new Gt8RawExif(0, 1, 6, 24, 5, 1.8f, null, true).withLens("GT8 wide");
        check(Gt8DngPreview.inspect(landscape, normal) == null
                && Gt8DngPreview.inspect(landscape, zero) != null, "require explicit zero rotation");
        byte[] repaired = Gt8DngPreview.embed(landscape, jpeg, 32, 24, zero);
        check(value(repaired, 8, 274) == 1 && value(landscape, 8, 274) == 9
                && value(repaired, 8, 259) == 7, "normalize 9 only in output");
        check(Arrays.equals(landscape, 1024, landscape.length, repaired, 1024, landscape.length),
                "zero rotation CFA unchanged");
        check(value(Gt8DngPreview.embed(raw, jpeg, 32, 24, zero), 8, 274) == 6, "keep valid orientation");
        le(landscape).putInt(direction, 10);
        check(Gt8DngPreview.inspect(landscape, zero) == null, "reject other invalid orientations");
        byte[] dng = Gt8DngPreview.embed(raw, jpeg, 32, 24);
        check(dng != raw && Arrays.equals(original, raw), "no in-place modification");
        check(value(dng, 8, 254) == 1 && value(dng, 8, 259) == 7
                && value(dng, 8, 262) == 6 && value(dng, 8, 274) == 6, "JPEG orientation");
        int start = value(dng, 8, 273), length = value(dng, 8, 279);
        check(length == jpeg.length && Arrays.equals(jpeg, Arrays.copyOfRange(dng, start, start + length)),
                "JPEG preserved");
        check(ImageIO.read(new ByteArrayInputStream(dng, start, length)).getWidth() == 32, "JPEG decodes");
        check(value(dng, 8, 50730) == 904 && le(dng).getInt(904) == -40, "baseline preserved");
        int sub = value(dng, 8, 330);
        check(value(dng, sub, 254) == 0 && value(dng, sub, 259) == 1
                && value(dng, sub, 262) == 32803 && value(dng, sub, 50717) == 1023, "CFA preserved");
        check(value(dng, sub, 273) == 512 && value(dng, sub, 279) == 704, "strip tables unchanged");
        check(Arrays.equals(raw, 512, raw.length, dng, 512, raw.length), "sensor bytes unchanged");
        check(Gt8DngPreview.embed(dng, jpeg, 32, 24) == dng, "idempotent on existing preview");
        check(Gt8DngPreview.inspect(dng) == null, "no double rendering");
        byte[] footer = ("\0\0\0N[{\"length\":4,\"name\":\"private.emptyspace\","
                + "\"offset\":4,\"version\":1}]\0wtmkJ\0\0\0").getBytes(StandardCharsets.US_ASCII);
        byte[] vendor = Arrays.copyOf(raw, raw.length + footer.length);
        System.arraycopy(footer, 0, vendor, raw.length, footer.length);
        byte[] wrapped = Gt8DngPreview.embed(vendor, jpeg, 32, 24);
        check(wrapped != vendor && wrapped.length == dng.length + 78
                && Arrays.equals(wrapped, 0, dng.length, dng, 0, dng.length)
                && Arrays.equals(wrapped, dng.length, wrapped.length, footer, 0, footer.length),
                "preserve empty OEM watermark footer at EOF");
        vendor[raw.length + 4] = 0;
        check(Gt8DngPreview.embed(vendor, jpeg, 32, 24) == vendor, "unknown trailer untouched");
        check(Gt8DngPreview.embed(null, jpeg, 32, 24) == null, "missing RAW");
        check(Gt8DngPreview.embed(raw, null, 32, 24) == raw, "missing JPEG");
        check(Gt8DngPreview.embed(raw, jpeg, 24, 32) == raw, "wrong orientation");
        check(Gt8DngPreview.embed(raw, jpeg, 64, 48) == raw, "JPEG dimensions mismatch");
        byte[] truncated = Arrays.copyOf(raw, raw.length - 1);
        check(Gt8DngPreview.embed(truncated, jpeg, 32, 24) == truncated, "short last strip");
        for (int[] change : new int[][] {
                {0, 0}, {4, 42}, {8, 257}, {entry(raw, 8, 50778) + 12, 1},
                {entry(raw, 8, 274) + 8, 9}, {entry(raw, 8, 50778) + 8, 17},
                {entry(raw, 8, 33421) + 8, 0x10002}, {entry(raw, 8, 33422) + 8, 0x01010200},
                {entry(raw, 8, 33422) + 8, 0x03010100}, {entry(raw, 8, 50717) + 8, 64},
                {entry(raw, 8, 50714) + 8, 1024}, {entry(raw, 8, 50721) + 8, -1},
                {entry(raw, 8, 50728) + 4, 1}, {entry(raw, 8, 257) + 8, 47},
                {352, -100}, {356, 0}, {384, Integer.MIN_VALUE}, {388, 0}, {456, 0}, {460, 0},
                {entry(raw, 8, 262) + 8, 2}, {entry(raw, 8, 259) + 8, 7},
                {entry(raw, 8, 273) + 8, Integer.MAX_VALUE}, {entry(raw, 8, 279) + 4, Integer.MAX_VALUE},
                {512, 0}, {704, -1}, {entry(raw, 8, 50730) + 8, 10}
        }) {
            byte[] invalid = raw.clone();
            le(invalid).putInt(change[0], change[1]);
            check(Gt8DngPreview.inspect(invalid) == null, "reject invalid layout at " + change[0]);
            check(Gt8DngPreview.embed(invalid, jpeg, 32, 24) == invalid, "malformed at " + change[0]);
        }
        jpeg[jpeg.length - 1] = 0;
        check(Gt8DngPreview.embed(raw, jpeg, 32, 24) == raw, "unterminated JPEG");
        System.out.println("PASS GT8 DNG embedded preview, orientation, unchanged CFA and malformed input");
    }
}
