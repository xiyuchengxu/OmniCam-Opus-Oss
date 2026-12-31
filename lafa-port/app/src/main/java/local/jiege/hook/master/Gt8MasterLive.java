package local.jiege.hook.master;

import android.app.Activity;
import android.os.Handler;
import android.widget.Toast;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Set;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.modestate.LiveMode;
import local.jiege.settings.ModuleSettings;

/**
 * 7.006.424 has the Master live-photo consumer (wm.m0.Aa/Mg/O2) but omits its
 * presenter from professional_mode. Borrow only this feature from the same
 * camera unit's photo_mode. The native presenter owns recording, permission
 * checks, pre-roll, audio, and final muxing. Never set the user's live switch
 * or forge an APS live decision.
 */
final class Gt8MasterLive {
    static final String LIVE = "com.oplus.camera.feature.live_photo";
    private static final String KEY = "pref_live_photo_key";
    private static final String SUPPORT = "com.oplus.camera.livephoto.mastermode.support";
    private static final String OWNER = "gt8.master.live.owner";
    private static final String PEER = "gt8.master.live.peer";
    private static final String PARENT = "gt8.master.live.parent";
    private static final ThreadLocal<Build> BUILD = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> SUPPORT_SCOPE = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> READING = new ThreadLocal<>();
    private static volatile boolean ready;
    private static volatile WeakReference<Activity> host = new WeakReference<>(null);
    private static volatile WeakReference<Object> liveOption = new WeakReference<>(null);
    private static volatile String state = "等待大师 JPG";
    private static volatile String decision = "";

    private static final class Build {
        final Object owner;
        final Activity activity;
        Object target;
        String unit;
        Build(Object owner, Activity activity) {
            this.owner = owner;
            this.activity = activity;
        }
    }

    private Gt8MasterLive() {}

    static boolean plain(String selected, String preview, boolean shutter) {
        // O2 is null in wm.u's constructor. Allow buffer selection while the
        // first preview is pending, but never start a live shot in that state.
        return "none".equals(selected) && ((!shutter && preview == null) || "none".equals(preview));
    }

    static boolean allowShot(boolean optedIn, boolean entered, boolean jpeg, Boolean live) {
        if (Boolean.FALSE.equals(live)) return true;
        return Boolean.TRUE.equals(live) && optedIn && entered && jpeg;
    }

    // The button must survive a cold start in any of the four formats.
    static boolean showSwitch(boolean enrolled, boolean active) {
        return enrolled && active;
    }

    static boolean staleIcon(boolean master, boolean highPixel, String key, int icons,
                             int normalIcons, int highPixelIcons) {
        return master != highPixel && KEY.equals(key) && normalIcons != 0 && highPixelIcons != 0
                && normalIcons != highPixelIcons && icons == (master ? highPixelIcons : normalIcons);
    }

    static boolean recordingEvent(int handles, boolean active, boolean entered, Object mode) {
        // A late stop still needs to remove the ring from its own presenter.
        return handles == 0 || (handles > 0 && active && entered && "professional".equals(mode));
    }

    static Set<?> supplement(Set<?> original, Set<?> source) {
        if (original == null || original.isEmpty() || original.contains(LIVE)
                || source == null || !source.contains(LIVE)) return original;
        Set<String> result = new LinkedHashSet<>();
        for (Object item : original) {
            if (!(item instanceof String key)) return original;
            result.add(key);
        }
        result.add(LIVE);
        return result;
    }

    static String status() {
        return enabled() ? state + decision : "未启用";
    }

    private static boolean enabled() {
        try {
            return ready && Settings.get(ModuleSettings.GT8_MASTER_LIVE) && MasterM1Hook.active();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean jpeg(Method raw, Object owner, boolean shutter) {
        if (READING.get() != null) return false;
        READING.set(true);
        try {
            String selected = (String) XposedBridge.invokeOriginalMethod(raw, owner, new Object[0]);
            return plain(selected, (String) XposedHelpers.getObjectField(owner, "O2"), shutter);
        } catch (Throwable stale) {
            return false;
        } finally {
            READING.remove();
        }
    }

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> master = loader.loadClass("wm.m0");
        Class<?> base = loader.loadClass("com.oplus.camera.module.BaseMode");
        Method raw = base.getDeclaredMethod("ma");
        Method read = base.getDeclaredMethod("n9", String.class, loader.loadClass("com.oplus.camera.mg$b"), Object.class);
        // v3 = capability, w3 = preference, x3 = live capture actually enabled.
        Object liveKey = XposedHelpers.getStaticObjectField(loader.loadClass("com.oplus.camera.mg$c"), "x3");
        Class<?> presenter = loader.loadClass("sh.r1");
        Method resume = presenter.getDeclaredMethod("onResume", boolean.class);
        Method change = presenter.getDeclaredMethod("n1", String.class, String.class, boolean.class);
        Method recording = presenter.getDeclaredMethod("z2", int.class);
        Method shutter = master.getDeclaredMethod("Cf", boolean.class, boolean.class);
        Method supported = master.getDeclaredMethod("getSupportFunction", String.class);
        Method prepare = master.getDeclaredMethod("Aa");
        Method configure = loader.loadClass("nb.y0").getDeclaredMethod("f", Activity.class, String.class,
                int.class, int.class, loader.loadClass("com.oplus.camera.filter.IEffectProcessor"),
                base, loader.loadClass("zp.a"));
        Method lookup = loader.loadClass("va.m").getDeclaredMethod("a", String.class, String.class);
        Field adapter = lookup.getReturnType().getDeclaredField("a");
        Class<?> type = loader.loadClass("com.oplus.ocs.camera.config.FeatureConfigureAdapter");
        Method list = type.getDeclaredMethod("getFeatureInfoList", int.class);
        Method info = type.getDeclaredMethod("getFeatureInfo", String.class);
        Method has = type.getDeclaredMethod("hasConfigFeature", String.class);
        if (adapter.getType() != type || list.getReturnType() != Set.class || has.getReturnType() != boolean.class
                || liveKey == null || raw.getReturnType() != String.class || shutter.getReturnType() != boolean.class
                || supported.getReturnType() != boolean.class || prepare.getReturnType() != boolean.class)
            throw new NoSuchMethodException("Master live photo");
        for (Method m : new Method[]{raw, read, lookup, list, info, has}) m.setAccessible(true);
        adapter.setAccessible(true);

        // Fail before the camera queues a request if a live presenter survived
        // a switch to MAX/RAW, including races with a pending preview change.
        XposedBridge.hookMethod(shutter, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!Boolean.TRUE.equals(XposedHelpers.getAdditionalInstanceField(p.thisObject, OWNER))) return;
                Boolean live = null;
                try {
                    live = (Boolean) read.invoke(p.thisObject, LIVE, liveKey, Boolean.FALSE);
                } catch (Throwable ignored) { /* Unknown must not arm a non-JPEG live shot. */ }
                if (Boolean.FALSE.equals(live)
                        || allowShot(enabled(), MasterM1Hook.masterEntered(), jpeg(raw, p.thisObject, true), live)) return;
                p.setResult(false);
                state = "实况状态冲突，已阻止拍摄";
                decision = "";
                try {
                    if (XposedHelpers.getObjectField(p.thisObject, "Z0") instanceof Activity activity) {
                        activity.runOnUiThread(() -> {
                            try {
                                Toast.makeText(activity, "实况状态与拍摄格式尚未同步，请稍后重试", Toast.LENGTH_SHORT).show();
                            } catch (RuntimeException ignored) { }
                        });
                    }
                } catch (Throwable ignored) { }
            }
        });

        // Keep the switch in the menu across format changes. The native
        // presenter switches to JPG on activation and suspends live on RAW/MAX.
        XposedBridge.hookMethod(supported, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!KEY.equals(p.args[0]) || p.hasThrowable()) return;
                boolean enrolled = Boolean.TRUE.equals(XposedHelpers.getAdditionalInstanceField(p.thisObject, OWNER));
                boolean active = enabled();
                if (enrolled || active) p.setResult(showSwitch(enrolled, active));
            }
        });
        XposedBridge.hookMethod(prepare, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!Boolean.TRUE.equals(p.getResult()) ||
                        !Boolean.TRUE.equals(XposedHelpers.getAdditionalInstanceField(p.thisObject, OWNER))) return;
                if (!enabled() || !jpeg(raw, p.thisObject, false)) p.setResult(false);
            }
        });

        XposedBridge.hookMethod(configure, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (BUILD.get() != null) p.setObjectExtra(PARENT, BUILD.get());
                BUILD.remove();
                if (p.args[5] == null || p.args[5].getClass() != master
                        || !"professional".equals(p.args[1])) return;
                MasterM1Hook.warmCamera(p.args[0]);
                MasterM1Hook.refreshGate(true);
                if (!enabled()) return;
                decision = "";
                state = "等待镜头配置";
                // The presenter is constructed once per mode, not per format.
                BUILD.set(new Build(p.args[5], (Activity) p.args[0]));
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.getObjectExtra(PARENT) instanceof Build prior) BUILD.set(prior);
                else BUILD.remove();
            }
        });
        XposedBridge.hookMethod(lookup, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws IllegalAccessException {
                Build b = BUILD.get();
                if (b == null || b.target != null || p.getResult() == null || p.hasThrowable()
                        || !(p.args[1] instanceof String unit)
                        || !Gt8MasterFilters.physical((String) p.args[0], unit)) return;
                b.unit = unit;
                b.target = adapter.get(p.getResult());
            }
        });
        XposedBridge.hookMethod(list, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Build b = BUILD.get();
                if (b == null || b.target != p.thisObject || p.hasThrowable()
                        || !(p.getResult() instanceof Set<?> current) || current.contains(LIVE)) return;
                b.target = null;
                state = "同镜头无实况配置";
                try {
                    Object row = lookup.invoke(null, "photo_mode", b.unit);
                    Object peer = row == null ? null : adapter.get(row);
                    if (peer == null || peer == p.thisObject || !Boolean.TRUE.equals(has.invoke(peer, LIVE))
                            || info.invoke(peer, LIVE) == null || !(list.invoke(peer, p.args[0]) instanceof Set<?> source)) return;
                    Set<?> result = supplement(current, source);
                    if (result == current) return;
                    XposedHelpers.setAdditionalInstanceField(p.thisObject, PEER, peer);
                    XposedHelpers.setAdditionalInstanceField(b.owner, OWNER, Boolean.TRUE);
                    host = new WeakReference<>(b.activity);
                    p.setResult(result);
                    state = b.unit + " 已补入实况配置";
                } catch (Throwable e) {
                    Log.optional("GT8Live", "photo presenter", e);
                }
            }
        });
        XC_MethodHook metadata = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws ReflectiveOperationException {
                if (!LIVE.equals(p.args[0]) || p.hasThrowable() || !enabled()
                        || (BUILD.get() == null && !MasterM1Hook.masterEntered())) return;
                boolean query = p.method.equals(has);
                if (query ? Boolean.TRUE.equals(p.getResult()) : p.getResult() != null) return;
                Object peer = XposedHelpers.getAdditionalInstanceField(p.thisObject, PEER);
                if (peer == null || peer == p.thisObject) return;
                Object value = (query ? has : info).invoke(peer, LIVE);
                if (query ? Boolean.TRUE.equals(value) : value != null) p.setResult(value);
            }
        };
        XposedBridge.hookMethod(has, metadata);
        XposedBridge.hookMethod(info, metadata);
        // Share support only inside the Master presenter's native format
        // reconciliation or the JPEG session's own size/buffer selectors.
        XC_MethodHook scope = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (SUPPORT_SCOPE.get() != null) p.setObjectExtra(PARENT, Boolean.TRUE);
                SUPPORT_SCOPE.remove();
                if (!enabled()) return;
                if (presenter.isInstance(p.thisObject)) {
                    if (host.get() != null && "professional".equals(XposedHelpers.callMethod(p.thisObject, "getCurrentModeName")))
                        SUPPORT_SCOPE.set(Boolean.TRUE);
                } else if (Boolean.TRUE.equals(XposedHelpers.getAdditionalInstanceField(p.thisObject, OWNER))
                        && jpeg(raw, p.thisObject, false)) SUPPORT_SCOPE.set(Boolean.TRUE);
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.getObjectExtra(PARENT) != null) SUPPORT_SCOPE.set(Boolean.TRUE);
                else SUPPORT_SCOPE.remove();
            }
        };
        XposedBridge.hookMethod(master.getDeclaredMethod("O2"), scope);
        XposedBridge.hookMethod(master.getDeclaredMethod("d7", int.class), scope);
        XposedBridge.hookMethod(resume, scope);
        XposedBridge.hookMethod(change, scope);
        // sh.w1.a and sh.e4$b.b call z2 with the number of open capture
        // handles after adding/removing one. A zero closes only its own ring.
        XposedBridge.hookMethod(recording, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                Object source = p.thisObject;
                Activity activity = host.get();
                int count = (int) p.args[0];
                if (activity == null || !recordingEvent(count, enabled(), MasterM1Hook.masterEntered(),
                        count > 0 ? XposedHelpers.callMethod(source, "getCurrentModeName") : null)) return;
                activity.runOnUiThread(() -> {
                    try {
                        Gt8LiveShutter.update(activity, source, count);
                    } catch (Throwable e) {
                        Log.optional("GT8Live", "ring", e);
                    }
                });
            }
        });
        Class<?> config = loader.loadClass("com.oplus.camera.configure.CameraConfig");
        XposedBridge.hookMethod(config.getDeclaredMethod("d", String.class, boolean.class, boolean.class),
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        if (SUPPORT.equals(p.args[0]) && !p.hasThrowable() && SUPPORT_SCOPE.get() != null)
                            p.setResult(true);
                    }
                });
        observeRequest(loader);
        Log.optionalGuard("GT8Live", "live icon", () -> installIcon(loader, resume, change));
        ready = true;
    }

    // 7.006.424 ar.i.g0 skips both icon arrays for an already visible option.
    // High Pixel and Master can share that option across a mode change.
    private static void installIcon(ClassLoader loader, Method resume, Method change)
            throws ReflectiveOperationException {
        Class<?> option = loader.loadClass("ar.i");
        Method show = option.getDeclaredMethod("g0");
        Method refresh = option.getDeclaredMethod("k0");
        Method normal = option.getDeclaredMethod("i0");
        Method high = option.getDeclaredMethod("j0");
        Method key = option.getDeclaredMethod("s");
        Method view = option.getDeclaredMethod("k");
        Field model = option.getDeclaredField("j");
        Method icons = model.getType().getDeclaredMethod("getIconsId");
        model.setAccessible(true);
        for (Method method : new Method[]{key, normal, high, refresh, view, icons}) method.setAccessible(true);
        Runnable reconcile = () -> {
            Object item = liveOption.get();
            Activity activity = host.get();
            boolean master = MasterM1Hook.masterEntered();
            boolean highPixel = "highPixel".equals(LiveMode.currentMode());
            if (item == null || activity == null || master == highPixel || !enabled()) return;
            try {
                Object data = model.get(item);
                if (data == null || !(view.invoke(item) instanceof android.view.View button)
                        || !button.isAttachedToWindow() || button.getRootView() != activity.getWindow().getDecorView())
                    return;
                int standard = activity.getResources().getIdentifier("live_photo_icons", "array",
                        activity.getPackageName());
                int fourK = activity.getResources().getIdentifier("live_photo_icons_4k", "array",
                        activity.getPackageName());
                if (!staleIcon(master, highPixel, (String) key.invoke(item),
                        (int) icons.invoke(data), standard, fourK)) return;
                // Match g0's resource selection in both directions. Each setter
                // restores the drawable AND its matching Lottie animation.
                (master ? normal : high).invoke(item);
                XposedBridge.invokeOriginalMethod(refresh, item, new Object[0]);
                Log.i("GT8Live", master ? "restored standard live icon" : "restored High Pixel live icon");
            } catch (Throwable failure) {
                Log.optional("GT8Live", "live icon refresh", failure);
            }
        };
        XC_MethodHook reconcileAfter = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws IllegalAccessException,
                    java.lang.reflect.InvocationTargetException {
                if (p.hasThrowable()) return;
                if (option.isInstance(p.thisObject)) {
                    if (!KEY.equals(key.invoke(p.thisObject))) return;
                    liveOption = new WeakReference<>(p.thisObject);
                }
                Activity activity = host.get();
                if (activity != null && !activity.isDestroyed())
                    activity.getWindow().getDecorView().post(reconcile);
            }
        };
        XposedBridge.hookMethod(show, reconcileAfter);
        XposedBridge.hookMethod(refresh, reconcileAfter);
        XposedBridge.hookMethod(resume, reconcileAfter);
        XposedBridge.hookMethod(change, reconcileAfter);
    }

    private static void observeRequest(ClassLoader loader) throws ReflectiveOperationException {
        String sdk = "com.oplus.ocs.camera.";
        Method create = loader.loadClass(sdk + "producer.mode.ProfessionalMode").getDeclaredMethod(
                "createRequestTag", String.class, Object.class, Handler.class, String.class,
                loader.loadClass(sdk + "metadata.parameter.PreviewParameter$Builder"),
                loader.loadClass(sdk + "ProducerConsumerInterfaceContract$ConsumerInterface"));
        Field live = create.getReturnType().getDeclaredField("mbIsLivePhotoOn");
        live.setAccessible(true);
        XposedBridge.hookMethod(create, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) throws IllegalAccessException {
                if (!"before_take_picture".equals(p.args[3]) || p.hasThrowable() || p.getResult() == null
                        || !MasterM1Hook.masterEntered() || !enabled()) return;
                decision = live.getBoolean(p.getResult()) ? " · APS 已请求实况" : " · APS 普通拍照";
            }
        });
    }
}
