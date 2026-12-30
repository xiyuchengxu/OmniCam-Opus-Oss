package local.jiege.hook.master;

import android.graphics.Bitmap;
import de.robv.android.xposed.XposedBridge;
import java.io.ByteArrayOutputStream;

/** Render only the single-frame preview. Preserve the original sensor strips. */
final class Gt8RawRender {
    private static volatile String last = "未生成";

    private Gt8RawRender() {}

    static String status() { return last; }

    static byte[] attach(byte[] data, boolean autoExposure, Gt8RawExif metadata) {
        last = "上次未嵌入，保留原始 DNG";
        if (data == null || data.length < 1024 || data.length > 40 * 1024 * 1024) return data;
        Gt8DngPreview.Layout raw = Gt8DngPreview.inspect(data, metadata);
        if (raw == null || raw.width > 4800 || raw.height > 4800) return data;
        // Try the full render first. Fall back to the R15 renderer for
        // unsupported JPEGs, low heap headroom or failed bitmap allocation.
        Runtime rt = Runtime.getRuntime();
        long available = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory());
        if (available > 4L * raw.width * raw.height + 24L * 1024 * 1024) {
            byte[] result = attempt(data, raw, autoExposure, metadata, true);
            if (result != data) return result;
        }
        return attempt(data, raw, autoExposure, metadata, false);
    }

    private static byte[] attempt(byte[] data, Gt8DngPreview.Layout raw, boolean autoExposure,
                                  Gt8RawExif metadata, boolean full) {
        int w = full ? raw.width : raw.width / 2;
        int h = full ? raw.height : raw.height / 2;
        try {
            byte[] jpeg = encode(data, raw, autoExposure, full, w, h);
            if (jpeg == null) return data;
            byte[] result = Gt8DngPreview.embed(data, jpeg, w, h, metadata);
            if (result == data && metadata != null) result = Gt8DngPreview.embed(data, jpeg, w, h);
            if (result != data) {
                last = "原图 " + raw.width + "×" + raw.height + " · 内嵌 " + w + "×" + h
                        + (full ? "（全尺寸）" : "（兼容预览）") + " · 未核验相册";
            }
            XposedBridge.log("[GT8MasterRaw] R17 preview " + w + "x" + h + " auto=" + autoExposure
                    + " added=" + (result != data));
            return result;
        } catch (OutOfMemoryError | RuntimeException error) {
            XposedBridge.log("[GT8MasterRaw] preview skipped " + error.getClass().getSimpleName());
            return data;
        }
    }

    private static byte[] encode(byte[] data, Gt8DngPreview.Layout raw, boolean autoExposure,
                                 boolean full, int w, int h) {
        Bitmap image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            Gt8BayerPreview renderer = new Gt8BayerPreview(data, raw);
            Gt8BayerPreview.Rows rows = (y, line) -> image.setPixels(line, 0, w, 0, y, w, 1);
            boolean rendered = full ? renderer.renderFull(autoExposure, rows) : renderer.render(autoExposure, rows);
            if (!rendered) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream(1024 * 1024);
            if (!image.compress(Bitmap.CompressFormat.JPEG, full ? 91 : 93, out)) return null;
            return out.toByteArray();
        } finally {
            // Release the 48 MiB bitmap before allocating the output DNG.
            image.recycle();
        }
    }
}
