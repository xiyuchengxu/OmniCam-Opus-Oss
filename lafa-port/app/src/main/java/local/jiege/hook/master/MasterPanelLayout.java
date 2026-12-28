package local.jiege.hook.master;

import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.RelativeLayout;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import local.jiege.hook.common.Log;

/** Layout of the 7.006.424 legacy Master effect menu. Never alter the camera's capture controls. */
final class MasterPanelLayout implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private static final String TAG = "GT8MasterPanel";
    private static WeakReference<MasterPanelLayout> current = new WeakReference<>(null);
    private static volatile String last = "未展开";

    private final RelativeLayout panel;
    private final View row, scale, anchor, shutter, thumbnail;
    private final int gap;
    private final int[] location = new int[2];
    private final GradientDrawable rowFill, scaleFill;
    private ViewTreeObserver observer;
    private ViewGroup.LayoutParams previous, resized;
    private int shift, placedTop, lastScale = -1;
    private boolean shown;

    static String status() { return last; }

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        // H2 creates the panel or resets its LayoutParams when reusing a cached instance.
        Class<?> presenter = loader.loadClass("nf.q");
        Class<?> legacy = loader.loadClass("qf.v0");
        Field menu = presenter.getDeclaredField("l");
        Field root = legacy.getSuperclass().getDeclaredField("e");
        Method open = presenter.getDeclaredMethod("H2");
        if (menu.getType() != legacy.getSuperclass() || root.getType() != View.class
                || open.getReturnType() != void.class) throw new NoSuchMethodException("Master effect panel");
        menu.setAccessible(true);
        root.setAccessible(true);
        XposedBridge.hookMethod(open, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !MasterM1Hook.masterEntered() || !MasterM1Hook.active()) return;
                try {
                    Object active = menu.get(p.thisObject);
                    if (!legacy.isInstance(active)) return; // GR, V2 style and video have independent layouts.
                    if (!(root.get(active) instanceof RelativeLayout panel)
                            || lookup(panel, "master_effect_menu_layout") != panel) return;
                    MasterPanelLayout prior = current.get();
                    if (prior != null) prior.stop();
                    MasterPanelLayout binding = new MasterPanelLayout(panel);
                    current = new WeakReference<>(binding);
                    panel.addOnAttachStateChangeListener(binding);
                    if (panel.isAttachedToWindow()) binding.onViewAttachedToWindow(panel);
                } catch (Throwable t) {
                    last = "布局不匹配，保留原厂界面";
                    Log.optional(TAG, "bind effect panel", t);
                }
            }
        });
    }

    private static View lookup(View root, String name) {
        int id = root.getResources().getIdentifier(name, "id", "com.oplus.camera");
        View found = id == 0 ? null : root.findViewById(id);
        if (found == null) throw new IllegalStateException(name);
        return found;
    }

    private MasterPanelLayout(RelativeLayout menu) {
        panel = menu;
        row = lookup(menu, "master_effect_recycler");
        scale = lookup(menu, "master_effect_menu_seekbar");
        anchor = lookup(menu, "stub_master_effect_custom_menu");
        if (row.getParent() != menu || scale.getParent() != menu || anchor.getParent() != menu
                || !(menu.getParent() instanceof View parent)
                || !scale.getClass().getName().equals("com.oplus.camera.coui.seekbar.HSScaleBar")) {
            throw new IllegalStateException("legacy effect menu structure");
        }
        View controls = lookup(parent, "control_panel_button_layout");
        shutter = lookup(controls, "shutter_button");
        thumbnail = lookup(controls, "thumbnail");
        gap = Math.round(5 * menu.getResources().getDisplayMetrics().density);
        rowFill = fill();
        scaleFill = fill();
    }

    private GradientDrawable fill() {
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(0xff151515);
        fill.setCornerRadius(gap * 3f);
        return fill;
    }

    // The zero-height anchor is bottom-aligned. The slider has layout_above=anchor.
    // Without the extra space RelativeLayout measures an 80dp HSScaleBar at just 48dp,
    // clipping both the 49..61dp ruler and most of the 43..67dp centre mark.
    static int requiredHeight(int original, int footer, int margin, int requested) {
        if (original == ViewGroup.LayoutParams.MATCH_PARENT || footer <= 0 || requested <= 0) return original;
        return Math.max(original, footer + Math.max(0, margin) + requested);
    }

    private void resize() {
        if (!(panel.getLayoutParams() instanceof RelativeLayout.LayoutParams lp)
                || !(anchor.getLayoutParams() instanceof RelativeLayout.LayoutParams foot)
                || !(scale.getLayoutParams() instanceof RelativeLayout.LayoutParams bar)
                || bar.getRule(RelativeLayout.ABOVE) != anchor.getId()
                || foot.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) == 0) return;
        int height = requiredHeight(lp.height, foot.bottomMargin + Math.max(0, foot.height),
                bar.bottomMargin, bar.height);
        if (height == lp.height) return;
        RelativeLayout.LayoutParams next = new RelativeLayout.LayoutParams(lp);
        next.height = height;
        if (lp != resized) previous = lp;
        resized = next;
        panel.setLayoutParams(next);
    }

    // Compute in window coordinates so parent translations (including the shutter animation)
    // count. Remove our last offset first, otherwise opening the same panel can drift upward.
    static int offset(int naturalTop, int height, int controlTop, int gap, int ceiling) {
        if (controlTop == Integer.MAX_VALUE || height <= 0 || controlTop <= ceiling) return 0;
        return Math.min(0, Math.max(ceiling - naturalTop, controlTop - gap - naturalTop - height));
    }

    private int top(View v) {
        v.getLocationInWindow(location);
        return location[1];
    }

    private int buttonTop(View button) {
        return button.isShown() && button.getHeight() > 0 ? top(button) : Integer.MAX_VALUE;
    }

    @Override public boolean onPreDraw() {
        try {
            if (!MasterM1Hook.masterEntered() || !(panel.getParent() instanceof View parent)) {
                stop();
            } else if (panel.getVisibility() != View.VISIBLE) {
                if (shown) stop();
            } else {
                shown = true;
                // A later camera relayout (e.g. aspect change) can replace the original
                // params. Request another measure without ever vetoing a camera frame.
                resize();
                if (row.getBackground() == null) row.setBackground(rowFill);
                if (scale.getBackground() == null) scale.setBackground(scaleFill);
                if (panel.getTop() != placedTop) shift = 0; // native relayout
                int controlTop = Math.min(buttonTop(shutter), buttonTop(thumbnail));
                int delta = offset(top(panel) - shift, panel.getHeight(), controlTop, gap, top(parent));
                if (shift != delta) panel.offsetTopAndBottom(delta - shift);
                int height = scale.getVisibility() == View.VISIBLE ? scale.getHeight() : 0;
                if (shift != delta || lastScale != height) {
                    last = "上移 " + (-delta) + " px · " + (height == 0 ? "刻度收起"
                            : "刻度 " + height + "/" + scale.getLayoutParams().height + " px");
                    lastScale = height;
                }
                shift = delta;
                placedTop = panel.getTop();
            }
        } catch (Throwable error) {
            stop();
            last = "布局更新失败";
            Log.optional(TAG, "layout", error);
        }
        return true;
    }

    @Override public void onViewAttachedToWindow(View v) {
        observer = v.getViewTreeObserver();
        observer.addOnPreDrawListener(this);
        resize();
    }

    @Override public void onViewDetachedFromWindow(View v) { stop(); }

    private void stop() {
        if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
        observer = null;
        panel.removeOnAttachStateChangeListener(this);
        if (current.get() == this) current.clear();
        if (shift != 0 && panel.getTop() == placedTop) panel.offsetTopAndBottom(-shift);
        shift = 0;
        if (panel.getLayoutParams() == resized && previous != null) panel.setLayoutParams(previous);
        if (row.getBackground() == rowFill) row.setBackground(null);
        if (scale.getBackground() == scaleFill) scale.setBackground(null);
    }
}
