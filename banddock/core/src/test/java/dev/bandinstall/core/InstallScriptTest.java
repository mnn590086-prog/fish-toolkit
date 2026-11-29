package dev.bandinstall.core;

import dev.bandinstall.core.auto.Calibration;
import dev.bandinstall.core.auto.GuardException;
import dev.bandinstall.core.auto.InstallContext;
import dev.bandinstall.core.auto.InstallScript;
import dev.bandinstall.core.auto.InstallStep;
import dev.bandinstall.core.rpk.DeviceProfile;
import dev.bandinstall.core.rpk.RpkManifest;

import java.util.List;

/** RED 阶段：InstallScript 为桩实现。 */
public final class InstallScriptTest {

    private static InstallContext ctx(int battery, boolean shaOk, int tapX, int tapY) {
        RpkManifest m = new RpkManifest("com.demo.hello", "你好手环", "1.2.0", 12, 106, 1070000);
        Calibration cal = new Calibration(tapX, tapY, 400, 900, 1.0f);
        return new InstallContext(DeviceProfile.BAND_10, m,
                "/sdcard/Download/band-installer/hello.rpk",
                "deadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeef",
                battery, shaOk, cal,
                "com.xiaomi.mico/com.xiaomi.mico.setting.ThirdAppDebugActivity");
    }

    private static InstallContext ctx(int battery, boolean shaOk, int tapX, int tapY, int dx, int dy) {
        RpkManifest m = new RpkManifest("com.demo.hello", "你好手环", "1.2.0", 12, 106, 1070000);
        Calibration cal = new Calibration(tapX, tapY, 400, 900, 1.0f).shifted(dx, dy);
        return new InstallContext(DeviceProfile.BAND_10, m,
                "/sdcard/Download/band-installer/hello.rpk",
                "deadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeef",
                battery, shaOk, cal,
                "com.xiaomi.mico/com.xiaomi.mico.setting.ThirdAppDebugActivity");
    }

    public static void main(String[] args) {
        TestKit.begin("guard.battery");
        TestKit.throws_(GuardException.class,
                () -> InstallScript.plan(ctx(39, true, 500, 800)), "电量 39% 应拒绝规划");
        TestKit.check(InstallScript.plan(ctx(40, true, 500, 800)) != null, "电量 40% 应放行");
        TestKit.check(InstallScript.batteryOk("level: 85"), "dumpsys level 85 判定通过");
        TestKit.check(!InstallScript.batteryOk("level: 12"), "dumpsys level 12 判定不通过");
        TestKit.check(!InstallScript.batteryOk("garbage"), "无法解析时保守判不通过");

        TestKit.begin("guard.sha");
        TestKit.throws_(GuardException.class,
                () -> InstallScript.plan(ctx(80, false, 500, 800)), "sha 不一致应拒绝规划");

        TestKit.begin("plan.sequence");
        List<InstallStep> steps = InstallScript.plan(ctx(80, true, 500, 800));
        TestKit.check(steps.size() >= 5, "步骤数 >= 5（push/am start/点击/确认/回退清理）");
        TestKit.eq(steps.get(0).kind(), InstallStep.Kind.PUSH, "第一步推送 rpk");
        TestKit.check(steps.get(0).cmd().contains("/sdcard/Download/band-installer/hello.rpk"),
                "push 命令包含远端路径");
        TestKit.eq(steps.get(1).kind(), InstallStep.Kind.LAUNCH, "第二步唤起隐藏调试页");
        TestKit.check(steps.get(1).cmd().contains(
                "com.xiaomi.mico/com.xiaomi.mico.setting.ThirdAppDebugActivity"),
                "am start 包含配置组件名");
        boolean hasTap = steps.stream().anyMatch(s -> s.kind() == InstallStep.Kind.TAP);
        TestKit.check(hasTap, "存在 TAP 步骤");
        InstallStep tap = steps.stream().filter(s -> s.kind() == InstallStep.Kind.TAP).findFirst().get();
        TestKit.check(tap.cmd().contains("input tap 500 800"), "TAP 使用校准坐标 500 800");

        TestKit.begin("plan.offset");
        List<InstallStep> shifted = InstallScript.plan(ctx(80, true, 500, 800, 12, -8));
        InstallStep tap2 = shifted.stream().filter(s -> s.kind() == InstallStep.Kind.TAP).findFirst().get();
        TestKit.check(tap2.cmd().contains("input tap 512 792"), "坐标套用偏移 512 792");

        TestKit.begin("plan.failure-rollback");
        InstallStep tapStep = steps.stream().filter(s -> s.kind() == InstallStep.Kind.TAP).findFirst().get();
        TestKit.check(tapStep.onFailure() != null && tapStep.onFailure().contains("keyevent 4"),
                "TAP 超时回退为 BACK 键");
        InstallStep last = steps.get(steps.size() - 1);
        TestKit.eq(last.kind(), InstallStep.Kind.CLEANUP, "最后一步清理临时 rpk");

        TestKit.begin("plan.timeouts");
        for (InstallStep s : steps) {
            TestKit.check(s.timeoutMs() > 0, s.kind() + " 超时为正");
        }

        System.exit(TestKit.summary("InstallScriptTest"));
    }
}
