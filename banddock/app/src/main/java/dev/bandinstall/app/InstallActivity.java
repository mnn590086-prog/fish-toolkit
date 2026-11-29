package dev.bandinstall.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

import dev.bandinstall.core.auto.Calibration;
import dev.bandinstall.core.auto.GuardException;
import dev.bandinstall.core.auto.InstallContext;
import dev.bandinstall.core.auto.InstallScript;
import dev.bandinstall.core.auto.InstallStep;
import dev.bandinstall.core.rpk.DeviceProfile;
import dev.bandinstall.core.rpk.RpkManifest;
import dev.bandinstall.core.rpk.RpkManifestParser;

import java.io.File;
import java.util.List;

/**
 * 安装页：先做本地预检（包/sha/机型/校准/连接设置），用户确认后再连设备执行。
 * 不自动开始——安装是不可逆动作，必须人手点一下。
 */
public class InstallActivity extends Activity {

    private TextView log;
    private TextView preflight;
    private Button startBtn;
    private String sha;
    private String fileName;
    private DeviceProfile matched;
    private boolean ready;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        GlassBackdrop.applyTo(getWindow());
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_install);
        log = findViewById(R.id.install_log);
        preflight = findViewById(R.id.install_preflight);
        startBtn = findViewById(R.id.btn_start_install);
        sha = getIntent().getStringExtra("sha");
        fileName = getIntent().getStringExtra("file");
        startBtn.setEnabled(false);
        startBtn.setOnClickListener(v -> {
            if (!ready) return;
            startBtn.setEnabled(false);
            startBtn.setText(R.string.install_running);
            new Thread(() -> run()).start();
        });
        preparePreflight();
    }

    private void preparePreflight() {
        preflight.setText(R.string.preflight_wait);
        new Thread(() -> {
            StringBuilder problems = new StringBuilder();
            PackageStore store = new PackageStore(this);
            PackageStore.Entry entry = null;
            for (PackageStore.Entry e : store.list()) {
                if (e.sha256.equals(sha)) { entry = e; break; }
            }
            if (entry == null) {
                problems.append("包库里找不到该包；");
            }
            byte[] bytes = null;
            String actualSha = "";
            RpkManifest manifest = null;
            if (entry != null) {
                try {
                    bytes = store.readBytes(entry);
                    actualSha = RpkManifestParser.sha256Hex(bytes);
                    manifest = entry.manifest;
                } catch (Exception e) {
                    problems.append("读取包失败；");
                }
            }
            if (entry != null && !sha.equals(actualSha)) {
                problems.append("包的 sha256 与导入记录不一致；");
            }
            matched = manifest == null ? null : DeviceProfile.match(manifest.designWidth());
            boolean compat = getSharedPreferences("band", MODE_PRIVATE)
                    .getBoolean("compat_unknown", true);
            if (manifest != null && matched == null && !compat) {
                problems.append("机型未知（designWidth=").append(manifest.designWidth()).append("）；");
            }
            SharedPreferences prefs = getSharedPreferences("band", MODE_PRIVATE);
            boolean hasCalib = prefs.contains("calib_x");
            if (!hasCalib) problems.append("还没做坐标校准；");
            String host = prefs.getString("adb_host", "127.0.0.1");
            int port = prefs.getInt("adb_port", 0);
            if (port <= 0) problems.append("还没填连接端口；");

            final String summary;
            if (problems.length() > 0) {
                summary = getString(R.string.preflight_fail, problems.toString());
            } else {
                summary = getString(R.string.preflight_ok);
            }
            final String lines = getString(R.string.preflight_lines,
                    manifest == null ? "?" : manifest.name(),
                    manifest == null ? "" : manifest.versionName(),
                    matched == null ? "未知" : matched.toString(),
                    hasCalib ? "已完成" : "未完成",
                    host + ":" + port);
            final boolean ok = problems.length() == 0 && bytes != null;
            runOnUiThread(() -> {
                preflight.setText(summary + "\n" + lines);
                ready = ok;
                startBtn.setEnabled(ok);
                if (!ok) append("预检未通过，未开始安装。");
            });
        }).start();
    }

    private void run() {
        SharedPreferences prefs = getSharedPreferences("band", MODE_PRIVATE);
        String host = prefs.getString("adb_host", "127.0.0.1");
        int port = prefs.getInt("adb_port", 0);
        String component = prefs.getString("debug_component",
                "com.xiaomi.mico/com.xiaomi.mico.setting.ThirdAppDebugActivity");
        PackageStore store = new PackageStore(this);

        PackageStore.Entry entry = null;
        for (PackageStore.Entry e : store.list()) {
            if (e.sha256.equals(sha)) { entry = e; break; }
        }
        if (entry == null) { append(getString(R.string.err_no_entry)); return; }

        byte[] bytes;
        try {
            bytes = store.readBytes(entry);
        } catch (Exception e) {
            append(getString(R.string.err_read, e.getMessage()));
            return;
        }
        String actualSha = RpkManifestParser.sha256Hex(bytes);
        RpkManifest manifest = entry.manifest;
        File local = store.fileOf(entry);

        Calibration cal = new Calibration(
                prefs.getInt("calib_x", 540), prefs.getInt("calib_y", 960),
                prefs.getInt("calib_bx", 540), prefs.getInt("calib_by", 1800), 1.0f);

        DeviceProfile profile = matched;
        if (profile == null) {
            // 兼容模式：机型表里没有这个 designWidth 时，用包自身的宽度做通用校验，
            // 只在 sha/电量上把关，避免「未知机型」直接装不了。
            profile = new DeviceProfile("未知机型（designWidth=" + manifest.designWidth() + "）",
                    manifest.designWidth() * 2, manifest.designWidth() * 2,
                    manifest.designWidth(), false);
        }

        try (AdbSession session = new AdbSession(host, port,
                new dev.bandinstall.core.adb.AdbAuth("band-installer@dev"))) {

            String batteryDump = session.shell("dumpsys battery");
            append(getString(R.string.log_battery_raw, batteryDump.trim()));
            int battery = InstallScript.batteryOk(batteryDump) ? 100 : 0;
            java.util.regex.Matcher m =
                    java.util.regex.Pattern.compile("level:\\s*(\\d+)").matcher(batteryDump);
            if (m.find()) battery = Integer.parseInt(m.group(1));

            InstallContext ctx = new InstallContext(profile, manifest,
                    "/sdcard/Download/band-installer/" + fileName,
                    sha, battery, actualSha.equals(sha), cal, component);

            List<InstallStep> steps;
            try {
                steps = InstallScript.plan(ctx);
            } catch (GuardException ge) {
                append(getString(R.string.guard_block, ge.getMessage()));
                return;
            }

            for (InstallStep step : steps) {
                append("▶ " + step);
                try {
                    if (step.kind() == InstallStep.Kind.PUSH) {
                        session.pushFile(bytes, "/sdcard/Download/band-installer/" + fileName);
                    } else {
                        String out = session.shell(step.cmd()).trim();
                        if (!out.isEmpty()) append("  " + out);
                    }
                    append(getString(R.string.step_ok));
                } catch (Exception e) {
                    append(getString(R.string.step_fail, e.getMessage()));
                    if (step.onFailure() != null) {
                        append(getString(R.string.rollback, step.onFailure()));
                        try { session.shell(step.onFailure()); } catch (Exception ignored) { }
                    }
                    return;
                }
            }
            append(getString(R.string.done, local.getName()));
        } catch (Exception e) {
            append(getString(R.string.err_session, e.getMessage()));
        }
    }

    private void append(String line) {
        runOnUiThread(() -> {
            log.append(line + "\n");
            startBtn.setText(R.string.install_start);
        });
    }
}
