package local.jiege.hook.master;

import java.util.Arrays;
import local.jiege.preset.Recipe;

/** Host-side checks for the shared camera and manual Flash Memory recipe reader. */
public final class MasterRecipeTest {
    private static final String GUIDE = "大师模式 Auto\n滤镜：人文\n强度:60%\n柔光:无\n影调： 20\n"
            + "饱和度:15\n冷暖：6\n青品:0\n锐度:10\n暗角：关闭";
    private static final String[] EXPECTED = {"人文", "60", "无", "20", "15", "6", "0", "10", "关"};

    private static void expect(String[] actual, String... expected) {
        if (!Arrays.equals(actual, expected)) throw new AssertionError(Arrays.toString(actual));
    }

    private static void reject(String text) {
        if (Recipe.parse(text) != null || Recipe.reviewToneRow(text) != null)
            throw new AssertionError("Unexpected recipe from ambiguous text");
    }

    public static void main(String[] args) {
        expect(Recipe.parse(GUIDE), EXPECTED);
        expect(Recipe.parse("大师参数-人文\n60 无 20 15 6 0 10 关\n" + GUIDE + "\nOPPO"), EXPECTED);
        expect(Recipe.parse(GUIDE.replace("强度", "滤镜强度").replace("60%", "６０％")
                .replace("： 20", "：−\n２０").replace("15", "＋１５").replace("6\n", "—6\n")
                .replace("关闭", "开启")), "人文", "60", "无", "-20", "15", "-6", "0", "10", "开");
        expect(Recipe.parse(GUIDE.replace("\n", "")), EXPECTED);
        expect(Recipe.parse(GUIDE.replace("60%", "0%").replace("锐度:10", "锐度:100")
                .replace("青品:0", "青品:-100")), "人文", "0", "无", "20", "15", "6", "-100", "100", "关");
        String damaged = GUIDE.replace("影调", "S19");
        if (Recipe.parse(damaged) != null) throw new AssertionError("No inferred rows on flash cards");
        expect(Recipe.reviewToneRow(damaged), EXPECTED);
        reject(null);
        reject("大师参数-人文\n60 无 20 15 6 0 10 关");
        reject(GUIDE.replace("影调： 20\n", ""));
        reject(GUIDE.replace("青品:0\n", ""));
        reject(GUIDE.replace("影调", "曝光"));
        reject(GUIDE.replace("影调", "ISO"));
        reject(damaged.replace("20", "2O"));
        reject(GUIDE + "\n强度:50%");
        reject(GUIDE + "\n滤镜:电影");
        reject(GUIDE.replace("60%", "101%"));
        reject(GUIDE.replace("60%", "-1%"));
        reject(GUIDE.replace("20", "-101"));
        reject(GUIDE.replace("20", "20.5"));
        reject(GUIDE.replace("20", "20O"));
        reject(GUIDE.replace("15", "15%"));
        reject(GUIDE.replace("10", "-10"));
        reject(GUIDE.repeat(800));
        System.out.println("MasterRecipeTest PASS (labelled recipe, signed values, camera-only review, rejection)");
    }
}
