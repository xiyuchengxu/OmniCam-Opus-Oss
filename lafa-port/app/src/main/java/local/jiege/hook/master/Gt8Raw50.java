package local.jiege.hook.master;

import android.app.AndroidAppHelper;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.params.BlackLevelPattern;
import android.hardware.camera2.params.ColorSpaceTransform;
import android.hardware.camera2.params.RggbChannelVector;
import android.media.Image;
import android.util.Rational;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

import static local.jiege.hook.master.Gt8Raw50Dng.*;

/** Dedicated full-sensor RAW MAX path. Never reuse an APS-owned image after its callback. */
final class Gt8Raw50 {
    private static native int process(byte[] pixels, ByteBuffer second, int iso);

    private final boolean pair;
    final int count, cameraId;
    final long identity;
    private final long[] timestamps;
    private final int rotation;
    private final String date;
    private int received, changed, iso, illuminant;
    private long exposure, firstTime;
    private byte[] pixels;
    private float[] neutral, matrix2;
    private int illuminant2;
    private Geo location;
    private Gt8DngPreview.Layout layout;
    private Gt8RawExif lens;
    private boolean failed;

    static boolean enabled() {
        try {
            return Gt8MasterCapture.rawCompatEnabled() && Settings.get(ModuleSettings.GT8_MASTER_RAW_50);
        } catch (Throwable unavailable) {
            return false;
        }
    }

    static boolean claim(boolean enabled, String mode, int images, int requests, int merges, long id) {
        return enabled && "professional_mode".equals(mode) && images == 1 && requests == merges
                && merges >= 1 && merges <= 32 && id > 0;
    }

    static boolean supported(String camera) {
        return "rear_main".equals(camera) || "rear_tele".equals(camera);
    }

    static boolean matches(int camera, int mm) {
        return (camera == 2 && mm == 21) || (camera == 4 && mm == 65);
    }

    static boolean exposurePair(long first, long second, int gainA, int gainB, long a, long b) {
        return first > 0 && second > first && second - first <= 250_000_000L
                && gainA > 0 && gainA == gainB && a > 0 && a == b;
    }

    static boolean usableMetadata(int camera, Gt8RawExif exif, long stamp, Long captureStamp,
                                  Integer gain, Long exposureNs) {
        return stamp > 0 && captureStamp != null && captureStamp == stamp
                && exif != null && matches(camera, Gt8RawExif.nativeMm(exif.focal))
                && gain != null && gain > 0 && exposureNs != null && exposureNs > 0;
    }

    Gt8Raw50(long id, int frames, Object tag) {
        identity = id;
        count = frames;
        timestamps = new long[count];
        cameraId = XposedHelpers.getIntField(tag, "mCameraId");
        rotation = XposedHelpers.getIntField(tag, "mOrientation");
        date = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date());
        pair = Settings.get(ModuleSettings.GT8_MASTER_RAW_50_PAIR);
        try {
            if (XposedHelpers.getObjectField(tag, "mLocation") instanceof android.location.Location fix)
                location = Geo.from(fix.getLatitude(), fix.getLongitude(), fix.getTime());
        } catch (Throwable unavailable) {
            // No independent location request and no reuse of a previous capture's fix.
        }
    }

    synchronized void discard() {
        pixels = null;
        failed = true;
    }

    boolean needsMetadata() {
        return received == 0 || (pair && received == 1);
    }

    synchronized boolean add(Image image, CaptureResult result, Gt8RawExif exif) {
        long timestamp = image.getTimestamp();
        if (received >= count) return false;
        for (int i = 0; i < received; ++i) if (timestamps[i] == timestamp) return false;
        timestamps[received++] = timestamp;
        try {
            if (!failed && (received == 1 || (pair && received == 2))) copy(image, result, exif);
        } catch (Throwable error) {
            discard();
            XposedBridge.log("[GT8Raw50] input error " + error);
        }
        return received == count;
    }

    private void copy(Image image, CaptureResult cr, Gt8RawExif exif) throws Exception {
        Long stamp = cr == null ? null : cr.get(CaptureResult.SENSOR_TIMESTAMP);
        Integer gain = cr == null ? null : cr.get(CaptureResult.SENSOR_SENSITIVITY);
        Long ns = cr == null ? null : cr.get(CaptureResult.SENSOR_EXPOSURE_TIME);
        if (image.getFormat() != ImageFormat.RAW_SENSOR || image.getWidth() != WIDTH || image.getHeight() != HEIGHT
                || !usableMetadata(cameraId, exif, image.getTimestamp(), stamp, gain, ns)) {
            // The optional frame cannot invalidate the already verified first frame.
            if (received == 2) return;
            throw new IllegalArgumentException("Unmatched sensor data");
        }
        if (received == 2 && !exposurePair(firstTime, image.getTimestamp(), iso, gain, exposure, ns)) return;
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer b = plane.getBuffer().duplicate();
        if (!b.isDirect() || b.position() != 0 || b.capacity() != BYTES || b.remaining() != BYTES
                || plane.getRowStride() != WIDTH * 2 || plane.getPixelStride() != 2) {
            if (received == 2) return;
            throw new IllegalArgumentException("Unexpected sensor stride");
        }
        if (received == 1) {
            firstTime = image.getTimestamp();
            lens = exif;
            exposure = ns;
            iso = gain;
            calibrate(cr);
            pixels = new byte[BYTES];
            b.get(pixels);
        } else {
            changed = process(pixels, b, iso);
            if (changed < 0) throw new IllegalStateException("Merge failed");
        }
    }

    private static float[] elements(ColorSpaceTransform transform) {
        if (transform == null) return null;
        float[] result = new float[9];
        for (int i = 0; i < 9; ++i) result[i] = transform.getElement(i % 3, i / 3).floatValue();
        return result;
    }

    private void calibrate(CaptureResult cr) throws Exception {
        CameraManager manager = AndroidAppHelper.currentApplication().getSystemService(CameraManager.class);
        CameraCharacteristics c = manager.getCameraCharacteristics(Integer.toString(cameraId));
        int[] cfa = switch (c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)) {
            case 0 -> new int[]{0,1,1,2};
            case 1 -> new int[]{1,0,2,1};
            case 2 -> new int[]{1,2,0,1};
            case 3 -> new int[]{2,1,1,0};
            default -> throw new IllegalArgumentException("Unsupported CFA");
        };
        BlackLevelPattern levels = c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN);
        int white = c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL);
        float[] black = cr.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL);
        if (black == null || black.length != 4) {
            black = new float[4];
            for (int i = 0; i < 4; i++) black[i] = levels.getOffsetForIndex(i % 2, i / 2);
        }
        Rational[] point = cr.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT);
        neutral = new float[3];
        float[] gains = new float[3];
        if (point != null && point.length == 3) {
            for (int i = 0; i < 3; ++i) neutral[i] = point[i].floatValue();
        } else {
            RggbChannelVector wb = cr.get(CaptureResult.COLOR_CORRECTION_GAINS);
            float g = (wb.getGreenEven() + wb.getGreenOdd()) * .5f;
            neutral = new float[]{g / wb.getRed(), 1f, g / wb.getBlue()};
        }
        for (int i = 0; i < 3; ++i) {
            gains[i] = neutral[1] / neutral[i];
            if (!(gains[i] >= .125f && gains[i] <= 8f)) throw new IllegalArgumentException("Invalid WB");
        }
        illuminant = c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1);
        float[] matrix = elements(c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1));
        if (matrix == null) throw new IllegalArgumentException("Missing sensor matrix");
        Byte secondary = c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2);
        if (secondary != null) {
            float[] m = elements(c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2));
            if (m != null && Gt8BayerPreview.colorMatrix(m) != null) {
                illuminant2 = secondary;
                matrix2 = m;
            }
        }
        // The per-shot camera transform is already white-balanced camera RGB to linear sRGB.
        // Keep the two sensor XYZ transforms independent for DNG editors.
        float[] display = Gt8BayerPreview.captureMatrix(elements(cr.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)));
        layout = new Gt8DngPreview.Layout(WIDTH, HEIGHT, 0, white, black, gains, matrix, cfa, display);
    }

    String receipt() {
        return "RAW MAX 8192×6144 · " + (changed > 0
                ? "OmniCam 双帧降噪，合并更新 " + changed + " 点，已重建 Bayer"
                : pair ? "未匹配双帧，保留单帧" : "单帧") + " · 收到 " + received + " 帧";
    }

    synchronized Object encode(Class<?> imageClass, Object tag, boolean auto) throws Exception {
        if (failed || pixels == null || received != count || process(pixels, null, changed > 0 ? iso : 0) != 0)
            throw new IllegalStateException("No valid full sensor frame");
        byte[] preview = Gt8RawRender.encode(pixels, layout, auto, false, WIDTH / 2, HEIGHT / 2);
        byte[] data = Gt8Raw50Dng.encode(pixels, preview, layout, lens, rotation, date, exposure, iso,
                illuminant, neutral, changed, illuminant2, matrix2, location);
        pixels = null;
        XposedBridge.log("[GT8Raw50] " + receipt());
        return imageClass.getDeclaredConstructor(byte[].class, android.hardware.HardwareBuffer.class,
                int.class, int.class, int.class, int.class, int.class, int.class, long.class,
                boolean.class, String.class, int.class, int.class, long.class, int.class)
                .newInstance(data, null, ImageFormat.RAW_SENSOR, 0, 0, WIDTH, HEIGHT, rotation, identity,
                        false, XposedHelpers.getObjectField(tag, "mCameraType"), 3, -1, 0L, 0);
    }
}
