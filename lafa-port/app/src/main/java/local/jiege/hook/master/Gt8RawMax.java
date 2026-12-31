package local.jiege.hook.master;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * One RAW MAX shutter. Capture metadata and storage must agree on the APS identity.
 * Never keep or modify a camera buffer, or infer actual fusion from a planned merge count.
 */
final class Gt8RawMax {
    private long identity;
    private final long[] stamps = new long[32];
    private int seen, requests, merges;
    private boolean superRaw;
    private String route;
    private boolean matched;
    private String main;
    private String full;

    synchronized void fullResolution(long id, String report) {
        if (id > 0 && id == identity) full = report;
    }

    static boolean superRawEnabled(Object flag) {
        // ParameterKeys.getFlagState encodes booleans as "1" / "0" in the GT8 SDK.
        return Boolean.TRUE.equals(flag) || "1".equals(flag);
    }

    synchronized void input(long id, long stamp, String value, int requestCount,
                            int mergeCount, boolean enabled) {
        if (id <= 0 || stamp <= 0 || (identity != 0 && identity != id)
                || !("super_raw".equals(value) || "hq_raw".equals(value))) return;
        identity = id;
        route = value;
        requests = Math.max(requests, requestCount);
        merges = Math.max(merges, mergeCount);
        superRaw |= enabled;
        for (int i = 0; i < seen; ++i) if (stamps[i] == stamp) return;
        if (seen < stamps.length) stamps[seen++] = stamp;
    }

    synchronized void storage(long id, String format, byte[] data) {
        if (id <= 0 || id != identity || !("raw".equals(format) || "dng".equals(format)
                || "image/x-adobe-dng".equals(format))) return;
        matched = true;
        if (main == null) main = dimensions(data);
    }

    synchronized String receipt(int width, int height) {
        if (full != null) return full + (matched ? " · 存储回调已匹配" : " · 存储标识未核验");
        String result = "RAW MAX 存储回调 " + width + "×" + height;
        if (!matched) return result + " · 未匹配 APS 标识，未核验 DNG";
        return result + (main == null ? " · 未取得 DNG 主图尺寸" : " · DNG 主图 " + main)
                + "（未核验磁盘文件）\nAPS " + route + " · Super RAW 标志=" + superRaw
                + " · 请求 " + (requests > 0 ? requests : "?")
                + " · 计划合并 " + (merges > 0 ? merges : "?")
                + " · 观测输入 " + seen + (seen == stamps.length ? "+" : "")
                + "（实际融合帧数未知）";
    }

    // Read only the header. The first IFD may be a small JPEG preview; never
    // use its dimensions as the resolution of the CFA/LinearRaw image.
    static String dimensions(byte[] bytes) {
        if (bytes == null || bytes.length < 14 || bytes[0] != bytes[1]
                || (bytes[0] != 'I' && bytes[0] != 'M')) return null;
        ByteBuffer b = ByteBuffer.wrap(bytes).order(bytes[0] == 'I'
                ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        if (b.getShort(2) != 42) return null;
        return directory(b, b.getInt(4), true);
    }

    private static String directory(ByteBuffer b, int start, boolean root) {
        if (start < 8 || start > b.limit() - 6) return null;
        int count = b.getShort(start) & 65535;
        if (count > 256 || start > b.limit() - 6 - count * 12) return null;
        int width = 0, height = 0, photo = 0, flags = 0, children = 0, first = 0;
        boolean version = false;
        for (int i = 0; i < count; ++i) {
            int p = start + 2 + 12 * i;
            int tag = b.getShort(p) & 65535;
            int type = b.getShort(p + 2);
            int n = b.getInt(p + 4);
            if (root && tag == 50706 && type == 1 && n == 4 && b.get(p + 8) == 1) version = true;
            if (root && tag == 330 && (type == 4 || type == 13) && n > 0 && n <= 8) {
                children = n;
                first = n == 1 ? p + 8 : b.getInt(p + 8);
            }
            if (n != 1 || (type != 3 && type != 4)) continue;
            int v = type == 3 ? b.getShort(p + 8) & 65535 : b.getInt(p + 8);
            switch (tag) {
                case 254 -> flags = v;
                case 256 -> width = v;
                case 257 -> height = v;
                case 262 -> photo = v;
                default -> { }
            }
        }
        if (root && !version) return null;
        if (flags == 0 && (photo == 32803 || photo == 34892)
                && width > 0 && height > 0 && width <= 65535 && height <= 65535)
            return width + "×" + height;
        if (first < 8 || first > b.limit() - 4 * children) return null;
        for (int i = 0; i < children; ++i) {
            String size = directory(b, b.getInt(first + 4 * i), false);
            if (size != null) return size;
        }
        return null;
    }
}
