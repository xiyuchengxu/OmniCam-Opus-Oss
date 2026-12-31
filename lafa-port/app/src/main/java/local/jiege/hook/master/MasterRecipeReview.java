package local.jiege.hook.master;

import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.preset.Recipe;
import local.jiege.preset.RecipeOcr;

/** No camera preferences are touched until the user proceeds to the stock dialog. */
final class MasterRecipeReview {
    private static final int WHITE = 0xfff6f6f6;
    private static final int HINT = 0xffbfc0c4;
    private static final int AMBER = 0xffffb569;
    private final Activity activity;
    private final float density;

    MasterRecipeReview(Activity activity) {
        this.activity = activity;
        density = activity.getResources().getDisplayMetrics().density;
    }

    void show(RecipeOcr.Result result, Runnable next) {
        // Use the host's COUI dialog, including its window insets, button order and animation.
        Object shown;
        try {
            Class<?> type = XposedHelpers.findClass("com.coui.appcompat.dialog.a", activity.getClassLoader());
            int style = activity.getResources().getIdentifier("COUIAlertDialog.BottomWarning.Camera",
                    "style", activity.getPackageName());
            Object builder = style != 0 ? XposedHelpers.newInstance(type, activity, style)
                    : XposedHelpers.newInstance(type, activity);
            ScrollView view = new ScrollView(activity);
            LinearLayout params = column();
            params.setPadding(dp(17), 0, dp(17), 0);
            fill(params, result);
            view.addView(params);
            XposedHelpers.callMethod(builder, "setTitle", "核对大师参数");
            XposedHelpers.callMethod(builder, "setView", view);
            XposedHelpers.callMethod(builder, "setNegativeButton", "取消",
                    (DialogInterface.OnClickListener) (dialog, which) -> dialog.dismiss());
            XposedHelpers.callMethod(builder, "setPositiveButton", "下一步",
                    (DialogInterface.OnClickListener) (dialog, which) -> next.run());
            // Match the animation level used by the camera's preset manager.
            try {
                Class<?> config = XposedHelpers.findClass("com.coui.appcompat.uiutil.j", activity.getClassLoader());
                XposedHelpers.callMethod(builder, "f", true, XposedHelpers.getStaticObjectField(config, "a"));
            } catch (Throwable ignored) { /* COUI defaults on other versions */ }
            shown = XposedHelpers.callMethod(builder, "show");
        } catch (Throwable incompatible) {
            XposedBridge.log("OmniImport COUI fallback " + incompatible.getClass().getSimpleName());
            fallback(result, next);
            return;
        }
        if (shown instanceof Dialog dialog) stylePanel(dialog);
    }

    private void stylePanel(Dialog dialog) {
        // Camera's dark bottom sheet can lose its clipping when a custom panel is supplied.
        int root = activity.getResources().getIdentifier("rootView", "id", activity.getPackageName());
        View panel = root == 0 ? null : dialog.findViewById(root);
        if (panel != null && panel.getParent() instanceof View parent) {
            // The parent draws a second surface behind the dialog, including its side insets.
            parent.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline outline) {
                    outline.setRoundRect(panel.getLeft(), panel.getTop(), panel.getRight(), panel.getBottom(), dp(28));
                }
            });
            parent.setClipToOutline(true);
            panel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> parent.invalidateOutline());
        }
        if (dialog.findViewById(android.R.id.button1) instanceof TextView positive)
            positive.setTextColor(AMBER);
    }

    private void fallback(RecipeOcr.Result result, Runnable next) {
        Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar);
        ScrollView sheet = new ScrollView(activity);
        sheet.setBackground(round(0xff242426, 24));
        LinearLayout content = column();
        content.setPadding(dp(17), dp(21), dp(17), dp(18));
        sheet.addView(content);
        content.addView(text("核对大师参数", 20, WHITE, true));
        fill(content, result);
        LinearLayout actions = new LinearLayout(activity);
        actions.addView(button("取消", false, dialog::dismiss), weight());
        actions.addView(button("下一步", true, () -> {
            dialog.dismiss();
            next.run();
        }), weight());
        content.addView(actions);
        dialog.setContentView(sheet);
        dialog.setCanceledOnTouchOutside(true);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setDimAmount(.55f);
            int available = activity.getWindowManager().getCurrentWindowMetrics().getBounds().width();
            window.setLayout(Math.min(available - dp(24), dp(400)), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    private void fill(LinearLayout content, RecipeOcr.Result result) {
        for (int row = 0; row < 3; row++) {
            LinearLayout strip = new LinearLayout(activity);
            strip.setPadding(0, dp(row == 0 ? 15 : 6), 0, 0);
            content.addView(strip);
            for (int col = 0; col < 3; col++) {
                int index = 3 * row + col;
                boolean uncertain = index == 3 && result.reviewTone;
                LinearLayout cell = column();
                cell.setBackground(round(uncertain ? 0xff493728 : 0xff323235, 13));
                cell.setPadding(dp(3), dp(9), dp(3), dp(9));
                cell.addView(text(Recipe.LABELS[index], 13, uncertain ? AMBER : HINT, false));
                String value = result.values[index];
                if (index == 1) value += "%";
                else if (index >= 3 && index <= 7 && !value.startsWith("-") && !value.equals("0"))
                    value = "+" + value;
                cell.addView(text(value, 18, uncertain ? AMBER : WHITE, true));
                strip.addView(cell, weight());
            }
        }
        TextView note = text(result.reviewTone
                ? "影调根据参数顺序推断，请核对高亮项。"
                : "下一步将在相机中检查并命名预设。", 13, HINT, false);
        note.setPadding(dp(5), dp(13), dp(5), dp(15));
        content.addView(note);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout.LayoutParams weight() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        return lp;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView v = new TextView(activity);
        v.setGravity(Gravity.CENTER);
        v.setTextSize(size);
        v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setText(value);
        return v;
    }

    private Button button(String title, boolean positive, Runnable action) {
        Button b = new Button(activity);
        b.setText(title);
        b.setTextSize(16);
        b.setTextColor(positive ? Color.BLACK : WHITE);
        b.setMinHeight(dp(48));
        b.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x30000000),
                round(positive ? AMBER : 0xff3c3c40, 30), null));
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private int dp(int n) { return Math.round(n * density); }
}
