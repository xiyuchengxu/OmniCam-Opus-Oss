package local.jiege.hook.master;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.TreeMap;

/** Little-endian DNG. The JPEG and the uncompressed sensor strip have separate directories. */
final class Gt8Raw50Dng {
    static final int WIDTH = 8192, HEIGHT = 6144, BYTES = WIDTH * HEIGHT * 2;
    private static final int ROOT = 8, RAW = 512, EXIF = 1024, GPS = 1280, EXTRA = 1536, HEADER = 4096;
    private final ByteBuffer out;
    private int extra = EXTRA;

    private Gt8Raw50Dng(byte[] data) {
        out = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0x002a4949).putInt(ROOT);
    }

    private final class Ifd {
        final TreeMap<Integer, byte[]> fields = new TreeMap<>();

        void field(int tag, int type, int n, byte[] value) {
            ByteBuffer f = little(12);
            f.putShort((short) tag).putShort((short) type).putInt(n);
            if (value.length <= 4) f.put(value);
            else {
                if (extra + value.length > HEADER) throw new IllegalArgumentException("DNG metadata");
                f.putInt(extra);
                out.position(extra);
                out.put(value);
                extra = (out.position() + 3) & ~3;
            }
            fields.put(tag, f.array());
        }

        void ascii(int tag, String text) {
            byte[] bytes = (text + "\0").getBytes(StandardCharsets.US_ASCII);
            field(tag, 2, bytes.length, bytes);
        }

        void values(int tag, int type, int... values) {
            ByteBuffer buf = little(values.length * (type == 1 ? 1 : type == 3 ? 2 : 4));
            for (int v : values) {
                if (type == 1) buf.put((byte) v);
                else if (type == 3) buf.putShort((short) v);
                else buf.putInt(v);
            }
            field(tag, type, values.length, buf.array());
        }

        void fraction(int tag, int type, int n, int d) {
            if (d <= 0) throw new IllegalArgumentException("Invalid denominator");
            field(tag, type, 1, little(8).putInt(n).putInt(d).array());
        }

        void numbers(int tag, int type, float[] numbers) {
            ByteBuffer buf = little(8 * numbers.length);
            for (float v : numbers) {
                if (!Float.isFinite(v) || Math.abs(v) > 2000 || (type == 5 && v < 0))
                    throw new IllegalArgumentException("Calibration");
                buf.putInt(Math.round(v * 1000000)).putInt(1000000);
            }
            field(tag, type, numbers.length, buf.array());
        }

        void write(int start, int limit) {
            if (start + 6 + 12 * fields.size() > limit) throw new IllegalArgumentException("IFD overflow");
            out.position(start);
            out.putShort((short) fields.size());
            for (byte[] entry : fields.values()) out.put(entry);
            out.putInt(0);
        }
    }

    private static ByteBuffer little(int length) {
        return ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
    }

    // Copy only the location already attached to the camera's current capture.
    record Geo(double latitude, double longitude, long time) {
        static Geo from(double lat, double lon, long time) {
            if (!(Math.abs(lat) <= 90 && Math.abs(lon) <= 180) || (lat == 0 && lon == 0))
                return null;
            return new Geo(lat, lon, time);
        }
    }

    private static void coordinate(Ifd gps, int tag, double angle) {
        long units = Math.round(Math.abs(angle) * 36000000.0);
        gps.field(tag, 5, 3, little(24).putInt((int) (units / 36000000)).putInt(1)
                .putInt((int) (units / 600000 % 60)).putInt(1)
                .putInt((int) (units % 600000)).putInt(10000).array());
    }

    private void putGps(Ifd root, Geo fix) {
        Ifd gps = new Ifd();
        gps.values(0, 1, 2, 3, 0, 0);
        gps.ascii(1, fix.latitude < 0 ? "S" : "N");
        coordinate(gps, 2, fix.latitude);
        gps.ascii(3, fix.longitude < 0 ? "W" : "E");
        coordinate(gps, 4, fix.longitude);
        if (fix.time > 0) {
            java.time.ZonedDateTime utc = java.time.Instant.ofEpochMilli(fix.time).atZone(java.time.ZoneOffset.UTC);
            gps.field(7, 5, 3, little(24).putInt(utc.getHour()).putInt(1)
                    .putInt(utc.getMinute()).putInt(1).putInt(utc.getSecond()).putInt(1).array());
            gps.ascii(29, utc.format(java.time.format.DateTimeFormatter.ofPattern("uuuu:MM:dd", java.util.Locale.US)));
        }
        gps.write(GPS, EXTRA);
        root.values(34853, 4, GPS);
    }

    static int orientation(int rotation) {
        return switch (rotation) {
            case 0 -> 1;
            case 90 -> 6;
            case 180 -> 3;
            case 270 -> 8;
            default -> throw new IllegalArgumentException("Sensor orientation");
        };
    }

    static byte[] encode(byte[] pixels, byte[] jpeg, Gt8DngPreview.Layout image, Gt8RawExif lens,
                         int rotation, String date, long exposureNs, int iso, int illuminant,
                         float[] neutral, int accepted, int illuminant2, float[] matrix2, Geo fix) {
        if (pixels.length != BYTES || image.width != WIDTH || image.height != HEIGHT || image.first != 0
                || image.white != 1023 || iso < 1 || iso > 65535 || exposureNs <= 0
                || image.cfa.length != 4 || image.black.length != 4 || image.matrix.length != 9
                || neutral.length != 3 || jpeg == null || jpeg.length < 32 || jpeg.length > 16 * 1024 * 1024)
            throw new IllegalArgumentException("Invalid RAW50 capture");
        int sampling = Gt8DngPreview.jpegSampling(jpeg, WIDTH / 2, HEIGHT / 2);
        if (sampling == 0) throw new IllegalArgumentException("Invalid preview");
        int first = (HEADER + jpeg.length + 3) & ~3;
        byte[] data = new byte[first + BYTES];
        Gt8Raw50Dng writer = new Gt8Raw50Dng(data);
        Ifd root = writer.new Ifd(), raw = writer.new Ifd(), exif = writer.new Ifd();
        root.values(254, 4, 1);
        root.values(256, 4, WIDTH / 2);
        root.values(257, 4, HEIGHT / 2);
        root.values(258, 3, 8, 8, 8);
        root.values(259, 3, 7);
        root.values(262, 3, 6);
        root.ascii(270, accepted > 0 ? "OmniCam RAW50 two-frame merge + remosaic, blended sites " + accepted
                : "OmniCam RAW50 single frame");
        root.ascii(271, "realme");
        root.ascii(272, "RMX5200");
        root.values(273, 4, HEADER);
        root.values(274, 3, orientation(rotation));
        root.values(277, 3, 3);
        root.values(278, 4, HEIGHT / 2);
        root.values(279, 4, jpeg.length);
        root.values(284, 3, 1);
        root.ascii(305, "OmniCam RAW50");
        root.ascii(306, date);
        root.values(330, 4, RAW);
        root.values(530, 3, sampling & 65535, sampling >>> 16);
        root.values(531, 3, 1);
        root.values(34665, 4, EXIF);
        root.values(50706, 1, 1, 4, 0, 0);
        root.values(50707, 1, 1, 3, 0, 0);
        root.ascii(50708, "realme RMX5200 " + Gt8RawExif.nativeMm(lens.focal) + "mm RAW50");
        root.numbers(50721, 10, image.matrix);
        root.numbers(50728, 5, neutral);
        root.values(50778, 3, illuminant);
        if (illuminant2 > 0 && illuminant2 != illuminant && matrix2 != null && matrix2.length == 9) {
            root.numbers(50722, 10, matrix2);
            root.values(50779, 3, illuminant2);
        }
        if (fix != null) writer.putGps(root, fix);
        root.write(ROOT, RAW);

        raw.values(254, 4, 0);
        raw.values(256, 4, WIDTH);
        raw.values(257, 4, HEIGHT);
        raw.values(258, 3, 16);
        raw.values(259, 3, 1);
        raw.values(262, 3, 32803);
        raw.values(273, 4, first);
        raw.values(277, 3, 1);
        raw.values(278, 4, HEIGHT);
        raw.values(279, 4, BYTES);
        raw.values(284, 3, 1);
        raw.values(33421, 3, 2, 2);
        raw.values(33422, 1, image.cfa);
        raw.values(50710, 1, 0, 1, 2);
        raw.values(50711, 3, 1);
        raw.values(50713, 3, 2, 2);
        raw.numbers(50714, 5, image.black);
        raw.values(50717, 4, image.white);
        raw.values(50719, 4, 0, 0);
        raw.values(50720, 4, WIDTH, HEIGHT);
        raw.values(50829, 4, 0, 0, HEIGHT, WIDTH);
        raw.write(RAW, EXIF);

        int div = exposureNs <= Integer.MAX_VALUE ? 1 : 1000;
        exif.fraction(33434, 5, Math.toIntExact(exposureNs / div), 1000000000 / div);
        if (lens.aperture > 0) exif.numbers(33437, 5, new float[]{lens.aperture});
        exif.values(34855, 3, iso);
        exif.field(36864, 7, 4, new byte[]{'0','2','3','2'});
        exif.ascii(36867, date);
        exif.ascii(36868, date);
        if (lens.biasDenominator > 0) exif.fraction(37380, 10, lens.biasNumerator, lens.biasDenominator);
        exif.numbers(37386, 5, new float[]{lens.focal});
        byte[] comment = Gt8RawExif.masterComment();
        exif.field(37510, 7, comment.length, comment);
        exif.values(40962, 4, WIDTH);
        exif.values(40963, 4, HEIGHT);
        exif.values(41989, 3, Gt8RawExif.nativeMm(lens.focal));
        if (lens.lensName() != null) exif.ascii(42036, lens.lensName());
        exif.write(EXIF, GPS);
        System.arraycopy(jpeg, 0, data, HEADER, jpeg.length);
        System.arraycopy(pixels, 0, data, first, BYTES);
        return data;
    }
}
