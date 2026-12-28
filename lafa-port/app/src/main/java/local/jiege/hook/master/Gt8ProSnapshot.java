package local.jiege.hook.master;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Opus ProParamsRecord adapted for the six 7.006.424 controls. The record contains no preference
 * names. A malformed or incomplete record can never address an unrelated camera setting.
 */
record Gt8ProSnapshot(int cameraId, List<Parameter> parameters) {
    static final List<String> NAMES = List.of(
            "pref_professional_whitebalance_key", "pref_professional_color_tone_key",
            "pref_professional_iso_key", "pref_professional_exposure_compensation_key",
            "pref_professional_exposure_time_key", "pref_professional_focus_mode_key");
    private static final String PREFIX = "pref_jiege_gt8_pro_v1_";

    // Each component may be absent. Restoring an absent component removes it, preserving Auto.
    record Parameter(String value, Boolean manual, Integer index) {
        Parameter {
            if (value != null && (value.length() > 64 || value.chars().anyMatch(
                    c -> Character.isISOControl(c) || c == '|'))) throw new IllegalArgumentException();
            if (index != null && (index < -1 || index > 65535)) throw new IllegalArgumentException();
        }
    }

    Gt8ProSnapshot {
        parameters = List.copyOf(parameters);
        if (cameraId < 0 || parameters.size() != NAMES.size()) throw new IllegalArgumentException();
    }

    static String preference(String preset) {
        // The native key for Standard is the empty string. Never fall back to a position.
        if (preset == null || preset.length() > 160 ||
                !preset.matches("[a-zA-Z0-9._+ -]*")) return null;
        return PREFIX + preset;
    }

    String encode() {
        StringBuilder text = new StringBuilder("1|").append(cameraId);
        for (Parameter p : parameters) {
            text.append('|').append(p.value == null ? "-" : "+" + p.value)
                    .append('|').append(p.manual == null ? "-" : p.manual ? "1" : "0")
                    .append('|').append(p.index == null ? "" : p.index);
        }
        return text.toString();
    }

    static Gt8ProSnapshot decode(String text, int cameraId) {
        if (text == null || text.length() > 512) return null;
        String[] parts = text.split("\\|", -1);
        if (parts.length != 2 + NAMES.size() * 3 || !"1".equals(parts[0])
                || !Integer.toString(cameraId).equals(parts[1])) return null;
        List<Parameter> result = new ArrayList<>();
        try {
            for (int i = 2; i < parts.length; i += 3) {
                if (!parts[i].startsWith("+") && !"-".equals(parts[i])) return null;
                String raw = "-".equals(parts[i]) ? null : parts[i].substring(1);
                if (!validValue(result.size(), raw)) return null;
                Boolean manual = switch (parts[i + 1]) {
                    case "-" -> null;
                    case "1" -> Boolean.TRUE;
                    case "0" -> Boolean.FALSE;
                    default -> throw new IllegalArgumentException();
                };
                Integer index = parts[i + 2].isEmpty() ? null : Integer.valueOf(parts[i + 2]);
                result.add(new Parameter(raw, manual, index));
            }
            return new Gt8ProSnapshot(cameraId, result);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    // Camera defaults are "auto", "0" and "-1". Manual values are numeric, with shutter in ns.
    private static boolean validValue(int parameter, String value) {
        if (value == null || "auto".equals(value)) return true;
        if (parameter == 5) return Float.isFinite(Float.parseFloat(value));
        if (parameter == 4) return Long.parseLong(value) >= -1L;
        Integer.parseInt(value);
        return true;
    }

    /** One storage key per preset, one row per camera ID. Deleting a preset removes every lens. */
    private static Map<Integer, Gt8ProSnapshot> rows(String text) {
        Map<Integer, Gt8ProSnapshot> result = new TreeMap<>();
        if (text == null || text.length() > 8192) return result;
        for (String line : text.split("\n")) {
            int end = line.indexOf('|', 2);
            if (end <= 2) continue;
            try {
                int lens = Integer.parseInt(line.substring(2, end));
                Gt8ProSnapshot snapshot = decode(line, lens);
                if (snapshot != null) result.put(lens, snapshot);
            } catch (NumberFormatException ignored) {
                // A damaged lens row must not prevent the other lenses from loading.
            }
        }
        return result;
    }

    static Gt8ProSnapshot forLens(String text, int cameraId) {
        return rows(text).get(cameraId);
    }

    static String updateLens(String text, int cameraId, Gt8ProSnapshot snapshot) {
        Map<Integer, Gt8ProSnapshot> stored = rows(text);
        if (snapshot == null) {
            stored.remove(cameraId);
        } else {
            if (snapshot.cameraId != cameraId || !snapshot.equals(decode(snapshot.encode(), cameraId))) {
                throw new IllegalArgumentException("Unsupported manual parameters");
            }
            stored.put(cameraId, snapshot);
        }
        List<String> encoded = new ArrayList<>();
        for (Gt8ProSnapshot row : stored.values()) encoded.add(row.encode());
        String result = String.join("\n", encoded);
        if (result.length() > 8192) throw new IllegalArgumentException("Too many camera IDs");
        return result;
    }

    /** Leave subsequent user edits intact when releasing the temporary preset. */
    Gt8ProSnapshot release(Gt8ProSnapshot applied, Gt8ProSnapshot current) {
        if (current.cameraId != cameraId || applied.cameraId != cameraId) return current;
        List<Parameter> clean = new ArrayList<>();
        for (int i = 0; i < NAMES.size(); i++) {
            Parameter now = current.parameters.get(i);
            clean.add(Objects.equals(applied.parameters.get(i), now) ? parameters.get(i) : now);
        }
        return new Gt8ProSnapshot(cameraId, clean);
    }
}
