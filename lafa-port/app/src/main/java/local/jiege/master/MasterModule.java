package local.jiege.master;

import java.util.Locale;

/** Root shell protocol shared by both GT8 preflights. No Android or Xposed dependencies. */
public final class MasterModule {
    private MasterModule() {}

    private static final String CHECK = """
            [ "$(id -u)" = 0 ] || exit 40
            m=/data/adb/modules/lafa_look
            [ -r "$m/module.prop" ] || exit 41
            [ -r "$m/bin/wide21.sh" ] && [ -r "$m/bin/config.sh" ] || exit 42
            [ -x /data/adb/ksu/bin/busybox ] || exit 43
            """;
    private static final String REQUIRE_M1 = """
            [ -f "$m/bin/master_m1.sh" ] && [ -r "$m/bin/master_m1.sh" ] || exit 44
            [ -r "$m/bin/lifecycle.sh" ] || exit 45
            grep -qx 'M1_COHORT=2' "$m/bin/master_m1.sh" || exit 47
            """;

    // Android mksh marks exec-opened fds close-on-exec. Pass 9 explicitly to the child.
    // Do not use a writable redirection here. Both samples run under the same nonblocking lock.
    private static final String READ = """
            [ -f "$m/config/lifecycle.lock" ] && [ -r "$m/config/lifecycle.lock" ] || exit 46
            exec 9< "$m/config/lifecycle.lock" || exit 46
            /data/adb/ksu/bin/busybox flock -n 9 9>&9 || { echo M1_FLOCK_FAILED >&2; exit 1; }
            first() { v=; if [ -r "$1" ]; then IFS= read -r v < "$1" || true; fi; printf '%s' "${v:-unknown}"; }
            flag() { [ -f "$1" ] && printf on || printf off; }
            sum() { s=$(sha256sum "$1" 2>/dev/null) && printf '%s' "${s%% *}" || printf unknown; }
            snapshot() {
              code=$(sed -n 's/^versionCode=//p' "$m/module.prop" 2>/dev/null | head -n 1)
              active=ok
              if [ ! -f "$m/module.prop" ] || [ -f "$m/disable" ] || [ -f "$m/remove" ] || [ -f "$m/config/daemon_stop" ]; then active=off; fi
              printf 'C0|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s:%s|%s|%s\\n' \\
                "${code:-unknown}" \\
                "$(sum "$m/bin/wide21.sh")" \\
                "$(sum "$m/bin/config.sh")" \\
                "$(flag "$m/config/pop")" \\
                "$(flag "$m/config/xpan")" \\
                "$(flag "$m/config/hp")" \\
                "$(first "$m/config/pop_applied")" \\
                "$(first "$m/config/xpan_applied")" \\
                "$(first "$m/config/hp_applied")" \\
                "$(first "$m/config/config_applied")" \\
                "$(sum /proc/1/root/odm/etc/camera/config/camera_unit_config)" \\
                "$(sum /proc/1/root/odm/etc/camera/config/camera_unit_feature_config.protobuf)" \\
                "$(if [ -f /data/adb/pop/enable ]; then printf armed; else printf clear; fi)" \\
                "$active"
            }
            snapshot && snapshot
            """;

    public static final String C0_COMMAND = CHECK + READ;
    public static final String M1_COMMAND = CHECK + REQUIRE_M1 + READ;

    /** Never pass arbitrary root output, file paths or hashes into the UI. */
    public static String problem(int exit, String output) {
        if (exit == 0) return null;
        String detail = output == null ? "" : output.substring(0, Math.min(output.length(), 512))
                .toLowerCase(Locale.ROOT);
        if (detail.contains("bad file descriptor")) return "模块锁文件描述符无效，请检查应用版本";
        if (detail.contains("lifecycle.lock")) return "无法只读打开模块锁文件";
        if (detail.contains("m1_flock_failed")) {
            return detail.trim().equals("m1_flock_failed") ? "模块正忙，请稍后重试" : "模块加锁失败，请检查 BusyBox";
        }
        if (detail.contains("module lock timeout") || detail.contains("等待模块操作完成超时"))
            return "等待模块锁超时，请稍后重试";
        if (detail.contains("conflict:")) return "相机配置已变化，模块拒绝开启";
        if (detail.contains("lmt mount") || detail.contains("master64_luma")) return "LMT 校准表不可用";
        if (detail.contains("denied") || detail.contains("not allowed") || detail.contains("not permitted")
                || detail.contains("request rejected"))
            return "Root 命令被拒绝，请检查 KernelSU 授权";
        return switch (exit) {
            case 40 -> "未取得 Root 权限，请检查 KernelSU 授权";
            case 41 -> "无法读取 lafa_look 模块，请检查 KernelSU 模块安装状态";
            case 42 -> "缺少 wide21.sh 或 config.sh，请检查模块完整性";
            case 43 -> "KernelSU BusyBox 不可用";
            case 44 -> "缺少大师脚本 master_m1.sh，需要配套的 M1 模块";
            case 45 -> "缺少模块锁脚本 lifecycle.sh";
            case 46 -> "无法只读打开模块锁文件";
            case 47 -> "当前 KSU 模块尚不支持四模式共存，请更新到 R3 并重启";
            case 48 -> "无法读取 KSU 大师请求编号";
            case 49 -> "无法读取 KSU 大师已应用记录";
            case 50 -> "无法读取相机大师状态文件";
            default -> "KSU 命令失败（退出码 " + exit + "），请检查模块状态";
        };
    }

    // Keep the lock in this shell until the entire durable receipt has been read. The
    // controller's --locked path already exists for service.sh and toggle-pop.sh.
    private static final String LOCK = CHECK + REQUIRE_M1 + """
            c="$m/config"
            d=/data/user/0/com.oplus.camera/files/jiege
            [ -f "$c/lifecycle.lock" ] && [ -r "$c/lifecycle.lock" ] || exit 46
            exec 8< "$c/lifecycle.lock" || exit 46
            tries=0
            until /data/adb/ksu/bin/busybox flock -n 8 8>&8; do
              tries=$((tries+1))
              [ "$tries" -lt 50 ] || { echo M1_FLOCK_FAILED >&2; exit 1; }
              sleep 0.1
            done
            prev=0
            if [ -f "$c/master_m1_gen" ]; then prev=$(cat "$c/master_m1_gen") || exit 48; fi
            """;

    private static final String READBACK = """
            flag() { [ -f "$1" ] && printf on || printf off; }
            next=$(cat "$c/master_m1_gen") || exit 48
            [ -s "$c/master_m1_applied" ] || exit 49
            [ -s "$d/gt8_master_m1_state" ] || exit 50
            printf '\\nM1TX4|%s|%s|%s|%s|%s\\n' "$prev" "$next" "$(flag "$c/master_m1")" \\
              "$(flag "$c/master_m1_lmt")" "$(flag "$d/gt8_master_m1_off")"
            cat "$c/master_m1_applied" || exit 49
            cat "$d/gt8_master_m1_state" || exit 50
            printf 'M1END4\\n'
            """;

    /** Used by the compatibility button only. No command here may enable a camera feature. */
    public static final String STATE_COMMAND = LOCK + """
            if [ ! -f "$c/master_m1" ]; then printf 'M1NOTREQUESTED\\n'; exit 0; fi
            """ + READBACK;

    public static String actionCommand(String reason, boolean lmt) {
        String option = lmt ? "on" : "off";
        String args = switch (reason) {
            case "enabled" -> "enable --lmt " + option;
            case "lmt_updated" -> "lmt " + option;
            case "disabled" -> "disable";
            case "manual_rollback" -> "rollback";
            default -> throw new IllegalArgumentException("unknown Master action");
        };
        // No root output is interpolated as code. A success is acknowledged from the files
        // written by this exact invocation, never from stdout or warnings printed by su.
        return LOCK + "log=$(sh \"$m/bin/master_m1.sh\" " + args + " --locked 2>&1) || {\n"
                + "  rc=$?; printf '%s\\n' \"$log\" >&2; exit \"$rc\";\n}\n" + READBACK;
    }

    public record Confirmation(long generation, String problem) {
        static Confirmation reject(String message) { return new Confirmation(0, message); }
    }

    private static String flag(boolean on) { return on ? "on" : "off"; }

    private static long number(String raw) {
        try {
            long n = Long.parseLong(raw);
            if (n >= 0 && Long.toString(n).equals(raw)) return n;
        } catch (NumberFormatException ignored) {
            // Unknown generations cannot be used to save preferences.
        }
        return -1;
    }

    public static Confirmation confirm(String reply, String reason, boolean lmt, MasterProfile expected) {
        boolean enabled = switch (reason) {
            case "enabled", "lmt_updated" -> true;
            case "disabled", "manual_rollback" -> false;
            default -> throw new IllegalArgumentException("unknown Master action");
        };
        return verify(reply, reason, enabled, lmt, expected);
    }

    public static String inspect(String reply, MasterProfile expected) {
        if (reply != null && "M1NOTREQUESTED".equals(reply.trim())) return "大师模式前置检查通过，未更改开关";
        Confirmation result = verify(reply, null, true, false, expected);
        if (result.problem() != null) return "大师模式前置检查通过。上次请求未同步，" + result.problem();
        return "前置检查通过。KSU 已开启大师（编号 " + result.generation()
                + "），应用尚未保存。请点一次「开启大师模式」重新同步";
    }

    private static Confirmation verify(String reply, String reason, boolean enabled, boolean lmt,
                                       MasterProfile expected) {
        boolean readOnly = reason == null;
        if (reply == null || reply.length() > 8192) return Confirmation.reject("大师回执缺失或过长");
        String text = "\n" + reply.replace("\r\n", "\n") + "\n";
        int begin = text.indexOf("\nM1TX4|");
        int end = text.indexOf("\nM1END4\n");
        if (begin < 0 || end <= begin || begin != text.lastIndexOf("\nM1TX4|")
                || end != text.lastIndexOf("\nM1END4\n")) return Confirmation.reject("大师回执边界异常");
        String[] lines = text.substring(begin + 1, end).split("\n", 3);
        if (lines.length != 3) return Confirmation.reject("大师回执不完整");
        String[] header = lines[0].split("\\|", -1);
        if (header.length != 6) return Confirmation.reject("大师开关状态格式异常");
        long before = number(header[1]), after = number(header[2]);
        if (before < 0 || after <= 0 || (readOnly ? before != after : before != after - 1))
            return Confirmation.reject("KSU 请求编号未同步");
        if (!flag(enabled).equals(header[3]) || !flag(!enabled).equals(header[5]))
            return Confirmation.reject("KSU 大师开关与回退标记不一致");
        var mirror = MasterM1State.parseRootMirror(lines[2]);
        if (!mirror.valid()) return Confirmation.reject("相机大师状态文件格式异常（" + mirror.reason() + "）");
        if (mirror.gen() != after) return Confirmation.reject("相机与 KSU 请求编号不一致");
        if (mirror.enabled() != enabled || !flag(mirror.lmt()).equals(header[4])
                || (!readOnly && mirror.lmt() != lmt))
            return Confirmation.reject("大师或取景校准开关未同步");
        if (!readOnly && !reason.equals(mirror.reason())) return Confirmation.reject("相机回执动作与本次请求不符");
        String applied = flag(enabled) + "|" + after + "|" + flag(mirror.lmt()) + "|" + mirror.reason();
        if (!applied.equals(lines[1])) return Confirmation.reject("KSU 已应用记录与相机状态不一致");
        if (enabled && !MasterM1State.supportedTables(mirror)) return Confirmation.reject("相机配置哈希不匹配");
        if (enabled && !mirror.profile().equals(expected)) return Confirmation.reject("POP、XPAN 或哈苏超清开关未同步");
        return new Confirmation(after, null);
    }
}
