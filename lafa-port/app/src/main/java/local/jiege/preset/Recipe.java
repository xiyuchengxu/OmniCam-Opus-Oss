package local.jiege.preset;

import java.text.Normalizer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Strict labelled Master recipes. The unlabelled strip on a screenshot is not a recipe. */
public final class Recipe {
    public static final String[] KEYS = {"filter_name", "filter_intensity", "soft_light_name",
            "tonality", "saturation", "cold_warm", "cyan_magenta", "sharpness", "vignette"};
    public static final String[] LABELS = {"滤镜", "强度", "柔光", "影调", "饱和度", "冷暖", "青品", "锐度", "暗角"};
    private static final Pattern FIELD = Pattern.compile(
            "滤镜强度|滤镜|强度|柔光|影调|饱和度|冷暖|青品|锐度|暗角");
    private static final Pattern NUMBER = Pattern.compile("^([+\\-]?\\d{1,3})(%?)(?![a-zA-Z0-9%./]|,\\d)");
    private static final Pattern NAME = Pattern.compile("^([\\p{IsHan}A-Za-z0-9]{1,16})(?![\\p{IsHan}A-Za-z0-9])");
    private static final Pattern SWITCH = Pattern.compile("^(关闭|开启|关|开|无)");
    // A damaged *label* can be reviewed in the camera, never inferred for Flash.
    // Require all the other rows in order and an independently read, signed value.
    private static final Pattern TONE_ROW = Pattern.compile(
            "(?m)^滤镜[:=]?[^\\n]{1,16}\\n(?:滤镜)?强度[:=]?\\+?\\d{1,3}%?\\n柔光[:=]?[^\\n]{1,10}\\n"
            + "([\\p{L}\\p{N}]{1,4})[:=]([+\\-]?\\d{1,3})\\n"
            + "饱和度[:=]?[+\\-]?\\d{1,3}\\n冷暖[:=]?[+\\-]?\\d{1,3}\\n青品[:=]?[+\\-]?\\d{1,3}\\n"
            + "锐度[:=]?\\+?\\d{1,3}\\n暗角[:=]?(?:关闭|开启|关|开|无)$");
    private Recipe() {}

    public static String[] parse(String text) {
        if (text == null || text.length() > 32000) return null;
        String s = normalize(text);
        String[] fields = new String[KEYS.length];
        Matcher label = FIELD.matcher(s);
        int index = -1, start = 0;
        while (label.find()) {
            if (index >= 0 && !accept(fields, index, s.substring(start, label.start()))) return null;
            index = indexOf(label.group());
            start = label.end();
        }
        if (index < 0 || !accept(fields, index, s.substring(start))) return null;
        for (String value : fields) if (value == null) return null;
        return fields;
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replace('−','-').replace('—','-').replace('–','-')
                .replaceAll("[\\p{Zs}\\t\\r\\u200b]", "");
    }

    public static String[] reviewToneRow(String rows) {
        if (rows == null || rows.length() > 32000) return null;
        String s = normalize(rows);
        Matcher m = TONE_ROW.matcher(s);
        if (!m.find() || indexOf(m.group(1)) >= 0 || m.group(1).matches("(?i)ISO|EV|WB|曝光|色温|对比度"))
            return null;
        String corrected = s.substring(0, m.start(1)) + "影调" + s.substring(m.end(1));
        return m.find() ? null : parse(corrected);
    }

    private static int indexOf(String key) {
        if ("滤镜强度".equals(key)) return 1;
        for (int i = 0; i < LABELS.length; i++) if (LABELS[i].equals(key)) return i;
        return -1;
    }

    private static boolean accept(String[] fields, int i, String raw) {
        String v = raw.replaceFirst("^[\\n:=·]+", "").replaceFirst("^([+\\-])\\n+", "$1");
        String value;
        if (i == 0 || i == 2) {
            Matcher name = NAME.matcher(v);
            if (!name.find()) return false;
            value = name.group(1);
            if (i == 2 && ("关闭".equals(value) || "关".equals(value))) value = "无";
        } else if (i == 8) {
            Matcher flag = SWITCH.matcher(v);
            if (!flag.find()) return false;
            value = flag.group().startsWith("开") ? "开" : "关";
        } else {
            Matcher number = NUMBER.matcher(v);
            if (!number.find() || (i != 1 && !number.group(2).isEmpty())) return false;
            int n = Integer.parseInt(number.group(1));
            if (n < ((i == 1 || i == 7) ? 0 : -100) || n > 100) return false;
            value = Integer.toString(n);
        }
        if (fields[i] != null && !fields[i].equals(value)) return false;
        fields[i] = value;
        return true;
    }
}
