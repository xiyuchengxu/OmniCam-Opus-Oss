package local.jiege.hook.gallery;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Only recognize complete, uncompressed OmniCam RAW50 files. Never decode the preview or RAW. */
final class Raw50Details {
    private static final int HEADER = 4096;
    private static final int WIDTH = 8192, HEIGHT = 6144;
    static final int MEGAPIXELS = WIDTH * HEIGHT / 1_000_000;
    private static final byte[] SOFTWARE = "OmniCam RAW50\0".getBytes(StandardCharsets.US_ASCII);

    private Raw50Details() {}

    static boolean localDng(String path) {
        return path != null && (path.startsWith("/storage/") || path.startsWith("/sdcard/"))
                && path.regionMatches(true, path.length() - 4, ".dng", 0, 4);
    }

    static boolean verify(File file) {
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            byte[] data = new byte[HEADER];
            input.readFully(data);
            return verify(data, input.length());
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    // Gt8Raw50Dng uses little-endian TIFF, one JPEG in IFD0 and one CFA strip in SubIFD.
    // Check the actual main image and strip extent even when the Software tag matches.
    static boolean verify(byte[] data, long length) {
        if (data == null || data.length != HEADER) return false;
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (b.getInt(0) != 0x002a4949) return false;
        int root = b.getInt(4);
        int name = value(b, root, 305, 2, SOFTWARE.length);
        if (name < 8 || name > HEADER - SOFTWARE.length) return false;
        for (int i = 0; i < SOFTWARE.length; i++) if (data[name + i] != SOFTWARE[i]) return false;
        int raw = value(b, root, 330, 4, 1);
        int start = value(b, raw, 273, 4, 1);
        int bytes = value(b, raw, 279, 4, 1);
        return value(b, root, 254, 4, 1) == 1 && value(b, root, 259, 3, 1) == 7
                && value(b, root, 256, 4, 1) == WIDTH / 2 && value(b, root, 257, 4, 1) == HEIGHT / 2
                && value(b, raw, 254, 4, 1) == 0 && value(b, raw, 262, 3, 1) == 32803
                && value(b, raw, 256, 4, 1) == WIDTH && value(b, raw, 257, 4, 1) == HEIGHT
                && value(b, raw, 258, 3, 1) == 16 && value(b, raw, 259, 3, 1) == 1
                && start >= HEADER && bytes == WIDTH * HEIGHT * 2 && (long) start + bytes <= length;
    }

    private static int value(ByteBuffer b, int offset, int tag, int type, int count) {
        if (offset < 8 || offset > HEADER - 6) return -1;
        int size = b.getShort(offset) & 65535;
        if (size > 64 || offset + 6 + 12 * size > HEADER) return -1;
        for (int i = 0; i < size; i++) {
            int p = offset + 2 + 12 * i;
            if ((b.getShort(p) & 65535) != tag) continue;
            if (b.getShort(p + 2) != type || b.getInt(p + 4) != count) return -1;
            return type == 3 ? b.getShort(p + 8) & 65535 : b.getInt(p + 8);
        }
        return -1;
    }

    // Keep Gallery's locale, separator and orientation. An already correct label is untouched.
    static String fullSize(String preview, Locale locale) {
        String w = String.format(locale, "%d", WIDTH / 2);
        String h = String.format(locale, "%d", HEIGHT / 2);
        String size = preview.replace(" ", "");
        if (!size.equals(w + "×" + h) && !size.equals(h + "×" + w)) return null;
        return preview.replace(w, String.format(locale, "%d", WIDTH))
                .replace(h, String.format(locale, "%d", HEIGHT));
    }
}
