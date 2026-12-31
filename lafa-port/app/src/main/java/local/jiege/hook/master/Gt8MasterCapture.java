package local.jiege.hook.master;

import android.app.Activity;
import android.app.AndroidAppHelper;
import android.content.ContentValues;
import android.graphics.ImageFormat;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.util.Rational;
import android.media.Image;
import android.os.ConditionVariable;
import android.os.Handler;
import android.os.SystemClock;
import android.widget.Toast;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.Serializable;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import local.jiege.hook.common.DataStore;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.master.MasterM1State.SessionTracker;
import local.jiege.settings.ModuleSettings;

/** Format handling for 7.006.424 MasterCapMode only. Never writes camera preferences or media. */
final class Gt8MasterCapture {
    private static final String CAMERA_CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final String HQ_RAW_SUPPORT = "com.oplus.feature.master.hq.raw.support";
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String ARMED_SESSION_EXTRA = "gt8.raw.armedSession";
    private static final String RESTORE_O0_EXTRA = "gt8.raw.restoreO0";
    private static final String VERIFIED_RAW_SESSION_EXTRA = "gt8.raw.verifiedSession";
    private static final int MAX_CAPTURED_RAW_META = 8;
    private static final int MAX_SINGLE_RAW_IDENTITIES = 16;
    private static final long RAW_META_TTL_MS = 15_000L;
    private static final long SINGLE_RAW_IDENTITY_TTL_MS = 60_000L;
    private static final long RAW_ENCODE_TIMEOUT_MS = 3_000L;
    private static final Object[] EMPTY = {};
    private static final Flight RAW = new Flight();
    private static final ThreadLocal<Integer> SUPPRESS_HQ_FULLSIZE = new ThreadLocal<>();
    private static final ThreadLocal<Integer> IN_RAW_CONTROL_MA = new ThreadLocal<>();
    private static final Map<Long, CapturedRawMeta> CAPTURED_RAW_META = new LinkedHashMap<>();
    private static final Map<Long, SingleRawIdentity> SINGLE_RAW_IDENTITIES = new LinkedHashMap<>();
    private static volatile Object masterAutoKey;
    private static final ConcurrentHashMap<Long, PendingSingleRaw> PENDING_RAW_ENCODE = new ConcurrentHashMap<>();
    private static volatile WeakReference<Object> lastPictureAdapterRef = new WeakReference<>(null);
    private static volatile boolean ready;
    private static volatile String last = "尚未请求 RAW";

    private Gt8MasterCapture() {}

    static void install(ClassLoader loader, SessionTracker tracker) throws ReflectiveOperationException {
        Class<?> master = loader.loadClass("wm.m0");
        Class<?> pro = loader.loadClass("wm.u");
        Class<?> base = loader.loadClass("com.oplus.camera.module.BaseMode");
        Class<?> cameraConfig = loader.loadClass(CAMERA_CONFIG);
        Method configBool = cameraConfig.getDeclaredMethod("getConfigBooleanValue", String.class);
        Method max = pro.getDeclaredMethod("Qc");
        Method hqRaw = pro.getDeclaredMethod("Bc");
        Method control = base.getDeclaredMethod("ma");
        Method shutter = master.getDeclaredMethod("Cf", boolean.class, boolean.class);
        Method configure = master.getDeclaredMethod("Z7", loader.loadClass("com.oplus.camera.bi"));
        Method captureStage = master.getDeclaredMethod("Hg", loader.loadClass(
                "com.oplus.camera.protocal.event.message.deviceProtocol.deviceControlRequest.EventMessageCaptureRequestStage"));
        Method previewResult = master.getDeclaredMethod("Lg", loader.loadClass(
                "com.oplus.ocs.camera.CameraPreviewCallback$CameraPreviewResult"));
        max.setAccessible(true);
        hqRaw.setAccessible(true);
        control.setAccessible(true);
        if (configBool.getReturnType() != boolean.class || shutter.getReturnType() != boolean.class
                || max.getReturnType() != boolean.class || hqRaw.getReturnType() != boolean.class
                || control.getReturnType() != String.class) throw new NoSuchMethodException("Master format");

        // Dynamically expose hq_raw ("RAW MAX") in Master Mode only when RAW compat is opted in,
        // without altering MasterM1Config's static JSON tags.
        XposedBridge.hookMethod(configBool, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable() && p.args.length > 0 && HQ_RAW_SUPPORT.equals(p.args[0])) {
                    p.setResult(MasterM1Hook.active() && rawCompatEnabled());
                }
            }
        });

        // Before Cf queues its worker, BaseMode.bg still has an explicit capture-failed path.
        // Read the unmodified selection so a remembered MAX or RAW MAX cannot silently shoot a JPG.
        XposedBridge.hookMethod(shutter, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.thisObject.getClass() != master || !MasterM1Hook.active()) return;
                String reason;
                try {
                    boolean full = Boolean.TRUE.equals(XposedBridge.invokeOriginalMethod(max, p.thisObject, EMPTY));
                    String selected = (String) XposedBridge.invokeOriginalMethod(control, p.thisObject, EMPTY);
                    String preview = (String) XposedHelpers.getObjectField(p.thisObject, "O2");
                    UUID session = tracker.session();
                    boolean armingRaw = "raw".equals(selected) || "hq_raw".equals(selected)
                            || "super_raw".equals(selected);
                    reason = checkR11(full, selected, preview, enabled(), Gt8JpgMax.active(),
                            MasterM1Hook.masterEntered(), tracker.currentApsRoute(), session, RAW,
                            System.currentTimeMillis());
                    if (reason == null) {
                        if (armingRaw && session != null) p.setObjectExtra(ARMED_SESSION_EXTRA, session);
                        String receipt = requestReceiptR11(selected);
                        if (receipt != null) last = RAW.rawMax(session) != null
                                ? "已请求 RAW MAX（等待存储回调）" : receipt;
                    }
                } catch (Throwable ignored) {
                    reason = "无法核实大师格式，请切回 JPG 后重开相机";
                }
                if (reason != null) {
                    p.setResult(false);
                    last = reason;
                    notifyUser(p.thisObject, reason);
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam p) {
                if ((p.hasThrowable() || Boolean.FALSE.equals(p.getResult()))
                        && p.getObjectExtra(ARMED_SESSION_EXTRA) instanceof UUID armed) {
                    RAW.abort(armed);
                }
            }
        });

        // Do not advertise 2.1. Keep stale MAX out of PRO_FULL_SIZE_ENABLE in wm.m0.Z7 unless the
        // R9 JPG MAX opt-in (with its full hook set) is live.
        XposedBridge.hookMethod(max, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable() && Boolean.TRUE.equals(p.getResult())
                        && p.thisObject.getClass() == master && MasterM1Hook.active()
                        && !Gt8JpgMax.active()) p.setResult(false);
            }
        });

        // RAW MAX (Bc() == true, ma() == "hq_raw") routes to multi-frame "super_raw" on GT8 Pro's
        // verified professional_case stream. Keep PRO_FULL_SIZE_ENABLE="off" in Z7 (preventing fallback
        // into the stub professional_hqraw_case) and skip JPG MAX's mFullSizeCrop / 50MP HQRAW flags
        // in Hg, Lg and related full-size hooks, while allowing BaseMode.ma() inside Z7 to still see
        // Bc() == true and emit "hq_raw" -> "super_raw".
        XC_MethodHook suppressHqFullSize = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.thisObject != null && p.thisObject.getClass() == master) enter(SUPPRESS_HQ_FULLSIZE);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.thisObject != null && p.thisObject.getClass() == master) leave(SUPPRESS_HQ_FULLSIZE);
            }
        };
        XposedBridge.hookMethod(configure, suppressHqFullSize);
        XposedBridge.hookMethod(captureStage, suppressHqFullSize);
        XposedBridge.hookMethod(previewResult, suppressHqFullSize);
        guardDeclaredMethod(pro, "U9", 3, suppressHqFullSize);
        guardDeclaredMethod(master, "Df", 0, suppressHqFullSize);
        guardDeclaredMethod(master, "H5", 1, suppressHqFullSize);
        guardDeclaredMethod(master, "Kf", 1, suppressHqFullSize);
        guardDeclaredMethod(master, "Gg", 1, suppressHqFullSize);

        XposedBridge.hookMethod(hqRaw, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable() && Boolean.TRUE.equals(p.getResult())
                        && p.thisObject.getClass() == master && MasterM1Hook.active()
                        && depth(SUPPRESS_HQ_FULLSIZE) > 0 && depth(IN_RAW_CONTROL_MA) == 0) {
                    p.setResult(false);
                }
            }
        });

        XposedBridge.hookMethod(control, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                enter(IN_RAW_CONTROL_MA);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                leave(IN_RAW_CONTROL_MA);
                if (p.hasThrowable() || p.thisObject.getClass() != master
                        || !(p.getResult() instanceof String value) || !remappableR11(value)
                        || !MasterM1Hook.active()) return;
                p.setResult(requestR11(value, enabled(), Gt8JpgMax.active()));
            }
        });

        // Cover both the configure key above and direct preview changes from the format menu.
        Class<?> parameter = loader.loadClass("com.oplus.ocs.camera.CameraParameter");
        Class<?> key = loader.loadClass(parameter.getName() + "$PreviewKey");
        Field raw = parameter.getDeclaredField("RAW_CONTROL");
        raw.setAccessible(true);
        if (raw.getType() != key) throw new NoSuchFieldException("RAW_CONTROL");
        Method preview = base.getDeclaredMethod("M7", key, Serializable.class);
        XposedBridge.hookMethod(preview, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) throws IllegalAccessException {
                if (p.thisObject.getClass() != master || !(p.args[1] instanceof String value)
                        || p.args[0] == null || p.args[0] != raw.get(null)
                        || !MasterM1Hook.active()) return;
                String next = remappableR11(value) ? requestR11(value, enabled(), Gt8JpgMax.active()) : value;
                p.args[1] = next;
                Gt8JpgMax.onFormatSelected(next);
            }
        });

        // Only treat RAW MAX (c3() == true, "hq_raw") as Super RAW in CaptureParamView so single-frame
        // RAW ("on") stays optical single-frame "raw" with full exposure range while RAW MAX gets the
        // multi-frame Super RAW 2s shutter bound.
        Class<?> view = loader.loadClass("com.oplus.camera.feature.captureparam.view.CaptureParamView");
        Class<?> provider = loader.loadClass("nf.q$d");
        Method force = view.getDeclaredMethod("M2");
        Method hqSelected = view.getDeclaredMethod("c3");
        Method isSuperRaw = view.getDeclaredMethod("V3");
        if (force.getReturnType() != boolean.class || hqSelected.getReturnType() != boolean.class
                || isSuperRaw.getReturnType() != boolean.class) throw new NoSuchMethodException("CaptureParamView");
        XC_MethodHook superRawWhenHq = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !Boolean.FALSE.equals(p.getResult()) || !enabled()
                        || !MasterM1Hook.masterEntered() || !MasterM1Hook.active()) return;
                try {
                    Object owner = XposedHelpers.getObjectField(p.thisObject, "g");
                    if (provider.isInstance(owner)
                            && Gt8PresetBridge.master(XposedHelpers.getObjectField(owner, "a"))
                            && Boolean.TRUE.equals(hqSelected.invoke(p.thisObject))) {
                        p.setResult(true);
                    }
                } catch (Throwable ignored) {
                    // Stock decision stands if view state is unreadable.
                }
            }
        };
        XposedBridge.hookMethod(force, superRawWhenHq);
        XposedBridge.hookMethod(isSuperRaw, superRawWhenHq);
        installSingleRawDngPipeline(loader, tracker);
        ready = true;
    }

    /**
     * R12 single-frame optical Bayer RAW (format=32) DNG completion pipeline for Master Mode.
     *
     * <p>On GT8 Pro 7.006.424, {@code ConsumerImpl} skips its Java {@code DngCreator} branch when
     * {@code isSupportMasterMode() == true} and sends single-frame {@code "raw"} into native
     * {@code APSCaptureManager::doProcessImages}, whose {@code captureMode=7} table has no single-frame
     * RAW_SENSOR trigger and returns {@code -1}, stranding a 0-byte {@code .pending-*.dng}. Intercept
     * only Master single-frame {@code "raw"} in {@code ApsCaptureAdapterImpl.addFrameAndProcessImage},
     * build the optical Bayer DNG via {@code Util.buildRawImage}, balance APS/FastShotV2 queue state,
     * and deliver the resulting {@code CameraImage} through {@code InnerCameraPictureCallbackAdapter}.
     */
    private static void installSingleRawDngPipeline(ClassLoader loader, SessionTracker tracker)
            throws ReflectiveOperationException {
        Class<?> apsAdapterClass = loader.loadClass(SDK + "consumer.apsAdapter.adapter.ApsCaptureAdapterImpl");
        Class<?> listenerClass = loader.loadClass(
                SDK + "consumer.apsAdapter.adapter.ApsAdapterInterface$ImageProcessListener");
        Class<?> categoryClass = loader.loadClass(SDK + "consumer.apsAdapter.adapter.ImageCategory");
        Class<?> imageItemClass = loader.loadClass(SDK + "consumer.apsAdapter.adapter.ImageCategory$ImageItemInfo");
        Class<?> metaItemClass = loader.loadClass(SDK + "consumer.apsAdapter.adapter.ImageCategory$MetaItemInfo");
        Class<?> apsParamsClass = loader.loadClass(SDK + "consumer.apsAdapter.adapter.ApsParameters");
        Class<?> apsKeyClass = loader.loadClass(SDK + "consumer.apsAdapter.adapter.ApsParameters$Key");
        Class<?> apsReqTagClass = loader.loadClass(SDK + "consumer.apsAdapter.ApsCameraRequestTag");
        Class<?> reqTagClass = loader.loadClass(SDK + "common.util.CameraRequestTag");
        Class<?> apsTotalResultClass = loader.loadClass(SDK + "consumer.apsAdapter.adapter.ApsTotalResult");
        Class<?> apsResultClass = loader.loadClass(SDK + "consumer.apsAdapter.adapter.ApsResult");
        Class<?> imageBufferClass = loader.loadClass(SDK + "consumer.apsAdapter.adapter.ApsResult$ImageBuffer");
        Class<?> utilClass = loader.loadClass(SDK + "common.util.Util");
        Class<?> cameraImageClass = loader.loadClass(SDK + "common.util.CameraImage");
        Class<?> consumerImplClass = loader.loadClass(SDK + "consumer.ConsumerImpl");
        Class<?> pictureAdapterClass = loader.loadClass(
                SDK + "consumer.ConsumerImpl$InnerCameraPictureCallbackAdapter");
        Class<?> oplusResultClass = loader.loadClass("com.oplus.hardware.camera2.OplusCaptureResult");

        Method addFrameAndProcess = findMethod(apsAdapterClass, "addFrameAndProcessImage", long.class);
        Method drainDeferred = findMethod(apsAdapterClass, "drainDeferredWhilePossible", boolean.class);
        Method clearData = findMethod(apsAdapterClass, "clearData", boolean.class, long.class);
        Field queueLockField = findField(apsAdapterClass, "mImageQueueLock");
        Field processMapField = findField(apsAdapterClass, "mImageProcessMap");
        Field listenerField = findField(apsAdapterClass, "mImageProcessListener");
        Field handlerField = findField(apsAdapterClass, "mImageProcessHandler");
        Field abortField = findField(apsAdapterClass, "mbAbortCaptures");
        Field processCvField = findField(apsAdapterClass, "mProcessImageConditionVariable");
        Field metaListLockField = findField(apsAdapterClass, "mAddFrameMetadataListLock");
        Field metaListField = findField(apsAdapterClass, "mAddFrameMetadataList");
        Field firstFrameTsField = findOptionalField(apsAdapterClass, "mFirstFrameArrivedTimestamp");
        Field lastFrameTsField = findOptionalField(apsAdapterClass, "mLastFrameArrivedTimestamp");
        Field firstMetaTsField = findOptionalField(apsAdapterClass, "mFirstMetaArrivedTimestamp");
        Field lastMetaTsField = findOptionalField(apsAdapterClass, "mLastMetaArrivedTimestamp");

        Method afterAddFrame = findMethod(listenerClass, "afterAddFrame", imageItemClass, metaItemClass);
        Method afterProcessImage = findMethod(
                listenerClass, "afterProcessImage", int.class, imageItemClass, metaItemClass);

        Method categoryIsValid = findMethod(categoryClass, "isValid");
        Method categoryReleaseImages = findMethod(categoryClass, "releaseImageItemList");
        Field categoryImageListField = findField(categoryClass, "mImageItemList");
        Field categoryMetaItemField = findField(categoryClass, "mMetaItem");

        Field imageItemBufferField = findField(imageItemClass, "mImageBuffer");
        Method imageItemSetParam = findMethod(imageItemClass, "setParameter", apsKeyClass, Object.class);
        Field metaItemBufferField = findField(metaItemClass, "mImageBuffer");
        Method metaItemGet = findMethod(metaItemClass, "get", apsKeyClass);
        Method metaItemSetParam = findMethod(metaItemClass, "setParameter", apsKeyClass, Object.class);

        Object keyCameraRequestTag = findField(apsParamsClass, "KEY_CAMERA_REQUEST_TAG").get(null);
        Object keyMergeIdentity = findField(apsParamsClass, "KEY_MERGE_IDENTITY").get(null);
        Object keyMergeNumber = findField(apsParamsClass, "KEY_MERGE_NUMBER").get(null);
        Object keySuperRawEnable = findField(apsParamsClass, "KEY_SUPER_RAW_ENABLE").get(null);
        Object keyApsTotalResult = findField(apsParamsClass, "KEY_APS_TOTALRESULT").get(null);
        Object keyEndOfCapture = findField(apsParamsClass, "KEY_END_OF_CAPTURE").get(null);
        Object keyFirstFrameTs = getOptionalStaticField(apsParamsClass, "KEY_FIRST_FRAME_ARRIVED_TIMESTAMP");
        Object keyLastFrameTs = getOptionalStaticField(apsParamsClass, "KEY_LAST_FRAME_ARRIVED_TIMESTAMP");
        Object keyFirstMetaTs = getOptionalStaticField(apsParamsClass, "KEY_FIRST_META_ARRIVED_TIMESTAMP");
        Object keyLastMetaTs = getOptionalStaticField(apsParamsClass, "KEY_LAST_META_ARRIVED_TIMESTAMP");

        Field apsReqTagMTagField = findField(apsReqTagClass, "mTag");
        Field reqTagRawValueField = findField(reqTagClass, "mRawValue");
        Field reqTagCaptureModeField = findField(reqTagClass, "mCaptureMode");
        Field reqTagRequestNumField = findField(reqTagClass, "mRequestNum");
        Field reqTagBurstShotField = findField(reqTagClass, "mbBurstShot");

        Method totalResultGet = findMethod(apsTotalResultClass, "getTotalResult");
        Method totalResultSetInvalid = findMethod(apsTotalResultClass, "setInvalid");
        Constructor<?> apsResultCtor = apsResultClass.getDeclaredConstructor();
        apsResultCtor.setAccessible(true);
        Field apsResultIdentityField = findField(apsResultClass, "mIdentity");
        Field apsResultWidthField = findField(apsResultClass, "mWidth");
        Field apsResultHeightField = findField(apsResultClass, "mHeight");
        Field apsResultCaptureModeField = findOptionalField(apsResultClass, "mCaptureMode");

        Method imageBufferGetImage = findMethod(imageBufferClass, "getImage");
        Method imageBufferGetFormat = findMethod(imageBufferClass, "getFormat");
        Method imageBufferClose = findMethod(imageBufferClass, "close");
        Method buildRawImage = findMethod(
                utilClass, "buildRawImage", reqTagClass, Image.class, CaptureResult.class, long.class);

        Field consumerPictureAdapterField = findField(consumerImplClass, "mPictureAdapter");
        Field consumerProducerField = findField(consumerImplClass, "mProducerInterface");
        Method producerSetApsFinish = findMethod(
                consumerProducerField.getType(), "setApsFinishProcessFrame", boolean.class);
        Field pictureAdapterOuterField = findFieldByType(pictureAdapterClass, consumerImplClass);
        Field pictureAdapterReqField = findField(pictureAdapterClass, "mCaptureRequest");
        Field pictureAdapterResField = findField(pictureAdapterClass, "mCaptureResult");
        Method onCaptureCompleted = findMethod(
                pictureAdapterClass, "onCaptureCompleted", CaptureRequest.class, oplusResultClass, String.class);
        Method onImageReceived = findMethod(pictureAdapterClass, "onImageReceived", cameraImageClass);
        Method setApsResult = findMethod(pictureAdapterClass, "setApsResult", apsResultClass);
        Method oplusGetCaptureResult = findMethod(oplusResultClass, "getCaptureResult");

        Class<?> cameraPictureClass = loader.loadClass("com.oplus.camera.picturestore.CameraPicture");
        Method storageUpdateImage = resolveStorageUpdateImage(loader, cameraPictureClass);
        Field picIdentityField = findField(cameraPictureClass, "S");
        Field picNeedStoreField = findField(cameraPictureClass, "D");
        Field picFormatField = findField(cameraPictureClass, "n");
        Field picDataField = findField(cameraPictureClass, "i");
        Field picWriteInAppField = findField(cameraPictureClass, "o0");
        Field picWidthField = findField(cameraPictureClass, "w");
        Field picHeightField = findField(cameraPictureClass, "x");
        if (picIdentityField.getType() != long.class || picNeedStoreField.getType() != boolean.class
                || picFormatField.getType() != String.class || picDataField.getType() != byte[].class
                || picWriteInAppField.getType() != boolean.class
                || picWidthField.getType() != int.class || picHeightField.getType() != int.class) {
            throw new NoSuchFieldException("CameraPicture single-raw write fields");
        }

        SingleRawBridge bridge = new SingleRawBridge(
                tracker, apsReqTagClass, reqTagClass, apsTotalResultClass, consumerImplClass,
                drainDeferred, clearData, queueLockField, processMapField, listenerField, handlerField,
                abortField, processCvField, metaListLockField, metaListField, firstFrameTsField,
                lastFrameTsField, firstMetaTsField, lastMetaTsField, afterAddFrame, afterProcessImage,
                categoryIsValid, categoryReleaseImages, categoryImageListField, categoryMetaItemField,
                imageItemBufferField, imageItemSetParam, metaItemBufferField, metaItemGet, metaItemSetParam,
                keyCameraRequestTag, keyMergeIdentity, keyMergeNumber, keySuperRawEnable, keyApsTotalResult,
                keyEndOfCapture, keyFirstFrameTs, keyLastFrameTs, keyFirstMetaTs, keyLastMetaTs,
                apsReqTagMTagField, reqTagRawValueField, reqTagCaptureModeField, reqTagRequestNumField,
                reqTagBurstShotField, totalResultGet, totalResultSetInvalid, apsResultCtor,
                apsResultIdentityField, apsResultWidthField, apsResultHeightField,
                apsResultCaptureModeField, imageBufferGetImage,
                imageBufferGetFormat, imageBufferClose, buildRawImage, consumerPictureAdapterField,
                consumerProducerField, producerSetApsFinish, pictureAdapterOuterField,
                pictureAdapterReqField, pictureAdapterResField, onImageReceived, setApsResult,
                oplusGetCaptureResult);

        XposedBridge.hookMethod(onCaptureCompleted, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable()) return;
                bridge.onPictureCaptureCompleted(p.thisObject, p.args);
            }
        });

        XposedBridge.hookMethod(addFrameAndProcess, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args.length == 0 || !(p.args[0] instanceof Long ts)) return;
                bridge.observeGr(p.thisObject, ts);
                if (bridge.interceptAddFrameAndProcess(p.thisObject, ts)) {
                    p.setResult(null);
                }
            }
        });

        // GT8 Pro sets dng.encode.inAps=1, so Storage.updateImage (Lyn/p;->Z) skips writeDataByUri
        // when format=="raw" && !picture.o0. Temporarily flip picture.o0=true ONLY for identities
        // produced by our Java Util.buildRawImage path so stock writeDataByUri flushes picture.i.
        XposedBridge.hookMethod(storageUpdateImage, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args.length == 0 || !cameraPictureClass.isInstance(p.args[0])) return;
                Object pic = p.args[0];
                try {
                    long id = picIdentityField.getLong(pic);
                    boolean needStore = picNeedStoreField.getBoolean(pic);
                    String fmt = (String) picFormatField.get(pic);
                    byte[] data = (byte[]) picDataField.get(pic);
                    Gt8RawMax diagnostic = RAW.rawMax(tracker.session());
                    if (diagnostic != null) diagnostic.storage(id, fmt, data);
                    boolean alreadyO0 = picWriteInAppField.getBoolean(pic);
                    SingleRawIdentity matched = consumeSingleRawIdentityForWrite(
                            id, needStore, fmt, data != null ? data.length : 0, alreadyO0,
                            SystemClock.elapsedRealtime());
                    if (matched != null) {
                        picWriteInAppField.setBoolean(pic, true);
                        p.setObjectExtra(RESTORE_O0_EXTRA, pic);
                        UUID activeSession = matched.session != null ? matched.session : tracker.session();
                        if (activeSession != null) {
                            p.setObjectExtra(VERIFIED_RAW_SESSION_EXTRA, activeSession);
                        }
                        // Only an identity consumed from our own single-frame encoder reaches here.
                        Gt8RawExif exif = matched.exif;
                        try {
                            Object params = XposedHelpers.getObjectField(pic, "E0");
                            if (exif != null && params != null) {
                                exif = exif.withLens((String) XposedHelpers.getObjectField(params, "lensModel"));
                            }
                        } catch (Throwable ignored) {
                            // Android DngCreator may not populate the OEM ExifParams.
                        }
                        byte[] preview = data.length >= Gt8Raw50Dng.BYTES ? data
                                : Gt8RawRender.attach(data, matched.autoExposure, exif);
                        if (preview != data) picDataField.set(pic, preview);
                    }
                } catch (Throwable t) {
                    XposedBridge.log("[GT8MasterRaw] Storage.updateImage o0 gate error: " + t);
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object pic = p.getObjectExtra(RESTORE_O0_EXTRA);
                if (pic != null) {
                    try {
                        picWriteInAppField.setBoolean(pic, false);
                    } catch (Throwable ignored) {
                    }
                    UUID verifiedSession = p.getObjectExtra(VERIFIED_RAW_SESSION_EXTRA) instanceof UUID s
                            ? s : tracker.session();
                    if (p.hasThrowable() || p.getResult() == null) {
                        RAW.abort(verifiedSession);
                    } else {
                        int w = 4096;
                        int h = 3072;
                        try {
                            Object saved = p.getResult();
                            int rw = picWidthField.getInt(saved);
                            int rh = picHeightField.getInt(saved);
                            if (rw > 0 && rh > 0) {
                                w = rw;
                                h = rh;
                            }
                        } catch (Throwable ignored) {
                        }
                        Gt8RawMax rawMax = RAW.rawMax(verifiedSession);
                        if (RAW.completeVerifiedSingleRaw(verifiedSession)) {
                            last = rawMax == null ? storageReceiptR11(false, w, h) : rawMax.receipt(w, h);
                        }
                    }
                }
            }
        });
    }

    private static final class SingleRawIdentity {
        final long createdElapsedMs;
        final UUID session;
        final boolean autoExposure;
        final Gt8RawExif exif;

        SingleRawIdentity(long createdElapsedMs, UUID session, boolean autoExposure, Gt8RawExif exif) {
            this.createdElapsedMs = createdElapsedMs;
            this.session = session;
            this.autoExposure = autoExposure;
            this.exif = exif;
        }
    }

    private static Gt8RawExif snapshotExif(Object tag, CaptureResult result) {
        try {
            Integer ev = result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION);
            if (ev == null && result.getRequest() != null) {
                ev = result.getRequest().get(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION);
            }
            Float fl = result.get(CaptureResult.LENS_FOCAL_LENGTH);
            Float aperture = result.get(CaptureResult.LENS_APERTURE);
            float focal = fl == null ? 0 : fl;
            int id = XposedHelpers.getIntField(tag, "mCameraId");
            Rational step = null;
            try {
                CameraManager manager = AndroidAppHelper.currentApplication().getSystemService(CameraManager.class);
                if (id >= 0) step = manager.getCameraCharacteristics(Integer.toString(id))
                        .get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
            } catch (Exception ignored) {
                // Do not guess a nonzero compensation step if the unit is unavailable.
            }
            Float zoom = result.get(CaptureResult.CONTROL_ZOOM_RATIO);
            float display = 0;
            try {
                display = XposedHelpers.getFloatField(tag, "mZoomDisplayRatio");
            } catch (Throwable ignored) {
                // Physical RAW streams have a per-lens zoom in the capture result.
            }
            int equivalent = Gt8RawExif.equivalentMm(id, focal, zoom, display);
            boolean zeroRotation = false;
            try {
                zeroRotation = XposedHelpers.getIntField(tag, "mOrientation") == 0;
            } catch (Throwable ignored) {
                // Without the matching request, retain strict TIFF validation.
            }
            return new Gt8RawExif(ev, step == null ? 0 : step.getNumerator(),
                    step == null ? 0 : step.getDenominator(), equivalent,
                    focal, aperture == null ? 0 : aperture, null, zeroRotation);
        } catch (Throwable unavailable) {
            XposedBridge.log("[GT8MasterRaw] EXIF unavailable " + unavailable.getClass().getSimpleName());
            return null;
        }
    }

    static boolean allowPreviewLift(boolean auto, Integer mode, Integer ev, Boolean locked,
                                    int iso, long exposure, int globalEv, int touchEv, int tagEv) {
        return auto && mode != null && mode == CaptureResult.CONTROL_AE_MODE_ON
                && ev != null && ev == 0 && !Boolean.TRUE.equals(locked)
                && iso <= 0 && exposure <= 0 && globalEv == 0 && touchEv == 0 && tagEv == 0;
    }

    // Snapshot the shooting controls while this capture's result is still valid.
    // The storage callback can run after the user has already changed modes.
    private static boolean autoPreview(Object tag, CaptureResult result) {
        try {
            Symbols symbols = Symbols.get();
            Object key = masterAutoKey;
            if (key == null) {
                key = DataStore.key(symbols, "Keys.presetIndex", "key_master_mode_auto_option");
                masterAutoKey = key;
            }
            ClassLoader loader = key.getClass().getClassLoader();
            boolean auto = Boolean.TRUE.equals(symbols.call("DataManager.get", DataStore.manager(loader), key));
            Integer mode = result.get(CaptureResult.CONTROL_AE_MODE);
            Integer ev = result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION);
            Boolean locked = result.get(CaptureResult.CONTROL_AE_LOCK);
            int iso = XposedHelpers.getIntField(tag, "mManualIso");
            long exposure = XposedHelpers.getLongField(tag, "mExposureTime");
            int globalEv = XposedHelpers.getIntField(tag, "mGlobalEvValue");
            int touchEv = XposedHelpers.getIntField(tag, "mTouchEvValue");
            int tagEv = XposedHelpers.getIntField(tag, "mExposureCompensation");
            return allowPreviewLift(auto, mode, ev, locked, iso, exposure, globalEv, touchEv, tagEv);
        } catch (Throwable unavailable) {
            XposedBridge.log("[GT8MasterRaw] R15 controls unavailable " + unavailable.getClass().getSimpleName());
            return false;
        }
    }

    private static Method resolveStorageUpdateImage(ClassLoader loader, Class<?> cameraPictureClass)
            throws ReflectiveOperationException {
        try {
            Symbols symbols = Symbols.get();
            if (symbols != null && symbols.has("Storage.updateImage")) {
                Method m = symbols.method("Storage.updateImage");
                m.setAccessible(true);
                return m;
            }
        } catch (Throwable ignored) {
        }
        Class<?> storageClass = loader.loadClass("yn.p");
        Method m = storageClass.getDeclaredMethod("Z", cameraPictureClass, ContentValues.class);
        m.setAccessible(true);
        return m;
    }

    static void registerSingleRawIdentity(long mergeIdentity, long nowElapsed) {
        registerSingleRawIdentity(mergeIdentity, nowElapsed, null);
    }

    static void registerSingleRawIdentity(long mergeIdentity, long nowElapsed, UUID session) {
        registerSingleRawIdentity(mergeIdentity, nowElapsed, session, false, null);
    }

    private static void registerSingleRawIdentity(long mergeIdentity, long nowElapsed, UUID session,
                                                  boolean autoExposure, Gt8RawExif exif) {
        synchronized (SINGLE_RAW_IDENTITIES) {
            Iterator<Map.Entry<Long, SingleRawIdentity>> it = SINGLE_RAW_IDENTITIES.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Long, SingleRawIdentity> entry = it.next();
                if (nowElapsed - entry.getValue().createdElapsedMs > SINGLE_RAW_IDENTITY_TTL_MS
                        || SINGLE_RAW_IDENTITIES.size() >= MAX_SINGLE_RAW_IDENTITIES) {
                    it.remove();
                } else {
                    break;
                }
            }
            SINGLE_RAW_IDENTITIES.put(mergeIdentity, new SingleRawIdentity(nowElapsed, session, autoExposure, exif));
        }
    }

    static void removeSingleRawIdentity(long mergeIdentity) {
        synchronized (SINGLE_RAW_IDENTITIES) {
            SINGLE_RAW_IDENTITIES.remove(mergeIdentity);
        }
    }

    private static SingleRawIdentity consumeSingleRawIdentityForWrite(
            long mergeIdentity, boolean needStore, String format, int dataLength,
            boolean alreadyWriteInApp, long nowElapsed) {
        if (!needStore || alreadyWriteInApp || dataLength <= 0 || !"raw".equalsIgnoreCase(format)) {
            return null;
        }
        synchronized (SINGLE_RAW_IDENTITIES) {
            SingleRawIdentity entry = SINGLE_RAW_IDENTITIES.remove(mergeIdentity);
            if (entry == null || nowElapsed - entry.createdElapsedMs > SINGLE_RAW_IDENTITY_TTL_MS) {
                return null;
            }
            return entry;
        }
    }

    static boolean shouldEnableAppRawWrite(long mergeIdentity, boolean needStore, String format,
                                           int dataLength, boolean alreadyWriteInApp, long nowElapsed) {
        return consumeSingleRawIdentityForWrite(
                mergeIdentity, needStore, format, dataLength, alreadyWriteInApp, nowElapsed) != null;
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    private static Field findOptionalField(Class<?> type, String name) {
        try {
            return findField(type, name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Object getOptionalStaticField(Class<?> type, String name) {
        try {
            Field f = findField(type, name);
            return Modifier.isStatic(f.getModifiers()) ? f.get(null) : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static Field findFieldByType(Class<?> owner, Class<?> fieldType) {
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && fieldType.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    return f;
                }
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... params)
            throws NoSuchMethodException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        Method m = type.getMethod(name, params);
        m.setAccessible(true);
        return m;
    }

    static boolean isMasterSingleRaw(String rawValue, String captureMode, int requestNum,
                                     boolean burstShot, boolean superRaw, int mergeNum,
                                     boolean masterEntered) {
        if (!masterEntered || !"raw".equals(rawValue) || burstShot || superRaw
                || requestNum > 1 || mergeNum > 1) {
            return false;
        }
        return captureMode == null || captureMode.isEmpty()
                || "master".equals(captureMode)
                || "professional".equals(captureMode)
                || "professional_mode".equals(captureMode);
    }

    private static final class CapturedRawMeta {
        final WeakReference<Object> pictureAdapterRef;
        final CaptureRequest request;
        final CaptureResult result;
        final long createdElapsedMs;

        CapturedRawMeta(Object pictureAdapter, CaptureRequest request, CaptureResult result,
                        long createdElapsedMs) {
            this.pictureAdapterRef = new WeakReference<>(pictureAdapter);
            this.request = request;
            this.result = result;
            this.createdElapsedMs = createdElapsedMs;
        }
    }

    private static final class PendingSingleRaw {
        final AtomicBoolean settled = new AtomicBoolean(false);
        final SingleRawBridge bridge;
        final Object apsAdapter;
        final long timestamp;
        final long mergeIdentity;
        final Object category;
        final Object imageItem;
        final Object metaItem;
        final Image rawImage;
        final Object reqTag;
        final Object apsTotalResult;
        final UUID session;

        PendingSingleRaw(SingleRawBridge bridge, Object apsAdapter, long timestamp, long mergeIdentity,
                         Object category, Object imageItem, Object metaItem, Image rawImage, Object reqTag,
                         Object apsTotalResult, UUID session) {
            this.bridge = bridge;
            this.apsAdapter = apsAdapter;
            this.timestamp = timestamp;
            this.mergeIdentity = mergeIdentity;
            this.category = category;
            this.imageItem = imageItem;
            this.metaItem = metaItem;
            this.rawImage = rawImage;
            this.reqTag = reqTag;
            this.apsTotalResult = apsTotalResult;
            this.session = session;
        }

        void completeWithMeta(Object pictureAdapter, CaptureRequest request, CaptureResult result) {
            if (!settled.compareAndSet(false, true)) return;
            PENDING_RAW_ENCODE.remove(timestamp, this);
            Runnable task = () -> bridge.completeSingleRaw(
                    apsAdapter, timestamp, mergeIdentity, category, imageItem, metaItem, rawImage,
                    reqTag, apsTotalResult, pictureAdapter, request, result, session, null);
            bridge.postToImageProcessThread(apsAdapter, task);
        }

        void abortOnTimeout() {
            if (!settled.compareAndSet(false, true)) return;
            PENDING_RAW_ENCODE.remove(timestamp, this);
            XposedBridge.log("[GT8MasterRaw] timed out waiting CaptureResult for ts=" + timestamp);
            bridge.completeSingleRaw(
                    apsAdapter, timestamp, mergeIdentity, category, imageItem, metaItem, rawImage,
                    reqTag, apsTotalResult, null, null, null, session, null);
        }
    }

    private static final class SingleRawBridge {
        private final SessionTracker tracker;
        private final Class<?> apsReqTagClass;
        private final Class<?> reqTagClass;
        private final Class<?> apsTotalResultClass;
        private final Class<?> consumerImplClass;
        private final Method drainDeferred;
        private final Method clearData;
        private final Field queueLockField;
        private final Field processMapField;
        private final Field listenerField;
        private final Field handlerField;
        private final Field abortField;
        private final Field processCvField;
        private final Field metaListLockField;
        private final Field metaListField;
        private final Field firstFrameTsField;
        private final Field lastFrameTsField;
        private final Field firstMetaTsField;
        private final Field lastMetaTsField;
        private final Method afterAddFrame;
        private final Method afterProcessImage;
        private final Method categoryIsValid;
        private final Method categoryReleaseImages;
        private final Field categoryImageListField;
        private final Field categoryMetaItemField;
        private final Field imageItemBufferField;
        private final Method imageItemSetParam;
        private final Field metaItemBufferField;
        private final Method metaItemGet;
        private final Method metaItemSetParam;
        private final Object keyCameraRequestTag;
        private final Object keyMergeIdentity;
        private final Object keyMergeNumber;
        private final Object keySuperRawEnable;
        private final Object keyApsTotalResult;
        private final Object keyEndOfCapture;
        private final Object keyFirstFrameTs;
        private final Object keyLastFrameTs;
        private final Object keyFirstMetaTs;
        private final Object keyLastMetaTs;
        private final Field apsReqTagMTagField;
        private final Field reqTagRawValueField;
        private final Field reqTagCaptureModeField;
        private final Field reqTagRequestNumField;
        private final Field reqTagBurstShotField;
        private final Method totalResultGet;
        private final Method totalResultSetInvalid;
        private final Constructor<?> apsResultCtor;
        private final Field apsResultIdentityField;
        private final Field apsResultWidthField;
        private final Field apsResultHeightField;
        private final Field apsResultCaptureModeField;
        private final Method imageBufferGetImage;
        private final Method imageBufferGetFormat;
        private final Method imageBufferClose;
        private final Method buildRawImage;
        private final Field consumerPictureAdapterField;
        private final Field consumerProducerField;
        private final Method producerSetApsFinish;
        private final Field pictureAdapterOuterField;
        private final Field pictureAdapterReqField;
        private final Field pictureAdapterResField;
        private final Method onImageReceived;
        private final Method setApsResult;
        private final Method oplusGetCaptureResult;

        SingleRawBridge(
                SessionTracker tracker, Class<?> apsReqTagClass, Class<?> reqTagClass,
                Class<?> apsTotalResultClass, Class<?> consumerImplClass, Method drainDeferred,
                Method clearData, Field queueLockField, Field processMapField, Field listenerField,
                Field handlerField, Field abortField, Field processCvField, Field metaListLockField,
                Field metaListField, Field firstFrameTsField, Field lastFrameTsField,
                Field firstMetaTsField, Field lastMetaTsField, Method afterAddFrame,
                Method afterProcessImage, Method categoryIsValid, Method categoryReleaseImages,
                Field categoryImageListField, Field categoryMetaItemField, Field imageItemBufferField,
                Method imageItemSetParam, Field metaItemBufferField, Method metaItemGet,
                Method metaItemSetParam, Object keyCameraRequestTag, Object keyMergeIdentity,
                Object keyMergeNumber, Object keySuperRawEnable, Object keyApsTotalResult,
                Object keyEndOfCapture, Object keyFirstFrameTs, Object keyLastFrameTs,
                Object keyFirstMetaTs, Object keyLastMetaTs, Field apsReqTagMTagField,
                Field reqTagRawValueField, Field reqTagCaptureModeField, Field reqTagRequestNumField,
                Field reqTagBurstShotField, Method totalResultGet, Method totalResultSetInvalid,
                Constructor<?> apsResultCtor, Field apsResultIdentityField, Field apsResultWidthField,
                Field apsResultHeightField, Field apsResultCaptureModeField,
                Method imageBufferGetImage, Method imageBufferGetFormat,
                Method imageBufferClose, Method buildRawImage, Field consumerPictureAdapterField,
                Field consumerProducerField, Method producerSetApsFinish, Field pictureAdapterOuterField,
                Field pictureAdapterReqField, Field pictureAdapterResField, Method onImageReceived,
                Method setApsResult, Method oplusGetCaptureResult) {
            this.tracker = tracker;
            this.apsReqTagClass = apsReqTagClass;
            this.reqTagClass = reqTagClass;
            this.apsTotalResultClass = apsTotalResultClass;
            this.consumerImplClass = consumerImplClass;
            this.drainDeferred = drainDeferred;
            this.clearData = clearData;
            this.queueLockField = queueLockField;
            this.processMapField = processMapField;
            this.listenerField = listenerField;
            this.handlerField = handlerField;
            this.abortField = abortField;
            this.processCvField = processCvField;
            this.metaListLockField = metaListLockField;
            this.metaListField = metaListField;
            this.firstFrameTsField = firstFrameTsField;
            this.lastFrameTsField = lastFrameTsField;
            this.firstMetaTsField = firstMetaTsField;
            this.lastMetaTsField = lastMetaTsField;
            this.afterAddFrame = afterAddFrame;
            this.afterProcessImage = afterProcessImage;
            this.categoryIsValid = categoryIsValid;
            this.categoryReleaseImages = categoryReleaseImages;
            this.categoryImageListField = categoryImageListField;
            this.categoryMetaItemField = categoryMetaItemField;
            this.imageItemBufferField = imageItemBufferField;
            this.imageItemSetParam = imageItemSetParam;
            this.metaItemBufferField = metaItemBufferField;
            this.metaItemGet = metaItemGet;
            this.metaItemSetParam = metaItemSetParam;
            this.keyCameraRequestTag = keyCameraRequestTag;
            this.keyMergeIdentity = keyMergeIdentity;
            this.keyMergeNumber = keyMergeNumber;
            this.keySuperRawEnable = keySuperRawEnable;
            this.keyApsTotalResult = keyApsTotalResult;
            this.keyEndOfCapture = keyEndOfCapture;
            this.keyFirstFrameTs = keyFirstFrameTs;
            this.keyLastFrameTs = keyLastFrameTs;
            this.keyFirstMetaTs = keyFirstMetaTs;
            this.keyLastMetaTs = keyLastMetaTs;
            this.apsReqTagMTagField = apsReqTagMTagField;
            this.reqTagRawValueField = reqTagRawValueField;
            this.reqTagCaptureModeField = reqTagCaptureModeField;
            this.reqTagRequestNumField = reqTagRequestNumField;
            this.reqTagBurstShotField = reqTagBurstShotField;
            this.totalResultGet = totalResultGet;
            this.totalResultSetInvalid = totalResultSetInvalid;
            this.apsResultCtor = apsResultCtor;
            this.apsResultIdentityField = apsResultIdentityField;
            this.apsResultWidthField = apsResultWidthField;
            this.apsResultHeightField = apsResultHeightField;
            this.apsResultCaptureModeField = apsResultCaptureModeField;
            this.imageBufferGetImage = imageBufferGetImage;
            this.imageBufferGetFormat = imageBufferGetFormat;
            this.imageBufferClose = imageBufferClose;
            this.buildRawImage = buildRawImage;
            this.consumerPictureAdapterField = consumerPictureAdapterField;
            this.consumerProducerField = consumerProducerField;
            this.producerSetApsFinish = producerSetApsFinish;
            this.pictureAdapterOuterField = pictureAdapterOuterField;
            this.pictureAdapterReqField = pictureAdapterReqField;
            this.pictureAdapterResField = pictureAdapterResField;
            this.onImageReceived = onImageReceived;
            this.setApsResult = setApsResult;
            this.oplusGetCaptureResult = oplusGetCaptureResult;
        }

        void onPictureCaptureCompleted(Object pictureAdapter, Object[] args) {
            if (pictureAdapter == null || args.length < 2) return;
            if (!MasterM1Hook.active() || !enabled()) {
                synchronized (CAPTURED_RAW_META) {
                    if (!CAPTURED_RAW_META.isEmpty()) CAPTURED_RAW_META.clear();
                }
                return;
            }
            lastPictureAdapterRef = new WeakReference<>(pictureAdapter);
            try {
                CaptureRequest req = args[0] instanceof CaptureRequest r ? r : null;
                CaptureResult cr = pictureAdapterResField.get(pictureAdapter) instanceof CaptureResult r
                        ? r : null;
                if (cr == null && args[1] != null) {
                    Object unwrapped = oplusGetCaptureResult.invoke(args[1]);
                    if (unwrapped instanceof CaptureResult r) cr = r;
                }
                if (cr == null) return;
                Long sensorTs = cr.get(CaptureResult.SENSOR_TIMESTAMP);
                if (sensorTs == null) return;
                PendingSingleRaw pending = PENDING_RAW_ENCODE.remove(sensorTs);
                if (pending != null) {
                    pending.completeWithMeta(pictureAdapter, req, cr);
                    return;
                }
                long nowElapsed = SystemClock.elapsedRealtime();
                synchronized (CAPTURED_RAW_META) {
                    evictCapturedMetaLocked(nowElapsed);
                    CAPTURED_RAW_META.put(
                            sensorTs, new CapturedRawMeta(pictureAdapter, req, cr, nowElapsed));
                }
            } catch (Throwable t) {
                XposedBridge.log("[GT8MasterRaw] onCaptureCompleted cache error: " + t);
            }
        }

        private static void evictCapturedMetaLocked(long nowElapsed) {
            Iterator<Map.Entry<Long, CapturedRawMeta>> it = CAPTURED_RAW_META.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Long, CapturedRawMeta> entry = it.next();
                if (nowElapsed - entry.getValue().createdElapsedMs > RAW_META_TTL_MS
                        || CAPTURED_RAW_META.size() >= MAX_CAPTURED_RAW_META) {
                    it.remove();
                } else {
                    break;
                }
            }
        }

        // One capture is armed at a time by Flight. The queue lock only protects
        // claiming the category. Do not copy, process or encode while holding it.
        private volatile Gt8Raw50 batch;

        private void expireBatch(Object adapter, long identity) throws IllegalAccessException {
            if (handlerField.get(adapter) instanceof Handler handler) {
                handler.postDelayed(() -> {
                    Gt8Raw50 pending = batch;
                    if (pending != null && pending.identity == identity) {
                        pending.discard();
                        last = "全尺寸 RAW 帧不完整，请重开相机";
                    }
                }, 60_000L);
            }
        }

        // For the preceding frames, perform the same ownership handoff as
        // completeSingleRaw, without prematurely signalling the end of capture.
        private void releasePart(Object adapter, Object lock, Object listener, Object category,
                                 Object image, Object meta, Object total) {
            try {
                if (listener != null) afterAddFrame.invoke(listener, image, meta);
            } catch (Throwable error) {
                XposedBridge.log("[GT8Raw50] frame callback " + error);
            }
            try {
                synchronized (lock) {
                    categoryReleaseImages.invoke(category);
                    imageItemBufferField.set(image, null);
                }
            } catch (Throwable error) {
                XposedBridge.log("[GT8Raw50] release " + error);
            }
            try {
                if (total != null && apsTotalResultClass.isInstance(total)) totalResultSetInvalid.invoke(total);
                else {
                    Object buffer = metaItemBufferField.get(meta);
                    if (buffer != null) {
                        imageBufferClose.invoke(buffer);
                        metaItemBufferField.set(meta, null);
                    }
                }
            } catch (Throwable error) {
                XposedBridge.log("[GT8Raw50] metadata " + error);
            }
            try {
                drainDeferred.invoke(adapter, true);
            } catch (Throwable error) {
                XposedBridge.log("[GT8Raw50] drain " + error);
            }
        }

        // Borrow only this callback's image. APS owns the image and its buffer.
        // Never take an image out of the queue or consume a RAW callback for GR.
        void observeGr(Object adapter, long ts) {
            try {
                if (adapter == null || !local.jiege.hook.gr.GrZoom.isTeleJpeg()
                        || !MasterM1Hook.compatibleCamera() || abortField.getBoolean(adapter)) return;
                Object lock = queueLockField.get(adapter);
                if (lock == null) return;
                synchronized (lock) {
                    if (!(processMapField.get(adapter) instanceof Map<?, ?> map)) return;
                    Object category = map.get(ts);
                    if (category == null || !Boolean.TRUE.equals(categoryIsValid.invoke(category))) return;
                    Object meta = categoryMetaItemField.get(category);
                    if (meta == null || !(categoryImageListField.get(category) instanceof List<?> images)
                            || images.size() != 1) return;
                    Object request = extractRequestTag(metaItemGet.invoke(meta, keyCameraRequestTag));
                    if (request == null || !"gr_mode".equals(reqTagCaptureModeField.get(request))
                            || !"none".equals(reqTagRawValueField.get(request))
                            || reqTagBurstShotField.getBoolean(request) || reqTagRequestNumField.getInt(request) != 6
                            || !(metaItemGet.invoke(meta, keyMergeNumber) instanceof Number n) || n.intValue() != 6
                            || !(metaItemGet.invoke(meta, keyMergeIdentity) instanceof Number id)
                            || id.longValue() <= 0) return;
                    Object buffer = imageItemBufferField.get(images.get(0));
                    if (buffer == null || !Integer.valueOf(ImageFormat.RAW10).equals(imageBufferGetFormat.invoke(buffer))
                            || !(imageBufferGetImage.invoke(buffer) instanceof Image image)
                            || image.getFormat() != ImageFormat.RAW10 || image.getWidth() != 4096 || image.getHeight() != 3072)
                        return;
                    Image.Plane p = image.getPlanes()[0];
                    java.nio.ByteBuffer b = p.getBuffer().duplicate();
                    if (b.isDirect() && b.position() == 0 && image.getTimestamp() == ts)
                        local.jiege.hook.gr.GrDetail.observe(id.longValue(), ts, b.slice(), p.getRowStride());
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                // A missing optional guide must never block the stock capture.
            }
        }

        boolean interceptAddFrameAndProcess(Object apsAdapter, long timestamp) {
            if (apsAdapter == null || !MasterM1Hook.active() || !MasterM1Hook.masterEntered()
                    || !enabled()) {
                return false;
            }
            try {
                if (abortField.getBoolean(apsAdapter)) return false;
                Object queueLock = queueLockField.get(apsAdapter);
                if (queueLock == null) return false;

                Gt8Raw50 full = null;
                Object category;
                Object imageItem;
                Object metaItem;
                Image rawImage;
                Object reqTag;
                long mergeIdentity;
                Object apsTotalResult;
                synchronized (queueLock) {
                    if (!(processMapField.get(apsAdapter) instanceof Map<?, ?> processMap)) return false;
                    category = processMap.get(timestamp);
                    if (category == null || !Boolean.TRUE.equals(categoryIsValid.invoke(category))) {
                        return false;
                    }
                    metaItem = categoryMetaItemField.get(category);
                    if (metaItem == null
                            || !(categoryImageListField.get(category) instanceof List<?> imageList)
                            || imageList.isEmpty()) {
                        return false;
                    }
                    imageItem = imageList.get(0);
                    if (imageItem == null) return false;
                    reqTag = extractRequestTag(metaItemGet.invoke(metaItem, keyCameraRequestTag));
                    if (reqTag == null) return false;
                    String rawValue = (String) reqTagRawValueField.get(reqTag);
                    String captureMode = (String) reqTagCaptureModeField.get(reqTag);
                    int requestNum = reqTagRequestNumField.getInt(reqTag);
                    boolean burstShot = reqTagBurstShotField.getBoolean(reqTag);
                    boolean superRaw = Gt8RawMax.superRawEnabled(metaItemGet.invoke(metaItem, keySuperRawEnable));
                    Object mergeNumObj = metaItemGet.invoke(metaItem, keyMergeNumber);
                    int mergeNum = mergeNumObj instanceof Number n ? n.intValue() : 1;
                    boolean fullRaw = false;
                    if ("super_raw".equals(rawValue) || "hq_raw".equals(rawValue)) {
                        Object id = metaItemGet.invoke(metaItem, keyMergeIdentity);
                        Gt8RawMax diagnostic = RAW.rawMax(tracker.session());
                        if (diagnostic != null && !burstShot && id instanceof Number number) {
                            diagnostic.input(number.longValue(), timestamp, rawValue, requestNum,
                                    mergeNumObj instanceof Number ? mergeNum : 0, superRaw);
                            fullRaw = Gt8Raw50.claim(Gt8Raw50.enabled(), captureMode, imageList.size(),
                                    requestNum, mergeNum, number.longValue());
                        }
                        if (!fullRaw) return false;
                    }
                    if (imageList.size() != 1) return false;
                    if (!fullRaw && !isMasterSingleRaw(rawValue, captureMode, requestNum, burstShot, superRaw,
                            mergeNum, MasterM1Hook.masterEntered())) {
                        return false;
                    }
                    Object imageBuffer = imageItemBufferField.get(imageItem);
                    if (imageBuffer == null) return false;
                    Object fmtObj = imageBufferGetFormat.invoke(imageBuffer);
                    if (!(fmtObj instanceof Integer fmt) || fmt != ImageFormat.RAW_SENSOR) return false;
                    Object imgObj = imageBufferGetImage.invoke(imageBuffer);
                    if (!(imgObj instanceof Image img)) return false;
                    rawImage = img;
                    Object identityObj = metaItemGet.invoke(metaItem, keyMergeIdentity);
                    mergeIdentity = identityObj instanceof Number n ? n.longValue() : timestamp;
                    apsTotalResult = metaItemGet.invoke(metaItem, keyApsTotalResult);
                    if (fullRaw) {
                        // The original, smaller RAW MAX stream always belongs to APS.
                        if (img.getWidth() != Gt8Raw50Dng.WIDTH || img.getHeight() != Gt8Raw50Dng.HEIGHT)
                            return false;
                        if (batch == null) {
                            expireBatch(apsAdapter, mergeIdentity);
                            batch = new Gt8Raw50(mergeIdentity, mergeNum, reqTag);
                        }
                        if (batch.identity != mergeIdentity || batch.count != mergeNum) return false;
                        full = batch;
                    }
                    processMap.remove(timestamp);
                }

                UUID session = tracker.session();
                long imageTs = rawImage.getTimestamp();
                CapturedRawMeta cached;
                synchronized (CAPTURED_RAW_META) {
                    cached = CAPTURED_RAW_META.remove(timestamp);
                    if (cached == null && imageTs != timestamp) {
                        cached = CAPTURED_RAW_META.remove(imageTs);
                    }
                }
                Object listener = listenerField.get(apsAdapter);
                Object pictureAdapter = cached != null ? cached.pictureAdapterRef.get() : null;
                if (pictureAdapter == null) {
                    pictureAdapter = resolvePictureAdapter(listener);
                }
                CaptureRequest captureRequest = cached != null ? cached.request : null;
                CaptureResult captureResult = null;
                if (apsTotalResult != null && apsTotalResultClass.isInstance(apsTotalResult)) {
                    Object total = totalResultGet.invoke(apsTotalResult);
                    if (total instanceof CaptureResult cr) captureResult = cr;
                }
                if (captureResult == null && cached != null) {
                    captureResult = cached.result;
                }
                if (pictureAdapter != null) {
                    if (captureRequest == null
                            && pictureAdapterReqField.get(pictureAdapter) instanceof CaptureRequest r) {
                        captureRequest = r;
                    }
                    if (captureResult == null
                            && pictureAdapterResField.get(pictureAdapter) instanceof CaptureResult r) {
                        Long crTs = r.get(CaptureResult.SENSOR_TIMESTAMP);
                        if (crTs != null && (crTs == timestamp || crTs == imageTs)) {
                            captureResult = r;
                        }
                    }
                }

                if (full != null) {
                    if (!full.add(rawImage, captureResult, full.needsMetadata()
                            ? snapshotExif(reqTag, captureResult) : null)) {
                        releasePart(apsAdapter, queueLock, listener, category, imageItem, metaItem, apsTotalResult);
                        return true;
                    }
                    batch = null;
                }
                if (captureResult != null || full != null) {
                    completeSingleRaw(apsAdapter, timestamp, mergeIdentity, category, imageItem,
                            metaItem, rawImage, reqTag, apsTotalResult, pictureAdapter, captureRequest,
                            captureResult, session, full);
                } else {
                    PendingSingleRaw pending = new PendingSingleRaw(
                            this, apsAdapter, timestamp, mergeIdentity, category, imageItem, metaItem,
                            rawImage, reqTag, apsTotalResult, session);
                    PENDING_RAW_ENCODE.put(timestamp, pending);
                    scheduleTimeout(apsAdapter, pending);
                }
                return true;
            } catch (Throwable t) {
                XposedBridge.log("[GT8MasterRaw] interceptAddFrameAndProcess error: " + t);
                return false;
            }
        }

        private Object extractRequestTag(Object tagHolder) throws IllegalAccessException {
            if (tagHolder == null) return null;
            if (reqTagClass.isInstance(tagHolder)) return tagHolder;
            if (apsReqTagClass.isInstance(tagHolder)) {
                Object inner = apsReqTagMTagField.get(tagHolder);
                if (reqTagClass.isInstance(inner)) return inner;
            }
            return null;
        }

        private Object resolvePictureAdapter(Object listener) {
            Object consumer = findConsumerFromListener(listener);
            if (consumer != null) {
                try {
                    Object adapter = consumerPictureAdapterField.get(consumer);
                    if (adapter != null) return adapter;
                } catch (IllegalAccessException ignored) {
                }
            }
            return lastPictureAdapterRef.get();
        }

        private Object resolveConsumer(Object pictureAdapter, Object listener) {
            if (pictureAdapter != null && pictureAdapterOuterField != null) {
                try {
                    Object outer = pictureAdapterOuterField.get(pictureAdapter);
                    if (consumerImplClass.isInstance(outer)) return outer;
                } catch (IllegalAccessException ignored) {
                }
            }
            return findConsumerFromListener(listener);
        }

        private Object findConsumerFromListener(Object listener) {
            if (listener == null) return null;
            if (consumerImplClass.isInstance(listener)) return listener;
            Object direct = scanObjectForConsumer(listener);
            if (direct != null) return direct;
            for (Class<?> c = listener.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                    try {
                        f.setAccessible(true);
                        Object hop = f.get(listener);
                        if (hop != null && hop.getClass().getName().startsWith(SDK + "consumer.")) {
                            Object found = scanObjectForConsumer(hop);
                            if (found != null) return found;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            return null;
        }

        private Object scanObjectForConsumer(Object holder) {
            if (holder == null) return null;
            if (consumerImplClass.isInstance(holder)) return holder;
            for (Class<?> c = holder.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())
                            || !f.getType().isAssignableFrom(consumerImplClass)
                            && !consumerImplClass.isAssignableFrom(f.getType())) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object v = f.get(holder);
                        if (consumerImplClass.isInstance(v)) return v;
                    } catch (Throwable ignored) {
                    }
                }
            }
            return null;
        }

        void postToImageProcessThread(Object apsAdapter, Runnable task) {
            try {
                if (handlerField.get(apsAdapter) instanceof Handler handler && handler.post(task)) {
                    return;
                }
            } catch (Throwable ignored) {
            }
            Thread fallback = new Thread(task, "gt8-raw-dng");
            fallback.setDaemon(true);
            fallback.start();
        }

        private void scheduleTimeout(Object apsAdapter, PendingSingleRaw pending) {
            Runnable timeoutTask = pending::abortOnTimeout;
            try {
                if (handlerField.get(apsAdapter) instanceof Handler handler
                        && handler.postDelayed(timeoutTask, RAW_ENCODE_TIMEOUT_MS)) {
                    return;
                }
            } catch (Throwable ignored) {
            }
            Thread timer = new Thread(() -> {
                try {
                    Thread.sleep(RAW_ENCODE_TIMEOUT_MS);
                } catch (InterruptedException ignored) {
                }
                pending.abortOnTimeout();
            }, "gt8-raw-dng-timeout");
            timer.setDaemon(true);
            timer.start();
        }

        private void copyTimestampParam(Object apsAdapter, Field tsField, Object imageItem, Object key) {
            if (tsField == null || key == null) return;
            try {
                long ts = tsField.getLong(apsAdapter);
                imageItemSetParam.invoke(imageItem, key, ts);
            } catch (Throwable ignored) {
            }
        }

        void completeSingleRaw(Object apsAdapter, long timestamp, long mergeIdentity, Object category,
                               Object imageItem, Object metaItem, Image rawImage, Object reqTag,
                               Object apsTotalResult, Object pictureAdapterIn,
                               CaptureRequest captureRequest, CaptureResult captureResult, UUID session, Gt8Raw50 full) {
            Object listener = null;
            Object queueLock = null;
            try {
                listener = listenerField.get(apsAdapter);
                queueLock = queueLockField.get(apsAdapter);
            } catch (Throwable ignored) {
            }
            Object pictureAdapter = pictureAdapterIn != null
                    ? pictureAdapterIn : resolvePictureAdapter(listener);
            Object dngImage = null;
            boolean autoExposure = false;
            Gt8RawExif exif = null;
            int width = 0;
            int height = 0;
            try {
                width = rawImage.getWidth();
                height = rawImage.getHeight();
                copyTimestampParam(apsAdapter, firstFrameTsField, imageItem, keyFirstFrameTs);
                copyTimestampParam(apsAdapter, lastFrameTsField, imageItem, keyLastFrameTs);
                copyTimestampParam(apsAdapter, firstMetaTsField, imageItem, keyFirstMetaTs);
                copyTimestampParam(apsAdapter, lastMetaTsField, imageItem, keyLastMetaTs);
                if (listener != null) {
                    afterAddFrame.invoke(listener, imageItem, metaItem);
                }
                if (captureResult != null && pictureAdapter != null) {
                    autoExposure = autoPreview(reqTag, captureResult);
                    exif = snapshotExif(reqTag, captureResult);
                    if (full == null) {
                        dngImage = buildRawImage.invoke(null, reqTag, rawImage, captureResult, mergeIdentity);
                    } else {
                        dngImage = full.encode(buildRawImage.getReturnType(), reqTag, autoExposure);
                        Gt8RawMax diagnostic = RAW.rawMax(session);
                        if (diagnostic != null) diagnostic.fullResolution(mergeIdentity, full.receipt());
                    }
                }
            } catch (Throwable t) {
                if (full != null) last = "全尺寸 RAW 写入失败，请关闭 5000 万选项后重开相机";
                XposedBridge.log("[GT8MasterRaw] buildRawImage failed: " + t);
            } finally {
                try {
                    if (queueLock != null) {
                        synchronized (queueLock) {
                            categoryReleaseImages.invoke(category);
                            imageItemBufferField.set(imageItem, null);
                        }
                    } else {
                        categoryReleaseImages.invoke(category);
                        imageItemBufferField.set(imageItem, null);
                    }
                } catch (Throwable t) {
                    XposedBridge.log("[GT8MasterRaw] releaseImageItemList failed: " + t);
                }
                try {
                    drainDeferred.invoke(apsAdapter, true);
                } catch (Throwable t) {
                    XposedBridge.log("[GT8MasterRaw] drainDeferredWhilePossible failed: " + t);
                }
                boolean deliverable = dngImage != null && captureResult != null && pictureAdapter != null;
                try {
                    metaItemSetParam.invoke(metaItem, keyEndOfCapture, Boolean.TRUE);
                    if (listener != null) {
                        afterProcessImage.invoke(
                                listener, deliverable ? 0 : -1, imageItem, metaItem);
                    }
                } catch (Throwable t) {
                    XposedBridge.log("[GT8MasterRaw] afterProcessImage failed: " + t);
                }
                try {
                    if (apsTotalResult != null && apsTotalResultClass.isInstance(apsTotalResult)) {
                        totalResultSetInvalid.invoke(apsTotalResult);
                    } else {
                        Object metaBuf = metaItemBufferField.get(metaItem);
                        if (metaBuf != null) {
                            imageBufferClose.invoke(metaBuf);
                            metaItemBufferField.set(metaItem, null);
                        }
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Object metaLock = metaListLockField.get(apsAdapter);
                    Object metaList = metaListField.get(apsAdapter);
                    if (metaLock != null && metaList instanceof List<?> list) {
                        synchronized (metaLock) {
                            list.clear();
                        }
                    }
                } catch (Throwable ignored) {
                }
                try {
                    if (processCvField.get(apsAdapter) instanceof ConditionVariable cv) {
                        cv.open();
                    }
                } catch (Throwable ignored) {
                }
                try {
                    clearData.invoke(apsAdapter, false, timestamp);
                } catch (Throwable t) {
                    XposedBridge.log("[GT8MasterRaw] clearData failed: " + t);
                }
            }

            if (dngImage != null && captureResult != null && pictureAdapter != null) {
                try {
                    Object consumer = resolveConsumer(pictureAdapter, listener);
                    if (consumer != null) {
                        Object producer = consumerProducerField.get(consumer);
                        if (producer != null) {
                            producerSetApsFinish.invoke(producer, true);
                        }
                    }
                    if (captureRequest != null) {
                        pictureAdapterReqField.set(pictureAdapter, captureRequest);
                    }
                    pictureAdapterResField.set(pictureAdapter, captureResult);
                    Object apsResult = apsResultCtor.newInstance();
                    apsResultIdentityField.setLong(apsResult, mergeIdentity);
                    apsResultWidthField.setInt(apsResult, width);
                    apsResultHeightField.setInt(apsResult, height);
                    if (apsResultCaptureModeField != null
                            && apsResultCaptureModeField.getType() == String.class) {
                        String reqMode = reqTag != null
                                ? (String) reqTagCaptureModeField.get(reqTag) : null;
                        String modeToSet = ("professional".equals(reqMode) || "master".equals(reqMode)
                                || "professional_mode".equals(reqMode)) ? reqMode : "professional";
                        apsResultCaptureModeField.set(apsResult, modeToSet);
                    }
                    setApsResult.invoke(pictureAdapter, apsResult);
                    UUID activeSession = session != null ? session : tracker.session();
                    registerSingleRawIdentity(
                            mergeIdentity, SystemClock.elapsedRealtime(), activeSession, autoExposure, exif);
                    try {
                        onImageReceived.invoke(pictureAdapter, dngImage);
                        return;
                    } catch (Throwable t) {
                        removeSingleRawIdentity(mergeIdentity);
                        throw t;
                    }
                } catch (Throwable t) {
                    XposedBridge.log("[GT8MasterRaw] onImageReceived delivery failed: " + t);
                }
            } else {
                XposedBridge.log("[GT8MasterRaw] single-frame DNG incomplete: dng=" + (dngImage != null)
                        + " cr=" + (captureResult != null) + " adapter=" + (pictureAdapter != null));
            }
            RAW.abort(session != null ? session : tracker.session());
        }
    }

    private static void guardDeclaredMethod(Class<?> owner, String name, int paramCount, XC_MethodHook hook) {
        for (Method method : owner.getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == paramCount) {
                method.setAccessible(true);
                XposedBridge.hookMethod(method, hook);
                return;
            }
        }
    }

    private static void enter(ThreadLocal<Integer> depth) {
        Integer current = depth.get();
        depth.set(current == null ? 1 : current + 1);
    }

    private static void leave(ThreadLocal<Integer> depth) {
        Integer current = depth.get();
        if (current == null || current <= 1) depth.remove();
        else depth.set(current - 1);
    }

    private static int depth(ThreadLocal<Integer> depth) {
        Integer current = depth.get();
        return current == null ? 0 : current;
    }

    static boolean rawCompatEnabled() {
        return enabled();
    }

    private static boolean enabled() {
        try {
            return ready && Settings.get(ModuleSettings.GT8_MASTER_RAW_COMPAT);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean remappableR11(String value) {
        return "jpg_max".equals(value) || "raw".equals(value) || "hq_raw".equals(value);
    }

    static String request(String value, boolean optIn) {
        return request(value, optIn, false);
    }

    /** Legacy R8/R9/R10 contract kept intact for existing pure-Java regression tests. */
    static String request(String value, boolean optIn, boolean maxOptIn) {
        if ("jpg_max".equals(value)) return maxOptIn ? "jpg_max" : "none";
        return optIn && "raw".equals(value) ? "super_raw" : value;
    }

    /**
     * R11 format routing: single-frame {@code "raw"} stays single-frame optical Bayer DNG
     * ({@code "raw"}), while {@code "hq_raw"} (RAW MAX) routes to multi-frame {@code "super_raw"}
     * when RAW compat is enabled (or {@code "none"} when disabled).
     */
    static String requestR11(String value, boolean rawCompat, boolean maxOptIn) {
        if ("jpg_max".equals(value)) return maxOptIn ? "jpg_max" : "none";
        if ("hq_raw".equals(value)) return rawCompat ? "super_raw" : "none";
        return value;
    }

    static String check(boolean full, String selected, String preview, boolean optIn,
                        boolean entered, String route, UUID session, Flight flight, long now) {
        return check(full, selected, preview, optIn, false, entered, route, session, flight, now);
    }

    static String check(boolean full, String selected, String preview, boolean optIn, boolean maxOptIn,
                        boolean entered, String route, UUID session, Flight flight, long now) {
        if (full || "jpg_max".equals(selected)) {
            if (!maxOptIn) return "大师 JPG MAX 已停用，请切回 JPG";
            // The shutter only opens for a fully switched MAX preview. Nothing is queued in Flight.
            if (!full || !"jpg_max".equals(selected) || !"jpg_max".equals(preview))
                return "正在切换至 JPG MAX，请等取景恢复";
            // A route flip between professional and master inside one session is expected and
            // reported as unknown by the tracker. Only a foreign route blocks.
            if (!entered || session == null || (route != null && !"master".equals(route)
                    && !"professional".equals(route))) return "未确认大师处理路径，请重开相机";
            return null;
        }
        if ("none".equals(selected)) {
            if ("raw".equals(preview) || "super_raw".equals(preview) || "hq_raw".equals(preview)
                    || "jpg_max".equals(preview)) return "正在切换格式，请等 JPG 取景恢复";
            return null;
        }
        if (!"raw".equals(selected) && !"super_raw".equals(selected)) return "大师不支持此格式，请切回 JPG";
        if (!optIn) return "大师 RAW 兼容未开启，请切回 JPG";
        if (!entered || session == null || !"professional".equals(route))
            return "未确认专业模式处理路径，请切回 JPG";
        if (!"super_raw".equals(preview)) return "取景未确认超级 RAW，请切回 JPG";
        return flight.begin(session, now) ? null : "上一张 RAW 尚未确认保存，请勿连拍，切回 JPG";
    }

    /** R11 shutter validation distinguishing single-frame optical RAW from multi-frame RAW MAX. */
    static String checkR11(boolean full, String selected, String preview, boolean rawCompat, boolean maxOptIn,
                           boolean entered, String route, UUID session, Flight flight, long now) {
        if (full || "jpg_max".equals(selected)) {
            if (!maxOptIn) return "大师 JPG MAX 已停用，请切回 JPG";
            if (!full || !"jpg_max".equals(selected) || !"jpg_max".equals(preview))
                return "正在切换至 JPG MAX，请等取景恢复";
            if (!entered || session == null || (route != null && !"master".equals(route)
                    && !"professional".equals(route))) return "未确认大师处理路径，请重开相机";
            return null;
        }
        if ("none".equals(selected)) {
            if ("raw".equals(preview) || "super_raw".equals(preview) || "hq_raw".equals(preview)
                    || "jpg_max".equals(preview)) return "正在切换格式，请等 JPG 取景恢复";
            return null;
        }
        boolean singleRaw = "raw".equals(selected);
        boolean multiRaw = "hq_raw".equals(selected) || "super_raw".equals(selected);
        if (!singleRaw && !multiRaw) return "大师不支持此格式，请切回 JPG";
        if (!rawCompat) return "大师 RAW 兼容未开启，请切回 JPG";
        if (!entered || session == null || !"professional".equals(route))
            return "未确认专业模式处理路径，请切回 JPG";
        if (singleRaw && !"raw".equals(preview)) return "取景未确认单帧 RAW，请等取景恢复";
        if (multiRaw && !"super_raw".equals(preview) && !"hq_raw".equals(preview))
            return "取景未确认超清 RAW MAX，请等取景恢复";
        return flight.begin(session, now, multiRaw) ? null : "上一张 RAW 尚未确认保存，请勿连拍，切回 JPG";
    }

    static String requestReceiptR11(String selected) {
        if ("jpg_max".equals(selected)) return "已请求 JPG MAX";
        if ("raw".equals(selected)) return "已请求单帧光学 RAW (DNG)";
        if ("hq_raw".equals(selected) || "super_raw".equals(selected)) return "已请求多帧超清 RAW MAX (DNG)";
        return null;
    }

    static String storageReceiptR11(boolean multiFrame, int width, int height) {
        return "收到" + (multiFrame ? "多帧超清 RAW MAX (DNG)" : "单帧光学 RAW (DNG)")
                + " 存储回调 " + width + "×" + height + "（未验证文件）";
    }

    /** One outstanding attempt per process. A mode switch, a JPEG or a timeout cannot clear it. */
    static final class Flight {
        private UUID pending;
        private long start;
        private long previous;
        private boolean pendingMultiFrame;
        private boolean completedMultiFrame;
        private Gt8RawMax diagnostic;

        synchronized Gt8RawMax rawMax(UUID session) {
            return pending != null && pending.equals(session) ? diagnostic : null;
        }

        synchronized boolean begin(UUID session, long now) {
            return begin(session, now, false);
        }

        synchronized boolean begin(UUID session, long now, boolean multiFrame) {
            if (pending != null || session == null || now <= 0) return false;
            pending = session;
            start = now;
            pendingMultiFrame = multiFrame;
            diagnostic = multiFrame ? new Gt8RawMax() : null;
            return true;
        }

        synchronized boolean complete(UUID session, String mode, String format, long taken,
                                      long now, int width, int height) {
            if (pending == null || !pending.equals(session)
                    || !("professional".equals(mode) || "professional_mode".equals(mode) || "master".equals(mode))
                    || !("dng".equals(format) || "raw".equals(format) || "image/x-adobe-dng".equals(format))
                    || width <= 0 || height <= 0 || taken <= previous || taken < start - 500
                    || taken > now || taken - start > 60_000 || now < start || now - start > 60_000) return false;
            previous = taken;
            completedMultiFrame = pendingMultiFrame;
            pending = null;
            return true;
        }

        synchronized boolean completeVerifiedSingleRaw(UUID session) {
            if (pending == null || !pending.equals(session)) return false;
            completedMultiFrame = false;
            pending = null;
            return true;
        }

        synchronized boolean abort(UUID session) {
            if (pending == null || !pending.equals(session)) return false;
            pending = null;
            return true;
        }

        synchronized boolean waiting() { return pending != null; }

        synchronized boolean lastMultiFrame() { return completedMultiFrame; }
    }

    static void onStorage(UUID session, String mode, String format, long taken, int width, int height) {
        synchronized (RAW) {
            Gt8RawMax diagnostic = RAW.rawMax(session);
            if (RAW.complete(session, mode, format, taken, System.currentTimeMillis(), width, height)) {
                last = diagnostic == null ? storageReceiptR11(false, width, height)
                        : diagnostic.receipt(width, height);
                if (diagnostic != null) XposedBridge.log("[GT8MasterRaw] R17 " + last);
            }
        }
        boolean jpeg = "jpeg".equals(format) || "jpg".equals(format) || "image/jpeg".equals(format);
        boolean master = "professional".equals(mode) || "professional_mode".equals(mode) || "master".equals(mode);
        if (jpeg && master && Gt8JpgMax.onJpegSaved(width, height)) {
            last = "JPG MAX 会话存储回调 " + width + "×" + height;
        }
    }

    static String status() {
        return "JPG MAX " + (Gt8JpgMax.active() ? "开" : "关") + " · RAW 兼容" + (enabled() ? "开" : "关") + " · " + last
                + (RAW.waiting() ? " · 未收到匹配回调，已暂停后续 RAW" : "")
                + "\n本进程最近一次普通 RAW 预览 · " + Gt8RawRender.status();
    }

    private static void notifyUser(Object mode, String message) {
        try {
            if (XposedHelpers.getObjectField(mode, "Z0") instanceof Activity activity) {
                activity.runOnUiThread(() -> {
                    try {
                        Toast.makeText(activity.getApplicationContext(), message, Toast.LENGTH_SHORT).show();
                    } catch (RuntimeException ignored) { /* The receipt also records the reason. */ }
                });
            }
        } catch (Throwable ignored) { /* The activity may have closed. */ }
    }
}
