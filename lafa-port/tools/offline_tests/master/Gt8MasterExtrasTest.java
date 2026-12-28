package local.jiege.hook.master;

import java.lang.reflect.InvocationTargetException;
import java.util.LinkedList;
import java.util.List;

/** JVM checks using the verified SDK field types and the 7.006.424 preset builder contract. */
public final class Gt8MasterExtrasTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static final class Tag {
        String mCaptureMode = "professional_mode";
        String mFilterType = "portra400_master.bin";
        float mfFilterHighlightThresh = -1f;
        float mfFilterShadowThresh = -1f;
        float mfFilterHighlightOpacity = 0.2f;
        float mbFilterGainAmount = 0.36f;
    }

    private static final class Item {
        String a, e, d;
        int f;
        Item(String key, String type, int index) {
            a = key;
            e = type;
            f = index;
            d = "label_" + index;
        }
    }

    private static final class Source {
        List<String> ids = List.of("standard", "clear", "portra400_master.bin");
        List<Integer> names = List.of(1, 2, 3);
        List<String> e() { return ids; }
        List<Integer> d() { return names; }
    }

    private static final class Manager {
        final LinkedList<Item> c = new LinkedList<>();
        boolean fail, missingLabel, concurrent;
        int calls;
        void a(List<String> ids, LinkedList<Item> out) {
            calls++;
            for (int i = 0; i < ids.size(); i++) {
                out.add(new Item(i == 0 ? "" : ids.get(i), ids.get(i), i));
                if (fail) throw new IllegalStateException("filter resources unavailable");
            }
            if (missingLabel) out.getLast().d = "";
            if (concurrent) c.addFirst(new Item("custom_2", "standard", 0));
        }
    }

    private static void portra() throws Exception {
        Gt8MasterExtras.Portra p = new Gt8MasterExtras.Portra(Tag.class);
        p.apply(null);
        for (String mode : List.of("gr_mode", "xpan_mode", "photo_mode", "retro_camera_mode", "high_pixel_mode")) {
            Tag t = new Tag();
            t.mCaptureMode = mode;
            p.apply(t);
            check(t.mfFilterHighlightThresh == -1 && t.mfFilterShadowThresh == -1, mode);
        }
        for (String filter : List.of("portra400.bin", "800t_master.bin", "portra400_master_copy.bin", "")) {
            Tag t = new Tag();
            t.mFilterType = filter;
            p.apply(t);
            check(t.mfFilterHighlightThresh == -1 && t.mfFilterShadowThresh == -1, filter);
        }
        Tag t = new Tag();
        t.mfFilterShadowThresh = 0.5f;
        p.apply(t);
        check(t.mfFilterHighlightThresh == -1 && t.mfFilterShadowThresh == 0.5f, "custom thresholds");
        t.mfFilterShadowThresh = -1;
        p.apply(t);
        check(t.mfFilterHighlightThresh == 1 && t.mfFilterShadowThresh == 0.2f, "Portra thresholds");
        check(t.mfFilterHighlightOpacity == 0.2f && t.mbFilterGainAmount == 0.36f
                && "portra400_master.bin".equals(t.mFilterType), "original grain, opacity and filter");
    }

    private static void presets() throws Exception {
        Gt8MasterExtras.Presets p = new Gt8MasterExtras.Presets(Manager.class, Source.class, Item.class);
        Manager m = new Manager();
        Source s = new Source();
        check(p.repair(m, s) == 0, "uninitialized");
        Item custom = new Item("custom_1", "clear", 1);
        Item standard = new Item("", "standard", 0);
        Item clear = new Item("clear", "clear", 1);
        m.c.addAll(List.of(custom, standard, clear));
        check(p.repair(m, s) == 1 && m.c.size() == 4, "append missing tail");
        check(m.c.get(0) == custom && m.c.get(1) == standard && m.c.get(2) == clear
                && m.c.getLast().a.equals("portra400_master.bin") && m.c.getLast().f == 2,
                "preserve custom presets, positions and edited built-ins");
        check(p.repair(m, s) == 0 && m.calls == 1, "healthy list");
        m.c.removeLast();
        clear.e = "changed";
        check(p.repair(m, s) == 0, "different order");
        clear.e = "clear";
        s.ids = List.of("standard", "clear", "clear");
        check(p.repair(m, s) == 0, "duplicate IDs");
        s = new Source();
        s.names = List.of(1, 2);
        check(p.repair(m, s) == 0, "missing resources");
        s = new Source();
        m.missingLabel = true;
        check(p.repair(m, s) == 0 && m.c.size() == 3, "missing generated name");
        m.missingLabel = false;
        m.fail = true;
        try {
            p.repair(m, s);
            throw new AssertionError("expected builder exception");
        } catch (InvocationTargetException expected) {
            check(m.c.equals(List.of(custom, standard, clear)), "builder failure corrupted original list");
        }
        m.fail = false;
        m.concurrent = true;
        check(p.repair(m, s) == 0 && m.c.getLast() == clear && m.c.size() == 4, "changed during build");
    }

    public static void main(String[] args) throws Exception {
        portra();
        presets();
        System.out.println("PASS GT8 Portra request isolation and non-destructive preset list repair");
    }
}
