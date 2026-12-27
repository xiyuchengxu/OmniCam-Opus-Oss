package local.jiege.hook.wide;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/** Extends the rear Photo mode's existing lens buttons using its native zoom lists. */
final class PhotoFocalLengths {
    static final float WIDE_FULL = 0.875f;
    private static final float WIDE_DOUBLE = 1.75f;
    private static final float TELE_FULL = 2.7f;
    private static final float TELE_LONG = 5.4f;
    private static final String PHOTO = "common";
    private static final String POP = "retroCamera";
    private static final String TAG = "PhotoFocalLengths";
    private static final String LABEL_18 = "1.8";
    private static final String ZOOM_TEXT = "bm.h";
    private static final String ZOOM_UNIT = "wr.l0";
    private static final String ZOOM_BAR = "com.oplus.camera.feature.zoom.view.ZoomSeekBar";
    private static final ThreadLocal<Boolean> PHOTO_WHEEL = new ThreadLocal<>();

    private static boolean installed;

    static boolean isPhotoMode(String mode) {
        return PHOTO.equals(mode) || POP.equals(mode);
    }

    private PhotoFocalLengths() {}

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> presenter = XposedHelpers.findClass("com.oplus.camera.feature.zoom.ui.d2", loader);
        Class<?> config = XposedHelpers.findClass("jb.c", loader);
        Class<?> view = XposedHelpers.findClass("com.oplus.camera.feature.zoom.view.ZoomSeekBar", loader);
        Class<?> focal = XposedHelpers.findClass("yl.g", loader);
        Constructor<?> entry = focal.getDeclaredConstructor(String.class, String.class);
        entry.setAccessible(true);
        Method addClick = presenter.getDeclaredMethod("i", float.class);
        Method updateWheel = presenter.getDeclaredMethod("F", config, boolean.class);
        Method setPoints = view.getDeclaredMethod("Vc", float.class, focal, float.class, float.class,
            ArrayList.class, ArrayList.class, ArrayList.class, int.class, boolean.class, boolean.class,
            boolean.class, boolean.class, boolean.class, boolean.class, ArrayList.class, boolean.class,
            boolean.class, float.class, ArrayList.class, String.class);
        Method labels = XposedHelpers.findClass("bm.f", loader).getDeclaredMethod(
            "l", boolean.class, boolean.class, boolean.class, String.class);

        XposedBridge.hookMethod(addClick, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!handles(param.thisObject)) return;
                float ratio = (Float) param.args[0];
                if (Wide21Stop.wideOn()) {
                    if (ratio == 1f) param.args[0] = WIDE_FULL;
                    if (ratio == 2f) param.args[0] = WIDE_DOUBLE;
                }
                if (Wide21Stop.teleOn()) {
                    if (ratio == 3f) param.args[0] = TELE_FULL;
                    if (ratio == 6f) param.args[0] = TELE_LONG;
                    if (ratio == 10f) param.setResult(null);
                }
            }
        });

        XposedBridge.hookMethod(updateWheel, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                param.setObjectExtra("photoWheel", PHOTO_WHEEL.get());
                PHOTO_WHEEL.set(handles(param.thisObject));
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                PHOTO_WHEEL.set((Boolean) param.getObjectExtra("photoWheel"));
            }
        });

        XposedBridge.hookMethod(setPoints, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                if (!Boolean.TRUE.equals(PHOTO_WHEEL.get()) || !isPhotoMode((String) param.args[19])) return;

                // Vc groups these focal-length entries between the lens buttons in its click list.
                List<?> stock = (List<?>) param.args[6];
                List<Object> cycle = new ArrayList<>();
                if (Wide21Stop.wideOn()) cycle.add(entry.newInstance("1", "24"));
                for (Object stop : stock) {
                    if (Wide21Stop.wideOn() && XposedHelpers.getFloatField(stop, "a") == 1f) continue;
                    cycle.add(stop);
                }
                if (Wide21Stop.teleOn()) {
                    param.args[17] = TELE_LONG;
                    if (((Float) param.args[3]) < 12f) param.args[3] = 12f;
                    ensureStop(cycle, entry, "3", "72");
                    ensureStop(cycle, entry, "6", "144");
                    ensureStop(cycle, entry, "12", "289");
                }
                param.args[6] = cycle;

                // The view uses the full scale for animation and the separate click list for circles.
                @SuppressWarnings("unchecked")
                ArrayList<Float> scale = new ArrayList<>((List<Float>) param.args[4]);
                for (Object value : (List<?>) param.args[5]) {
                    if (!scale.contains(value)) scale.add((Float) value);
                }
                if (Wide21Stop.teleOn() && !scale.contains(12f)) scale.add(12f);
                scale.sort(Float::compare);
                param.args[4] = scale;
            }
        });

        XposedBridge.hookMethod(labels, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                if (!isPhotoMode((String) param.args[3])
                    || (!Wide21Stop.wideOn() && !Wide21Stop.teleOn())) return;
                if (!(param.getResult() instanceof List<?> stock)) return;
                List<Object> updated = new ArrayList<>(stock);
                boolean changed = false;
                if (Wide21Stop.wideOn() && !hasStop(updated, WIDE_DOUBLE)) {
                    updated.add(entry.newInstance("1.75", "42"));
                    changed = true;
                }
                if (Wide21Stop.teleOn() && !hasStop(updated, TELE_LONG)) {
                    updated.add(entry.newInstance("5.4", "130"));
                    changed = true;
                }
                if (!changed) return;
                updated.sort((left, right) -> Float.compare(
                    XposedHelpers.getFloatField(left, "a"), XposedHelpers.getFloatField(right, "a")));
                param.setResult(updated);
            }
        });
        installRangeHook(presenter);
        installRetroMaxZoom(loader);
        Log.guard(TAG, "double labels", () -> installDoubleLabels(loader));
        installed = true;
        PhotoStartZoom.install(loader);
    }

    private static boolean doubleActive(float ratio) {
        return Math.abs(ratio - WIDE_DOUBLE) <= 0.005f && Wide21Stop.wideOn();
    }

    private static String doubleLabel(String text) {
        if (text.contains("mm")) return text.replaceFirst("\\d+(\\.\\d+)?", "42");
        if (text.endsWith("\u00d7")) return LABEL_18 + "\u00d7";
        return LABEL_18;
    }

    private static boolean hasStop(List<?> stops, float ratio) {
        for (Object stop : stops) {
            if (Math.abs(XposedHelpers.getFloatField(stop, "a") - ratio) < 0.01f) return true;
        }
        return false;
    }

    private static void ensureStop(List<Object> stops, Constructor<?> entry,
        String ratio, String focal) throws ReflectiveOperationException {
        float value = Float.parseFloat(ratio);
        if (hasStop(stops, value)) return;
        int index = 0;
        while (index < stops.size()
            && XposedHelpers.getFloatField(stops.get(index), "a") < value) index++;
        stops.add(index, entry.newInstance(ratio, focal));
    }

    private static void installRangeHook(Class<?> presenter) {
        for (Method method : presenter.getDeclaredMethods()) {
            if (!"H".equals(method.getName()) || method.getParameterTypes().length != 6) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!handles(param.thisObject) || !Wide21Stop.teleOn()) return;
                    if (param.args[1] instanceof Float && ((Float) param.args[1]) < 12f) {
                        param.args[1] = 12f;
                    }
                }
            });
            break;
        }
        try {
            XposedHelpers.findAndHookMethod(presenter, "e0", float.class, float.class, float.class,
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!handles(param.thisObject) || !Wide21Stop.teleOn()) return;
                        if (param.args[2] instanceof Float && ((Float) param.args[2]) < 12f) {
                            param.args[2] = 12f;
                        }
                    }
                });
        } catch (Throwable ignored) {
        }
    }

    private static void installRetroMaxZoom(ClassLoader loader) {
        try {
            XposedHelpers.findAndHookMethod("com.oplus.camera.configure.CameraConfig", loader,
                "i", float.class, String.class, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (Wide21Stop.teleOn()
                            && "com.oplus.retro.camera.max.zoom.value".equals(param.args[1])) {
                            param.setResult(12f);
                        }
                    }
                });
        } catch (Throwable ignored) {
        }
    }

    /** The 42 mm photo stop stays ratio 1.75; only its displayed multiplier is rounded up to 1.8. */
    private static void installDoubleLabels(ClassLoader loader) {
        try {
            Class<?> format = XposedHelpers.findClass(ZOOM_TEXT, loader);
            for (Method method : format.getDeclaredMethods()) {
                Class<?>[] params = method.getParameterTypes();
                if ("a".equals(method.getName()) && params.length == 3 && params[0] == float.class
                    && params[1] == String.class && params[2] == boolean.class) {
                    XposedBridge.hookMethod(method, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            if (doubleActive((Float) param.args[0])) {
                                param.setResult(doubleLabel(String.valueOf(param.getResult())));
                            }
                        }
                    });
                } else if ("c".equals(method.getName()) && params.length == 1
                    && params[0] == float.class) {
                    XposedBridge.hookMethod(method, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            if (doubleActive((Float) param.args[0])) {
                                param.setResult(doubleLabel(String.valueOf(param.getResult())));
                            }
                        }
                    });
                }
            }
            Class<?> unit = XposedHelpers.findClass(ZOOM_UNIT, loader);
            XposedHelpers.findAndHookMethod(unit, "b", float.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!doubleActive((Float) param.args[0])) return;
                    String text = String.valueOf(param.getResult());
                    if (!text.contains("mm")) {
                        param.setResult(text.endsWith("\u00d7") ? LABEL_18 + "\u00d7" : LABEL_18);
                    }
                }
            });
            Class<?> bar = XposedHelpers.findClass(ZOOM_BAR, loader);
            for (Method method : bar.getDeclaredMethods()) {
                if (!"b6".equals(method.getName()) || method.getParameterTypes().length != 1
                    || method.getParameterTypes()[0] != float.class) continue;
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (doubleActive((Float) param.args[0])) {
                            param.setResult(doubleLabel(String.valueOf(param.getResult())));
                        }
                    }
                });
                break;
            }
            installDoubleDrawLabel(bar);
        } catch (Throwable error) {
            Log.e(TAG, "double labels unavailable", error);
        }
    }

    private static void installDoubleDrawLabel(Class<?> bar) {
        int hooked = 0;
        for (Method method : bar.getDeclaredMethods()) {
            String name = method.getName();
            if (!"W6".equals(name) && !"Z8".equals(name) && !"D8".equals(name)
                && !"ta".equals(name) && !"Ea".equals(name)
                && !"o7".equals(name) && !"D7".equals(name)) continue;
            boolean hasCanvas = false;
            for (Class<?> type : method.getParameterTypes()) {
                if ("android.graphics.Canvas".equals(type.getName())) hasCanvas = true;
            }
            if (!hasCanvas) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!Wide21Stop.wideOn()) return;
                    for (int i = 0; i < param.args.length; i++) {
                        if (!(param.args[i] instanceof String)) continue;
                        String text = (String) param.args[i];
                        if ("1.7".equals(text) || "1.75".equals(text)) {
                            param.args[i] = LABEL_18;
                        } else if ("1.7\u00d7".equals(text) || "1.75\u00d7".equals(text)) {
                            param.args[i] = LABEL_18 + "\u00d7";
                        }
                    }
                }
            });
            hooked++;
        }
        Log.i(TAG, "double draw label hooks=" + hooked);
    }

    static boolean handles(Object presenter) {
        if (!installed || (!Wide21Stop.wideOn() && !Wide21Stop.teleOn())) return false;
        Object model = XposedHelpers.getObjectField(presenter, "H0");
        return model != null && isPhotoMode((String) XposedHelpers.callMethod(model, "getCurrentModeName"))
            && Boolean.FALSE.equals(XposedHelpers.callMethod(model, "isFrontCamera"));
    }
}
