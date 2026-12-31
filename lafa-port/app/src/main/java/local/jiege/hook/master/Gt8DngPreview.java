package local.jiege.hook.master;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.TreeMap;

/**
 * Adds a sensor-oriented JPEG to the GT8 Android DngCreator layout. Like the camera's
 * own super_raw files, IFD0 describes the preview and SubIFDs[0] describes the CFA.
 * Sensor strips stay at their original absolute offsets.
 */
final class Gt8DngPreview {
    private static final int IFD0 = 8;
    private static final int SHORT = 3, LONG = 4;
    private static final ByteOrder LE = ByteOrder.LITTLE_ENDIAN;
    // Some 7.006.424 builds append this empty watermark directory after encoding.
    private static final byte[] EMPTY_FOOTER = ("\0\0\0N[{\"length\":4,\"name\":\"private.emptyspace\","
            + "\"offset\":4,\"version\":1}]\0wtmkJ\0\0\0").getBytes(StandardCharsets.US_ASCII);

    private Gt8DngPreview() {}

    /** Little-endian uncompressed Bayer, two bytes per site with no row padding. */
    static final class Layout {
        final int width, height, first, white;
        final float[] black, wb, matrix, display;
        final int[] cfa;

        Layout(int width, int height, int first, int white, float[] black, float[] wb,
               float[] matrix, int[] cfa) {
            this(width, height, first, white, black, wb, matrix, cfa, null);
        }

        Layout(int width, int height, int first, int white, float[] black, float[] wb,
               float[] matrix, int[] cfa, float[] display) {
            this.display = display;
            this.width = width;
            this.height = height;
            this.first = first;
            this.white = white;
            this.black = black;
            this.wb = wb;
            this.matrix = matrix;
            this.cfa = cfa;
        }
    }

    static Layout inspect(byte[] dng) {
        return inspect(dng, null);
    }

    static Layout inspect(byte[] dng, Gt8RawExif metadata) {
        return inspect(dng, new TreeMap<>(), new TreeMap<>(), metadata);
    }

    private static Layout inspect(byte[] dng, TreeMap<Integer, byte[]> root, TreeMap<Integer, byte[]> raw,
                                  Gt8RawExif metadata) {
        if (dng == null || dng.length < 32 || dng.length > 64 * 1024 * 1024) return null;
        try {
            ByteBuffer src = ByteBuffer.wrap(dng).order(LE);
            if (src.getInt(0) != 0x002a4949 || src.getInt(4) != IFD0) return null;
            int count = u16(src, IFD0);
            int directoryEnd = IFD0 + 6 + count * 12;
            if (count < 16 || count > 128 || directoryEnd >= dng.length
                    || src.getInt(directoryEnd - 4) != 0) return null;
            int last = 0;
            int metadataEnd = directoryEnd;
            for (int i = 0; i < count; ++i) {
                int pos = IFD0 + 2 + i * 12;
                int tag = u16(src, pos);
                if (tag <= last) return null;
                last = tag;
                int type = u16(src, pos + 2);
                int size = typeSize(type);
                int n = src.getInt(pos + 4);
                int value = src.getInt(pos + 8);
                long bytes = (long) n * size;
                if (bytes <= 0) return null;
                if (bytes > 4) {
                    if (value < directoryEnd || value + bytes > dng.length) return null;
                    metadataEnd = Math.max(metadataEnd, value + (int) bytes);
                }
                switch (tag) {
                    // No tiles, pre-existing preview, secondary IFD or nonstandard compression.
                    case 317, 322, 323, 324, 325, 330, 513, 514, 529, 530, 531, 532,
                            50712, 50715, 50716 -> { return null; }
                    case 34665, 34853 -> {
                        if (type != LONG || n != 1 || value < directoryEnd || value > dng.length - 6)
                            return null;
                        long end = value + 6L + 12L * u16(src, value);
                        if (end > dng.length) return null;
                        metadataEnd = Math.max(metadataEnd, (int) end);
                    }
                    default -> { }
                }
                (sensorTag(tag) ? raw : root).put(tag, Arrays.copyOfRange(dng, pos, pos + 12));
            }

            int width = scalar(raw, 256), height = scalar(raw, 257);
            int orientation = scalar(root, 274);
            // 7.006.424 Util.buildRawImage calls setOrientation only for
            // 90/180/270. At 0 degrees the RMX5200 creator leaves a 9.
            // Fix only the copied directory for this exact matched capture.
            if (orientation == 9 && metadata != null && metadata.zeroRotation
                    && shape(root.get(274), SHORT, 1)) {
                orientation = 1;
                set(root, 274, SHORT, 1, orientation);
            }
            if (!shape(root.get(50706), 1, 4) || root.get(50706)[8] != 1
                    || orientation < 1 || orientation > 8 || scalar(raw, 254) != 0
                    || scalar(raw, 258) != 16 || scalar(raw, 259) != 1 || scalar(raw, 262) != 32803
                    || scalar(raw, 277) != 1 || scalar(raw, 278) != 1 || scalar(raw, 284) != 1
                    || width < 2 || height < 2 || width > 8192 || height > 8192
                    || ((width | height) & 1) != 0) return null;
            // Android DngCreator emits one contiguous 16-bit strip per row.
            int offsets = longArray(raw, 273, height);
            int lengths = longArray(raw, 279, height);
            int stride = width * 2;
            if (offsets < 0 || lengths < 0) return null;
            int first = src.getInt(offsets);
            if ((first & 1) != 0 || first < metadataEnd || first > dng.length - height * stride) return null;
            int end = first + height * stride;
            int footerSize = dng.length - end;
            if (footerSize != 0 && (footerSize != EMPTY_FOOTER.length ||
                    !Arrays.equals(dng, end, dng.length, EMPTY_FOOTER, 0, footerSize))) return null;
            for (int row = 0; row < height; ++row) {
                if (src.getInt(offsets + row * 4) != first + stride * row
                        || src.getInt(lengths + row * 4) != stride) return null;
            }
            if (!twoByTwo(raw.get(33421)) || !twoByTwo(raw.get(50713))
                    || !shape(raw.get(33422), 1, 4) || scalar(root, 50778) != 21
                    || (raw.containsKey(50711) && scalar(raw, 50711) != 1)) return null;
            byte[] planes = raw.get(50710);
            if (planes != null && (!shape(planes, 1, 3) || planes[8] != 0
                    || planes[9] != 1 || planes[10] != 2)) return null;
            int[] cfa = new int[4];
            int[] counts = new int[3];
            for (int i = 0; i < 4; i++) {
                int channel = raw.get(33422)[8 + i] & 255;
                if (channel > 2) return null;
                cfa[i] = channel;
                counts[channel]++;
            }
            if (counts[0] != 1 || counts[1] != 2 || counts[2] != 1 || cfa[0] + cfa[3] != 2) return null;

            int white = scalar(raw, 50717);
            if (white < 255 || white > 65535) return null;
            float[] black = rationals(src, raw.get(50714), 5, 4);
            float[] wb = rationals(src, root.get(50728), 5, 3);
            float[] matrix = rationals(src, root.get(50721), 10, 9);
            if (black == null || wb == null || matrix == null) return null;
            for (float v : black) if (v < 0 || v >= white - 1) return null;
            // AsShotNeutral is the camera response to neutral light, not the channel gains.
            float green = wb[1];
            for (int i = 0; i < 3; i++) {
                if (wb[i] <= 0 || wb[i] > 8) return null;
                wb[i] = green / wb[i];
                if (wb[i] < 0.125f || wb[i] > 8) return null;
            }
            for (float v : matrix) if (Math.abs(v) > 8) return null;
            float det = matrix[0] * (matrix[4] * matrix[8] - matrix[5] * matrix[7])
                    - matrix[1] * (matrix[3] * matrix[8] - matrix[5] * matrix[6])
                    + matrix[2] * (matrix[3] * matrix[7] - matrix[4] * matrix[6]);
            if (Math.abs(det) < 1e-4f) return null;
            return new Layout(width, height, first, white, black, wb, matrix, cfa);
        } catch (RuntimeException unsupported) {
            return null;
        }
    }

    private static boolean shape(byte[] field, int type, int count) {
        if (field == null) return false;
        ByteBuffer b = ByteBuffer.wrap(field).order(LE);
        return u16(b, 2) == type && b.getInt(4) == count;
    }

    private static boolean twoByTwo(byte[] field) {
        return shape(field, SHORT, 2) && ByteBuffer.wrap(field).order(LE).getInt(8) == 0x00020002;
    }

    /** All referenced TIFF values have already been bounded to the metadata region. */
    private static float[] rationals(ByteBuffer src, byte[] field, int type, int count) {
        if (!shape(field, type, count)) return null;
        int pos = ByteBuffer.wrap(field).order(LE).getInt(8);
        float[] result = new float[count];
        for (int i = 0; i < count; i++, pos += 8) {
            int num = src.getInt(pos), den = src.getInt(pos + 4);
            if (den <= 0 || (type == 5 && num < 0)) return null;
            result[i] = (float) num / den;
        }
        return result;
    }

    static byte[] embed(byte[] dng, byte[] jpeg, int w, int h) {
        return embed(dng, jpeg, w, h, null);
    }

    static byte[] embed(byte[] dng, byte[] jpeg, int w, int h, Gt8RawExif metadata) {
        if (jpeg == null || jpeg.length < 32 || jpeg.length > 8 * 1024 * 1024
                || w <= 0 || h <= 0 || w > 8192 || h > 8192) return dng;
        try {
            TreeMap<Integer, byte[]> root = new TreeMap<>();
            TreeMap<Integer, byte[]> raw = new TreeMap<>();
            Layout layout = inspect(dng, root, raw, metadata);
            if (layout == null || layout.width < w || layout.height < h
                    || layout.width * h != layout.height * w) return dng;
            int sampling = jpegSampling(jpeg, w, h);
            if (sampling == 0) return dng;
            int count = root.size() + raw.size();
            int directoryEnd = IFD0 + 6 + count * 12;
            int end = layout.first + layout.width * layout.height * 2;
            int footerSize = dng.length - end;

            int tail = (end + 3) & ~3;
            int sub = tail;
            // Reuse the start of the original row-offset table for a nearby ExifIFD.
            // Move the table verbatim beside the CFA directory. Never move pixel data.
            int exifOffset = longArray(raw, 273, layout.height);
            int tableSize = 4 * layout.height;
            byte[] exif = new byte[0];
            if (metadata != null && !root.containsKey(34665)
                    && isolatedTable(dng, count, exifOffset, tableSize)) {
                exif = metadata.directory(dng, root, exifOffset, layout.width, layout.height);
                if (exif.length > tableSize) return embed(dng, jpeg, w, h);
                set(raw, 273, LONG, layout.height, tail);
                sub += tableSize;
            }
            int bits = sub + 6 + 12 * raw.size();
            int start = bits + 6;
            set(root, 254, LONG, 1, 1);
            set(root, 256, LONG, 1, w);
            set(root, 257, LONG, 1, h);
            set(root, 258, SHORT, 3, bits);
            set(root, 259, SHORT, 1, 7); // JPEG
            set(root, 262, SHORT, 1, 6); // YCbCr
            set(root, 273, LONG, 1, start);
            set(root, 277, SHORT, 1, 3);
            set(root, 278, LONG, 1, h);
            set(root, 279, LONG, 1, jpeg.length);
            set(root, 284, SHORT, 1, 1);
            set(root, 330, LONG, 1, sub);
            set(root, 530, SHORT, 2, sampling);
            set(root, 531, SHORT, 1, 1); // Centered chroma
            if (root.size() > count) return dng;

            byte[] result = Arrays.copyOf(dng, start + jpeg.length + footerSize);
            Arrays.fill(result, IFD0, directoryEnd, (byte) 0);
            ByteBuffer out = ByteBuffer.wrap(result).order(LE);
            write(out, IFD0, root);
            if (exif.length > 0) {
                System.arraycopy(dng, exifOffset, result, tail, tableSize);
                out.position(exifOffset);
                out.put(exif);
            }
            write(out, sub, raw);
            out.putShort((short) 8).putShort((short) 8).putShort((short) 8).put(jpeg);
            if (footerSize > 0) out.put(EMPTY_FOOTER);
            return result;
        } catch (RuntimeException unsupported) {
            return dng;
        }
    }

    static int typeSize(int type) {
        return switch (type) {
            case 1, 2, 6, 7 -> 1;
            case 3, 8 -> 2;
            case 4, 9, 11 -> 4;
            case 5, 10, 12 -> 8;
            default -> 0;
        };
    }

    private static boolean isolatedTable(byte[] dng, int count, int start, int size) {
        ByteBuffer src = ByteBuffer.wrap(dng).order(LE);
        if ((start & 1) != 0) return false;
        for (int i = 0; i < count; ++i) {
            int p = IFD0 + 2 + 12 * i;
            int tag = u16(src, p);
            if (tag == 273) continue;
            int off = src.getInt(p + 8);
            if (tag == 34853 && off < start + size) return false; // GPS directory
            int bytes = typeSize(u16(src, p + 2)) * src.getInt(p + 4);
            if (bytes > 4 && off < start + size && off + bytes > start) return false;
        }
        return true;
    }

    private static boolean sensorTag(int tag) {
        return switch (tag) {
            case 254, 256, 257, 258, 259, 262, 273, 277, 278, 279, 284, 33421, 33422,
                    50710, 50711, 50712, 50713, 50714, 50715, 50716, 50717, 50718, 50719, 50720,
                    50733, 50738, 50780, 50829, 50830, 51008, 51009, 51022, 51125 -> true;
            default -> false;
        };
    }

    private static int u16(ByteBuffer b, int off) {
        return b.getShort(off) & 0xffff;
    }

    private static int scalar(TreeMap<Integer, byte[]> tags, int key) {
        if (!tags.containsKey(key)) return -1;
        ByteBuffer b = ByteBuffer.wrap(tags.get(key)).order(LE);
        if (b.getInt(4) != 1) return -1;
        return switch (u16(b, 2)) {
            case LONG -> b.getInt(8);
            case SHORT -> u16(b, 8);
            default -> -1;
        };
    }

    private static int longArray(TreeMap<Integer, byte[]> tags, int key, int size) {
        if (!tags.containsKey(key)) return -1;
        ByteBuffer b = ByteBuffer.wrap(tags.get(key)).order(LE);
        return u16(b, 2) == LONG && b.getInt(4) == size ? b.getInt(8) : -1;
    }

    private static void set(TreeMap<Integer, byte[]> tags, int tag, int type, int count, int value) {
        tags.put(tag, ByteBuffer.allocate(12).order(LE).putShort((short) tag).putShort((short) type)
                .putInt(count).putInt(value).array());
    }

    private static void write(ByteBuffer dst, int offset, TreeMap<Integer, byte[]> tags) {
        dst.position(offset);
        dst.putShort((short) tags.size());
        for (byte[] entry : tags.values()) dst.put(entry);
        dst.putInt(0);
    }

    // Bitmap.compress produces baseline, 8-bit, three-component JPEG. Read the SOF sampling
    // factors instead of assuming every encoder uses the same chroma subsampling.
    static int jpegSampling(byte[] jpeg, int w, int h) {
        ByteBuffer b = ByteBuffer.wrap(jpeg);
        if (u16(b, 0) != 0xffd8 || u16(b, jpeg.length - 2) != 0xffd9) return 0;
        int sampling = 0;
        for (int i = 2; i + 4 <= jpeg.length - 2; ) {
            int marker = u16(b, i);
            int len = u16(b, i + 2);
            if (marker < 0xff01 || len < 2 || i + 2 + len > jpeg.length - 2) return 0;
            if (marker == 0xffc0) {
                if (len != 17 || sampling != 0 || b.get(i + 4) != 8 || u16(b, i + 5) != h
                        || u16(b, i + 7) != w || b.get(i + 9) != 3
                        || b.get(i + 14) != 0x11 || b.get(i + 17) != 0x11) return 0;
                int y = b.get(i + 11) & 0xff;
                int xStep = y >>> 4, yStep = y & 15;
                if ((xStep != 1 && xStep != 2) || (yStep != 1 && yStep != 2)) return 0;
                sampling = xStep | (yStep << 16);
            }
            if (marker == 0xffda) return len == 12 && i + 2 + len < jpeg.length - 2 ? sampling : 0;
            i += 2 + len;
        }
        return 0;
    }
}
