package local.jiege.hook.wide;

import android.hardware.camera2.CaptureRequest;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.gr.GrZoom;

/**
 * 哈苏超清（highPixel / 200M）里的「合法档位 + 关裁切」（第七十八轮，Zeku 拍板）。
 *
 * <p>实测结论（第七十七/七十八轮）：这个模式里每个镜头都有一个「最广」下限，只能从下限往里裁，
 * 比下限更广的请求会被相机的会话重建直接拒绝（logcat：{@code Camera 3: Unsupported set of
 * inputs/outputs provided}，随后 {@code original.zoomRatio} 被打回 1.0）：
 * <pre>
 *   超广角 0.6× (16mm)   正常
 *   主摄   1.0× (24mm)   正常；请求 0.875 被拒
 *   长焦   3.0× (72mm)   正常；请求 2.7 / 2.72 / 2.9 被拒
 * </pre>
 *
 * <p>所以这个模式不追求「点 0.8」或「点 2.7」，而是沿用第七十二轮验证过的老办法：<b>让相机停在
 * 它自己登记过的合法档位上，把这个档位自带的数码裁切关掉</b>，成片就是那颗镜头的满幅：
 * <ul>
 *   <li>1x：正常带 1.1429 裁切（24mm）→ 关掉裁切 = 主摄满幅 <b>21mm</b>；</li>
 *   <li>3x：正常带 1.11 裁切（72mm）→ 关掉裁切 = 长焦满幅 <b>65mm</b>；</li>
 *   <li>0.6x：本来就是超广角满幅，不动。</li>
 * </ul>
 *
 * <p>实现只有一件事（与已删除的 {@code Wide21Crop} 同一套机制，限定在 highPixel 模式）：
 * 在 {@code CaptureRequest.Builder.build} 上：zoom 是 1.0 时加
 * {@code org.quic.camera2.ref.cropsize.DisableZoomCrop=1}；zoom 是 3.0 时同样加；
 * 其他比例一律解除，避免影响 0.6x 与正常拍照。
 *
 * <p>焦距标签不在这里改：第 309 轮起交给 HAL 的 {@code [EquivalentFocalLengthIn35mmNonSAT]}
 * 表原生计算（0.9→21mm、1.8→42mm、2.7→65mm），本类不再动 EXIF。
 *
 * <p>开关沿用 {@code Wide21Stop} 的（marker {@code wide21sat} 或模块设置 {@code wide_21mm_stop}）；
 * 两者都关、或当前不是哈苏超清时，一行代码都不执行。
 */
public final class Wide21HiRes {
    private static final String TAG = "Wide21HiRes";
    /** OPLUS 私有的「别做 zoom crop」请求键（第七十二轮验证过，成片与 GCam 21mm 对齐）。 */
    private static final String DISABLE_ZOOM_CROP = "org.quic.camera2.ref.cropsize.DisableZoomCrop";
    private static final String GR_PREVIOUS_CROP = "gt8.gr.previousCrop";
    private static final Object UNSET = new Object();
    /** 1x 关裁切后的等效焦距。 */
    private static final int FOCAL_WIDE = 21;
    /** 3x 关裁切后的等效焦距（长焦满幅 65mm）。 */
    private static final int FOCAL_TELE = 65;
    /**
     * 1.8× 档（原厂 2.0 那格）。请求在 Wide21Stop（yl.f.g）里换成 1.75（APS 相对倍率 2.0，
     * 这台机唯一能正常读出 50MP QBC 的档位；请求原厂 2.0 会让 APS 倍率变 2.2857，预览丢裁切、
     * 拍照 HAL SIGTRAP，第 314 轮改出来的回归）。不关裁切，取景与成片都是相机自己的 2.0×
     * （21mm × 2 = 42mm 的画面）。这个常量只用来判断「这一档要不要关裁切」（不关）。
     */
    private static final int FOCAL_17 = 42;
    /** 日志去重标志（每档只打一行）。 */
    private static volatile boolean loggedTag;
    private static volatile boolean loggedTeleTag;
    private static volatile boolean loggedOneSevenTag;
    private static volatile boolean loggedCropOff;
    private static volatile boolean loggedMasterCropOn;
    private static volatile boolean loggedMasterCropOff;
    private static volatile CaptureRequest.Key<Integer> cachedDisableCropKey;
    private static volatile boolean disableCropKeyUnavailable;

    private Wide21HiRes() {}

    /**
     * 功能总开关 + 当前处于「单摄原生档」（哈苏超清 / XPAN）或 GT8 Pro 后置大师模式。
     *
     * <p>GT8 Pro 的大师模式运行在 Non-SAT 物理单摄架构（{@code master.mode.sat.support = 0}）：
     * 物理主摄（{@code cameraId=2}）在 {@code CONTROL_ZOOM_RATIO=1.0f} 原生即 21mm 满幅，
     * 物理长焦（{@code cameraId=3}）在 {@code CONTROL_ZOOM_RATIO=1.0f} 原生即 65mm 满幅；
     * {@code Wide21Stop}（{@code yl.f.g}）按物理镜头换算下发 {@code 1x -> 1.142857f}（24mm）、
     * {@code 3x -> 1.111111f}（72mm）、{@code 0.8x -> 1.333333f}（超广角平滑过渡），本类仅在
     * {@code 0.9x} 与 {@code 2.7x} 满幅点档上置 {@code DisableZoomCrop=1}，其余倍率一律置 {@code 0}
     * 且绝不覆盖已换算好的 {@code >= 1.0f} 物理 {@code CONTROL_ZOOM_RATIO}。
     */
    private static boolean armed() {
        return (Wide21Stop.enabled() && Wide21Stop.nativeStops()) || Wide21Stop.masterCropArmed();
    }







    public static void installCamera(ClassLoader classLoader) {
        /*
         * 第 309 轮：**所有「事后改 EXIF」的补丁全部下线**。
         *
         * 焦距标签现在由 HAL 自己算对——`/odm/etc/camera/CameraHWConfiguration.config` 的
         * `[EquivalentFocalLengthIn35mmSAT]` 是分段线性表（1.0→24、2.7→65 原本就写在里面），
         * 把主摄段改成 1.0→21 之后，0.9×（请求 1.0）与 1.8×（请求 2.0，线性插值 → 42）都由相机
         * 原生写对，不需要我们再改一个字节。
         *
         * 之前那几层（JPEG / HardwareBuffer / HeifWriter / DNG / storage / StillWriter / rename）
         * 一律不再安装，原因有三：
         *   1. 它们和 HAL 的结果会互相打架（实测出现过 42 / 21 轮流写同一个文件）；
         *   2. 都跑在相机的保存路径上，历史上搞出过「照片正在保存中」永不结束；
         *   3. 相机自己已经算对了，再改就是画蛇添足。
         *
         * 唯一保留的是下面的 {@code installRequestHook}：它负责的是 **DisableZoomCrop**（关掉相机
         * 自带的那道数码裁切，让 0.9× 出主摄满幅），跟 EXIF 无关。
         */
        Log.guard(TAG, "request tag", () -> installRequestHook());
        Log.i(TAG, "installed v92 (exif patching removed; HAL table owns focal length)");
    }

    /**
     * 请求构建时决定「这一帧要不要关裁切」。
     *
     * <p>第七十八轮修正：倍率不再看轮盘视图（getCurrentZoom 在拍照那一刻不可靠，会把 0.6 也
     * 判成 1x），改为看用户最近一次点档的目标比例（{@code e2.r0} 的入参）。只有落在 1x 或 3x
     * 这两档附近才关裁切，其余（0.6x、捏合出来的中间倍率）一律不关，避免把超广角照片也写成 21mm。
     */
    private static void installRequestHook() {
        Class<?> builder = XposedHelpers.findClass(
            "android.hardware.camera2.CaptureRequest$Builder", null);
        XposedBridge.hookAllMethods(builder, "build", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                int grCrop = GrZoom.cropPolicy();
                if (grCrop >= 0) {
                    CaptureRequest.Key<Integer> key = disableCropKey();
                    if (key == null) return;
                    try {
                        CaptureRequest.Builder request = (CaptureRequest.Builder) param.thisObject;
                        Float zoom = request.get(CaptureRequest.CONTROL_ZOOM_RATIO);
                        int desired = grCrop == 1 && zoom != null && zoom <= 1.01f ? 1 : 0;
                        Integer previous = request.get(key);
                        if (previous == null || previous != desired) {
                            request.set(key, desired);
                            param.setObjectExtra(GR_PREVIOUS_CROP, previous == null ? UNSET : previous);
                        }
                    } catch (IllegalArgumentException ignored) {
                        // The active device does not declare this vendor tag.
                    }
                    return;
                }
                if (!armed()) return;
                if (Wide21Stop.masterCropArmed()) {
                    applyMasterCrop(param.thisObject);
                    return;
                }
                try {
                    float ratio = Wide21Stop.lastTap();
                    if (ratio <= 0f) ratio = Wide21Stop.currentZoom();
                    if (Wide21Stop.isHighPixel()) {
                        Object requested = XposedHelpers.callMethod(param.thisObject, "get", CaptureRequest.CONTROL_ZOOM_RATIO);
                        if (Float.valueOf(2f).equals(requested)) ratio = 2f;
                    }
                    /*
                     * 1.7× 不请求 1.75（第 305 轮：1.75 和 0.875 会话互斥，HAL 会 SIGTRAP），
                     * 请求就停原厂 2.0。0.9 / 1.7 / 2.7 三档统一「关掉相机自带的那道数码裁切」，
                     * 让 APS 按请求倍率从整幅里裁：0.9 → 21mm，1.7 (2.0) → 42mm，2.7 (3.0) → 65mm。
                     * 第 308 轮真机：0.9 的 APS 裁框日志就是 0,0,8192,6144（整幅），证明这条路对。
                     * 1.7 之前唯独它把裁切关回去（0），HAL 在 0.9 → 2.0 的状态翻转上断言闪退，
                     * 所以现在三档一致；要回退做单变量对照，建 marker hp_zoom17_nocrop 即可。
                     */
                    int focal = fullFrameFocal(ratio, Wide21Stop.wideFullFrame(),
                        Wide21Stop.teleFullFrame(), Wide21Stop.hpOneSeven());
                    /*
                     * 1.8× 不关裁切：请求 1.75（APS 2.0），取景和成片都是相机自己的 2×。
                     * 真机实测「关裁切」虽然成片也是 42mm，但**预览不放大**（和 0.9 的取景
                     * 一模一样），取景和成片对不上，没法构图。0.9 / 2.7 那两档的关裁切不受影响。
                     */
                    boolean crop = focal != 0 && focal != FOCAL_17;
                    if (isStill(param.thisObject) && focal > 0) {
                        // 第 309 轮：这里只留日志。焦距标签交给 HAL 表算，不再登记、不再补 EXIF。
                        Log.i(TAG, "still ratio=" + ratio + " -> " + focal + "mm (crop=" + crop + ")");
                        if (focal == FOCAL_WIDE && !loggedTag) {
                            loggedTag = true;
                            Log.i(TAG, "DisableZoomCrop=1 at 1x (photo will be 21mm)");
                        } else if (focal == FOCAL_17 && !loggedOneSevenTag) {
                            loggedOneSevenTag = true;
                        } else if (focal == FOCAL_TELE && !loggedTeleTag) {
                            loggedTeleTag = true;
                            Log.i(TAG, "DisableZoomCrop=1 at 3x (photo will be 65mm)");
                        }
                    }
                    if (!crop) {
                        /*
                         * 这一拍不改裁切（0.6×、捏合出来的中间倍率、或者 1.7 的对照 marker）。
                         * 第八十三轮：这里必须**显式把 DisableZoomCrop 关回 0**——相机会沿用同一
                         * 会话上一帧的值，从 0.9（我们加了 1）点到别的档时不复位，ISZ 的裁切重建
                         * 会被挡住（Zeku 实测：从 0.9 点 2 没反应）。
                         */
                        try {
                            CaptureRequest.Key<Integer> off =
                                new CaptureRequest.Key<>(DISABLE_ZOOM_CROP, Integer.class);
                            XposedHelpers.callMethod(param.thisObject, "set", off, 0);
                            if (!loggedCropOff) {
                                loggedCropOff = true;
                                Log.i(TAG, "DisableZoomCrop=0 at ratio=" + ratio
                                    + " (let ISZ/optical crop work)");
                            }
                        } catch (Throwable ignored) {
                            // 键不存在时什么都不做
                        }
                        return;
                    }
                    CaptureRequest.Key<Integer> key =
                        new CaptureRequest.Key<>(DISABLE_ZOOM_CROP, Integer.class);
                    XposedHelpers.callMethod(param.thisObject, "set", key, 1);
                } catch (Throwable error) {
                    Log.e(TAG, "request tag", error);
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                // build() snapshots the metadata. Restore the caller's builder immediately so
                // a subsequent RAW request or a mode change cannot inherit GR's crop policy.
                Object previous = param.getObjectExtra(GR_PREVIOUS_CROP);
                if (previous != null) {
                    CaptureRequest.Builder request = (CaptureRequest.Builder) param.thisObject;
                    request.set(disableCropKey(), previous == UNSET ? null : (Integer) previous);
                }
            }
        });
    }

    private static void applyMasterCrop(Object builder) {
        try {
            float ratio = Wide21Stop.masterZoomRatio();
            Object zoomObj = XposedHelpers.callMethod(
                builder, "get", CaptureRequest.CONTROL_ZOOM_RATIO);
            float reqZoom = zoomObj instanceof Float ? (Float) zoomObj : 1.0f;
            boolean fullFrame = reqZoom <= 1.01f
                && ((Wide21Stop.wideOn() && ratio >= 0.865f && ratio <= 0.895f)
                    || (Wide21Stop.teleOn() && ratio >= 2.65f && ratio <= 2.74f));
            CaptureRequest.Key<Integer> key = disableCropKey();
            if (key == null) return;
            if (fullFrame) {
                if (zoomObj instanceof Float && reqZoom < 1.0f) {
                    XposedHelpers.callMethod(
                        builder, "set", CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f);
                }
                XposedHelpers.callMethod(builder, "set", key, 1);
                if (isStill(builder) && !loggedMasterCropOn) {
                    loggedMasterCropOn = true;
                    Log.i(TAG, "master DisableZoomCrop=1 at ratio=" + ratio
                        + " halZoom=" + reqZoom);
                }
            } else {
                XposedHelpers.callMethod(builder, "set", key, 0);
                if (isStill(builder) && !loggedMasterCropOff) {
                    loggedMasterCropOff = true;
                    Log.i(TAG, "master DisableZoomCrop=0 at ratio=" + ratio
                        + " halZoom=" + reqZoom);
                }
            }
        } catch (Throwable error) {
            Log.e(TAG, "master request tag", error);
        }
    }

    private static CaptureRequest.Key<Integer> disableCropKey() {
        if (disableCropKeyUnavailable) return null;
        CaptureRequest.Key<Integer> key = cachedDisableCropKey;
        if (key != null) return key;
        try {
            key = new CaptureRequest.Key<>(DISABLE_ZOOM_CROP, Integer.class);
            cachedDisableCropKey = key;
            return key;
        } catch (Throwable ignored) {
            disableCropKeyUnavailable = true;
            return null;
        }
    }

    private static int fullFrameFocal(float ratio, boolean wide, boolean tele, boolean hp17) {
        if (wide && ratio >= 0.8f && ratio <= 1.05f) return FOCAL_WIDE;
        // 1.7× 只在「哈苏超清 + 焦段拓展」时存在（轮盘把原厂 2.0 显示成 1.7）。
        if (hp17 && ratio >= 1.9f && ratio <= 2.1f) return FOCAL_17;
        if (tele && ratio >= 2.95f && ratio <= 3.05f) return FOCAL_TELE;
        return 0;
    }

    /**
     * 相机在拍照请求上会写 JPEG_ORIENTATION，预览请求没有。
     *
     * <p>第八十三轮补充：**RAW 拍照请求不带 JPEG_ORIENTATION**（它写 DNG，不写 JPEG），
     * 所以只看这一个键会把 RAW 当成预览，关裁切不生效——这正是 Zeku 实测
     * 「RAW 下 0.9 / 2.7 都不满幅」的原因。这里再认几个只有拍照请求才有的键：
     * {@code SENSOR_EXPOSURE_TIME} / {@code SENSOR_SENSITIVITY} / {@code LENS_APERTURE}
     * 三个都是拍照才下发的（预览也能下发，所以还要求同时不在预览的重复请求里）。
     * RAW 的另一条可靠判据是 {@code RAW_SENSOR} 相关：{@code NOISE_REDUCTION_MODE}
     * 或 {@code SENSOR_INFO_*}; 用不出错的做法：只要请求里带了 JPEG_ORIENTATION 或
     * JPEG_QUALITY（JPG）或 {@code CONTROL_AWB_MODE} 之外的 RAW 标志就认。
     */
    private static boolean isStill(Object builder) {
        if (has(builder, CaptureRequest.JPEG_ORIENTATION)) return true;
        if (has(builder, CaptureRequest.JPEG_QUALITY)) return true;
        // RAW / RAW16 拍照：相机只在这条请求上写 SENSOR_EXPOSURE_TIME 与 LENS_APERTURE，
        // 且不会同时带预览的 CONTROL_VIDEO_STABILIZATION_MODE。保守起见两个都要。
        return has(builder, CaptureRequest.SENSOR_EXPOSURE_TIME)
            && has(builder, CaptureRequest.LENS_APERTURE);
    }

    private static boolean has(Object builder, CaptureRequest.Key<?> key) {
        try {
            return XposedHelpers.callMethod(builder, "get", key) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }










}
