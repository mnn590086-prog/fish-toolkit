package dev.bandinstall.core.auto;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * shell 命令序列规划器：把「push → 唤起隐藏调试页 → 点击安装 → 确认 → 截图校验 → 清理」
 * 展开为带超时与回退的步骤表。所有安全守卫在此强制执行。
 */
public final class InstallScript {

    /** 最低电量门槛（%）。低于此值拒绝规划，避免安装中断电变砖。 */
    public static final int MIN_BATTERY = 40;

    private static final String BACK = "input keyevent 4";
    private static final Pattern LEVEL = Pattern.compile("level:\\s*(\\d+)");

    /** 解析 `dumpsys battery` 输出；无法解析时保守返回 false。 */
    public static boolean batteryOk(String dumpsysBattery) {
        if (dumpsysBattery == null) return false;
        Matcher m = LEVEL.matcher(dumpsysBattery);
        if (!m.find()) return false;
        try {
            return Integer.parseInt(m.group(1)) >= MIN_BATTERY;
        } catch (NumberFormatException nfe) {
            return false;
        }
    }

    public static List<InstallStep> plan(InstallContext ctx) {
        if (ctx.batteryLevel() < MIN_BATTERY) {
            throw new GuardException("电量 " + ctx.batteryLevel() + "% 低于 "
                    + MIN_BATTERY + "% 安全门槛，拒绝规划安装");
        }
        if (!ctx.shaMatch()) {
            throw new GuardException("rpk 的 sha256 与导入时不一致，拒绝安装（可能被篡改）");
        }
        String reason = ctx.profile().incompatibilityReason(ctx.manifest());
        if (reason != null) {
            throw new GuardException("机型白名单拦截: " + reason);
        }

        Calibration cal = ctx.calibration();
        String tap = "input tap " + cal.tapX() + " " + cal.tapY();
        List<InstallStep> steps = new ArrayList<>();

        steps.add(InstallStep.of(InstallStep.Kind.PUSH,
                "push " + ctx.remotePath(), null, 60_000));
        steps.add(InstallStep.of(InstallStep.Kind.LAUNCH,
                "am start -n " + ctx.debugComponent(), BACK, 8_000));
        steps.add(InstallStep.of(InstallStep.Kind.TAP,
                tap, BACK, 4_000));
        steps.add(InstallStep.of(InstallStep.Kind.TAP,
                tap, BACK, 4_000));
        steps.add(InstallStep.of(InstallStep.Kind.VERIFY,
                "screencap -p /sdcard/Download/band-installer/verify.png", BACK, 10_000));
        steps.add(InstallStep.of(InstallStep.Kind.CLEANUP,
                "rm -f " + ctx.remotePath(), null, 5_000));
        return steps;
    }

    private InstallScript() {}
}
