package local.jiege.hook.master;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;
import local.jiege.hook.common.Log;

/** 7.006.424 HighPixelMode.mh uses the shared GL preview renderer. Use only
 * its animation and controls, never the HighPixel capture/cancel state. */
public final class MasterProcessing implements Runnable {
    private static final String TAG = "GT8Processing";
    private static volatile WeakReference<Object> mode = new WeakReference<>(null);
    private static volatile MasterProcessing running;
    private static final AtomicBoolean pending200 = new AtomicBoolean();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final long key, started = SystemClock.uptimeMillis();
    private final Object owner;
    private final Activity activity;
    private Object renderer, hints, shutter, idle;
    private int hint;

    private MasterProcessing(Object owner, Activity activity, long key) {
        this.owner = owner;
        this.activity = activity;
        this.key = key;
    }

    static void bind(Object master) {
        mode = new WeakReference<>(master);
    }

    static boolean accepts(long active, long saved) {
        return active > 0 && active == saved;
    }

    // The first thumbnail can advertise 16K even on a 50 MP request. Arm
    // once from the actual capture crop, never from the mutable button state.
    static void captureSize(int width, int height) {
        pending200.set(Master200.is200Output(width, height));
    }

    static boolean claim200() {
        return pending200.getAndSet(false);
    }

    // QuickReview supplies the same unique timestamp for the full-size
    // thumbnail request and its completed CameraPicture, including frames.
    public static void start(long key) {
        Object master = mode.get();
        if (key <= 0 || master == null || !Master200.active() || !claim200()) return;
        try {
            Activity host = (Activity) XposedHelpers.getObjectField(master, "Z0");
            if (host == null) return;
            MasterProcessing job = new MasterProcessing(master, host, key);
            job.main.post(job::begin);
        } catch (Throwable failure) {
            Log.optional(TAG, "activity", failure);
        }
    }

    public static void saved(long key) {
        MasterProcessing job = running;
        if (job != null && accepts(job.key, key)) job.main.post(job::finish);
    }

    static void cancel() {
        pending200.set(false);
        MasterProcessing job = running;
        if (job != null) job.main.post(job::finish);
    }

    private boolean visible() {
        return mode.get() == owner && Master200.active() && !activity.isDestroyed()
                && !activity.isFinishing() && activity.hasWindowFocus();
    }

    private void begin() {
        try {
            if (!visible() || running != null) return;
            Object session = XposedHelpers.getObjectField(owner, "Q1");
            Object preview = XposedHelpers.getObjectField(session, "Z");
            Object target = XposedHelpers.callMethod(preview, "C");
            ClassLoader loader = owner.getClass().getClassLoader();
            Class<?> listener = loader.loadClass("to.k$c");
            // The renderer keeps the listener between jobs. Don't retain the activity.
            Object callback = listener(loader, listener, new WeakReference<>(this));
            running = this;
            renderer = target;
            loader.loadClass("to.k").getMethod("I", listener, boolean.class, boolean.class, long.class)
                    .invoke(renderer, callback, false, false, key);
            main.postDelayed(this, 150);
            Log.i(TAG, "200 MP animation start " + key);
        } catch (Throwable failure) {
            Log.optional(TAG, "preview", failure);
            finish();
            return;
        }
        try {
            Object ui = XposedHelpers.callMethod(owner, "y9");
            hints = XposedHelpers.getObjectField(ui, "v");
            hint = activity.getResources().getIdentifier("camera_hasselblad_200MP_photo_processing_tips",
                    "string", activity.getPackageName());
            if (hints != null && hint != 0) XposedHelpers.callMethod(hints, "T", hint, -1, false, false, true);
        } catch (Throwable failure) {
            Log.optional(TAG, "hint", failure);
        }
        try {
            shutter = XposedHelpers.callMethod(owner, "T8");
            idle = XposedHelpers.callMethod(owner, "ua");
            if (idle == null) return;
            Object progress = XposedHelpers.newInstance(idle.getClass());
            XposedHelpers.setObjectField(progress, "c", "button_color_inside_none");
            XposedHelpers.setIntField(progress, "a", 4);
            XposedHelpers.callMethod(shutter, "T3", progress);
        } catch (Throwable failure) {
            Log.optional(TAG, "shutter", failure);
        }
    }

    private static Object listener(ClassLoader loader, Class<?> type, WeakReference<MasterProcessing> ref) {
        return Proxy.newProxyInstance(loader, new Class<?>[]{type}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "equals": return proxy == args[0];
                case "hashCode": return System.identityHashCode(proxy);
                case "toString": return TAG;
                case "onAnimationEnd":
                    MasterProcessing job = ref.get();
                    if (job != null) job.main.post(job::finish);
                    break;
            }
            return null;
        });
    }

    @Override public void run() {
        if (running != this) return;
        // Only a watchdog for a missing save callback or a UI teardown.
        if (!visible() || SystemClock.uptimeMillis() - started > 20000) finish();
        else main.postDelayed(this, 150);
    }

    private void finish() {
        if (running != this) return;
        running = null;
        main.removeCallbacks(this);
        // N releases textures only if the GL job still has this identity.
        Log.optionalGuard(TAG, "release", () -> XposedHelpers.callMethod(renderer, "N", key));
        if (hints != null && hint != 0)
            Log.optionalGuard(TAG, "hide", () -> XposedHelpers.callMethod(hints, "hideCameraScreenHintText", hint));
        if (idle != null && mode.get() == owner && MasterM1Hook.masterEntered())
            Log.optionalGuard(TAG, "restore", () -> XposedHelpers.callMethod(shutter, "H3", idle, false, true));
        Log.i(TAG, "200 MP animation end " + key);
    }
}
