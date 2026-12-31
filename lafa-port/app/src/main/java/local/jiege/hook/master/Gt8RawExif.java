package local.jiege.hook.master;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.TreeMap;

/** Per-capture values only. Does not retain a camera, request, result or image. */
final class Gt8RawExif {
    final int biasNumerator, biasDenominator, equivalent;
    final float focal, aperture;
    final String lens;
    final boolean zeroRotation;

    Gt8RawExif(Integer index, int stepNum, int stepDen, int mm35, float focal,
               float aperture, String lens) {
        this(index, stepNum, stepDen, mm35, focal, aperture, lens, false);
    }

    Gt8RawExif(Integer index, int stepNum, int stepDen, int mm35, float focal,
               float aperture, String lens, boolean zeroRotation) {
        this.zeroRotation = zeroRotation;
        long bias = index == null ? 0 : (long) index * stepNum;
        boolean valid = index != null && stepNum > 0 && stepDen > 0
                && Math.abs(bias) <= Math.min(20L * stepDen, Integer.MAX_VALUE);
        biasNumerator = valid ? (int) bias : 0;
        biasDenominator = valid ? stepDen : index != null && index == 0 ? 1 : 0;
        equivalent = mm35 > 0 && mm35 < 65536 ? mm35 : 0;
        this.focal = focal;
        this.aperture = aperture;
        this.lens = lens;
    }

    private static boolean usable(String text) {
        return text != null && text.length() >= 4 && text.length() <= 160
                && text.matches("[ -~]+") && !text.trim().isEmpty();
    }

    Gt8RawExif withLens(String name) {
        if (!usable(name)) return this;
        return new Gt8RawExif(biasDenominator == 0 ? null : biasNumerator, 1, biasDenominator,
                equivalent, focal, aperture, name, zeroRotation);
    }

    // RMX5200 rear units, identified by physical focal length, not the UI zoom.
    // Never replace a lens model supplied by the camera.
    static int nativeMm(float focal) {
        if (Math.abs(focal - 5.00f) < 0.025f) return 21;
        if (Math.abs(focal - 2.31f) < 0.025f) return 16;
        if (Math.abs(focal - 15.38f) < 0.025f) return 65;
        return 0;
    }

    // The RMX5200 single-RAW streams use physical Camera2 IDs 2, 3 and 4.
    // mCurFocalLength can be -1 or a stale 24 even after a lens switch.
    // A logical camera instead reports zoom relative to the UI's 24 mm stop.
    static int equivalentMm(int id, float focal, Float zoom, float display) {
        int base = nativeMm(focal);
        if (base == 0) return 0;
        boolean physical = (id == 2 && base == 21) || (id == 3 && base == 16)
                || (id == 4 && base == 65);
        if (physical && zoom != null && zoom >= 1 && zoom <= 200) {
            return Math.round(base * zoom);
        }
        return display > 0 && display <= 200 ? Math.max(base, Math.round(24 * display)) : 0;
    }

    String lensName() {
        if (usable(lens)) return lens;
        int mm = nativeMm(focal);
        if (mm == 0 || !(aperture > 0 && aperture < 32)) return null;
        String kind = mm == 21 ? "wide" : mm == 16 ? "ultra wide" : "telephoto";
        return String.format(Locale.US, "realme GT 8 Pro %s camera %dmm f/%.1f", kind, mm, aperture);
    }

    // Match the Exif UserComment of stock RMX5200 Master Super RAW. Bit 35 identifies
    // Master. Do not copy JPG's bit 21 (ProXDR) or replace an existing user comment.
    static byte[] masterComment() {
        return "ASCII\0\0\0oplus_34360787232\0".getBytes(StandardCharsets.US_ASCII);
    }

    // The GT8 gallery's DNG reader walks forward. All referenced values must
    // follow their directory, even if the source had them earlier in IFD0.
    byte[] directory(byte[] dng, TreeMap<Integer, byte[]> root, int offset, int width, int height) {
        if (root.containsKey(34665)) return new byte[0];
        TreeMap<Integer, byte[]> entries = new TreeMap<>();
        TreeMap<Integer, byte[]> payload = new TreeMap<>();
        for (int tag : new int[]{33434,33437,34855,36864,36867,36868,37380,37381,37386,37510,
                                 40962,40963,41988,41989,42034,42036}) {
            byte[] original = root.remove(tag);
            if (original == null) continue;
            ByteBuffer b = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN);
            int bytes = Math.multiplyExact(b.getInt(4), Gt8DngPreview.typeSize(b.getShort(2)));
            if (bytes > 4) {
                if (bytes > 1024) throw new IllegalArgumentException("Unexpected EXIF field size");
                int start = b.getInt(8);
                payload.put(tag, java.util.Arrays.copyOfRange(dng, start, start + bytes));
            }
            entries.put(tag, original);
        }
        if (!entries.containsKey(37510)) {
            byte[] comment = masterComment();
            entries.put(37510, field(37510, 7, comment.length, 0));
            payload.put(37510, comment);
        }
        entries.putIfAbsent(36864, field(36864, 7, 4, 0x32333230)); // Exif 0232
        entries.putIfAbsent(40962, field(40962, 4, 1, width));
        entries.putIfAbsent(40963, field(40963, 4, 1, height));
        if (equivalent > 0) entries.putIfAbsent(41989, field(41989, 3, 1, equivalent));
        if (biasDenominator > 0 && !entries.containsKey(37380)) {
            entries.put(37380, field(37380, 10, 1, 0));
            payload.put(37380, fraction(biasNumerator, biasDenominator));
        }
        if (!entries.containsKey(37386) && focal > 0 && focal < 1000) {
            entries.put(37386, field(37386, 5, 1, 0));
            payload.put(37386, fraction(Math.round(focal * 1000), 1000));
        }
        int base = nativeMm(focal);
        if (base > 0 && equivalent >= base && !entries.containsKey(41988)) {
            entries.put(41988, field(41988, 5, 1, 0));
            payload.put(41988, fraction(equivalent, base));
        }
        String name = lensName();
        if (name != null && !entries.containsKey(42036)) {
            byte[] model = (name + "\0").getBytes(StandardCharsets.US_ASCII);
            entries.put(42036, field(42036, 2, model.length, 0));
            payload.put(42036, model);
        }
        int end = 6 + entries.size() * 12;
        int size = end;
        for (byte[] value : payload.values()) size += (value.length + 1) & ~1;
        ByteBuffer out = ByteBuffer.allocate((size + 3) & ~3).order(ByteOrder.LITTLE_ENDIAN);
        out.position(end);
        for (int tag : payload.keySet()) {
            ByteBuffer.wrap(entries.get(tag)).order(ByteOrder.LITTLE_ENDIAN).putInt(8, offset + out.position());
            out.put(payload.get(tag));
            if ((out.position() & 1) != 0) out.put((byte) 0);
        }
        out.position(0);
        out.putShort((short) entries.size());
        for (byte[] entry : entries.values()) out.put(entry);
        out.putInt(0);
        root.put(34665, field(34665, 4, 1, offset));
        return out.array();
    }

    private static byte[] fraction(int num, int den) {
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(num).putInt(den).array();
    }

    private static byte[] field(int tag, int type, int count, int value) {
        return ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putShort((short) tag)
                .putShort((short) type).putInt(count).putInt(value).array();
    }
}
