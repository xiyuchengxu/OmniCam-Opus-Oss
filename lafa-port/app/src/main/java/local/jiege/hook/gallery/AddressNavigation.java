package local.jiege.hook.gallery;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import local.jiege.hook.common.Log;

/**
 * Gallery photo details: tapping the address (tv_address) puts the photo's position on a map.
 *
 * The details card is bound with the photo's details object, which carries the address text and,
 * for a photo with coordinates, the position as a two-double array; both are read back from the
 * card when the address is tapped, so a card rebound to another photo opens that photo's place.
 * Each map app gets its own marker link with coordinates declared WGS-84 (as EXIF stores them; the
 * apps convert to their own datum), never a search. The gallery cannot see which map apps are
 * installed (package visibility), so all links go to the system chooser, which drops the missing
 * apps and opens a single remaining one directly. A photo without coordinates opens nothing.
 *
 * The bind method and the details class are obfuscated in most builds, so the card's own
 * setPhotoDetails is hooked instead (a stable name on the card base class) and every field is read
 * structurally: the address view by its resource id, the position as the first two-element double
 * array found in the details object or in the object it holds.
 */
public final class AddressNavigation {
    private static final String TAG = "AddressNavigation";

    /** Intent.EXTRA_AUTO_LAUNCH_SINGLE_CHOICE (hidden in the SDK). */
    private static final String AUTO_LAUNCH_SINGLE_CHOICE = "android.intent.extra.AUTO_LAUNCH_SINGLE_CHOICE";

    private static final String DETAILS_CARD_BASE =
        "com.oplus.gallery.photo_page.ui.section.details.widget.PhotoDetailsBaseCardView";
    private static final String DETAILS_CARD =
        "com.oplus.gallery.photo_page.ui.section.details.widget.PhotoDetailsTimeCardView";
    /** The address line of the details card. */
    private static final String ADDRESS_ID = "tv_address";
    private static final String BIND = "setPhotoDetails";
    private static final String DETAILS = "getPhotoDetails";

    private AddressNavigation() {}

    public static void installGallery(ClassLoader classLoader) {
        Class<?> card;
        Class<?> base;
        try {
            card = XposedHelpers.findClass(DETAILS_CARD, classLoader);
            base = XposedHelpers.findClass(DETAILS_CARD_BASE, classLoader);
        } catch (Throwable missing) {
            Log.e(TAG, "details card unavailable", missing);
            return;
        }
        int hooked = 0;
        for (Method method : base.getDeclaredMethods()) {
            if (!BIND.equals(method.getName()) || method.getParameterTypes().length != 1) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || !card.isInstance(param.thisObject)) return;
                    TextView address = address((android.view.View) param.thisObject);
                    if (address == null) return;
                    // This card is rebound when the user swipes to another photo, so the clicked
                    // photo's position is read from the card at click time.
                    Object holder = param.thisObject;
                    address.setOnClickListener(view -> open((TextView) view, holder));
                    double[] position = location(holder, address.getText().toString());
                    address.setClickable(position != null);
                    Log.i(TAG, "address bound, coordinates " + (position == null ? "none" : "yes"));
                }
            });
            hooked++;
        }
        if (hooked == 0) {
            Log.e(TAG, "no " + BIND + " on " + base.getName(), new IllegalStateException("address opens no map"));
            return;
        }
        Log.i(TAG, "details card bound, " + hooked + " method(s)");
    }

    private static TextView address(android.view.View card) {
        Context context = card.getContext();
        if (context == null) return null;
        int id = context.getResources().getIdentifier(ADDRESS_ID, "id", context.getPackageName());
        if (id == 0) return null;
        android.view.View view = card.findViewById(id);
        return view instanceof TextView ? (TextView) view : null;
    }

    private static void open(TextView view, Object card) {
        String address = view.getText().toString();
        Context context = view.getContext();
        double[] location = location(card, address);
        if (location == null) {
            Log.i(TAG, "no coordinates for the selected photo");
            return;
        }
        List<Intent> maps = mapIntents(location[0], location[1], address);
        Intent intent = Intent.createChooser(maps.remove(0), "打开地图")
            .putExtra(Intent.EXTRA_INITIAL_INTENTS, maps.toArray(new Intent[0]))
            .putExtra(AUTO_LAUNCH_SINGLE_CHOICE, true);
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException error) {
            Log.e(TAG, "map app did not open", error);
        }
    }

    /**
     * The position of the photo the card shows. The details carry one bean per photo; the bean that
     * holds the address text is the one the card prints, so its position array is preferred, and any
     * other valid position found in the details is the fallback.
     */
    private static double[] location(Object card, String address) {
        Object details;
        try {
            details = XposedHelpers.callMethod(card, DETAILS);
        } catch (Throwable error) {
            return null;
        }
        if (details == null) return null;
        double[] fallback = null;
        for (Field field : details.getClass().getFields()) {
            Object bean;
            try {
                bean = field.get(details);
            } catch (Throwable error) {
                continue;
            }
            if (bean == null || bean.getClass().getName().startsWith("java.") || bean.getClass().isArray()) continue;
            if (!bean.getClass().getName().startsWith("com.oplus.")) continue;
            double[] found = position(bean);
            if (found == null) continue;
            if (address != null && !address.isEmpty() && prints(bean, address)) return found;
            if (fallback == null) fallback = found;
        }
        return fallback;
    }

    /** The first coordinate pair among the bean's fields. */
    private static double[] position(Object bean) {
        for (Field field : bean.getClass().getFields()) {
            Object value;
            try {
                value = field.get(bean);
            } catch (Throwable error) {
                continue;
            }
            if (!(value instanceof double[]) || ((double[]) value).length < 2) continue;
            double[] pair = (double[]) value;
            if (Math.abs(pair[0]) <= 90 && Math.abs(pair[1]) <= 180 && (pair[0] != 0 || pair[1] != 0)) return pair;
        }
        return null;
    }

    /** Whether the bean carries the text the card shows, i.e. it is this photo's bean. */
    private static boolean prints(Object bean, String address) {
        for (Field field : bean.getClass().getFields()) {
            if (field.getType() != String.class) continue;
            try {
                if (address.equals(field.get(bean))) return true;
            } catch (Throwable error) {
                continue;
            }
        }
        return false;
    }

    /** Marker links for the map apps, coordinates in WGS-84. */
    private static List<Intent> mapIntents(double latitude, double longitude, String title) {
        String lat = String.format(Locale.ROOT, "%.7f", latitude);
        String lon = String.format(Locale.ROOT, "%.7f", longitude);
        String name = Uri.encode(title);
        String[][] apps = {
            {"com.autonavi.minimap", "androidamap://viewMap?sourceApplication=OmniCam&poiname=" + name + "&lat=" + lat + "&lon=" + lon + "&dev=1"},
            {"com.baidu.BaiduMap", "baidumap://map/marker?location=" + lat + "," + lon + "&title=" + name + "&content=" + name + "&coord_type=wgs84&src=local.jiege.camera"},
            {"com.tencent.map", "qqmap://map/marker?marker=coord:" + lat + "," + lon + ";title:" + name + "&coord_type=1&referer=OmniCam"},
        };
        List<Intent> intents = new ArrayList<>();
        for (String[] app : apps) {
            intents.add(new Intent(Intent.ACTION_VIEW, Uri.parse(app[1])).setPackage(app[0]));
        }
        return intents;
    }
}