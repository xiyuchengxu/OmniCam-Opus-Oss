package local.jiege.hook.master;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.Size;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.RelativeLayout;
import android.widget.Toast;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import local.jiege.hook.common.Log;

/** Physical telephoto JPG MAX only. Both targets take four 50 MP frames on RMX5200.
 * The 200 MP target uses the OEM upscale stage, as does AI High Pixel in this light. */
final class Master200 {
    private static final String PREFS = "omnicam_master_output";
    private static final String KEY = "tele_200";
    private static volatile boolean enabled, tele, large;
    private static volatile WeakReference<Activity> host = new WeakReference<>(null);
    private static WeakReference<Button> current = new WeakReference<>(null);

    private Master200() {}

    static boolean eligible(String mode, String plan, int physical, int feature, int count,
                            int format, int bracket, int[] ev, String[] flags) {
        if (!"master".equals(mode) || !"ALGO_HYBRIDRAW_MASTER_HQRAW".equals(plan)
                || physical != 3 || format != 37 || ev == null || ev.length < count
                || flags == null || !((feature == 51 && count == 6 && bracket == 0)
                || (feature == 60 && count == 4 && bracket == 35))) return false;
        for (int i = 0; i < count; ++i) if (ev[i] != 0) return false;
        var list = Arrays.asList(flags);
        return list.contains("aps_algo_hybridraw") && list.contains("aps_algo_upscale")
                && !list.contains("aps_algo_super_raw");
    }

    static boolean is200Output(int width, int height) {
        return width == 16384 && height == 12288;
    }

    // Same high-pixel bit as the OEM High Pixel mode. Gallery independently
    // checks the image dimensions before it offers its 16K badge.
    static long photoFlags(long flags, String mode, String format, String lens, int feature, int count) {
        if (!"professional_mode".equals(mode) || !"jpg_max".equals(format) || !"rear_tele".equals(lens)
                || feature != 60 || count != 4) return flags;
        return flags | 0x2000L;
    }

    static boolean supportsCrop(int width, int height) {
        return width > 0 && height > 0 && 3L * width == 4L * height;
    }

    static void bind(Object master) {
        if (!enabled) return;
        try {
            MasterProcessing.bind(master);
            if (XposedHelpers.getObjectField(master, "Z0") instanceof Activity activity && host.get() != activity) {
                large = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false);
                host = new WeakReference<>(activity);
            }
        } catch (Throwable ignored) { }
    }

    static void reset() {
        tele = false;
        MasterProcessing.cancel();
    }

    static boolean active() {
        return enabled && tele && MasterM1Hook.masterEntered() && Gt8JpgMax.maxPath();
    }

    private static int number(Object job, String field) {
        return XposedHelpers.getIntField(job, field);
    }

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        String sdk = "com.oplus.ocs.camera.";
        Class<?> pro = loader.loadClass(sdk + "producer.mode.ProfessionalMode");
        Class<?> client = loader.loadClass(sdk + "consumer.apsAdapter.APSClient");
        Class<?> result = loader.loadClass(sdk + "consumer.apsAdapter.adapter.ApsAdapterDecision$DecisionResult");
        var fill = client.getDeclaredMethod("fillDecisionResult", java.util.HashMap.class, result, boolean.class);
        for (String field : new String[]{"mPreCollectFrameCount","mZslFrameCnt","mApsControlEnableZsl",
                "mMultiFrameCount","mApsDecisionFeatureType","mApsBracketMode","mPreviewSensorMode"})
            if (result.getDeclaredField(field).getType() != int.class
                    || java.lang.reflect.Modifier.isFinal(result.getDeclaredField(field).getModifiers()))
                throw new NoSuchFieldException(field);
        XposedBridge.hookMethod(fill, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object job = p.args[1];
                if (job == null || p.hasThrowable() || !active() || !eligible(
                        (String) XposedHelpers.getObjectField(job, "mCaptureMode"),
                        (String) XposedHelpers.getObjectField(job, "mCaseAlgoName"),
                        number(job,"mPhysicalCameraId"), number(job,"mApsDecisionFeatureType"),
                        number(job,"mMultiFrameCount"), number(job,"mRequestFormat"),
                        number(job,"mApsBracketMode"), (int[]) XposedHelpers.getObjectField(job,"mCaptureEVList"),
                        (String[]) XposedHelpers.getObjectField(job,"mApsAlgoFlag"))) return;
                // Do not carry the six-frame ZSL lock into a four-frame non-ZSL request.
                XposedHelpers.setIntField(job, "mPreCollectFrameCount", 0);
                XposedHelpers.setIntField(job, "mZslFrameCnt", 0);
                XposedHelpers.setIntField(job, "mApsControlEnableZsl", -1);
                XposedHelpers.setIntField(job, "mMultiFrameCount", 4);
                XposedHelpers.setIntField(job, "mApsDecisionFeatureType", 60);
                XposedHelpers.setIntField(job, "mApsBracketMode", 35);
                XposedHelpers.setIntField(job, "mPreviewSensorMode", 5);
            }
        });
        if (XposedBridge.hookAllMethods(pro, "createRequestTag", new XC_MethodHook(75) {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object tag = p.getResult();
                if (p.hasThrowable() || tag == null || p.args.length != 6) return;
                boolean match = "rear_tele".equals(p.args[0])
                        && "professional_mode".equals(XposedHelpers.getObjectField(tag, "mCaptureMode"))
                        && "jpg_max".equals(XposedHelpers.getObjectField(tag, "mRawValue"));
                if ("start_preview".equals(p.args[3])) {
                    tele = match;
                    Activity a = host.get();
                    if (match && a != null) a.runOnUiThread(() -> attach(a));
                    return;
                }
                if (!"before_take_picture".equals(p.args[3])) return;
                MasterProcessing.captureSize(0, 0);
                if (!match || !active()
                        || number(tag, "mApsDecisionFeatureType") != 60 || number(tag, "mRequestNum") != 4)
                    return;
                // Capture the choice on this job and preserve non-4:3 crops.
                Object crop = XposedHelpers.getObjectField(tag, "mFullSizeCrop");
                if (!(crop instanceof Size s) || !supportsCrop(s.getWidth(), s.getHeight())) return;
                Size size = large ? new Size(16384, 12288) : new Size(8192, 6144);
                XposedHelpers.setObjectField(tag, "mFullSizeCrop", size);
                MasterProcessing.captureSize(size.getWidth(), size.getHeight());
                Log.i("GT8JpgMax", "tele output " + size);
            }
        }).isEmpty()) throw new NoSuchMethodException("createRequestTag");
        enabled = true;
        Log.optionalGuard("GT8JpgMax", "16K flag", () -> installPhotoFlag(loader, sdk));
    }

    private static void installPhotoFlag(ClassLoader loader, String sdk) throws ReflectiveOperationException {
        Class<?> request = loader.loadClass(sdk + "common.util.CameraRequestTag");
        Class<?> base = loader.loadClass(sdk + "producer.mode.BaseMode");
        var update = base.getDeclaredMethod("updateCaptureRequestTag",
                loader.loadClass(sdk + "metadata.parameter.PreviewParameter$Builder"), request, String.class);
        if (request.getDeclaredField("mExif").getType() != long.class || update.getReturnType() != void.class)
            throw new NoSuchFieldException("mExif");
        // BaseMode copies KEY_PICTURE_EXIF_FLAG over mExif after createRequestTag.
        // Merge at the end of that copy. Never mutate the shared preview parameters.
        XposedBridge.hookMethod(update, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object tag = p.args[1];
                if (p.hasThrowable() || tag == null) return;
                if (!(XposedHelpers.getObjectField(tag, "mFullSizeCrop") instanceof Size crop)
                        || !is200Output(crop.getWidth(), crop.getHeight())) return;
                long flags = XposedHelpers.getLongField(tag, "mExif");
                long marked = photoFlags(flags,
                        (String) XposedHelpers.getObjectField(tag, "mCaptureMode"),
                        (String) XposedHelpers.getObjectField(tag, "mRawValue"),
                        (String) XposedHelpers.getObjectField(tag, "mCameraType"),
                        number(tag, "mApsDecisionFeatureType"), number(tag, "mRequestNum"));
                if (marked != flags) XposedHelpers.setLongField(tag, "mExif", marked);
            }
        });
    }

    static void attach(Activity a) {
        if (!active() || a.isDestroyed() || a.isFinishing() || host.get() != a) return;
        try {
            int id = a.getResources().getIdentifier("oplus_setting_bar", "id", a.getPackageName());
            if (id == 0 || !(a.findViewById(id) instanceof RelativeLayout bar)) return;
            Button old = current.get();
            if (old != null && old.getParent() == bar) return;
            View left = bar.findViewById(a.getResources().getIdentifier("oplus_setting_bar_left", "id", a.getPackageName()));
            View middle = bar.findViewById(a.getResources().getIdentifier("oplus_setting_bar_middle", "id", a.getPackageName()));
            if (left == null || middle == null) return;
            Button button = new Button(a, left, middle);
            int edge = left.getHeight() > 0 ? left.getHeight() : Math.round(35 * a.getResources().getDisplayMetrics().density);
            var params = new RelativeLayout.LayoutParams(edge, edge);
            params.addRule(RelativeLayout.RIGHT_OF, left.getId());
            params.addRule(RelativeLayout.CENTER_VERTICAL);
            params.leftMargin = edge/8;
            bar.addView(button, params);
            current = new WeakReference<>(button);
        } catch (RuntimeException ignored) { }
    }

    private static final class Button extends View implements ViewTreeObserver.OnPreDrawListener {
        final View left, middle;
        final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean shownLarge;
        Button(Activity a, View left, View middle) {
            super(a);
            this.left = left;
            this.middle = middle;
            ink.setTextAlign(Paint.Align.CENTER);
            ink.setFakeBoldText(true);
            update();
            setOnClickListener(v -> {
                if (!active()) return;
                large = !large;
                a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, large).apply();
                update();
                Toast.makeText(a, large ? "2 亿像素 · 计算输出" : "5000 万像素", Toast.LENGTH_SHORT).show();
            });
        }

        private void update() {
            shownLarge = large;
            setContentDescription(large ? "大师长焦 2 亿像素，切换至 5000 万" : "大师长焦 5000 万像素，切换至 2 亿");
            invalidate();
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            getViewTreeObserver().addOnPreDrawListener(this);
        }

        @Override protected void onDetachedFromWindow() {
            getViewTreeObserver().removeOnPreDrawListener(this);
            super.onDetachedFromWindow();
        }

        @Override public boolean onPreDraw() {
            boolean show = current.get() == this && tele && left.isShown() && middle.isShown()
                    && left.getAlpha() > .9f && middle.getAlpha() > .9f && getRight() < middle.getLeft()
                    && MasterM1Hook.masterEntered();
            int visibility = show ? VISIBLE : INVISIBLE;
            if (getVisibility() != visibility) setVisibility(visibility);
            if (show && shownLarge != large) update();
            return true;
        }

        @Override protected void onDraw(Canvas canvas) {
            float d = getWidth();
            ink.setColor(0xff191919);
            canvas.drawCircle(d*.5f, d*.5f, d*.5f, ink);
            ink.setColor(shownLarge ? 0xffff873c : 0xffffffff);
            ink.setTextSize(d*.303f);
            canvas.drawText(shownLarge ? "200" : "50", d*.5f, d*.544f, ink);
            ink.setTextSize(d*.177f);
            canvas.drawText("MP", d*.5f, d*.752f, ink);
        }
    }
}
