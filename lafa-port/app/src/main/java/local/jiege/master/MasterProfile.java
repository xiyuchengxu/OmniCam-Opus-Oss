package local.jiege.master;

import local.jiege.master.Gt8MasterController.Flags;

/** Exact outputs of lafa_look/bin/config.sh for RMX5200. HP is independent of the unit table. */
public record MasterProfile(boolean pop, boolean xpan, boolean hp) {
    static final String XPAN_UNIT = "c4c0ceb280a71d729dae17e07f470b4951e53b890f64e8fd162c28336ada58d5";
    static final String POP_UNIT = "bfe986e2a929a50e864dfc64294ae4dd5c7e74b65f6d8a74b2ef1001b02b7fd9";
    static final String BOTH_UNIT = "ac683b62e093da7ef1b4e456fbf516e7aeee790a148045dee339f246b16949c3";
    static final String POP_SEED = "31eecaca7efbfdbd8499b0755b8704602c6e0693bd9aae5815881054dff8e0a5";

    private static boolean known(String value) {
        return "on".equals(value) || "off".equals(value);
    }

    static MasterProfile parse(String pop, String xpan, String hp) {
        if (!known(pop) || !known(xpan) || !known(hp)) return null;
        return new MasterProfile("on".equals(pop), "on".equals(xpan), "on".equals(hp));
    }

    String config() {
        if (pop) return xpan ? "pop-xpan" : "pop";
        return xpan ? "xpan" : hp ? "hp" : "stock";
    }

    long length() {
        if (pop) return xpan ? 30393 : 19272;
        return xpan ? 21776 : MasterM1State.STOCK_UNIT_LEN;
    }

    String unit() {
        if (pop) return xpan ? BOTH_UNIT : POP_UNIT;
        return xpan ? XPAN_UNIT : Gt8MasterController.UNIT;
    }

    boolean accepts(String config, String unit, String feat) {
        if (!config().equals(config) || !unit().equals(unit)) return false;
        if (hp) return Gt8MasterController.HP.equals(feat);
        // POP can retain a previously seeded shared HP table even with the HP UI disabled.
        if (pop) return POP_SEED.equals(feat) || Gt8MasterController.HP.equals(feat);
        return Gt8MasterController.STOCK.equals(feat);
    }

    static String problem(Flags want, Flags have, String marker, String config, String unit, String feat) {
        if (!known(want.pop()) || !want.pop().equals(have.pop())
                || !("on".equals(want.pop()) ? "armed" : "clear").equals(marker))
            return "POP 请求、启用标记和回执未同步，请稍后重试";
        if (!known(want.xpan()) || !want.xpan().equals(have.xpan()))
            return "XPAN 请求和回执未同步，请稍后重试";
        if (!known(want.hp()) || !want.hp().equals(have.hp()))
            return "哈苏超清请求和回执未同步，请稍后重试";
        return parse(want.pop(), want.xpan(), want.hp()).accepts(config, unit, feat)
                ? null : "当前拍摄组合与相机配置或哈希不匹配，请检查配套 KSU 模块";
    }

    public String description() {
        return "POP " + (pop ? "开" : "关") + " · XPAN " + (xpan ? "开" : "关")
                + " · 哈苏超清 " + (hp ? "开" : "关");
    }
}
