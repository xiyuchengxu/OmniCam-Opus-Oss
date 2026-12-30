package local.jiege.hook.master;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Read-only evidence from the camera callback. JPEG/R uses an MPF index pointing to a
 * secondary JPEG with gain metadata. Neither the number of SOIs nor an OPlus local
 * mask in the trailer establishes this. Never scan pixel data or decode a full frame.
 */
final class Gt8GainMap {
    private Gt8GainMap() {}

    static boolean hasMetadata(byte[] bytes) {
        if (bytes == null) return false;
        try {
            return header(ByteBuffer.wrap(bytes), false);
        } catch (IndexOutOfBoundsException | IllegalArgumentException malformed) {
            return false;
        }
    }

    private static boolean header(ByteBuffer b, boolean second) {
        if (u16(b, 0) != 0xffd8) return false;
        boolean metadata = false;
        int pos = 2;
        for (int n = 0; n < 64 && pos < b.limit() - 3; ++n) {
            int marker = u16(b, pos);
            int length = u16(b, pos + 2);
            if (marker < 0xff01 || length < 2 || length > b.limit() - pos - 2) return false;
            if (marker == 0xffda) return metadata;
            int start = pos + 4;
            pos += length + 2;
            if (!second && marker == 0xffe2 && length >= 14 && b.getInt(start) == 0x4d504600) {
                return indexedGainMap(b, start + 4, pos);
            }
            if (second && marker == 0xffe1 && matches(b, start, pos, "http://ns.adobe.com/xap/1.0/\0")) {
                for (int i = start; i < pos; ++i) {
                    if (b.get(i) == 'h' && matches(b, i, pos, "hdrgm:GainMapMax")) {
                        metadata = true;
                        break;
                    }
                }
            }
            if (second && marker == 0xffe2 && length > 36
                    && matches(b, start, pos, "urn:iso:std:iso:ts:21496:-1\0")) metadata = true;
        }
        return false;
    }

    private static boolean indexedGainMap(ByteBuffer jpeg, int tiff, int end) {
        ByteBuffer b = jpeg.slice(tiff, end - tiff);
        int order = u16(b, 0);
        if (order == 0x4949) b.order(ByteOrder.LITTLE_ENDIAN);
        else if (order != 0x4d4d) return false;
        if (u16(b, 2) != 42) return false;
        int dir = b.getInt(4);
        if (dir < 8) return false;
        int count = u16(b, dir);
        if (count > 64 || count * 12 > b.limit() - dir - 2) return false;
        for (int i = 0; i < count; i++) {
            int field = dir + 2 + i * 12;
            if (u16(b, field) != 0xb002 || u16(b, field + 2) != 7) continue;
            int table = b.getInt(field + 8);
            int size = b.getInt(field + 4);
            if (table < 8 || size < 32 || size % 16 != 0 || size > b.limit() - table) return false;
            int length = b.getInt(table + 20);
            int offset = b.getInt(table + 24);
            if (offset < b.limit() || length < 8 || offset > jpeg.limit() - tiff - length) return false;
            ByteBuffer gain = jpeg.slice(tiff + offset, length);
            return u16(gain, length - 2) == 0xffd9 && header(gain, true);
        }
        return false;
    }

    private static int u16(ByteBuffer b, int p) {
        return b.getShort(p) & 0xffff;
    }

    private static boolean matches(ByteBuffer b, int p, int end, String token) {
        if (end - p < token.length()) return false;
        for (int i = 0; i < token.length(); ++i) if (b.get(p + i) != token.charAt(i)) return false;
        return true;
    }
}
